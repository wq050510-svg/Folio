# Folio（墨刊）系统架构与安全设计文档

> 本文档基于 `audit-refactor` 审计加固后的代码实现编写，完整梳理 Folio 的分层拓扑、Room 数据模型、双通道代理与网络执行链、RSS/全文抽取流水线、手动可控 AI（SSE 流式双语精读 / 每日简报）状态机及安全边界。

---

## 1. 整体分层架构

Folio 采用 **MVVM + Clean-Layered Architecture**，依赖注入由 **Hilt** 托管，所有数据与配置纯本地落盘（Room + Jetpack DataStore），严格遵循 **0 后台偷跑 AI Token** 与 **本地优先（Local-First）** 原则。

```mermaid
flowchart TD
    subgraph UI["UI Layer (Jetpack Compose · Editorial Ink)"]
        MAIN["MainActivity / FolioApp (NavHost)"]
        FEED["FeedScreen (信息流 & 标题批量翻译)"]
        DETAIL["ArticleDetailScreen (原生阅读 / 双语流式 / 安全 WebView)"]
        BRIEF["BriefingScreen (每日 AI 晨报 & 历史归档)"]
        SOURCES["SourcesScreen (订阅源 / 分类 / OPML)"]
        SETTINGS["SettingsScreen (主题 / AI 服务商 / 双通道代理 / 备份)"]
        COMP["ui/components (EditorialComponents · SafFileIo)"]
    end

    subgraph VM["Presentation Layer (6 独立 Hilt ViewModels)"]
        V_APP["AppViewModel"]
        V_FEED["FeedViewModel"]
        V_DETAIL["ArticleDetailViewModel"]
        V_BRIEF["BriefingViewModel"]
        V_SRC["SourcesViewModel"]
        V_SET["SettingsViewModel"]
    end

    subgraph DOMAIN["Domain & Orchestration"]
        MODELS["domain/model (Models.kt)"]
        REPO["FolioRepository (业务编排 · 事务 · 脱敏备份恢复)"]
        AI_ORCH["AiOrchestrator (任务路由 · 去重 · 流式翻译与简报)"]
        AI_PARSE["AiParsers (LanguageDetector · Citation · StreamingParser)"]
    end

    subgraph DATA["Data, Network & Workers"]
        RSS["RssSyncEngine · FeedDiscoveryService · FullTextExtractor · OpmlProcessor"]
        OAI["OpenAiClient (SSE 流式 · 安全 JSON 解析 · 取消绑定)"]
        NET["NetworkClientProvider (共享 OkHttp 基础池 · 双通道代理)"]
        EXEC["HttpExecution (有界读取 · 仅环回 ConnectException 回退 · 防 HTTPS 降级)"]
        URLV["UrlSafetyValidator (HTTP/S 校验 · 本地 AI 放行 · 公网明文拦截)"]
        COOKIE["PersistentWebCookieJar (hostOnly · 过期剔除 · Mutex 持久化)"]
        ROOM[("FolioDatabase (Room SQLite · 6 Tables)")]
        DS[("UserPreferencesRepository (DataStore)")]
        WORK["WorkScheduler (FeedRefreshWorker · DailyBriefingWorker)"]
    end

    MAIN --> FEED & DETAIL & BRIEF & SOURCES & SETTINGS
    FEED --> V_FEED
    DETAIL --> V_DETAIL
    BRIEF --> V_BRIEF
    SOURCES --> V_SRC
    SETTINGS --> V_SET
    MAIN --> V_APP
    SOURCES & SETTINGS --> COMP

    V_APP & V_FEED & V_DETAIL & V_BRIEF & V_SRC & V_SET --> REPO
    V_DETAIL & V_BRIEF & V_FEED --> AI_PARSE
    REPO --> ROOM & DS & RSS & AI_ORCH & COOKIE & WORK
    AI_ORCH --> OAI & AI_PARSE & ROOM & DS
    RSS --> EXEC --> NET
    OAI --> NET & URLV
    RSS --> URLV
    NET --> COOKIE & DS
    WORK --> REPO & NET
```

---

## 2. 数据库实体关系（Room Schema v1）

```mermaid
erDiagram
    CATEGORIES ||--o{ FEEDS : "categoryId (SET_NULL)"
    FEEDS ||--o{ ARTICLES : "feedId (CASCADE)"

    CATEGORIES {
        long id PK
        string name UK
        int sortOrder
    }

    FEEDS {
        long id PK
        string title
        string feedUrl UK
        string siteUrl
        long categoryId FK
        string etag
        string lastModified
        long lastSyncedAt
        string lastError
        boolean isPaused
    }

    ARTICLES {
        long id PK
        long feedId FK
        string guid UK
        string title
        string translatedTitle
        string url
        string author
        long publishedAt
        string rawSummary
        string fullTextContent
        string translatedParagraphsJson
        string aiSummaryJson
        boolean isRead
        boolean isStarred
    }

    DAILY_BRIEFINGS {
        long id PK
        string dateString
        string timeRange
        string markdownContent
        string referencedArticleIdsJson
        long createdAt
    }

    AI_PROVIDERS {
        long id PK
        string name
        string baseUrl
        string apiKey
        string modelId
        string taskRole
        boolean isDefault
    }

    TOKEN_USAGE {
        long id PK
        string dateString
        string taskType
        string modelId
        int promptTokens
        int completionTokens
        long createdAt
    }
```

---

## 3. 双通道代理分流与安全网络执行链

`NetworkClientProvider` 维护单一共享基础 `OkHttpClient`（共用 `Dispatcher` 与 `ConnectionPool`），通过 `baseClient.newBuilder()` 派生 `rssClient`、`directRssClient` 和 `aiClient`，并在首次发出请求前通过 `awaitInitialized()` 阻塞等待 DataStore 代理配置就绪，彻底消除冷启动与 Worker 场景下的代理绕过竞态。

```mermaid
flowchart LR
    REQ["业务请求 (RSS/网页 或 AI API)"] --> INIT["awaitInitialized() 等待 DataStore 就绪"]
    INIT --> ROUTE{"ProxyRouteResolver\n按 TrafficChannel 分流"}
    ROUTE -->|"RSS_WEB"| RSS_C["rssClient\n(含 CookieJar + HttpsUpgradeOnlyRedirectInterceptor)"]
    ROUTE -->|"AI_API"| AI_C["aiClient\n(无 CookieJar + 禁用 SSL 降级 + UrlSafetyValidator)"]

    RSS_C --> EXEC["executeCancellable() + 有界读取 (≤5MB)"]
    EXEC -->|"成功"| OK["返回字节流 / XML 编码自适应解码"]
    EXEC -->|"ConnectException 且代理为环回地址且未取消"| FALLBACK["回退 directRssClient 直连"]
    EXEC -->|"Timeout / TLS 错误 / 远端代理失败 / 协程取消"| FAIL["严格 Fail-Closed 抛出错误 (不泄露 Cookie/IP)"]

    AI_C --> AI_EXEC["executeCancellable() + 有界读取 (≤2MB)"]
    AI_EXEC --> SSE["SSE 逐行解析 + 带内 error 检测 + JsonNull 防御"]
```

---

## 4. 手动可控 AI：SSE 流式双语精读时序

```mermaid
sequenceDiagram
    autonumber
    actor User
    participant Screen as ArticleDetailScreen
    participant VM as ArticleDetailViewModel
    participant Orch as AiOrchestrator
    participant Client as OpenAiClient (SSE)
    participant DB as Room (ArticleDao / TokenUsageDao)

    User->>Screen: 点击切换「双语」或「纯中文」
    Screen->>VM: setReadingMode(BILINGUAL)
    VM->>Orch: translateArticleStreaming(articleId, forceRetranslate=false)
    Orch->>DB: 查询文章与 translatedParagraphsJson

    alt 本地 Room 缓存命中且非强刷
        Orch-->>VM: emit(Cached(paragraphs))
        VM-->>Screen: 0 网络请求秒开双语视图
    else 首次翻译或手动重译
        Note over Orch: 使用 FullTextExtractor.extractCleanArticleParagraphs<br/>确保与原文视图段落数严格 1:1 对齐
        Orch->>Client: streamChatCompletion(systemPrompt, [[P0]]...[[Pn]])
        loop 每个 SSE data: 事件
            Client-->>Orch: SseStreamEvent.Delta (绑定 Call.cancel() 响应协程取消)
            Orch-->>VM: emit(Streaming(partialParagraphs))
            VM-->>Screen: 逐段流式渲染译文
        end
        alt 带内 {"error": ...} 或空响应或未解析出段落
            Client-->>Orch: throw IllegalStateException
            Orch-->>VM: emit(Error) — 拒绝写入缓存，不污染 Room
        else 正常完成且 finalMap 非空
            Client-->>Orch: SseStreamEvent.Completed(fullText, usage)
            Orch->>DB: 写入 translatedParagraphsJson + TokenUsageEntity
            Orch-->>VM: emit(Completed(finalParagraphs))
        end
    end
```

---

## 5. 安全边界与加固清单（`audit-refactor`）

| 安全维度 | 实现机制 | 核心源码位置 |
| :--- | :--- | :--- |
| **本地备份防泄露** | `exportFullBackupJson()` 默认清空所有 `AiProviderEntity.apiKey`，禁止明文密钥落入外部存储 | `data/repository/FolioRepository.kt` |
| **备份与设备迁移隔离** | `allowBackup="false"` + `fullBackupContent="false"` + `data_extraction_rules.xml` 全面排除 DB / DataStore | `AndroidManifest.xml`, `res/xml/data_extraction_rules.xml` |
| **URI 与 WebView 隔离** | `UrlSafetyValidator` 仅放行 `http`/`https`；WebView 禁用文件/内容访问及第三方 Cookie，拦截非 HTTP(S) 跳转；`ACTION_VIEW` 严格校验 | `data/network/UrlSafetyValidator.kt`, `ui/screens/ArticleDetailScreen.kt` |
| **防代理静默泄露** | 仅允许本机环回代理 (`127.0.0.1`/`::1`/`localhost`) 遇 `ConnectException` 时回退直连；超时、TLS 异常及远端代理一律 Fail-Closed | `data/network/HttpExecution.kt` |
| **防传输降级** | `HttpsUpgradeOnlyRedirectInterceptor` 允许 HTTP→HTTPS 升级、阻断 HTTPS→HTTP 降级；AI 端点拒绝公网明文 `http://` | `data/network/NetworkClientProvider.kt`, `data/ai/OpenAiClient.kt` |
| **Cookie 作用域与过期** | `PersistentWebCookieJar` 保留 `hostOnly`/`expiresAt`/`httpOnly`，按 `(domain, path, name)` 去重，支持上限裁剪与 `Mutex` 并发写 | `data/network/PersistentWebCookieJar.kt` |
| **有界读取与抗崩溃** | RSS/HTML 响应上限 5 MB、AI 响应上限 2 MB、OPML 迭代栈深度上限 32、SAF 导入上限 20 MB/5 MB 且全在 `Dispatchers.IO` 执行 | `data/network/HttpExecution.kt`, `data/rss/OpmlProcessor.kt`, `ui/components/SafFileIo.kt` |

---

## 6. 目录结构与模块职责

```text
app/src/main/java/com/personal/folio/
├── FolioApplication.kt                 # @HiltAndroidApp + HiltWorkerFactory + 带 ExceptionHandler 的启动协程
├── MainActivity.kt                     # 单 Activity Compose 宿主
├── di/AppModule.kt                     # Hilt 模块（compact Json、Room DB、DAOs、WorkManager）
├── domain/model/Models.kt              # 领域模型、主题/代理/AI 任务枚举与默认 Prompt
├── data/
│   ├── ai/                             # OpenAiClient (SSE)、AiOrchestrator、AiParsers
│   ├── local/                          # FolioDatabase (v1)、FolioDaos、Entities
│   ├── network/                        # NetworkClientProvider、HttpExecution、UrlSafetyValidator、ProxyRouteResolver、PersistentWebCookieJar
│   ├── preferences/                    # UserPreferencesRepository (DataStore)
│   ├── repository/FolioRepository.kt   # 业务编排、并发同步、事务管理、脱敏 JSON 备份恢复
│   └── rss/                            # RssSyncEngine、FeedDiscoveryService、FullTextExtractor、OpmlProcessor
├── worker/WorkScheduler.kt             # 带 NetworkType.CONNECTED 约束的 FeedRefreshWorker / DailyBriefingWorker
└── ui/
    ├── FolioApp.kt                     # 底部导航与路由骨架
    ├── components/                     # EditorialComponents、SafFileIo
    ├── screens/                        # Feed / ArticleDetail / Briefing / Sources / Settings
    ├── theme/FolioTheme.kt             # Editorial Ink 三套护眼主题与排版系统
    └── viewmodel/                      # 6 个独立 ViewModel（App / Briefing / Feed / Sources / ArticleDetail / Settings）
```
