package com.personal.folio.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personal.folio.data.local.dao.FeedWithUnreadCountRow
import com.personal.folio.data.local.entity.CategoryEntity
import com.personal.folio.domain.model.PromptDefaults
import com.personal.folio.ui.components.EditorialEmptyState
import com.personal.folio.ui.components.EditorialHairline
import com.personal.folio.ui.components.FeedbackSnackbarEffect
import com.personal.folio.ui.components.MAX_OPML_FILE_BYTES
import com.personal.folio.ui.components.MonospaceMetaTag
import com.personal.folio.ui.components.extractDomain
import com.personal.folio.ui.components.readTextFromUriBounded
import com.personal.folio.ui.components.writeTextToUri
import com.personal.folio.ui.theme.FolioTheme
import com.personal.folio.ui.viewmodel.SourcesViewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourcesScreen(
    onOpenFeedArticles: (Long, String) -> Unit = { _, _ -> },
    viewModel: SourcesViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = FolioTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val collapsedCategories = remember { mutableStateMapOf<String, Boolean>() }
    var showAddDialog by remember { mutableStateOf(false) }
    var showCategoryManager by remember { mutableStateOf(false) }
    var selectedFeedRow by remember { mutableStateOf<FeedWithUnreadCountRow?>(null) }

    val importOpmlLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    readTextFromUriBounded(context.contentResolver, uri, MAX_OPML_FILE_BYTES)
                }.onSuccess { xml ->
                    if (xml.isNotBlank()) {
                        viewModel.importOpmlXml(xml)
                    } else {
                        snackbarHostState.showSnackbar("所选 OPML 文件为空")
                    }
                }.onFailure { err ->
                    snackbarHostState.showSnackbar("读取 OPML 文件失败：${err.message ?: "未知错误"}")
                }
            }
        }
    }

    val exportOpmlLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/xml")
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val xml = viewModel.exportOpmlXml()
                    writeTextToUri(context.contentResolver, uri, xml)
                }.onSuccess {
                    snackbarHostState.showSnackbar("OPML 订阅列表已导出")
                }.onFailure { err ->
                    snackbarHostState.showSnackbar("导出 OPML 失败：${err.message ?: "未知错误"}")
                }
            }
        }
    }

    FeedbackSnackbarEffect(
        message = state.feedbackMessage,
        snackbarHostState = snackbarHostState,
        onConsumed = { viewModel.clearFeedback() }
    )

    val groupedFeeds = remember(state.feeds, state.categories) {
        val map = linkedMapOf<String, MutableList<FeedWithUnreadCountRow>>()
        state.categories.forEach { cat -> map[cat.name] = mutableListOf() }
        state.feeds.forEach { row ->
            val key = row.categoryName ?: PromptDefaults.UNCATEGORIZED
            map.getOrPut(key) { mutableListOf() }.add(row)
        }
        map.filterValues { it.isNotEmpty() }
    }

    Scaffold(
        containerColor = colors.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    viewModel.clearCandidates()
                    showAddDialog = true
                },
                containerColor = colors.accent,
                contentColor = colors.background,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.testTag("fab_add_source")
            ) {
                Icon(Icons.Outlined.Add, contentDescription = "添加订阅源")
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "订阅源",
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 24.sp,
                        color = colors.textPrimary
                    )
                    MonospaceMetaTag(
                        text = "${state.feeds.size} SOURCES · ${state.categories.size} CATEGORIES",
                        color = colors.textMuted
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { showCategoryManager = true },
                        modifier = Modifier
                            .size(36.dp)
                            .testTag("btn_manage_categories")
                    ) {
                        Icon(
                            Icons.Outlined.Category,
                            contentDescription = "管理分类",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = { importOpmlLauncher.launch(arrayOf("*/*")) },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            Icons.Outlined.FileUpload,
                            contentDescription = "导入 OPML",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = { exportOpmlLauncher.launch("folio_subscriptions.opml") },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            Icons.Outlined.FileDownload,
                            contentDescription = "导出 OPML",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // AI Auto-Organize Strip
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp)
                    .testTag("btn_ai_classify_all")
                    .clickable(enabled = !state.isClassifyingAll && state.feeds.isNotEmpty()) {
                        viewModel.classifyAllWithAi()
                    },
                shape = RoundedCornerShape(4.dp),
                color = colors.surface,
                border = BorderStroke(0.75.dp, colors.divider)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (state.isClassifyingAll) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = colors.accent
                            )
                        } else {
                            Icon(
                                Icons.Outlined.AutoAwesome,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = if (state.isClassifyingAll) "AI 正在整理信源分类…" else "AI 一键整理分类",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.textPrimary
                        )
                    }
                    MonospaceMetaTag(text = "AUTO-SORT", color = colors.accent)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            EditorialHairline()

            if (state.feeds.isEmpty()) {
                EditorialEmptyState(
                    title = "还没有订阅任何信源",
                    subtitle = "点击右下角「+」输入 RSS/Atom 链接或任意网站主页，Folio 将自动探测订阅源并智能归类；也支持导入标准 OPML 文件。",
                    actionLabel = "添加第一个订阅源",
                    onAction = { showAddDialog = true }
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("sources_list"),
                    contentPadding = PaddingValues(bottom = 88.dp)
                ) {
                    groupedFeeds.forEach { (categoryName, feedsInCategory) ->
                        val isCollapsed = collapsedCategories[categoryName] == true
                        val totalUnread = feedsInCategory.sumOf { it.unreadCount }

                        item(key = "header_$categoryName") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.surface.copy(alpha = 0.55f))
                                    .clickable { collapsedCategories[categoryName] = !isCollapsed }
                                    .padding(horizontal = 20.dp, vertical = 11.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = if (isCollapsed) Icons.Outlined.ExpandMore else Icons.Outlined.ExpandLess,
                                        contentDescription = null,
                                        tint = colors.textSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = categoryName,
                                        fontFamily = FontFamily.Serif,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 15.5.sp,
                                        color = colors.textPrimary
                                    )
                                }
                                MonospaceMetaTag(
                                    text = "${feedsInCategory.size} 源" + if (totalUnread > 0) " · $totalUnread 未读" else "",
                                    color = colors.textMuted
                                )
                            }
                            EditorialHairline()
                        }

                        if (!isCollapsed) {
                            items(feedsInCategory, key = { it.feed.id }) { row ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("feed_row_${row.feed.id}")
                                        .clickable { selectedFeedRow = row }
                                        .padding(horizontal = 20.dp, vertical = 13.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = row.feed.title,
                                            fontFamily = FontFamily.SansSerif,
                                            fontWeight = FontWeight.Medium,
                                            fontSize = 15.sp,
                                            color = colors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val subtitle = extractDomain(row.feed.siteUrl ?: row.feed.feedUrl)
                                        if (subtitle.isNotBlank()) {
                                            MonospaceMetaTag(text = subtitle, color = colors.textMuted)
                                        }
                                        if (!row.feed.lastError.isNullOrBlank()) {
                                            Spacer(modifier = Modifier.height(3.dp))
                                            Text(
                                                text = "同步提示：${row.feed.lastError}",
                                                fontSize = 11.5.sp,
                                                lineHeight = 16.sp,
                                                color = colors.editorialAccent,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }

                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (row.unreadCount > 0) {
                                            MonospaceMetaTag(
                                                text = "${row.unreadCount}",
                                                color = colors.accent,
                                                modifier = Modifier.padding(end = 8.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = { viewModel.syncSingleFeed(row.feed.id) },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(
                                                Icons.Outlined.Refresh,
                                                contentDescription = "刷新此信源",
                                                tint = colors.textSecondary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                                EditorialHairline(modifier = Modifier.padding(horizontal = 20.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    // Add Source / Probe Homepage / Paste OPML Dialog
    if (showAddDialog) {
        AddFeedDialog(
            isLoading = state.isAdding,
            candidates = state.discoveredCandidates,
            onDismiss = { showAddDialog = false },
            onAddDirect = { url ->
                viewModel.addFeed(url) { showAddDialog = false }
            },
            onProbeHomepage = { url -> viewModel.probeHomepage(url) },
            onSelectCandidate = { url ->
                viewModel.addFeed(url) { showAddDialog = false }
            },
            onImportOpmlText = { xml ->
                viewModel.importOpmlXml(xml)
                showAddDialog = false
            }
        )
    }

    // Feed Settings Bottom Sheet
    selectedFeedRow?.let { row ->
        ModalBottomSheet(
            onDismissRequest = { selectedFeedRow = null },
            containerColor = colors.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                Text(
                    text = row.feed.title,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 19.sp,
                    color = colors.textPrimary
                )
                MonospaceMetaTag(text = row.feed.feedUrl, color = colors.textMuted)
                Spacer(modifier = Modifier.height(14.dp))
                Button(
                    onClick = {
                        selectedFeedRow = null
                        onOpenFeedArticles(row.feed.id, row.feed.title)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(4.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent)
                ) {
                    Text("查看该信源文章", color = colors.background)
                }
                Spacer(modifier = Modifier.height(12.dp))
                EditorialHairline()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp)
                    ) {
                        Text("打开时自动抽全文", fontSize = 15.sp, lineHeight = 20.sp, color = colors.textPrimary)
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            "仅执行网页正文清洗（Readability），不触发 AI 翻译",
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = colors.textSecondary
                        )
                    }
                    Switch(
                        checked = row.feed.autoFetchFullText,
                        onCheckedChange = { checked ->
                            viewModel.toggleAutoFetchFullText(row.feed.id, checked)
                            selectedFeedRow = row.copy(feed = row.feed.copy(autoFetchFullText = checked))
                        }
                    )
                }

                EditorialHairline()
                Spacer(modifier = Modifier.height(12.dp))
                Text("调整所属分类", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.textSecondary)
                Spacer(modifier = Modifier.height(8.dp))

                state.categories.chunked(3).forEach { chunk ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        chunk.forEach { cat ->
                            val isSelected = row.feed.categoryId == cat.id
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable {
                                        viewModel.updateFeedCategory(row.feed.id, cat.id)
                                        selectedFeedRow = row.copy(
                                            feed = row.feed.copy(categoryId = cat.id),
                                            categoryName = cat.name
                                        )
                                    },
                                shape = RoundedCornerShape(4.dp),
                                color = if (isSelected) colors.accent else colors.surface,
                                border = BorderStroke(0.75.dp, if (isSelected) colors.accent else colors.divider)
                            ) {
                                Text(
                                    text = cat.name,
                                    modifier = Modifier.padding(vertical = 7.dp, horizontal = 6.dp),
                                    fontSize = 12.sp,
                                    color = if (isSelected) colors.background else colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                OutlinedButton(
                    onClick = {
                        viewModel.deleteFeed(row.feed.id)
                        selectedFeedRow = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.dp, colors.editorialAccent),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = colors.editorialAccent, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("取消订阅并删除该信源", color = colors.editorialAccent)
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    // Category Manager Dialog
    if (showCategoryManager) {
        CategoryManagerDialog(
            categories = state.categories,
            onDismiss = { showCategoryManager = false },
            onCreate = { viewModel.createCategory(it) },
            onRename = { cat, name -> viewModel.renameCategory(cat, name) },
            onDelete = { viewModel.deleteCategory(it) }
        )
    }
}

@Composable
private fun AddFeedDialog(
    isLoading: Boolean,
    candidates: List<com.personal.folio.domain.model.DiscoveredFeed>,
    onDismiss: () -> Unit,
    onAddDirect: (String) -> Unit,
    onProbeHomepage: (String) -> Unit,
    onSelectCandidate: (String) -> Unit,
    onImportOpmlText: (String) -> Unit
) {
    val colors = FolioTheme.colors
    var urlInput by remember { mutableStateOf("") }
    var opmlInput by remember { mutableStateOf("") }
    var showOpmlTab by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.background,
        title = {
            Text(
                text = "添加订阅源",
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clickable { showOpmlTab = false },
                        shape = RoundedCornerShape(4.dp),
                        color = if (!showOpmlTab) colors.accent else colors.surface
                    ) {
                        Text(
                            text = "链接 / 主页探测",
                            modifier = Modifier.padding(vertical = 7.dp),
                            fontSize = 12.5.sp,
                            color = if (!showOpmlTab) colors.background else colors.textSecondary,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clickable { showOpmlTab = true },
                        shape = RoundedCornerShape(4.dp),
                        color = if (showOpmlTab) colors.accent else colors.surface
                    ) {
                        Text(
                            text = "粘贴 OPML",
                            modifier = Modifier.padding(vertical = 7.dp),
                            fontSize = 12.5.sp,
                            color = if (showOpmlTab) colors.background else colors.textSecondary,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))

                if (!showOpmlTab) {
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        label = { Text("RSS / Atom 链接或网站主页 URL") },
                        placeholder = { Text("https://example.com 或 feed.xml") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("input_feed_url")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { if (urlInput.isNotBlank()) onProbeHomepage(urlInput) },
                            enabled = !isLoading && urlInput.isNotBlank(),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("btn_probe_homepage"),
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text("探测主页", fontSize = 13.sp, color = colors.accent)
                        }
                        Button(
                            onClick = { if (urlInput.isNotBlank()) onAddDirect(urlInput) },
                            enabled = !isLoading && urlInput.isNotBlank(),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("btn_confirm_add_feed"),
                            shape = RoundedCornerShape(4.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent)
                        ) {
                            if (isLoading) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.background)
                            } else {
                                Text("直接订阅", fontSize = 13.sp, color = colors.background)
                            }
                        }
                    }

                    if (candidates.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        MonospaceMetaTag(text = "DISCOVERED FEEDS (${candidates.size})", color = colors.accent)
                        Spacer(modifier = Modifier.height(6.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            candidates.forEach { cand ->
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                        .clickable { onSelectCandidate(cand.feedUrl) },
                                    shape = RoundedCornerShape(4.dp),
                                    color = colors.surface,
                                    border = BorderStroke(0.75.dp, colors.divider)
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        Text(cand.title, fontWeight = FontWeight.Medium, fontSize = 13.5.sp, color = colors.textPrimary)
                                        MonospaceMetaTag(text = cand.feedUrl, color = colors.textMuted)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = opmlInput,
                        onValueChange = { opmlInput = it },
                        label = { Text("粘贴 OPML XML 内容") },
                        minLines = 4,
                        maxLines = 8,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("input_opml_xml")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = { if (opmlInput.isNotBlank()) onImportOpmlText(opmlInput) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("btn_confirm_import_opml"),
                        shape = RoundedCornerShape(4.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accent)
                    ) {
                        Text("导入 OPML", color = colors.background)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = colors.textSecondary)
            }
        }
    )
}

@Composable
private fun CategoryManagerDialog(
    categories: List<CategoryEntity>,
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit,
    onRename: (CategoryEntity, String) -> Unit,
    onDelete: (CategoryEntity) -> Unit
) {
    val colors = FolioTheme.colors
    var newCategoryName by remember { mutableStateOf("") }
    var editingCategory by remember { mutableStateOf<CategoryEntity?>(null) }
    var renameText by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.background,
        title = {
            Text("分类管理", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = colors.textPrimary)
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = newCategoryName,
                        onValueChange = { newCategoryName = it },
                        placeholder = { Text("新建分类名称") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            if (newCategoryName.isNotBlank()) {
                                onCreate(newCategoryName)
                                newCategoryName = ""
                            }
                        },
                        shape = RoundedCornerShape(4.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accent)
                    ) {
                        Text("添加", color = colors.background)
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                EditorialHairline()
                LazyColumn(modifier = Modifier.height(240.dp)) {
                    items(categories, key = { it.id }) { cat ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = cat.name,
                                fontSize = 14.5.sp,
                                color = colors.textPrimary,
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable(enabled = cat.name != PromptDefaults.UNCATEGORIZED) {
                                        editingCategory = cat
                                        renameText = cat.name
                                    }
                            )
                            if (cat.name != PromptDefaults.UNCATEGORIZED) {
                                TextButton(onClick = { onDelete(cat) }) {
                                    Text("删除", fontSize = 12.sp, color = colors.editorialAccent)
                                }
                            }
                        }
                        EditorialHairline()
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("完成", color = colors.accent)
            }
        }
    )

    editingCategory?.let { cat ->
        AlertDialog(
            onDismissRequest = { editingCategory = null },
            containerColor = colors.background,
            title = { Text("重命名分类", fontFamily = FontFamily.Serif) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (renameText.isNotBlank()) onRename(cat, renameText)
                        editingCategory = null
                    }
                ) { Text("保存", color = colors.accent) }
            },
            dismissButton = {
                TextButton(onClick = { editingCategory = null }) { Text("取消") }
            }
        )
    }
}
