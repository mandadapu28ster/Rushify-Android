package com.rushify.mobile.ui

import com.rushify.mobile.data.Health

/** Wording for the two different versions the app shows: the app's own, and the server's (from GET /api/health). Pure, so it is unit tested. */
object VersionText {
    const val UNAVAILABLE = "Server version unavailable"
    const val CHECKING = "Checking server version…"

    /** [health] is null when the call failed or has not finished; [checked] says whether it has finished. */
    fun server(health: Health?, checked: Boolean = true): String {
        if (health == null) return if (checked) UNAVAILABLE else CHECKING
        val v = health.version.trim().removePrefix("v").removePrefix("V").trim()
        return if (v.isEmpty()) UNAVAILABLE else "Server v$v"
    }

    fun app(name: String?, code: Long?): String {
        val n = name?.trim().orEmpty()
        return when {
            n.isEmpty() -> "Rushify for Android"
            code == null -> "Rushify for Android $n"
            else -> "Rushify for Android $n ($code)"
        }
    }
}
