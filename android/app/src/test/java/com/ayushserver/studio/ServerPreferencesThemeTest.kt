package com.ayushserver.studio

import androidx.appcompat.app.AppCompatDelegate
import org.junit.Assert.assertEquals
import org.junit.Test

class ServerPreferencesThemeTest {

    @Test
    fun normalizeThemeModeSupportsSystemBlackAndLight() {
        assertEquals(ServerPreferences.THEME_LIGHT, ServerPreferences.normalizeThemeMode("light"))
        assertEquals(ServerPreferences.THEME_LIGHT, ServerPreferences.normalizeThemeMode(" LIGHT "))
        assertEquals(ServerPreferences.THEME_SYSTEM, ServerPreferences.normalizeThemeMode("system"))
        assertEquals(ServerPreferences.THEME_BLACK, ServerPreferences.normalizeThemeMode("black"))
        assertEquals(ServerPreferences.THEME_BLACK, ServerPreferences.normalizeThemeMode(null))
        assertEquals(ServerPreferences.THEME_BLACK, ServerPreferences.normalizeThemeMode("unknown"))
    }

    @Test
    fun resolveNightModeMapsToAppCompatDelegates() {
        assertEquals(
            AppCompatDelegate.MODE_NIGHT_NO,
            ServerPreferences.resolveNightMode(ServerPreferences.THEME_LIGHT)
        )
        assertEquals(
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
            ServerPreferences.resolveNightMode(ServerPreferences.THEME_SYSTEM)
        )
        assertEquals(
            AppCompatDelegate.MODE_NIGHT_YES,
            ServerPreferences.resolveNightMode(ServerPreferences.THEME_BLACK)
        )
    }
}
