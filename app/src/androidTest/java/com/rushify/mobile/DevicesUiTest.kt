package com.rushify.mobile

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.rushify.mobile.data.Me
import com.rushify.mobile.data.TokenResponse
import com.rushify.mobile.ui.Dest
import com.rushify.mobile.ui.DevicesScreen
import com.rushify.mobile.ui.DevicesViewModel
import com.rushify.mobile.ui.MoreScreen
import com.rushify.mobile.ui.RushifyTheme
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** More > Signed-in devices: list, "This device" marker, revoke with confirmation, revoking this device signs out. Mock server only. */
@RunWith(AndroidJUnit4::class)
class DevicesUiTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var env: DeviceEnv
    private var revoked = false

    private val both = """{"devices":[
      {"id":"fam-a","device_name":"Google Pixel 10","platform":"android","signed_in_at":"2026-11-01T10:00:00Z","last_used_at":"2026-12-08T09:00:00Z","session_expires_at":"2027-10-27T10:00:00Z","current":true},
      {"id":"fam-b","device_name":"Old Galaxy","platform":"android","signed_in_at":"2026-09-01T10:00:00Z","last_used_at":"2026-10-01T09:00:00Z","session_expires_at":"2027-08-27T10:00:00Z","current":false}]}"""
    private val onlyCurrent = """{"devices":[{"id":"fam-a","device_name":"Google Pixel 10","platform":"android","signed_in_at":"2026-11-01T10:00:00Z","last_used_at":"2026-12-08T09:00:00Z","session_expires_at":"2027-10-27T10:00:00Z","current":true}]}"""

    @Before fun setUp() {
        env = DeviceEnv(); env.signedIn()
        env.session.saveLogin("acc", Me(id = 7, username = "TestUser"), TokenResponse("acc", expiresIn = 3600, refreshToken = "rfr_x"))
        env.route("GET", "/api/auth/devices") { env.ok(if (revoked) onlyCurrent else both) }
    }
    @After fun tearDown() = env.close()

    private fun has(t: String, sub: Boolean = false) = rule.onAllNodesWithText(t, substring = sub).fetchSemanticsNodes().isNotEmpty()
    private fun waitText(t: String, sub: Boolean = false) = rule.waitUntil(10_000) { has(t, sub) }
    private fun tagged(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun waitTag(tag: String) = rule.waitUntil(10_000) { tagged(tag) }
    private fun click(tag: String) { waitTag(tag); runCatching { rule.onNodeWithTag(tag).performScrollTo() }; rule.onNodeWithTag(tag).performClick() }
    private fun show(onBack: () -> Unit = {}) { val vm = DevicesViewModel(env.repo); rule.setContent { RushifyTheme { DevicesScreen(vm, onBack) } } }

    @Test fun moreListsSignedInDevicesAndOpensIt() {
        var opened: Dest? = null
        rule.setContent { RushifyTheme { MoreScreen(env.session, false, {}, false, {}, false, false, {}, true, {}, {}, { opened = it }, 0) } }
        waitTag("menu_Devices"); waitText("Signed-in devices"); click("menu_Devices"); rule.waitUntil(3_000) { opened == Dest.Devices }
    }

    @Test fun listShowsEveryDeviceAndMarksOnlyThisOne() {
        show(); waitTag("device_fam-a"); waitTag("device_fam-b")
        waitText("Google Pixel 10"); waitText("Old Galaxy")
        assertTrue(tagged("device_current_fam-a")); assertFalse(tagged("device_current_fam-b")); waitText("This device")
        waitText("Android · signed in 1 Nov · last used", sub = true)                // this year: no year
        waitText("Signs out for good on 27 Oct 2027")                                  // next year: the year is shown
        rule.onNodeWithTag("device_revoke_fam-a").assertTextContains("Sign out"); rule.onNodeWithTag("device_revoke_fam-b").assertTextContains("Revoke")
    }

    @Test fun loadingThenContent() {
        env.route("GET", "/api/auth/devices") { env.ok(both).setBodyDelay(1_000, TimeUnit.MILLISECONDS) }
        show(); waitTag("devices_loading"); waitTag("device_fam-a"); assertFalse(tagged("devices_loading"))
    }

    @Test fun emptyListExplainsItself() {
        env.route("GET", "/api/auth/devices") { env.ok("""{"devices":[]}""") }
        show(); waitTag("devices_empty")
    }

    @Test fun loadErrorOffersTryAgain() {
        var fail = true
        env.route("GET", "/api/auth/devices") { if (fail) env.ok("""{"detail":"boom"}""", 500) else env.ok(both) }
        show(); waitTag("devices_error"); waitText("boom"); fail = false
        click("retry"); waitTag("device_fam-a"); assertFalse(tagged("devices_error"))
    }

    @Test fun revokeOtherDeviceCancelThenConfirm() {
        env.route("DELETE", "/api/auth/devices/fam-b") { revoked = true; env.ok("""{"ok":true}""") }
        show(); click("device_revoke_fam-b")
        waitText("Revoke this device?"); waitText("\"Old Galaxy\" will be signed out and must sign in again.")
        click("devices_revoke_cancel"); rule.waitUntil(3_000) { !has("Revoke this device?") }; assertEquals(0, env.count("DELETE", "/api/auth/devices/fam-b"))
        click("device_revoke_fam-b"); click("devices_revoke_ok")
        rule.waitUntil(10_000) { env.count("DELETE", "/api/auth/devices/fam-b") == 1 && !tagged("device_fam-b") }
        assertTrue(tagged("device_fam-a")); assertTrue(env.session.current.loggedIn)
    }

    @Test fun revokingThisDeviceWarnsThenSignsOut() {
        env.route("DELETE", "/api/auth/devices/fam-a") { env.ok("""{"ok":true}""") }
        show(); click("device_revoke_fam-a")
        waitText("Sign out of this device?"); waitText("You will be signed out of Rushify on this device and need to sign in again.")
        click("devices_revoke_ok")
        rule.waitUntil(10_000) { !env.session.current.loggedIn }; assertEquals(1, env.count("DELETE", "/api/auth/devices/fam-a")); assertEquals(0, env.count("POST", "/api/auth/logout"))
    }

    @Test fun unknownDeviceAndServerErrorsAreShown() {
        env.route("DELETE", "/api/auth/devices/fam-b") { env.ok("""{"detail":"Device not found"}""", 404) }
        show(); click("device_revoke_fam-b"); click("devices_revoke_ok")
        waitTag("devices_action_error"); waitText("That device is already signed out.")
        env.route("DELETE", "/api/auth/devices/fam-b") { env.ok("""{"detail":"nope"}""", 500) }
        click("device_revoke_fam-b"); click("devices_revoke_ok"); waitText("nope")
    }

    @Test fun backChevronCallsOnBack() { var b = false; show { b = true }; waitTag("device_fam-a"); click("back"); rule.waitUntil(3_000) { b } }
}
