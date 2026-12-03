package com.personal.folio

import com.personal.folio.domain.model.ThemeMode
import com.personal.folio.domain.model.UserPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class ThemeAndDailyResetTest {

    @Test
    fun followSystemDarkMode_switchesBetweenDaylightAndChosenDarkTheme() {
        val prefsCharcoal = UserPreferences(
            themeMode = ThemeMode.DAYLIGHT_PAPER,
            followSystemDarkMode = true,
            darkThemeChoice = ThemeMode.CHARCOAL_DUSK
        )
        assertEquals(ThemeMode.DAYLIGHT_PAPER, prefsCharcoal.resolveEffectiveThemeMode(isSystemDark = false))
        assertEquals(ThemeMode.CHARCOAL_DUSK, prefsCharcoal.resolveEffectiveThemeMode(isSystemDark = true))

        val prefsOled = prefsCharcoal.copy(darkThemeChoice = ThemeMode.BEDTIME_OLED)
        assertEquals(ThemeMode.DAYLIGHT_PAPER, prefsOled.resolveEffectiveThemeMode(isSystemDark = false))
        assertEquals(ThemeMode.BEDTIME_OLED, prefsOled.resolveEffectiveThemeMode(isSystemDark = true))

        // Manual mode ignores system dark state
        val manualPrefs = UserPreferences(
            themeMode = ThemeMode.BEDTIME_OLED,
            followSystemDarkMode = false,
            darkThemeChoice = ThemeMode.CHARCOAL_DUSK
        )
        assertEquals(ThemeMode.BEDTIME_OLED, manualPrefs.resolveEffectiveThemeMode(isSystemDark = false))
        assertEquals(ThemeMode.BEDTIME_OLED, manualPrefs.resolveEffectiveThemeMode(isSystemDark = true))
    }

    @Test
    fun isoDateComparison_strictlyOrdersYesterdayBeforeToday() {
        val today = LocalDate.of(2026, 12, 3).format(DateTimeFormatter.ISO_LOCAL_DATE)
        val yesterday = LocalDate.of(2026, 12, 2).format(DateTimeFormatter.ISO_LOCAL_DATE)
        val lastMonth = LocalDate.of(2026, 11, 30).format(DateTimeFormatter.ISO_LOCAL_DATE)

        assertTrue(yesterday < today)
        assertTrue(lastMonth < today)
        assertTrue(!(today < today))
    }
}
