package com.rushify.mobile.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewModelScope
import com.rushify.mobile.data.ApiError
import com.rushify.mobile.data.LightyearStatus
import com.rushify.mobile.data.LightyearSyncResult
import com.rushify.mobile.data.RushifyRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

data class LightyearSyncUi(val syncing: Boolean = false, val message: String? = null, val failed: Boolean = false)

/** Wording for Lightyear (read-only broker: linking is web-only, manual syncs are 3 per rolling 24 h). */
object LightyearMessages {
    const val NOT_CONNECTED = "Connect Lightyear on the web (Settings → Keys). Linking needs the browser sign-in, so it cannot be done in the app."
    const val NEEDS_RECONNECT = "Lightyear needs reconnecting. Do it on the web (Settings → Keys), then sync here."
    const val SCHEDULE = "Syncs automatically daily at 21:00 (London)."
    const val DEFAULT_LIMIT = 3
    fun synced(r: LightyearSyncResult?): String {
        val s = r?.sync ?: return "Lightyear synced."
        val base = "Synced ${s.accounts} account${if (s.accounts == 1) "" else "s"}, ${s.holdings} holding${if (s.holdings == 1) "" else "s"} and ${s.balances} balance${if (s.balances == 1) "" else "s"}."
        val errs = s.errors.orEmpty().filter { it.isNotBlank() }
        return if (errs.isEmpty()) base else "$base ${errs.size} warning${if (errs.size == 1) "" else "s"}: ${errs.first()}"
    }
    fun failure(e: ApiError): String = when (e) {
        is ApiError.RateLimited, is ApiError.QuotaReached -> e.message ?: "Daily Lightyear manual sync limit reached (3 per 24 hours)."
        is ApiError.SyncRunning -> e.message ?: "A Lightyear sync is already running."
        else -> "Lightyear sync failed: ${e.message}"
    }
}

fun lightyearNeedsReconnect(s: LightyearStatus?) = s != null && s.status == "needs_reconnect"
fun lightyearConnected(s: LightyearStatus?) = s != null && s.connected && s.status != "needs_reconnect"
fun lightyearLabel(s: LightyearStatus?) = when {
    s == null -> "Not set"
    lightyearNeedsReconnect(s) -> "Needs reconnect"
    s.connected -> "Connected"
    else -> "Not connected"
}
fun lightyearMaxPerDay(s: LightyearStatus?) = s?.manualSync?.maxPer24h ?: LightyearMessages.DEFAULT_LIMIT
fun lightyearRemaining(s: LightyearStatus?) = (s?.manualSync?.remaining ?: LightyearMessages.DEFAULT_LIMIT).coerceAtLeast(0)
fun lightyearCanSync(s: LightyearStatus?) = lightyearConnected(s) && lightyearRemaining(s) > 0
fun lightyearButtonLabel(s: LightyearStatus?, syncing: Boolean) =
    if (syncing) "Syncing…" else "Sync Lightyear (${lightyearRemaining(s)} of ${lightyearMaxPerDay(s)} left today)"

class LightyearViewModel(private val repo: RushifyRepository) : CachedViewModel<LightyearStatus>() {
    val sync = MutableStateFlow(LightyearSyncUi())
    override suspend fun readCache() = repo.lightyearCached()
    override suspend fun fetch() = repo.lightyear()

    /** Manual sync only; never called automatically (the server syncs at 21:00 London). `onDone` lets the caller refresh the dashboard. */
    fun syncNow(onDone: () -> Unit = {}) {
        if (sync.value.syncing) return
        viewModelScope.launch {
            sync.value = LightyearSyncUi(syncing = true)
            try {
                val r = repo.lightyearSyncNow()
                sync.value = LightyearSyncUi(message = LightyearMessages.synced(r))
                onDone()
                refresh()
            } catch (e: ApiError) {
                sync.value = LightyearSyncUi(message = LightyearMessages.failure(e), failed = true)
                refresh()
            }
        }
    }
}

/** Lightyear's manual sync, shown on Sync next to Monzo. Connecting is web-only. */
@Composable
fun LightyearSyncCard(vm: LightyearViewModel, onSynced: () -> Unit) {
    val s by vm.state.collectAsState()
    val sync by vm.sync.collectAsState()
    val l = s.data?.value
    RCard(Modifier.testTag("broker_LIGHTYEAR")) {
        Text("Lightyear", color = RColors.Text, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        if (l == null) { Muted(if (s.error != null) "Could not load Lightyear status." else "Loading Lightyear…"); return@RCard }
        Text(lightyearLabel(l), color = if (lightyearConnected(l)) RColors.Gain else RColors.Warn, fontSize = 13.sp, modifier = Modifier.testTag("lightyear_status"))
        if (lightyearConnected(l)) {
            Muted("${Fmt.plural(l.holdingsCount, "holding")} · ${Fmt.plural(l.balanceRows, "balance")} · last synced ${l.lastSyncedAt?.let { Fmt.stamp(it) } ?: "never"}. ${LightyearMessages.SCHEDULE}")
        }
        l.lastError?.takeIf { it.isNotBlank() }?.let { Spacer(Modifier.height(6.dp)); Banner(it, RColors.Loss) }
        if (lightyearNeedsReconnect(l)) Muted(LightyearMessages.NEEDS_RECONNECT, Modifier.testTag("lightyear_reconnect"))
        else if (!l.connected) Muted(LightyearMessages.NOT_CONNECTED, Modifier.testTag("lightyear_connect_hint"))
        Spacer(Modifier.height(8.dp))
        Button(onClick = { vm.syncNow(onSynced) }, enabled = lightyearCanSync(l) && !sync.syncing, modifier = Modifier.testTag("lightyear_sync")) {
            Text(lightyearButtonLabel(l, sync.syncing))
        }
        sync.message?.let { Spacer(Modifier.height(8.dp)); Banner(it, if (sync.failed) RColors.Loss else RColors.Accent, Modifier.testTag("lightyear_message")) }
    }
}
