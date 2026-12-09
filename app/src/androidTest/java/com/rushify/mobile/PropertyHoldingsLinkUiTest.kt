package com.rushify.mobile

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.rushify.mobile.data.HoldingRow
import com.rushify.mobile.ui.DetailTarget
import com.rushify.mobile.ui.ManualForm
import com.rushify.mobile.ui.ManualFormHost
import com.rushify.mobile.ui.ManualRules
import com.rushify.mobile.ui.ManualViewModel
import com.rushify.mobile.ui.RushifyTheme
import java.time.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Holdings "Edit values" for a real-estate line, and its link to the Property page: a line synced from a home (symbol PROP_<id>, no opening date or amount)
 * says it is linked, is pre-filled so the server accepts the save, sends the home value with the opening date and amount, and opens on fresh figures.
 * Real view models and Retrofit against a MockWebServer (a stateful fake of the server's Property behaviour); no live server.
 */
@RunWith(AndroidJUnit4::class)
class PropertyHoldingsLinkUiTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var env: DeviceEnv
    private lateinit var fake: FakePropertyServer
    private lateinit var manual: ManualViewModel
    private var changed = 0; private var done = 0

    @Before fun setUp() { env = DeviceEnv(); env.signedIn(); fake = FakePropertyServer(env); fake.holdingHomeValue = 353850.0; fake.install() }
    @After fun tearDown() = env.close()

    private fun has(t: String, sub: Boolean = false) = rule.onAllNodesWithText(t, substring = sub).fetchSemanticsNodes().isNotEmpty()
    private fun tagged(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun waitTag(tag: String) = rule.waitUntil(10_000) { tagged(tag) }
    private fun waitText(t: String, sub: Boolean = false) = rule.waitUntil(10_000) { has(t, sub) }
    private fun click(tag: String) { waitTag(tag); runCatching { rule.onNodeWithTag(tag).performScrollTo() }; rule.onNodeWithTag(tag).performClick() }
    private fun type(tag: String, v: String) { waitTag(tag); val n = rule.onNodeWithTag(tag).performScrollTo(); n.performTextClearance(); n.performTextInput(v) }
    private fun fieldHas(tag: String, v: String) = rule.waitUntil(10_000) { runCatching { rule.onNodeWithTag(tag).assertTextContains(v) }.isSuccess }
    private fun <T> section(name: String, block: () -> T): T = try { block() } catch (t: Throwable) { throw AssertionError("[$name] ${t.message}", t) }
    private fun patches() = env.written.filter { it.startsWith("PATCH /api/portfolio/manual/5 ") }

    private fun open(symbol: String = "PROP_home_1", id: Int = 5) {
        manual = ManualViewModel(env.repo).also { it.today = { LocalDate.of(2026, 12, 9) } }
        val row = HoldingRow(ticker = symbol, instrumentName = "My Home", source = "manual", assetKind = "real_estate", manualHoldingId = id)
        rule.setContent { RushifyTheme { ManualFormHost(ManualForm.EditValues(DetailTarget(row, null, true)), manual, onDone = { done++ }, onBack = {}, onChanged = { changed++ }) } }
        waitTag("manual_form"); waitTag("f_home")
    }

    @Test fun aSyncedPropertyLineSaysItIsLinkedIsPrefilledAndSavesTheHomeValueWithOpeningDateAndAmount() {
        open()
        section("the linked note") { waitTag("linked_property_note"); rule.onNodeWithTag("linked_property_note").assertTextContains("Linked to your Property page: editing this updates the home there too") }
        section("opening date and amount are filled in from the home (purchase month, deposit) and say so") {
            fieldHas("f_opened", "2022-01-01"); fieldHas("f_opening", "60000"); waitTag("linked_prefill_note")
            fieldHas("f_home", "353850")
        }
        section("saving sends the new home value with opened_date and opening_value_gbp, and the server accepts it") {
            type("f_home", "520000"); click("form_save")
            rule.waitUntil(10_000) { patches().size == 1 }
            val w = patches().single()
            assertTrue(w, w.contains("\"home_value\":\"520000\"") && w.contains("\"opened_date\":\"2022-01-01\"") && w.contains("\"opening_value_gbp\":\"60000\"") && w.contains("\"save_mode\":\"update\""))
            rule.waitUntil(10_000) { changed == 1 && done == 1 }
            assertEquals("the Property valuation follows the Holdings edit", 520000.0, fake.valuation!!, 0.0)
            assertFalse(tagged("form_error"))
        }
    }

    @Test fun aLineThatAlreadyHasOpeningValuesKeepsThemAndIsNotPrefilled() {
        fake.holdingOpened = "2021-05-05"; fake.holdingOpening = "55000"
        open()
        waitTag("linked_property_note"); fieldHas("f_opened", "2021-05-05"); fieldHas("f_opening", "55000")
        assertFalse(tagged("linked_prefill_note"))
    }

    @Test fun anOrdinaryRealEstateLineHasNoNoteAndAsksNothingOfTheProperty() {
        env.routeBody("GET", "/api/portfolio/manual") { env.ok("""[{"id":5,"asset_kind":"real_estate","symbol":null,"label":"Holiday let","home_value":"200000","mortgage_balance":"0","currency":"GBP","opened_date":"2022-01-01","opening_value_gbp":"190000"}]""") }
        open(symbol = "NWRE.5")
        waitTag("f_home"); fieldHas("f_opened", "2022-01-01")
        assertFalse(tagged("linked_property_note")); assertFalse(tagged("linked_prefill_note"))
        assertEquals(0, env.count("GET", "/api/property"))
    }

    @Test fun withoutAReadablePropertyTheFormStillOpensAndAskForTheOpeningValuesBeforeSending() {
        env.routeBody("GET", "/api/property") { env.ok("""{"detail":"Property Beta is not enabled for your account."}""", 403) }
        open()
        waitTag("linked_property_note"); Thread.sleep(500)
        assertFalse(tagged("linked_prefill_note"))
        click("form_save"); waitTag("form_error"); waitText("Opened date and opening amount (GBP) are required.")
        assertEquals(0, patches().size)                    // the server would answer 400: nothing is sent
    }

    @Test fun theFormOpensOnFreshFiguresNotOnWhatAnEarlierLoadHeld() {
        manual = ManualViewModel(env.repo)
        manual.loadDetails(); rule.waitUntil(10_000) { manual.details.value.isNotEmpty() }          // an earlier load: 353850
        fake.holdingHomeValue = 475000.0                                                            // the Property page saved a valuation meanwhile
        val row = HoldingRow(ticker = "PROP_home_1", source = "manual", assetKind = "real_estate", manualHoldingId = 5)
        rule.setContent { RushifyTheme { ManualFormHost(ManualForm.EditValues(DetailTarget(row, null, true)), manual, onDone = {}, onBack = {}, onChanged = {}) } }
        waitTag("f_home"); fieldHas("f_home", "475000")
    }
}
