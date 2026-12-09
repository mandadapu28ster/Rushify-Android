package com.rushify.mobile

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.rushify.mobile.data.Me
import com.rushify.mobile.ui.AuthViewModel
import com.rushify.mobile.ui.LoginScreen
import com.rushify.mobile.ui.MoreScreen
import com.rushify.mobile.ui.RushifyTheme
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The app version and the server version are different things and must be labelled as such, on the login screen and in More. */
@RunWith(AndroidJUnit4::class)
class VersionDisplayUiTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var env: DeviceEnv
    @Before fun setUp() { env = DeviceEnv(); env.signedIn() }
    @After fun tearDown() = env.close()

    private fun tagged(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun waitTag(tag: String) = rule.waitUntil(10_000) { tagged(tag) }
    private fun waitServerLine(text: String) = rule.waitUntil(10_000) {
        tagged("login_server_version") && runCatching { rule.onNodeWithTag("login_server_version").assertTextEquals(text) }.isSuccess
    }

    private fun login(healthRoute: () -> okhttp3.mockwebserver.MockResponse) {
        env.session.logout(); env.session.setServer(env.baseUrl)
        env.route("GET", "/api/health", healthRoute)
        val vm = AuthViewModel(env.repo)
        vm.loadHealth()
        rule.setContent { RushifyTheme { LoginScreen(vm, env.baseUrl, expired = false) } }
    }

    @Test fun loginShowsTheServerUrlThenALabelledServerVersion() {
        login { env.ok("""{"status":"ok","app":"rushify","version":"0.4.3"}""") }
        waitServerLine("Server v0.4.3")
        rule.onNodeWithTag("login_server_url").assertTextEquals(env.baseUrl)
        assertFalse(rule.onAllNodesWithText("·", substring = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun loginSaysUnavailableWhenHealthFails() {
        login { env.ok("""{"detail":"down"}""", 500) }
        waitServerLine("Server version unavailable"); waitTag("sign_in")
    }

    @Test fun loginSaysUnavailableWhenTheVersionIsEmpty() {
        login { env.ok("""{"status":"ok","app":"rushify","version":""}""") }
        waitServerLine("Server version unavailable")
    }

    @Test fun loginStillWarnsAboutAnUntestedMajor() {
        login { env.ok("""{"status":"ok","app":"rushify","version":"2.0.0"}""") }
        waitServerLine("Server v2.0.0")
        rule.waitUntil(5_000) { rule.onAllNodesWithText("has not been tested", substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun more(serverLine: String?) {
        env.session.logout(); env.session.saveLogin("t", Me(id = 2, username = "u", role = "user"))
        rule.setContent {
            RushifyTheme {
                if (serverLine == null) MoreScreen(env.session, false, {}, false, {}, false, false, {}, true, {}, {}, {}, 0)
                else MoreScreen(env.session, false, {}, false, {}, false, false, {}, true, {}, {}, {}, 0, serverVersion = serverLine)
            }
        }
    }

    @Test fun moreFooterShowsTheAppLineAndTheServerLineOnSeparateLines() {
        more("Server v0.4.3"); waitTag("version_footer"); waitTag("server_version_footer")
        rule.onNodeWithTag("version_footer").assertTextContains("Rushify for Android", substring = true)
        rule.onNodeWithTag("server_version_footer").assertTextEquals("Server v0.4.3")
        assertFalse(runCatching { rule.onNodeWithTag("version_footer").assertTextContains("Server", substring = true) }.isSuccess)
    }

    @Test fun moreFooterDefaultsToUnavailableWithoutCrashing() {
        more(null); waitTag("server_version_footer"); rule.onNodeWithTag("server_version_footer").assertTextEquals("Server version unavailable")
    }
}
