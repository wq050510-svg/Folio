<div align="center">

# Folio（墨刊）

**个人私有 · 纯本地持久化 · 零算法干扰的 Android 跨领域 AI RSS 阅读器**

现代期刊纸媒风（Editorial Ink）视觉排版 · 100% 手动可控 AI 消耗 · 独立双通道代理分流

[![Android CI](https://github.com/wq050510-svg/Folio/actions/workflows/ci.yml/badge.svg)](https://github.com/wq050510-svg/Folio/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/wq050510-svg/Folio?style=flat-square&color=1F4E3D)](https://github.com/wq050510-svg/Folio/releases/latest)
[![Platform](https://img.shields.io/badge/Android-8.0%2B%20(API%2026%2B)-3DDC84?style=flat-square&logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![License: MIT](https://img.shields.io/badge/License-MIT-A8382B?style=flat-square)](LICENSE)

[下载最新版本](https://github.com/wq050510-svg/Folio/releases/latest) · [系统架构文档](ARCHITECTURE.md) · [精选 OPML 信源](opml/) · [反馈问题](https://github.com/wq050510-svg/Folio/issues)

</div>

---

## ✨ 核心特性

### 1. 现代期刊纸媒风（Editorial Ink）

| 主题模式 | 背景底色 | 视觉风格与适用场景 |
| :--- | :--- | :--- |
| **日光纸感（Daylight Paper）** | `#FAF8F4` | 暖纸底 + 经典墨绿 `#1F4E3D` + 朱砂强调 `#A8382B`，模拟印刷纸刊质感 |
| **暗炭柔和（Charcoal Dusk）** | `#18181A` | 低噪暗灰背景，适合夜间开灯长文阅读 |
| **睡前极夜（Bedtime OLED）** | `#000000` | 纯黑底配低眩光暖灰字 `#B5B2AA`，杜绝刺眼纯白，支持跟随系统深色模式 |

- **参数化排版**：衬线体（Serif）报头与标题 + 无衬线体（SansSerif）可调字号正文（默认 `16.5sp` / `1.72×` 行高） + 等宽体（Monospace）元信息标签。
- **零焦虑未读态**：无红色 `99+` 角标，仅以左侧 `6dp` 墨绿圆点区分未读，已读条目自然退为 `50%` 透明度。
- **极简自适应矢量图标**：墨绿底 + 暖米白折角书页与抽象脉搏弧线。

### 2. 订阅源管理与高效抓取

- **多方式入源**：支持直接输入 RSS / Atom URL、主页 HTML `<link rel="alternate">` 自动探测，以及标准 **OPML 2.0** 导入导出。
- **并发与增量同步**：8 并发异步流式拉取 + `ETag` / `Last-Modified`（304 跳过），内置 `Readability4J` 自动清洗正文噪声，剥离 CSS 隐藏 DOM 与重复导语标题。
- **WebView 登录态复用**：内置 `WebView` 网页模式兜底，一键将 `CookieManager` 登录态同步至 OkHttp `CookieJar`。
- **独立双通道代理路由**：支持本地 `HTTP` / `SOCKS5` 代理，独立拆分 **「RSS 与网页抓取走代理」** 与 **「AI API 请求走代理」**（例如海外信源走代理、国内大模型直连）；仅在本机环回代理端口不可达（`ConnectException`）时回退直连，其余超时、TLS 异常与远端代理故障严格 Fail-Closed，防止流量与 Cookie 静默泄露。

### 3. 100% 手动可控 AI 能力（绝不后台偷跑 Token）

> 刷新订阅源、打开文章、抽取全文严格发起 **`0` 次** AI 请求，所有 AI 能力均由你主动点击触发（定时晨报需在设置中显式开启）。

- **统一 OpenAI 兼容层**：内置 **Gemini**、**DeepSeek** 与自定义 OpenAI 兼容模板，支持 `GET /models` 自动拉取模型、连通性测试、按轻量 / 深度任务分派模型、自定义 4 套中文 System Prompt 及本地 Token 消耗统计。
- **AI 自动分类**：添加新源或点击「AI 一键整理分类」时按严格 JSON 归类领域，未配置 Key 或异常时平滑降级归入 `未分类`。
- **手动列表标题翻译**：信息流顶栏点击「译」批量翻译当前列表前 20 条外文标题，自动跳过中文标题并持久化缓存。
- **SSE 流式双语精读**：文章页支持 **原文 / 双语 / 纯中文** 三态切换；首次开启流式逐段渲染并落盘 Room，二次打开零网络请求秒开，支持手动重译。
- **单篇 AI 速览（编者按）**：纸媒编者按风格可折叠卡片（`EDITORIAL BRIEF · AI`），提炼一句话结论、核心要点与关键词。
- **头版晨报式「每日简报」**：跨领域去重并打破信源边界按主题重构，每条附可点击来源胶囊（如 `Nature ↗`）直达 App 内原文，支持跨日期自动清理与历史归档回看，并支持可选 `WorkManager` 定时生成。

### 4. 纯本地存储与完整备份

- 分类、订阅源、正文、译文、摘要、简报、配置与 Token 统计全部落盘本地 **Room (SQLite)** 与 **DataStore**，零云端账号依赖；已通过 `allowBackup="false"` 与 Android 12+ `data_extraction_rules` 同时禁止云备份和设备迁移导出。
- 内置 **OPML 导出** 与 **整库本地 JSON 备份 / 一键恢复**（导出 JSON 默认自动清空 API Key 字段以防明文密钥泄露）。

---

## 📦 快速安装与上手

1. 前往 [**Releases 页面**](https://github.com/wq050510-svg/Folio/releases/latest) 下载最新的 APK 安装包。
2. 安装后进入 **订阅源（Sources）** 页面，可直接导入仓库内置的 OPML 合集快速体验。
3. 如需启用翻译、速览或每日简报，前往 **设置（Settings）** 填入你自己的 OpenAI 兼容 API Key（Gemini / DeepSeek / 自建转发等）并按需配置代理分流。

---

## 📚 精选 OPML 信源合集

仓库 [`opml/`](opml/) 目录内置已实测连通的跨领域 RSS 订阅清单（覆盖科技与 AI、前沿科学、政治与国际、经济与商业、人文与社会、综合媒体、游戏、影视、旅游）：

| 文件 | 说明 | 源数量 |
| :--- | :--- | :---: |
| [`opml/folio_all_curated.opml`](opml/folio_all_curated.opml) | 完整精选合集（包含直连、海外与专项全部 58 个信源） | 58 |
| [`opml/folio_cn_direct.opml`](opml/folio_cn_direct.opml) | 国内无代理直连精选 | 24 |
| [`opml/folio_overseas_proxy.opml`](opml/folio_overseas_proxy.opml) | 海外深度媒体精选（需代理） | 34 |
| [`opml/folio_gaming_film_travel.opml`](opml/folio_gaming_film_travel.opml) | 游戏 / 影视 / 旅游专项子集（已包含在 58 源总合集中） | 27 |

---

## 🏗️ 技术栈与工程结构

| 层级 | 技术选型 |
| :--- | :--- |
| **语言与并发** | Kotlin 2.0 · Coroutines & Flow · Kotlinx Serialization |
| **架构与注入** | MVVM + Clean Architecture · Hilt · `HiltWorker` (WorkManager) |
| **UI 与主题** | Jetpack Compose · Material 3 · Navigation Compose |
| **本地持久化** | Room (SQLite) · Jetpack DataStore Preferences |
| **网络与解析** | OkHttp 4 · `rssparser` · Jsoup · Readability4J · WebView `CookieManager` |

```text
Folio/
├── app/src/main/java/com/personal/folio/
│   ├── data/
│   │   ├── ai/            # OpenAiClient (SSE)、AiOrchestrator、AiParsers
│   │   ├── local/         # Room Database、DAO、Entities
│   │   ├── network/       # 双通道代理路由、共享 OkHttp 池、安全 HTTP 执行与 UrlSafetyValidator、CookieJar
│   │   ├── preferences/   # DataStore 用户配置与 Token 统计
│   │   ├── repository/    # FolioRepository 核心业务编排与脱敏 JSON 备份恢复
│   │   └── rss/           # RSS 并发同步、HTML 自动探测、Readability 全文提取、迭代式 OPML 解析
│   ├── di/                # Hilt 依赖注入模块
│   ├── domain/model/      # 领域模型与枚举
│   ├── ui/
│   │   ├── components/    # 期刊风格公共组件与 IO 线程 SAF 文件读写
│   │   ├── screens/       # 信息流、文章精读、每日简报、订阅源、设置
│   │   ├── theme/         # Editorial Ink 三套护眼主题与排版系统
│   │   └── viewmodel/     # 6 个独立页面 ViewModel（App / Briefing / Feed / Sources / ArticleDetail / Settings）
│   └── worker/            # WorkManager 带网络约束定时刷新与每日简报 Worker
├── app/src/test/          # 9 套 37 项本地离线单元测试（含 MockWebServer / 安全与边界回归）
├── app/src/androidTest/   # 真机端到端 UI 测试
├── ARCHITECTURE.md        # 系统架构图、Mermaid 时序图与安全边界详解
└── opml/                  # 精选跨领域 OPML 订阅源合集
```

---

## 🛠️ 本地构建与测试

**环境要求**：JDK 17+、Android SDK Platform 35（`minSdk = 26`，`targetSdk = 35`）。

```bash
# 运行本地离线单元测试（含 MockWebServer）
./gradlew testDebugUnitTest

# 编译 Debug APK
./gradlew assembleDebug

# 连接真机运行端到端全功能测试
./gradlew connectedDebugAndroidTest
```

---

## 🔒 隐私说明

- 所有订阅内容、阅读记录、本地配置与 API Key 均仅保存在你的设备本地，不经过任何第三方中转服务器。
- 除你主动配置的订阅源地址与 AI 服务商 Endpoint 外，应用不会发起任何遥测、统计或后台静默请求。

---

## 📄 开源协议

本项目基于 [MIT License](LICENSE) 开源。
