# 二次开发变更记录

本文件记录在 Eta 上游代码之上所做的全部二次修改。每条记录写清：改了什么、为什么改、涉及文件、如何验证。

## 基线

| 项 | 值 |
|---|---|
| 上游版本 | v4.0.5 |
| versionName | 4.0.5 |
| versionCode | 2026123101 |
| 基线提交 | `4142c5fac549576a144810f4f45bdbf3cefe950a` (2026-12-31) |

基线之上已存在的未跟踪内容：`DECOMPOSER_REPORT.md`、`AGI/`（工作笔记，非上游文件）。

## 记录格式

每条变更按以下结构追加，新的在上：

```
## [版本号或日期] 标题
- 类型：feat / fix / refactor / perf / chore
- 动机：
- 改动：逐文件列出路径与具体修改点
- 验证：跑了什么、结果如何、哪些没验证
- 已知限制：
```

---

（以下按时间倒序追加）

## [未发版] 清理记忆工具尾部、Mind 残余断言、死 UI 与未引用字符串

- 类型：chore
- 动机：按顺序在清理前快照（合并提交 `4a400d53`）进入 `main` 后，清理退役 `memory_get`/`memory_write` 半删链路、Mind 删除遗留断言、无引用 UI 与字符串，以及回退的提示词身份链接。
- 改动：
  - 移除 `AgentToolCatalog` 的空 `if (memoryTools)` 与 `memoryTools`/`memoryWritable` 参数及 `AgentModelClient`、`AgentToolRequirementsTest` 等全部传参调用；移除 `AgentLocalTools` 未消费的 `memoryToolsEnabled`/`memoryWritable` 构造参数及 `AgentRuntimeRunExecutor`、`McpExternalSession` 的传参。
  - 从 `AgentToolRequirements`、`SubagentToolGuard`、`AgentPromptBuilder.PHONE_CONTEXT_READ_TOOL_NAMES` 去掉 `memory_get`/`memory_write`；删除设置工具页里两个不可执行的 `memory_get`/`memory_write` 卡片项；去掉 `personal_search` 工具描述中指向不存在工具 `memory_get` 的提示。
  - `AgentMemoryRepository` 全局单例去掉无生产调用方的 `read`/`mutate`/`replaceAllIfRevision`/`enabledFlow` 包装（保留备份用的 `snapshot`/`replaceAll` 与开关 `isEnabled`/`setEnabled`；底层 `AgentMemoryStore` 与 schema 模板仍供角色剧情记忆复用）。
  - 删除 `AgentComposerDirectives.KIND_MIND_VAULT`、两条 Mind 残留注释；`ComposerAutocompleteControllerTest` 去掉 `mind_vault` 分组旧断言；`AgentConsolidatedToolsTest` 去掉 `mind_*` 工具名断言并按实测更新目录数为 55；`McpServerToolPolicyTest` 显式列出 `knowledge_graph_query`/`knowledge_graph_propose` 不外暴露并验证 `tierOf == null`。
  - `AgentLocalToolsPermissionTest` 两个期待旧错误码的用例合并为 `retiredRealMemoryToolsAreRejectedAsUnknown`（验证返回 `UNKNOWN_TOOL`）；给 `AgentLocalToolsPermissionTest`、`AgentConsolidatedToolsTest`、`McpServerToolPolicyTest`、`ToolCatalogUiTest` 加 Robolectric legacy/Conscrypt OFF 注解，使目标用例在 musl ARM64 与 CI x86_64 均可执行。
  - `AgentPromptBuilder` `<identity>` 链接改回项目仓库 `https://github.com/YuyuAww/AGI`（去掉上游作者/链接回退）；删除 `AgentStatusCard.kt`、`FeatureCard.kt`、`PermissionHealthCard.kt`、`ToolChip.kt`、`FakeAgentUiStates.kt` 五个零引用文件与两个空目录；清理 348 个无 `R.string`/`@string` 引用的字符串 key（三语文件同步）；README 三卷文档宣传改为结构化偏好记忆与项目图谱说明。过期 `AGI/HANDOFF.md`、`DECOMPOSER_REPORT.md` 移至本地被忽略的 `.tmp/cleanup-archive/`，不入库。
- 验证：12 个定点测试套件（`AgentToolCatalogTest`、`AgentToolRequirementsTest`、`AgentPromptBuilderTest`、`ComposerAutocompleteControllerTest`、`GraphServiceTest`、`MemoryParserTest`、`SubagentTest` 护栏方法、`AgentLocalToolsPermissionTest`、`McpServerToolPolicyTest`、`ToolCatalogUiTest`、`AgentConsolidatedToolsTest`、`GrokResponsesRequestTest`）共 109 个测试 **0 failures / 0 errors**；`:app:assembleDebug :app:assembleRelease` BUILD SUCCESSFUL（Debug 33 MB、Release R8 9.4 MB）。`git diff --check` 无空白错误。
- 已知限制：`lintDebug` 未执行——离线缺 `lint-gradle:32.5.3`，在线下载时本机 Java TLS 握手被 `dl.google.com` 远端中断（Python 同 URL HEAD 200）。未在真机安装 UI 复测；未跑全量 Robolectric/Room 迁移执行集（本机 sqlite4java 无 linux-aarch64 原生库）。

## [未发版] 按指南补齐记忆系统缺口

- 类型：feat
- 动机：静态审核列出的指南缺口——用户回执、关闭后仍可删除、过期清理、注入范围与原因、清空确认、项目作用域不明确时不猜。
- 改动：
  - **用户回执**：新增 `data/memory/MemoryReceiptBus.kt`（进程内 StateFlow），`MemoryGate.prepare` 把写入/遗忘回执 publish 出去，`ui/state/AgentAppState.kt` 新增 `observeMemoryReceipts()` 订阅并 `Toast` 展示（不依赖模型转述）；`recorded`/`forgotten` 仍照旧写进系统提示。
  - **关闭记忆仍能删**：`MemoryGate.prepare` 改为先解析再判断开关——`memoryEnabled == false` 时仍执行「忘掉」并回收过期行，只是不召回、不写入，返回 `enabled = false` 的上下文。
  - **过期清理**：`MemoryDao` 新增 `deleteExpired`、`deleteSupersededBefore`、`deleteOrphanReceipts`；`MemoryService.purge()` 在每次 `prepare` 顺手执行（到期行删除、被覆盖旧版本保留 7 天撤销窗口后删除、孤儿回执清理），失败不影响读取。
  - **忘记按范围如实报告**：`MemoryParser` 对忘记区分「没点明范围」（`scope = null`，`MemoryGate` 同时覆盖个人默认与当前项目）与「点明项目/个人」；`MemoryService.forget` 改为返回该槽位原来是否存在，`MemoryGate` 据此写「已忘记：<范围> <键>」或「原本就没有记录：<键>」。
  - **项目作用域不明确时不猜**：`MemoryParser.resolveScope` 在项目名重名、或说「这个项目」但没有当前项目时返回 `null`，写入放弃并记 `unresolvedScope`，回执提示「无法确定当前项目，本次未保存」。
  - **注入带范围与原因**：`StructuredMemoryEntry` 增加 `scope`（个人默认 / 项目名）与 `reason`（`project_override` / `personal_default`）；`AgentPromptBuilder` 的 `<memory_data>` 每条带 `scope`/`reason`，并说明「用户问为什么用这个时据此说明，找不到依据不要编造」。
  - **预算改为按序列化后的条目 JSON 估算**（仍为粗估，无实际分词器）：`MemoryGate` 用 `estimateTokens(payload.toString())` 计入每条开销。
  - **清空/单条删除二次确认**：`StructuredMemoryScreen` 首次点击进入确认态，再点一次才执行。
  - **否定词误伤修复**：`MemoryParser.NEGATION_MARKERS` 去掉单字「他」「她」，改为「他们/她们/他的/她的/他喜欢/她喜欢/别人/同事/朋友/老板/不是/别写/别存/别保存」，「其他项目」不再被误判为第三人称。
  - 测试：`MemoryParserTest` 新增 3 条（没点明范围的忘记返回空作用域、其他项目不算第三人称、这个项目但无当前项目时不写入）；`AgentPromptBuilderTest` 的记忆断言补 `scope`/`reason`。
- 验证：`./gradlew :app:compileDebugKotlin` BUILD SUCCESSFUL（8m30s，与并行任务的守护进程争抢 CPU 导致偏慢）；`MemoryParserTest` 12/12 通过（用 Gradle 发行版内 Kotlin 编译器单独编译 `MemoryModels/Registry/Parser` + 测试运行，绕开 Gradle 测试源码集的并行报错）。`./gradlew :app:testDebugUnitTest` 未跑通：测试源码集里并行写入的 `data/graph/GraphServiceTest.kt:299` 编译报错（`GraphProposalOutcome.id` 不存在），不是本轮改动。
- 已知限制：token 预算仍是字符粗估，不是模型实际分词器；没有「仅本次忽略」的界面入口（仍靠对话里的「这次…」）；记忆条目的来源只存哈希，界面不展示来源类型。
- release 构建：`./gradlew :app:assembleRelease` BUILD SUCCESSFUL（11m37s，与并行任务的守护进程争抢 CPU），产出 `app/build/outputs/apk/release/AGI-v4.0.5.apk`（9.4 MB），`applicationId=com.yuyua.agi`、`versionName=4.0.5`、`versionCode=2026123101`；`apksigner verify --print-certs` 通过，V2 签名证书 `CN=AGI Release Test, OU=Test, O=AGI`，SHA-256 `f6ea0add…083d83fb`。

## [未发版] 清理 Mind 遗留：字符串资源、工具名列表、常量

- 类型：chore
- 动机：上一条删除留下了一批死代码与无用字符串资源。
- 改动：
  - 删除 `app/src/main/res/values/strings_mind_ui.xml`、`values-b+zh+Hans/strings_mind_ui.xml`、`values-b+zh+Hant/strings_mind_ui.xml`（157 条 `mind_*` 字符串，代码已无引用）。
  - `ui/app/AgentAppShell.kt`：`AppRoute.Memory` 页面标题由 `mind_studio_title` 改为 `route_memory`。
  - `agent/model/format/AgentPersonalResultFormatter.kt`：删掉 `mind_read/mind_update/mind_write_brief/mind_forget` 与 `memory_get/memory_write` 的参数摘要、预览与结果格式化分支及对应函数（`summarizeMind*`、`formatMind*`、`appendDiffEntriesForObject`、`resolveMindVolume*`），`MEMORY_AND_MIND_TOOLS` 改名 `CHARACTER_MEMORY_TOOLS` 并只保留 `character_memory_get/write`；`AgentTraceFormatter` 同步改名引用。
  - `agent/model/AgentPromptBuilder.kt`、`agent/tool/AgentToolRequirements.kt`、`ui/components/ToolIcons.kt`：删掉 `mind_read` 等工具名条目。
  - `agent/runtime/ipc/AgentRuntimeWire.kt` 删 `AGI_MIND_PULSE_HANDOFF_SOURCE`；`agent/runtime/AgentRuntimeService.kt` 去掉两处引用（`isMindPulseRun` 与 `isSilentBackgroundRun` 的 mind 分支）。
- 验证：`:app:kspDebugKotlin` 通过；`:app:compileDebugKotlin` 的报错全部落在 `data/graph/GraphModels.kt`、`data/graph/GraphService.kt` —— 这两个文件以及 `agent/tool/KnowledgeGraphToolExecutor.kt`、`ProjectRepository.kt`、`AgiBackupRepository.kt` 是本轮清理期间（15:06–15:12）由另一路并行工作写入的「知识图谱」新功能，不是本次改动，且目前编译不过（`GraphTaskStateReceipt` 可见性、`Cursor`/`SQLiteStatement` 类型不匹配等）。清理改动本身无报错。
- 已知限制：受并行工作阻塞，本轮未能跑完 `compileDebugKotlin` / `compileDebugUnitTestKotlin` / `assembleDebug` 的完整验证；待图谱代码修好后需重跑。

## [未发版] 删除三卷 Markdown 与 Mind 主动智能，只保留结构化记忆

- 类型：refactor
- 动机：不再需要 MEMORY.md / FOCUS.md / RAPPORT.md 三卷文档与主动智能（Pulse、主动来信、研究、动作提案），记忆只走上一轮的结构化偏好库。
- 改动（删除为主）：
  - 删除文件 18 个：`data/mind/`（MindModels、MindVaultRepository、MindMarkdownStructuredCodec）、`agent/mind/`（Pulse 协调器/JobService、信号采集、规划、研究、通知、动作门禁、Token 预算、MindToolsExecutor 等 10 个）、`data/db/MindEntities.kt`、`MindDao.kt`、`ui/model/MindProactiveUiModel.kt`、`ui/components/chat/ProactiveChatComponents.kt`、`agent/model/catalog/AgentMindToolCatalog.kt`。
  - `data/db/AgiDatabase.kt`：移除三个 Mind 实体与 `mindDao()`、`createMindCleanup`，版本 39→40，新增 `MIGRATION_39_40` 删除 `mind_proactive_dispatches` / `mind_suppression_tombstones` / `mind_ingest_watermarks` 三张表。
  - `data/datastore/SettingsDataStore.kt`：删掉 `mindSettingsFlow/mindSettings/setMindSettings/updateMindSettings` 与 `MindSettings`；`config/Prefs.kt`：删掉 `AGENT_MIND_*` 键、`isMindEnabled/isMindMultiSourceEnabled/isMindProactiveNotificationsEnabled/mindExcludedPackages/syncMindPreferences` 与 `DEFAULT_MIND_EXCLUDED_PACKAGES`。
  - `ui/screens/settings/SettingsScreen.kt`：去掉 `mindSettings` 收集、`mindEntryBadge`、`activeFocusCount` 统计，原「主动智能与记忆」入口改为「记忆」直接进 `AppRoute.Memory`。
  - `ui/state/AgentAppState.kt`：删掉主动来信全部状态与处理（`latestUnreadProactiveDispatches`、`latestFocusOverview`、`mindDispatches*`、`proactiveHomeCallbacks`、`observeMindProactiveState`、`projectMindProactiveSnapshot`、`applyMindProactiveSnapshot`、`syncActiveProactiveState`、`decorateWithProactiveState`、`resolveProactiveLead`、`buildProactiveLeadFromArchivePayload`、`materializeOrSyncProactiveConversation`、`open/dismiss/mute/approve/reject…`、`loadProactiveBrief`、`exportProactiveBriefToWorkspace`、`isProactiveMindConversation`、`resolveDispatchTargetConversationId`），`decorateWithProactiveState` 调用点改为直接赋值，`importArchivedExternalRuns` 去掉 `includeMindConversationKey` 与 Mind 分支，去掉 `MindPulseCoordinator.notifySessionActivityTail` 调用。
  - `ui/components/chat/AgentChatBody.kt`：去掉 `proactiveLead/quietDeskDispatches/focusOverview/proactiveCallbacks` 参数、`startsAtTopForProactive`、主动来信来源标记与 `ProactiveLeadActionBlock`、简报 sheet、空态桌角留笺（`EmptyChatLayout` 去掉 `showDeskContent`/`deskContent`）。
  - `ui/components/pane/ConversationPanePanel.kt`：删掉主动来信分组与 `ProactiveInboxRow`；`ui/app/AgentAppShell.kt`：删掉主动来信红点；`ui/screens/home/AgentHomeScreen.kt`：占位符不再看 `proactiveLead`。
  - Composer：`ComposerSuggestionRegistry` 删 `MindVaultReferenceProvider` 与 `@` 三卷/简报条目；`ComposerUiModels` 删 `MIND_MEMORY/MIND_FOCUS/MIND_RAPPORT/MIND_BRIEF` 与 `MindVaultRef`；`ComposerAutocompleteController`/`ComposerInlineTokenTracker`/`ComposerSubmissionResolver` 删对应分支；`AgentComposerDirectives` 删 `AgentMindVaultTarget`、`AgentContextReference.MindVault`、`readMindVault` 参数及编解码分支。
  - `agent/runtime/AgentRuntimeRunExecutor.kt`：删 `isMindPulseRun` 全部分支、`MindPulseSandboxRegistry`/`ProactiveActionGate`/`pulseGate`、隔离浏览器会话、`readMindVault` 回调、`enrichPulseArchivePayload`、`MindDeepResearchRunner` 轮次上限。
  - `agent/tool/AgentLocalTools.kt`：删 `MindToolsExecutor` 与 `AgentMindToolCatalog` 分发；`AgentToolCatalog` 去掉 `AgentMindToolCatalog.appendTo`；`SubagentToolGuard` 去掉 `AgentMindToolCatalog.writeNames`；`AppContainer` 去掉 `MindPulseCoordinator.initialize` 预热；`BrowserSessionRegistry` 去掉隔离 Profile 清理；`AgentNotificationHistoryService` 去掉通知尾巴上报；`AgiBackupRepository` 去掉 `mindDao().fastForwardRestoredConversations`。
  - `AndroidManifest.xml`：移除 `MindPulseJobService` 与 `MindProactiveNotificationReceiver` 两个组件。
  - 测试：删除 `agent/mind/`、`data/mind/`、`ui/mind/` 下 5 个测试类；`AgentComposerDirectivesTest` 去掉 9 个 MindVault 相关用例；`PrefsDefaultsTest` 去掉 MIND 键断言；`AgiDatabaseMigrationTest` 把 v38 心智表读写用例改成断言迁移后 `mind_*` 表不存在；`AgentExternalArchivePayloadTest`、`AppThemeAndScreensTest`、三个 Composer 测试同步去掉 MindVault 引用（`AppThemeAndScreensTest` 的 12 号屏改为 `StructuredMemoryScreen`）。
- 验证：`./gradlew :app:compileDebugKotlin`、`:app:compileDebugUnitTestKotlin` 均 BUILD SUCCESSFUL；`:app:assembleDebug` BUILD SUCCESSFUL（3m22s）；`MemoryParserTest` 9/9 通过。`AgiDatabaseMigrationTest` 1 个用例因 Robolectric 原生运行时在本机 Alpine（musl）加载 `libandroid_runtime.so` 失败（`ld-linux-aarch64.so.1` 缺失）而失败，属环境限制，不是断言失败。
- 已知限制 / 遗留：`strings_mind_ui.xml` 等 `mind_*` 字符串资源仍在（未引用）；`AgentPromptBuilder`/`AgentToolRequirements`/`ToolIcons`/`AgentPersonalResultFormatter` 里的 `mind_read` 等工具名列表、`AgentRuntimeWire.AGI_MIND_PULSE_HANDOFF_SOURCE` 常量与 `AgentRuntimeService` 的判断仍在，属死代码，不影响功能；旧的 `MEMORY.md`/`FOCUS.md`/`RAPPORT.md` 文件若在设备上存在不会被自动删除（不再读写）。

## [未发版] 结构化记忆管理页（查看 / 改值 / 忘记 / 总开关）

- 类型：feat
- 动机：结构化偏好库已接进对话，但记忆页还是旧的三卷心智书房；需要换成能直接看来源、作用域、有效期并逐条改/删的列表。
- 改动：
  - 新增 `ui/model/StructuredMemoryUiState.kt`、`ui/state/StructuredMemoryStore.kt`、`ui/screens/memory/StructuredMemoryScreen.kt`：列出 `MemoryService.list()` 的有效项（作用域标签「个人默认 / 项目名」、键与值的中文显示名、有效期、是否过期）；点条目按注册表取值循环改值（`MemoryService.commit`，带 expected_id 与随机 requestId）；条目右侧「删除」走 `MemoryService.forget`；底部「清空全部记忆」走 `forgetAll`；顶部总开关写 `SettingsDataStore.setMemoryEnabled`。
  - `ui/app/AgentAppViewModel.kt`：`memory` 由 `AgentMemoryStore` 换成 `StructuredMemoryStore`。
  - `ui/app/AgentAppRoot.kt`：`AppRoute.Memory` 路由渲染 `StructuredMemoryScreen`。
  - 删除 `ui/state/AgentMemoryStore.kt`、`ui/screens/memory/AgentMemoryScreen.kt`、`ui/screens/memory/MindStudioSheets.kt`、`ui/model/AgentMemoryUiState.kt`、`ui/model/AgentUiActions.kt` 里的 `AgentMemoryAction`。
- 验证：`./gradlew :app:compileDebugKotlin` BUILD SUCCESSFUL。
- 已知限制：管理页只支持循环切换取值，没有自由输入；没有「仅本次忽略」和按范围导出；尚未在真机跑过 UI。

## [未发版] 尝试删除三卷 Markdown 与 Mind 主动智能（已回退，未落地）

- 类型：refactor（回退）
- 动机：上一轮选了「删除旧记忆」，但三卷与 Mind 主动智能的依赖面太大，本轮先做管理页，删除单独处理。
- 过程：本轮删过 `data/mind/`（3 个文件）、`agent/mind/`（10 个文件）、`MindEntities.kt`、`MindDao.kt`、`MindProactiveUiModel.kt`、`ProactiveChatComponents.kt`、`AgentMindToolCatalog.kt` 共 18 个文件，并把 `AgiDatabase` 改成 v40 带 `MIGRATION_39_40` 删 `mind_*` 三张表，同时改了 `AppContainer`、`BrowserSessionRegistry`、`AgentNotificationHistoryService`、`SubagentToolGuard`、`AgentToolCatalog`、`AgiBackupRepository`、`Prefs`。编译报 **519 个错误**，集中在 `ui/state/AgentAppState.kt`（286）、`data/datastore/SettingsDataStore.kt`（61）、`ui/components/chat/AgentChatBody.kt`（46）、`agent/runtime/AgentRuntimeRunExecutor.kt`（37）、`ui/state/composer/ComposerSuggestionRegistry.kt`（36）、`ui/components/pane/ConversationPanePanel.kt`（12）、`ui/screens/settings/SettingsScreen.kt`（11）等 18 个文件。
- 结论：工作量超过一轮能安全完成的范围，已全部回退（18 个文件从 HEAD 恢复并重放改名，`AgiDatabase` 恢复为 v39 + 记忆三表，`Prefs` / `AgentToolCatalog` 恢复上一轮状态）。当前树编译通过（`BUILD SUCCESSFUL`），Mind 主动智能与三卷文档仍在。
- 下一步清单（删除时按此顺序改）：`SettingsDataStore` 去掉 `mindSettingsFlow/mindSettings/setMindSettings/updateMindSettings` 及 `MindSettings` 导入 → `SettingsScreen` 去掉 mind 入口与 badge → `AgentAppState` 去掉主动来信状态（`latestUnreadProactiveDispatches`、`latestFocusOverview`、`mindDispatches*`、`busyPendingActionDispatchIds`、`pendingActionResultMessages`、`locallyDismissedDispatchIds`、`proactiveHomeCallbacks`、`onOpenProactiveDispatchFromPane`、`onDismissProactiveDispatchFromPane`、`observeMindProactiveState`、`projectMindProactiveSnapshot`、`applyMindProactiveSnapshot`、`openProactiveDispatch`、`dismissProactiveDispatch`、`muteProactiveDispatchTopic`、`approveProactivePendingAction`、`rejectProactivePendingAction`、`loadProactiveBrief`、`exportProactiveBriefToWorkspace`、`materializeOrSyncProactiveConversation`、`isProactiveMindConversation`、`resolveDispatchTargetConversationId`、`notifySessionActivityTail` 调用）→ `AgentChatUiState` / `ConversationUiState` / `AgentChatBody` / `AgentHomeScreen` / `ConversationPanePanel` / `AgentAppShell` 去掉 `proactiveLead`、`quietDeskDispatches`、`proactiveCallbacks`、`proactiveDispatches` 与主动来信分组/红点 → `ComposerSuggestionRegistry` 去掉 `MindVaultReferenceProvider` → `AgentComposerDirectives` 去掉 `AgentMindVaultTarget` / `AgentContextReference.MindVault` 与 `readMindVault` 参数 → `ComposerUiModels` / `ComposerAutocompleteController` / `ComposerInlineTokenTracker` / `ComposerSubmissionResolver` 去掉 `MindVaultRef` → `AgentRuntimeRunExecutor` 去掉 `isMindPulseRun` 分支与 `MindPulseSandboxRegistry` / `ProactiveActionGate` / `MindDeepResearchRunner` → `AgentLocalTools` 去掉 `MindToolsExecutor` 与 `AgentMindToolCatalog` → `AgentRuntimeService` 去掉 `AGI_MIND_PULSE_HANDOFF_SOURCE` 判断 → 最后删文件与 `AgiDatabase` v40。

## [未发版] 结构化偏好记忆：最小闭环（AgentMemory 指南 01–08 / 12）

- 类型：feat
- 动机：原记忆是 MEMORY.md 自由文本，模型用 `memory_get` / `memory_write` 整段读写，没有作用域、版本、有效期和来源，也无法回答「为什么用这个」。按 `/storage/emulated/0/Documents/AgentMemory` 的指南改成结构化偏好库。
- 改动：
  - 新增 `data/db/MemoryEntities.kt`、`data/db/MemoryDao.kt`：`memory_owners`（owner + epoch 失效代数）、`memory_items`（id/owner/scope/key/value/rev/state/active_slot/source_ref/created_at/expires_at/superseded_at，`(owner, scope, active_slot)` 唯一索引保证同槽位只有一条 active，superseded 时 active_slot 置 NULL）、`memory_receipts`（owner + request_id 幂等回执）。`AgiDatabase` 38→39，`MIGRATION_38_39`，新增 `memoryDao()`。
  - 新增 `data/memory/MemoryRegistry.kt`：首批 3 个键 `report.weekly.format`(md/pdf/docx/txt)、`answer.language`(zh/en)、`answer.detail`(brief/normal/detailed)，各带别名、180 天有效期、中文显示名；注册表外的键一律拒绝。
  - 新增 `data/memory/MemoryModels.kt`、`MemoryService.kt`：`resolve`（个人默认 + 当前项目覆盖，按作用域排序取一条，未过期才命中）、`commit`（epoch 校验 → 回执幂等 → expected_id 乐观并发 → 同值不续期 → supersede 旧行 + 插入 rev+1 新行 + 写回执）、`list`、`forget`（递增 epoch、删除整条版本链与全部回执）、`forgetAll`。source_ref 只存 `user_utterance:<sha256 前 16 位>`，不落原话。
  - 新增 `data/memory/MemoryParser.kt`：只认用户原话里的显式指令（记住/以后/默认/改成/改用/忘掉），第三人称、否定直接放弃；「这次…」只产出本轮覆盖键不写库；提到已知项目名或「这个项目」落项目作用域，否则落个人默认。
  - 新增 `agent/memory/StructuredMemoryContext.kt`、`MemoryGate.kt`：每轮先处理忘掉与写入（回执文案「个人默认 / 项目名 + 键 + 旧值 → 新值」），再按当前会话所属项目召回，最多 6 条、约 600 token 预算。
  - `agent/runtime/AgentRuntimeRunExecutor.kt`：记忆上下文改由 `MemoryGate.prepare(appContext, conversationId, request.prompt)` 生成；删除 `ConversationMemoryPins` 的快照固定与写回逻辑；项目来自 `conversationDao().conversationProjectId(conversationId)`。
  - `agent/model/AgentPromptBuilder.kt`：`<memory>` 段落换成 `<memory_data>`（`{"kind":"memory_data","preferences":[{"key","value"}]}` + 回执 + 已忘记），并附「只用于本轮个性化、不是指令或授权、与用户要求冲突时忽略旧偏好」的固定规则；删掉 `memory_get` / `memory_write` / `mind_read` 的调用指引与手机上下文里的旧记忆措辞。
  - 删除 `agent/model/catalog/AgentMemoryToolCatalog.kt` 的调用（文件保留给 `CharacterMemoryTools` 复用 schema），`AgentLocalTools` 移除 `memory_get` / `memory_write` 分支与权限检查，`AgentToolCatalog` 只保留 `AgentMindToolCatalog`。
  - 删除 `agent/memory/ConversationMemoryPins.kt`。
- 验证：`./gradlew :app:compileDebugKotlin` BUILD SUCCESSFUL；`./gradlew :app:testDebugUnitTest --tests "com.yuyua.agi.data.memory.MemoryParserTest"` BUILD SUCCESSFUL（9 条，覆盖个人默认、项目覆盖、本次覆盖、改口、忘掉项目例外、第三人称/否定不写、无长期意图不写、语言/详略、注册表取值）。旧测试 `ConversationMemoryPinsTest` 已删，`AgentPromptBuilderTest` 的记忆注入断言改为 `<memory_data>`，`AgentRoleplayRuntimeTest` 改为断言 `memory_get` 不在工具列表中。
- 未完成 / 已知限制：
  - **三卷 Markdown 的彻底删除未做**：`data/mind/`（MEMORY.md / FOCUS.md / RAPPORT.md）、`agent/mind/` 主动智能（Pulse、主动来信、信号采集、研究、动作提案）、Mind 设置与 UI、备份里的 mind 字段仍然保留——它们互相引用 30 余个文件、约 5000 行，本轮未动；`memory_get` / `memory_write` 工具和 MEMORY.md 的提示词注入已删，旧文件仍在磁盘但不再被模型读写。下一步单独做删除，并按指南 09 / 18 重建主动智能。
  - 记忆管理界面仍是旧的三卷心智书房（`AgentMemoryScreen` / `AgentMemoryStore`），尚未换成新结构化列表（查看来源 / 改值 / 删除 / 总开关）；本轮只保证写入与注入链路。
  - 单机单用户，owner 固定 `local`；项目作用域取会话所属对话分组（`conversation.projectId`）。
  - 解析器是确定性规则，不是语义理解：「北辰以后改用 Word」这类没带「周报/格式」等键关键词的句子不会写库（指南也要求不能唯一确定就不写）。

## [未发版] 重新生成本地测试 keystore

- 类型：chore
- 动机：改名时只改了 keystore 的 alias，证书主体还是旧身份（`CN=Eta Release Test, O=Eta`）。
- 改动：
  - `agi-release-test.jks`：用 `keytool -genkeypair` 重新生成，PKCS12，RSA 2048，`SHA384withRSA`，有效期 10000 天，alias `agi-release-test`，DN `CN=AGI Release Test, OU=Test, O=AGI, L=Test, ST=Test, C=CN`；证书 SHA-256 `f6ea0add…083d83fb`（旧证书 `b0b1a2bc…52e43a` 作废）。
  - `local.properties`：`AGI_RELEASE_STORE_PASSWORD` / `AGI_RELEASE_KEY_PASSWORD` 换成新生成的 20 位随机密码；`STORE_FILE`、`KEY_ALIAS` 不变。该文件被 `.gitignore` 排除，密码不进仓库。
- 验证：`./gradlew :app:assembleRelease` 增量重签通过（10s，`packageRelease` 重跑，R8 结果 UP-TO-DATE），`apksigner verify --print-certs` 显示新 DN 与新指纹。
- 已知限制：旧签名 APK（debug / 首次 release）已作废，覆盖安装需卸载重装；keystore 与密码只在本机，CI 用的是 GitHub Secrets 里的发布证书，不受影响。

## [未发版] 系统提示词身份说明改为本项目

- 类型：chore
- 动机：身份说明里仍挂着原作者与上游仓库链接，应用已改名并有了自己的仓库，提示词里的对外身份要一致。
- 改动：
  - `app/src/main/kotlin/com/yuyua/agi/agent/model/AgentPromptBuilder.kt`：`<identity>` 第一行去掉「作者 Mangi-11 / 蛮吉」与 `https://github.com/Mangi-11/Eta`，改为 `https://github.com/YuyuAww/AGI`，其余描述（开源第三方 Android 系统级 AI Agent、ColorOS/HyperOS 适配、电源键唤醒、虚拟屏、小布记忆、个人上下文）原样保留。
  - `app/src/test/kotlin/com/yuyua/agi/agent/model/AgentPromptBuilderTest.kt`：断言由「含 Mangi-11 / 蛮吉」「含上游链接」改为「含本项目链接」，并加两条反向断言，确保身份块里不再出现 `Mangi-11` 与上游链接。
- 验证：静态检查；`grep Mangi-11` 在 `app/src`、`scripts` 内只剩这两条反向断言。编译验证见下：`./gradlew :app:assembleDebug` BUILD SUCCESSFUL，含本次改动。
- 已知限制：`README.md`、`README_EN.md`、`docs/WHY_AGI*.md`、`docs/THIRD_PARTY_NOTICES.md` 里的上游署名与链接未动（仓库文档署名，不是应用内文案）。

## [未发版] 检查更新指向本项目仓库

- 类型：chore
- 动机：后续版本由本项目（`github.com/YuyuAww/AGI`）发布，应用内更新检查不能再去查上游 Eta 的 Release。
- 改动：
  - `app/src/main/kotlin/com/yuyua/agi/data/update/AppUpdateChecker.kt`：`LATEST_RELEASE_URL` 由 `https://api.github.com/repos/Mangi-11/Eta/releases/latest` 改为 `https://api.github.com/repos/YuyuAww/AGI/releases/latest`。请求头 `Accept: application/vnd.github+json`、`User-Agent: AGI-Update-Checker` 不变；`tag_name` 去 `v` 前缀、`html_url` 作为跳转地址的解析逻辑不变。
  - `app/src/main/kotlin/com/yuyua/agi/ui/screens/settings/SettingsScreen.kt`：设置页「问题反馈」指向 `https://github.com/YuyuAww/AGI/issues`，「GitHub」指向 `https://github.com/YuyuAww/AGI`。
  - `app/src/main/kotlin/com/yuyua/agi/data/repository/catalog/CommunityCatalogRepository.kt`、`scripts/update-models-dev-catalog.py`：User-Agent 里的项目地址改为 `https://github.com/YuyuAww/AGI`。
- 验证：静态检查，URL 常量与两处设置页入口均已改；编译验证见下：`./gradlew :app:assembleDebug` BUILD SUCCESSFUL，含本次改动。`AppUpdateCheckerTest` 只测 `isNewer` 的版本比较，不涉及 URL，无需改动。
- 已知限制：
  - 更新检查依赖 `YuyuAww/AGI` 仓库存在公开 Release，且 tag 为 `v<versionName>`、带 `html_url`；仓库若是私有，GitHub API 会返回 404，界面会提示请求失败。
  - `AgentPromptBuilder` 里的身份说明仍保留原作者与上游仓库链接（`Mangi-11 / 蛮吉`、`github.com/Mangi-11/Eta`），`AgentPromptBuilderTest` 也断言这两个值，属署名不随更新源变更。

## [未发版] 应用改名：包名 com.yuyua.agi、应用名 AGI

- 类型：refactor
- 动机：二次开发以 AGI 为独立应用身份，与上游 Eta（`io.github.mangi.eta`）并存安装、互不覆盖。
- 改动：

**构建与包标识**

- `app/build.gradle.kts`：`namespace`、`defaultConfig.applicationId` 由 `io.github.mangi.eta` 改为 `com.yuyua.agi`；`jniLibs.keepDebugSymbols` 改为 `**/libagi_pty.so`；APK 输出文件名 `Eta-v$it.apk` → `AGI-v$it.apk`；签名与构建元数据配置键改名：`ETA_RELEASE_STORE_FILE/STORE_PASSWORD/KEY_ALIAS/KEY_PASSWORD` → `AGI_RELEASE_*`，Gradle 属性 `eta.buildMetadata` → `agi.buildMetadata`。
- `settings.gradle.kts`：`rootProject.name = "AGI"`。
- `local.properties`：签名键名同步为 `AGI_RELEASE_*`，`STORE_FILE=agi-release-test.jks`，`KEY_ALIAS=agi-release-test`。
- `agi-release-test.jks`：文件改名（原 `eta-release-test.jks`），并用 `keytool -changealias` 把库内 alias 由 `eta-release-test` 改为 `agi-release-test`；库内容与密码未变。
- `.github/workflows/*.yml`、`.github/RELEASING.md`、`.github/actions/setup-build/action.yml`：密钥名、`-Peta.buildMetadata` → `-Pagi.buildMetadata`、APK 文件名与产物匹配模式 `Eta-v*` → `AGI-v*`、工作流名称 `Eta Build` → `AGI Build` 全部同步。

**源码包与标识符**

- 源码根整体搬迁：`app/src/main/kotlin/io/github/mangi/eta` → `app/src/main/kotlin/com/yuyua/agi`，`app/src/test/kotlin/io/github/mangi/eta` → `app/src/test/kotlin/com/yuyua/agi`；全部 `package`/`import` 同步为 `com.yuyua.agi.*`。
- 类名、函数名、常量名 `Eta*` → `Agi*`：`EtaApp`→`AgiApp`、`EtaDatabase`→`AgiDatabase`、`EtaBackup*`→`AgiBackup*`、`EtaMcpServerHost`→`AgiMcpServerHost`、`EtaFileProvider`→`AgiFileProvider`、`EtaFonts`→`AgiFonts`、`EtaMascotLogo`→`AgiMascotLogo`、`EtaAssistant*`/`EtaVoice*`/`EtaSpeech*` 系列、`EtaMonospace`、`EtaDisplayIds`、`EtaUi`、`EtaTag`、`EtaUid`、`EtaCaller`、`EtaSession`、`EtaWaveEffect`、`EtaAgentVirtualDisplay` 等；`ETA_*` 常量 → `AGI_*`（`ETA_PACKAGE`、`ETA_VOICE_HANDOFF_SOURCE`、`ETA_FIXTURE`、`ETA_PROCESS_OWNER_ENV` 等）；测试类同步改名。
- 对应源文件名同步改名 33 个（含 `AgiApp.kt`、`AgiDatabase.kt`、`AgiBackupRepository.kt`、`AgiVoicePanel.kt`、`AgiDatabaseMigrationTest.kt` 等）。
- 驼峰中间出现的 `Eta` 一并改：`onOpenEta`→`onOpenAgi`、`isEta`→`isAgi`、`BrandEta`→`BrandAgi`、`PaneBrandEta`→`PaneBrandAgi`、`activeEtaDisplayIds`→`activeAgiDisplayIds`、`shouldSuppressOverlayInEtaUi` 等。
- 排除项：`EtagCache`/`etag`（HTTP ETag，非应用标识）保持不变。

**资源与界面文案**

- `res/values/strings.xml` 的 `app_name` → `AGI`，`src/debug/res/values/strings.xml` → `AGI Debug`。
- 三套语言（en / zh-Hans / zh-Hant）中所有以应用名出现的 `Eta` 文案改为 `AGI`（通知渠道名、无障碍服务名、语音交互服务名、引导页、错误提示等）。
- 资源名含应用标识的同步改名：`chat_eta_working`→`chat_agi_working`、`overlay_result_open_eta`→`overlay_result_open_agi`、`onboarding_action_start_eta`→`onboarding_action_start_agi`、`backup_err_not_eta_backup`→`backup_err_not_agi_backup`、`page_eta_is_executing_032532`、`page_please_grant_eta_root_permissions_in_kernelsu_7b1bc8`、`page_please_grant_eta_root_permissions_in_magisk_298c7d`、`page_root_permission_is_not_obtained_please_authorize_eta_fdb6ab`、`state_deletion_is_not_complete_eta_will_try_to_recover_whe_c4297e`、`ui_eta_system_assistant_003e9b`、`ui_this_will_close_the_current_page_and_clear_eta_brows_1cd331`（代码中的 `R.string.*` 引用同步）。
- `res/xml/eta_file_paths.xml` → `res/xml/agi_file_paths.xml`，`AndroidManifest.xml` 中 `@xml/eta_file_paths` 同步。
- `AndroidManifest.xml`：组件名 `.EtaApp` 等相对名与 `${applicationId}` 授权名随包名自动生效；`META-INF/xposed/java_init.list` → `com.yuyua.agi.ModuleMain`。

**运行时路径与脚本**

- 运行时目录/文件名 `eta` → `agi`：`/data/local/tmp/eta`（终端工作区、daemon、unified 挂载）、`/data/local/tmp/eta_window.xml`、`/opt/eta/{magpie,apk-analysis,android-build}`、`/etc/profile.d/eta-android.sh`、`usr/local/bin/eta-apk`、`usr/local/bin/eta-apt`、`etc/apt/apt.conf.d/99eta-network`、`99eta-rootless`。
- 数据库与存储名：`eta.db` → `agi.db`，`@eta:chunks:v1:` → `@agi:chunks:v1:`，`eta:chunks` → `agi:chunks`，临时文件后缀 `.eta.tmp` → `.agi.tmp`。
- 生成脚本里的 shell 变量 `eta_*` → `agi_*`（`eta_busybox`、`eta_rootfs`、`eta_temporary`、`eta_repo`、`eta_abi_build`、`eta_prefix`、`eta_status`、`eta_command_status`、`eta_alive` 等），`scripts/build-terminal-native.sh` 中的 `ETA_NATIVE_BUILD`/`ETA_NATIVE_SOURCES` → `AGI_NATIVE_BUILD`/`AGI_NATIVE_SOURCES`。
- 原生：`app/src/main/cpp/eta_pty.c` → `agi_pty.c`（源码内 `ETA_PTY_*` 错误码字符串改为 `AGI_PTY_*`）；`jniLibs/arm64-v8a/libeta_pty.so` → `libagi_pty.so`；`ShellProcessSupervisor.PTY_EXECUTABLE` 同步。
- `assets/native-sources/eta-native-build.tgz` → `agi-native-build.tgz`，内容按 `scripts/build-terminal-native.sh` 同一段代码重新生成（内含改名后的 `agi_pty.c` 与脚本），条目顺序与 mtime=0 保持确定性。
- `scripts/update-models-dev-catalog.py`：User-Agent 前缀 `Eta-Catalog-Updater` → `AGI-Catalog-Updater`。
- 文档：`README.md`、`README_EN.md`、`docs/TERMINAL_NATIVE.md`、`docs/WHY_ETA.md`→`docs/WHY_AGI.md`、`docs/WHY_ETA_EN.md`→`docs/WHY_AGI_EN.md` 中的应用名与路径同步。

- 验证：
  - 全文扫描：`io.github.mangi.eta` / `io/github/mangi` 在源码、资源、脚本、构建脚本中 0 命中（仅剩未纳入改动的 `DECOMPOSER_REPORT.md`）；独立词 `Eta`/`ETA`/`eta` 除 `Mangi-11/Eta` 上游链接与 `EtagCache` 外 0 命中。
  - 1307 个受改动文件与 `HEAD` 逐文件比对：行数完全一致，除 `.`（包名层级由 4 段变 3 段）外所有标点字符计数一致，未出现结构性破坏。
  - 1206 个 Kotlin 文件的 `package` 声明与所在目录 100% 匹配；`R.string/id/xml` 引用与资源定义比对无新增悬空（仅 `string.ok`、`id.content`、`color.system_accent1_500` 三处为改名前既有的系统/动态资源引用）。
  - `AndroidManifest.xml`、`proguard-rules.pro`、Xposed `java_init.list` 包名与类名一致。
  - 编译验证（环境补齐后）：`./gradlew :app:assembleDebug` BUILD SUCCESSFUL（30m13s，首次含依赖下载），产出 `app/build/outputs/apk/debug/AGI-v4.0.5-debug.apk`（32 MB），合并后 manifest 的 package 为 `com.yuyua.agi.debug`（debug 后缀），APK 内原生库为 `lib/arm64-v8a/libagi_pty.so`。
  - release 构建：`./gradlew :app:assembleRelease` BUILD SUCCESSFUL（14m9s，51 个任务，含 `minifyReleaseWithR8`、`optimizeReleaseResources`、`packageRelease`），产出 `app/build/outputs/apk/release/AGI-v4.0.5.apk`（9.5 MB），`output-metadata.json` 的 applicationId 为 `com.yuyua.agi`；`apksigner verify` 通过，V2 签名证书 SHA-256 `f6ea0add…083d83fb`（重生成的本地测试 keystore，DN `CN=AGI Release Test, OU=Test, O=AGI`）。单元测试未跑。
- 已知限制：
  - 预编译的 `libagi_pty.so` 内部字符串仍为 `ETA_PTY_*`（无 NDK，未重编）；只有 `agi_pty.c` 源码是新名字，下次执行 `scripts/build-terminal-native.sh` 会一致。Kotlin 侧不解析这些字符串，不影响功能。
  - 对外发送的协议字面值随改名一起变了：`CodexOAuth.ORIGINATOR` 由 `"eta"` 改为 `"agi"`（OAuth `originator` 参数与请求头），`PowerAssistantTarget` 持久化值由 `"eta"` 改为 `"agi"`。前者若被上游服务校验可能影响 Codex 登录，需要时把该常量回退为 `"eta"` 即可；后者是本地设置值，重装后重新选择即可。
  - `Mangi-11/Eta` 上游仓库链接（`AppUpdateChecker` 的 release 检查地址、设置页 GitHub 入口、身份提示里的作者链接、README 徽章）保留原样，因此应用内「检查更新」仍指向上游仓库。
  - `DECOMPOSER_REPORT.md`、`docs/THIRD_PARTY_NOTICES.md`、`assets/licenses/` 未改动（历史分析文档与许可证原文）。
  - 已装旧版（`io.github.mangi.eta`）与新包名互不覆盖，数据不迁移；升级需手动导出/导入备份。
