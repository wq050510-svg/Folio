package com.personal.folio.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.personal.folio.ui.theme.FolioTheme
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun EditorialHairline(
    modifier: Modifier = Modifier,
    thickness: Dp = 0.75.dp,
    color: Color = FolioTheme.colors.divider
) {
    HorizontalDivider(modifier = modifier, thickness = thickness, color = color)
}

@Composable
fun DoubleMastheadRule(
    modifier: Modifier = Modifier,
    accentTop: Boolean = false
) {
    val colors = FolioTheme.colors
    Column(modifier = modifier.fillMaxWidth()) {
        HorizontalDivider(
            thickness = 1.25.dp,
            color = if (accentTop) colors.editorialAccent else colors.textPrimary.copy(alpha = 0.85f)
        )
        Spacer(modifier = Modifier.height(2.dp))
        HorizontalDivider(
            thickness = 0.75.dp,
            color = colors.divider
        )
    }
}

@Composable
fun MonospaceMetaTag(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = FolioTheme.colors.textMuted
) {
    Text(
        text = text,
        modifier = modifier,
        fontFamily = FontFamily.Monospace,
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.4.sp,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
fun EditorialCitationPill(
    sourceName: String,
    articleId: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = FolioTheme.colors
    Surface(
        modifier = modifier
            .testTag("citation_pill_$articleId")
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(999.dp),
        color = colors.accent.copy(alpha = 0.09f),
        border = BorderStroke(0.75.dp, colors.accent.copy(alpha = 0.42f))
    ) {
        Text(
            text = "$sourceName ↗",
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            fontFamily = FontFamily.Monospace,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = colors.accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun EditorialEmptyState(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    actionTestTag: String? = null,
    onAction: (() -> Unit)? = null
) {
    val colors = FolioTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .height(2.dp)
                .fillMaxWidth(0.18f)
                .background(colors.accent.copy(alpha = 0.55f))
        )
        Spacer(modifier = Modifier.height(18.dp))
        Text(
            text = title,
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.SemiBold,
            fontSize = 20.sp,
            color = colors.textPrimary,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = subtitle,
            fontFamily = FontFamily.SansSerif,
            fontSize = 14.sp,
            lineHeight = 22.sp,
            color = colors.textSecondary,
            textAlign = TextAlign.Center
        )
        if (actionLabel != null && onAction != null) {
            Spacer(modifier = Modifier.height(22.dp))
            OutlinedButton(
                onClick = onAction,
                modifier = if (actionTestTag != null) Modifier.testTag(actionTestTag) else Modifier,
                border = BorderStroke(1.dp, colors.accent),
                shape = RoundedCornerShape(4.dp)
            ) {
                Text(
                    text = actionLabel,
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Medium,
                    color = colors.accent
                )
            }
        }
    }
}

@Composable
fun FeedbackSnackbarEffect(
    message: String?,
    snackbarHostState: SnackbarHostState,
    onConsumed: () -> Unit
) {
    LaunchedEffect(message) {
        if (!message.isNullOrBlank()) {
            snackbarHostState.showSnackbar(message)
            onConsumed()
        }
    }
}

fun formatHourMinute(epochMillis: Long): String {
    if (epochMillis <= 0L) return ""
    val time = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalTime()
    return time.format(DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH))
}

fun formatRelativeTime(epochMillis: Long): String {
    if (epochMillis <= 0L) return "刚刚"
    val diff = System.currentTimeMillis() - epochMillis
    val minutes = diff / 60_000L
    val hours = diff / 3_600_000L
    val days = diff / 86_400_000L
    return when {
        minutes < 1 -> "刚刚"
        minutes < 60 -> "${minutes}m"
        hours < 24 -> "${hours}h"
        days < 7 -> "${days}d"
        else -> {
            val dt = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDate()
            dt.format(DateTimeFormatter.ofPattern("MMM dd", Locale.ENGLISH)).uppercase()
        }
    }
}

fun formatMastheadDate(dateString: String?): Pair<String, String> {
    val date = runCatching {
        if (!dateString.isNullOrBlank()) LocalDate.parse(dateString) else LocalDate.now()
    }.getOrElse { LocalDate.now() }
    val monthDay = date.format(DateTimeFormatter.ofPattern("MMM dd", Locale.ENGLISH)).uppercase()
    val weekday = when (date.dayOfWeek.value) {
        1 -> "MONDAY · 星期一"
        2 -> "TUESDAY · 星期二"
        3 -> "WEDNESDAY · 星期三"
        4 -> "THURSDAY · 星期四"
        5 -> "FRIDAY · 星期五"
        6 -> "SATURDAY · 星期六"
        else -> "SUNDAY · 星期日"
    }
    return monthDay to weekday
}

fun extractDomain(url: String?): String {
    if (url.isNullOrBlank()) return ""
    return runCatching {
        URI(url).host?.removePrefix("www.") ?: ""
    }.getOrDefault("")
}

fun estimateReadingMinutes(text: String): Int {
    if (text.isBlank()) return 1
    val cjkCount = text.count { it.code in 0x4E00..0x9FFF }
    val wordCount = text.split(Regex("\\s+")).count { it.isNotBlank() }
    val mins = if (cjkCount > wordCount) cjkCount / 380 else wordCount / 220
    return mins.coerceIn(1, 45)
}
