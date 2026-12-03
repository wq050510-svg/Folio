package com.personal.folio.domain.model

import kotlinx.serialization.Serializable

enum class ThemeMode(val displayName: String, val subtitle: String) {
    DAYLIGHT_PAPER("日光纸感", "温暖纸面 · 默认护眼"),
    CHARCOAL_DUSK("暗炭柔和", "低噪暗灰 · 夜间开灯"),
    BEDTIME_OLED("睡前极夜", "纯黑低眩 · 关灯专用")
}

enum class ProxyProtocol(val label: String) {
    HTTP("HTTP"),
    SOCKS5("SOCKS5")
}

enum class TrafficChannel {
    RSS_WEB,
    AI_API
}

@Serializable
data class ProxySettings(
    val protocol: ProxyProtocol = ProxyProtocol.HTTP,
    val host: String = "127.0.0.1",
    val port: Int = 7890,
    val useProxyForRss: Boolean = false,
    val useProxyForAi: Boolean = false
)

enum class TaskRole(val code: String, val label: String) {
    ALL("ALL", "通用默认"),
    LIGHT("LIGHT", "轻量任务（分类 / 标题翻译）"),
    DEEP("DEEP", "深度任务（全文精翻 / 每日简报）");

    companion object {
        fun fromCode(code: String?): TaskRole =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: ALL
    }
}

enum class AiTaskType(val code: String, val label: String) {
    CLASSIFY_FEED("CLASSIFY_FEED", "信源自动分类"),
    TRANSLATE_TITLES("TRANSLATE_TITLES", "批量标题翻译"),
    TRANSLATE_ARTICLE("TRANSLATE_ARTICLE", "正文双语翻译"),
    SUMMARIZE_ARTICLE("SUMMARIZE_ARTICLE", "单篇 AI 速览"),
    DAILY_BRIEFING("DAILY_BRIEFING", "每日 AI 简报")
}

enum class ReadingMode(val label: String) {
    ORIGINAL("原文"),
    BILINGUAL("双语"),
    CHINESE_ONLY("纯中文")
}

enum class BriefingTimeRange(val hours: Int, val label: String) {
    LAST_24H(24, "过去 24 小时"),
    LAST_48H(48, "过去 48 小时"),
    ALL_UNREAD(-1, "全部未读")
}

data class PromptConfig(
    val classifyPrompt: String = PromptDefaults.CLASSIFY_FEED,
    val translatePrompt: String = PromptDefaults.TRANSLATE_ARTICLE,
    val summaryPrompt: String = PromptDefaults.SUMMARIZE_ARTICLE,
    val briefingPrompt: String = PromptDefaults.DAILY_BRIEFING
)

data class UserPreferences(
    val themeMode: ThemeMode = ThemeMode.DAYLIGHT_PAPER,
    val followSystemDarkMode: Boolean = false,
    val darkThemeChoice: ThemeMode = ThemeMode.CHARCOAL_DUSK,
    val fontSizeSp: Float = 16.5f,
    val proxySettings: ProxySettings = ProxySettings(),
    val prompts: PromptConfig = PromptConfig(),
    val autoRefreshEnabled: Boolean = false,
    val autoRefreshIntervalHours: Int = 4,
    val dailyBriefingScheduleEnabled: Boolean = false,
    val dailyBriefingHour: Int = 7,
    val dailyBriefingMinute: Int = 30
) {
    fun resolveEffectiveThemeMode(isSystemDark: Boolean): ThemeMode {
        if (!followSystemDarkMode) return themeMode
        return if (isSystemDark) {
            if (darkThemeChoice == ThemeMode.DAYLIGHT_PAPER) ThemeMode.CHARCOAL_DUSK else darkThemeChoice
        } else {
            ThemeMode.DAYLIGHT_PAPER
        }
    }
}

object PromptDefaults {
    val SYSTEM_CATEGORIES = listOf(
        "科技与 AI",
        "前沿科学",
        "政治与国际",
        "经济与商业",
        "人文与社会",
        "综合媒体",
        "其他",
        "未分类"
    )

    const val UNCATEGORIZED = "未分类"
    const val GENERAL_MEDIA = "综合媒体"

    const val CLASSIFY_FEED = """你是一位资深的跨领域期刊编辑，负责将 RSS 订阅源准确归类到用户指定的分类中。
规则：
1. 只能从用户提供的候选分类列表中选择唯一最匹配的一项（严禁自造分类）。
2. 若该信源明显横跨多个领域（如综合性大报、综合杂志、泛新闻门户），必须归入「综合媒体」。
3. 严格只输出合法 JSON，不要附带任何 Markdown 代码块或额外解释。
输出格式：{"category": "分类名", "reason": "不超过20字的简短依据"}"""

    const val TRANSLATE_ARTICLE = """你是一位《经济学人》与《纽约客》风格的资深中文编译，擅长新闻、科技、科学、社科与商业长文的信达雅翻译。
要求：
1. 保持准确、克制、优雅的现代书面中文表达，保留专有名词的行业惯用译法（必要时首次出现括号保留英文）。
2. 输入内容已按自然段编号为 [[P0]]、[[P1]]、[[P2]]……
3. 请严格按对应编号逐段输出中文译文，每段以相同的 [[P编号]] 开头，不要遗漏段落，不要合并或拆分段落，不要输出任何开场白或总结语。"""

    const val SUMMARIZE_ARTICLE = """你是一位顶级纸媒的专栏主编，负责为长文撰写精炼、去噪、高信息密度的「编者按（Editorial Brief）」。
要求：
1. 用简体中文输出，语言冷静克制，直击核心事实、论点与关键数据，杜绝空泛套话。
2. 严格只输出合法 JSON，不要附带任何额外解释。
输出格式：
{
  "oneLineTakeaway": "一句话核心结论（30-60字）",
  "keyPoints": ["高信息量要点1", "要点2", "要点3"],
  "keywords": ["关键词1", "关键词2", "关键词3"]
}"""

    const val DAILY_BRIEFING = """你是一位跨领域深度晨报的主编，负责将过去一段时间的多源资讯提炼成一份 3–5 分钟可读完的中文头版晨报。
要求：
1. 去重并过滤琐碎短讯、营销通稿与重复报道，聚焦真正重要、有长期价值的进展。
2. 打破原始订阅源归属（尤其是综合媒体文章），按主题重新打散归类到清晰的二级板块（使用 `## 板块名称`，如 `## 科技与 AI`、`## 前沿科学`、`## 政治与国际`、`## 经济与商业`、`## 人文与社会`）。仅输出有内容的板块。
3. 每个板块下用简洁有力的条目呈现（每条 `- **加粗小标题**：2-3 句凝练正文`），语言如《经济学人》般精准沉静。
4. **极其重要**：每条动态末尾必须附上对应的文章引用标记 `[[article:ID]]`（支持多篇合并如 `[[article:12]] [[article:18]]`），ID 必须严格来自输入列表中的数字 ID，不得捏造。"""
}

@Serializable
data class TranslatedParagraph(
    val index: Int,
    val original: String,
    val translated: String
)

@Serializable
data class ArticleSummary(
    val oneLineTakeaway: String,
    val keyPoints: List<String> = emptyList(),
    val keywords: List<String> = emptyList()
)

data class BriefingCitation(
    val articleId: Long,
    val sourceName: String
)

data class BriefingItem(
    val headline: String,
    val body: String,
    val citations: List<BriefingCitation>
)

data class BriefingSection(
    val title: String,
    val items: List<BriefingItem>
)

data class ParsedBriefing(
    val sections: List<BriefingSection>,
    val referencedArticleIds: List<Long>,
    val estimatedReadMinutes: Int
)

data class DiscoveredFeed(
    val feedUrl: String,
    val title: String,
    val siteUrl: String? = null
)

data class OpmlFeedItem(
    val title: String,
    val feedUrl: String,
    val siteUrl: String?,
    val categoryName: String?
)

data class SyncResult(
    val syncedFeeds: Int,
    val newArticles: Int,
    val skippedNotModified: Int,
    val failedFeeds: List<Pair<String, String>> = emptyList()
)

data class TokenUsageSummary(
    val todayPromptTokens: Long = 0,
    val todayCompletionTokens: Long = 0,
    val totalPromptTokens: Long = 0,
    val totalCompletionTokens: Long = 0,
    val totalRequests: Int = 0
) {
    val todayTotal: Long get() = todayPromptTokens + todayCompletionTokens
    val allTimeTotal: Long get() = totalPromptTokens + totalCompletionTokens
}
