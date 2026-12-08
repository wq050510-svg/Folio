package com.personal.folio.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personal.folio.data.local.dao.FeedArticleRow
import com.personal.folio.ui.components.EditorialEmptyState
import com.personal.folio.ui.components.EditorialHairline
import com.personal.folio.ui.components.MonospaceMetaTag
import com.personal.folio.ui.components.formatRelativeTime
import com.personal.folio.ui.theme.FolioTheme
import com.personal.folio.ui.viewmodel.FeedFilter
import com.personal.folio.ui.viewmodel.FeedViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedScreen(
    onOpenArticle: (Long) -> Unit,
    onNavigateToSources: () -> Unit,
    tabReselectTick: Int = 0,
    pendingFilter: FeedFilter? = null,
    onPendingFilterConsumed: () -> Unit = {},
    viewModel: FeedViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = FolioTheme.colors
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var showQuickAddDialog by remember { mutableStateOf(false) }
    var quickFeedUrl by remember { mutableStateOf("") }
    var lastHandledReselectTick by remember { mutableIntStateOf(tabReselectTick) }

    // Apply cross-tab filter jump (e.g., opening a single feed from SourcesScreen)
    LaunchedEffect(pendingFilter) {
        if (pendingFilter != null) {
            viewModel.setFilter(pendingFilter)
            onPendingFilterConsumed()
        }
    }

    // Smoothly return to top when user taps the already-active Feed bottom tab
    LaunchedEffect(tabReselectTick) {
        if (tabReselectTick != lastHandledReselectTick) {
            lastHandledReselectTick = tabReselectTick
            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
                listState.animateScrollToItem(0)
            }
        }
    }

    // Only reset feed list to top when the user explicitly switches category/filter or toggles unreadOnly,
    // never when returning from ArticleDetailScreen or re-entering composition under the same filter.
    LaunchedEffect(state.scrollResetVersion) {
        if (viewModel.hasPendingScrollReset(state.scrollResetVersion)) {
            listState.scrollToItem(0)
            viewModel.markScrollResetConsumed(state.scrollResetVersion)
        }
    }

    LaunchedEffect(state.feedback) {
        val fb = state.feedback ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        val hasUndo = fb.undoMarkReadIds.isNotEmpty()
        val result = snackbarHostState.showSnackbar(
            message = fb.message,
            actionLabel = if (hasUndo) "撤销" else null,
            duration = if (hasUndo) SnackbarDuration.Long else SnackbarDuration.Short
        )
        if (result == SnackbarResult.ActionPerformed && hasUndo) {
            viewModel.undoMarkAllRead(fb.undoMarkReadIds)
        } else {
            viewModel.clearFeedback()
        }
    }

    Scaffold(
        containerColor = colors.background,
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Minimal Editorial Top Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    Text(
                        text = "信息流",
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 23.sp,
                        color = colors.textPrimary,
                        maxLines = 1
                    )
                    val countSubtitle = when {
                        state.unreadOnly -> "${state.articles.size} 篇未读"
                        state.unreadCount > 0 -> "${state.articles.size} 篇 · ${state.unreadCount} 未读"
                        else -> "${state.articles.size} 篇"
                    }
                    MonospaceMetaTag(
                        text = countSubtitle,
                        color = colors.textMuted
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Manual Title Translate Button ("译")
                    Surface(
                        modifier = Modifier
                            .testTag("btn_translate_titles")
                            .clickable(enabled = !state.isTranslatingTitles) {
                                viewModel.translateCurrentTitles()
                            },
                        shape = RoundedCornerShape(4.dp),
                        color = colors.surface,
                        border = BorderStroke(0.75.dp, colors.divider)
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (state.isTranslatingTitles) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 1.8.dp,
                                    color = colors.accent
                                )
                            } else {
                                Text(
                                    text = "译",
                                    fontFamily = FontFamily.Serif,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                    color = colors.accent
                                )
                            }
                        }
                    }

                    // Unread Only Pill
                    Surface(
                        modifier = Modifier
                            .testTag("btn_unread_only")
                            .clickable { viewModel.toggleUnreadOnly() },
                        shape = RoundedCornerShape(4.dp),
                        color = if (state.unreadOnly) colors.accent else colors.surface,
                        border = BorderStroke(
                            0.75.dp,
                            if (state.unreadOnly) colors.accent else colors.divider
                        )
                    ) {
                        Text(
                            text = "仅未读",
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (state.unreadOnly) colors.background else colors.textSecondary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    // Quick Add Feed Button directly inside Feed tab
                    IconButton(
                        onClick = { showQuickAddDialog = true },
                        modifier = Modifier
                            .size(34.dp)
                            .testTag("btn_feed_quick_add")
                    ) {
                        Icon(
                            Icons.Outlined.Add,
                            contentDescription = "添加订阅源",
                            tint = colors.accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    // Refresh Button
                    IconButton(
                        onClick = { viewModel.refreshFeeds() },
                        modifier = Modifier
                            .size(34.dp)
                            .testTag("btn_refresh_feeds")
                    ) {
                        Icon(
                            Icons.Outlined.Refresh,
                            contentDescription = "刷新订阅源",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(19.dp)
                        )
                    }

                    // Mark All Read Button (with Snackbar Undo)
                    IconButton(
                        onClick = { viewModel.markAllRead() },
                        modifier = Modifier
                            .size(34.dp)
                            .testTag("btn_mark_all_read")
                    ) {
                        Icon(
                            Icons.Outlined.DoneAll,
                            contentDescription = "全部标为已读",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }

            // Horizontal Category Filter Strip
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val activeSource = state.filter as? FeedFilter.Source
                if (activeSource != null) {
                    item(key = "active_source_${activeSource.feedId}") {
                        CategoryFilterChip(
                            label = "${activeSource.title} ×",
                            selected = true,
                            testTag = "filter_active_source",
                            onClick = { viewModel.setFilter(FeedFilter.All) }
                        )
                    }
                }
                item {
                    val selected = state.filter is FeedFilter.All
                    CategoryFilterChip(
                        label = "全部",
                        selected = selected,
                        testTag = "filter_ALL",
                        onClick = {
                            if (selected) scope.launch { listState.animateScrollToItem(0) }
                            else viewModel.setFilter(FeedFilter.All)
                        }
                    )
                }
                item {
                    val selected = state.filter is FeedFilter.Starred
                    CategoryFilterChip(
                        label = "星标",
                        selected = selected,
                        testTag = "filter_STARRED",
                        onClick = {
                            if (selected) scope.launch { listState.animateScrollToItem(0) }
                            else viewModel.setFilter(FeedFilter.Starred)
                        }
                    )
                }
                items(state.categories, key = { it.id }) { cat ->
                    val selected = (state.filter as? FeedFilter.Category)?.categoryId == cat.id
                    CategoryFilterChip(
                        label = cat.name,
                        selected = selected,
                        testTag = "filter_cat_${cat.name}",
                        onClick = {
                            if (selected) scope.launch { listState.animateScrollToItem(0) }
                            else viewModel.setFilter(FeedFilter.Category(cat.id, cat.name))
                        }
                    )
                }
            }

            EditorialHairline()

            PullToRefreshBox(
                isRefreshing = state.isRefreshing,
                onRefresh = { viewModel.refreshFeeds() },
                modifier = Modifier.fillMaxSize()
            ) {
                if (state.articles.isEmpty()) {
                    val hasFeeds = state.feeds.isNotEmpty()
                    val isStarredView = state.filter is FeedFilter.Starred
                    EditorialEmptyState(
                        title = when {
                            isStarredView && state.unreadOnly -> "暂无未读星标文章"
                            isStarredView -> "暂无星标文章"
                            state.unreadOnly -> "未读篇目已清零"
                            hasFeeds -> "已订阅 ${state.feeds.size} 个信源"
                            else -> "尚无文章入刊"
                        },
                        subtitle = when {
                            isStarredView && state.unreadOnly -> "当前星标栏目下没有未读文章，可关闭「仅未读」查看全部收藏。"
                            isStarredView -> "在文章列表向右滑动或点击星标图标，即可将好文章加入收藏。"
                            state.unreadOnly -> "当前筛选下没有未读文章，享受这份安静。"
                            hasFeeds -> "点击下方按钮或下拉刷新，即可拉取各订阅源的最新文章（海外信源请在「设置」开启 RSS 代理）。"
                            else -> "前往「订阅源」添加 RSS 链接、探测网站主页或导入 OPML，下拉即可静默同步全文。"
                        },
                        actionLabel = when {
                            state.unreadOnly -> "查看全部文章"
                            isStarredView -> "返回全部信息流"
                            hasFeeds -> if (state.isRefreshing) "正在拉取文章…" else "立即拉取最新文章"
                            else -> "添加订阅源"
                        },
                        onAction = {
                            when {
                                state.unreadOnly -> viewModel.toggleUnreadOnly()
                                isStarredView -> viewModel.setFilter(FeedFilter.All)
                                hasFeeds -> viewModel.refreshFeeds()
                                else -> onNavigateToSources()
                            }
                        }
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("feed_article_list"),
                        contentPadding = PaddingValues(bottom = 24.dp)
                    ) {
                        items(state.articles, key = { it.id }) { row ->
                            SwipeableArticleRow(
                                row = row,
                                onClick = { onOpenArticle(row.id) },
                                onToggleRead = { viewModel.toggleRead(row.id, row.isRead) },
                                onToggleStar = { viewModel.toggleStar(row.id, row.isStarred) }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showQuickAddDialog) {
        AlertDialog(
            onDismissRequest = { if (!state.isAddingFeed) showQuickAddDialog = false },
            containerColor = colors.background,
            title = {
                Text(
                    text = "在信息流中添加订阅源",
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary
                )
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = quickFeedUrl,
                        onValueChange = { quickFeedUrl = it },
                        label = { Text("RSS / Atom 链接或网站主页 URL") },
                        placeholder = { Text("https://sspai.com/feed") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "添加后将自动探测订阅源并立即拉取最新文章；如需批量导入 OPML 或管理全部订阅源，也可前往「订阅源」页。",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = colors.textSecondary
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (quickFeedUrl.isNotBlank()) {
                            viewModel.addFeedQuick(quickFeedUrl) {
                                quickFeedUrl = ""
                                showQuickAddDialog = false
                            }
                        }
                    },
                    enabled = !state.isAddingFeed && quickFeedUrl.isNotBlank(),
                    shape = RoundedCornerShape(4.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent)
                ) {
                    if (state.isAddingFeed) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = colors.background
                        )
                    } else {
                        Text("订阅并拉取", color = colors.background)
                    }
                }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            showQuickAddDialog = false
                            onNavigateToSources()
                        }
                    ) {
                        Text("管理全部订阅源", color = colors.accent)
                    }
                    TextButton(onClick = { showQuickAddDialog = false }) {
                        Text("取消", color = colors.textSecondary)
                    }
                }
            }
        )
    }
}

@Composable
private fun CategoryFilterChip(
    label: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    val colors = FolioTheme.colors
    Surface(
        modifier = Modifier
            .testTag(testTag)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(4.dp),
        color = if (selected) colors.textPrimary else colors.surface,
        border = BorderStroke(0.75.dp, if (selected) colors.textPrimary else colors.divider)
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            fontFamily = FontFamily.SansSerif,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            color = if (selected) colors.background else colors.textSecondary
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeableArticleRow(
    row: FeedArticleRow,
    onClick: () -> Unit,
    onToggleRead: () -> Unit,
    onToggleStar: () -> Unit
) {
    val colors = FolioTheme.colors
    val currentOnToggleRead by rememberUpdatedState(onToggleRead)
    val currentOnToggleStar by rememberUpdatedState(onToggleStar)
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            when (value) {
                SwipeToDismissBoxValue.EndToStart -> {
                    currentOnToggleRead()
                    false
                }
                SwipeToDismissBoxValue.StartToEnd -> {
                    currentOnToggleStar()
                    false
                }
                SwipeToDismissBoxValue.Settled -> false
            }
        }
    )

    SwipeToDismissBox(
        state = dismissState,
        backgroundContent = {
            val isStarSwipe = dismissState.dismissDirection == SwipeToDismissBoxValue.StartToEnd
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.surface)
                    .padding(horizontal = 24.dp),
                contentAlignment = if (isStarSwipe) Alignment.CenterStart else Alignment.CenterEnd
            ) {
                MonospaceMetaTag(
                    text = if (isStarSwipe) {
                        if (row.isStarred) "UNSTAR" else "STAR"
                    } else {
                        if (row.isRead) "MARK UNREAD" else "MARK READ"
                    },
                    color = if (isStarSwipe) colors.editorialAccent else colors.accent
                )
            }
        }
    ) {
        ArticleListItem(
            row = row,
            onClick = onClick,
            onToggleStar = onToggleStar
        )
    }
}

@Composable
private fun ArticleListItem(
    row: FeedArticleRow,
    onClick: () -> Unit,
    onToggleStar: () -> Unit
) {
    val colors = FolioTheme.colors
    val isUnread = !row.isRead

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.background)
            .testTag("article_item_${row.id}")
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp)
                .alpha(if (isUnread) 1f else 0.50f),
            verticalAlignment = Alignment.Top
        ) {
            // Zero-anxiety 6dp forest-green unread dot (no red badges!)
            Box(
                modifier = Modifier
                    .width(14.dp)
                    .padding(top = 8.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (isUnread) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(colors.accent, CircleShape)
                            .testTag("unread_dot_${row.id}")
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                // Monospace Meta Row: feed title ellipsizes cleanly while relative time is ALWAYS visible
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MonospaceMetaTag(
                            text = row.feedTitle.uppercase(),
                            color = colors.textMuted,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        MonospaceMetaTag(
                            text = " · ${formatRelativeTime(row.publishedAt)}",
                            color = colors.textMuted
                        )
                    }
                    if (!row.categoryName.isNullOrBlank()) {
                        Spacer(modifier = Modifier.width(8.dp))
                        MonospaceMetaTag(
                            text = row.categoryName,
                            color = colors.accent.copy(alpha = 0.85f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                // Title (shows translated Chinese title prominently if manually translated)
                val primaryTitle = row.translatedTitle?.takeIf { it.isNotBlank() } ?: row.title
                Text(
                    text = primaryTitle,
                    fontFamily = FontFamily.Serif,
                    fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Normal,
                    fontSize = 17.5.sp,
                    lineHeight = 25.sp,
                    color = colors.textPrimary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )

                if (!row.translatedTitle.isNullOrBlank() && row.translatedTitle != row.title) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = row.title,
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = colors.textMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))
            IconButton(
                onClick = onToggleStar,
                modifier = Modifier
                    .size(30.dp)
                    .testTag("btn_star_${row.id}")
            ) {
                Icon(
                    imageVector = if (row.isStarred) Icons.Filled.Star else Icons.Outlined.StarOutline,
                    contentDescription = if (row.isStarred) "取消星标" else "加星标",
                    tint = if (row.isStarred) colors.editorialAccent else colors.textMuted.copy(alpha = 0.6f),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        EditorialHairline(modifier = Modifier.padding(horizontal = 20.dp))
    }
}
