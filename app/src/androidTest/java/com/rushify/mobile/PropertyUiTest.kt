package com.rushify.mobile

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertTextContains
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.rushify.mobile.data.AppJson
import com.rushify.mobile.data.Me
import com.rushify.mobile.data.PropertyCalc
import com.rushify.mobile.ui.Dest
import com.rushify.mobile.ui.LocalHideBalances
import com.rushify.mobile.ui.MoreScreen
import com.rushify.mobile.ui.PropertyFmt
import com.rushify.mobile.ui.PropertyRules
import com.rushify.mobile.ui.PropertyScreen
import com.rushify.mobile.ui.PropertySim
import com.rushify.mobile.ui.PropertyViewModel
import com.rushify.mobile.ui.RushifyTheme
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * Property (Beta): the More entry and its gate, and every state and control of the Property screen and its add/edit form.
 * Real view model + repository + Retrofit against an in-process MockWebServer: no live server, no external UK APIs.
 */
@RunWith(AndroidJUnit4::class)
class PropertyUiTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var env: DeviceEnv

    private val list = fixture("property_list.json")
    private val calcJson = fixture("property_calc.json")
    private val calc = AppJson.decodeFromString(PropertyCalc.serializer(), calcJson)
    private val third = """{"id":"home_3","name":"Third","postcode":"M1 1AE","address_line":"","uprn":null,"property_type":"flat","purchase_price":100000.0,"purchase_date":"2024-01","deposit":10000.0,"mortgage_term_years":25,"annual_interest_rate":4.5,"monthly_overpayment":0.0,"is_interest_only":false}"""

    @Before fun setUp() { env = DeviceEnv(); env.signedIn() }
    @After fun tearDown() = env.close()

    // ---- helpers ----
    private fun has(t: String, sub: Boolean = false) = rule.onAllNodesWithText(t, substring = sub).fetchSemanticsNodes().isNotEmpty()
    private fun waitText(t: String, sub: Boolean = false) = rule.waitUntil(10_000) { has(t, sub) }
    private fun gone(t: String, sub: Boolean = false) = assertFalse("'$t' should not be shown", has(t, sub))
    private fun tagged(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun waitTag(tag: String) = rule.waitUntil(10_000) { tagged(tag) }
    private fun click(tag: String) {
        waitTag(tag)
        runCatching { rule.onNodeWithTag(tag).performScrollTo() }     // dialogs and dropdowns have nothing to scroll
        rule.onNodeWithTag(tag).performClick()
    }
    private fun caption(text: String) = waitFor(5_000) { runCatching { rule.onNodeWithTag("property_view_caption").assertTextContains(text, substring = true) }.isSuccess }
    private fun type(tag: String, text: String) { waitTag(tag); rule.onNodeWithTag(tag).performScrollTo().performTextClearance(); rule.onNodeWithTag(tag).performTextInput(text) }
    private fun waitFor(ms: Long = 10_000, cond: () -> Boolean) = rule.waitUntil(ms, cond)
    /** Merged tests run several independent checks on one screen: a failure is rethrown naming the section (the control or panel). */
    private fun <T> section(name: String, block: () -> T): T = try { block() } catch (t: Throwable) { throw AssertionError("[$name] ${t.message}", t) }
    private fun posted(prefix: String) = env.written.filter { it.startsWith(prefix) }

    private fun routes(listJson: String = list, calcBody: () -> String = { calcJson }) {
        env.route("GET", "/api/property") { env.ok(listJson) }
        env.route("POST", "/api/property/calculate") { env.ok(calcBody()) }
        env.route("POST", "/api/property/active") { env.ok(fixture("property_active.json")) }
        env.route("GET", "/api/property/lookup/OX116GS") { env.ok(fixture("property_lookup.json")) }
    }

    private fun show(hidden: Boolean = false, onBack: () -> Unit = {}, onSynced: () -> Unit = {}): PropertyViewModel {
        val vm = PropertyViewModel(env.repo)
        rule.setContent { RushifyTheme { CompositionLocalProvider(LocalHideBalances provides hidden) { PropertyScreen(vm, onBack, onSynced) } } }
        return vm
    }

    private fun showLoaded(hidden: Boolean = false, onBack: () -> Unit = {}, onSynced: () -> Unit = {}): PropertyViewModel {
        routes(); val vm = show(hidden, onBack, onSynced); waitTag("property_address"); return vm
    }

    // ================================================================ More entry and the gate

    private fun more(beta: Boolean, onOpen: (Dest) -> Unit = {}) {
        env.session.logout(); env.session.saveLogin("t", Me(id = 2, username = "someone", role = "user", propertyBetaEnabled = beta))
        rule.setContent { RushifyTheme { MoreScreen(env.session, false, {}, false, {}, false, false, {}, true, {}, {}, onOpen, 0) } }
    }

    @Test fun propertyRowShowsWithGreenBetaBadgeOpensThePropertyAndFollowsTheSessionGate() {
        var opened: Dest? = null
        more(beta = true) { opened = it }
        section("row and beta badge") {
            waitTag("menu_Property"); waitText("Property")
            // The row is one clickable, so its children only exist in the unmerged tree.
            waitFor(3_000) { rule.onAllNodes(hasTestTag("beta_badge"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithTag("menu_Property").assertTextContains("Beta", substring = true)
        }
        section("tapping the row opens Property") { click("menu_Property"); waitFor(3_000) { opened == Dest.Property } }
        section("gate follows the session live") { env.session.setPropertyBeta(false); waitFor(3_000) { !tagged("menu_Property") } }
    }


    @Test fun propertyRowIsHiddenWhenTheServerFlagIsFalse() {
        more(beta = false)
        waitText("Holdings"); assertFalse(tagged("menu_Property")); assertTrue(rule.onAllNodes(hasTestTag("beta_badge"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    @Test fun adminLabelAloneDoesNotShowPropertyUnlessTheServerSaysSo() {
        env.session.logout(); env.session.saveLogin("t", Me(id = 2, username = "boss", role = "admin", propertyBetaEnabled = false))
        rule.setContent { RushifyTheme { MoreScreen(env.session, false, {}, false, {}, false, false, {}, true, {}, {}, {}, 0) } }
        waitText("Admin account"); assertFalse(tagged("menu_Property"))
    }

    // ================================================================ states

    @Test fun loadingStateShowsAMessageThenTheContent() {
        env.route("GET", "/api/property") { env.ok(list).setBodyDelay(1_200, TimeUnit.MILLISECONDS) }
        env.route("POST", "/api/property/calculate") { env.ok(calcJson) }
        show()
        waitTag("property_loading"); waitText("Loading official Land Registry equity data…")
        waitTag("property_address"); assertFalse(tagged("property_loading"))
    }

    @Test fun forbidden403ShowsTheNotEnabledMessageAndNoData() {
        env.route("GET", "/api/property") { env.ok("""{"detail":"Property Beta is not enabled for your account."}""", 403) }
        show()
        waitTag("property_forbidden"); waitText(PropertyRules.FORBIDDEN)
        assertFalse(tagged("property_sync_dashboard")); assertFalse(tagged("property_add_home")); assertFalse(tagged("property_error"))
        assertEquals(0, env.count("POST", "/api/property/calculate"))
    }

    @Test fun serverErrorShowsTryAgainAndRetryLoads() {
        var fail = true
        env.route("GET", "/api/property") { if (fail) env.ok("""{"detail":"Land Registry is down"}""", 500) else env.ok(list) }
        env.route("POST", "/api/property/calculate") { env.ok(calcJson) }
        show()
        waitTag("property_error"); waitText("Land Registry is down"); waitText("Try again")
        fail = false
        rule.onNodeWithTag("property_error").performScrollTo(); rule.onAllNodesWithText("Try again")[0].performClick()
        waitTag("property_address"); assertFalse(tagged("property_error"))
    }

    @Test fun emptyStateExplainsAndOffersAddYourHome() {
        routes(listJson = """{"active_property_id":null,"properties":[]}""")
        show()
        waitTag("property_empty"); waitText("Track Your Home Equity"); waitText("+ Add Your Home")
        assertEquals(0, env.count("POST", "/api/property/calculate"))
        assertFalse(tagged("property_sync_dashboard"))
        click("property_add_empty"); waitTag("property_form"); waitText("Add a home")
    }

    // ================================================================ overview content

    @Test fun loadedOverviewShowsHeaderBannerStatsSoldRecordSalesHistoryMilestonesAttributionPortfolioAndAddChip() {
        showLoaded()
        section("header: title, beta badge, location subtitle") {
            waitText("UK Property Equity"); waitTag("property_beta_badge"); waitText("Beta")
            rule.onNodeWithTag("property_subtitle").assertTextContains("My Home: 12 Example Road Didcot, OX11 6GS • South East")
        }
        section("address banner: UPRN and HPI month") {
            rule.onNodeWithTag("property_uprn").assertTextContains("UPRN: 100120012345")
            waitText("Official HPI: 2026-10 (Vale of White Horse)")
        }
        section("four stat cards") {
            val s = calc.results!!.summary
            rule.onNodeWithTag("stat_valuation").performScrollTo(); waitText(PropertyFmt.gbp(s.currentValuation)); waitText("Purchase: £300,000 (2022-01)")
            waitText("${PropertyFmt.signedGbp(s.valuationChangeGbp)} (${PropertyFmt.signedPct(s.valuationChangePct)})")
            rule.onNodeWithTag("stat_mortgage").performScrollTo(); waitText(PropertyFmt.gbp(s.currentMortgageBalance)); waitText("${PropertyFmt.gbp(s.principalPaidOff)} paid down"); waitText("Repayment: £1,334 / mo")
            rule.onNodeWithTag("stat_equity").performScrollTo(); waitText(PropertyFmt.gbp(s.currentEquity)); waitText("${PropertyFmt.signedGbp(s.netEquityGain)} profit"); waitText("Original Cash Deposit: £60,000")
            rule.onNodeWithTag("stat_ltv").performScrollTo(); waitText(PropertyFmt.pct(s.currentLtv)); waitText("Competitive Tier (60-75%)"); waitText("At Purchase: 80.0% LTV")
        }
        section("land registry sold record banner") {
            rule.onNodeWithTag("property_sales_record").performScrollTo()
            waitText("Official Land Registry Sold Record Found"); waitText("£300,000 on 14 Jan 2022"); waitText("Freehold • semi-detached")
            waitText("capital growth since last sale", sub = true)
        }
        section("sales history button, dialog and Close") {
            click("property_sales_history_btn")
            waitTag("property_sales_dialog"); waitText("Land Registry Price Paid Sales History")
            waitTag("sale_0"); waitTag("sale_1"); waitText("14 Jan 2022  ·  £300,000"); waitText("3 Aug 2015  ·  £245,000")
            click("property_sales_close"); waitFor(3_000) { !tagged("property_sales_dialog") }
        }
        section("milestones") {
            rule.onNodeWithTag("property_milestones").performScrollTo()
            listOf(90, 85, 80, 75, 60).forEach { waitTag("milestone_$it") }
            rule.onNodeWithTag("milestone_75").assertTextContains("Achieved", substring = true)
            rule.onNodeWithTag("milestone_60").assertTextContains("Not yet", substring = true)
            waitTag("milestone_next"); waitText("Next: 60% LTV (Lowest Market Rates). Pay down", sub = true)
        }
        section("attribution (four parts)") {
            rule.onNodeWithTag("property_attribution").performScrollTo()
            listOf("attr_growth", "attr_principal", "attr_deposit", "attr_interest").forEach { waitTag(it) }
            waitText("1. Market price appreciation"); waitText("2. Mortgage capital paid off"); waitText("3. Initial cash deposit"); waitText("4. Mortgage interest paid to date")
        }
        section("portfolio toggle: totals, per-home rows, hides again") {
            assertFalse(tagged("property_portfolio"))
            click("property_portfolio_toggle")
            waitTag("property_portfolio"); waitText("Full Property Portfolio Overview")
            val p = calc.portfolio
            waitText(PropertyFmt.gbp(p.totalValuation)); waitText(PropertyFmt.gbp(p.totalMortgage)); waitText(PropertyFmt.gbp(p.totalEquity)); waitText("2 / 3")
            waitText("Combined assets across 2 homes · Portfolio LTV: ${PropertyFmt.pct(p.portfolioLtv)}")
            waitTag("portfolio_item_home_1"); waitTag("portfolio_item_home_2")
            click("property_portfolio_toggle"); waitFor(3_000) { !tagged("property_portfolio") }
        }
        section("Add Home chip shows the count and opens the form") {
            waitText("Add Home (2/3)")
            click("property_add_home"); waitTag("property_form"); waitText("Add a home")
        }
    }

    @Test fun chartTapMovesTheReadoutViewSelectorSwitchesViewsAndOverpaymentPresetsDriveTheResults() {
        showLoaded()
        rule.onNodeWithTag("property_chart_card").performScrollTo()
        section("tapping the chart moves the readout") {
            waitTag("property_readout")
            val last = calc.results!!.timeSeries.last().date
            rule.onNodeWithTag("property_readout").assertTextContains(last, substring = true)
            rule.onNodeWithContentDescription("Property equity chart").performTouchInput { click(Offset(width * 0.5f, height / 2f)) }
            waitFor(3_000) { !(runCatching { rule.onNodeWithTag("property_readout").assertTextContains(last, substring = true) }.isSuccess) }
        }
        section("view selector: Historical, Projection, Overpayment") {
            caption("Month by month actuals")
            assertFalse(tagged("property_overpay_panel"))
            click("view_Projection"); caption("5-year future projection")
            waitTag("property_readout")
            click("view_Overpayment"); caption("Overpayment early payoff"); waitTag("property_overpay_panel")
            click("view_Historical"); waitFor(3_000) { !tagged("property_overpay_panel") }
        }
        section("overpayment presets and amount field") {
            click("view_Overpayment")
            waitTag("overpay_results")
            val p = calc.property!!; val r = calc.results!!
            fun expect(amount: Double) = PropertyFmt.gbp(PropertySim.simulate(r, p.annualInterestRate, p.isInterestOnly, amount).interestSaved)
            rule.onNodeWithTag("overpay_input").assertTextContains("200"); waitText(expect(200.0))
            click("overpay_preset_500"); waitText(expect(500.0)); rule.onNodeWithTag("overpay_input").assertTextContains("500")
            click("overpay_preset_50"); waitText(expect(50.0)); click("overpay_preset_100"); waitText(expect(100.0))
            type("overpay_input", "350"); waitText(expect(350.0))
            type("overpay_input", "0"); waitText("£0"); waitText("Time saved"); waitText("0y 0m")
        }
    }


    @Test fun uprnNotSetIsExplained() {
        val noUprn = calcJson.replace("\"uprn\":\"100120012345\"", "\"uprn\":null")
        routes(calcBody = { noUprn }); show(); waitTag("property_uprn")
        waitFor(5_000) { runCatching { rule.onNodeWithTag("property_uprn").assertTextContains("UPRN: Not set", substring = true) }.isSuccess }
    }

    @Test fun noSoldRecordMeansNoBannerAndNoSalesHistoryButton() {
        val none = calcJson.replace("\"has_record\":true", "\"has_record\":false")
        routes(calcBody = { none }); show(); waitTag("property_address")
        assertFalse(tagged("property_sales_record")); assertFalse(tagged("property_sales_history_btn"))
    }

    @Test fun hideBalancesMasksAmountsAndHidesTheChart() {
        showLoaded(hidden = true)
        waitText("Charts are hidden while balances are hidden.")
        assertFalse(has(PropertyFmt.gbp(calc.results!!.summary.currentValuation)))
        rule.onNodeWithTag("stat_valuation").performScrollTo(); waitText("••••")
    }

    // ================================================================ chart and overpayment

    @Test fun contractOverpaymentLoadedFromTheHomeSeedsTheCalculator() {
        val seeded = calcJson.replace("\"monthly_overpayment\":0.0,\"is_interest_only\":false,\"chimnie_api_key\":null,", "\"monthly_overpayment\":275.0,\"is_interest_only\":false,\"chimnie_api_key\":null,")
        routes(calcBody = { seeded }); show(); waitTag("property_address")
        click("view_Overpayment"); waitTag("overpay_input"); rule.onNodeWithTag("overpay_input").assertTextContains("275")
    }

    // ================================================================ switcher, portfolio, cap

    @Test fun homeChipsAreListedAndSwitchingSetsActiveThenCalculatesThatHome() {
        routes()
        env.route("POST", "/api/property/calculate") { env.ok(if (env.written.last().contains("home_2")) calcJson.replace("My Home", "Rental Flat").replace("\"id\":\"home_1\"", "\"id\":\"home_2\"") else calcJson) }
        show(); waitTag("home_home_1"); waitTag("home_home_2"); waitText("My Home"); waitText("Rental Flat")
        click("home_home_2")
        waitFor { posted("POST /api/property/active").any { it.contains("home_2") } }
        waitFor { posted("POST /api/property/calculate").any { it.contains("\"property_id\":\"home_2\"") } }
    }

    @Test fun tappingAHomeInThePortfolioSwitchesToIt() {
        showLoaded()
        click("property_portfolio_toggle"); click("portfolio_item_home_2")
        waitFor { posted("POST /api/property/active").any { it.contains("home_2") } }
        waitFor(5_000) { !tagged("property_portfolio") }
    }

    @Test fun atThreeHomesAddIsRefusedWithTheCapMessageAndNoForm() {
        routes(listJson = list.trimEnd().removeSuffix("]}") + ",$third]}")
        show(); waitTag("property_address")
        waitText("Add Home (3/3)"); waitTag("property_cap_note"); waitText(PropertyRules.CAP_MESSAGE)
        click("property_add_home")
        waitTag("property_action_error")
        assertFalse(tagged("property_form")); assertEquals(0, posted("POST /api/property {").size)
    }

    // ================================================================ sync buttons

    @Test fun syncToDashboardPostsShowsTheServerMessageNotifiesTheDashboardAndShowsAFailure() {
        env.route("POST", "/api/property/home_1/sync-dashboard") { env.ok(fixture("property_sync_dashboard.json")) }
        var synced = false
        showLoaded(onSynced = { synced = true })
        section("success: posts, server message, notifies the dashboard") {
            click("property_sync_dashboard")
            waitTag("property_sync_message"); waitText("✓ Successfully synced My Home to your dashboard.")
            assertEquals(1, env.count("POST", "/api/property/home_1/sync-dashboard")); waitFor(3_000) { synced }
        }
        section("failure is shown") {
            env.route("POST", "/api/property/home_1/sync-dashboard") { env.ok("""{"detail":"Property not found"}""", 404) }
            click("property_sync_dashboard")
            waitText("Failed to sync to dashboard: Property not found")
        }
    }


    @Test fun syncLiveDataRecalculatesTheActiveHome() {
        showLoaded()
        assertEquals(1, env.count("POST", "/api/property/calculate"))
        click("property_sync_live"); waitFor { env.count("POST", "/api/property/calculate") == 2 }
        assertTrue(posted("POST /api/property/calculate").last().contains("\"property_id\":\"home_1\""))
    }

    @Test fun refreshFailureKeepsTheLastDataOnScreenWithAWarning() {
        var fail = false
        env.route("GET", "/api/property") { if (fail) env.ok("""{"detail":"boom"}""", 500) else env.ok(list) }
        env.route("POST", "/api/property/calculate") { env.ok(calcJson) }
        show(); waitTag("property_address")
        fail = true; click("property_sync_live")
        waitTag("property_refresh_error"); waitText("Could not refresh: boom"); assertTrue(tagged("property_address"))
    }

    // ================================================================ remove

    @Test fun removeAsksFirstCancelSendsNothingConfirmDeletes() {
        env.route("DELETE", "/api/property/home_1") { env.ok("""{"active_property_id":null,"properties":[]}""") }
        showLoaded()
        click("property_remove"); waitText("Remove property?"); waitText("Are you sure you want to remove \"My Home\"? It will no longer appear on your property page.")
        click("property_delete_cancel"); waitFor(3_000) { !has("Remove property?") }
        assertEquals(0, env.count("DELETE", "/api/property/home_1"))
        click("property_remove"); click("property_delete_ok")
        waitFor { env.count("DELETE", "/api/property/home_1") == 1 }
    }

    @Test fun removingTheLastHomeLeavesTheEmptyState() {
        var gone = false
        env.route("GET", "/api/property") { env.ok(if (gone) """{"active_property_id":null,"properties":[]}""" else list) }
        env.route("POST", "/api/property/calculate") { env.ok(calcJson) }
        env.route("DELETE", "/api/property/home_1") { gone = true; env.ok("""{"active_property_id":null,"properties":[]}""") }
        show(); waitTag("property_address")
        click("property_remove"); click("property_delete_ok")
        waitTag("property_empty")
    }

    // ================================================================ settings (edit) form

    @Test fun settingsFormPrefillsCancelsBacksOutSavesTheEditAndRemovesFromInside() {
        env.route("POST", "/api/property") { env.ok(list) }
        env.route("DELETE", "/api/property/home_1") { env.ok(list) }
        var backed = false
        showLoaded(onBack = { backed = true })
        section("prefill from the stored values and address lookup") {
            click("property_settings")
            waitTag("property_form"); waitText("Property settings")
            rule.onNodeWithTag("pf_name").assertTextContains("My Home"); rule.onNodeWithTag("pf_postcode").assertTextContains("OX11 6GS")
            rule.onNodeWithTag("pf_address").assertTextContains("12 Example Road Didcot"); rule.onNodeWithTag("pf_uprn").assertTextContains("100120012345")
            rule.onNodeWithTag("pf_price").assertTextContains("300000"); rule.onNodeWithTag("pf_date").assertTextContains("2022-01"); rule.onNodeWithTag("pf_deposit").assertTextContains("60000")
            rule.onNodeWithTag("pf_rate").assertTextContains("4.5"); rule.onNodeWithTag("pf_term").assertTextContains("25"); rule.onNodeWithTag("pf_overpay").assertTextContains("0")
            waitTag("pf_lookup_status"); waitText("3 registered addresses found.")
            waitTag("pf_delete")
        }
        section("Cancel closes the form without writing") { click("pf_cancel"); waitFor(3_000) { !tagged("property_form") }; assertEquals(0, posted("POST /api/property {").size) }
        section("back chevron closes only the form, then leaves the screen") {
            click("property_settings"); waitTag("property_form"); rule.onNodeWithTag("back").performClick(); waitFor(3_000) { !tagged("property_form") }
            assertFalse("back from the form must only close the form", backed); assertEquals(0, posted("POST /api/property {").size)
            rule.onNodeWithTag("back").performClick(); waitFor(3_000) { backed }
        }
        section("saving an edit sends the id and every field, closes the form and recalculates") {
            click("property_settings"); waitTag("property_form")
            type("pf_name", "Dream House"); type("pf_price", "310000"); type("pf_overpay", "150"); click("pf_interest_only")
            click("pf_save")
            waitFor { posted("POST /api/property {").size == 1 }
            val body = posted("POST /api/property {").single()
            assertTrue(body, body.contains("\"id\":\"home_1\"")); assertTrue(body, body.contains("\"name\":\"Dream House\"")); assertTrue(body, body.contains("\"purchase_price\":310000.0"))
            assertTrue(body, body.contains("\"monthly_overpayment\":150.0")); assertTrue(body, body.contains("\"is_interest_only\":true")); assertTrue(body, body.contains("\"purchase_date\":\"2022-01\""))
            assertTrue(body, body.contains("\"postcode\":\"OX11 6GS\"")); assertTrue(body, body.contains("\"deposit\":60000.0"))
            waitFor { !tagged("property_form") }; waitFor { env.count("POST", "/api/property/calculate") >= 2 }
        }
        section("Remove from inside the form asks, then deletes") {
            click("property_settings"); click("pf_delete")
            waitText("Remove property?"); click("property_delete_ok")
            waitFor { env.count("DELETE", "/api/property/home_1") == 1 }
        }
    }


    // ================================================================ add form: validation, lookup, auto-fill

    private fun openAdd() {
        showLoaded(); click("property_add_home"); waitTag("property_form")
    }

    @Test fun addFormHasDefaultsRefusesEmptyPostcodeAndEveryLimitLocallyAndRejectsABadLookupPostcode() {
        openAdd()
        section("defaults and the next home name") {
            rule.onNodeWithTag("pf_name").assertTextContains("Home 3"); rule.onNodeWithTag("pf_price").assertTextContains("300000"); rule.onNodeWithTag("pf_date").assertTextContains("2022-01")
            rule.onNodeWithTag("pf_deposit").assertTextContains("60000"); rule.onNodeWithTag("pf_rate").assertTextContains("4.5"); rule.onNodeWithTag("pf_term").assertTextContains("25")
            assertFalse(tagged("pf_delete"))          // nothing to remove on a new home
            rule.onNodeWithTag("pf_save").assertIsEnabled()
        }
        section("empty postcode is refused locally") {
            click("pf_save")
            waitTag("pf_error"); waitTag("pf_err_postcode"); waitText("Postcode is required."); assertEquals(0, posted("POST /api/property {").size)
        }
        section("every server limit is checked before sending") {
            type("pf_postcode", "NOPE"); type("pf_price", "500"); type("pf_date", "2999-01"); type("pf_deposit", "999999"); type("pf_rate", "30"); type("pf_term", "41"); type("pf_overpay", "-5")
            click("pf_save")
            listOf("postcode", "price", "date", "deposit", "rate", "term", "overpay").forEach { waitTag("pf_err_$it") }
            waitText(PropertyRules.BAD_POSTCODE); waitText("Purchase price must be at least £1,000."); waitText("Interest rate must be between 0 and 25%."); waitText("Mortgage term must be between 1 and 40 years.")
            assertEquals(0, posted("POST /api/property {").size)
        }
        section("lookup with a bad postcode says so without calling the server") {
            type("pf_postcode", "12"); click("pf_lookup")
            waitTag("pf_lookup_error"); waitText(PropertyRules.BAD_POSTCODE)
            assertEquals(0, env.fullPaths.count { it.contains("/lookup/") })
        }
    }


    private fun lookupJson(n: Int, withUprns: Boolean = true): String {
        val addr = (1..n).map { "$it High Street Didcot" }
        return """{"success":true,"postcode":"OX11 6GS","addresses":[${addr.joinToString(",") { "\"$it\"" }}],"property_details":{},"uprns":[${if (withUprns) addr.indices.joinToString(",") { "\"U${1000 + it}\"" } else ""}]}"""
    }
    private fun lookedUp(json: String = fixture("property_lookup.json")) {
        routes(); env.route("GET", "/api/property/lookup/OX116GS") { env.ok(json) }
        show(); waitTag("property_address"); click("property_add_home"); waitTag("property_form")
        type("pf_postcode", "ox11 6gs"); click("pf_lookup"); waitTag("pf_lookup_status")
    }

    @Test fun lookupChooserListsFiltersKeepsOriginalPositionPicksCollapsesAndChangeAddressReplacesTheSelection() {
        lookedUp(); waitText("3 registered addresses found.")
        section("lists the filter and every address, nothing selected, no UPRN list") {
            waitTag("pf_filter"); waitTag("pf_addresses"); waitTag("pf_addr_0"); waitTag("pf_addr_1"); waitTag("pf_addr_2"); waitText("Flat 2 14 Example Road Didcot")
            assertFalse(tagged("pf_selected")); assertFalse(tagged("pf_uprn_picker"))          // no separate UPRN list while addresses exist
        }
        section("filter with no match says so and clearing brings the list back") {
            type("pf_filter", "zzz"); waitTag("pf_no_match"); waitText("No address matches"); assertFalse(tagged("pf_addr_0"))
            rule.onNodeWithTag("pf_filter").performTextClearance(); waitFor(3_000) { tagged("pf_addr_0") && !tagged("pf_no_match") }
        }
        section("filter narrows by tokens in any order and case and keeps the original position") {
            type("pf_filter", "FLAT  road")
            waitFor(3_000) { !tagged("pf_addr_0") && !tagged("pf_addr_1") }; waitTag("pf_addr_2")
            click("pf_addr_2"); waitTag("pf_selected"); rule.onNodeWithTag("pf_selected_uprn").assertTextContains("UPRN: 100120012350")   // index 2 in the full list, not 0 in the filtered one
        }
        section("Change address reopens the list") {
            click("pf_change_address"); waitTag("pf_addresses"); waitTag("pf_filter"); assertFalse(tagged("pf_selected"))
            rule.onNodeWithTag("pf_filter").performTextClearance(); waitTag("pf_addr_1")
        }
        section("picking collapses the list into a selected card") {
            click("pf_addr_1")
            waitTag("pf_selected"); waitFor(3_000) { !tagged("pf_addresses") }
            assertFalse(tagged("pf_addr_0")); assertFalse(tagged("pf_addr_1")); assertFalse(tagged("pf_filter"))
            rule.onNodeWithTag("pf_selected_address").assertTextContains("12 Example Road Didcot"); rule.onNodeWithTag("pf_selected_uprn").assertTextContains("UPRN: 100120012345")   // matched by position
            rule.onNodeWithTag("pf_address").assertTextContains("12 Example Road Didcot"); rule.onNodeWithTag("pf_uprn").assertTextContains("100120012345")
            waitTag("pf_staged"); waitTag("pf_autofill")                                          // the completion record sits right under the card
        }
        section("another pick replaces the selection") {
            click("pf_change_address"); waitTag("pf_addresses"); waitTag("pf_filter"); assertFalse(tagged("pf_selected"))
            click("pf_addr_2"); waitTag("pf_selected")
            rule.onNodeWithTag("pf_selected_address").assertTextContains("Flat 2 14 Example Road Didcot"); rule.onNodeWithTag("pf_selected_uprn").assertTextContains("UPRN: 100120012350")
        }
    }

    @Test fun addressWithoutASoldRecordHasNoAutoFillWhileOneWithARecordAutoFillsAndTypedAddressKeepsTheCard() {
        env.route("POST", "/api/property") { env.ok(list) }
        lookedUp()
        section("address without a sold record shows no auto-fill") {
            click("pf_addr_0")
            waitFor { runCatching { rule.onNodeWithTag("pf_address").assertTextContains("10 Example Road Didcot") }.isSuccess }
            waitTag("pf_selected"); assertFalse(tagged("pf_sold_record")); assertFalse(tagged("pf_autofill")); assertFalse(tagged("pf_staged"))
        }
        section("sold record offers auto-fill that sets price, deposit, date") {
            click("pf_change_address"); waitTag("pf_addresses")
            click("pf_addr_2")                                                             // the flat, sold for £180,000 in May 2020
            waitTag("pf_sold_record"); waitText("Last sold £180,000 on 20 May 2020")
            click("pf_autofill")
            waitFor { runCatching { rule.onNodeWithTag("pf_price").assertTextContains("180000") }.isSuccess }
            rule.onNodeWithTag("pf_deposit").assertTextContains("36000"); rule.onNodeWithTag("pf_date").assertTextContains("2020-05")
        }
        section("typing in the address field after picking keeps the card and the form working") {
            click("pf_change_address"); waitTag("pf_addresses")
            click("pf_addr_1"); waitTag("pf_selected")
            type("pf_address", "My own address")
            rule.onNodeWithTag("pf_selected_address").assertTextContains("12 Example Road Didcot")
            click("pf_save"); waitFor { posted("POST /api/property {").size == 1 }
            assertTrue(posted("POST /api/property {").single().contains("\"address_line\":\"My own address\""))
        }
    }


    @Test fun moreThanSixAddressesShowSixAndTheNarrowHint() {
        lookedUp(lookupJson(9)); waitText("9 registered addresses found.")
        (0..5).forEach { waitTag("pf_addr_$it") }; assertFalse(tagged("pf_addr_6")); assertFalse(tagged("pf_addr_8"))
        waitTag("pf_filter_hint"); waitText("Showing 6 of 9: type a house number or street to narrow")
        type("pf_filter", "9 high"); waitFor(3_000) { tagged("pf_addr_8") && !tagged("pf_addr_0") }; assertFalse(tagged("pf_filter_hint"))
        click("pf_addr_8"); waitTag("pf_selected"); rule.onNodeWithTag("pf_selected_uprn").assertTextContains("UPRN: U1008")
    }

    @Test fun uprnOnlyLookupKeepsTheUprnListAndNoAddressChooser() {
        lookedUp("""{"success":true,"postcode":"OX11 6GS","addresses":[],"property_details":{},"uprns":["U1","U2"]}""")
        waitTag("pf_uprn_picker"); assertFalse(tagged("pf_filter")); assertFalse(tagged("pf_addresses"))
        click("pf_uprn_picker"); waitTag("pf_uprn_1"); rule.onNodeWithTag("pf_uprn_1").performClick()
        waitFor { runCatching { rule.onNodeWithTag("pf_uprn").assertTextContains("U2") }.isSuccess }
    }

    @Test fun lookupRateLimit429AndInvalid422ShowTheirMessages() {
        routes()
        env.route("GET", "/api/property/lookup/OX116GS") { env.ok("""{"detail":"Too many lookups. Please slow down."}""", 429) }
        show(); waitTag("property_address"); click("property_add_home"); waitTag("property_form")
        type("pf_postcode", "OX11 6GS"); click("pf_lookup")
        waitTag("pf_lookup_error"); waitText("Too many lookups. Please slow down.")
        env.route("GET", "/api/property/lookup/OX116GS") { env.ok("""{"detail":"Invalid UK postcode"}""", 422) }
        click("pf_lookup"); waitText("Invalid UK postcode")
    }

    @Test fun lookupWithNoAddressesTellsTheUserToTypeOne() {
        routes(); env.route("GET", "/api/property/lookup/OX116GS") { env.ok("""{"success":true,"postcode":"OX11 6GS","addresses":[],"property_details":{},"uprns":[]}""") }
        show(); waitTag("property_address"); click("property_add_home"); type("pf_postcode", "OX11 6GS"); click("pf_lookup")
        waitText("No registered addresses found for this postcode. Type the address below."); assertFalse(tagged("pf_addresses")); assertFalse(tagged("pf_filter"))
    }

    @Test fun propertyTypeChipsSelectExactlyOneAndAreSent() {
        env.route("POST", "/api/property") { env.ok(list) }
        openAdd(); type("pf_postcode", "OX11 6GS")
        PropertyRules.TYPES.forEach { (value, _) -> click("pf_type_$value") }
        click("pf_type_terraced"); click("pf_save")
        waitFor { posted("POST /api/property {").size == 1 }
        assertTrue(posted("POST /api/property {").single().contains("\"property_type\":\"terraced\""))
    }

    @Test fun addingAHomePostsWithoutAnIdThenSwitchesToTheNewHome() {
        val after = list.trimEnd().removeSuffix("]}") + ",$third]}"
        var created = false
        env.route("GET", "/api/property") { env.ok(if (created) after else list) }
        env.route("POST", "/api/property") { created = true; env.ok(after) }
        env.route("POST", "/api/property/calculate") { env.ok(calcJson) }
        env.route("POST", "/api/property/active") { env.ok(fixture("property_active.json")) }
        show(); waitTag("property_address"); click("property_add_home"); waitTag("property_form")
        type("pf_name", "Holiday Let"); type("pf_postcode", "m11ae"); type("pf_price", "150000"); type("pf_deposit", "0"); type("pf_date", "2024-03")
        click("pf_save")
        waitFor { posted("POST /api/property {").size == 1 }
        val body = posted("POST /api/property {").single()
        assertFalse(body, body.contains("\"id\"")); assertTrue(body, body.contains("\"postcode\":\"M1 1AE\"")); assertTrue(body, body.contains("\"deposit\":0.0")); assertTrue(body, body.contains("\"name\":\"Holiday Let\""))
        waitFor { posted("POST /api/property/active").any { it.contains("home_3") } }
        waitFor { !tagged("property_form") }; waitText("Add Home (3/3)")
    }

    @Test fun serverRefusalOnSaveIsShownAndTheFormKeepsWhatWasTyped() {
        env.route("POST", "/api/property") { env.ok("""{"detail":"Maximum limit of 3 properties reached. Remove an existing property to add another."}""", 400) }
        openAdd(); type("pf_name", "Kept name"); type("pf_postcode", "OX11 6GS"); click("pf_save")
        waitTag("pf_error"); waitText("Maximum limit of 3 properties reached.", sub = true)
        assertTrue(tagged("property_form")); rule.onNodeWithTag("pf_name").assertTextContains("Kept name"); rule.onNodeWithTag("pf_save").assertIsEnabled()
    }

    @Test fun interestOnlySwitchTogglesAndIsSent() {
        env.route("POST", "/api/property") { env.ok(list) }
        openAdd(); type("pf_postcode", "OX11 6GS"); click("pf_interest_only"); click("pf_save")
        waitFor { posted("POST /api/property {").size == 1 }
        assertTrue(posted("POST /api/property {").single().contains("\"is_interest_only\":true"))
    }

    // ================================================================ your own valuation ("Current valuation (£)")

    private val estimateNote = "Area estimate (UK House Price Index): £353,850. Enter your own figure to replace it."
    private fun noteWith(text: String) = waitFor(5_000) { runCatching { rule.onNodeWithTag("pf_valuation_note").assertTextContains(text) }.isSuccess }
    private fun valuationPosts() = posted("POST /api/property {")

    private fun showWithServer(fake: FakePropertyServer = FakePropertyServer(env)): FakePropertyServer {
        fake.install(); show(); waitTag("property_address"); return fake
    }

    @Test fun valuationFieldNoteFollowsWhatIsTypedAndTheResetButtonClearsIt() {
        showWithServer()
        section("editing with nothing typed: area estimate note, no reset button") {
            click("property_settings"); waitTag("property_form"); waitText("Current valuation (£)")
            noteWith(estimateNote); assertFalse(tagged("pf_use_estimate"))
        }
        section("typing a figure: own-figure note and the reset button appear") {
            type("pf_valuation", "450000")
            noteWith("Your figure. It is also used for this home on your Holdings page."); waitTag("pf_use_estimate"); waitText("Use automatic estimate")
            rule.onNodeWithTag("pf_valuation").assertTextContains("450000")
        }
        section("Use automatic estimate clears the field and brings the estimate note back") {
            click("pf_use_estimate")
            noteWith(estimateNote); waitFor { !tagged("pf_use_estimate") }
        }
        section("the note sits under the mortgage fields, in the form") {
            waitTag("pf_overpay"); waitTag("pf_valuation"); waitTag("pf_valuation_note"); waitTag("pf_interest_only")
        }
    }

    @Test fun addFormHasTheValuationFieldWithTheGenericNote() {
        showWithServer(); click("property_add_home"); waitTag("property_form")
        section("empty and new: generic note, no estimate figure, no button") {
            waitTag("pf_valuation"); noteWith("Leave empty to use the area estimate (UK House Price Index), or enter your own figure.")
            assertFalse(has("Area estimate (UK House Price Index):", sub = true)); assertFalse(tagged("pf_use_estimate"))
        }
        section("typing shows the own-figure note") { type("pf_valuation", "250000"); noteWith(PropertyRules.VALUATION_NOTE_OWN); waitTag("pf_use_estimate") }
    }

    @Test fun savingAFigureSendsItShowsYourValuationOnTheScreenAndReopensWithItThenClearingSendsNull() {
        val fake = showWithServer()
        section("before: the HPI estimate, no source caption") {
            waitText("£353,850"); assertFalse(tagged("stat_valuation_source"))
        }
        section("save sends the number, the screen shows it with the Your valuation caption") {
            click("property_settings"); waitTag("property_form"); type("pf_valuation", "450000"); click("pf_save")
            waitFor { valuationPosts().size == 1 }
            val body = valuationPosts().single()
            assertTrue(body, body.contains("\"valuation_override\":450000.0")); assertTrue(body, body.contains("\"id\":\"home_1\""))
            assertEquals(450000.0, fake.valuation!!, 0.0)
            waitFor { !tagged("property_form") }
            waitTag("stat_valuation_source"); rule.onNodeWithTag("stat_valuation_source").assertTextContains("Your valuation")
            waitText("£450,000")
        }
        section("reopening shows the stored figure and the own-figure note") {
            click("property_settings"); waitTag("property_form")
            waitFor { runCatching { rule.onNodeWithTag("pf_valuation").assertTextContains("450000") }.isSuccess }
            noteWith(PropertyRules.VALUATION_NOTE_OWN); waitTag("pf_use_estimate")
        }
        section("clearing with the button and saving sends an explicit null and the estimate returns") {
            click("pf_use_estimate"); click("pf_save")
            waitFor { valuationPosts().size == 2 }
            val body = valuationPosts().last()
            assertTrue(body, body.contains("\"valuation_override\":null"))
            assertNull(fake.valuation)
            waitFor { !tagged("property_form") }; waitFor { !tagged("stat_valuation_source") }
            waitText("£353,850")
        }
        section("a reopened form is empty again with the estimate note") {
            click("property_settings"); waitTag("property_form"); noteWith(estimateNote); assertFalse(tagged("pf_use_estimate"))
        }
    }

    @Test fun savingWithTheFieldEmptyAlwaysSendsAnExplicitNullNeverOmitsIt() {
        showWithServer(); click("property_settings"); waitTag("property_form"); click("pf_save")
        waitFor { valuationPosts().size == 1 }
        val body = valuationPosts().single()
        assertTrue(body, body.contains("\"valuation_override\":null"))
        // an add sends it too
        waitFor { !tagged("property_form") }; click("property_add_home"); waitTag("property_form"); type("pf_postcode", "SW1A 2AA"); click("pf_save")
        waitFor { valuationPosts().size == 2 }
        assertTrue(valuationPosts().last(), valuationPosts().last().contains("\"valuation_override\":null") && !valuationPosts().last().contains("\"id\""))
    }

    @Test fun invalidValuationShowsAnErrorUnderTheFieldAndSendsNothing() {
        showWithServer(); click("property_settings"); waitTag("property_form")
        section("text") { type("pf_valuation", "abc"); click("pf_save"); waitTag("pf_err_valuation"); waitText(PropertyRules.VALUATION_INVALID); waitTag("pf_error"); assertEquals(0, valuationPosts().size) }
        section("zero is not silently accepted") { type("pf_valuation", "0"); click("pf_save"); waitTag("pf_err_valuation"); assertEquals(0, valuationPosts().size) }
        section("negative") { type("pf_valuation", "-5"); click("pf_save"); waitTag("pf_err_valuation"); assertEquals(0, valuationPosts().size) }
        section("too large") { type("pf_valuation", "1000000001"); click("pf_save"); waitTag("pf_err_valuation"); waitText(PropertyRules.VALUATION_TOO_BIG); assertEquals(0, valuationPosts().size) }
        section("the form stays open, and fixing the figure saves") {
            assertTrue(tagged("property_form")); type("pf_valuation", "460000"); click("pf_save"); waitFor { valuationPosts().size == 1 }
            assertTrue(valuationPosts().single().contains("\"valuation_override\":460000.0"))
        }
    }

    @Test fun anOwnFigureFromTheServerIsShownInTheFormAndNoEstimateIsOffered() {
        showWithServer(FakePropertyServer(env, startValuation = 400000.0))
        section("caption on the screen") { waitTag("stat_valuation_source"); waitText("£400,000") }
        section("form prefilled with the figure; own-figure note") {
            click("property_settings"); waitTag("property_form"); waitFor { runCatching { rule.onNodeWithTag("pf_valuation").assertTextContains("400000") }.isSuccess }
            noteWith(PropertyRules.VALUATION_NOTE_OWN); waitTag("pf_use_estimate")
        }
        section("emptied by hand: the generic note (the server's figure is not the estimate), no button") {
            type("pf_valuation", ""); noteWith("Leave empty to use the area estimate (UK House Price Index), or enter your own figure."); waitFor { !tagged("pf_use_estimate") }
        }
    }

    @Test fun hideBalancesMasksTheEstimateInTheNote() {
        FakePropertyServer(env).install(); show(hidden = true); waitTag("property_address")
        click("property_settings"); waitTag("property_form"); waitTag("pf_valuation_note"); rule.onNodeWithTag("pf_valuation_note").performScrollTo().assertTextContains("••••", substring = true); assertFalse(has("353", sub = true))
    }

    @Test fun theFakeServerKeepsOnAbsentSetsOnNumberAndClearsOnNull() {
        val fake = FakePropertyServer(env); fake.install()
        fun post(json: String) = Thread { (java.net.URL(env.baseUrl + "/api/property").openConnection() as java.net.HttpURLConnection).apply { requestMethod = "POST"; doOutput = true; setRequestProperty("Content-Type", "application/json"); outputStream.use { it.write(json.toByteArray()) }; responseCode }.disconnect() }.also { it.start() }.join()
        post("""{"id":"home_1","name":"x"}"""); assertNull(fake.valuation)
        post("""{"id":"home_1","valuation_override":450000}"""); assertEquals(450000.0, fake.valuation!!, 0.0)
        post("""{"id":"home_1","name":"renamed"}"""); assertEquals("absent keeps it", 450000.0, fake.valuation!!, 0.0)
        post("""{"id":"home_1","valuation_override":null}"""); assertNull("null clears it", fake.valuation)
        post("""{"id":"home_1","valuation_override":0}"""); assertNull("zero is refused", fake.valuation)
    }
}
