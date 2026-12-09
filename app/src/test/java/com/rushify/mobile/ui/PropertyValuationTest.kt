package com.rushify.mobile.ui

import com.rushify.mobile.TestEnv
import com.rushify.mobile.data.AppJson
import com.rushify.mobile.data.PropertyCalc
import com.rushify.mobile.data.PropertyItem
import com.rushify.mobile.data.PropertyList
import com.rushify.mobile.data.PropertyPayload
import com.rushify.mobile.fixture
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The user's own valuation: strict parsing, validation, the exact save body (number or explicit null, never omitted), the note text, and the linked Holdings line. */
class PropertyValuationLogicTest {
    private val today = LocalDate.of(2026, 12, 9)
    private val calc = AppJson.decodeFromString(PropertyCalc.serializer(), fixture("property_calc.json"))
    private val calcOwn = AppJson.decodeFromString(PropertyCalc.serializer(), fixture("property_calc_own.json"))
    private val list = AppJson.decodeFromString(PropertyList.serializer(), fixture("property_list.json"))
    private val good = PropertyRules.Form(name = "My Home", postcode = "ox116gs")
    private fun ok(f: PropertyRules.Form) = PropertyRules.validate(f, today) as PropertyRules.Check.Ok
    private fun errs(f: PropertyRules.Form) = (PropertyRules.validate(f, today) as PropertyRules.Check.Errors).byField

    // ---- strict parsing ----
    @Test fun positiveAmountsParse() {
        assertEquals(450000.0, PropertyRules.parseValuation("450000")!!, 0.0); assertEquals(450000.5, PropertyRules.parseValuation("450000.5")!!, 0.0)
        assertEquals(450000.0, PropertyRules.parseValuation(" £450,000 ")!!, 0.0); assertEquals(0.01, PropertyRules.parseValuation("0.01")!!, 0.0)
    }
    @Test fun anythingElseIsNullAndNeverSilentlyZero() {
        listOf("", " ", "abc", "0", "0.0", "-5", "+5", "1e3", "12d", "12f", "0x10", "NaN", "Infinity", "1.2.3", "1 000", "£", ".", ".5", "5.", "4,5,x").forEach { assertNull("'$it'", PropertyRules.parseValuation(it)) }
    }

    // ---- validation ----
    @Test fun emptyOrBlankValuationIsNullInTheItem() {
        assertNull(ok(good).item.valuationOverride); assertNull(ok(good.copy(valuation = "   ")).item.valuationOverride)
    }
    @Test fun aTypedFigureBecomesTheItemsValuation() {
        assertEquals(450000.0, ok(good.copy(valuation = "450000")).item.valuationOverride!!, 0.0)
        assertEquals(1_000_000_000.0, ok(good.copy(valuation = "1000000000")).item.valuationOverride!!, 0.0)
    }
    @Test fun invalidValuationIsRefusedWithAClearMessageAndNothingElseIsFlagged() {
        listOf("abc", "0", "-1", "1e3", "NaN").forEach { assertEquals("'$it'", mapOf("valuation" to PropertyRules.VALUATION_INVALID), errs(good.copy(valuation = it))) }
        assertEquals(mapOf("valuation" to PropertyRules.VALUATION_TOO_BIG), errs(good.copy(valuation = "1000000001")))
        assertEquals("Current valuation must be a positive amount, or leave it empty to use the area estimate.", PropertyRules.VALUATION_INVALID)
    }
    @Test fun valuationErrorsComeWithTheOtherFieldErrors() {
        assertEquals(setOf("name", "postcode", "valuation"), errs(PropertyRules.Form(valuation = "x")).keys)
    }

    // ---- the form is seeded from the stored value ----
    @Test fun editFormShowsTheStoredFigureOrNothing() {
        val h1 = list.properties[0]; val h2 = list.properties[1]
        assertEquals("", PropertyRules.editForm(h1).valuation); assertEquals("475000", PropertyRules.editForm(h2).valuation)
        assertEquals("", PropertyRules.newForm(0).valuation)
        assertEquals("450000.5", PropertyRules.editForm(h1.copy(valuationOverride = 450000.5)).valuation)
        assertEquals("", PropertyRules.editForm(h1.copy(valuationOverride = 0.0)).valuation)
    }
    @Test fun roundTripThroughTheFormKeepsTheFigure() {
        val h2 = list.properties[1]
        assertEquals(475000.0, ok(PropertyRules.editForm(h2).copy(name = h2.name, postcode = h2.postcode)).item.valuationOverride!!, 0.0)
    }

    // ---- the exact save body ----
    private fun body(i: PropertyItem) = PropertyPayload.of(i)
    @Test fun saveBodyAlwaysCarriesTheKeyAsANumberOrAnExplicitNull() {
        val num = body(ok(good.copy(valuation = "450000")).item)
        assertEquals(JsonPrimitive(450000.0), num["valuation_override"])
        val none = body(ok(good).item)
        assertTrue("key must be present", none.containsKey("valuation_override")); assertEquals(JsonNull, none["valuation_override"])
        assertTrue(Json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), none).contains("\"valuation_override\":null"))
        assertTrue(Json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), num).contains("\"valuation_override\":450000.0"))
    }
    @Test fun nullIsSentEvenThoughAppJsonDropsNullProperties() {
        // The reason PropertyPayload exists: encoding the item directly omits a null, which the server reads as "leave unchanged".
        val direct = AppJson.encodeToString(PropertyItem.serializer(), ok(good).item)
        assertFalse(direct, direct.contains("valuation_override"))
        assertTrue(AppJson.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), body(ok(good).item)).contains("\"valuation_override\":null"))
    }
    @Test fun saveBodyNeverSendsTheReadOnlyTimestampAndKeepsTheOtherFields() {
        val item = ok(PropertyRules.editForm(list.properties[1])).item.copy(valuationOverrideAt = "2026-12-01T09:30:00+00:00")
        val b = body(item)
        assertFalse(b.containsKey("valuation_override_at")); assertEquals(JsonPrimitive("home_2"), b["id"]); assertEquals(JsonPrimitive(450000.0), b["purchase_price"]); assertEquals(JsonPrimitive(475000.0), b["valuation_override"])
        assertEquals(JsonPrimitive(true), b["is_interest_only"]); assertEquals(JsonPrimitive("2023-06"), b["purchase_date"])
    }
    @Test fun newHomeBodyHasNoIdButStillHasTheValuationKey() {
        val b = body(ok(good).item)
        assertFalse(b.containsKey("id")); assertTrue(b.containsKey("valuation_override"))
    }

    // ---- model: the server's new keys decode, an old server's absence is null ----
    @Test fun newKeysDecodeAndAnOlderServerStillDecodes() {
        assertNull(list.properties[0].valuationOverride); assertEquals(475000.0, list.properties[1].valuationOverride!!, 0.0); assertEquals("2026-12-01T09:30:00+00:00", list.properties[1].valuationOverrideAt)
        assertEquals(400000.0, calcOwn.property!!.valuationOverride!!, 0.0); assertEquals("Your valuation", calcOwn.results!!.summary.valuationSource)
        val old = AppJson.decodeFromString(PropertyItem.serializer(), """{"id":"home_1","name":"x","postcode":"OX11 6GS"}""")
        assertNull(old.valuationOverride); assertNull(old.valuationOverrideAt)
    }

    // ---- the note under the field ----
    @Test fun noteWhileEditingAndEmptyShowsTheAreaEstimate() {
        val est = PropertyRules.estimateOf(calc); assertEquals(353850.0, est!!, 0.0)
        assertEquals("Area estimate (UK House Price Index): £353,850. Enter your own figure to replace it.", PropertyRules.valuationNote("", true, est))
        assertEquals("Area estimate (UK House Price Index): £353,850. Enter your own figure to replace it.", PropertyRules.valuationNote("  ", true, est))
    }
    @Test fun noteWhenAddingOrWithoutAnHpiEstimateIsTheGenericOne() {
        assertEquals(PropertyRules.VALUATION_NOTE_GENERIC, PropertyRules.valuationNote("", false, 353850.0))
        assertEquals(PropertyRules.VALUATION_NOTE_GENERIC, PropertyRules.valuationNote("", true, null))
        assertNull(PropertyRules.estimateOf(calcOwn)); assertNull(PropertyRules.estimateOf(null)); assertNull(PropertyRules.estimateOf(PropertyCalc()))
        assertEquals("Leave empty to use the area estimate (UK House Price Index), or enter your own figure.", PropertyRules.VALUATION_NOTE_GENERIC)
    }
    @Test fun noteWhenAFigureIsTypedIsAlwaysTheOwnFigureNote() {
        assertEquals("Your figure. It is also used for this home on your Holdings page.", PropertyRules.valuationNote("450000", true, 353850.0))
        assertEquals(PropertyRules.VALUATION_NOTE_OWN, PropertyRules.valuationNote("abc", false, null))
    }
    @Test fun hiddenBalancesMaskTheEstimateInTheNote() {
        val n = PropertyRules.valuationNote("", true, 353850.0, hidden = true)
        assertFalse(n, n.contains("353")); assertTrue(n, n.contains("••••"))
    }

    // ---- Holdings line linked to a home ----
    @Test fun linkedKeyOnlyForPropSymbols() {
        assertEquals("home_1", ManualRules.linkedPropertyKey("PROP_home_1")); assertEquals("home_12", ManualRules.linkedPropertyKey("PROP_home_12"))
        listOf(null, "", "VOD.L", "prop_home_1", "XPROP_1", "PROP_").forEach { assertNull("'$it'", ManualRules.linkedPropertyKey(it)) }
        assertEquals("Linked to your Property page: editing this updates the home there too", ManualRules.LINKED_NOTE)
    }
    @Test fun linkedDefaultsAreThePurchaseMonthAndTheDeposit() {
        val h = list.properties[0]
        assertEquals("2022-01-01" to "60000", ManualRules.linkedDefaults(h, today))
        assertEquals("2023-06-01" to "135000", ManualRules.linkedDefaults(list.properties[1], today))
        assertEquals("" to "60000", ManualRules.linkedDefaults(h.copy(purchaseDate = "2099-01"), today))        // never a future opening date
        assertEquals("" to "60000", ManualRules.linkedDefaults(h.copy(purchaseDate = "garbage"), today))
        assertEquals("2022-01-01" to "12500.5", ManualRules.linkedDefaults(h.copy(deposit = 12500.5), today))
    }
    @Test fun defaultsMakeALinesEditValidAndItSendsHomeValueWithOpeningDateAndAmount() {
        // A synced PROP_ line has no opened date or opening amount; the server answers 400 without them. With the defaults the body is complete.
        val synced = com.rushify.mobile.data.ManualHoldingOut(id = 5, assetKind = "real_estate", symbol = "PROP_home_1", label = "My Home", homeValue = java.math.BigDecimal("353850"), mortgageBalance = java.math.BigDecimal("212476.65"))
        var f = ManualRules.formFrom(synced)
        assertTrue(ManualRules.nonListedEdit(ManualRules.NonListedEdit(f, false, true), today) is Built.Err)
        val (d, v) = ManualRules.linkedDefaults(list.properties[0], today)
        f = f.copy(homeValue = "520000", openedDate = d, openingValue = v)
        val b = (ManualRules.nonListedEdit(ManualRules.NonListedEdit(f, false, true), today) as Built.Ok).body
        assertEquals("520000", b["home_value"]!!.let { (it as JsonPrimitive).content }); assertEquals("2022-01-01", (b["opened_date"] as JsonPrimitive).content); assertEquals("60000", (b["opening_value_gbp"] as JsonPrimitive).content)
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PropertyValuationViewModelTest {
    private lateinit var env: TestEnv
    @Before fun setUp() { Dispatchers.setMain(Dispatchers.Unconfined); env = TestEnv(); env.signedIn() }
    @After fun tearDown() { env.shutdown(); Dispatchers.resetMain() }
    private fun <T> await(flow: StateFlow<T>, cond: (T) -> Boolean): T = runBlocking { withTimeout(6_000) { flow.first(cond) } }
    private fun waitFor(cond: () -> Boolean) { val end = System.nanoTime() + 6_000_000_000L; while (!cond() && System.nanoTime() < end) Thread.sleep(10) }

    private val list = fixture("property_list.json")
    private val calc = fixture("property_calc.json")
    private fun routes(l: String = list, c: String = calc) {
        env.route("GET", "/api/property") { env.ok(l) }
        env.route("POST", "/api/property/calculate") { env.ok(c) }
        env.route("POST", "/api/property") { env.ok(l) }
    }
    private fun saves() = env.written.filter { it.startsWith("POST /api/property {") }
    private fun loaded(): PropertyViewModel { val vm = PropertyViewModel(env.repo); vm.load(); await(vm.ui) { it.calc != null }; return vm }

    @Test fun editingAHomeWithNoFigureStartsEmptyAndSavingSendsAnExplicitNull() {
        routes(); val vm = loaded(); vm.openEdit()
        assertEquals("", vm.ui.value.form!!.form.valuation)
        var changed = 0; vm.save { changed++ }
        await(vm.ui) { it.form == null }
        val b = Json.parseToJsonElement(saves().single().removePrefix("POST /api/property ")).jsonObject
        assertEquals(JsonNull, b["valuation_override"]); assertTrue(b.containsKey("valuation_override")); assertEquals(JsonPrimitive("home_1"), b["id"])
        assertEquals(0, changed)          // nothing changed on the server, so Home and Holdings are not refreshed
    }

    @Test fun typingAFigureSendsItAsANumberAndRefreshesHomeAndHoldings() {
        routes(); val vm = loaded(); vm.openEdit(); vm.edit { it.copy(valuation = "450000") }
        var changed = 0; vm.save { changed++ }
        waitFor { env.count("POST", "/api/property/calculate") >= 2 }
        val b = Json.parseToJsonElement(saves().single().removePrefix("POST /api/property ")).jsonObject
        assertEquals(JsonPrimitive(450000.0), b["valuation_override"]); assertEquals(1, changed)
        assertTrue(env.count("POST", "/api/property/calculate") >= 2)       // recalculated, so the screen shows the figure the server now uses
    }

    @Test fun clearingAnExistingFigureSendsNullAndCountsAsAChange() {
        val own = fixture("property_calc_own.json")
        routes(c = own); val vm = loaded(); vm.openEdit()
        assertEquals("400000", vm.ui.value.form!!.form.valuation)
        vm.edit { it.copy(valuation = "") }
        var changed = 0; vm.save { changed++ }
        await(vm.ui) { it.form == null }
        val b = Json.parseToJsonElement(saves().single().removePrefix("POST /api/property ")).jsonObject
        assertEquals(JsonNull, b["valuation_override"]); assertEquals(1, changed)      // an existing figure was cleared: that is a change
    }

    @Test fun anInvalidFigureSendsNothingAndKeepsTheFormOpenWithTheMessage() {
        routes(); val vm = loaded(); vm.openEdit(); vm.edit { it.copy(valuation = "abc") }
        var changed = 0; vm.save { changed++ }
        val f = vm.ui.value.form!!
        assertEquals(PropertyRules.VALUATION_INVALID, f.errors["valuation"]); assertEquals(PropertyRules.VALUATION_INVALID, f.error); assertEquals(0, saves().size); assertEquals(0, changed)
        vm.edit { it.copy(valuation = "0") }; vm.save { changed++ }; assertEquals(0, saves().size)
    }

    @Test fun invalidateMakesTheNextLoadReloadButNeverBeforeTheFirstOne() {
        routes(); val vm = PropertyViewModel(env.repo)
        vm.invalidate(); assertEquals(0, env.count("GET", "/api/property"))     // nothing loaded yet: nothing to do
        vm.load(); await(vm.ui) { it.calc != null }; assertEquals(1, env.count("GET", "/api/property"))
        vm.load(); assertEquals(1, env.count("GET", "/api/property"))           // already loaded and fresh: no request
        vm.invalidate(); vm.load(); waitFor { env.count("GET", "/api/property") == 2 }
        assertEquals(2, env.count("GET", "/api/property"))
        assertNotNull(vm.ui.value.calc)                                         // the old figures stay on screen while it reloads
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LinkedHoldingViewModelTest {
    private lateinit var env: TestEnv
    @Before fun setUp() { Dispatchers.setMain(Dispatchers.Unconfined); env = TestEnv(); env.signedIn() }
    @After fun tearDown() { env.shutdown(); Dispatchers.resetMain() }
    private fun <T> await(flow: StateFlow<T>, cond: (T) -> Boolean): T = runBlocking { withTimeout(6_000) { flow.first(cond) } }
    private fun manual(value: String) = """[{"id":5,"asset_kind":"real_estate","symbol":"PROP_home_1","label":"My Home","home_value":"$value","mortgage_balance":"212476.65","currency":"GBP"}]"""

    @Test fun freshLoadDropsWhatWasLoadedBeforeSoAFormNeverOpensOnAStaleValue() {
        var value = "353850"
        env.route("GET", "/api/portfolio/manual") { env.ok(manual(value)) }
        val vm = ManualViewModel(env.repo)
        vm.loadDetails(); assertEquals("353850", await(vm.details) { it.isNotEmpty() }.getValue(5).homeValue!!.toPlainString())
        value = "475000"                                                         // the Property page changed it meanwhile
        env.route("GET", "/api/portfolio/manual") { env.ok(manual(value)).also { Thread.sleep(150) } }
        vm.loadDetails(fresh = true)
        assertTrue("a fresh load starts from nothing", vm.details.value.isEmpty() || vm.details.value.getValue(5).homeValue!!.toPlainString() == "475000")
        assertEquals("475000", await(vm.details) { it.isNotEmpty() }.getValue(5).homeValue!!.toPlainString())
    }

    @Test fun linkedHomeIsLoadedOnlyForPropLines() {
        env.route("GET", "/api/property") { env.ok(fixture("property_list.json")) }
        val vm = ManualViewModel(env.repo)
        vm.loadLinkedHome("VOD.L"); assertNull(vm.linkedHome.value); assertEquals(0, env.count("GET", "/api/property"))
        vm.loadLinkedHome(null); assertNull(vm.linkedHome.value); assertEquals(0, env.count("GET", "/api/property"))
        vm.loadLinkedHome("PROP_home_2")
        assertEquals("Rental Flat", await(vm.linkedHome) { it != null }!!.name)
        vm.loadLinkedHome("VOD.L"); assertNull("moving to another line forgets the home", vm.linkedHome.value)
    }

    @Test fun anUnreadablePropertyListLeavesTheFormUsableWithoutDefaults() {
        env.route("GET", "/api/property") { env.ok("""{"detail":"Property Beta is not enabled for your account."}""", 403) }
        val vm = ManualViewModel(env.repo)
        vm.loadLinkedHome("PROP_home_1"); Thread.sleep(300); assertNull(vm.linkedHome.value)
    }

    @Test fun editValuesPatchesTheHomeValueWithOpeningDateAndAmountAndRefetchesDetails() {
        var patched: String? = null
        env.route("PATCH", "/api/portfolio/manual/5") { env.ok("{}") }
        env.route("GET", "/api/portfolio/manual") { env.ok(manual("520000")) }
        val vm = ManualViewModel(env.repo).also { it.today = { LocalDate.of(2026, 12, 9) } }
        val (d, v) = ManualRules.linkedDefaults(AppJson.decodeFromString(PropertyList.serializer(), fixture("property_list.json")).properties[0], LocalDate.of(2026, 12, 9))
        val f = ManualRules.NonListed(ManualKind.Property, label = "My Home", homeValue = "520000", mortgage = "212476.65", openedDate = d, openingValue = v)
        var done = 0
        vm.editValues(5, ManualRules.nonListedEdit(ManualRules.NonListedEdit(f, false, true), LocalDate.of(2026, 12, 9)), { done++ })
        await(vm.ui) { it.message != null }
        patched = env.written.single { it.startsWith("PATCH /api/portfolio/manual/5 ") }
        val b = Json.parseToJsonElement(patched.removePrefix("PATCH /api/portfolio/manual/5 ")).jsonObject
        assertEquals("520000", (b["home_value"] as JsonPrimitive).content); assertEquals("2022-01-01", (b["opened_date"] as JsonPrimitive).content); assertEquals("60000", (b["opening_value_gbp"] as JsonPrimitive).content)
        val end = System.nanoTime() + 3_000_000_000L; while (done == 0 && System.nanoTime() < end) Thread.sleep(10)
        assertEquals(1, done)
    }
}
