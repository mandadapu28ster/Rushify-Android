package com.rushify.mobile.ui

import com.rushify.mobile.TestEnv
import com.rushify.mobile.data.Me
import com.rushify.mobile.fixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PropertyViewModelTest {
    private lateinit var env: TestEnv
    @Before fun setUp() { Dispatchers.setMain(Dispatchers.Unconfined); env = TestEnv(); env.signedIn() }
    @After fun tearDown() { env.shutdown(); Dispatchers.resetMain() }
    private fun <T> await(flow: StateFlow<T>, cond: (T) -> Boolean): T = runBlocking { withTimeout(6_000) { flow.first(cond) } }

    private val list = fixture("property_list.json")
    private val calc = fixture("property_calc.json")
    private val third = """{"id":"home_3","name":"Third","postcode":"M1 1AE","address_line":"","uprn":null,"property_type":"flat","purchase_price":100000.0,"purchase_date":"2024-01","deposit":10000.0,"mortgage_term_years":25,"annual_interest_rate":4.5,"monthly_overpayment":0.0,"is_interest_only":false}"""
    private fun routes(l: String = list, c: String = calc) {
        env.route("GET", "/api/property") { env.ok(l) }
        env.route("POST", "/api/property/calculate") { env.ok(c) }
        env.route("POST", "/api/property/active") { env.ok(fixture("property_active.json")) }
    }

    @Test fun loadsTheListThenCalculatesTheActiveHome() {
        routes(); val vm = PropertyViewModel(env.repo); vm.load()
        val s = await(vm.ui) { it.calc != null }
        assertTrue(s.hasProperties); assertEquals(2, s.count); assertEquals("home_1", s.calc!!.property!!.id); assertFalse(s.loading)
        assertTrue(env.written.single { it.startsWith("POST /api/property/calculate") }.contains("\"property_id\":\"home_1\""))
    }

    @Test fun noHomesShowsTheEmptyStateWithoutCalculating() {
        routes(l = """{"active_property_id":null,"properties":[]}""")
        val vm = PropertyViewModel(env.repo); vm.load()
        val s = await(vm.ui) { !it.loading }
        assertFalse(s.hasProperties); assertEquals(0, s.count); assertEquals(0, env.count("POST", "/api/property/calculate"))
    }

    @Test fun forbiddenIsItsOwnState() {
        env.route("GET", "/api/property") { env.ok("""{"detail":"Property Beta is not enabled for your account."}""", 403) }
        val vm = PropertyViewModel(env.repo); vm.load()
        val s = await(vm.ui) { it.forbidden }
        assertNull(s.error); assertFalse(s.loading)
    }

    @Test fun serverErrorIsAnErrorStateThatCanRetry() {
        env.route("GET", "/api/property") { env.ok("""{"detail":"boom"}""", 500) }
        val vm = PropertyViewModel(env.repo); vm.load()
        assertEquals("boom", await(vm.ui) { it.error != null }.error)
        routes(); vm.refresh()
        assertTrue(await(vm.ui) { it.calc != null }.hasProperties)
    }

    @Test fun switchingHomeSetsItActiveThenCalculatesIt() {
        routes(); val vm = PropertyViewModel(env.repo); vm.load(); await(vm.ui) { it.calc != null }
        vm.togglePortfolio(); assertTrue(vm.ui.value.portfolio)
        vm.switchHome("home_2")
        runBlocking { withTimeout(6_000) { while (env.count("POST", "/api/property/calculate") < 2) kotlinx.coroutines.delay(20) } }
        await(vm.ui) { !it.refreshing && !it.portfolio }
        assertTrue(env.written.any { it == "POST /api/property/active {\"active_property_id\":\"home_2\"}" })
        assertTrue(env.written.last { it.startsWith("POST /api/property/calculate") }.contains("home_2"))
    }

    @Test fun viewAndOverpaymentStateAndPresetsClamp() {
        routes(); val vm = PropertyViewModel(env.repo); vm.load(); await(vm.ui) { it.calc != null }
        assertEquals(PropertyView.Historical, vm.ui.value.view); vm.setView(PropertyView.Overpayment); assertEquals(PropertyView.Overpayment, vm.ui.value.view)
        assertEquals(200.0, vm.ui.value.overpayment, 0.0); vm.setOverpayment(500.0); assertEquals(500.0, vm.ui.value.overpayment, 0.0)
        vm.setOverpayment(-3.0); assertEquals(0.0, vm.ui.value.overpayment, 0.0)
    }

    @Test fun addIsBlockedAtThreeHomes() {
        routes(l = list.trimEnd().removeSuffix("]}") + ",$third]}")
        val vm = PropertyViewModel(env.repo); vm.load(); await(vm.ui) { it.calc != null }
        assertEquals(3, vm.ui.value.count)
        vm.openAdd()
        assertNull(vm.ui.value.form); assertEquals(PropertyRules.CAP_MESSAGE, vm.ui.value.actionError)
    }

    @Test fun savingANewHomeSendsEveryFieldThenShowsTheNewHome() {
        val one = list.trimEnd().let { it.substringBefore(",{\"id\":\"home_2\"") + "]}" }
        var created = false
        env.route("GET", "/api/property") { env.ok(if (created) list else one) }
        env.route("POST", "/api/property") { created = true; env.ok(list) }
        env.route("POST", "/api/property/calculate") { env.ok(calc) }
        env.route("POST", "/api/property/active") { env.ok(fixture("property_active.json")) }
        val vm = PropertyViewModel(env.repo); vm.load(); await(vm.ui) { it.calc != null && it.count == 1 }
        vm.openAdd(); assertEquals("Home 2", vm.ui.value.form!!.form.name)
        vm.edit { it.copy(postcode = "sw1a2aa", deposit = "0", price = "250000", date = "2024-03") }
        vm.save()
        await(vm.ui) { it.form == null && !it.refreshing && it.count == 2 }
        val body = env.written.single { it.startsWith("POST /api/property {") }
        assertTrue(body, body.contains("\"deposit\":0.0")); assertTrue(body, body.contains("\"postcode\":\"SW1A 2AA\"")); assertTrue(body, body.contains("\"purchase_date\":\"2024-03\"")); assertFalse(body, body.contains("\"id\""))
        assertTrue(env.written.any { it == "POST /api/property/active {\"active_property_id\":\"home_2\"}" })
    }

    @Test fun invalidFormSendsNothingAndKeepsTheFormOpen() {
        routes(); val vm = PropertyViewModel(env.repo); vm.load(); await(vm.ui) { it.calc != null }
        vm.openAdd(); vm.save()
        val f = vm.ui.value.form!!
        assertTrue(f.errors.containsKey("postcode")); assertNotNull(f.error); assertEquals(0, env.count("POST", "/api/property"))
    }

    @Test fun serverRefusalOnSaveIsShownInTheForm() {
        routes(); env.route("POST", "/api/property") { env.ok("""{"detail":"Maximum limit of 3 properties reached. Remove an existing property to add another."}""", 400) }
        val vm = PropertyViewModel(env.repo); vm.load(); await(vm.ui) { it.calc != null }
        vm.openAdd(); vm.edit { it.copy(postcode = "OX11 6GS") }; vm.save()
        val f = await(vm.ui) { it.form?.error != null && !it.form!!.saving }.form!!
        assertTrue(f.error!!, f.error!!.contains("Maximum limit of 3 properties"))
    }

    @Test fun lookupFillsTheListAndPicksAddressAndUprn() {
        routes(); env.route("GET", "/api/property/lookup/OX116GS") { env.ok(fixture("property_lookup.json")) }
        val vm = PropertyViewModel(env.repo); vm.load(); await(vm.ui) { it.calc != null }
        vm.openAdd(); vm.edit { it.copy(postcode = "ox11 6gs") }; vm.lookup()
        assertEquals(3, await(vm.ui) { it.form?.lookup?.result != null }.form!!.lookup.result!!.addresses.size)
        vm.pickAddress("12 Example Road Didcot")
        val f = vm.ui.value.form!!
        assertEquals("12 Example Road Didcot", f.form.addressLine); assertEquals("100120012345", f.form.uprn); assertNotNull(f.sold)
        vm.autoFill(); assertEquals("300000", vm.ui.value.form!!.form.price); assertEquals("60000", vm.ui.value.form!!.form.deposit)
    }

    @Test fun pickingCollapsesTheListFiltersResetAndChangeAddressReopensIt() {
        routes(); env.route("GET", "/api/property/lookup/OX116GS") { env.ok(fixture("property_lookup.json")) }
        val vm = PropertyViewModel(env.repo); vm.load(); await(vm.ui) { it.calc != null }
        vm.openAdd(); vm.edit { it.copy(postcode = "OX11 6GS") }; vm.lookup(); await(vm.ui) { it.form?.lookup?.result != null }
        vm.setFilter("example"); assertEquals("example", vm.ui.value.form!!.filter); assertNull(vm.ui.value.form!!.picked)
        vm.pickAddressAt(1)
        var f = vm.ui.value.form!!
        assertEquals("", f.filter); assertEquals("12 Example Road Didcot", f.picked!!.address); assertEquals("100120012345", f.picked!!.uprn); assertEquals("100120012345", f.form.uprn)
        vm.edit { it.copy(addressLine = "My own text") }                      // typing in the free-text field does not disturb the card
        f = vm.ui.value.form!!; assertEquals("My own text", f.form.addressLine); assertEquals("12 Example Road Didcot", f.picked!!.address)
        vm.changeAddress(); f = vm.ui.value.form!!; assertNull(f.picked); assertEquals("My own text", f.form.addressLine)
        vm.pickAddress("Flat 2 14 Example Road Didcot"); assertEquals("100120012350", vm.ui.value.form!!.picked!!.uprn)
        vm.lookup(); await(vm.ui) { it.form?.lookup?.result != null && it.form?.picked == null }   // a new lookup starts over
    }

    @Test fun lookupRejectsABadPostcodeLocallyAndShowsRateLimits() {
        routes(); val vm = PropertyViewModel(env.repo); vm.load(); await(vm.ui) { it.calc != null }
        vm.openAdd(); vm.edit { it.copy(postcode = "NOPE") }; vm.lookup()
        assertEquals(PropertyRules.BAD_POSTCODE, vm.ui.value.form!!.lookup.error); assertEquals(0, env.fullPaths.count { it.contains("/lookup/") })
        env.route("GET", "/api/property/lookup/OX116GS") { env.ok("""{"detail":"Too many lookups. Please slow down."}""", 429) }
        vm.edit { it.copy(postcode = "OX11 6GS") }; vm.lookup()
        assertEquals("Too many lookups. Please slow down.", await(vm.ui) { it.form?.lookup?.error?.startsWith("Too many") == true }.form!!.lookup.error)
    }

    @Test fun removeAsksThenDeletesThenReloads() {
        routes(); var deleted = false
        env.route("DELETE", "/api/property/home_1") { deleted = true; env.ok("""{"active_property_id":"home_2","properties":[]}""") }
        val vm = PropertyViewModel(env.repo); vm.load(); await(vm.ui) { it.calc != null }
        vm.requestDelete("home_1"); assertEquals("home_1", vm.ui.value.confirmDeleteId); assertEquals(0, env.count("DELETE", "/api/property/home_1"))
        vm.cancelDelete(); assertNull(vm.ui.value.confirmDeleteId); assertFalse(deleted)
        vm.requestDelete("home_1"); vm.confirmDelete()
        await(vm.ui) { deleted && !it.refreshing }
        assertEquals(1, env.count("DELETE", "/api/property/home_1"))
    }

    @Test fun syncToDashboardReportsTheServerMessageOrTheFailure() {
        routes(); env.route("POST", "/api/property/home_1/sync-dashboard") { env.ok(fixture("property_sync_dashboard.json")) }
        val vm = PropertyViewModel(env.repo); vm.load(); await(vm.ui) { it.calc != null }
        var done = false; vm.syncToDashboard { done = true }
        val s = await(vm.ui) { it.syncMessage != null }
        assertEquals("Successfully synced My Home to your dashboard.", s.syncMessage); assertFalse(s.syncFailed); assertTrue(done)
        env.route("POST", "/api/property/home_1/sync-dashboard") { env.ok("""{"detail":"Property not found"}""", 404) }
        vm.syncToDashboard()
        val f = await(vm.ui) { it.syncFailed }
        assertEquals("Failed to sync to dashboard: Property not found", f.syncMessage)
    }

    @Test fun sessionGateIsStoredFromMeAndClearedOnLogout() {
        assertFalse(env.session.current.propertyBeta)
        env.session.saveLogin("t", Me(id = 7, username = "u", propertyBetaEnabled = true)); assertTrue(env.session.current.propertyBeta)
        env.session.setPropertyBeta(false); assertFalse(env.session.current.propertyBeta)
        env.session.setPropertyBeta(true); env.session.logout(); assertFalse(env.session.current.propertyBeta)
    }
}
