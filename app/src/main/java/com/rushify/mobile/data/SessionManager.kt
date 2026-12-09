package com.rushify.mobile.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

interface KeyValueStore {
    fun get(key: String): String?
    fun put(key: String, value: String?)
    fun clear()
    /** One write for several keys, so a rotated refresh token and its access token never land half-saved. */
    fun putAll(values: Map<String, String?>) { values.forEach { (k, v) -> put(k, v) } }
}

class MemoryKeyValueStore : KeyValueStore {
    private val map = HashMap<String, String>()
    @Synchronized override fun get(key: String) = map[key]
    @Synchronized override fun putAll(values: Map<String, String?>) { values.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v } }
    @Synchronized override fun put(key: String, value: String?) { if (value == null) map.remove(key) else map[key] = value }
    @Synchronized override fun clear() = map.clear()
}

/** Keystore-backed storage. Only the JWT is ever stored for credentials; the password never is. */
class EncryptedKeyValueStore(context: Context) : KeyValueStore {
    private val prefs: SharedPreferences = EncryptedSharedPreferences.create(
        context,
        "rushify_session",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )
    override fun get(key: String) = prefs.getString(key, null)
    override fun put(key: String, value: String?) = prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
    override fun clear() = prefs.edit().clear().apply()
    override fun putAll(values: Map<String, String?>) {
        prefs.edit().apply { values.forEach { (k, v) -> if (v == null) remove(k) else putString(k, v) } }.commit()
    }
}

data class SessionState(
    val serverUrl: String? = null,
    val token: String? = null,
    val userId: Int? = null,
    val username: String? = null,
    val role: String? = null,
    val baseCurrency: String = "GBP",
    val expired: Boolean = false,
    /** From /auth/me `property_beta_enabled` (the server already counts admins). Gates the Property entry. */
    val propertyBeta: Boolean = false,
    /** Rotating refresh token (mobile login). Null for a session saved by an older app version: that one keeps working until it expires. */
    val refreshToken: String? = null,
    /** When the access token stops working (epoch ms); null when unknown (legacy sessions). */
    val accessExpiresAtMs: Long? = null,
    /** The access token's lifetime from `expires_in` (ms), so the refresh leeway can be scaled to it. Null for legacy sessions. */
    val accessLifetimeMs: Long? = null,
) {
    val hasRefreshToken get() = !refreshToken.isNullOrEmpty()
    /** Never print the tokens, even by accident (logs, crash reports, assertion messages). */
    override fun toString() = "SessionState(server=$serverUrl, user=$username, loggedIn=$loggedIn, refresh=${if (hasRefreshToken) "set" else "none"})"
    val isAdmin get() = role.equals("admin", ignoreCase = true)
    val loggedIn get() = !token.isNullOrEmpty() && serverUrl != null
    val cleartext get() = serverUrl?.startsWith("http://") == true
    /** Cache scope: server + user, so data never leaks across accounts or servers. */
    val cacheScope get() = "$serverUrl|$userId"
}

class SessionManager(private val store: KeyValueStore) {
    private val _state = MutableStateFlow(load())
    val state: StateFlow<SessionState> get() = _state
    val current get() = _state.value

    private fun load() = SessionState(
        serverUrl = store.get(K_SERVER),
        token = store.get(K_TOKEN),
        userId = store.get(K_USER_ID)?.toIntOrNull(),
        username = store.get(K_USERNAME),
        role = store.get(K_ROLE),
        baseCurrency = store.get(K_CCY) ?: "GBP",
        propertyBeta = store.get(K_PROPERTY_BETA) == "1",
        refreshToken = store.get(K_REFRESH),
        accessExpiresAtMs = store.get(K_ACCESS_EXP)?.toLongOrNull(),
        accessLifetimeMs = store.get(K_ACCESS_LIFE)?.toLongOrNull(),
    )

    /** Changing the server drops the session. Returns true when the server actually changed. */
    @Synchronized fun setServer(url: String): Boolean {
        if (url == current.serverUrl) return false
        store.put(K_TOKEN, null); store.put(K_USER_ID, null); store.put(K_USERNAME, null); store.put(K_ROLE, null); store.put(K_PROPERTY_BETA, null); clearRefresh()
        store.put(K_SERVER, url)
        _state.value = SessionState(serverUrl = url)
        return true
    }

    private fun clearRefresh() = store.putAll(mapOf(K_REFRESH to null, K_ACCESS_EXP to null, K_ACCESS_LIFE to null))

    /** Stores a login. [tokens] carries the refresh token and expiry for a mobile login; without it the session is a legacy one. */
    @Synchronized fun saveLogin(token: String, me: Me, tokens: TokenResponse? = null, nowMs: Long = System.currentTimeMillis()) {
        val refresh = tokens?.refreshToken?.takeIf { it.isNotEmpty() }
        val exp = if (refresh != null) tokens?.expiresIn?.let { nowMs + it * 1000 } else null
        val life = if (refresh != null) tokens?.expiresIn?.let { it * 1000 } else null
        store.putAll(mapOf(K_REFRESH to refresh, K_ACCESS_EXP to exp?.toString(), K_ACCESS_LIFE to life?.toString()))
        store.put(K_TOKEN, token); store.put(K_USER_ID, me.id.toString())
        store.put(K_USERNAME, me.username); store.put(K_CCY, me.baseCurrency); store.put(K_ROLE, me.role)
        store.put(K_PROPERTY_BETA, if (me.propertyBetaEnabled) "1" else "0")
        _state.value = _state.value.copy(token = token, userId = me.id, username = me.username, role = me.role, baseCurrency = me.baseCurrency, expired = false, propertyBeta = me.propertyBetaEnabled, refreshToken = refresh, accessExpiresAtMs = exp, accessLifetimeMs = life)
    }

    /**
     * Persists a rotated token set in one write. [usedRefreshToken] is the one that was sent: if the session has since been
     * signed out or replaced by another login, the result is dropped instead of resurrecting it. Returns whether it was stored.
     */
    @Synchronized fun applyRefresh(usedRefreshToken: String, t: TokenResponse, nowMs: Long = System.currentTimeMillis()): Boolean {
        val newRefresh = t.refreshToken?.takeIf { it.isNotEmpty() } ?: return false
        if (current.refreshToken != usedRefreshToken || current.serverUrl == null) return false
        val exp = t.expiresIn?.let { nowMs + it * 1000 }
        val life = t.expiresIn?.let { it * 1000 }
        store.putAll(mapOf(K_REFRESH to newRefresh, K_ACCESS_EXP to exp?.toString(), K_ACCESS_LIFE to life?.toString(), K_TOKEN to t.accessToken))
        _state.value = _state.value.copy(token = t.accessToken, refreshToken = newRefresh, accessExpiresAtMs = exp, accessLifetimeMs = life, expired = false)
        return true
    }

    /** Re-read from /auth/me while signed in (an admin can switch the beta on or off at any time). */
    @Synchronized fun setPropertyBeta(enabled: Boolean) {
        if (current.propertyBeta == enabled) return
        store.put(K_PROPERTY_BETA, if (enabled) "1" else "0")
        _state.value = _state.value.copy(propertyBeta = enabled)
    }

    /** Single-flight: concurrent 401s clear the session once. Returns true for the caller that cleared it. */
    @Synchronized fun expire(): Boolean {
        if (current.token == null) return false
        store.put(K_TOKEN, null); clearRefresh()
        _state.value = _state.value.copy(token = null, expired = true, refreshToken = null, accessExpiresAtMs = null, accessLifetimeMs = null)
        return true
    }

    @Synchronized fun logout() {
        store.put(K_TOKEN, null); store.put(K_USER_ID, null); store.put(K_USERNAME, null); store.put(K_ROLE, null); store.put(K_PROPERTY_BETA, null); clearRefresh()
        _state.value = _state.value.copy(token = null, userId = null, username = null, role = null, expired = false, propertyBeta = false, refreshToken = null, accessExpiresAtMs = null, accessLifetimeMs = null)
    }

    @Synchronized fun clearServer() {
        clearRefresh(); store.put(K_SERVER, null); store.put(K_TOKEN, null); store.put(K_USER_ID, null); store.put(K_USERNAME, null); store.put(K_ROLE, null); store.put(K_PROPERTY_BETA, null)
        _state.value = SessionState()
    }

    fun clearExpiredFlag() { _state.value = _state.value.copy(expired = false) }

    fun cleartextAcknowledged(serverUrl: String) = store.get(K_ACK + serverUrl) == "1"
    fun acknowledgeCleartext(serverUrl: String) = store.put(K_ACK + serverUrl, "1")

    var hideBalances: Boolean
        get() = store.get(K_HIDE) == "1"
        set(v) = store.put(K_HIDE, if (v) "1" else "0")
    /** "Hide in app switcher": on unless switched off (the iOS default). */
    var screenPrivacy: Boolean
        get() = store.get(K_PRIVACY) != "0"
        set(v) = store.put(K_PRIVACY, if (v) "1" else "0")
    var biometricLock: Boolean
        get() = store.get(K_BIO) == "1"
        set(v) = store.put(K_BIO, if (v) "1" else "0")
    /** Blue and orange instead of green and red for gains and losses. */
    var colorBlindPalette: Boolean
        get() = store.get(K_CB) == "1"
        set(v) = store.put(K_CB, if (v) "1" else "0")
    /** Seconds in the background before the app locks again; 0 locks every time. Default one minute. */
    var lockTimeoutSec: Int
        get() = store.get(K_LOCK_TIMEOUT)?.toIntOrNull() ?: 60
        set(v) = store.put(K_LOCK_TIMEOUT, v.toString())
    var notificationsEnabled: Boolean
        get() = store.get(K_NOTIF) != "0"
        set(v) = store.put(K_NOTIF, if (v) "1" else "0")
    var lastNotifiedSyncId: Int
        get() = store.get(K_LAST_SYNC)?.toIntOrNull() ?: 0
        set(v) = store.put(K_LAST_SYNC, v.toString())

    private companion object {
        const val K_SERVER = "server"; const val K_TOKEN = "token"; const val K_USER_ID = "user_id"
        const val K_USERNAME = "username"; const val K_CCY = "ccy"; const val K_ACK = "ack:"
        const val K_HIDE = "hide"; const val K_PRIVACY = "privacy"; const val K_BIO = "bio"
        const val K_CB = "colorblind"; const val K_LOCK_TIMEOUT = "lock_timeout"
        const val K_REFRESH = "refresh_token"; const val K_ACCESS_EXP = "access_exp_ms"; const val K_ACCESS_LIFE = "access_life_ms"
        const val K_PROPERTY_BETA = "property_beta"; const val K_NOTIF = "notif"; const val K_LAST_SYNC = "last_sync"; const val K_ROLE = "role"
    }
}
