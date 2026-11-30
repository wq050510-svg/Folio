# Folio（墨刊）

> 个人私有、纯本地持久化、零算法干扰的 Android 跨领域 AI RSS 阅读器。  
> 现代期刊纸媒风（Editorial Ink）视觉排版 · 100% 手动可控 AI 消耗 · 独立双通道代理分流。

---

## 核心特性

### 1. 现代期刊纸媒风（Editorial Ink）
- **三套一键切换护眼主题**：
  - **日光纸感（Daylight Paper）**：暖纸底 `#FAF8F4` · 经典墨绿 `#1F4E3D` · 朱砂强调 `#A8382B`
  - **暗炭柔和（Charcoal Dusk）**：低噪暗灰 `#18181A`，适合夜间开灯阅读
  - **睡前极夜（Bedtime OLED）**：纯黑底 `#000000` 配低眩光暖灰字 `#B5B2AA`，严禁刺眼纯白
- **参数化排版**：衬线体（Serif）报头与标题 + 无衬线体（SansSerif）可调字号正文（默认 `16.5sp` / `1.72×` 行高） + 等宽体（Monospace）元信息标签。
- **零焦虑未读态**：无红色 `99+` 角标，仅以左侧 `6dp` 墨绿圆点区分未读，已读自动退为 `50%` 透明度。
- **极简自适应矢量图标**：墨绿底 + 暖米白折角书页与抽象脉搏弧线。

### 2. 订阅源管理与高效抓取
- 支持直接输入 RSS / Atom URL、主页 HTML `<link rel="alternate">` 自动探测，以及标准 OPML 2.0 导入与导出。
- 8 并发异步流式同步 + `ETag` / `Last-Modified`（304 跳过），内置 `Readability4J` 全文正文清洗去噪。
- 内置 Android `WebView` 网页模式兜底，支持一键将 `CookieManager` 登录态同步至 OkHttp `CookieJar` 复用。
- **独立双代理路由**：支持本地 `HTTP` / `SOCKS5` 代理，拆分为 **「RSS 与网页抓取走代理」** 与 **「AI API 请求走代理」** 两个独立开关（可实现海外信源走代理、国内大模型直连）。

### 3. 100% 手动可控 AI 能力（绝不后台偷跑 Token）
- **零自动扣费**：刷新订阅源、打开文章、抽取全文严格发起 `0` 次 AI 请求。
- **统一 OpenAI 兼容层**：内置 Gemini、DeepSeek 与自定义 OpenAI 兼容模板，支持 `GET /models` 自动拉取模型、测试连接、按轻量/深度任务分派模型、自定义 4 套中文 System Prompt 以及本地 Token 消耗统计。
- **AI 自动分类**：添加新源或点击「AI 一键整理分类」时按严格 JSON 匹配领域，未填 Key 或异常时平滑降级归入 `未分类`。
- **手动列表标题翻译**：信息流顶栏点击「译」批量翻译当前列表前 20 条外文标题，自动跳过中文标题并本地缓存。
- **流式双语精读**：文章页支持 **原文 / 双语 / 纯中文** 三态切换；首次开启 SSE 流式逐段渲染并写入 Room 持久化，二次打开零网络请求秒级命中缓存，支持手动重新翻译。
- **单篇 AI 速览（编者按）**：纸媒编者按风格可折叠速览卡片（`EDITORIAL BRIEF · AI`），一句话结论 + 核心要点 + 关键词。
- **头版晨报式「每日简报」**：跨领域去重并打破信源边界按主题重新编排，每条动态附可点击来源胶囊（如 `Nature ↗`）直达 App 内对应文章详情页，支持历史归档回看与可选 WorkManager 定时生成。

### 4. 纯本地存储与完整备份
- 所有数据（分类、订阅源、正文、译文、摘要、简报、配置与 Token 统计）全部存储于本地 Room (SQLite) 与 DataStore，零云端依赖。
- 支持 OPML 导出与整库本地 JSON 完整备份及一键恢复。

---

## 技术栈

- **语言与架构**：Kotlin 2.0 · Coroutines & Flow · MVVM + Clean Architecture · Hilt
- **UI**：Jetpack Compose · Material 3 · Navigation Compose
- **本地存储**：Room (SQLite) · Jetpack DataStore
- **网络与解析**：OkHttp 4 · Kotlinx Serialization · `com.prof18.rssparser` · Jsoup · Readability4J · WebView CookieManager
- **后台任务**：WorkManager (`HiltWorker`)

---

## 精选 OPML 信源合集

仓库 [`opml/`](opml/) 目录内置已实测连通的跨领域 RSS 订阅清单（覆盖科技与 AI、前沿科学、政治与国际、经济与商业、人文与社会、综合媒体、游戏、影视、旅游）：
- [`opml/folio_cn_direct.opml`](opml/folio_cn_direct.opml) — 国内无代理直连精选（24 源）
- [`opml/folio_overseas_proxy.opml`](opml/folio_overseas_proxy.opml) — 海外深度媒体精选（需代理，34 源）
- [`opml/folio_gaming_film_travel.opml`](opml/folio_gaming_film_travel.opml) — 游戏 / 影视 / 旅游专项合集（27 源）
- [`opml/folio_all_curated.opml`](opml/folio_all_curated.opml) — 全部 58 源完整合集

---

## 本地构建与测试

环境要求：JDK 17+、Android SDK Platform 35（`minSdk = 26`, `targetSdk = 35`）。

```bash
# 运行本地离线单元测试（含 MockWebServer）
./gradlew testDebugUnitTest

# 编译 Debug APK
./gradlew assembleDebug

# 连接真机运行端到端全功能测试
./gradlew connectedDebugAndroidTest
```
