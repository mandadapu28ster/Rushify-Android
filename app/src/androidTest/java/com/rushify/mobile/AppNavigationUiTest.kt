package com.rushify.mobile

import android.Manifest
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rushify.mobile.data.Me
import com.rushify.mobile.ui.Dest
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The whole app, from MainActivity down: real AppRoot, real navigation, real view models, real Room cache,
 * talking to an in-process MockWebServer (the session is pointed at it; no live server is ever contacted).
 */
@RunWith(AndroidJUnit4::class)
class AppNavigationUiTest {
    @get:Rule val rule = createEmptyComposeRule()
    private lateinit var env: DeviceEnv
    private lateinit var container: AppContainer
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() {
        env = DeviceEnv()
        val app = ApplicationProvider.getApplicationContext<RushifyApp>()
        container = app.container
        // The notification permission sheet would otherwise open over the app after sign-in.
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        runBlocking { container.repo.wipeCache() }
        container.session.biometricLock = false
        container.session.hideBalances = false
        container.session.clearServer()
        routeEverything()
    }

    @After fun tearDown() {
        scenario?.close()
        container.session.clearServer()
        runBlocking { container.repo.wipeCache() }
        env.close()
    }

    // ---- helpers ----
    private fun has(t: String, sub: Boolean = false) = rule.onAllNodesWithText(t, substring = sub).fetchSemanticsNodes().isNotEmpty()
    private fun waitText(t: String, sub: Boolean = false) = rule.waitUntil(10_000) { has(t, sub) }
    private fun tagged(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun waitTag(tag: String, ms: Long = 10_000) = rule.waitUntil(ms) { tagged(tag) }
    private fun click(tag: String) { waitTag(tag); runCatching { rule.onNodeWithTag(tag).performScrollTo() }; rule.onNodeWithTag(tag).performClick() }
    private fun type(tag: String, text: String) { waitTag(tag); rule.onNodeWithTag(tag).performTextInput(text) }

    private fun routeEverything(me: String = fixture("me_property_beta.json")) {
        env.route("GET", "/api/auth/me") { env.ok(me) }
        env.route("GET", "/api/health") { env.ok("""{"status":"ok","app":"rushify","version":"0.4.3"}""") }
        env.route("POST", "/api/auth/login") { env.ok("""{"access_token":"jwt-1","token_type":"bearer"}""") }
        env.route("GET", "/api/portfolio/dashboard") { env.ok(fixture("holdings_dashboard.json")) }
        env.route("GET", "/api/portfolio/holdings-rollups") { env.ok(fixture("rollups.json")) }
        env.route("GET", "/api/portfolio/manual-wealth-series") { env.ok(fixture("wealth.json")) }
        env.route("GET", "/api/portfolio/growth") { env.ok(fixture("growth.json")) }
        env.route("GET", "/api/portfolio/benchmarks") { env.ok(fixture("benchmarks.json")) }
        env.route("GET", "/api/portfolio/dividend-dashboard") { env.ok(fixture("dividends.json")) }
        env.route("GET", "/api/portfolio/ticker-maps") { env.ok(fixture("ticker_maps.json")) }
        env.route("GET", "/api/portfolio/credentials") { env.ok(fixture("credentials.json")) }
        env.route("GET", "/api/portfolio/manual") { env.ok("[]") }
        env.route("GET", "/api/corporate-actions") { env.ok(fixture("corporate.json")) }
        env.route("GET", "/api/monzo/status") { env.ok(fixture("monzo.json")) }
        env.route("POST", "/api/monzo/refresh-if-stale") { env.ok("""{"refreshed":false}""") }
        env.route("GET", "/api/lightyear/status") { env.ok(fixture("lightyear_status.json")) }
        env.route("GET", "/api/sync/status") { env.ok("""{"t212_configured":true,"accounts":{}}""") }
        env.route("GET", "/api/snaptrade/status") { env.ok("""{"snaptrade_configured":true}""") }
        env.route("GET", "/api/snaptrade/connections") { env.ok("[]") }
        env.route("GET", "/api/sync/manual-quota") { env.ok(fixture("quota.json")) }
        env.route("GET", "/api/sync/history") { env.ok(fixture("sync_history.json")) }
        env.route("GET", "/api/pulse/radar") { env.ok(fixture("radar.json")) }
        env.route("GET", "/api/pulse/news") { env.ok("""{"groups":[],"symbols":[]}""") }
        env.route("GET", "/api/pulse/watchlists") { env.ok(fixture("watchlists.json")) }
        env.route("GET", "/api/property") { env.ok(fixture("property_list.json")) }
        env.route("POST", "/api/property/calculate") { env.ok(fixture("property_calc.json")) }
    }

    private fun signIn(propertyBeta: Boolean, role: String = "user") {
        container.session.setServer(env.baseUrl)
        container.session.saveLogin("jwt-1", Me(id = 7, username = "TestUser", role = role, propertyBetaEnabled = propertyBeta))
    }

    private fun launch() { scenario = ActivityScenario.launch(MainActivity::class.java) }
    private fun openMore() { click("tab_More"); waitTag("menu_Holdings") }

    // ================================================================ connect and sign in

    @Test fun connectThenSignInReachesHomeAndSignOutReturnsToSignIn() {
        launch()
        waitTag("server_url"); waitText("Connect to your Rushify server")
        type("server_url", env.baseUrl)
        click("connect")
        waitTag("accept_http"); waitText("Connect anyway")                 // plain http asks first
        click("accept_http")
        waitTag("username"); waitText("Sign in")
        rule.onNodeWithTag("sign_in").assertIsNotEnabled()                 // empty form
        type("username", "TestUser"); type("password", "Passw0rd!x")
        rule.onNodeWithTag("sign_in").assertIsEnabled()
        click("sign_in")
        waitTag("tab_Home"); waitTag("home_title")
        assertEquals(1, env.count("POST", "/api/auth/login"))
        assertTrue(env.written.first { it.startsWith("POST /api/auth/login") }.let { it.contains("\"client\":\"mobile\"") && it.contains("\"platform\":\"android\"") && it.contains("\"device_name\":") })
        openMore(); click("logout")
        waitTag("username"); assertFalse(tagged("tab_Home"))
    }

    @Test fun changeServerReturnsToTheConnectScreen() {
        container.session.setServer(env.baseUrl)
        launch()
        waitTag("username"); click("change_server")
        waitTag("server_url")
    }

    @Test fun cancellingTheHttpWarningStaysOnTheConnectScreen() {
        launch(); waitTag("server_url"); type("server_url", env.baseUrl); click("connect")
        waitTag("accept_http"); rule.onAllNodesWithText("Cancel")[0].performClick()
        rule.waitUntil(3_000) { !tagged("accept_http") }; assertTrue(tagged("server_url"))
    }

    // ================================================================ tabs

    @Test fun bottomBarSwitchesBetweenHomePulseAndMore() {
        signIn(propertyBeta = false); launch()
        waitTag("home_title"); waitText("Net worth")
        click("tab_Pulse"); waitText("Radar"); waitText("News"); waitText("Watchlists"); assertFalse(tagged("home_title"))
        click("tab_More"); waitTag("menu_Holdings"); waitText("Privacy & security")
        click("tab_Home"); waitTag("home_title"); assertFalse(tagged("menu_Holdings"))
    }

    // ================================================================ every More entry opens and goes back

    private fun assertOpensAndBacks(dest: Dest, marker: () -> Unit) {
        openMore()
        click("menu_${dest.name}")
        marker()
        assertFalse("More list should be replaced by ${dest.name}", tagged("menu_${dest.name}"))
        click("back")
        waitTag("menu_${dest.name}")
    }

    @Test fun holdingsEntryOpensHoldingsAndBackReturnsToMore() { signIn(false); launch(); assertOpensAndBacks(Dest.Holdings) { waitTag("holdings_search") } }
    @Test fun syncEntryOpensSyncAndBackReturnsToMore() { signIn(false); launch(); assertOpensAndBacks(Dest.Sync) { waitTag("sync_T212"); waitTag("broker_LIGHTYEAR") } }
    @Test fun aiEntryOpensTheAssistantAndBackReturnsToMore() { signIn(false); launch(); assertOpensAndBacks(Dest.Ai) { waitTag("ai_send") } }
    @Test fun performanceEntryOpensPerformanceAndBackReturnsToMore() { signIn(false); launch(); assertOpensAndBacks(Dest.Performance) { waitTag("perf_tab_Growth"); waitTag("perf_tab_Benchmarks"); waitTag("perf_tab_Dividends") } }
    @Test fun corporateEntryOpensCorporateActionsAndBackReturnsToMore() { signIn(false); launch(); assertOpensAndBacks(Dest.Corporate) { waitText("Corporate actions"); waitTag("confirm_3") } }
    @Test fun connectionsEntryOpensConnectionsAndBackReturnsToMore() { signIn(false); launch(); assertOpensAndBacks(Dest.Connections) { waitTag("conn_t212"); waitTag("conn_lightyear") } }
    @Test fun addHoldingEntryOpensTheFormAndBackReturnsToMore() { signIn(false); launch(); assertOpensAndBacks(Dest.AddManual) { waitText("Add holding"); waitTag("add_kind_listed") } }
    @Test fun changePasswordEntryOpensTheFormAndBackReturnsToMore() { signIn(false); launch(); assertOpensAndBacks(Dest.Password) { waitTag("pw_current"); waitTag("pw_submit") } }
    @Test fun propertyEntryOpensPropertyAndBackReturnsToMore() { signIn(true); launch(); assertOpensAndBacks(Dest.Property) { waitTag("property_screen"); waitTag("property_address") } }

    @Test fun systemBackFromASubScreenReturnsToMore() {
        signIn(false); launch(); openMore(); click("menu_Connections"); waitTag("conn_t212")
        // Same path as the system back button/gesture, without Espresso's window-focus wait (flaky on emulators).
        scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        // The Connections screen must be gone and More showing again (without a handler the app just goes to the
        // background with the sub screen still open).
        rule.waitUntil(5_000) { !tagged("conn_t212") }
        waitTag("menu_Holdings")
    }

    @Test fun tappingTheHomeTabWhileOnASubScreenLeavesIt() {
        signIn(false); launch(); openMore(); click("menu_Performance"); waitTag("perf_tab_Growth")
        click("tab_Home"); waitTag("home_title"); assertFalse(tagged("perf_tab_Growth"))
        click("tab_More"); waitTag("menu_Holdings")                        // More shows the list again, not the old sub screen
    }

    // ================================================================ the Property gate through the real app

    @Test fun propertyIsListedWithABetaBadgeWhenAuthMeSaysEnabled() {
        signIn(propertyBeta = true); launch(); openMore()
        waitTag("menu_Property"); rule.waitUntil(3_000) { rule.onAllNodes(hasTestTag("beta_badge"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun propertyIsNotListedWhenAuthMeSaysDisabled() {
        routeEverything(me = fixture("me.json")); signIn(propertyBeta = false); launch(); openMore()
        waitText("Change password"); assertFalse(tagged("menu_Property"))
    }

    @Test fun theFlagIsRefreshedFromTheServerWhenTheAppOpens() {
        // Stored as off (e.g. signed in before an admin enabled it) but /auth/me says on: the row appears without signing in again.
        signIn(propertyBeta = false); launch(); openMore()
        waitTag("menu_Property", 10_000)
        assertTrue(container.session.current.propertyBeta)
    }

    @Test fun theRowDisappearsWhenTheServerNowSaysDisabled() {
        routeEverything(me = fixture("me.json"))
        signIn(propertyBeta = true); launch(); openMore()
        rule.waitUntil(10_000) { !tagged("menu_Property") }; assertFalse(container.session.current.propertyBeta)
    }

    @Test fun propertyScreenShows403StateIfTheServerRefusesAnEnabledLookingAccount() {
        env.route("GET", "/api/property") { env.ok("""{"detail":"Property Beta is not enabled for your account."}""", 403) }
        signIn(propertyBeta = true); launch(); openMore(); click("menu_Property")
        waitTag("property_forbidden"); waitText("Property Beta is not enabled for your account.")
    }

    // ================================================================ misc app-level controls

    @Test fun homeEyeButtonHidesBalancesAndMoreSwitchReflectsIt() {
        signIn(false); launch(); waitTag("home_title"); waitTag("net_worth")
        click("eye_toggle")
        waitText("••••", sub = true)
        assertTrue(container.session.hideBalances)
        openMore(); rule.waitUntil(3_000) { tagged("toggle_hide") }
        click("toggle_hide")                                                // turn it back off from More
        rule.waitUntil(3_000) { !container.session.hideBalances }
    }

    @Test fun moreTogglesPersistTheirChoicesInTheSession() {
        signIn(false); launch(); openMore()
        click("toggle_colorblind"); rule.waitUntil(3_000) { container.session.colorBlindPalette }
        click("toggle_colorblind"); rule.waitUntil(3_000) { !container.session.colorBlindPalette }
        click("toggle_privacy"); rule.waitUntil(3_000) { !container.session.screenPrivacy }
        click("toggle_privacy"); rule.waitUntil(3_000) { container.session.screenPrivacy }
        click("toggle_notif"); rule.waitUntil(3_000) { !container.session.notificationsEnabled }
        click("toggle_notif"); rule.waitUntil(3_000) { container.session.notificationsEnabled }
    }

    @Test fun moreFooterShowsTheServerVersionFromHealthSeparatelyFromTheAppVersion() {
        signIn(false); launch(); openMore()
        waitTag("server_version_footer")
        rule.waitUntil(10_000) { runCatching { rule.onNodeWithTag("server_version_footer").assertTextEquals("Server v0.4.3") }.isSuccess }
    }

    @Test fun moreFooterSaysUnavailableWhenHealthFails() {
        env.route("GET", "/api/health") { env.ok("""{"detail":"down"}""", 500) }
        signIn(false); launch(); openMore()
        rule.waitUntil(10_000) { runCatching { rule.onNodeWithTag("server_version_footer").assertTextEquals("Server version unavailable") }.isSuccess }
        waitTag("menu_Holdings")
    }

    @Test fun devicesEntryOpensTheListAndBackReturnsToMore() {
        env.route("GET", "/api/auth/devices") { env.ok("""{"devices":[{"id":"fam-a","device_name":"Google Pixel 10","platform":"android","current":true}]}""") }
        signIn(false); launch(); assertOpensAndBacks(Dest.Devices) { waitTag("devices_screen"); waitTag("device_current_fam-a") }
    }

    @Test fun anExpiringAccessTokenIsRefreshedWhenTheAppOpensAndTheNewTokenIsKept() {
        env.route("POST", "/api/auth/refresh") { env.ok("""{"access_token":"acc-new","token_type":"bearer","expires_in":3600,"refresh_token":"rfr_new","refresh_expires_at":"2027-01-01T00:00:00Z","session_expires_at":"2027-12-01T00:00:00Z"}""") }
        container.session.setServer(env.baseUrl)
        container.session.saveLogin("acc-old", Me(id = 7, username = "TestUser", role = "user"), com.rushify.mobile.data.TokenResponse("acc-old", expiresIn = 3600, refreshToken = "rfr_old"), nowMs = System.currentTimeMillis() - 3_540_000)   // 60 s left of an hour: inside the 2 min leeway
        launch(); waitTag("home_title")
        rule.waitUntil(10_000) { container.session.current.refreshToken == "rfr_new" }
        assertEquals("acc-new", container.session.current.token); assertEquals(1, env.count("POST", "/api/auth/refresh"))
        assertTrue(env.written.first { it.startsWith("POST /api/auth/refresh") }.contains("rfr_old"))
    }

    @Test fun aFreshAccessTokenIsNotRefreshedOnOpen() {
        container.session.setServer(env.baseUrl)
        container.session.saveLogin("acc", Me(id = 7, username = "TestUser", role = "user"), com.rushify.mobile.data.TokenResponse("acc", expiresIn = 3600, refreshToken = "rfr_old"))
        launch(); waitTag("home_title"); Thread.sleep(500)
        assertEquals(0, env.count("POST", "/api/auth/refresh")); assertEquals("rfr_old", container.session.current.refreshToken)
    }

    @Test fun signOutRevokesTheDeviceOnTheServerAndReturnsToSignIn() {
        env.route("POST", "/api/auth/logout") { env.ok("""{"ok":true}""") }
        container.session.setServer(env.baseUrl)
        container.session.saveLogin("acc", Me(id = 7, username = "TestUser", role = "user"), com.rushify.mobile.data.TokenResponse("acc", expiresIn = 3600, refreshToken = "rfr_out"))
        launch(); openMore(); click("logout"); waitTag("username")
        assertEquals(1, env.count("POST", "/api/auth/logout")); assertTrue(env.written.first { it.startsWith("POST /api/auth/logout") }.contains("rfr_out"))
        assertEquals(null, container.session.current.refreshToken)
    }

    // ================================================================ Property valuation <-> Holdings line, through the real app

    @Test fun aHomeValueEditedOnHoldingsShowsAsYourValuationOnThePropertyScreenAndSavingItThereUpdatesTheLine() {
        val fake = FakePropertyServer(env, holdingId = 1); fake.holdingHomeValue = 353850.0; fake.install()     // the dashboard fixture's "Living Home" is manual line 1
        signIn(true); launch(); openMore()
        fun section(name: String, block: () -> Unit) = try { block() } catch (t: Throwable) { throw AssertionError("[$name] ${t.message}", t) }
        section("Property starts on the area estimate, with no source caption") {
            click("menu_Property"); waitTag("property_address"); waitText("£353,850"); assertFalse(tagged("stat_valuation_source"))
            click("back"); waitTag("menu_Holdings")
        }
        section("Holdings: edit the line, it says it is linked, and the save is accepted") {
            click("menu_Holdings"); waitTag("holdings_list")
            rule.waitUntil(20_000) { runCatching { rule.onNodeWithTag("holdings_list").performScrollToNode(hasTestTag("group_property__manual entry")) }.isSuccess }
            click("group_property__manual entry")
            rule.waitUntil(20_000) { runCatching { rule.onNodeWithTag("holdings_list").performScrollToNode(hasText("Living Home")) }.isSuccess }
            rule.onAllNodesWithText("Living Home")[0].performClick()
            click("act_values"); waitTag("linked_property_note"); waitText("Linked to your Property page: editing this updates the home there too")
            rule.waitUntil(10_000) { runCatching { rule.onNodeWithTag("f_opened").assertTextContains("2022-01-01") }.isSuccess }
            rule.onNodeWithTag("f_home").performScrollTo().performTextClearance(); rule.onNodeWithTag("f_home").performTextInput("520000")
            click("form_save")
            rule.waitUntil(10_000) { fake.valuation == 520000.0 }
            rule.waitUntil(10_000) { !tagged("manual_form") }
        }
        section("the Property screen reloads and shows the same figure, labelled as the user's own") {
            val before = env.count("GET", "/api/property")
            click("back"); waitTag("menu_Property"); click("menu_Property")
            waitTag("stat_valuation_source"); waitText("£520,000")
            assertTrue("Property data was reloaded, not served stale", env.count("GET", "/api/property") > before)
        }
        section("saving a new figure on Property updates the linked line and refreshes Home and Holdings") {
            val dash = env.count("GET", "/api/portfolio/dashboard")
            click("property_settings"); waitTag("property_form"); rule.onNodeWithTag("pf_valuation").performScrollTo().performTextClearance(); rule.onNodeWithTag("pf_valuation").performTextInput("540000"); click("pf_save")
            rule.waitUntil(10_000) { fake.holdingHomeValue == 540000.0 }
            rule.waitUntil(10_000) { env.count("GET", "/api/portfolio/dashboard") > dash }
            waitText("£540,000")
        }
    }
}
