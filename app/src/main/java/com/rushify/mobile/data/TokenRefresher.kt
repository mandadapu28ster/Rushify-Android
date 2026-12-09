package com.rushify.mobile.data

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import retrofit2.HttpException

/** What happened when the session was asked to refresh. Only [SignedOut] ends the session. */
enum class RefreshOutcome {
    /** A new token pair was stored (by this call, or by another caller that held the lock first). */
    Refreshed,
    /** Nothing to do: the access token is still good. */
    NotNeeded,
    /** Legacy session (no refresh token) or not signed in: left exactly as it is. */
    NoRefreshToken,
    /** The server refused the refresh token for good (invalid, expired, reused, revoked, inactive): the session was cleared. */
    SignedOut,
    /** Network error, timeout, 429 or 5xx: the session is kept and the caller should try again later. */
    Transient,
}

/** The only 401 codes from /auth/refresh that mean "this device is no longer signed in". */
val REFRESH_FATAL_CODES = setOf("invalid", "expired", "reused", "revoked", "inactive")

object RefreshPolicy {
    const val EARLY_MS = 2 * 60 * 1000L

    /**
     * How early to refresh: two minutes, but never more than a quarter of the access token's lifetime. With a fixed leeway a
     * short-lived token (a 60 s test server) would count as "about to expire" on every request and rotate the refresh token each time.
     */
    fun leewayMs(lifetimeMs: Long?): Long = if (lifetimeMs == null || lifetimeMs <= 0) EARLY_MS else minOf(EARLY_MS, lifetimeMs / 4)

    /** Refresh when the access token has expired, is within the leeway of expiring, or its expiry is unknown. Legacy sessions never. */
    fun needsRefresh(s: SessionState, nowMs: Long): Boolean {
        if (!s.loggedIn || !s.hasRefreshToken) return false
        val exp = s.accessExpiresAtMs ?: return true
        return exp - nowMs <= leewayMs(s.accessLifetimeMs)
    }

    /** The periodic background job exists only for a signed-in session that has a refresh token. */
    fun backgroundJobEnabled(s: SessionState) = s.loggedIn && s.hasRefreshToken

    /** Classifies a failed refresh call. Only a clear 401 with a fatal code signs the user out. */
    fun isFatal(t: Throwable): Boolean {
        if (t !is HttpException || t.code() != 401) return false
        val raw = runCatching { t.response()?.errorBody()?.string() }.getOrNull() ?: return false
        return fatalCode(raw) != null
    }

    fun fatalCode(rawBody: String): String? {
        val detail = (runCatching { AppJson.parseToJsonElement(rawBody) }.getOrNull() as? JsonObject)?.get("detail")
        val code = ((detail as? JsonObject)?.get("code") as? JsonPrimitive)?.content ?: (detail as? JsonPrimitive)?.content
        return code?.takeIf { it in REFRESH_FATAL_CODES }
    }
}

/**
 * Keeps the session alive with rotating refresh tokens. One instance is shared by the UI, the OkHttp interceptor and the
 * workers, and a [Mutex] makes sure only one refresh is ever in flight: rotation kills the old token, so two parallel
 * refreshes with the same token would otherwise sign the user out.
 */
class TokenRefresher(
    private val session: SessionManager,
    private val transport: suspend (RefreshRequest) -> TokenResponse,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()

    /** Proactive: app start, foreground, workers. Does nothing unless the access token is near expiry. */
    suspend fun refreshIfNeeded(): RefreshOutcome {
        val s0 = session.current
        if (!s0.loggedIn || !s0.hasRefreshToken) return RefreshOutcome.NoRefreshToken
        if (!RefreshPolicy.needsRefresh(s0, clock())) return RefreshOutcome.NotNeeded
        return mutex.withLock {
            val s = session.current
            when {
                !s.loggedIn || !s.hasRefreshToken -> RefreshOutcome.NoRefreshToken
                !RefreshPolicy.needsRefresh(s, clock()) -> RefreshOutcome.Refreshed // another caller refreshed while we waited
                else -> doRefresh(s)
            }
        }
    }

    /** Periodic background job: roll the refresh token's window even when the access token is still fresh. */
    suspend fun refreshNow(): RefreshOutcome {
        if (!session.current.loggedIn || !session.current.hasRefreshToken) return RefreshOutcome.NoRefreshToken
        return mutex.withLock { val s = session.current; if (!s.loggedIn || !s.hasRefreshToken) RefreshOutcome.NoRefreshToken else doRefresh(s) }
    }

    /** Reactive: a request got 401 while sending [staleToken]. If someone already replaced that token, just retry with the new one. */
    suspend fun refreshAfter401(staleToken: String?): RefreshOutcome {
        val s0 = session.current
        if (!s0.loggedIn || !s0.hasRefreshToken) return RefreshOutcome.NoRefreshToken
        return mutex.withLock {
            val s = session.current
            when {
                !s.loggedIn || !s.hasRefreshToken -> RefreshOutcome.NoRefreshToken
                s.token != staleToken -> RefreshOutcome.Refreshed
                else -> doRefresh(s)
            }
        }
    }

    private suspend fun doRefresh(s: SessionState): RefreshOutcome {
        val used = s.refreshToken!!
        return try {
            val t = transport(RefreshRequest(used))
            when {
                session.applyRefresh(used, t, clock()) -> RefreshOutcome.Refreshed
                session.current.refreshToken == used -> RefreshOutcome.Transient // a 200 without a new refresh token: keep the old one, retry later
                else -> RefreshOutcome.NoRefreshToken // signed out or switched account while the call was in flight: drop the result
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            if (RefreshPolicy.isFatal(t)) { session.expire(); RefreshOutcome.SignedOut }
            else RefreshOutcome.Transient // IOException, timeout, 429, 5xx, anything unclear: never sign out on a guess
        }
    }
}
