@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.rushify.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rushify.mobile.data.ApiError
import com.rushify.mobile.data.PropertyAddressDetail
import com.rushify.mobile.data.PropertyCalc
import com.rushify.mobile.data.PropertyItem
import com.rushify.mobile.data.PropertyList
import com.rushify.mobile.data.PropertyLookup
import com.rushify.mobile.data.RushifyRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LookupUi(val loading: Boolean = false, val result: PropertyLookup? = null, val error: String? = null)

data class PropertyFormUi(
    val form: PropertyRules.Form,
    val errors: Map<String, String> = emptyMap(),
    val saving: Boolean = false,
    val error: String? = null,
    val lookup: LookupUi = LookupUi(),
    /** Sold record of the chosen registered address, offered for auto-fill. */
    val sold: PropertyAddressDetail? = null,
    /** Text typed into the address filter after a lookup. */
    val filter: String = "",
    /** The registered address the user picked, which collapses the list into a "selected home" card; null while choosing. */
    val picked: PropertyRules.AddressPick? = null,
)

data class PropertyUi(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val list: PropertyList? = null,
    val calc: PropertyCalc? = null,
    val error: String? = null,
    /** 403: the account is not enabled for the beta. */
    val forbidden: Boolean = false,
    val portfolio: Boolean = false,
    val view: PropertyView = PropertyView.Historical,
    val overpayment: Double = PropertyRules.DEFAULT_OVERPAYMENT,
    val syncing: Boolean = false,
    val syncMessage: String? = null,
    val syncFailed: Boolean = false,
    /** A failed switch or removal; the page stays on screen. */
    val actionError: String? = null,
    val form: PropertyFormUi? = null,
    val salesOpen: Boolean = false,
    val confirmDeleteId: String? = null,
) {
    val count get() = list?.properties?.size ?: 0
    val hasProperties get() = calc?.hasProperties == true && calc.property != null && calc.results != null
}

/** Live data only (valuations come from external UK sources), so nothing is cached: a failure shows an error with Try again. */
class PropertyViewModel(private val repo: RushifyRepository) : ViewModel() {
    val ui = MutableStateFlow(PropertyUi())
    private var started = false

    fun load() { if (!started) { started = true; refresh() } }

    /** Something else changed a home's figures (e.g. its value was edited on the Holdings page): the next time the screen opens it reloads, so it never shows a stale value. */
    fun invalidate() { started = false }

    /** The list, then the calculation for `target` (default: the active home). */
    fun refresh(target: String? = null) {
        viewModelScope.launch { reloadNow(target) }
    }

    private suspend fun reloadNow(target: String? = null) {
        ui.update { it.copy(refreshing = true, loading = it.calc == null, error = null, forbidden = false) }
        try {
            val list = repo.propertyList()
            if (list.properties.isEmpty()) {
                ui.update { it.copy(list = list, calc = null, loading = false, refreshing = false, portfolio = false) }
                return
            }
            val id = target?.takeIf { t -> list.properties.any { it.id == t } } ?: list.activePropertyId ?: list.properties.first().id
            val calc = repo.propertyCalculate(id)
            ui.update {
                val over = calc.property?.monthlyOverpayment?.takeIf { o -> o > 0 } ?: it.overpayment
                it.copy(list = list, calc = calc, loading = false, refreshing = false, overpayment = over)
            }
        } catch (e: ApiError) {
            ui.update { it.copy(loading = false, refreshing = false, forbidden = PropertyRules.isForbidden(e), error = if (PropertyRules.isForbidden(e)) null else PropertyRules.message(e)) }
        }
    }

    fun switchHome(id: String) {
        ui.update { it.copy(portfolio = false, actionError = null) }
        viewModelScope.launch {
            try { repo.propertySetActive(id) } catch (e: ApiError) { ui.update { it.copy(actionError = PropertyRules.message(e)) }; return@launch }
            reloadNow(id)
        }
    }

    fun togglePortfolio() = ui.update { it.copy(portfolio = !it.portfolio) }
    fun setView(v: PropertyView) = ui.update { it.copy(view = v) }
    fun setOverpayment(v: Double) = ui.update { it.copy(overpayment = max0(v)) }
    private fun max0(v: Double) = if (v.isNaN() || v < 0) 0.0 else v
    fun openSales(open: Boolean) = ui.update { it.copy(salesOpen = open) }

    // ---- sync to dashboard ----

    fun syncToDashboard(onDone: () -> Unit = {}) {
        val id = ui.value.calc?.property?.id ?: return
        if (ui.value.syncing) return
        viewModelScope.launch {
            ui.update { it.copy(syncing = true, syncMessage = null, syncFailed = false) }
            try {
                val r = repo.propertySyncDashboard(id)
                ui.update { it.copy(syncing = false, syncMessage = r.message.ifBlank { "Synced to dashboard successfully!" }) }
                onDone()
            } catch (e: ApiError) {
                ui.update { it.copy(syncing = false, syncFailed = true, syncMessage = "Failed to sync to dashboard: ${PropertyRules.message(e)}") }
            }
        }
    }

    // ---- remove ----

    fun requestDelete(id: String) = ui.update { it.copy(confirmDeleteId = id) }
    fun cancelDelete() = ui.update { it.copy(confirmDeleteId = null) }
    fun confirmDelete() {
        val id = ui.value.confirmDeleteId ?: return
        ui.update { it.copy(confirmDeleteId = null, actionError = null) }
        viewModelScope.launch {
            try { repo.propertyDelete(id) } catch (e: ApiError) {
                val msg = "Failed to remove property: ${PropertyRules.message(e)}"
                ui.update { s -> s.copy(actionError = msg, form = s.form?.copy(error = msg)) }
                return@launch
            }
            ui.update { it.copy(form = null) }
            reloadNow()
        }
    }

    // ---- add / edit form ----

    fun openAdd() {
        val s = ui.value
        if (!PropertyRules.canAdd(s.count)) { ui.update { it.copy(actionError = PropertyRules.CAP_MESSAGE) }; return }
        ui.update { it.copy(actionError = null, form = PropertyFormUi(PropertyRules.newForm(s.count))) }
    }

    fun openEdit() {
        val p = ui.value.calc?.property ?: return
        ui.update { it.copy(actionError = null, form = PropertyFormUi(PropertyRules.editForm(p))) }
        if (PropertyRules.isValidPostcode(p.postcode)) lookup()
    }

    fun closeForm() = ui.update { it.copy(form = null) }

    fun edit(change: (PropertyRules.Form) -> PropertyRules.Form) = ui.update { s -> s.copy(form = s.form?.let { it.copy(form = change(it.form), errors = emptyMap(), error = null) }) }

    fun lookup() {
        val f = ui.value.form?.form ?: return
        if (!PropertyRules.isValidPostcode(f.postcode)) {
            ui.update { s -> s.copy(form = s.form?.copy(lookup = LookupUi(error = PropertyRules.BAD_POSTCODE))) }
            return
        }
        if (ui.value.form?.lookup?.loading == true) return
        ui.update { s -> s.copy(form = s.form?.copy(lookup = LookupUi(loading = true), filter = "", picked = null)) }
        viewModelScope.launch {
            val res = try { Result.success(repo.propertyLookup(PropertyRules.compactPostcode(f.postcode))) } catch (e: ApiError) { Result.failure(e) }
            ui.update { s ->
                val l = res.fold({ r -> if (r.success) LookupUi(result = r) else LookupUi(error = r.error ?: "Lookup failed.") }, { e -> LookupUi(error = PropertyRules.message(e as ApiError)) })
                s.copy(form = s.form?.copy(lookup = l))
            }
        }
    }

    fun pickAddress(address: String) {
        val look = ui.value.form?.lookup?.result ?: return
        val i = look.addresses.indexOf(address)
        if (i >= 0) pickAddressAt(i)
    }

    /** Fills address + the UPRN at the same position, clears the filter and collapses the list into the selected card. */
    fun pickAddressAt(index: Int) = ui.update { s ->
        val fu = s.form ?: return@update s
        val look = fu.lookup.result ?: return@update s
        val pick = PropertyRules.pickAt(look, index) ?: return@update s
        s.copy(form = fu.copy(form = fu.form.copy(addressLine = pick.address, uprn = pick.uprn ?: fu.form.uprn), sold = pick.sold, picked = pick, filter = "", errors = emptyMap(), error = null))
    }

    fun setFilter(q: String) = ui.update { s -> s.copy(form = s.form?.copy(filter = q)) }

    /** "Change address": reopens the list (the typed or picked address stays until another is chosen). */
    fun changeAddress() = ui.update { s -> s.copy(form = s.form?.copy(picked = null, filter = "")) }

    fun pickUprn(uprn: String) = edit { it.copy(uprn = uprn) }

    fun autoFill() = ui.update { s ->
        val fu = s.form ?: return@update s
        val sold = fu.sold ?: return@update s
        s.copy(form = fu.copy(form = PropertyRules.autoFill(fu.form, sold), errors = emptyMap(), error = null))
    }

    /** [onValuationChanged] runs after a save that set, changed or cleared the user's own valuation: the server has then also changed the linked Holdings line, so the caller refreshes Home and Holdings. */
    fun save(onValuationChanged: () -> Unit = {}) {
        val fu = ui.value.form ?: return
        if (fu.saving) return
        when (val c = PropertyRules.validate(fu.form)) {
            is PropertyRules.Check.Errors -> ui.update { s -> s.copy(form = s.form?.copy(errors = c.byField, error = c.first)) }
            is PropertyRules.Check.Ok -> {
                ui.update { s -> s.copy(form = s.form?.copy(saving = true, errors = emptyMap(), error = null)) }
                viewModelScope.launch {
                    val before = ui.value.list?.properties?.mapNotNull { it.id }.orEmpty().toSet()
                    val saved = try { repo.propertySave(c.item) } catch (e: ApiError) {
                        ui.update { s -> s.copy(form = s.form?.copy(saving = false, error = "Failed to save property: ${PropertyRules.message(e)}")) }
                        return@launch
                    }
                    ui.update { it.copy(form = null) }
                    // The home the form was filled from: the calculated one (what Settings opened), else the list entry.
                    val shown = ui.value.calc?.property?.takeIf { it.id == fu.form.id } ?: ui.value.list?.properties?.firstOrNull { it.id == fu.form.id }
                    val old = shown?.valuationOverride
                    if (c.item.valuationOverride != old) onValuationChanged()
                    // A newly added home becomes the one shown; an edit stays on the same home.
                    val added = saved.properties.mapNotNull { it.id }.firstOrNull { it !in before }
                    val target = if (fu.form.isEdit) fu.form.id else added
                    if (added != null && !fu.form.isEdit) runCatching { repo.propertySetActive(added) }
                    reloadNow(target)
                }
            }
        }
    }
}

private val BetaPurple = Color(0xFFA78BFA)
private val Mortgage = Color(0xFFA78BFA)
private val Ltv = Color(0xFFF5B84B)
private val LineColors = listOf(Color(0xFF5AE8AC), Color(0xFF5AA9FF), Color(0xFFA78BFA))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PropertyScreen(vm: PropertyViewModel, onBack: () -> Unit, onDashboardSynced: () -> Unit = {}) {
    val s by vm.ui.collectAsState()
    LaunchedEffect(Unit) { vm.load() }
    val form = s.form
    SubScreen("Property", { if (vm.ui.value.form != null) vm.closeForm() else onBack() }, Modifier.testTag("property_screen")) {
        if (form != null) { PropertyForm(vm, form, s.calc, onDashboardSynced); return@SubScreen }
        PullToRefreshBox(isRefreshing = s.refreshing && s.calc != null, onRefresh = { vm.refresh() }, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PropertyHeader(s)
                when {
                    s.forbidden -> Banner(PropertyRules.FORBIDDEN, RColors.Warn, Modifier.testTag("property_forbidden"))
                    s.loading -> Column(Modifier.testTag("property_loading"), verticalArrangement = Arrangement.spacedBy(12.dp)) { Muted("Loading official Land Registry equity data…"); SkeletonCard(3); SkeletonCard(4) }
                    s.error != null && s.calc == null && s.list == null -> Column(Modifier.testTag("property_error")) { ErrorState(s.error!!) { vm.refresh() } }
                    s.list != null && s.list!!.properties.isEmpty() -> PropertyEmpty(vm)
                    s.error != null && !s.hasProperties -> Column(Modifier.testTag("property_error")) { ErrorState(s.error!!) { vm.refresh() } }
                    s.hasProperties -> PropertyBody(vm, s, onDashboardSynced)
                }
            }
        }
    }
    if (s.salesOpen) SalesDialog(s.calc?.salesRecord) { vm.openSales(false) }
    s.confirmDeleteId?.let { id ->
        val name = s.list?.properties?.firstOrNull { it.id == id }?.name ?: s.calc?.property?.name ?: "this property"
        AlertDialog(
            onDismissRequest = vm::cancelDelete,
            title = { Text("Remove property?") },
            text = { Text("Are you sure you want to remove \"$name\"? It will no longer appear on your property page.") },
            confirmButton = { TextButton(onClick = vm::confirmDelete, modifier = Modifier.testTag("property_delete_ok")) { Text("Remove") } },
            dismissButton = { TextButton(onClick = vm::cancelDelete, modifier = Modifier.testTag("property_delete_cancel")) { Text("Cancel") } },
            containerColor = RColors.Surface,
        )
    }
}

@Composable
private fun PropertyHeader(s: PropertyUi) {
    Column(Modifier.testTag("property_header")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("UK Property Equity", color = RColors.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(8.dp))
            Text("Beta", color = BetaPurple, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("property_beta_badge").clip(CircleShape).background(BetaPurple.copy(alpha = 0.16f)).padding(horizontal = 8.dp, vertical = 2.dp))
        }
        val p = s.calc?.property; val loc = s.calc?.location
        Muted(
            if (s.hasProperties && p != null && loc != null) "${p.name}: ${p.addressLine.ifBlank { loc.district }}, ${p.postcode} • ${loc.region}"
            else "Track and project your UK real estate equity backed by HM Land Registry & UK HPI",
            Modifier.testTag("property_subtitle"),
        )
    }
}

@Composable
private fun PropertyEmpty(vm: PropertyViewModel) {
    RCard(Modifier.testTag("property_empty")) {
        Text("Track Your Home Equity", color = RColors.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Muted("You don't have any properties linked to your account yet. Add your primary home or buy-to-let property to calculate live equity, mortgage amortisation and Land Registry price history.")
        Spacer(Modifier.height(10.dp))
        Muted("Official Land Registry: auto-fill previous sale prices and register your property by Ordnance Survey UPRN.")
        Muted("UK House Price Index: valuation growth indexed to your local authority and property type.")
        Muted("Dashboard sync: reflect your property's net equity in your net worth.")
        Spacer(Modifier.height(12.dp))
        Button(onClick = vm::openAdd, modifier = Modifier.testTag("property_add_empty")) { Text("+ Add Your Home") }
    }
}

@Composable
private fun PropertyBody(vm: PropertyViewModel, s: PropertyUi, onDashboardSynced: () -> Unit) {
    val calc = s.calc!!; val prop = calc.property!!; val res = calc.results!!
    val hide = LocalHideBalances.current
    fun m(v: Double?) = if (hide) Fmt.HIDDEN else PropertyFmt.gbp(v)
    fun sm(v: Double?) = if (hide) Fmt.HIDDEN else PropertyFmt.signedGbp(v)
    val sum = res.summary

    // Actions
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryButton({ vm.syncToDashboard(onDashboardSynced) }, enabled = !s.syncing, modifier = Modifier.testTag("property_sync_dashboard")) { Text(if (s.syncing) "Syncing…" else "Sync to Dashboard") }
        SecondaryButton({ vm.refresh(prop.id) }, enabled = !s.refreshing, modifier = Modifier.testTag("property_sync_live")) { Text(if (s.refreshing) "Syncing…" else "Sync Live Data") }
        SecondaryButton(vm::openEdit, modifier = Modifier.testTag("property_settings")) { Text("Settings") }
        SecondaryButton({ vm.requestDelete(prop.id ?: return@SecondaryButton) }, destructive = true, modifier = Modifier.testTag("property_remove")) { Text("Remove") }
    }
    s.syncMessage?.let { Banner(if (s.syncFailed) it else "✓ $it", if (s.syncFailed) RColors.Loss else RColors.Accent, Modifier.testTag("property_sync_message")) }
    s.actionError?.let { Banner(it, RColors.Loss, Modifier.testTag("property_action_error")) }
    s.error?.let { Banner("Could not refresh: $it", RColors.Warn, Modifier.testTag("property_refresh_error")) }

    // Switcher
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        s.list?.properties?.forEachIndexed { i, p ->
            Chip(p.name.ifBlank { "Home ${i + 1}" }, selected = p.id == prop.id && !s.portfolio, tag = "home_${p.id}") { p.id?.let(vm::switchHome) }
        }
        Chip(PropertyRules.addLabel(s.count), selected = false, tag = "property_add_home") { vm.openAdd() }
        Chip("Portfolio View", selected = s.portfolio, tag = "property_portfolio_toggle") { vm.togglePortfolio() }
    }
    if (!PropertyRules.canAdd(s.count)) Muted(PropertyRules.CAP_MESSAGE, Modifier.testTag("property_cap_note"))

    if (s.portfolio) PortfolioCard(vm, calc, ::m)

    // Address and HPI banner
    RCard(Modifier.testTag("property_address")) {
        Text(prop.name, color = RColors.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Muted("${prop.addressLine.ifBlank { calc.location?.district.orEmpty() }}, ${prop.postcode}")
        Spacer(Modifier.height(4.dp))
        if (!prop.uprn.isNullOrBlank()) Num("UPRN: ${prop.uprn}", Modifier.testTag("property_uprn"), color = RColors.Accent, size = 12)
        else Muted("UPRN: Not set (open Settings to select)", Modifier.testTag("property_uprn"))
        calc.hpiMeta?.let { Muted("Official HPI: ${it.latestMonth ?: "Latest"} (${it.regionName})", Modifier.padding(top = 4.dp)) }
    }

    // Land Registry sold record
    calc.salesRecord?.takeIf { it.hasRecord }?.let { sr ->
        RCard(Modifier.testTag("property_sales_record")) {
            Text("Official Land Registry Sold Record Found", color = RColors.Accent, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Num("${m(sr.lastSoldPrice)} on ${PropertyFmt.date(sr.lastSoldDate)}", bold = true)
            Muted("${sr.tenure ?: "Freehold"} • ${sr.propertyType ?: "Residential"}")
            sr.capitalGrowthSinceLastSale?.let { g ->
                Num("${sm(g)} (${PropertyFmt.signedPct(sr.capitalGrowthSinceLastSalePct)}) capital growth since last sale", color = if (g >= 0) RColors.Gain else RColors.Loss, size = 13)
            }
            if (sr.salesHistory.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                SecondaryButton({ vm.openSales(true) }, modifier = Modifier.testTag("property_sales_history_btn")) { Text("View Sales History (${sr.salesHistory.size})") }
            }
        }
    }

    // Four stat cards
    StatCard("stat_valuation", "Property Valuation", m(sum.currentValuation), RColors.Text, "${sm(sum.valuationChangeGbp)} (${PropertyFmt.signedPct(sum.valuationChangePct)})", "Purchase: ${m(sum.purchasePrice)} (${sum.purchaseDate})", caption = PropertyRules.USER_VALUATION_SOURCE.takeIf { sum.valuationSource == it })
    StatCard("stat_mortgage", "Mortgage Balance", m(sum.currentMortgageBalance), Mortgage, "${m(sum.principalPaidOff)} paid down", "Repayment: ${m(sum.totalMonthlyPayment)} / mo")
    StatCard("stat_equity", "Net Home Equity", m(sum.currentEquity), RColors.Gain, "${sm(sum.netEquityGain)} profit", "Original Cash Deposit: ${m(sum.deposit)}")
    StatCard("stat_ltv", "Current LTV Ratio", PropertyFmt.pct(sum.currentLtv), Ltv, propertyLtvTier(sum.currentLtv), "At Purchase: ${PropertyFmt.pct(sum.initialLtv)} LTV")

    ChartSection(vm, s, calc, prop)

    // LTV milestones
    RCard(Modifier.testTag("property_milestones")) {
        SectionTitle("UK Remortgaging LTV Milestones")
        Muted("Lower LTV unlocks cheaper interest rate bands with lenders. Current: ${PropertyFmt.pct(sum.currentLtv)}")
        Spacer(Modifier.height(6.dp))
        res.milestones.all.forEach { ms ->
            val ok = propertyMilestoneAchieved(sum.currentLtv, ms.threshold)
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics(mergeDescendants = true) {}.testTag("milestone_${ms.threshold}"), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (ok) RColors.Gain else RColors.Muted))
                Spacer(Modifier.width(10.dp))
                Text(ms.name, color = if (ok) RColors.Text else RColors.Muted, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Text(if (ok) "Achieved" else "Not yet", color = if (ok) RColors.Gain else RColors.Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        res.milestones.next?.let { n ->
            Spacer(Modifier.height(6.dp))
            Banner("Next: ${n.name}. Pay down ${m(n.reductionNeededGbp)} to reach it.", RColors.Warn, Modifier.testTag("milestone_next"))
        }
    }

    // Equity attribution
    val a = propertyAttribution(res.breakdown, sum.interestPaidToDate)
    RCard(Modifier.testTag("property_attribution")) {
        SectionTitle("Equity Attribution Breakdown")
        AttrRow("attr_growth", "1. Market price appreciation", m(res.breakdown.capitalGrowth), a.growth, RColors.Gain)
        AttrRow("attr_principal", "2. Mortgage capital paid off", m(res.breakdown.principalReduction), a.principal, Mortgage)
        AttrRow("attr_deposit", "3. Initial cash deposit", m(res.breakdown.initialDeposit), a.deposit, RColors.Accent)
        AttrRow("attr_interest", "4. Mortgage interest paid to date", m(sum.interestPaidToDate), a.interest, Ltv)
    }
}

@Composable
private fun StatCard(tag: String, title: String, value: String, color: Color, chip: String, foot: String, caption: String? = null) {
    RCard(Modifier.testTag(tag)) {
        Muted(title)
        Num(value, color = color, size = 26, bold = true)
        caption?.let { Muted(it, Modifier.testTag("${tag}_source")) }
        Num(chip, color = RColors.Muted, size = 12)
        Muted(foot)
    }
}

@Composable
private fun AttrRow(tag: String, label: String, value: String, pct: Double, color: Color) {
    Column(Modifier.testTag(tag)) { WeightBar(label, "$value · ${PropertyFmt.pct(pct)}", (pct / 100).toFloat(), color) }
}

@Composable
private fun PortfolioCard(vm: PropertyViewModel, calc: PropertyCalc, m: (Double?) -> String) {
    val p = calc.portfolio
    RCard(Modifier.testTag("property_portfolio")) {
        SectionTitle("Full Property Portfolio Overview")
        Muted("Combined assets across ${p.propertyCount} homes · Portfolio LTV: ${PropertyFmt.pct(p.portfolioLtv)}")
        Spacer(Modifier.height(6.dp))
        Stat("Total Valuation", m(p.totalValuation))
        Stat("Total Mortgage Debt", m(p.totalMortgage), color = Mortgage)
        Stat("Total Net Equity", m(p.totalEquity), color = RColors.Gain)
        Stat("Tracked Homes", "${p.propertyCount} / ${p.maxProperties}", color = Ltv)
        Spacer(Modifier.height(6.dp))
        p.items.forEach { it ->
            Row(Modifier.fillMaxWidth().clickable { vm.switchHome(it.id) }.padding(vertical = 8.dp).testTag("portfolio_item_${it.id}"), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(it.name, color = RColors.Text, fontSize = 15.sp); Muted("${it.postcode} · LTV ${PropertyFmt.pct(it.ltv)}") }
                Column(horizontalAlignment = Alignment.End) { Num(m(it.equity), color = RColors.Gain, bold = true); Muted("of ${m(it.valuation)}") }
            }
        }
    }
}

@Composable
private fun ChartSection(vm: PropertyViewModel, s: PropertyUi, calc: PropertyCalc, prop: PropertyItem) {
    val res = calc.results!!
    val hide = LocalHideBalances.current
    fun m(v: Double?) = if (hide) Fmt.HIDDEN else PropertyFmt.gbp(v)
    val sim = remember(res, prop.annualInterestRate, prop.isInterestOnly, s.overpayment) { PropertySim.simulate(res, prop.annualInterestRate, prop.isInterestOnly, s.overpayment) }
    val series = remember(s.view, calc, sim) { PropertyCharts.series(s.view, calc, sim) }
    RCard(Modifier.testTag("property_chart_card")) {
        SectionTitle("Home Equity Progression")
        Muted(when (s.view) {
            PropertyView.Historical -> "Month by month actuals"
            PropertyView.Projection -> "5-year future projection at +3% p.a."
            PropertyView.Overpayment -> "Overpayment early payoff vs standard schedule"
        }, Modifier.testTag("property_view_caption"))
        Spacer(Modifier.height(8.dp))
        RSegmented(PropertyView.entries, s.view, { it.label }, vm::setView, tagPrefix = "view_")
        Spacer(Modifier.height(8.dp))
        if (hide) Muted("Charts are hidden while balances are hidden.")
        else if (series != null && series.labels.size >= 2) {
            var sel by remember(s.view, series.labels.size) { mutableStateOf<Int?>(series.labels.lastIndex) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) { series.lines.forEach { LegendDot(LineColors[it.third], it.first) } }
            LineChart(series.labels, series.lines.map { ChartLine(it.first, LineColors[it.third], it.second) }, sel, { sel = it }, description = "Property equity chart")
            sel?.let { i -> Num("${series.labels[i]}: " + series.lines.joinToString(" · ") { "${it.first} ${m(it.second.getOrNull(i)?.toDouble())}" }, Modifier.testTag("property_readout"), size = 12) }
        } else Muted("Not enough data to chart yet.")

        if (s.view == PropertyView.Overpayment) {
            Spacer(Modifier.height(12.dp))
            Column(Modifier.testTag("property_overpay_panel")) {
                Text("Overpayment Early Payoff Calculator", color = RColors.Text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Muted("Test how extra monthly repayments change your debt-free date and the interest you save.")
                Spacer(Modifier.height(8.dp))
                var text by remember(prop.id) { mutableStateOf(overText(s.overpayment)) }
                // Presets (and the loaded value) change the amount from outside the field.
                LaunchedEffect(s.overpayment) { if ((PropertyRules.parseMoney(text) ?: 0.0) != s.overpayment) text = overText(s.overpayment) }
                Field("Monthly overpayment (£)", text, { text = it; vm.setOverpayment(PropertyRules.parseMoney(it) ?: 0.0) }, "overpay_input", number = true)
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PropertyRules.OVERPAYMENT_PRESETS.forEach { amt -> Chip("£$amt", selected = s.overpayment == amt.toDouble(), tag = "overpay_preset_$amt") { vm.setOverpayment(amt.toDouble()) } }
                }
                Spacer(Modifier.height(10.dp))
                Column(Modifier.testTag("overpay_results")) {
                    Stat("Standard payoff", "${PropertyFmt.yearMonth(sim.standardPayoffDate)} (${PropertyFmt.months(sim.standardMonths)})")
                    Stat("With overpayments", "${PropertyFmt.yearMonth(sim.overpaidPayoffDate)} (${PropertyFmt.months(sim.overpaidMonths)})", color = RColors.Gain)
                    Stat("Time saved", "${sim.yearsSaved}y ${sim.remainingMonthsSaved}m")
                    Stat("Total interest saved", m(sim.interestSaved), color = RColors.Gain)
                }
            }
        }
    }
}

private fun overText(v: Double) = if (v == Math.floor(v)) v.toLong().toString() else v.toString()

@Composable
private fun SalesDialog(sr: com.rushify.mobile.data.PropertySalesRecord?, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        modifier = Modifier.testTag("property_sales_dialog"),
        title = { Text("Land Registry Price Paid Sales History") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                sr?.matchedAddress?.let { Muted(it) }
                sr?.salesHistory?.forEachIndexed { i, t ->
                    Column(Modifier.testTag("sale_$i")) {
                        Num("${PropertyFmt.date(t.date)}  ·  ${PropertyFmt.gbp(t.price)}", bold = true)
                        Muted("${t.tenure.orEmpty()} ${t.propertyType.orEmpty()}${if (t.newBuild) " · new build" else ""}".trim())
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose, modifier = Modifier.testTag("property_sales_close")) { Text("Close") } },
        containerColor = RColors.Surface,
    )
}

// ---------------------------------------------------------------- add / edit form

@Composable
private fun FieldE(label: String, value: String, onChange: (String) -> Unit, tag: String, errors: Map<String, String>, key: String, number: Boolean = false, hint: String? = null) {
    Column {
        Field(label, value, onChange, tag, number = number, hint = hint)
        errors[key]?.let { Text(it, color = RColors.Loss, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp).testTag("pf_err_$key")) }
    }
}

@Composable
private fun PropertyForm(vm: PropertyViewModel, fu: PropertyFormUi, calc: PropertyCalc?, onValuationChanged: () -> Unit) {
    val f = fu.form
    val priceInView = remember { BringIntoViewRequester() }
    // After picking an address the list collapses; scroll (animated) so the next field, the purchase price, is on screen. No keyboard.
    LaunchedEffect(fu.picked) { if (fu.picked != null) { kotlinx.coroutines.delay(50); priceInView.bringIntoView() } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp).testTag("property_form"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (f.isEdit) "Property settings" else "Add a home", color = RColors.Text, fontSize = 20.sp)
        fu.error?.let { Banner(it, RColors.Loss, Modifier.testTag("pf_error")) }
        FieldE("Property name / nickname", f.name, { v -> vm.edit { it.copy(name = v) } }, "pf_name", fu.errors, "name", hint = "e.g. My Home")
        FieldE("UK postcode", f.postcode, { v -> vm.edit { it.copy(postcode = v) } }, "pf_postcode", fu.errors, "postcode", hint = "e.g. OX11 6GS")
        SecondaryButton(vm::lookup, enabled = !fu.lookup.loading, modifier = Modifier.fillMaxWidth().testTag("pf_lookup")) { Text(if (fu.lookup.loading) "Looking up…" else "Look up addresses") }
        fu.lookup.error?.let { Banner(it, RColors.Warn, Modifier.testTag("pf_lookup_error")) }
        fu.lookup.result?.let { r ->
            Muted(if (r.addresses.isEmpty()) "No registered addresses found for this postcode. Type the address below." else "${r.addresses.size} registered addresses found.", Modifier.testTag("pf_lookup_status"))
            if (r.addresses.isNotEmpty()) {
                val pick = fu.picked
                if (pick != null) SelectedHome(pick, vm::changeAddress) else AddressChooser(r.addresses, fu.filter, vm::setFilter, vm::pickAddressAt)
            } else if (r.uprns.isNotEmpty()) PickerButton("pf_uprn_picker", "Choose matching UPRN", f.uprn, r.uprns, "pf_uprn_") { vm.pickUprn(r.uprns[it]) }
        }
        FieldE("Address line (or type your own)", f.addressLine, { v -> vm.edit { it.copy(addressLine = v) } }, "pf_address", fu.errors, "address")
        FieldE("Ordnance Survey UPRN (optional)", f.uprn, { v -> vm.edit { it.copy(uprn = v) } }, "pf_uprn", fu.errors, "uprn", number = true, hint = "e.g. 100120012345")
        fu.sold?.let { sd ->
            Column(Modifier.testTag("pf_staged"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Banner("Last sold ${PropertyFmt.gbp(sd.lastSoldPrice)} on ${PropertyFmt.date(sd.lastSoldDate)}", RColors.Accent, Modifier.testTag("pf_sold_record"))
                SecondaryButton(vm::autoFill, modifier = Modifier.fillMaxWidth().testTag("pf_autofill")) { Text("Auto-fill from Land Registry") }
            }
        }
        Text("Property type (HPI sub-index)", color = RColors.Muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PropertyRules.TYPES.forEach { (value, label) -> Chip(label, selected = f.propertyType == value, tag = "pf_type_$value") { vm.edit { it.copy(propertyType = value) } } }
        }
        Box(Modifier.bringIntoViewRequester(priceInView)) { FieldE("Purchase price (£)", f.price, { v -> vm.edit { it.copy(price = v) } }, "pf_price", fu.errors, "price", number = true) }
        FieldE("Purchase date (YYYY-MM)", f.date, { v -> vm.edit { it.copy(date = v) } }, "pf_date", fu.errors, "date", hint = "2022-01")
        FieldE("Cash deposit (£)", f.deposit, { v -> vm.edit { it.copy(deposit = v) } }, "pf_deposit", fu.errors, "deposit", number = true)
        FieldE("Interest rate (% p.a.)", f.rate, { v -> vm.edit { it.copy(rate = v) } }, "pf_rate", fu.errors, "rate", number = true)
        FieldE("Mortgage term (years)", f.term, { v -> vm.edit { it.copy(term = v) } }, "pf_term", fu.errors, "term", number = true)
        FieldE("Contract overpayment (£/month)", f.overpay, { v -> vm.edit { it.copy(overpay = v) } }, "pf_overpay", fu.errors, "overpay", number = true)
        ValuationField(vm, fu, calc)
        val tick = rememberTick()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Interest-only mortgage (capital paid at the end)", color = RColors.Text, fontSize = 15.sp, modifier = Modifier.weight(1f).padding(end = 12.dp))
            Switch(
                f.interestOnly, { tick(); vm.edit { s -> s.copy(interestOnly = it) } }, modifier = Modifier.testTag("pf_interest_only"),
                colors = SwitchDefaults.colors(checkedTrackColor = RColors.Accent, checkedThumbColor = RColors.Bg, uncheckedTrackColor = RColors.Variant, uncheckedThumbColor = RColors.Muted, uncheckedBorderColor = RColors.Hairline),
            )
        }
        Spacer(Modifier.height(4.dp))
        Button({ vm.save(onValuationChanged) }, enabled = !fu.saving, modifier = Modifier.fillMaxWidth().testTag("pf_save")) { Text(if (fu.saving) "Saving…" else if (f.isEdit) "Save changes" else "Add home") }
        SecondaryButton(vm::closeForm, modifier = Modifier.fillMaxWidth().testTag("pf_cancel")) { Text("Cancel") }
        if (f.isEdit) SecondaryButton({ f.id?.let(vm::requestDelete) }, destructive = true, modifier = Modifier.fillMaxWidth().testTag("pf_delete")) { Text("Remove this home") }
    }
}

/** "Current valuation (£)": the user's own figure; empty means the area estimate. The note and the reset button follow what is typed. */
@Composable
private fun ValuationField(vm: PropertyViewModel, fu: PropertyFormUi, calc: PropertyCalc?) {
    val f = fu.form
    val hide = LocalHideBalances.current
    Column {
        FieldE("Current valuation (£)", f.valuation, { v -> vm.edit { it.copy(valuation = v) } }, "pf_valuation", fu.errors, "valuation", number = true, hint = "Automatic area estimate")
        Muted(PropertyRules.valuationNote(f.valuation, f.isEdit, PropertyRules.estimateOf(calc), hide), Modifier.padding(top = 4.dp).testTag("pf_valuation_note"))
        if (f.valuation.isNotBlank()) SecondaryButton({ vm.edit { it.copy(valuation = "") } }, modifier = Modifier.padding(top = 6.dp).testTag("pf_use_estimate")) { Text(PropertyRules.USE_ESTIMATE) }
    }
}

/** After a lookup: a filter field and only the first few matches, so the form never fills with a long list. */
@Composable
private fun AddressChooser(addresses: List<String>, query: String, onQuery: (String) -> Unit, onPick: (Int) -> Unit) {
    val res = PropertyRules.filterAddresses(addresses, query)
    Field("Filter by house number or street", query, onQuery, "pf_filter")
    Column(Modifier.testTag("pf_addresses"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        res.visible.forEach { m ->
            RCard(Modifier.testTag("pf_addr_${m.index}"), onClick = { onPick(m.index) }) { Text(m.text, color = RColors.Text, fontSize = 15.sp) }
        }
        if (res.visible.isEmpty()) Muted(PropertyRules.NO_ADDRESS_MATCH, Modifier.testTag("pf_no_match"))
        PropertyRules.filterHint(res)?.let { Muted(it, Modifier.testTag("pf_filter_hint")) }
    }
}

/** The collapsed state after picking: the chosen home, its UPRN when matched, and a way back to the list. */
@Composable
private fun SelectedHome(pick: PropertyRules.AddressPick, onChange: () -> Unit) {
    RCard(Modifier.testTag("pf_selected")) {
        Text("Selected home", color = RColors.Muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Text(pick.address, color = RColors.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("pf_selected_address"))
        pick.uprn?.let { Muted("UPRN: $it", Modifier.testTag("pf_selected_uprn")) }
        TextButton(onChange, modifier = Modifier.testTag("pf_change_address")) { Text("Change address") }
    }
}

@Composable
private fun PickerButton(tag: String, title: String, current: String, options: List<String>, itemPrefix: String, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        SecondaryButton({ open = true }, modifier = Modifier.fillMaxWidth().testTag(tag)) { Text(if (current.isBlank()) title else "$title: $current", maxLines = 1) }
        DropdownMenu(open, { open = false }, containerColor = RColors.Elevated) {
            options.forEachIndexed { i, o -> DropdownMenuItem(text = { Text(o, color = RColors.Text) }, onClick = { open = false; onPick(i) }, modifier = Modifier.testTag("$itemPrefix$i")) }
        }
    }
}
