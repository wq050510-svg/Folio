package com.personal.folio

import com.personal.folio.data.ai.BriefingCitationParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BriefingCitationParserTest {

    @Test
    fun parseBriefing_extractsSectionsAndResolvesArticleCitationPills() {
        val markdown = """
            ## 前沿科学
            - **量子纠错跨越容错阈值**：研究团队在超导芯片上实现了逻辑错误率随码距指数级下降，为大规模容错量子计算奠定实验基础。[[article:101]]
            - **南大洋深层碳汇观测刷新认知**：新型浮标数据揭示冬季混合羽流将更多碳输运至深海。[[article:102]] [[article:105]]

            ## 经济与商业
            - **全球航运走廊加速重构**：高附加值制造供应链向近岸港口集中，海运运价进入新均衡。[[article:204]]
        """.trimIndent()

        val sourceMap = mapOf(
            101L to "Nature",
            102L to "Science",
            105L to "The Economist",
            204L to "Financial Times"
        )

        val parsed = BriefingCitationParser.parse(markdown, sourceMap)

        assertEquals(2, parsed.sections.size)
        assertEquals("前沿科学", parsed.sections[0].title)
        assertEquals("经济与商业", parsed.sections[1].title)

        val sciItems = parsed.sections[0].items
        assertEquals(2, sciItems.size)
        assertEquals("量子纠错跨越容错阈值", sciItems[0].headline)
        assertFalse(sciItems[0].body.contains("[[article:"))
        assertEquals(1, sciItems[0].citations.size)
        assertEquals(101L, sciItems[0].citations[0].articleId)
        assertEquals("Nature", sciItems[0].citations[0].sourceName)

        // Multi-citation item
        assertEquals(2, sciItems[1].citations.size)
        assertEquals("Science", sciItems[1].citations[0].sourceName)
        assertEquals("The Economist", sciItems[1].citations[1].sourceName)

        // Referenced ID list preserves order and uniqueness
        assertEquals(listOf(101L, 102L, 105L, 204L), parsed.referencedArticleIds)
        assertTrue(parsed.estimatedReadMinutes >= 1)
    }
}
