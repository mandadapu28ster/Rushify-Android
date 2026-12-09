package com.rushify.mobile.data

import androidx.work.ListenableWorker
import com.rushify.mobile.TestEnv
import com.rushify.mobile.work.RushifySyncWorker
import com.rushify.mobile.work.SessionRefreshWorker
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

class TokenRefresherTest {
    private lateinit var env: TestEnv
    private var now = 1_000_000_000L
    private val me = Me(id = 7, username = "TestUser")

    @Before fun setUp() { env = TestEnv() }
    @After fun tearDown() = env.shutdown()

    private fun tokens(access: String, refresh: String?, expiresIn: Long? = 3600) = TokenResponse(access, "bearer", expiresIn, refresh, "2027-01-01T00:00:00Z", "2027-12-01T00:00:00Z")
    private fun signIn(access: String = "acc-old", refresh: String? = "rfr_old", expiresIn: Long? = 3600, session: SessionManager = env.session) {
        session.setServer(env.baseUrl)
        session.saveLogin(access, me, if (refresh == null) null else tokens(access, refresh, expiresIn), now)
    }
    private fun http(code: Int, body: String) = HttpException(Response.error<Any>(code, body.toResponseBody("application/json".toMediaType())))
    private fun fatal(code: String) = http(401, """{"detail":{"code":"$code","message":"nope"}}""")
    private fun refresher(session: SessionManager = env.session, transport: suspend (RefreshRequest) -> TokenResponse) = TokenRefresher(session, transport) { now }

    // ---------------------------------------------------------------- proactive threshold

    @Test fun refreshesWhenExpiredOrWithinTwoMinutesButNotBefore() {
        signIn(expiresIn = 3600)
        val s = env.session.current
        assertFalse(RefreshPolicy.needsRefresh(s, now))
        assertFalse(RefreshPolicy.needsRefresh(s, now + 3600_000 - 120_001))
        assertTrue(RefreshPolicy.needsRefresh(s, now + 3600_000 - 120_000))
        assertTrue(RefreshPolicy.needsRefresh(s, now + 3600_000 + 5))
    }

    @Test fun unknownExpiryWithARefreshTokenRefreshes() {
        signIn(expiresIn = null)
        assertTrue(RefreshPolicy.needsRefresh(env.session.current, now))
    }

    @Test fun refreshIfNeededDoesNothingWhileTheAccessTokenIsFresh() = runBlocking {
        signIn(); var calls = 0
        assertEquals(RefreshOutcome.NotNeeded, refresher { calls++; tokens("x", "y") }.refreshIfNeeded())
        assertEquals(0, calls); assertEquals("acc-old", env.session.current.token)
    }

    @Test fun refreshIfNeededRotatesWhenNearExpiry() = runBlocking {
        signIn(expiresIn = 3600); now += 3_540_000; val sent = mutableListOf<String>()
        val out = refresher { sent += it.refreshToken; tokens("acc-new", "rfr_new", 3600) }.refreshIfNeeded()
        assertEquals(RefreshOutcome.Refreshed, out); assertEquals(listOf("rfr_old"), sent)
        assertEquals("acc-new", env.session.current.token); assertEquals("rfr_new", env.session.current.refreshToken)
        assertEquals(now + 3600_000, env.session.current.accessExpiresAtMs)
    }

    // ---------------------------------------------------------------- rotation is persisted

    @Test fun rotatedTokenIsWrittenToTheStoreAndSurvivesARestart() = runBlocking {
        val store = MemoryKeyValueStore(); val s1 = SessionManager(store)
        signIn(expiresIn = 10, session = s1)
        refresher(s1) { tokens("acc-2", "rfr_2") }.refreshNow()
        val s2 = SessionManager(store)   // a new process reading the same encrypted store
        assertEquals("rfr_2", s2.current.refreshToken); assertEquals("acc-2", s2.current.token); assertTrue(s2.current.loggedIn)
    }

    @Test fun aResultArrivingAfterSignOutIsDroppedNotResurrected() = runBlocking {
        signIn(expiresIn = 10)
        val out = refresher { env.session.logout(); tokens("acc-2", "rfr_2") }.refreshNow()
        assertEquals(RefreshOutcome.NoRefreshToken, out); assertFalse(env.session.current.loggedIn); assertNull(env.session.current.refreshToken)
    }

    @Test fun aResponseWithoutANewRefreshTokenKeepsTheOldOneAndRetriesLater() = runBlocking {
        signIn(expiresIn = 10)
        assertEquals(RefreshOutcome.Transient, refresher { tokens("acc-2", null) }.refreshNow())
        assertEquals("rfr_old", env.session.current.refreshToken); assertEquals("acc-old", env.session.current.token)
    }

    // ---------------------------------------------------------------- sign out only when the server says so

    @Test fun everyFatalCodeSignsOut() {
        for (code in listOf("invalid", "expired", "reused", "revoked", "inactive")) {
            val s = SessionManager(MemoryKeyValueStore()); signIn(expiresIn = 10, session = s)
            val out = runBlocking { refresher(s) { throw fatal(code) }.refreshNow() }
            assertEquals(code, RefreshOutcome.SignedOut, out)
            assertFalse(code, s.current.loggedIn); assertTrue(code, s.current.expired); assertNull(code, s.current.refreshToken)
        }
    }

    @Test fun transientFailuresNeverSignOut() {
        val failures = listOf<Throwable>(
            http(429, """{"detail":"Too many refresh attempts"}"""), http(500, "boom"), http(502, ""), http(503, """{"detail":"busy"}"""),
            IOException("no network"), SocketTimeoutException("timeout"),
            http(401, "<html>gateway</html>"), http(401, """{"detail":"Not authenticated"}"""), http(401, """{"detail":{"code":"something_new"}}"""), http(404, ""),
        )
        for (f in failures) {
            val s = SessionManager(MemoryKeyValueStore()); signIn(expiresIn = 10, session = s)
            val out = runBlocking { refresher(s) { throw f }.refreshNow() }
            assertEquals(f.toString(), RefreshOutcome.Transient, out)
            assertTrue(f.toString(), s.current.loggedIn); assertEquals("rfr_old", s.current.refreshToken); assertFalse(s.current.expired)
        }
    }

    // ---------------------------------------------------------------- single flight

    @Test fun concurrentCallersShareOneRefreshAndOneRotation() = runBlocking {
        signIn(expiresIn = 3600); now += 3_540_000; val calls = AtomicInteger()
        val r = refresher { calls.incrementAndGet(); delay(100); tokens("acc-new", "rfr_new") }
        val outs = (1..8).map { async(Dispatchers.Default) { r.refreshIfNeeded() } }.awaitAll()
        assertEquals(1, calls.get()); assertTrue(outs.all { it == RefreshOutcome.Refreshed })
        assertEquals("rfr_new", env.session.current.refreshToken)
    }

    @Test fun concurrent401sForTheSameStaleTokenRefreshOnce() = runBlocking {
        signIn(expiresIn = 3600); val calls = AtomicInteger()
        val r = refresher { calls.incrementAndGet(); delay(100); tokens("acc-new", "rfr_new") }
        val outs = (1..6).map { async(Dispatchers.Default) { r.refreshAfter401("acc-old") } }.awaitAll()
        assertEquals(1, calls.get()); assertTrue(outs.all { it == RefreshOutcome.Refreshed })
    }

    // ---------------------------------------------------------------- 401 -> refresh -> retry (real OkHttp, mock server)

    private class Counts { val dashboard = AtomicInteger(); val refresh = AtomicInteger(); val auths = java.util.concurrent.CopyOnWriteArrayList<String?>(); val refreshAuth = java.util.concurrent.CopyOnWriteArrayList<String?>() }

    private fun server(c: Counts, refreshResponse: (Int) -> MockResponse) {
        env.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path!!.substringBefore('?')) {
                "/api/auth/refresh" -> { c.refreshAuth += request.getHeader("Authorization"); refreshResponse(c.refresh.incrementAndGet()) }
                "/api/portfolio/dashboard" -> {
                    c.dashboard.incrementAndGet(); c.auths += request.getHeader("Authorization")
                    if (request.getHeader("Authorization") == "Bearer acc-new") env.ok(com.rushify.mobile.fixture("dashboard.json")) else env.ok("""{"detail":"expired"}""", 401)
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    private fun stack(): Pair<ApiService, TokenRefresher> {
        val plain = Network.api(env.session, Network.client(env.session, 3))
        val r = TokenRefresher(env.session, { plain.refresh(it) }) { now }
        return Network.api(env.session, Network.client(env.session, 3, r)) to r
    }

    private val rotated = """{"access_token":"acc-new","token_type":"bearer","expires_in":3600,"refresh_token":"rfr_new","refresh_expires_at":"2027-01-01T00:00:00Z","session_expires_at":"2027-12-01T00:00:00Z"}"""

    @Test fun a401RefreshesOnceAndRetriesTheRequestOnceWithTheNewToken() = runBlocking {
        signIn(); val c = Counts(); server(c) { env.ok(rotated) }
        val (api, _) = stack()
        api.dashboard()
        assertEquals(2, c.dashboard.get()); assertEquals(1, c.refresh.get())
        assertEquals(listOf<String?>("Bearer acc-old", "Bearer acc-new"), c.auths.toList())
        assertEquals("rfr_new", env.session.current.refreshToken); assertTrue(env.session.current.loggedIn)
    }

    @Test fun theRefreshCallCarriesNoAuthorizationHeader() = runBlocking {
        signIn(); val c = Counts(); server(c) { env.ok(rotated) }
        stack().first.dashboard()
        assertEquals(listOf<String?>(null), c.refreshAuth.toList())
    }

    @Test fun fatalRefreshAnswerEndsTheSessionAndTheRequestFailsAs401() {
        signIn(); val c = Counts(); server(c) { env.ok("""{"detail":{"code":"reused","message":"x"}}""", 401) }
        val (api, _) = stack()
        val e = runCatching { runBlocking { api.dashboard() } }.exceptionOrNull()
        assertTrue(e.toString(), e is HttpException && e.code() == 401)
        assertFalse(env.session.current.loggedIn); assertTrue(env.session.current.expired); assertEquals(1, c.refresh.get())
    }

    @Test fun transientRefreshAnswerKeepsTheSessionAndSurfacesARetryableNetworkError() {
        for (code in listOf(429, 500, 503)) {
            val e2 = TestEnv(); val s = e2.session
            s.setServer(e2.baseUrl); s.saveLogin("acc-old", me, tokens("acc-old", "rfr_old"), now)
            e2.server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = if (request.path!!.contains("refresh")) MockResponse().setResponseCode(code).setBody("x") else e2.ok("""{"detail":"expired"}""", 401)
            }
            val plain = Network.api(s, Network.client(s, 3)); val ref = TokenRefresher(s, { plain.refresh(it) }) { now }
            val api = Network.api(s, Network.client(s, 3, ref))
            val repo = RushifyRepository(api, s, com.rushify.mobile.FakeCacheDao())
            val err = runCatching { runBlocking { repo.call { api.dashboard() } } }.exceptionOrNull()
            assertTrue(err.toString(), err is ApiError.Network)
            assertTrue(s.current.loggedIn); assertEquals("rfr_old", s.current.refreshToken); assertFalse(s.current.expired)
            e2.shutdown()
        }
    }

    @Test fun legacySessionStillEndsOnA401ExactlyAsBefore() {
        signIn(refresh = null); val c = Counts(); server(c) { env.ok(rotated) }
        val (api, _) = stack()
        val e = runCatching { runBlocking { api.dashboard() } }.exceptionOrNull()
        assertTrue(e is HttpException); assertEquals(0, c.refresh.get()); assertFalse(env.session.current.loggedIn); assertTrue(env.session.current.expired)
    }

    // ---------------------------------------------------------------- migration from the previous app version

    @Test fun aSessionSavedByTheOldAppLoadsAndKeepsWorking() = runBlocking {
        val store = MemoryKeyValueStore()
        store.put("server", env.baseUrl); store.put("token", "legacy-7day"); store.put("user_id", "7"); store.put("username", "TestUser"); store.put("role", "user")
        val s = SessionManager(store)     // no refresh keys at all: must not crash
        assertTrue(s.current.loggedIn); assertFalse(s.current.hasRefreshToken); assertNull(s.current.accessExpiresAtMs)
        var calls = 0; val r = refresher(s) { calls++; tokens("a", "b") }
        assertEquals(RefreshOutcome.NoRefreshToken, r.refreshIfNeeded()); assertEquals(RefreshOutcome.NoRefreshToken, r.refreshNow()); assertEquals(RefreshOutcome.NoRefreshToken, r.refreshAfter401("legacy-7day"))
        assertEquals(0, calls); assertEquals("legacy-7day", s.current.token)
        assertFalse(RefreshPolicy.backgroundJobEnabled(s.current))
    }

    // ---------------------------------------------------------------- background work decisions

    @Test fun backgroundJobExistsOnlyForASignedInSessionWithARefreshToken() {
        assertFalse(RefreshPolicy.backgroundJobEnabled(SessionState()))
        signIn(refresh = null); assertFalse(RefreshPolicy.backgroundJobEnabled(env.session.current))
        signIn(); assertTrue(RefreshPolicy.backgroundJobEnabled(env.session.current))
        env.session.logout(); assertFalse(RefreshPolicy.backgroundJobEnabled(env.session.current))
    }

    @Test fun refreshWorkerRetriesOnlyOnTransientFailures() {
        fun result(transport: suspend (RefreshRequest) -> TokenResponse): ListenableWorker.Result { val s = SessionManager(MemoryKeyValueStore()); signIn(session = s); return runBlocking { SessionRefreshWorker.run(refresher(s, transport)) } }
        assertEquals(ListenableWorker.Result.success(), result { tokens("a", "b") })
        assertEquals(ListenableWorker.Result.success(), result { throw fatal("expired") })
        assertEquals(ListenableWorker.Result.retry(), result { throw IOException("offline") })
        assertEquals(ListenableWorker.Result.retry(), result { throw http(503, "") })
        assertEquals(ListenableWorker.Result.retry(), result { throw http(429, "") })
    }

    @Test fun refreshWorkerRollsTheTokenEvenWhenTheAccessTokenIsFresh() = runBlocking {
        signIn(expiresIn = 3600); var calls = 0
        SessionRefreshWorker.run(refresher { calls++; tokens("acc-2", "rfr_2") })
        assertEquals(1, calls); assertEquals("rfr_2", env.session.current.refreshToken)
    }

    @Test fun syncWorkerUsesTheSharedRefresherAndStaysSignedInOnTransientFailure() = runBlocking {
        signIn(expiresIn = 3600); now += 3_540_000; env.route("GET", "/api/portfolio/dashboard") { env.ok(com.rushify.mobile.fixture("dashboard.json")) }
        val r = refresher { throw IOException("offline") }
        assertEquals(ListenableWorker.Result.retry(), RushifySyncWorker.refresh(env.repo, env.session, r) {})
        assertEquals(0, env.requests.size); assertTrue(env.session.current.loggedIn)
    }

    @Test fun syncWorkerStopsQuietlyWhenTheServerRevokedTheDevice() = runBlocking {
        signIn(expiresIn = 3600); now += 3_540_000
        assertEquals(ListenableWorker.Result.success(), RushifySyncWorker.refresh(env.repo, env.session, refresher { throw fatal("revoked") }) {})
        assertFalse(env.session.current.loggedIn)
    }

    // ---------------------------------------------------------------- login and logout wire format

    @Test fun mobileLoginRequestAsksForRefreshTokensAndNamesTheDevice() {
        val json = AppJson.encodeToString(LoginRequest.serializer(), LoginRequest("u", "p", deviceName = "Google Pixel 10"))
        assertTrue(json, json.contains("\"client\":\"mobile\"")); assertTrue(json, json.contains("\"device_name\":\"Google Pixel 10\"")); assertTrue(json, json.contains("\"platform\":\"android\""))
    }

    @Test fun deviceNameIsReadableManufacturerModelAndAndroidVersion() {
        assertEquals("Google Pixel 10 (Android 16)", DeviceInfo.name("Google", "Pixel 10", "16"))
        assertEquals("Samsung SM-S928B (Android 14)", DeviceInfo.name("samsung", "SM-S928B", "14"))   // Build.MANUFACTURER is lower-case on Samsung
        assertEquals("Samsung SM-S928B", DeviceInfo.name("samsung", "SM-S928B", null))
        assertEquals("Pixel 10 (Android 16)", DeviceInfo.name("Pixel", "Pixel 10", "16"))      // no repeated manufacturer
        assertEquals("Samsung", DeviceInfo.name("Samsung", null, "")); assertEquals("Android device", DeviceInfo.name(null, null, null)); assertEquals("Android device (Android 15)", DeviceInfo.name(" ", "", "15"))
        assertTrue(DeviceInfo.name("x".repeat(200), "y", "1").length <= 80)
    }

    // ---------------------------------------------------------------- leeway scales with the token lifetime

    @Test fun leewayIsTwoMinutesButNeverMoreThanAQuarterOfTheLifetime() {
        assertEquals(15_000L, RefreshPolicy.leewayMs(60_000)); assertEquals(120_000L, RefreshPolicy.leewayMs(3_600_000)); assertEquals(120_000L, RefreshPolicy.leewayMs(480_000))
        assertEquals(120_000L, RefreshPolicy.leewayMs(null)); assertEquals(120_000L, RefreshPolicy.leewayMs(0))
    }

    @Test fun aSixtySecondTokenIsNotRefreshedOnEveryRequest() {
        signIn(expiresIn = 60); val s = env.session.current
        assertFalse(RefreshPolicy.needsRefresh(s, now))                       // fresh: a fixed 120 s leeway would have said yes here
        assertFalse(RefreshPolicy.needsRefresh(s, now + 44_999))
        assertTrue(RefreshPolicy.needsRefresh(s, now + 45_000))               // last quarter
        assertTrue(RefreshPolicy.needsRefresh(s, now + 61_000))
    }

    @Test fun anHourTokenKeepsTheTwoMinuteLeeway() {
        signIn(expiresIn = 3600); val s = env.session.current
        assertFalse(RefreshPolicy.needsRefresh(s, now + 3_600_000 - 120_001)); assertTrue(RefreshPolicy.needsRefresh(s, now + 3_600_000 - 120_000))
    }

    @Test fun refreshIfNeededDoesNotRotateRepeatedlyForAShortLivedToken() = runBlocking {
        signIn(expiresIn = 60); var calls = 0
        val r = refresher { calls++; tokens("acc-$calls", "rfr_$calls", 60) }
        repeat(5) { r.refreshIfNeeded() }
        assertEquals(0, calls)
        now += 50_000; r.refreshIfNeeded(); r.refreshIfNeeded(); r.refreshIfNeeded()
        assertEquals(1, calls); assertEquals("rfr_1", env.session.current.refreshToken)
    }

    @Test fun theLifetimeIsPersistedWithTheSessionAndRotated() = runBlocking {
        val store = MemoryKeyValueStore(); val s = SessionManager(store); signIn(expiresIn = 60, session = s)
        assertEquals(60_000L, SessionManager(store).current.accessLifetimeMs)
        refresher(s) { tokens("a2", "r2", 3600) }.refreshNow()
        assertEquals(3_600_000L, SessionManager(store).current.accessLifetimeMs)
    }

    // ---------------------------------------------------------------- a lost refresh response is retried with the same token

    @Test fun timeoutDuringRefreshLeavesTheTokenAndSessionUnchangedAndARetrySucceedsWithTheSameToken() = runBlocking {
        signIn(expiresIn = 10); val sent = mutableListOf<String>(); var fail = true
        val r = refresher { sent += it.refreshToken; if (fail) throw SocketTimeoutException("lost response") else tokens("acc-2", "rfr_2") }
        assertEquals(RefreshOutcome.Transient, r.refreshNow())
        assertEquals("rfr_old", env.session.current.refreshToken); assertEquals("acc-old", env.session.current.token); assertTrue(env.session.current.loggedIn); assertFalse(env.session.current.expired)
        fail = false
        assertEquals(RefreshOutcome.Refreshed, r.refreshNow())
        assertEquals(listOf("rfr_old", "rfr_old"), sent)                    // the retry replays the token we still hold
        assertEquals("rfr_2", env.session.current.refreshToken)
    }

    @Test fun ioExceptionsAlsoKeepTheStoredTokenAcrossSeveralFailedAttempts() = runBlocking {
        val store = MemoryKeyValueStore(); val s = SessionManager(store); signIn(expiresIn = 3600, session = s); now += 3_540_000
        val r = refresher(s) { throw IOException("connection reset") }
        repeat(3) { assertEquals(RefreshOutcome.Transient, r.refreshIfNeeded()) }
        assertEquals("rfr_old", SessionManager(store).current.refreshToken)
    }

    @Test fun signOutRevokesThisDeviceThenClearsLocalState() = runBlocking {
        signIn(); env.route("POST", "/api/auth/logout") { env.ok("""{"ok":true}""") }
        env.repo.signOut()
        assertEquals(1, env.count("POST", "/api/auth/logout")); assertTrue(env.written.single().contains("\"refresh_token\":\"rfr_old\""))
        assertFalse(env.session.current.loggedIn); assertNull(env.session.current.refreshToken)
    }

    @Test fun signOutClearsLocallyEvenWhenTheServerFailsOrIsUnreachable() = runBlocking {
        signIn(); env.route("POST", "/api/auth/logout") { env.ok("boom", 500) }
        env.repo.signOut(); assertFalse(env.session.current.loggedIn)
        signIn(); env.server.shutdown(); env.repo.signOut(); assertFalse(env.session.current.loggedIn); assertNull(env.session.current.refreshToken)
    }

    @Test fun signOutOfALegacySessionMakesNoServerCall() = runBlocking {
        signIn(refresh = null); env.route("POST", "/api/auth/logout") { env.ok("{}") }
        env.repo.signOut(); assertEquals(0, env.count("POST", "/api/auth/logout")); assertFalse(env.session.current.loggedIn)
    }

    // ---------------------------------------------------------------- secrets never leak

    @Test fun tokensNeverAppearInToStringOrExceptionText() {
        signIn(access = "SECRET-ACCESS", refresh = "rfr_SECRETVALUE")
        val texts = listOf(env.session.current.toString(), env.session.state.value.toString(), tokens("SECRET-ACCESS", "rfr_SECRETVALUE").toString(), RefreshRequest("rfr_SECRETVALUE").toString(), LogoutRequest("rfr_SECRETVALUE").toString())
        texts.forEach { assertFalse(it, it.contains("SECRET")) }
    }

    @Test fun noMainSourceLogsOrInterceptsBodiesWithTokens() {
        val root = java.io.File("src/main/java").takeIf { it.exists() } ?: java.io.File("app/src/main/java")
        val offenders = root.walkTopDown().filter { it.extension == "kt" }.filter { f ->
            val t = f.readText(); Regex("""\bLog\.[dviwe]\(""").containsMatchIn(t) || "HttpLoggingInterceptor" in t || Regex("""println\(.*(refresh|token)""", RegexOption.IGNORE_CASE).containsMatchIn(t)
        }.map { it.name }.toList()
        assertTrue("source files that log: $offenders", offenders.isEmpty())
    }

    @Test fun theRefreshTokenOnlyLivesInTheEncryptedStoreClass() {
        val root = java.io.File("src/main/java").takeIf { it.exists() } ?: java.io.File("app/src/main/java")
        val plain = root.walkTopDown().filter { it.extension == "kt" }.filter { Regex("""getSharedPreferences|PreferenceManager|DataStore""").containsMatchIn(it.readText()) }.map { it.name }.toList()
        assertTrue("plain preferences used: $plain", plain.isEmpty())
        assertNotNull(java.io.File(root, "com/rushify/mobile/data/SessionManager.kt").readText().takeIf { "EncryptedSharedPreferences" in it })
    }
}
