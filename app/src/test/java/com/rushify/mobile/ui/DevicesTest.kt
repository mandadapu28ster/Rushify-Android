package com.rushify.mobile.ui

import com.rushify.mobile.TestEnv
import com.rushify.mobile.data.DeviceItem
import com.rushify.mobile.data.Me
import com.rushify.mobile.data.TokenResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DevicesTest {
    private lateinit var env: TestEnv
    private lateinit var vm: DevicesViewModel
    private var revoked = false

    private fun list(vararg ids: String) = """{"devices":[""" + ids.joinToString(",") { id ->
        """{"id":"$id","device_name":"Phone $id","platform":"android","signed_in_at":"2026-11-01T10:00:00Z","last_used_at":"2026-12-0${id.last()}T09:00:00Z","session_expires_at":"2027-10-27T10:00:00Z","current":${id == "f1"}}"""
    } + "]}"

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        env = TestEnv(); env.session.setServer(env.baseUrl)
        env.session.saveLogin("acc", Me(id = 7, username = "u"), TokenResponse("acc", expiresIn = 3600, refreshToken = "rfr_x"))
        env.route("GET", "/api/auth/devices") { env.ok(if (revoked) list("f1") else list("f2", "f1")) }
        vm = DevicesViewModel(env.repo)
    }
    @After fun tearDown() { env.shutdown(); Dispatchers.resetMain() }
    private fun await(cond: (DevicesUi) -> Boolean) = runBlocking { withTimeout(5_000) { vm.ui.first(cond) } }

    @Test fun loadsAndListsTheCurrentDeviceFirst() {
        vm.load(); val s = await { it.devices != null }
        assertEquals(listOf("f1", "f2"), s.devices!!.map { it.id }); assertTrue(s.devices!!.first().current)
    }

    @Test fun loadFailureShowsAnErrorAndNoList() {
        env.route("GET", "/api/auth/devices") { env.ok("""{"detail":"boom"}""", 500) }
        vm.load(); val s = await { it.error != null }; assertEquals("boom", s.error); assertEquals(null, s.devices)
    }

    @Test fun revokingAnotherDeviceAsksThenDeletesAndRefreshesTheList() {
        env.route("DELETE", "/api/auth/devices/f2") { revoked = true; env.ok("""{"ok":true}""") }
        vm.load(); await { it.devices != null }
        vm.askRevoke("f2"); assertEquals("f2", vm.ui.value.confirmId); assertEquals(0, env.count("DELETE", "/api/auth/devices/f2"))
        vm.confirmRevoke()
        val s = await { it.devices?.size == 1 && !it.busy }
        assertEquals(listOf("f1"), s.devices!!.map { it.id }); assertTrue(env.session.current.loggedIn)
    }

    @Test fun cancelSendsNothing() {
        vm.load(); await { it.devices != null }; vm.askRevoke("f2"); vm.cancelRevoke()
        assertEquals(null, vm.ui.value.confirmId); assertEquals(0, env.requests.count { it.startsWith("DELETE") })
    }

    @Test fun revokingThisDeviceSignsOutLocally() {
        env.route("DELETE", "/api/auth/devices/f1") { env.ok("""{"ok":true}""") }
        vm.load(); await { it.devices != null }
        vm.askRevoke("f1"); vm.confirmRevoke()
        runBlocking { withTimeout(5_000) { while (env.session.current.loggedIn) kotlinx.coroutines.delay(20) } }
        assertFalse(env.session.current.loggedIn); assertEquals(0, env.count("POST", "/api/auth/logout"))
    }

    @Test fun unknownDevice404IsExplainedAndTheListReloads() {
        env.route("DELETE", "/api/auth/devices/f2") { env.ok("""{"detail":"Device not found"}""", 404) }
        vm.load(); await { it.devices != null }; vm.askRevoke("f2"); vm.confirmRevoke()
        val s = await { it.actionError != null }; assertEquals("That device is already signed out.", s.actionError); assertTrue(env.session.current.loggedIn)
    }

    @Test fun serverRefusalOnRevokeIsShownAndTheListIsKept() {
        env.route("DELETE", "/api/auth/devices/f2") { env.ok("""{"detail":"nope"}""", 500) }
        vm.load(); await { it.devices != null }; vm.askRevoke("f2"); vm.confirmRevoke()
        val s = await { it.actionError != null }; assertEquals("nope", s.actionError); assertEquals(2, s.devices!!.size)
    }

    @Test fun wordingNamesTheDeviceAndWarnsBeforeSigningOutHere() {
        val cur = DeviceItem("a", "Google Pixel 10", "android", "2026-11-01T10:00:00Z", "2026-12-02T09:00:00Z", "2027-10-27T10:00:00Z", true)
        val other = cur.copy(current = false, deviceName = "")
        assertEquals("Sign out of this device?", DevicesText.confirmTitle(cur)); assertEquals("Revoke this device?", DevicesText.confirmTitle(other))
        assertEquals("Unknown device", DevicesText.title(other)); assertEquals("This device", DevicesText.CURRENT)
        assertTrue(DevicesText.detail(cur, java.time.LocalDate.of(2026, 12, 9)).let { it.contains("Android") && it.contains("signed in 1 Nov ·") && it.contains("last used 2 Dec") })
        assertNotNull(DevicesText.expires(cur)); assertEquals(null, DevicesText.expires(cur.copy(sessionExpiresAt = null)))
    }

    private val today = java.time.LocalDate.of(2026, 12, 9)
    @Test fun datesInTheCurrentYearHaveNoYearAndOtherYearsDo() {
        assertEquals("4 Dec", DevicesText.date("2026-12-04T10:00:00Z", today))
        assertEquals("31 Dec", DevicesText.date("2026-12-31", today))
        assertEquals("4 Dec 2027", DevicesText.date("2027-12-04T10:00:00Z", today))   // session_expires_at ~360 days out
        assertEquals("27 Oct 2025", DevicesText.date("2025-10-27", today))
        assertEquals("1 Jan", DevicesText.date("2026-01-01", today)); assertEquals("1 Jan 2027", DevicesText.date("2027-01-01", today))
    }
    @Test fun missingOrUnparseableDatesDoNotCrash() {
        assertEquals("--", DevicesText.date(null, today)); assertEquals("--", DevicesText.date("  ", today)); assertEquals("garbage", DevicesText.date("garbage", today))
    }
    @Test fun expiryLineAlwaysShowsTheYearWhenItIsNextYear() {
        val d = DeviceItem("a", "P", "android", null, null, "2027-12-04T10:00:00Z", false)
        assertEquals("Signs out for good on 4 Dec 2027", DevicesText.expires(d, today))
    }
}
