package com.rushify.mobile.ui

import com.rushify.mobile.data.Health
import org.junit.Assert.assertEquals
import org.junit.Test

class VersionTextTest {
    @Test fun loadedServerVersionIsLabelledAsTheServers() = assertEquals("Server v0.4.3", VersionText.server(Health(version = "0.4.3")))
    @Test fun aLeadingVIsNotDoubled() = assertEquals("Server v0.4.3", VersionText.server(Health(version = " v0.4.3 ")))
    @Test fun emptyVersionIsUnavailable() = assertEquals("Server version unavailable", VersionText.server(Health(version = "")))
    @Test fun blankVersionIsUnavailable() = assertEquals("Server version unavailable", VersionText.server(Health(version = "   ")))
    @Test fun failedCallIsUnavailable() = assertEquals("Server version unavailable", VersionText.server(null, checked = true))
    @Test fun notYetCheckedSaysChecking() = assertEquals("Checking server version…", VersionText.server(null, checked = false))
    @Test fun appLineHasNameAndCode() = assertEquals("Rushify for Android 0.1.0 (1)", VersionText.app("0.1.0", 1))
    @Test fun appLineWithoutCode() = assertEquals("Rushify for Android 0.1.0", VersionText.app("0.1.0", null))
    @Test fun appLineWithoutAnythingIsJustTheName() { assertEquals("Rushify for Android", VersionText.app(null, null)); assertEquals("Rushify for Android", VersionText.app("  ", 3)) }
    @Test fun appAndServerLinesNeverShareAFormat() = assert(!VersionText.app("0.1.0", 1).contains("Server") && VersionText.server(Health(version = "0.4.3")).startsWith("Server v"))
}
