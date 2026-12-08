package com.personal.folio

import com.personal.folio.data.ai.AiOrchestrator
import com.personal.folio.data.local.FolioSeedData
import com.personal.folio.data.local.entity.AiProviderEntity
import com.personal.folio.data.repository.FolioBackupPayload
import com.personal.folio.data.repository.FolioRepository
import com.personal.folio.domain.model.UserPreferences
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiOrchestratorAndBackupTest {

    @Test
    fun normalizeUrlForDedup_preservesContentParamsAndStripsTrackingParams() {
        // Distinct content IDs on the same path MUST stay distinct!
        val post1 = AiOrchestrator.normalizeUrlForDedup("https://forum.example.org/view?id=101&utm_source=rss")
        val post2 = AiOrchestrator.normalizeUrlForDedup("https://forum.example.org/view?id=202&utm_source=rss")
        assertNotEquals(post1, post2)
        assertTrue(post1.contains("id=101"))
        assertTrue(post2.contains("id=202"))

        // Same article with different tracking params & fragment deduplicates to the exact same key
        val clean = AiOrchestrator.normalizeUrlForDedup("https://news.example.org/article?tid=42&t=science")
        val tracked = AiOrchestrator.normalizeUrlForDedup(
            "https://news.example.org/article?t=science&utm_medium=social&fbclid=abc123&tid=42&spm=1.2.3&ref=home#comments"
        )
        assertEquals(clean, tracked)
        assertFalse(tracked.contains("utm_"))
        assertFalse(tracked.contains("fbclid"))
        assertFalse(tracked.contains("spm="))
        assertFalse(tracked.contains("ref="))
        assertFalse(tracked.contains("#comments"))
    }

    @Test
    fun backupPayload_redactsApiKeysAndPreservesScheduleFieldsWithBackwardCompatibility() {
        val prefs = UserPreferences(
            autoRefreshEnabled = true,
            autoRefreshIntervalHours = 6,
            dailyBriefingScheduleEnabled = true,
            dailyBriefingHour = 8,
            dailyBriefingMinute = 15
        )
        val providers = listOf(
            AiProviderEntity(
                id = 1,
                name = "Gemini",
                baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai/",
                apiKey = "sk-super-secret-plaintext-key",
                modelId = "gemini-2.5-flash",
                isDefault = true
            )
        )

        val payload = FolioRepository.buildBackupPayload(
            prefs = prefs,
            categories = emptyList(),
            feeds = emptyList(),
            articles = emptyList(),
            dailyBriefings = emptyList(),
            aiProviders = providers,
            tokenUsages = emptyList()
        )

        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val serialized = json.encodeToString(payload)

        assertFalse("Plaintext API key must never be exported in backup JSON", serialized.contains("sk-super-secret-plaintext-key"))
        assertEquals("", payload.aiProviders.single().apiKey)
        assertEquals("gemini-2.5-flash", payload.aiProviders.single().modelId)
        assertTrue(payload.autoRefreshEnabled)
        assertEquals(6, payload.autoRefreshIntervalHours)
        assertTrue(payload.dailyBriefingScheduleEnabled)
        assertEquals(8, payload.dailyBriefingHour)
        assertEquals(15, payload.dailyBriefingMinute)

        // Legacy v1 backup JSON without schedule fields still deserializes cleanly with defaults
        val legacyJson = """{"schemaVersion":1,"themeMode":"CHARCOAL_DUSK","fontSizeSp":18.0}"""
        val decodedLegacy = json.decodeFromString<FolioBackupPayload>(legacyJson)
        assertEquals("CHARCOAL_DUSK", decodedLegacy.themeMode)
        assertFalse(decodedLegacy.autoRefreshEnabled)
        assertEquals(4, decodedLegacy.autoRefreshIntervalHours)
        assertFalse(decodedLegacy.dailyBriefingScheduleEnabled)
        assertEquals(7, decodedLegacy.dailyBriefingHour)
        assertEquals(30, decodedLegacy.dailyBriefingMinute)
    }

    @Test
    fun seededDefaultAiProviders_useValidCurrentModelIds() {
        val providers = FolioSeedData.defaultAiProviders()
        val gemini = providers.first { it.name == "Gemini" }
        val deepseek = providers.first { it.name == "DeepSeek" }
        assertEquals("gemini-2.5-flash", gemini.modelId)
        assertEquals("deepseek-chat", deepseek.modelId)
    }
}
