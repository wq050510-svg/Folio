package com.personal.folio.data.ai

import com.personal.folio.domain.model.ArticleSummary
import com.personal.folio.domain.model.BriefingCitation
import com.personal.folio.domain.model.BriefingItem
import com.personal.folio.domain.model.BriefingSection
import com.personal.folio.domain.model.ParsedBriefing
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.math.ceil

object LanguageDetector {
    fun isPrimarilyChinese(text: String): Boolean {
        if (text.isBlank()) return true
        var cjkCount = 0
        var latinCount = 0
        for (ch in text) {
            when {
                ch.code in 0x4E00..0x9FFF || ch.code in 0x3400..0x4DBF -> cjkCount++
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
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parseCategoryName(rawResponse: String, allowedCategories: List<String>): String? {
        if (rawResponse.isBlank() || allowedCategories.isEmpty()) return null
        val cleaned = stripMarkdownFences(rawResponse)

        // Extract JSON object substring if surrounded by extra text
        val jsonSnippet = extractJsonObjectSnippet(cleaned) ?: cleaned
        val extractedName = runCatching {
            val obj = json.parseToJsonElement(jsonSnippet).jsonObject
            obj["category"]?.jsonPrimitive?.contentOrNull?.trim()
        }.getOrNull() ?: return null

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
    private val markerRegex = Regex("\\[\\[P(\\d+)\\]\\]")

    fun parse(accumulatedText: String, expectedCount: Int): Map<Int, String> {
        if (accumulatedText.isBlank()) return emptyMap()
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
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(rawResponse: String): Map<Long, String> {
        val cleaned = ClassificationParser.stripMarkdownFences(rawResponse)
        val result = mutableMapOf<Long, String>()

        // Support JSON array: [{"id": 1, "translated": "..."}]
        runCatching {
            val startArr = cleaned.indexOf('[')
            val endArr = cleaned.lastIndexOf(']')
            if (startArr != -1 && endArr > startArr) {
                val arr = json.parseToJsonElement(cleaned.substring(startArr, endArr + 1)).jsonArray
                arr.forEach { el ->
                    val obj = el.jsonObject
                    val id = obj["id"]?.jsonPrimitive?.longOrNull
                        ?: obj["id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                    val title = obj["translated"]?.jsonPrimitive?.contentOrNull
                        ?: obj["title"]?.jsonPrimitive?.contentOrNull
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
            val obj = json.parseToJsonElement(snippet).jsonObject
            obj["items"]?.jsonArray?.forEach { el ->
                val itemObj = el.jsonObject
                val id = itemObj["id"]?.jsonPrimitive?.longOrNull
                    ?: itemObj["id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                val title = itemObj["translated"]?.jsonPrimitive?.contentOrNull
                    ?: itemObj["title"]?.jsonPrimitive?.contentOrNull
                if (id != null && !title.isNullOrBlank()) {
                    result[id] = title.trim()
                }
            }
            if (result.isEmpty()) {
                obj.forEach { (k, v) ->
                    val id = k.toLongOrNull()
                    val title = runCatching { v.jsonPrimitive.contentOrNull }.getOrNull()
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
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(rawResponse: String): ArticleSummary {
        val cleaned = ClassificationParser.stripMarkdownFences(rawResponse)
        val snippet = ClassificationParser.extractJsonObjectSnippet(cleaned) ?: cleaned
        val parsed = runCatching {
            json.decodeFromString<ArticleSummary>(snippet)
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
                .removePrefix("- ")
                .removePrefix("* ")
                .removePrefix("• ")
                .trim()
            if (withoutMarkers.isBlank()) continue

            // Extract **Headline**：body or **Headline**: body
            val boldMatch = Regex("^\\*\\*(.+?)\\*\\*\\s*[：:–-]?\\s*(.*)$").find(withoutMarkers)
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
