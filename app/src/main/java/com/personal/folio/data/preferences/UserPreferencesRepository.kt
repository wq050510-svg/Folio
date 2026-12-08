package com.personal.folio.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.personal.folio.domain.model.PromptConfig
import com.personal.folio.domain.model.PromptDefaults
import com.personal.folio.domain.model.ProxyProtocol
import com.personal.folio.domain.model.ProxySettings
import com.personal.folio.domain.model.ThemeMode
import com.personal.folio.domain.model.UserPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.folioDataStore: DataStore<Preferences> by preferencesDataStore(name = "folio_settings")

@Singleton
class UserPreferencesRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val FOLLOW_SYSTEM_DARK_MODE = booleanPreferencesKey("follow_system_dark_mode")
        val DARK_THEME_CHOICE = stringPreferencesKey("dark_theme_choice")
        val FONT_SIZE_SP = floatPreferencesKey("font_size_sp")
        val PROXY_PROTOCOL = stringPreferencesKey("proxy_protocol")
        val PROXY_HOST = stringPreferencesKey("proxy_host")
        val PROXY_PORT = intPreferencesKey("proxy_port")
        val USE_PROXY_RSS = booleanPreferencesKey("use_proxy_rss")
        val USE_PROXY_AI = booleanPreferencesKey("use_proxy_ai")
        val PROMPT_CLASSIFY = stringPreferencesKey("prompt_classify")
        val PROMPT_TRANSLATE = stringPreferencesKey("prompt_translate")
        val PROMPT_SUMMARY = stringPreferencesKey("prompt_summary")
        val PROMPT_BRIEFING = stringPreferencesKey("prompt_briefing")
        val AUTO_REFRESH_ENABLED = booleanPreferencesKey("auto_refresh_enabled")
        val AUTO_REFRESH_INTERVAL_HOURS = intPreferencesKey("auto_refresh_interval_hours")
        val DAILY_BRIEFING_ENABLED = booleanPreferencesKey("daily_briefing_enabled")
        val DAILY_BRIEFING_HOUR = intPreferencesKey("daily_briefing_hour")
        val DAILY_BRIEFING_MINUTE = intPreferencesKey("daily_briefing_minute")
        val SYNCED_COOKIES_JSON = stringPreferencesKey("synced_cookies_json")
    }

    val preferencesFlow: Flow<UserPreferences> = context.folioDataStore.data.map { prefs ->
        UserPreferences(
            themeMode = prefs[Keys.THEME_MODE]?.let { name ->
                ThemeMode.entries.firstOrNull { it.name == name }
            } ?: ThemeMode.DAYLIGHT_PAPER,
            followSystemDarkMode = prefs[Keys.FOLLOW_SYSTEM_DARK_MODE] ?: false,
            darkThemeChoice = prefs[Keys.DARK_THEME_CHOICE]?.let { name ->
                ThemeMode.entries.firstOrNull { it.name == name && it != ThemeMode.DAYLIGHT_PAPER }
            } ?: ThemeMode.CHARCOAL_DUSK,
            fontSizeSp = (prefs[Keys.FONT_SIZE_SP] ?: 16.5f).coerceIn(13.5f, 22.0f),
            proxySettings = ProxySettings(
                protocol = prefs[Keys.PROXY_PROTOCOL]?.let { name ->
                    ProxyProtocol.entries.firstOrNull { it.name == name }
                } ?: ProxyProtocol.HTTP,
                host = (prefs[Keys.PROXY_HOST] ?: "127.0.0.1").trim().ifBlank { "127.0.0.1" },
                port = (prefs[Keys.PROXY_PORT] ?: 7890).coerceIn(1, 65535),
                useProxyForRss = prefs[Keys.USE_PROXY_RSS] ?: false,
                useProxyForAi = prefs[Keys.USE_PROXY_AI] ?: false
            ),
            prompts = PromptConfig(
                classifyPrompt = prefs[Keys.PROMPT_CLASSIFY] ?: PromptDefaults.CLASSIFY_FEED,
                translatePrompt = prefs[Keys.PROMPT_TRANSLATE] ?: PromptDefaults.TRANSLATE_ARTICLE,
                summaryPrompt = prefs[Keys.PROMPT_SUMMARY] ?: PromptDefaults.SUMMARIZE_ARTICLE,
                briefingPrompt = prefs[Keys.PROMPT_BRIEFING] ?: PromptDefaults.DAILY_BRIEFING
            ),
            autoRefreshEnabled = prefs[Keys.AUTO_REFRESH_ENABLED] ?: false,
            autoRefreshIntervalHours = (prefs[Keys.AUTO_REFRESH_INTERVAL_HOURS] ?: 4).coerceIn(1, 24),
            dailyBriefingScheduleEnabled = prefs[Keys.DAILY_BRIEFING_ENABLED] ?: false,
            dailyBriefingHour = (prefs[Keys.DAILY_BRIEFING_HOUR] ?: 7).coerceIn(0, 23),
            dailyBriefingMinute = (prefs[Keys.DAILY_BRIEFING_MINUTE] ?: 30).coerceIn(0, 59)
        )
    }

    suspend fun getPreferences(): UserPreferences = preferencesFlow.first()

    suspend fun setThemeMode(mode: ThemeMode) {
        context.folioDataStore.edit {
            it[Keys.THEME_MODE] = mode.name
            it[Keys.FOLLOW_SYSTEM_DARK_MODE] = false
        }
    }

    suspend fun setFollowSystemDarkMode(enabled: Boolean) {
        context.folioDataStore.edit { it[Keys.FOLLOW_SYSTEM_DARK_MODE] = enabled }
    }

    suspend fun setDarkThemeChoice(mode: ThemeMode) {
        val safeDark = if (mode == ThemeMode.DAYLIGHT_PAPER) ThemeMode.CHARCOAL_DUSK else mode
        context.folioDataStore.edit { it[Keys.DARK_THEME_CHOICE] = safeDark.name }
    }

    suspend fun setFontSizeSp(sizeSp: Float) {
        context.folioDataStore.edit { it[Keys.FONT_SIZE_SP] = sizeSp.coerceIn(13.5f, 22.0f) }
    }

    suspend fun updateProxySettings(settings: ProxySettings) {
        context.folioDataStore.edit { prefs ->
            prefs[Keys.PROXY_PROTOCOL] = settings.protocol.name
            prefs[Keys.PROXY_HOST] = settings.host.trim()
            prefs[Keys.PROXY_PORT] = settings.port
            prefs[Keys.USE_PROXY_RSS] = settings.useProxyForRss
            prefs[Keys.USE_PROXY_AI] = settings.useProxyForAi
        }
    }

    suspend fun updatePrompts(config: PromptConfig) {
        context.folioDataStore.edit { prefs ->
            prefs[Keys.PROMPT_CLASSIFY] = config.classifyPrompt
            prefs[Keys.PROMPT_TRANSLATE] = config.translatePrompt
            prefs[Keys.PROMPT_SUMMARY] = config.summaryPrompt
            prefs[Keys.PROMPT_BRIEFING] = config.briefingPrompt
        }
    }

    suspend fun resetPromptsToDefault() {
        updatePrompts(PromptConfig())
    }

    suspend fun updateAutoRefresh(enabled: Boolean, intervalHours: Int = 4) {
        context.folioDataStore.edit { prefs ->
            prefs[Keys.AUTO_REFRESH_ENABLED] = enabled
            prefs[Keys.AUTO_REFRESH_INTERVAL_HOURS] = intervalHours.coerceIn(1, 24)
        }
    }

    suspend fun updateDailyBriefingSchedule(enabled: Boolean, hour: Int, minute: Int) {
        context.folioDataStore.edit { prefs ->
            prefs[Keys.DAILY_BRIEFING_ENABLED] = enabled
            prefs[Keys.DAILY_BRIEFING_HOUR] = hour.coerceIn(0, 23)
            prefs[Keys.DAILY_BRIEFING_MINUTE] = minute.coerceIn(0, 59)
        }
    }

    suspend fun saveSyncedCookiesJson(json: String) {
        context.folioDataStore.edit { it[Keys.SYNCED_COOKIES_JSON] = json }
    }

    suspend fun getSyncedCookiesJson(): String? =
        context.folioDataStore.data.first()[Keys.SYNCED_COOKIES_JSON]

    suspend fun restoreFromBackup(prefs: UserPreferences) {
        val safeDarkChoice = if (prefs.darkThemeChoice == ThemeMode.DAYLIGHT_PAPER) {
            ThemeMode.CHARCOAL_DUSK
        } else {
            prefs.darkThemeChoice
        }
        context.folioDataStore.edit { store ->
            store[Keys.THEME_MODE] = prefs.themeMode.name
            store[Keys.FOLLOW_SYSTEM_DARK_MODE] = prefs.followSystemDarkMode
            store[Keys.DARK_THEME_CHOICE] = safeDarkChoice.name
            store[Keys.FONT_SIZE_SP] = prefs.fontSizeSp.coerceIn(13.5f, 22.0f)
            store[Keys.PROXY_PROTOCOL] = prefs.proxySettings.protocol.name
            store[Keys.PROXY_HOST] = prefs.proxySettings.host.trim().ifBlank { "127.0.0.1" }
            store[Keys.PROXY_PORT] = prefs.proxySettings.port.coerceIn(1, 65535)
            store[Keys.USE_PROXY_RSS] = prefs.proxySettings.useProxyForRss
            store[Keys.USE_PROXY_AI] = prefs.proxySettings.useProxyForAi
            store[Keys.PROMPT_CLASSIFY] = prefs.prompts.classifyPrompt
            store[Keys.PROMPT_TRANSLATE] = prefs.prompts.translatePrompt
            store[Keys.PROMPT_SUMMARY] = prefs.prompts.summaryPrompt
            store[Keys.PROMPT_BRIEFING] = prefs.prompts.briefingPrompt
            store[Keys.AUTO_REFRESH_ENABLED] = prefs.autoRefreshEnabled
            store[Keys.AUTO_REFRESH_INTERVAL_HOURS] = prefs.autoRefreshIntervalHours.coerceIn(1, 24)
            store[Keys.DAILY_BRIEFING_ENABLED] = prefs.dailyBriefingScheduleEnabled
            store[Keys.DAILY_BRIEFING_HOUR] = prefs.dailyBriefingHour.coerceIn(0, 23)
            store[Keys.DAILY_BRIEFING_MINUTE] = prefs.dailyBriefingMinute.coerceIn(0, 59)
        }
    }

    suspend fun resetAllToCleanDefaults() {
        context.folioDataStore.edit { it.clear() }
    }
}
