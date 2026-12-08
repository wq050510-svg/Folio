package com.personal.folio.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personal.folio.domain.model.BriefingSection
import com.personal.folio.domain.model.BriefingTimeRange
import com.personal.folio.ui.components.DoubleMastheadRule
import com.personal.folio.ui.components.EditorialCitationPill
import com.personal.folio.ui.components.EditorialEmptyState
import com.personal.folio.ui.components.EditorialHairline
import com.personal.folio.ui.components.FeedbackSnackbarEffect
import com.personal.folio.ui.components.MonospaceMetaTag
import com.personal.folio.ui.components.formatHourMinute
import com.personal.folio.ui.components.formatMastheadDate
import com.personal.folio.ui.theme.FolioTheme
import com.personal.folio.ui.viewmodel.BriefingViewModel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BriefingScreen(
    onOpenArticle: (Long) -> Unit,
    viewModel: BriefingViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = FolioTheme.colors
    val bodyFontSize = FolioTheme.bodyFontSizeSp
    val snackbarHostState = remember { SnackbarHostState() }
    var showHistorySheet by remember { mutableStateOf(false) }
    var showClearConfirmDialog by remember { mutableStateOf(false) }

    // Daily rollover reset: automatically clears previous days' briefings when entering/resuming on a new date
    LifecycleResumeEffect(Unit) {
        viewModel.checkDailyBriefingReset()
        onPauseOrDispose {}
    }

    FeedbackSnackbarEffect(
        message = state.errorMessage ?: state.statusMessage,
        snackbarHostState = snackbarHostState,
        onConsumed = { viewModel.clearFeedback() }
    )

    val (mastheadDate, mastheadWeekday) = formatMastheadDate(state.selectedBriefing?.dateString)
    val currentIndex = state.briefings.indexOfFirst { it.id == state.selectedBriefing?.id }
    val hasOlder = currentIndex >= 0 && currentIndex + 1 < state.briefings.size
    val hasNewer = currentIndex > 0

    Scaffold(
        containerColor = colors.background,
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .testTag("briefing_list"),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp)
        ) {
            // Front-page Morning Newspaper Masthead
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MonospaceMetaTag(
                        text = "FOLIO · 墨刊  |  MORNING BRIEF",
                        color = colors.textMuted
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (state.briefings.size > 1) {
                            IconButton(
                                onClick = { viewModel.selectPreviousBriefing() },
                                enabled = hasOlder,
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                                    contentDescription = "上一期简报",
                                    tint = if (hasOlder) colors.textPrimary else colors.textMuted.copy(alpha = 0.35f)
                                )
                            }
                            IconButton(
                                onClick = { viewModel.selectNextBriefing() },
                                enabled = hasNewer,
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                                    contentDescription = "下一期简报",
                                    tint = if (hasNewer) colors.textPrimary else colors.textMuted.copy(alpha = 0.35f)
                                )
                            }
                        }
                        if (state.briefings.isNotEmpty()) {
                            IconButton(
                                onClick = { showClearConfirmDialog = true },
                                modifier = Modifier
                                    .size(34.dp)
                                    .testTag("btn_clear_briefings")
                            ) {
                                Icon(
                                    Icons.Outlined.DeleteOutline,
                                    contentDescription = "清空简报",
                                    tint = colors.textSecondary
                                )
                            }
                        }
                        IconButton(
                            onClick = { showHistorySheet = true },
                            modifier = Modifier
                                .size(34.dp)
                                .testTag("btn_briefing_history")
                        ) {
                            Icon(
                                Icons.Outlined.History,
                                contentDescription = "历史简报",
                                tint = colors.textSecondary
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                DoubleMastheadRule(accentTop = true)
                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = mastheadDate,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 36.sp,
                    lineHeight = 42.sp,
                    letterSpacing = (-0.5).sp,
                    color = colors.textPrimary
                )
                Spacer(modifier = Modifier.height(4.dp))
                MonospaceMetaTag(
                    text = mastheadWeekday,
                    color = colors.editorialAccent
                )

                val parsed = state.parsedBriefing
                if (parsed != null && state.selectedBriefing != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "跨 ${parsed.sections.size.coerceAtLeast(1)} 大领域 · 精选 ${parsed.referencedArticleIds.size.coerceAtLeast(parsed.sections.sumOf { it.items.size })} 篇 · 约 ${parsed.estimatedReadMinutes} 分钟",
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 13.5.sp,
                        color = colors.textSecondary
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))
                DoubleMastheadRule(accentTop = false)
                Spacer(modifier = Modifier.height(16.dp))

                // Time range & Generate control bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BriefingTimeRange.entries.forEach { range ->
                        val selected = state.selectedTimeRange == range
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .testTag("briefing_range_${range.name}")
                                .clickable { viewModel.selectTimeRange(range) },
                            shape = RoundedCornerShape(4.dp),
                            color = if (selected) colors.surface else colors.background,
                            border = BorderStroke(
                                width = if (selected) 1.dp else 0.75.dp,
                                color = if (selected) colors.accent else colors.divider
                            )
                        ) {
                            Text(
                                text = range.label,
                                modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) colors.accent else colors.textSecondary,
                                maxLines = 1,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = { viewModel.generateBriefing() },
                    enabled = !state.isGenerating,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .testTag("btn_generate_briefing"),
                    shape = RoundedCornerShape(4.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.background
                    ),
                    elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp)
                ) {
                    if (state.isGenerating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = colors.background
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text("正在汇总跨领域晨报…", fontSize = 14.sp)
                    } else {
                        Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("生成每日 AI 简报", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                }
                Spacer(modifier = Modifier.height(20.dp))
            }

            // Briefing Content or Empty State
            val parsed = state.parsedBriefing
            if (state.selectedBriefing == null || parsed == null) {
                item {
                    EditorialEmptyState(
                        title = "今日晨报尚未排版",
                        subtitle = "汇总跨领域订阅源，去重去噪并按主题重新编排。在「设置」填入任意 OpenAI 兼容 API Key 后，点击上方按钮即可生成今日头版晨报。"
                    )
                }
            } else {
                itemsIndexed(parsed.sections, key = { idx, s -> "${idx}_${s.title}" }) { _, section ->
                    BriefingSectionCard(
                        section = section,
                        bodyFontSize = bodyFontSize,
                        onOpenArticle = onOpenArticle
                    )
                }

                item {
                    Spacer(modifier = Modifier.height(12.dp))
                    EditorialHairline()
                    Spacer(modifier = Modifier.height(12.dp))
                    MonospaceMetaTag(
                        text = "AI EDITION · MODEL: ${state.selectedBriefing?.modelUsed.orEmpty()} · 每日零点自动清空",
                        color = colors.textMuted
                    )
                    Spacer(modifier = Modifier.height(28.dp))
                }
            }
        }
    }

    if (showClearConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearConfirmDialog = false },
            containerColor = colors.background,
            title = {
                Text(
                    text = "清空全部简报？",
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary
                )
            },
            text = {
                Text(
                    text = "将清空今日已生成及归档的全部 AI 简报，此操作不可撤销。",
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = colors.textSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirmDialog = false
                        viewModel.clearAllBriefings()
                    }
                ) {
                    Text("确认清空", color = colors.editorialAccent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmDialog = false }) {
                    Text("取消", color = colors.textSecondary)
                }
            }
        )
    }

    if (showHistorySheet) {
        ModalBottomSheet(
            onDismissRequest = { showHistorySheet = false },
            containerColor = colors.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "历史简报归档",
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 20.sp,
                    color = colors.textPrimary
                )
                Spacer(modifier = Modifier.height(12.dp))
                EditorialHairline()
                if (state.briefings.isEmpty()) {
                    Text(
                        text = "暂无历史归档",
                        modifier = Modifier.padding(vertical = 24.dp),
                        color = colors.textSecondary
                    )
                } else {
                    state.briefings.forEach { item ->
                        val isSelected = item.id == state.selectedBriefing?.id
                        val timeText = formatHourMinute(item.createdAt)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.selectBriefing(item.id)
                                    showHistorySheet = false
                                }
                                .padding(vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    text = if (timeText.isNotEmpty()) "${item.dateString} · $timeText" else item.dateString,
                                    fontFamily = FontFamily.Serif,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = 16.sp,
                                    color = if (isSelected) colors.accent else colors.textPrimary
                                )
                                MonospaceMetaTag(
                                    text = "${if (item.timeRangeHours < 0) "ALL UNREAD" else "${item.timeRangeHours}H"} · ${item.modelUsed}",
                                    color = colors.textMuted
                                )
                            }
                            if (isSelected) {
                                MonospaceMetaTag(text = "CURRENT", color = colors.accent)
                            }
                        }
                        EditorialHairline()
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BriefingSectionCard(
    section: BriefingSection,
    bodyFontSize: Float,
    onOpenArticle: (Long) -> Unit
) {
    val colors = FolioTheme.colors
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(vertical = 8.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(18.dp)
                    .background(colors.accent)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = section.title,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 19.sp,
                color = colors.textPrimary
            )
        }
        EditorialHairline(color = colors.divider)
        Spacer(modifier = Modifier.height(12.dp))

        section.items.forEachIndexed { idx, item ->
            Column(modifier = Modifier.fillMaxWidth()) {
                if (item.headline.isNotBlank()) {
                    Text(
                        text = item.headline,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = (bodyFontSize + 0.5f).sp,
                        lineHeight = ((bodyFontSize + 0.5f) * 1.48f).sp,
                        color = colors.textPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                }
                if (item.body.isNotBlank()) {
                    Text(
                        text = item.body,
                        fontFamily = FontFamily.SansSerif,
                        fontSize = (bodyFontSize - 0.5f).sp,
                        lineHeight = ((bodyFontSize - 0.5f) * 1.70f).sp,
                        color = colors.textSecondary
                    )
                }
                if (item.citations.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        item.citations.forEach { citation ->
                            EditorialCitationPill(
                                sourceName = citation.sourceName,
                                articleId = citation.articleId,
                                onClick = { onOpenArticle(citation.articleId) }
                            )
                        }
                    }
                }
            }
            if (idx < section.items.lastIndex) {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
        Spacer(modifier = Modifier.height(22.dp))
    }
}
