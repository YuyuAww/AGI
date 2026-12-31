# 项目关系知识图谱

实现依据：`AI Agent 助手知识图谱实施方案` v1.1.0（本地目录 `Documents/AgentGraph`）。

## 范围与入口

- 图谱作为结构化偏好记忆之后的**项目关系查询模块**（`data/graph/GraphService.kt`），不复制偏好，也不存“任务当前已完成”这类易过期状态。
- 节点只有 `Task`、`Role`、`Artifact`；有向关系只有：
  - `NEEDS`：`Task → Task`，来源必须是 `decision`，禁止自环并检查反向可达闭环；
  - `OWNER`：`Task → Role`，来源必须是 `roster`，每任务至多一个开放主责槽位；
  - `USES`：`Task → Artifact`，来源必须是 `manifest`。
- 设置入口：`设置 → 知识图谱`（双栏与窄屏路由均已注册）。图谱关闭后，管理快照查看、移除单条关系、停用/撤回来源、忘记节点、清空项目仍可用。

## 三个独立开关

存放在 `SettingsDataStore`（`GraphSettings`）：

| 开关 | 默认值 | 作用 |
| --- | --- | --- |
| `graphRead` | `true` | 模型 `knowledge_graph_query` 只读工具与 `resolve/diagnose/impact/explain/sources` 查询 |
| `graphWrite` | `false` | 用户确认后的正式写入/替换，以及节点、别名、来源目录编辑 |
| `graphSuggest` | `false` | 模型 `knowledge_graph_propose` 生成待确认候选卡（仍不会直接 commit） |

## 存储与一致性

Room `AgiDatabase` 41 版新增 7 张表（`graph_space`、`graph_node`、`graph_alias`、`graph_source`、`graph_fact`、`graph_receipt`、`graph_proposal`），均带 `owner` 和 `project`：

- `graph_space` 持久保存 `epoch` 与 `rev`。清空/忘记节点/撤回来源提高 `epoch` 并保留屏障行；普通增改只提高 `rev`。进程重启后旧代次任务仍会被拒绝。
- `fact.slot` 在开放行中 `OWNER` 为 `""`、集合关系为 `obj`，关闭后设为 `NULL`，配合普通唯一索引实现与方案表达式索引相同的单值/多值语义，同时兼容 Room schema 校验。
- 外键与类型在服务端双重校验：复合外键绑定端点 `kind`，替换与插入同一事务，失败整体回滚。
- `request_id` 与规范化载荷 SHA-256 摘要写入 `graph_receipt`：同载荷重试返回原回执，不续期；同号不同载荷拒绝。模型拿不到 `owner`、`project` 或 `grants` 参数，工具层直接拒绝这些越界字段。
- 所有查询先按来源期限、`since/until_ts` 半开区间、授权状态过滤再排序和 `LIMIT 13`；影响分析最多 24 条去重路径，超限返回 `TOO_BROAD`。
- 图谱默认不导出到 `AgiBackupDocument`。项目删除与备份覆盖导入在同一数据库事务中调用 `clearProjectForHost` / `clearAllForHost` 清理副本并推进 epoch。

## Agent 与实时进度边界

- 模型工具：`knowledge_graph_query`（只读）与 `knowledge_graph_propose`（只生成 `PENDING_CONFIRMATION` 卡片）。直接 commit、撤回与遗忘不暴露给模型；`knowledge_graph_propose` 加入 `SubagentToolGuard` 主会话专属集合。
- `propose` 校验 `quote` 连续出现在宿主注入的**本轮用户消息**中（不采信工具输出），拒绝常见否定/转述措辞，并再次校验来源类型、端点类型与闭环。确认票据绑定提案时的 `epoch` 和 `rev`，24 小时且不超过来源/关系期限。
- `diagnose` 读取关系快照后结束查询，再调用一次宿主的 `GraphTaskStateProvider.readStates(projectId, taskIds)`。回执只接受 `OPEN/DONE`、60 秒新鲜度与来源引用；超时、取消、缺失或时钟偏差归为 `UNKNOWN`。查询后校验 `epoch/rev` 未变化，否则返回 `STALE`。
- 当前仓库没有通用外部业务任务板接口，默认适配器为 `GraphTaskStateProvider.UNKNOWN`（进度如实报未知）。接入具体任务系统时实现 `GraphTaskStateProvider` 并注入 `GraphService`，不要把任务板回执写回 `fact` 当作长期事实。

## 验证

- 核心事务逻辑通过 `GraphStore.kt` 隔离具体 SQLite 句柄；`GraphServiceTest` 在纯 JVM 上用 `sqlite-jdbc` 加载 `GraphSchemaSql`（与 `MIGRATION_40_41` 同一组 DDL）执行真实外键、唯一槽位、回滚和重开数据库测试。
- 复跑：

```sh
./gradlew :app:testDebugUnitTest --tests "com.yuyua.agi.data.graph.GraphServiceTest"
./gradlew :app:assembleDebug
```

- 全库 Room 升级链路由 `AgiDatabaseMigrationTest`（已补齐 38→39、39→40、40→41）验证；同次升级也修正了 38→39 建表 `memory_receipts.result_id` 与实体列名不一致的问题。
