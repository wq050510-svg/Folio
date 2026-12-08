package com.personal.folio.data.ai

import com.personal.folio.domain.model.ArticleSummary
import com.personal.folio.domain.model.BriefingCitation
import com.personal.folio.domain.model.BriefingItem
import com.personal.folio.domain.model.BriefingSection
import com.personal.folio.domain.model.ParsedBriefing
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.math.ceil

private val lenientJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

object LanguageDetector {
    fun isPrimarilyChinese(text: String): Boolean {
        if (text.isBlank()) return true
        var cjkCount = 0
        var latinCount = 0
        for (ch in text) {
            val code = ch.code
            // Japanese Kana or Korean Hangul indicate non-Chinese text even if Hanzi/Kanji/Hanja appear
            if (code in 0x3040..0x309F || // Hiragana
                code in 0x30A0..0x30FF || // Katakana
                code in 0xFF66..0xFF9F || // Halfwidth Katakana
                code in 0xAC00..0xD7AF || // Hangul Syllables
                code in 0x1100..0x11FF || // Hangul Jamo
                code in 0x3130..0x318F    // Hangul Compatibility Jamo
            ) {
                return false
            }
            when {
                code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF -> cjkCount++
                ch in 'a'..'z' || ch in 'A'..'Z' -> latinCount++
            }
        }
        if (cjkCount == 0) return false
        if (latinCount == 0) return true
        val total = cjkCount + latinCount
        return cjkCount.toFloat() / total.toFloat() >= 0.30f || cjkCount >= 6
    }
}

object ClassificationParser {
    fun parseCategoryName(rawResponse: String, allowedCategories: List<String>): String? {
        if (rawResponse.isBlank() || allowedCategories.isEmpty()) return null
        val cleaned = stripMarkdownFences(rawResponse)

        // Extract JSON object substring if surrounded by extra text
        val jsonSnippet = extractJsonObjectSnippet(cleaned) ?: cleaned
        val extractedName = runCatching {
            val obj = lenientJson.parseToJsonElement(jsonSnippet) as? JsonObject ?: return null
            (obj["category"] as? JsonPrimitive)?.contentOrNull?.trim()
        }.getOrNull() ?: return null

        if (extractedName.isBlank()) return null

        // Exact match first
        allowedCategories.firstOrNull { it.equals(extractedName, ignoreCase = true) }?.let { return it }
        // Containment match fallback
        allowedCategories.firstOrNull {
            extractedName.contains(it, ignoreCase = true) || it.contains(extractedName, ignoreCase = true)
        }?.let { return it }

        return null
    }

    internal fun stripMarkdownFences(raw: String): String {
        val trimmed = raw.trim()
        val fenceRegex = Regex("^```(?:json)?\\s*([\\s\\S]*?)\\s*```$", RegexOption.IGNORE_CASE)
        return fenceRegex.find(trimmed)?.groupValues?.getOrNull(1)?.trim() ?: trimmed
    }

    internal fun extractJsonObjectSnippet(text: String): String? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start == -1 || end == -1 || end <= start) return null
        return text.substring(start, end + 1)
    }
}

object StreamingParagraphParser {
    private val markerRegex = Regex("\\[\\[\\s*P\\s*(\\d+)\\s*\\]\\]", RegexOption.IGNORE_CASE)

    fun parse(accumulatedText: String, expectedCount: Int): Map<Int, String> {
        if (accumulatedText.isBlank() || expectedCount <= 0) return emptyMap()
        val matches = markerRegex.findAll(accumulatedText).toList()
        if (matches.isNotEmpty()) {
            val result = linkedMapOf<Int, String>()
            for (i in matches.indices) {
                val current = matches[i]
                val index = current.groupValues[1].toIntOrNull() ?: continue
                val startPos = current.range.last + 1
                val endPos = if (i + 1 < matches.size) matches[i + 1].range.first else accumulatedText.length
                val body = accumulatedText.substring(startPos, endPos).trim()
                if (index in 0 until expectedCount && body.isNotEmpty()) {
                    result[index] = body
                }
            }
            return result
        }

        // Fallback if model ignored [[Pn]] markers: split by double newlines
        val fallbackParts = accumulatedText
            .replace("\r\n", "\n")
            .split(Regex("\\n{2,}"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return fallbackParts.take(expectedCount).mapIndexed { idx, s -> idx to s }.toMap()
    }
}

object TitleBatchParser {
    fun parse(rawResponse: String): Map<Long, String> {
        val cleaned = ClassificationParser.stripMarkdownFences(rawResponse)
        val result = mutableMapOf<Long, String>()

        // Support JSON array: [{"id": 1, "translated": "..."}]
        runCatching {
            val startArr = cleaned.indexOf('[')
            val endArr = cleaned.lastIndexOf(']')
            if (startArr != -1 && endArr > startArr) {
                val arr = lenientJson.parseToJsonElement(cleaned.substring(startArr, endArr + 1)) as? JsonArray
                arr?.forEach { el ->
                    val obj = el as? JsonObject ?: return@forEach
                    val idPrim = obj["id"] as? JsonPrimitive
                    val id = idPrim?.longOrNull ?: idPrim?.contentOrNull?.toLongOrNull()
                    val title = (obj["translated"] as? JsonPrimitive)?.contentOrNull
                        ?: (obj["title"] as? JsonPrimitive)?.contentOrNull
                    if (id != null && !title.isNullOrBlank()) {
                        result[id] = title.trim()
                    }
                }
            }
        }
        if (result.isNotEmpty()) return result

        // Support JSON object map: {"1": "译文", "2": "译文"} or {"items": [...]}
        runCatching {
            val snippet = ClassificationParser.extractJsonObjectSnippet(cleaned) ?: cleaned
            val obj = lenientJson.parseToJsonElement(snippet) as? JsonObject ?: return@runCatching
            (obj["items"] as? JsonArray)?.forEach { el ->
                val itemObj = el as? JsonObject ?: return@forEach
                val idPrim = itemObj["id"] as? JsonPrimitive
                val id = idPrim?.longOrNull ?: idPrim?.contentOrNull?.toLongOrNull()
                val title = (itemObj["translated"] as? JsonPrimitive)?.contentOrNull
                    ?: (itemObj["title"] as? JsonPrimitive)?.contentOrNull
                if (id != null && !title.isNullOrBlank()) {
                    result[id] = title.trim()
                }
            }
            if (result.isEmpty()) {
                obj.forEach { (k, v) ->
                    val id = k.toLongOrNull()
                    val title = (v as? JsonPrimitive)?.contentOrNull
                    if (id != null && !title.isNullOrBlank()) {
                        result[id] = title.trim()
                    }
                }
            }
        }
        return result
    }
}

object ArticleSummaryParser {
    fun parse(rawResponse: String): ArticleSummary {
        val cleaned = ClassificationParser.stripMarkdownFences(rawResponse)
        val snippet = ClassificationParser.extractJsonObjectSnippet(cleaned) ?: cleaned
        val parsed = runCatching {
            lenientJson.decodeFromString<ArticleSummary>(snippet)
        }.getOrNull()

        if (parsed != null && parsed.oneLineTakeaway.isNotBlank()) {
            return parsed.copy(
                keyPoints = parsed.keyPoints.map { it.trim() }.filter { it.isNotBlank() }.take(5),
                keywords = parsed.keywords.map { it.trim() }.filter { it.isNotBlank() }.take(4)
            )
        }

        // Resilient markdown fallback
        val lines = cleaned.lines().map { it.trim() }.filter { it.isNotBlank() }
        val takeaway = lines.firstOrNull()?.removePrefix("- ")?.removePrefix("* ") ?: cleaned.take(120)
        val points = lines.drop(1)
            .filter { it.startsWith("-") || it.startsWith("*") || it.startsWith("•") || it.firstOrNull()?.isDigit() == true }
            .map { it.replace(Regex("^[-*•\\d.)\\s]+"), "").trim() }
            .filter { it.isNotBlank() }
            .take(5)

        return ArticleSummary(
            oneLineTakeaway = takeaway,
            keyPoints = points,
            keywords = emptyList()
        )
    }
}

object BriefingCitationParser {
    private val citationRegex = Regex("\\[\\[article:(\\d+)\\]\\]")
    private val horizontalRuleRegex = Regex("^([-*_]\\s*){3,}$")
    private val numberedPrefixRegex = Regex("^\\d+[.、)]\\s+")
    private val boldHeadlineRegex = Regex("^\\*\\*(.+?)\\*\\*\\s*[：:–-]?\\s*(.*)$")

    fun extractReferencedIds(markdown: String): List<Long> =
        citationRegex.findAll(markdown)
            .mapNotNull { it.groupValues[1].toLongOrNull() }
            .distinct()
            .toList()

    fun parse(markdown: String, articleSourceMap: Map<Long, String>): ParsedBriefing {
        val sections = mutableListOf<BriefingSection>()
        val referencedIds = linkedSetOf<Long>()

        var currentTitle = "焦点要闻"
        val currentItems = mutableListOf<BriefingItem>()

        fun flushSection() {
            if (currentItems.isNotEmpty()) {
                sections.add(BriefingSection(currentTitle, currentItems.toList()))
                currentItems.clear()
            }
        }

        val lines = markdown.replace("\r\n", "\n").lines()
        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isBlank()) continue
            if (horizontalRuleRegex.matches(line)) continue
            if (line.startsWith("#")) {
                flushSection()
                currentTitle = line.trimStart('#').trim().ifBlank { "焦点要闻" }
                continue
            }

            // Parse citations inside line
            val itemCitations = mutableListOf<BriefingCitation>()
            val seenInItem = mutableSetOf<Long>()
            citationRegex.findAll(line).forEach { match ->
                val id = match.groupValues[1].toLongOrNull() ?: return@forEach
                referencedIds.add(id)
                if (seenInItem.add(id)) {
                    val sourceName = articleSourceMap[id]?.ifBlank { null } ?: "原文 #$id"
                    itemCitations.add(BriefingCitation(articleId = id, sourceName = sourceName))
                }
            }

            val withoutMarkers = citationRegex.replace(line, "")
                .trim()
                .removePrefix("- ")
                .removePrefix("* ")
                .removePrefix("• ")
                .replace(numberedPrefixRegex, "")
                .trim()

            // Attach trailing standalone [[article:ID]] lines to the previous item
            if (withoutMarkers.isBlank()) {
                if (itemCitations.isNotEmpty() && currentItems.isNotEmpty()) {
                    val last = currentItems.last()
                    val existingIds = last.citations.map { it.articleId }.toMutableSet()
                    val extra = itemCitations.filter { existingIds.add(it.articleId) }
                    if (extra.isNotEmpty()) {
                        currentItems[currentItems.lastIndex] = last.copy(citations = last.citations + extra)
                    }
                }
                continue
            }

            // Extract **Headline**：body or **Headline**: body
            val boldMatch = boldHeadlineRegex.find(withoutMarkers)
            val (headline, body) = if (boldMatch != null) {
                boldMatch.groupValues[1].trim() to boldMatch.groupValues[2].trim()
            } else {
                "" to withoutMarkers
            }

            currentItems.add(
                BriefingItem(
                    headline = headline,
                    body = body,
                    citations = itemCitations
                )
            )
        }
        flushSection()

        val charCount = markdown.replace(citationRegex, "").length
        val readMinutes = ceil(charCount / 420.0).toInt().coerceIn(1, 15)

        return ParsedBriefing(
            sections = sections,
            referencedArticleIds = referencedIds.toList(),
            estimatedReadMinutes = readMinutes
        )
    }
}
