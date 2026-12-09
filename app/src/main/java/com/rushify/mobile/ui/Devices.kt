package com.rushify.mobile.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rushify.mobile.data.ApiError
import com.rushify.mobile.data.DeviceItem
import com.rushify.mobile.data.RushifyRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Wording for the "Signed-in devices" screen. Pure, so it is unit tested. */
object DevicesText {
    const val CURRENT = "This device"
    fun title(d: DeviceItem) = d.deviceName.ifBlank { "Unknown device" }
    fun platform(d: DeviceItem) = when (d.platform.lowercase()) { "android" -> "Android"; "ios" -> "iOS"; "" -> "Mobile"; else -> d.platform }
    private val dayMonth = java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.UK)
    private val dayMonthYear = java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.UK)

    /** "4 Dec" for a date in the current calendar year, "4 Dec 2027" otherwise (a date ~360 days out must not read as the past). */
    fun date(iso: String?, today: java.time.LocalDate = java.time.LocalDate.now()): String {
        if (iso.isNullOrBlank()) return "--"
        val d = runCatching { java.time.LocalDate.parse(iso.take(10)) }.getOrNull() ?: return iso
        return d.format(if (d.year == today.year) dayMonth else dayMonthYear)
    }
    fun detail(d: DeviceItem, today: java.time.LocalDate = java.time.LocalDate.now()) = "${platform(d)} · signed in ${date(d.signedInAt, today)} · last used ${date(d.lastUsedAt, today)}"
    fun expires(d: DeviceItem, today: java.time.LocalDate = java.time.LocalDate.now()) = if (d.sessionExpiresAt.isNullOrBlank()) null else "Signs out for good on ${date(d.sessionExpiresAt, today)}"
    fun confirmTitle(d: DeviceItem) = if (d.current) "Sign out of this device?" else "Revoke this device?"
    fun confirmBody(d: DeviceItem) = if (d.current) "You will be signed out of Rushify on this device and need to sign in again."
        else "\"${title(d)}\" will be signed out and must sign in again."
    /** Current device first, then most recently used. */
    fun sorted(l: List<DeviceItem>) = l.sortedWith(compareByDescending<DeviceItem> { it.current }.thenByDescending { it.lastUsedAt.orEmpty() })
}

data class DevicesUi(
    val loading: Boolean = true,
    val devices: List<DeviceItem>? = null,
    val error: String? = null,
    val confirmId: String? = null,
    val busy: Boolean = false,
    val actionError: String? = null,
)

class DevicesViewModel(private val repo: RushifyRepository) : ViewModel() {
    val ui = MutableStateFlow(DevicesUi())

    fun load() {
        viewModelScope.launch {
            ui.update { it.copy(loading = it.devices == null, error = null) }
            try {
                val l = DevicesText.sorted(repo.devices())
                ui.update { it.copy(loading = false, devices = l, error = null) }
            } catch (e: ApiError) {
                ui.update { it.copy(loading = false, error = e.message ?: "Could not load devices") }
            }
        }
    }

    fun askRevoke(id: String) = ui.update { it.copy(confirmId = id, actionError = null) }
    fun cancelRevoke() = ui.update { it.copy(confirmId = null) }

    fun confirmRevoke() {
        val id = ui.value.confirmId ?: return
        if (ui.value.busy) return
        val wasCurrent = ui.value.devices?.firstOrNull { it.id == id }?.current == true
        viewModelScope.launch {
            ui.update { it.copy(busy = true, confirmId = null, actionError = null) }
            try {
                repo.revokeDevice(id)
                if (wasCurrent) {
                    // The server has already ended this device's session: leave cleanly, no second logout call needed.
                    repo.session.logout(); repo.wipeCache()
                } else {
                    val l = runCatching { DevicesText.sorted(repo.devices()) }.getOrNull()
                    ui.update { it.copy(busy = false, devices = l ?: it.devices?.filterNot { d -> d.id == id }) }
                }
            } catch (e: ApiError) {
                ui.update { it.copy(busy = false, actionError = if (e is ApiError.Server && e.code == 404) "That device is already signed out." else e.message) }
                if (e is ApiError.Server && e.code == 404) load()
            }
            ui.update { it.copy(busy = false) }
        }
    }
}

@Composable
fun DevicesScreen(vm: DevicesViewModel, onBack: () -> Unit) {
    val s by vm.ui.collectAsState()
    LaunchedEffect(Unit) { vm.load() }
    SubScreen("Signed-in devices", onBack, Modifier.testTag("devices_screen")) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Muted("Phones and tablets signed in to your Rushify account. Revoke any you no longer use or recognise.")
            s.actionError?.let { Banner(it, RColors.Loss, Modifier.testTag("devices_action_error")) }
            when {
                s.loading -> Column(Modifier.testTag("devices_loading")) { SkeletonCard(2); SkeletonCard(2) }
                s.error != null && s.devices == null -> Column(Modifier.testTag("devices_error")) { ErrorState(s.error!!) { vm.load() } }
                s.devices.isNullOrEmpty() -> Muted("No signed-in devices. Sessions from before this app version are not listed.", Modifier.testTag("devices_empty"))
                else -> s.devices!!.forEach { d -> DeviceRow(d, s.busy) { vm.askRevoke(d.id) } }
            }
        }
    }
    s.confirmId?.let { id ->
        val d = s.devices?.firstOrNull { it.id == id }
        if (d != null) AlertDialog(
            onDismissRequest = vm::cancelRevoke,
            title = { Text(DevicesText.confirmTitle(d)) },
            text = { Text(DevicesText.confirmBody(d)) },
            confirmButton = { TextButton(onClick = vm::confirmRevoke, modifier = Modifier.testTag("devices_revoke_ok")) { Text(if (d.current) "Sign out" else "Revoke", color = RColors.Loss) } },
            dismissButton = { TextButton(onClick = vm::cancelRevoke, modifier = Modifier.testTag("devices_revoke_cancel")) { Text("Cancel") } },
            containerColor = RColors.Surface,
        )
    }
}

@Composable
private fun DeviceRow(d: DeviceItem, busy: Boolean, onRevoke: () -> Unit) {
    RCard(Modifier.testTag("device_${d.id}")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Text(DevicesText.title(d), color = RColors.Text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.testTag("device_name_${d.id}"))
                Muted(DevicesText.detail(d))
                DevicesText.expires(d)?.let { Muted(it) }
                if (d.current) Text(DevicesText.CURRENT, color = RColors.Gain, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("device_current_${d.id}"))
            }
            TextButton(onClick = onRevoke, enabled = !busy, modifier = Modifier.testTag("device_revoke_${d.id}")) { Text(if (d.current) "Sign out" else "Revoke", color = RColors.Loss) }
        }
    }
}
