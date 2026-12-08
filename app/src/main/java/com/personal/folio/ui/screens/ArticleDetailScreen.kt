package com.personal.folio.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Cookie
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personal.folio.data.network.UrlSafetyValidator
import com.personal.folio.domain.model.ArticleSummary
import com.personal.folio.domain.model.ReadingMode
import com.personal.folio.domain.model.TranslatedParagraph
import com.personal.folio.ui.components.EditorialEmptyState
import com.personal.folio.ui.components.EditorialHairline
import com.personal.folio.ui.components.FeedbackSnackbarEffect
import com.personal.folio.ui.components.MonospaceMetaTag
import com.personal.folio.ui.components.estimateReadingMinutes
import com.personal.folio.ui.components.extractDomain
import com.personal.folio.ui.components.formatRelativeTime
import com.personal.folio.ui.theme.FolioTheme
import com.personal.folio.ui.viewmodel.ArticleDetailViewModel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ArticleDetailScreen(
    articleId: Long,
    onBack: () -> Unit,
    viewModel: ArticleDetailViewModel = hiltViewModel()
) {
    LaunchedEffect(articleId) {
        viewModel.loadArticle(articleId)
    }

    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = FolioTheme.colors
    val bodyFontSize = FolioTheme.bodyFontSizeSp
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val articleListState = rememberLazyListState()
    var showOverflowMenu by remember { mutableStateOf(false) }
    var webViewCurrentUrl by remember { mutableStateOf<String?>(null) }
    var webViewProgress by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val readingProgress by remember {
        derivedStateOf {
            val info = articleListState.layoutInfo
            val total = info.totalItemsCount
            val lastVisible = info.visibleItemsInfo.lastOrNull()
            when {
                total <= 1 || lastVisible == null -> 0f
                articleListState.firstVisibleItemIndex == 0 && articleListState.firstVisibleItemScrollOffset == 0 -> 0f
                !articleListState.canScrollForward -> 1f
                else -> ((lastVisible.index + 1).toFloat() / total.toFloat()).coerceIn(0f, 1f)
            }
        }
    }

    BackHandler(enabled = state.isWebViewMode) {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            viewModel.toggleWebViewMode()
        }
    }

    FeedbackSnackbarEffect(
        message = state.feedbackMessage,
        snackbarHostState = snackbarHostState,
        onConsumed = { viewModel.clearFeedback() }
    )

    val row = state.articleRow
    val article = row?.article

    Scaffold(
        containerColor = colors.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column(modifier = Modifier.background(colors.background)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("btn_article_back")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "返回",
                            tint = colors.textPrimary
                        )
                    }

                    // 3-State Reading Mode Switcher: 原文 / 双语 / 纯中文
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = colors.surface,
                        border = BorderStroke(0.75.dp, colors.divider)
                    ) {
                        Row(modifier = Modifier.padding(2.dp)) {
                            ReadingMode.entries.forEach { mode ->
                                val selected = !state.isWebViewMode && state.readingMode == mode
                                Box(
                                    modifier = Modifier
                                        .testTag("mode_${mode.name}")
                                        .background(
                                            if (selected) colors.accent else colors.surface,
                                            RoundedCornerShape(3.dp)
                                        )
                                        .clickable { viewModel.selectReadingMode(mode) }
                                        .padding(horizontal = 11.dp, vertical = 5.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = mode.label,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (selected) colors.background else colors.textSecondary
                                    )
                                }
                            }
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { viewModel.toggleStar() },
                            modifier = Modifier.testTag("btn_article_star")
                        ) {
                            Icon(
                                imageVector = if (article?.isStarred == true) Icons.Filled.Star else Icons.Outlined.StarOutline,
                                contentDescription = "星标",
                                tint = if (article?.isStarred == true) colors.editorialAccent else colors.textSecondary
                            )
                        }

                        Box {
                            IconButton(
                                onClick = { showOverflowMenu = true },
                                modifier = Modifier.testTag("btn_article_menu")
                            ) {
                                Icon(Icons.Outlined.MoreVert, contentDescription = "更多", tint = colors.textPrimary)
                            }
                            DropdownMenu(
                                expanded = showOverflowMenu,
                                onDismissRequest = { showOverflowMenu = false },
                                containerColor = colors.surface
                            ) {
                                DropdownMenuItem(
                                    text = { Text("抽取全文 (Readability)", color = colors.textPrimary) },
                                    onClick = {
                                        showOverflowMenu = false
                                        viewModel.extractFullText()
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            if (state.isWebViewMode) "返回纸媒阅读模式" else "网页模式 (WebView)",
                                            color = colors.textPrimary
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        viewModel.toggleWebViewMode()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("重新翻译", color = colors.textPrimary) },
                                    modifier = Modifier.testTag("menu_retranslate"),
                                    onClick = {
                                        showOverflowMenu = false
                                        viewModel.retranslateArticle()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("重新生成 AI 速览", color = colors.textPrimary) },
                                    onClick = {
                                        showOverflowMenu = false
                                        viewModel.toggleOrGenerateSummary(forceRegenerate = true)
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            if (article?.isRead == true) "标为未读" else "标为已读",
                                            color = colors.textPrimary
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        viewModel.toggleRead()
                                    }
                                )
                                if (article != null) {
                                    val targetUrl = webViewCurrentUrl?.takeIf { it.isNotBlank() } ?: article.url
                                    DropdownMenuItem(
                                        text = { Text("在浏览器打开", color = colors.textPrimary) },
                                        onClick = {
                                            showOverflowMenu = false
                                            if (UrlSafetyValidator.isSafeHttpUrl(targetUrl)) {
                                                runCatching {
                                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)))
                                                }.onFailure {
                                                    viewModel.showFeedback("未找到可打开该链接的浏览器")
                                                }
                                            } else {
                                                viewModel.showFeedback("已拦截不安全的链接协议")
                                            }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("分享文章链接", color = colors.textPrimary) },
                                        onClick = {
                                            showOverflowMenu = false
                                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_SUBJECT, article.title)
                                                putExtra(Intent.EXTRA_TEXT, "${article.title}\n$targetUrl")
                                            }
                                            runCatching {
                                                context.startActivity(Intent.createChooser(shareIntent, "分享文章"))
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                Box(modifier = Modifier.fillMaxWidth()) {
                    EditorialHairline()
                    if (state.isWebViewMode && webViewProgress in 1..99) {
                        LinearProgressIndicator(
                            progress = { webViewProgress / 100f },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.dp),
                            color = colors.accent,
                            trackColor = colors.divider
                        )
                    } else if (!state.isWebViewMode && readingProgress > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(readingProgress)
                                .height(1.75.dp)
                                .background(colors.accent)
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        if (article == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                if (state.isNotFound && !state.isLoading) {
                    EditorialEmptyState(
                        title = "文章已不存在",
                        subtitle = "该文章可能已被删除，或所属订阅源已被移除。",
                        actionLabel = "返回上一页",
                        onAction = onBack
                    )
                } else {
                    CircularProgressIndicator(color = colors.accent, strokeWidth = 2.dp)
                }
            }
            return@Scaffold
        }

        if (state.isWebViewMode) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                ArticleWebView(
                    url = article.url,
                    onUrlChanged = { webViewCurrentUrl = it },
                    onProgressChanged = { webViewProgress = it },
                    onWebViewReady = { webViewRef = it },
                    onWebViewDisposed = {
                        webViewRef = null
                        webViewProgress = 0
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("article_webview")
                )
                EditorialHairline()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        modifier = Modifier
                            .testTag("btn_sync_cookies")
                            .clickable { viewModel.syncWebViewCookies(webViewCurrentUrl ?: article.url) },
                        shape = RoundedCornerShape(4.dp),
                        color = colors.accent
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Outlined.Cookie,
                                contentDescription = null,
                                tint = colors.background,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("同步网页登录态", fontSize = 12.5.sp, color = colors.background)
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(
                            modifier = Modifier.clickable { viewModel.extractFullText() },
                            shape = RoundedCornerShape(4.dp),
                            color = colors.background,
                            border = BorderStroke(0.75.dp, colors.divider)
                        ) {
                            Text(
                                text = "抽取全文",
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                fontSize = 12.5.sp,
                                color = colors.textPrimary
                            )
                        }
                        Surface(
                            modifier = Modifier.clickable { viewModel.toggleWebViewMode() },
                            shape = RoundedCornerShape(4.dp),
                            color = colors.background,
                            border = BorderStroke(0.75.dp, colors.divider)
                        ) {
                            Text(
                                text = "返回阅读",
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                fontSize = 12.5.sp,
                                color = colors.textPrimary
                            )
                        }
                    }
                }
            }
        } else {
            val readingMins = remember(state.originalParagraphs) {
                estimateReadingMinutes(state.originalParagraphs.joinToString("\n"))
            }

            SelectionContainer {
                LazyColumn(
                    state = articleListState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .testTag("article_detail_scroll"),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp)
                ) {
                // Header: Monospace meta + Editorial Serif Title
                item {
                    val domain = extractDomain(article.url)
                    val metaLine = buildString {
                        append(row.feedTitle.uppercase())
                        if (!row.categoryName.isNullOrBlank()) {
                            append(" · ")
                            append(row.categoryName)
                        }
                        append(" · ")
                        append(formatRelativeTime(article.publishedAt))
                        append(" · 约 ")
                        append(readingMins)
                        append(" MIN")
                    }
                    MonospaceMetaTag(text = metaLine, color = colors.accent)
                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = article.title,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 25.sp,
                        lineHeight = 34.sp,
                        color = colors.textPrimary,
                        modifier = Modifier.testTag("article_detail_title")
                    )

                    if (!article.translatedTitle.isNullOrBlank() && article.translatedTitle != article.title) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = article.translatedTitle,
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.Medium,
                            fontSize = 18.sp,
                            lineHeight = 26.sp,
                            color = colors.textSecondary
                        )
                    }

                    if (!article.author.isNullOrBlank() || domain.isNotBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        MonospaceMetaTag(
                            text = listOfNotNull(
                                article.author?.takeIf { it.isNotBlank() }?.let { "BY $it" },
                                domain.takeIf { it.isNotBlank() }
                            ).joinToString("  ·  "),
                            color = colors.textMuted
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Action pills: Full-text extraction & WebView fallback
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            modifier = Modifier
                                .testTag("btn_extract_fulltext")
                                .clickable(enabled = !state.isExtractingFullText) { viewModel.extractFullText() },
                            shape = RoundedCornerShape(4.dp),
                            color = colors.surface,
                            border = BorderStroke(0.75.dp, colors.divider)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (state.isExtractingFullText) {
                                    CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.6.dp, color = colors.accent)
                                } else {
                                    Icon(Icons.AutoMirrored.Outlined.Article, contentDescription = null, tint = colors.accent, modifier = Modifier.size(15.dp))
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (article.fullTextContent != null) "重新抽取全文" else "抽取全文",
                                    fontSize = 12.sp,
                                    color = colors.textPrimary
                                )
                            }
                        }

                        Surface(
                            modifier = Modifier
                                .testTag("btn_webview_mode")
                                .clickable { viewModel.toggleWebViewMode() },
                            shape = RoundedCornerShape(4.dp),
                            color = colors.surface,
                            border = BorderStroke(0.75.dp, colors.divider)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Outlined.Language, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("网页模式", fontSize = 12.sp, color = colors.textPrimary)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Paper Editorial Note AI Brief Card (De-techified, zero neon gradients!)
                    EditorialBriefCard(
                        summary = state.summary,
                        isExpanded = state.isSummaryExpanded,
                        isLoading = state.isSummarizing,
                        onToggleOrGenerate = { viewModel.toggleOrGenerateSummary(false) }
                    )

                    Spacer(modifier = Modifier.height(18.dp))
                    EditorialHairline()
                    Spacer(modifier = Modifier.height(18.dp))

                    if (state.isExtractingFullText) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(bottom = 14.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 1.8.dp, color = colors.accent)
                            Spacer(modifier = Modifier.width(8.dp))
                            MonospaceMetaTag(text = "EXTRACTING FULL ARTICLE · 正在抽取原文全文…", color = colors.accent)
                        }
                    }

                    if (state.isTranslating) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(bottom = 14.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 1.8.dp, color = colors.accent)
                            Spacer(modifier = Modifier.width(8.dp))
                            MonospaceMetaTag(text = "STREAMING TRANSLATION · SSE", color = colors.accent)
                        }
                    }
                }

                // Body Content based on Reading Mode
                when (state.readingMode) {
                    ReadingMode.ORIGINAL -> {
                        itemsIndexed(state.originalParagraphs) { idx, para ->
                            SingleLanguageParagraph(
                                text = para,
                                fontSizeSp = bodyFontSize,
                                modifier = Modifier.padding(bottom = 16.dp)
                            )
                        }
                    }

                    ReadingMode.BILINGUAL -> {
                        val pairs = state.translatedParagraphs.ifEmpty {
                            state.originalParagraphs.mapIndexed { i, orig ->
                                TranslatedParagraph(i, orig, "")
                            }
                        }
                        itemsIndexed(pairs, key = { _, p -> "bi_${p.index}" }) { _, pair ->
                            BilingualParagraphPair(
                                pair = pair,
                                primaryFontSizeSp = bodyFontSize,
                                isTranslating = state.isTranslating
                            )
                            Spacer(modifier = Modifier.height(20.dp))
                        }
                    }

                    ReadingMode.CHINESE_ONLY -> {
                        val pairs = state.translatedParagraphs.ifEmpty {
                            state.originalParagraphs.mapIndexed { i, orig ->
                                TranslatedParagraph(i, orig, "")
                            }
                        }
                        itemsIndexed(pairs, key = { _, p -> "zh_${p.index}" }) { _, pair ->
                            val display = pair.translated.ifBlank {
                                if (state.isTranslating) "…" else pair.original
                            }
                            SingleLanguageParagraph(
                                text = display,
                                fontSizeSp = bodyFontSize,
                                modifier = Modifier
                                    .testTag("translated_para_${pair.index}")
                                    .padding(bottom = 16.dp)
                            )
                        }
                    }
                }

                item {
                    Spacer(modifier = Modifier.height(36.dp))
                }
            }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditorialBriefCard(
    summary: ArticleSummary?,
    isExpanded: Boolean,
    isLoading: Boolean,
    onToggleOrGenerate: () -> Unit
) {
    val colors = FolioTheme.colors

    if (summary == null && !isLoading) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("btn_generate_summary")
                .clickable(onClick = onToggleOrGenerate),
            shape = RoundedCornerShape(4.dp),
            color = colors.surface,
            border = BorderStroke(0.75.dp, colors.divider)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .width(2.5.dp)
                        .fillMaxHeight()
                        .background(colors.accent)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Outlined.AutoAwesome,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "生成 AI 速览（编者按）",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.textPrimary
                        )
                    }
                    MonospaceMetaTag(text = "EDITORIAL BRIEF · AI", color = colors.textMuted)
                }
            }
        }
        return
    }

    // Paper Editorial Note Card: surface fill + 2.5dp left forest-green accent bar + monospace tag
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("editorial_brief_card"),
        shape = RoundedCornerShape(2.dp),
        color = colors.surface
    ) {
        Row(modifier = Modifier.height(IntrinsicSize.Min)) {
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .fillMaxHeight()
                    .background(colors.accent)
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("btn_toggle_brief_header")
                        .clickable { onToggleOrGenerate() },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MonospaceMetaTag(text = "EDITORIAL BRIEF · AI", color = colors.accent)
                    Icon(
                        imageVector = if (isExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                if (isLoading) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 1.8.dp, color = colors.accent)
                        Spacer(modifier = Modifier.width(10.dp))
                        Text("正在提炼编者按与核心要点…", fontSize = 13.5.sp, color = colors.textSecondary)
                    }
                }

                AnimatedVisibility(visible = isExpanded && summary != null) {
                    summary?.let { s ->
                        Column(modifier = Modifier.padding(top = 10.dp)) {
                            Text(
                                text = s.oneLineTakeaway,
                                fontFamily = FontFamily.Serif,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.5.sp,
                                lineHeight = 24.sp,
                                color = colors.textPrimary,
                                modifier = Modifier.testTag("summary_takeaway")
                            )

                            if (s.keyPoints.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                s.keyPoints.forEach { point ->
                                    Row(
                                        modifier = Modifier.padding(bottom = 6.dp),
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        Text(
                                            text = "— ",
                                            fontFamily = FontFamily.Serif,
                                            color = colors.accent,
                                            fontSize = 14.sp
                                        )
                                        Text(
                                            text = point,
                                            fontFamily = FontFamily.SansSerif,
                                            fontSize = 14.sp,
                                            lineHeight = 22.sp,
                                            color = colors.textSecondary
                                        )
                                    }
                                }
                            }

                            if (s.keywords.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(8.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    s.keywords.forEach { kw ->
                                        Surface(
                                            shape = RoundedCornerShape(3.dp),
                                            color = colors.background,
                                            border = BorderStroke(0.75.dp, colors.divider)
                                        ) {
                                            MonospaceMetaTag(
                                                text = "#$kw",
                                                color = colors.textSecondary,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SingleLanguageParagraph(
    text: String,
    fontSizeSp: Float,
    modifier: Modifier = Modifier
) {
    val colors = FolioTheme.colors
    when {
        text.startsWith("## ") -> {
            Text(
                text = text.removePrefix("## ").trim(),
                modifier = modifier.padding(top = 6.dp),
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = (fontSizeSp + 3f).sp,
                lineHeight = ((fontSizeSp + 3f) * 1.45f).sp,
                color = colors.textPrimary
            )
        }
        text.startsWith("> ") -> {
            Row(
                modifier = modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
            ) {
                Box(
                    modifier = Modifier
                        .width(2.5.dp)
                        .fillMaxHeight()
                        .background(colors.accent.copy(alpha = 0.65f))
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = text.removePrefix("> ").trim(),
                    fontFamily = FontFamily.Serif,
                    fontStyle = FontStyle.Italic,
                    fontSize = (fontSizeSp - 0.5f).sp,
                    lineHeight = ((fontSizeSp - 0.5f) * 1.70f).sp,
                    color = colors.textSecondary
                )
            }
        }
        else -> {
            Text(
                text = text,
                modifier = modifier,
                fontFamily = FontFamily.SansSerif,
                fontSize = fontSizeSp.sp,
                lineHeight = (fontSizeSp * 1.72f).sp,
                color = colors.textPrimary
            )
        }
    }
}

@Composable
private fun BilingualParagraphPair(
    pair: TranslatedParagraph,
    primaryFontSizeSp: Float,
    isTranslating: Boolean
) {
    val colors = FolioTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("bilingual_pair_${pair.index}")
    ) {
        // Primary: Chinese translation (16.5sp default, high contrast)
        val placeholder = if (isTranslating) "译文生成中…" else "暂未生成译文（可在右上角菜单点击「重新翻译」）"
        Text(
            text = pair.translated.ifBlank { placeholder },
            fontFamily = FontFamily.SansSerif,
            fontSize = primaryFontSizeSp.sp,
            lineHeight = (primaryFontSizeSp * 1.72f).sp,
            color = if (pair.translated.isBlank()) colors.textMuted else colors.textPrimary,
            modifier = Modifier.testTag("bilingual_zh_${pair.index}")
        )

        Spacer(modifier = Modifier.height(6.dp))

        // Secondary: Original text tightly beneath (14sp, 55% opacity, left 2dp vertical anchor bar)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
        ) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .fillMaxHeight()
                    .background(colors.accent.copy(alpha = 0.42f))
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = pair.original.removePrefix("## ").removePrefix("> "),
                fontFamily = FontFamily.SansSerif,
                fontSize = 14.sp,
                lineHeight = 22.sp,
                color = colors.textPrimary.copy(alpha = 0.55f),
                modifier = Modifier.testTag("bilingual_orig_${pair.index}")
            )
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ArticleWebView(
    url: String,
    onUrlChanged: (String) -> Unit,
    onProgressChanged: (Int) -> Unit,
    onWebViewReady: (WebView) -> Unit,
    onWebViewDisposed: () -> Unit,
    modifier: Modifier = Modifier
) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                @Suppress("DEPRECATION")
                settings.allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                settings.allowUniversalAccessFromFileURLs = false
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(this, false)
                webChromeClient = object : WebChromeClient() {
                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                        onProgressChanged(newProgress)
                    }
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val target = request?.url?.toString()
                        return !UrlSafetyValidator.isSafeHttpUrl(target)
                    }

                    override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                        super.onPageFinished(view, loadedUrl)
                        onProgressChanged(100)
                        if (!loadedUrl.isNullOrBlank()) {
                            onUrlChanged(loadedUrl)
                        }
                    }
                }
                onWebViewReady(this)
                if (UrlSafetyValidator.isSafeHttpUrl(url)) {
                    loadUrl(url)
                }
            }
        },
        onRelease = { webView ->
            onWebViewDisposed()
            webView.stopLoading()
            webView.destroy()
        }
    )
}
