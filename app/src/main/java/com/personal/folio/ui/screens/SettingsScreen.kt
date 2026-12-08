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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personal.folio.data.local.entity.AiProviderEntity
import com.personal.folio.domain.model.PromptConfig
import com.personal.folio.domain.model.ProxyProtocol
import com.personal.folio.domain.model.TaskRole
import com.personal.folio.domain.model.ThemeMode
import com.personal.folio.ui.components.EditorialHairline
import com.personal.folio.ui.components.FeedbackSnackbarEffect
import com.personal.folio.ui.components.MAX_BACKUP_FILE_BYTES
import com.personal.folio.ui.components.MonospaceMetaTag
import com.personal.folio.ui.components.readTextFromUriBounded
import com.personal.folio.ui.components.writeTextToUri
import com.personal.folio.ui.theme.FolioTheme
import com.personal.folio.ui.theme.folioColorsFor
import com.personal.folio.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = FolioTheme.colors
    val prefs = state.preferences
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var editingProvider by remember { mutableStateOf<AiProviderEntity?>(null) }
    var showPromptEditor by remember { mutableStateOf(false) }

    var proxyHost by remember(prefs.proxySettings.host) { mutableStateOf(prefs.proxySettings.host) }
    var proxyPort by remember(prefs.proxySettings.port) { mutableStateOf(prefs.proxySettings.port.toString()) }
    var sliderFontSize by remember(prefs.fontSizeSp) { mutableFloatStateOf(prefs.fontSizeSp) }

    val exportOpmlLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/xml")
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val xml = viewModel.exportOpml()
                    writeTextToUri(context.contentResolver, uri, xml)
                }.onSuccess {
                    snackbarHostState.showSnackbar("OPML 已导出")
                }.onFailure { err ->
                    snackbarHostState.showSnackbar("导出 OPML 失败：${err.message ?: "未知错误"}")
                }
            }
        }
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val backupJson = viewModel.exportBackupJson()
                    writeTextToUri(context.contentResolver, uri, backupJson)
                }.onSuccess {
                    snackbarHostState.showSnackbar("本地完整 JSON 备份已保存（API Key 已自动脱敏）")
                }.onFailure { err ->
                    snackbarHostState.showSnackbar("导出备份失败：${err.message ?: "未知错误"}")
                }
            }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    readTextFromUriBounded(context.contentResolver, uri, MAX_BACKUP_FILE_BYTES)
                }.onSuccess { content ->
                    if (content.isNotBlank()) {
                        viewModel.restoreBackupJson(content)
                    } else {
                        snackbarHostState.showSnackbar("所选备份文件为空")
                    }
                }.onFailure { err ->
                    snackbarHostState.showSnackbar("读取备份文件失败：${err.message ?: "未知错误"}")
                }
            }
        }
    }

    FeedbackSnackbarEffect(
        message = state.feedbackMessage,
        snackbarHostState = snackbarHostState,
        onConsumed = { viewModel.clearFeedback() }
    )

    Scaffold(
        containerColor = colors.background,
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .testTag("settings_list"),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp)
        ) {
            // Header
            item {
                Text(
                    text = "设置",
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp,
                    color = colors.textPrimary
                )
                MonospaceMetaTag(text = "FOLIO · LOCAL-FIRST CONFIGURATION", color = colors.textMuted)
            }

            // 1. Themes & Typography
            item {
                SettingsSectionHeader(title = "纸媒护眼主题与排版", tag = "APPEARANCE")
                Spacer(modifier = Modifier.height(10.dp))

                // Follow System Dark Mode Switch
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = colors.surface,
                    border = BorderStroke(0.75.dp, colors.divider),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp)
                            ) {
                                Text("跟随系统自动切换夜间模式", fontSize = 14.5.sp, lineHeight = 20.sp, color = colors.textPrimary)
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = if (prefs.followSystemDarkMode) {
                                        "浅色使用「日光纸感」· 深色自动切换至「${prefs.darkThemeChoice.displayName}」"
                                    } else {
                                        "开启后随系统深浅色自动切换，关闭则手动固定下方主题"
                                    },
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    color = colors.textSecondary
                                )
                            }
                            Switch(
                                checked = prefs.followSystemDarkMode,
                                onCheckedChange = { viewModel.setFollowSystemDarkMode(it) },
                                modifier = Modifier.testTag("switch_follow_system_theme")
                            )
                        }

                        if (prefs.followSystemDarkMode) {
                            Spacer(modifier = Modifier.height(10.dp))
                            EditorialHairline()
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("深色首选：", fontSize = 12.5.sp, color = colors.textSecondary)
                                listOf(ThemeMode.CHARCOAL_DUSK, ThemeMode.BEDTIME_OLED).forEach { darkOpt ->
                                    val isChosen = prefs.darkThemeChoice == darkOpt
                                    Surface(
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("dark_choice_${darkOpt.name}")
                                            .clickable { viewModel.setDarkThemeChoice(darkOpt) },
                                        shape = RoundedCornerShape(4.dp),
                                        color = if (isChosen) colors.accent else colors.background,
                                        border = BorderStroke(0.75.dp, if (isChosen) colors.accent else colors.divider)
                                    ) {
                                        Text(
                                            text = darkOpt.displayName,
                                            modifier = Modifier.padding(vertical = 6.dp),
                                            fontSize = 12.sp,
                                            color = if (isChosen) colors.background else colors.textSecondary,
                                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ThemeMode.entries.forEach { mode ->
                        val preview = folioColorsFor(mode)
                        val selected = !prefs.followSystemDarkMode && prefs.themeMode == mode
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .testTag("theme_${mode.name}")
                                .clickable { viewModel.setThemeMode(mode) },
                            shape = RoundedCornerShape(6.dp),
                            color = preview.background,
                            border = BorderStroke(
                                width = if (selected) 2.dp else 0.75.dp,
                                color = if (selected) colors.accent else colors.divider
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                horizontalAlignment = Alignment.Start
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Box(Modifier.size(10.dp).background(preview.textPrimary, CircleShape))
                                    Box(Modifier.size(10.dp).background(preview.accent, CircleShape))
                                    Box(Modifier.size(10.dp).background(preview.editorialAccent, CircleShape))
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = mode.displayName,
                                    fontFamily = FontFamily.Serif,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.5.sp,
                                    color = preview.textPrimary
                                )
                                Text(
                                    text = mode.subtitle,
                                    fontSize = 10.5.sp,
                                    lineHeight = 14.sp,
                                    color = preview.textSecondary
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("正文字号", fontSize = 14.5.sp, color = colors.textPrimary)
                    MonospaceMetaTag(
                        text = "${((sliderFontSize * 2).roundToInt() / 2.0)} SP",
                        color = colors.accent,
                        modifier = Modifier.testTag("font_size_value")
                    )
                }
                Slider(
                    value = sliderFontSize,
                    onValueChange = { sliderFontSize = it },
                    onValueChangeFinished = {
                        val snapped = (sliderFontSize * 2).roundToInt() / 2f
                        sliderFontSize = snapped
                        viewModel.setFontSizeSp(snapped)
                    },
                    valueRange = 14f..21f,
                    steps = 13,
                    colors = SliderDefaults.colors(
                        thumbColor = colors.accent,
                        activeTrackColor = colors.accent,
                        inactiveTrackColor = colors.divider,
                        activeTickColor = colors.background.copy(alpha = 0.6f),
                        inactiveTickColor = colors.textMuted.copy(alpha = 0.45f)
                    ),
                    modifier = Modifier.testTag("slider_font_size")
                )
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = colors.surface,
                    border = BorderStroke(0.75.dp, colors.divider),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "排版预览：克制、沉静、大留白与清晰层次，让深度阅读回归纯粹纸媒体验。",
                        modifier = Modifier.padding(12.dp),
                        fontSize = sliderFontSize.sp,
                        lineHeight = (sliderFontSize * 1.72f).sp,
                        color = colors.textPrimary
                    )
                }
            }

            // 2. AI Providers
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SettingsSectionHeader(title = "AI 服务商与模型", tag = "OPENAI COMPATIBLE")
                    TextButton(
                        onClick = {
                            viewModel.clearFetchedModels()
                            editingProvider = AiProviderEntity(
                                name = "新 OpenAI 兼容服务商",
                                baseUrl = "https://api.openai.com/v1",
                                apiKey = "",
                                modelId = "gpt-4o-mini",
                                isDefault = false,
                                taskRole = TaskRole.ALL.code
                            )
                        },
                        modifier = Modifier.testTag("btn_add_provider")
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp), tint = colors.accent)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("新增", color = colors.accent, fontSize = 13.sp)
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.providers.forEach { provider ->
                        val configured = provider.apiKey.isNotBlank()
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("provider_card_${provider.name}")
                                .clickable {
                                    viewModel.clearFetchedModels()
                                    editingProvider = provider
                                },
                            shape = RoundedCornerShape(4.dp),
                            color = colors.surface,
                            border = BorderStroke(
                                if (provider.isDefault) 1.25.dp else 0.75.dp,
                                if (provider.isDefault) colors.accent else colors.divider
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = provider.name,
                                            fontFamily = FontFamily.Serif,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 16.sp,
                                            color = colors.textPrimary
                                        )
                                        if (provider.isDefault) {
                                            Spacer(modifier = Modifier.width(8.dp))
                                            MonospaceMetaTag(text = "DEFAULT", color = colors.accent)
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(3.dp))
                                    MonospaceMetaTag(
                                        text = "${provider.modelId} · ${TaskRole.fromCode(provider.taskRole).code}",
                                        color = colors.textSecondary
                                    )
                                    MonospaceMetaTag(
                                        text = if (configured) "API KEY 已配置" else "未填 API Key（点击配置）",
                                        color = if (configured) colors.accent else colors.textMuted
                                    )
                                }
                                MonospaceMetaTag(text = "EDIT", color = colors.textSecondary)
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { showPromptEditor = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("btn_edit_prompts"),
                    shape = RoundedCornerShape(4.dp),
                    border = BorderStroke(0.75.dp, colors.divider)
                ) {
                    Icon(Icons.Outlined.EditNote, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("编辑 4 套中文 System Prompt", color = colors.textPrimary)
                }
            }

            // 3. Token Usage Statistics
            item {
                SettingsSectionHeader(title = "本地 Token 消耗统计", tag = "TOKEN USAGE")
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = colors.surface,
                    border = BorderStroke(0.75.dp, colors.divider),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            MonospaceMetaTag(text = "TODAY", color = colors.textMuted)
                            Text(
                                text = "${state.tokenSummary.todayTotal}",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 20.sp,
                                color = colors.textPrimary
                            )
                        }
                        Column {
                            MonospaceMetaTag(text = "ALL TIME", color = colors.textMuted)
                            Text(
                                text = "${state.tokenSummary.allTimeTotal}",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 20.sp,
                                color = colors.accent
                            )
                        }
                        Column {
                            MonospaceMetaTag(text = "REQUESTS", color = colors.textMuted)
                            Text(
                                text = "${state.tokenSummary.totalRequests}",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 20.sp,
                                color = colors.textPrimary
                            )
                        }
                    }
                }
            }

            // 4. Independent Dual-Channel Proxy Settings
            item {
                SettingsSectionHeader(title = "本地代理与独立分流", tag = "PROXY ROUTING")
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = colors.surface,
                    border = BorderStroke(0.75.dp, colors.divider),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ProxyProtocol.entries.forEach { proto ->
                                val selected = prefs.proxySettings.protocol == proto
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("proxy_proto_${proto.name}")
                                        .clickable {
                                            val parsedPort = proxyPort.toIntOrNull()?.coerceIn(1, 65535)
                                                ?: prefs.proxySettings.port
                                            viewModel.updateProxySettings(
                                                prefs.proxySettings.copy(
                                                    protocol = proto,
                                                    host = proxyHost.trim().ifBlank { "127.0.0.1" },
                                                    port = parsedPort
                                                )
                                            )
                                        },
                                    shape = RoundedCornerShape(4.dp),
                                    color = if (selected) colors.accent else colors.background,
                                    border = BorderStroke(0.75.dp, if (selected) colors.accent else colors.divider)
                                ) {
                                    Text(
                                        text = proto.label,
                                        modifier = Modifier.padding(vertical = 8.dp),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.5.sp,
                                        color = if (selected) colors.background else colors.textSecondary,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = proxyHost,
                                onValueChange = { proxyHost = it },
                                label = { Text("代理主机") },
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1.6f)
                                    .testTag("input_proxy_host")
                            )
                            OutlinedTextField(
                                value = proxyPort,
                                onValueChange = { proxyPort = it.filter { ch -> ch.isDigit() } },
                                label = { Text("端口") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("input_proxy_port")
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = {
                                val parsedPort = proxyPort.toIntOrNull()?.coerceIn(1, 65535) ?: 7890
                                proxyPort = parsedPort.toString()
                                viewModel.updateProxySettings(
                                    prefs.proxySettings.copy(
                                        host = proxyHost.trim().ifBlank { "127.0.0.1" },
                                        port = parsedPort
                                    )
                                )
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("btn_save_proxy"),
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text("保存代理地址与端口", color = colors.accent)
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        EditorialHairline()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp)
                            ) {
                                Text("RSS 与网页抓取走代理", fontSize = 14.5.sp, lineHeight = 20.sp, color = colors.textPrimary)
                                Spacer(modifier = Modifier.height(2.dp))
                                Text("已开系统 VPN (TUN 模式) 时无需开启；本地端口未监听时将自动回退直连", fontSize = 12.sp, lineHeight = 17.sp, color = colors.textSecondary)
                            }
                            Switch(
                                checked = prefs.proxySettings.useProxyForRss,
                                onCheckedChange = { checked ->
                                    val p = proxyPort.toIntOrNull()?.coerceIn(1, 65535) ?: prefs.proxySettings.port
                                    viewModel.updateProxySettings(
                                        prefs.proxySettings.copy(
                                            host = proxyHost.trim().ifBlank { "127.0.0.1" },
                                            port = p,
                                            useProxyForRss = checked
                                        )
                                    )
                                },
                                modifier = Modifier.testTag("switch_proxy_rss")
                            )
                        }
                        EditorialHairline()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp)
                            ) {
                                Text("AI API 请求走代理", fontSize = 14.5.sp, lineHeight = 20.sp, color = colors.textPrimary)
                                Spacer(modifier = Modifier.height(2.dp))
                                Text("关闭后可让 DeepSeek 等国内模型直连", fontSize = 12.sp, lineHeight = 17.sp, color = colors.textSecondary)
                            }
                            Switch(
                                checked = prefs.proxySettings.useProxyForAi,
                                onCheckedChange = { checked ->
                                    val p = proxyPort.toIntOrNull()?.coerceIn(1, 65535) ?: prefs.proxySettings.port
                                    viewModel.updateProxySettings(
                                        prefs.proxySettings.copy(
                                            host = proxyHost.trim().ifBlank { "127.0.0.1" },
                                            port = p,
                                            useProxyForAi = checked
                                        )
                                    )
                                },
                                modifier = Modifier.testTag("switch_proxy_ai")
                            )
                        }
                    }
                }
            }

            // 5. WorkManager Background Scheduling
            item {
                SettingsSectionHeader(title = "后台定时调度", tag = "WORKMANAGER")
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = colors.surface,
                    border = BorderStroke(0.75.dp, colors.divider),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp)
                            ) {
                                Text("定时后台刷新订阅源", fontSize = 14.5.sp, lineHeight = 20.sp, color = colors.textPrimary)
                                Spacer(modifier = Modifier.height(2.dp))
                                Text("每 ${prefs.autoRefreshIntervalHours} 小时静默同步（绝不自动调用 AI）", fontSize = 12.sp, lineHeight = 17.sp, color = colors.textSecondary)
                            }
                            Switch(
                                checked = prefs.autoRefreshEnabled,
                                onCheckedChange = { enabled ->
                                    viewModel.updateAutoRefresh(enabled, prefs.autoRefreshIntervalHours)
                                }
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        EditorialHairline()
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val hhmm = "%02d:%02d".format(prefs.dailyBriefingHour, prefs.dailyBriefingMinute)
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp)
                            ) {
                                Text("每日定时自动生成简报", fontSize = 14.5.sp, lineHeight = 20.sp, color = colors.textPrimary)
                                Spacer(modifier = Modifier.height(2.dp))
                                Text("默认关闭 · 触发时间 $hhmm", fontSize = 12.sp, lineHeight = 17.sp, color = colors.textSecondary)
                            }
                            Switch(
                                checked = prefs.dailyBriefingScheduleEnabled,
                                onCheckedChange = { enabled ->
                                    viewModel.updateDailyBriefingSchedule(
                                        enabled,
                                        prefs.dailyBriefingHour,
                                        prefs.dailyBriefingMinute
                                    )
                                }
                            )
                        }
                        if (prefs.dailyBriefingScheduleEnabled) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(7 to 0, 7 to 30, 8 to 0, 21 to 0).forEach { (h, m) ->
                                    val label = "%02d:%02d".format(h, m)
                                    val selected = prefs.dailyBriefingHour == h && prefs.dailyBriefingMinute == m
                                    Surface(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clickable { viewModel.updateDailyBriefingSchedule(true, h, m) },
                                        shape = RoundedCornerShape(4.dp),
                                        color = if (selected) colors.accent else colors.background,
                                        border = BorderStroke(0.75.dp, colors.divider)
                                    ) {
                                        Text(
                                            text = label,
                                            modifier = Modifier.padding(vertical = 6.dp),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp,
                                            color = if (selected) colors.background else colors.textSecondary,
                                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 6. Local Data & Backup
            item {
                SettingsSectionHeader(title = "数据导出与本地备份", tag = "LOCAL DATA")
                Spacer(modifier = Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { exportOpmlLauncher.launch("folio_subscriptions.opml") },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(0.75.dp, colors.divider)
                    ) {
                        Text("导出 OPML 订阅列表", color = colors.textPrimary)
                    }
                    OutlinedButton(
                        onClick = { exportBackupLauncher.launch("folio_backup.json") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("btn_export_backup"),
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(0.75.dp, colors.divider)
                    ) {
                        Text("导出完整本地 JSON 备份", color = colors.textPrimary)
                    }
                    OutlinedButton(
                        onClick = { importBackupLauncher.launch(arrayOf("application/json", "*/*")) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("btn_import_backup"),
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(0.75.dp, colors.divider)
                    ) {
                        Text("从本地 JSON 备份恢复", color = colors.accent)
                    }
                    Text(
                        text = "安全提示：导出的本地 JSON 备份会自动清空各 AI 服务商的 API Key，防止密钥明文外泄；在新设备恢复后请重新填写 API Key。",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = colors.textSecondary
                    )
                }
                Spacer(modifier = Modifier.height(28.dp))
            }
        }
    }

    // Provider Editor Dialog
    editingProvider?.let { initial ->
        AiProviderEditDialog(
            initial = initial,
            fetchedModels = state.fetchedModels,
            isTesting = state.isTestingProvider,
            isFetchingModels = state.isFetchingModels,
            onDismiss = { editingProvider = null },
            onSave = { updated ->
                viewModel.saveProvider(updated)
                editingProvider = null
            },
            onDelete = if (initial.id != 0L) {
                {
                    viewModel.deleteProvider(initial)
                    editingProvider = null
                }
            } else null,
            onTest = { baseUrl, apiKey, modelId ->
                viewModel.testConnection(baseUrl, apiKey, modelId)
            },
            onFetchModels = { baseUrl, apiKey ->
                viewModel.fetchModels(baseUrl, apiKey)
            }
        )
    }

    // Prompt Editor Dialog
    if (showPromptEditor) {
        PromptEditorDialog(
            initial = prefs.prompts,
            onDismiss = { showPromptEditor = false },
            onSave = { updated ->
                viewModel.updatePrompts(updated)
                showPromptEditor = false
            },
            onResetDefaults = {
                viewModel.resetPrompts()
                showPromptEditor = false
            }
        )
    }
}

@Composable
private fun SettingsSectionHeader(title: String, tag: String) {
    val colors = FolioTheme.colors
    Column {
        MonospaceMetaTag(text = tag, color = colors.accent)
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = title,
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.SemiBold,
            fontSize = 18.sp,
            color = colors.textPrimary
        )
    }
}

@Composable
private fun AiProviderEditDialog(
    initial: AiProviderEntity,
    fetchedModels: List<String>,
    isTesting: Boolean,
    isFetchingModels: Boolean,
    onDismiss: () -> Unit,
    onSave: (AiProviderEntity) -> Unit,
    onDelete: (() -> Unit)?,
    onTest: (String, String, String) -> Unit,
    onFetchModels: (String, String) -> Unit
) {
    val colors = FolioTheme.colors
    var name by remember { mutableStateOf(initial.name) }
    var baseUrl by remember { mutableStateOf(initial.baseUrl) }
    var apiKey by remember { mutableStateOf(initial.apiKey) }
    var modelId by remember { mutableStateOf(initial.modelId) }
    var isDefault by remember { mutableStateOf(initial.isDefault) }
    var taskRole by remember { mutableStateOf(TaskRole.fromCode(initial.taskRole)) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.background,
        title = {
            Text(
                text = if (initial.id == 0L) "新增 AI 服务商" else "配置 ${initial.name}",
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Base URL") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("input_provider_baseurl")
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API Key") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("input_provider_apikey")
                )
                OutlinedTextField(
                    value = modelId,
                    onValueChange = { modelId = it },
                    label = { Text("Model ID") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("input_provider_model")
                )

                Text("分任务角色（可选）", fontSize = 12.5.sp, color = colors.textSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TaskRole.entries.forEach { role ->
                        val selected = taskRole == role
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { taskRole = role },
                            shape = RoundedCornerShape(4.dp),
                            color = if (selected) colors.accent else colors.surface,
                            border = BorderStroke(0.75.dp, colors.divider)
                        ) {
                            Text(
                                text = role.code,
                                modifier = Modifier.padding(vertical = 7.dp),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                                color = if (selected) colors.background else colors.textSecondary,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("设为默认主力模型", fontSize = 14.sp, color = colors.textPrimary)
                    Switch(checked = isDefault, onCheckedChange = { isDefault = it })
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { onTest(baseUrl, apiKey, modelId) },
                        enabled = !isTesting && apiKey.isNotBlank() && baseUrl.isNotBlank() && modelId.isNotBlank(),
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        if (isTesting) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 1.8.dp)
                        } else {
                            Text("测试连接", fontSize = 12.5.sp, color = colors.accent)
                        }
                    }
                    OutlinedButton(
                        onClick = { onFetchModels(baseUrl, apiKey) },
                        enabled = !isFetchingModels && apiKey.isNotBlank() && baseUrl.isNotBlank(),
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        if (isFetchingModels) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 1.8.dp)
                        } else {
                            Text("拉取模型", fontSize = 12.5.sp, color = colors.accent)
                        }
                    }
                }

                if (fetchedModels.isNotEmpty()) {
                    MonospaceMetaTag(text = "CLICK TO SELECT MODEL (${fetchedModels.size})", color = colors.accent)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        fetchedModels.forEach { m ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { modelId = m },
                                shape = RoundedCornerShape(4.dp),
                                color = colors.surface,
                                border = BorderStroke(0.75.dp, colors.divider)
                            ) {
                                Text(
                                    text = m,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    color = colors.textPrimary
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        initial.copy(
                            name = name.trim().ifBlank { "AI Provider" },
                            baseUrl = baseUrl.trim(),
                            apiKey = apiKey.trim(),
                            modelId = modelId.trim(),
                            isDefault = isDefault,
                            taskRole = taskRole.code
                        )
                    )
                },
                enabled = baseUrl.isNotBlank() && modelId.isNotBlank(),
                shape = RoundedCornerShape(4.dp),
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
                modifier = Modifier.testTag("btn_save_provider")
            ) {
                Text("保存", color = colors.background)
            }
        },
        dismissButton = {
            Row {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) {
                        Text("删除", color = colors.editorialAccent)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("取消", color = colors.textSecondary)
                }
            }
        }
    )
}

@Composable
private fun PromptEditorDialog(
    initial: PromptConfig,
    onDismiss: () -> Unit,
    onSave: (PromptConfig) -> Unit,
    onResetDefaults: () -> Unit
) {
    val colors = FolioTheme.colors
    var classify by remember { mutableStateOf(initial.classifyPrompt) }
    var translate by remember { mutableStateOf(initial.translatePrompt) }
    var summary by remember { mutableStateOf(initial.summaryPrompt) }
    var briefing by remember { mutableStateOf(initial.briefingPrompt) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.background,
        title = {
            Text("System Prompt 编辑器", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = classify,
                    onValueChange = { classify = it },
                    label = { Text("1. 自动分类（严格 JSON 版）") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = translate,
                    onValueChange = { translate = it },
                    label = { Text("2. 双语新闻信达雅翻译") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = summary,
                    onValueChange = { summary = it },
                    label = { Text("3. 单篇编者按速览") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = briefing,
                    onValueChange = { briefing = it },
                    label = { Text("4. 头版跨领域每日简报") },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = onResetDefaults,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Icon(Icons.Outlined.Restore, contentDescription = null, modifier = Modifier.size(16.dp), tint = colors.editorialAccent)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("一键恢复全部默认 Prompt", color = colors.editorialAccent)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(PromptConfig(classify, translate, summary, briefing)) },
                shape = RoundedCornerShape(4.dp),
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent)
            ) {
                Text("保存", color = colors.background)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = colors.textSecondary) }
        }
    )
}
