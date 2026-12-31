package com.yuyua.agi.data.graph

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import com.yuyua.agi.data.datastore.SettingsDataStore
import com.yuyua.agi.data.db.AgiDatabase
import com.yuyua.agi.data.db.GraphProposalEntity
import com.yuyua.agi.data.memory.MemoryService
import com.yuyua.agi.data.model.GraphSettings
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException

/**
 * 项目关系图谱的唯一入口。模型只读固定路径并提交待确认候选；正式写入、替换、来源撤回和遗忘都在
 * Room 事务内完成，并以 (owner, project, epoch, rev) 与回执挡住越权、旧版本和重放。
 */
internal class GraphService(
    private val store: GraphDatabase,
    private val settingsProvider: suspend () -> GraphSettings = { SettingsDataStore.graphSettings() },
    private val taskStateProvider: GraphTaskStateProvider = GraphTaskStateProvider.UNKNOWN,
    private val clock: () -> Long = { System.currentTimeMillis() / 1_000L },
) {
    constructor(
        db: AgiDatabase,
        settingsProvider: suspend () -> GraphSettings = { SettingsDataStore.graphSettings() },
        taskStateProvider: GraphTaskStateProvider = GraphTaskStateProvider.UNKNOWN,
        clock: () -> Long = { System.currentTimeMillis() / 1_000L },
    ) : this(RoomGraphDatabase(db), settingsProvider, taskStateProvider, clock)

    companion object {
        private const val OWNER = MemoryService.OWNER
        private val SAFE_ID = Regex("[A-Za-z0-9._-]{1,80}")
        private val NEGATED_OR_QUOTED_MARKERS = listOf(
            "不用", "不需要", "不再", "取消", "别", "他说", "她说", "假如", "如果", "假设", "据说",
        )

        fun create(
            context: Context,
            taskStateProvider: GraphTaskStateProvider = GraphTaskStateProvider.UNKNOWN,
        ): GraphService = GraphService(
            db = AgiDatabase.get(context.applicationContext),
            taskStateProvider = taskStateProvider,
        )
    }

    private class GraphAbort(
        val code: String,
        override val message: String,
        val candidates: List<GraphCandidateInfo> = emptyList(),
    ) : RuntimeException(message)

    private data class EdgeRead(
        val otherId: String,
        val otherLabel: String,
        val fid: String,
        val sid: String,
        val locator: String,
    )

    private data class PriorFact(
        val fid: String,
        val obj: String,
        val sid: String,
        val untilTs: Long,
    )

    // ── 目录：节点、别名、来源（管理编辑要求 graph_write）────────────────────────

    suspend fun createNode(
        owner: String = OWNER,
        project: String,
        kind: String,
        label: String,
        nodeId: String? = null,
        aliases: List<String> = emptyList(),
    ): GraphResult<GraphNodeView> = guarded {
        requireWrite()
        validateScope(owner, project)
        val cleanLabel = label.trim()
        if (kind !in GraphKinds.all || cleanLabel.isEmpty() || cleanLabel.length !in 1..80) {
            abort("INVALID", "节点类型或名称不合法")
        }
        val id = nodeId ?: "N-" + UUID.randomUUID().toString()
        requireSafeId(id)
        val terms = (listOf(cleanLabel) + aliases).map(::normalizeGraphTerm)
        if (terms.any { it.isEmpty() || it.length > 120 }) abort("INVALID", "别名长度不合法")
        store.inTransaction {
            val sdb = store.writable()
            if (nodeSync(sdb, owner, project, id) != null) abort("CONFLICT", "节点 ID 已存在")
            ensureSpaceSync(sdb, owner, project)
            sdb.execSQL(
                "INSERT INTO graph_node(owner, project, nid, kind, label) VALUES(?,?,?,?,?)",
                arrayOf<Any?>(owner, project, id, kind, cleanLabel),
            )
            terms.distinct().forEach { term ->
                insertAliasIgnore(sdb, owner, project, term, id)
            }
            bumpRevSync(sdb, owner, project)
        }
        GraphNodeView(id, kind, cleanLabel)
    }

    suspend fun addAlias(
        owner: String = OWNER,
        project: String,
        nid: String,
        alias: String,
    ): GraphResult<Boolean> = guarded {
        requireWrite()
        validateScope(owner, project)
        val term = normalizeGraphTerm(alias)
        if (term.isEmpty() || term.length > 120) abort("INVALID", "别名不合法")
        store.inTransaction {
            val sdb = store.writable()
            if (nodeSync(sdb, owner, project, nid) == null) abort("MISS", "节点不存在")
            val exists = queryList(sdb, "SELECT 1 FROM graph_alias WHERE owner=? AND project=? AND term=? AND nid=? LIMIT 1", owner, project, term, nid) { true }.isNotEmpty()
            if (!exists) {
                insertAliasIgnore(sdb, owner, project, term, nid)
                bumpRevSync(sdb, owner, project)
            }
            true
        }
    }

    suspend fun createSource(
        owner: String = OWNER,
        project: String,
        kind: String,
        locator: String,
        expiresAt: Long,
        sid: String? = null,
    ): GraphResult<GraphSourceView> = guarded {
        requireWrite()
        validateScope(owner, project)
        val cleanLocator = locator.trim()
        if (kind !in GraphPredicates.sourceKinds || cleanLocator.isEmpty() || cleanLocator.length > 240) {
            abort("INVALID", "来源类型或定位不合法")
        }
        val now = clock()
        if (expiresAt <= now) abort("INVALID", "来源有效期必须晚于当前时间")
        val id = sid ?: "S-" + UUID.randomUUID().toString()
        requireSafeId(id)
        store.inTransaction {
            val sdb = store.writable()
            if (sourceSync(sdb, owner, project, id) != null) abort("CONFLICT", "来源 ID 已存在")
            ensureSpaceSync(sdb, owner, project)
            sdb.execSQL(
                "INSERT INTO graph_source(owner, project, sid, kind, locator, expires_at, granted) VALUES(?,?,?,?,?,?,1)",
                arrayOf<Any?>(owner, project, id, kind, cleanLocator, expiresAt),
            )
            bumpRevSync(sdb, owner, project)
        }
        GraphSourceView(id, kind, cleanLocator, expiresAt, true)
    }

    // ── 解析与只读查询 ─────────────────────────────────────────────────────────

    suspend fun version(owner: String = OWNER, project: String): GraphVersion {
        validateScopeOrThrow(owner, project)
        return versionSync(store.readable, owner, project)
    }

    suspend fun resolveEntity(
        owner: String = OWNER,
        project: String,
        term: String,
        expectedKind: String? = null,
    ): GraphResult<GraphResolveOutcome> = guarded {
        if (!settingsProvider().graphRead) abort("GRAPH_READ_DISABLED", "知识图谱查询已关闭")
        validateScope(owner, project)
        resolveSync(store.readable, owner, project, term, expectedKind)
    }

    private fun resolveSync(
        sdb: GraphSqlDb,
        owner: String,
        project: String,
        term: String,
        expectedKind: String?,
    ): GraphResolveOutcome {
        if (expectedKind != null && expectedKind !in GraphKinds.all) {
            abort("INVALID", "期望节点类型不合法")
        }
        val kindClause = if (expectedKind != null) " AND n.kind=?" else ""
        val kindArgs = listOfNotNull(expectedKind).toTypedArray()
        val directId = queryList(
            sdb,
            "SELECT n.nid, n.kind, n.label FROM graph_node n WHERE n.owner=? AND n.project=? AND n.nid=?$kindClause LIMIT 2",
            owner, project, term.trim(), *kindArgs,
        ) { row -> GraphNodeView(row.string(0), row.string(1), row.string(2)) }
        if (directId.size == 1) return GraphResolveOutcome("FOUND", node = directId.first())

        val normalized = normalizeGraphTerm(term)
        if (normalized.isEmpty()) return GraphResolveOutcome("MISS")
        val rows = queryList(
            sdb,
            "SELECT n.nid, n.kind, n.label FROM graph_alias a JOIN graph_node n ON n.owner=a.owner AND n.project=a.project AND n.nid=a.nid WHERE a.owner=? AND a.project=? AND a.term=?$kindClause ORDER BY n.nid LIMIT 11",
            owner, project, normalized, *kindArgs,
        ) { row -> GraphNodeView(row.string(0), row.string(1), row.string(2)) }.distinctBy { it.id }
        return when {
            rows.isEmpty() -> GraphResolveOutcome("MISS")
            rows.size == 1 -> GraphResolveOutcome("FOUND", node = rows.first())
            else -> GraphResolveOutcome("AMBIGUOUS", candidates = rows.take(10))
        }
    }

    suspend fun diagnose(
        owner: String = OWNER,
        project: String,
        taskId: String,
        grants: Set<String>? = null,
        now: Long = clock(),
        maxStateAgeSeconds: Long = GraphServiceLimits.MAX_STATE_AGE_SECONDS,
    ): GraphResult<GraphDiagnosis> = guarded {
        if (!settingsProvider().graphRead) abort("GRAPH_READ_DISABLED", "知识图谱查询已关闭")
        validateScope(owner, project)
        validateGrants(grants)
        val readable = store.readable
        val subject = nodeSync(readable, owner, project, taskId)
        if (subject == null || subject.kind != GraphKinds.TASK) abort("MISS", "任务不在当前项目中")

        val snapshot = versionSync(readable, owner, project)
        val needs = readEdges(readable, owner, project, taskId, GraphPredicates.NEEDS, now, grants, reverse = false)
        if (needs.isEmpty()) return@guarded GraphDiagnosis("MISS", taskId, subject.label, emptyList())

        // 不在 SQLite 事务或网络等待期间持锁；回执只接受本次请求的 taskId 且必须新鲜。
        val live = runCatching { taskStateProvider.readStates(project, needs.map { it.otherId }) }
            .getOrElse { emptyMap() }
        val deps = needs.map { edge ->
            val receipt = live[edge.otherId]
            val verifiedState = when {
                receipt == null -> "UNKNOWN"
                receipt.state !in setOf("OPEN", "DONE") -> "UNKNOWN"
                receipt.sourceRef.isBlank() -> "UNKNOWN"
                receipt.observedAt < now - maxStateAgeSeconds -> "UNKNOWN"
                receipt.observedAt > now + GraphServiceLimits.MAX_CLOCK_SKEW_SECONDS -> "UNKNOWN"
                else -> receipt.state
            }
            val ownerRef = if (verifiedState == "OPEN") {
                readEdges(readable, owner, project, edge.otherId, GraphPredicates.OWNER, now, grants, reverse = false)
                    .firstOrNull()
                    ?.let { GraphOwnerEvidence(it.otherId, it.otherLabel, it.fid, it.sid, it.locator) }
            } else {
                null
            }
            GraphDependencyStatus(
                taskId = edge.otherId,
                taskLabel = edge.otherLabel,
                state = verifiedState,
                needFactId = edge.fid,
                needSourceId = edge.sid,
                needLocator = edge.locator,
                owner = ownerRef,
                stateObservedAt = receipt?.takeIf { verifiedState != "UNKNOWN" }?.observedAt,
                stateSourceRef = receipt?.takeIf { verifiedState != "UNKNOWN" }?.sourceRef,
            )
        }
        if (versionSync(store.readable, owner, project) != snapshot) {
            abort("STALE", "查询期间图谱关系或来源权限已变化，请重查")
        }
        val status = when {
            deps.any { it.state == "OPEN" } -> "BLOCKED"
            deps.any { it.state == "UNKNOWN" } -> "UNKNOWN"
            else -> "NO_KNOWN_BLOCKER"
        }
        GraphDiagnosis(status, taskId, subject.label, deps)
    }

    suspend fun impact(
        owner: String = OWNER,
        project: String,
        artifactId: String,
        grants: Set<String>? = null,
        now: Long = clock(),
    ): GraphResult<List<GraphImpactPath>> = guarded {
        if (!settingsProvider().graphRead) abort("GRAPH_READ_DISABLED", "知识图谱查询已关闭")
        validateScope(owner, project)
        validateGrants(grants)
        val readable = store.readable
        val artifact = nodeSync(readable, owner, project, artifactId)
        if (artifact == null || artifact.kind != GraphKinds.ARTIFACT) abort("MISS", "资料不在当前项目中")

        val byTarget = LinkedHashMap<Pair<String, String?>, GraphImpactPath>()
        val directUses = readEdges(readable, owner, project, artifactId, GraphPredicates.USES, now, grants, reverse = true)
        for (use in directUses) {
            putImpactPath(
                byTarget,
                GraphImpactPath(use.otherId, use.otherLabel, null, null, listOf(use.fid), listOf(use.sid)),
            )
            val consumers = readEdges(readable, owner, project, use.otherId, GraphPredicates.NEEDS, now, grants, reverse = true)
            for (need in consumers) {
                putImpactPath(
                    byTarget,
                    GraphImpactPath(
                        use.otherId, use.otherLabel, need.otherId, need.otherLabel,
                        listOf(use.fid, need.fid), listOf(use.sid, need.sid),
                    ),
                )
            }
        }
        if (byTarget.size > GraphServiceLimits.MAX_IMPACT_PATHS) abort("TOO_BROAD", "影响路径超过 24 条，请缩小资料范围")
        byTarget.values.sortedWith(compareBy({ it.consumerTaskId }, { it.downstreamTaskId.orEmpty() }))
    }

    private fun putImpactPath(
        target: LinkedHashMap<Pair<String, String?>, GraphImpactPath>,
        candidate: GraphImpactPath,
    ) {
        val key = candidate.consumerTaskId to candidate.downstreamTaskId
        val old = target[key]
        if (old == null || candidate.factIds < old.factIds) target[key] = candidate
    }

    private fun List<String>.lexicographicallyLessThan(other: List<String>): Boolean {
        for (index in 0 until minOf(size, other.size)) {
            val cmp = this[index].compareTo(other[index])
            if (cmp != 0) return cmp < 0
        }
        return size < other.size
    }

    private operator fun List<String>.compareTo(other: List<String>): Int {
        for (index in 0 until minOf(size, other.size)) {
            val cmp = this[index].compareTo(other[index])
            if (cmp != 0) return cmp
        }
        return size.compareTo(other.size)
    }

    suspend fun listGrantedSources(
        owner: String = OWNER,
        project: String,
        now: Long = clock(),
    ): GraphResult<List<GraphSourceView>> = guarded {
        if (!settingsProvider().graphRead) abort("GRAPH_READ_DISABLED", "知识图谱查询已关闭")
        validateScope(owner, project)
        queryList(
            store.readable,
            "SELECT sid, kind, locator, expires_at, granted FROM graph_source WHERE owner=? AND project=? AND granted=1 AND expires_at>? ORDER BY kind, locator, sid LIMIT 50",
            owner, project, now,
        ) { row -> GraphSourceView(row.string(0), row.string(1), row.string(2), row.long(3), true) }
    }

    suspend fun explain(
        owner: String = OWNER,
        project: String,
        refId: String,
        grants: Set<String>? = null,
        now: Long = clock(),
    ): GraphResult<GraphEvidenceCard> = guarded {
        if (!settingsProvider().graphRead) abort("GRAPH_READ_DISABLED", "知识图谱查询已关闭")
        validateScope(owner, project)
        validateGrants(grants)
        if (grants != null && grants.isEmpty()) abort("DENIED", "当前不可查看该依据")
        val grantClause = if (grants != null) " AND f.sid IN (${marks(grants.size)})" else ""
        val grantArgs = grants.orEmpty().sorted().toTypedArray()
        val sdb = store.readable
        val factRows = queryList(
            sdb,
            """
            SELECT f.fid, sn.label, f.pred, on_.label, f.sid, s.kind, s.locator, s.expires_at
            FROM graph_fact f
            JOIN graph_source s ON s.owner=f.owner AND s.project=f.project AND s.sid=f.sid
            JOIN graph_node sn ON sn.owner=f.owner AND sn.project=f.project AND sn.nid=f.sub
            JOIN graph_node on_ ON on_.owner=f.owner AND on_.project=f.project AND on_.nid=f.obj
            WHERE f.owner=? AND f.project=? AND f.fid=? AND f.closed IS NULL
              AND f.since<=? AND ?<f.until_ts AND ?<s.expires_at AND s.granted=1$grantClause
            LIMIT 2
            """.trimIndent(),
            *arrayOf<Any?>(owner, project, refId, now, now, now, *grantArgs),
        ) { row ->
            GraphEvidenceCard(
                refType = "fact",
                id = row.string(0),
                summary = "${row.string(1)} · ${row.string(2)} · ${row.string(3)}",
                sourceId = row.string(4),
                sourceKind = row.string(5),
                locator = row.string(6),
                expiresAt = row.long(7),
            )
        }
        if (factRows.isNotEmpty()) return@guarded factRows.first()

        val sourceGrantClause = if (grants != null) " AND sid IN (${marks(grants.size)})" else ""
        val sourceRows = queryList(
            sdb,
            "SELECT sid, kind, locator, expires_at FROM graph_source WHERE owner=? AND project=? AND sid=? AND granted=1$sourceGrantClause LIMIT 2",
            *arrayOf<Any?>(owner, project, refId, *grantArgs),
        ) { row ->
            GraphEvidenceCard("source", row.string(0), "已授权来源", row.string(0), row.string(1), row.string(2), row.long(3))
        }
        sourceRows.firstOrNull() ?: abort("DENIED", "当前不可查看该依据")
    }

    // ── 事务提交与替换 ─────────────────────────────────────────────────────────

    suspend fun commitFact(
        owner: String = OWNER,
        project: String,
        input: GraphCommitInput,
        now: Long = clock(),
    ): GraphResult<GraphWriteOutcome> = guarded {
        requireWrite()
        validateScope(owner, project)
        store.inTransaction { commitLocked(store.writable(), owner, project, input, now) }
    }

    private fun commitLocked(
        sdb: GraphSqlDb,
        owner: String,
        project: String,
        input: GraphCommitInput,
        now: Long,
    ): GraphWriteOutcome {
        if (!SAFE_ID.matches(input.requestId)) abort("INVALID", "request_id 格式不合法")
        validateGrants(input.grants)
        if (input.grants != null && input.sourceId !in input.grants) abort("DENIED", "来源未获授权")
        val rule = GraphPredicates.rules[input.predicate] ?: abort("INVALID", "关系不在注册表中")
        ensureSpaceSync(sdb, owner, project)
        val current = versionSync(sdb, owner, project)
        if (input.expected.epoch != current.epoch) abort("STALE", "图谱代数已变化")
        val source = sourceSync(sdb, owner, project, input.sourceId) ?: abort("INVALID", "来源不存在")
        val until = input.untilAt ?: minOf(now + GraphServiceLimits.DEFAULT_FACT_TTL_SECONDS, source.expiresAt)
        val digest = factDigest(input.copy(untilAt = until))

        val receipt = queryList(
            sdb,
            "SELECT fid, digest FROM graph_receipt WHERE owner=? AND project=? AND rid=? LIMIT 2",
            owner, project, input.requestId,
        ) { row -> row.string(0) to row.string(1) }.firstOrNull()
        if (receipt != null) {
            if (receipt.second != digest) abort("REUSED_ID", "同一 request_id 对应了不同载荷")
            return GraphWriteOutcome(receipt.first, unchanged = true, version = current)
        }
        if (input.expected.rev != current.rev) abort("STALE", "图谱版本已变化，请重新预览")

        if (!source.granted) abort("DENIED", "来源未获授权")
        if (source.kind != rule.sourceKind) abort("INVALID", "来源类型与该关系不匹配")
        if (until <= now || until > source.expiresAt || until - now > GraphServiceLimits.MAX_FACT_TTL_SECONDS) {
            abort("INVALID", "关系有效期必须在未来、不超过来源期限且不超过 30 天复核期")
        }
        val subNode = nodeSync(sdb, owner, project, input.subjectId) ?: abort("INVALID", "主语节点不存在")
        val objNode = nodeSync(sdb, owner, project, input.objectId) ?: abort("INVALID", "宾语节点不存在")
        if (subNode.kind != rule.subjectKind || objNode.kind != rule.objectKind) {
            abort("INVALID", "关系端点类型不匹配")
        }
        if (input.subjectId == input.objectId) abort("INVALID", "关系不允许自环")

        if (input.predicate == GraphPredicates.NEEDS) {
            val cycle = findNeedCycleSync(sdb, owner, project, input.subjectId, input.objectId)
            if (cycle.isNotEmpty()) abort("CYCLE", "依赖会形成闭环：" + cycle.joinToString(" → "))
        }

        val slot = graphSlot(input.predicate, input.objectId)
        val prior = queryList(
            sdb,
            "SELECT fid, obj, sid, until_ts FROM graph_fact WHERE owner=? AND project=? AND sub=? AND pred=? AND slot=? AND closed IS NULL LIMIT 2",
            owner, project, input.subjectId, input.predicate, slot,
        ) { row -> PriorFact(row.string(0), row.string(1), row.string(2), row.long(3)) }.firstOrNull()

        if (prior != null) {
            val priorGranted = sourceSync(sdb, owner, project, prior.sid)?.granted == true &&
                (input.grants == null || prior.sid in input.grants)
            if (!priorGranted) abort("DENIED", "原关系证据当前不可见")
            if (prior.obj == input.objectId && prior.sid == input.sourceId && prior.untilTs > now) {
                sdb.execSQL(
                    "INSERT INTO graph_receipt(owner, project, rid, digest, fid, created_at) VALUES(?,?,?,?,?,?)",
                    arrayOf<Any?>(owner, project, input.requestId, digest, prior.fid, now),
                )
                return GraphWriteOutcome(prior.fid, unchanged = true, version = current)
            }
            if (!input.replace) abort("CONFLICT", "该关系位置已有不同值，需明确确认替换")
            sdb.execSQL(
                "UPDATE graph_fact SET closed=?, slot=NULL WHERE owner=? AND project=? AND fid=?",
                arrayOf<Any?>(now, owner, project, prior.fid),
            )
        }

        val fid = "F" + input.requestId
        sdb.execSQL(
            "INSERT INTO graph_fact(owner, project, fid, sub, sk, pred, obj, ok, sid, since, until_ts, closed, slot) VALUES(?,?,?,?,?,?,?,?,?,?,?,NULL,?)",
            arrayOf<Any?>(owner, project, fid, input.subjectId, GraphKinds.TASK, input.predicate, input.objectId, objNode.kind, input.sourceId, now, until, slot),
        )
        pruneClosedSync(sdb, owner, project, now)
        bumpRevSync(sdb, owner, project)
        sdb.execSQL(
            "INSERT INTO graph_receipt(owner, project, rid, digest, fid, created_at) VALUES(?,?,?,?,?,?)",
            arrayOf<Any?>(owner, project, input.requestId, digest, fid, now),
        )
        return GraphWriteOutcome(fid, unchanged = false, version = current.copy(rev = current.rev + 1L))
    }

    private fun findNeedCycleSync(
        sdb: GraphSqlDb,
        owner: String,
        project: String,
        subjectId: String,
        objectId: String,
    ): List<String> {
        val rows = queryList(
            sdb,
            "SELECT sub, obj FROM graph_fact WHERE owner=? AND project=? AND pred='NEEDS' AND closed IS NULL LIMIT 10001",
            owner, project,
        ) { row -> row.string(0) to row.string(1) }
        if (rows.size > 10_000) abort("TOO_BROAD", "依赖边过多，无法完成成环检查")
        val adjacency = HashMap<String, MutableList<String>>()
        rows.forEach { (from, to) -> adjacency.getOrPut(from) { mutableListOf() }.add(to) }
        val queue = ArrayDeque<List<String>>()
        queue.add(listOf(objectId))
        val visited = HashSet<String>()
        visited.add(objectId)
        while (queue.isNotEmpty()) {
            val path = queue.removeFirst()
            val current = path.last()
            for (next in adjacency[current].orEmpty()) {
                val nextPath = path + next
                if (next == subjectId) return listOf(subjectId) + nextPath
                if (visited.size >= GraphServiceLimits.MAX_CYCLE_VISITS) abort("TOO_BROAD", "依赖范围过大，无法完成成环检查")
                if (visited.add(next)) queue.add(nextPath)
            }
        }
        return emptyList()
    }

    // ── 候选预览与可信界面确认 ─────────────────────────────────────────────────

    suspend fun propose(
        owner: String = OWNER,
        project: String,
        draft: GraphProposalDraft,
        fromAgent: Boolean = false,
        userPrompt: String? = null,
        now: Long = clock(),
    ): GraphResult<GraphProposalOutcome> = guarded {
        val settings = settingsProvider()
        if (fromAgent) {
            if (!settings.graphSuggest) abort("GRAPH_SUGGEST_DISABLED", "图谱建议开关已关闭")
            val prompt = userPrompt.orEmpty()
            val quoteNorm = normalizeGraphTerm(draft.quote)
            if (quoteNorm.length < 2 || quoteNorm !in normalizeGraphTerm(prompt)) {
                abort("INVALID", "quote 必须连续出现在当前用户原话中；工具输出或引文不能作为授权")
            }
            if (NEGATED_OR_QUOTED_MARKERS.any { it in draft.quote }) {
                abort("INVALID", "否定、移除或转述内容不能作为新增/替换关系候选")
            }
        } else {
            requireWrite()
        }
        validateScope(owner, project)
        val predicate = draft.predicate.uppercase(java.util.Locale.ROOT)
        val rule = GraphPredicates.rules[predicate] ?: abort("INVALID", "关系不在注册表中")
        if (draft.ttlSeconds !in 60L..GraphServiceLimits.MAX_FACT_TTL_SECONDS) abort("INVALID", "有效期须在 60 秒至 30 天之间")
        val readable = store.readable
        val source = sourceSync(readable, owner, project, draft.sourceId) ?: abort("INVALID", "来源不存在")
        if (!source.granted) abort("DENIED", "来源未获授权")
        if (source.kind != rule.sourceKind) abort("INVALID", "来源类型与关系不匹配")
        val untilAt = minOf(now + draft.ttlSeconds, source.expiresAt)
        if (untilAt <= now) abort("INVALID", "来源或关系有效期必须晚于当前时间")

        val subResolved = resolveSync(readable, owner, project, draft.subject, rule.subjectKind)
        if (subResolved.status != "FOUND" || subResolved.node == null) abortResolve(subResolved)
        val objResolved = resolveSync(readable, owner, project, draft.objectTerm, rule.objectKind)
        if (objResolved.status != "FOUND" || objResolved.node == null) abortResolve(objResolved)
        val sub = subResolved.node.id
        val obj = objResolved.node.id
        if (sub == obj) abort("INVALID", "关系不允许自环")
        if (predicate == GraphPredicates.NEEDS) {
            val cycle = findNeedCycleSync(readable, owner, project, sub, obj)
            if (cycle.isNotEmpty()) abort("CYCLE", "依赖会形成闭环：" + cycle.joinToString(" → "))
        }

        val version = versionSync(readable, owner, project)
        val proposalId = "P-" + UUID.randomUUID().toString()
        val rid = "R-" + UUID.randomUUID().toString()
        val expiresAt = minOf(now + GraphServiceLimits.PROPOSAL_TTL_SECONDS, source.expiresAt, untilAt)
        val proposalInput = GraphCommitInput(
            expected = version, requestId = rid, subjectId = sub, predicate = predicate,
            objectId = obj, sourceId = source.id, replace = draft.replaceExisting, untilAt = untilAt,
        )
        store.inTransaction {
            ensureSpaceSync(store.writable(), owner, project)
            store.writable().execSQL(
                """
                INSERT INTO graph_proposal(
                  owner, project, proposal_id, digest, rid, sub, pred, obj, sid, until_ts,
                  replace_existing, expected_epoch, expected_rev, created_at, expires_at, status, committed_fid
                ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?, 'PENDING', NULL)
                """.trimIndent(),
                arrayOf<Any?>(
                    owner, project, proposalId, factDigest(proposalInput), rid, sub, predicate, obj,
                    source.id, untilAt, if (draft.replaceExisting) 1 else 0, version.epoch, version.rev,
                    now, expiresAt,
                ),
            )
        }
        GraphProposalOutcome(
            proposalId = proposalId,
            subjectLabel = subResolved.node.label,
            predicate = predicate,
            objectLabel = objResolved.node.label,
            sourceLocator = source.locator,
            untilAt = untilAt,
            replaceExisting = draft.replaceExisting,
            version = version,
        )
    }

    suspend fun confirmProposal(
        owner: String = OWNER,
        project: String,
        proposalId: String,
        expectedVersion: GraphVersion? = null,
        now: Long = clock(),
    ): GraphResult<GraphWriteOutcome> = guarded {
        requireWrite()
        validateScope(owner, project)
        store.inTransaction {
            val sdb = store.writable()
            val currentBefore = versionSync(sdb, owner, project)
            if (expectedVersion != null && expectedVersion != currentBefore) abort("STALE", "图谱版本已变化，请刷新后再确认")
            val row = queryList(
                sdb,
                "SELECT digest, rid, sub, pred, obj, sid, until_ts, replace_existing, expected_epoch, expected_rev, expires_at, status, committed_fid FROM graph_proposal WHERE owner=? AND project=? AND proposal_id=? LIMIT 2",
                owner, project, proposalId,
            ) { cursor ->
                ProposalRow(
                    digest = cursor.string(0), rid = cursor.string(1), sub = cursor.string(2), pred = cursor.string(3),
                    obj = cursor.string(4), sid = cursor.string(5), untilAt = cursor.long(6),
                    replace = cursor.long(7) == 1L, epoch = cursor.long(8), rev = cursor.long(9),
                    expiresAt = cursor.long(10), status = cursor.string(11),
                    committedFid = if (cursor.isNull(12)) null else cursor.string(12),
                )
            }.firstOrNull() ?: abort("MISS", "候选不存在")
            if (row.status == GraphProposalEntity.STATUS_COMMITTED && row.committedFid != null) {
                return@inTransaction GraphWriteOutcome(row.committedFid, unchanged = true, version = currentBefore)
            }
            if (row.status != GraphProposalEntity.STATUS_PENDING) abort("CONFLICT", "候选已处理")
            if (row.expiresAt <= now) abort("STALE", "确认票据已过期，请重新生成预览")

            val input = GraphCommitInput(
                expected = GraphVersion(row.epoch, row.rev), requestId = row.rid,
                subjectId = row.sub, predicate = row.pred, objectId = row.obj, sourceId = row.sid,
                replace = row.replace, untilAt = row.untilAt,
            )
            if (factDigest(input) != row.digest) abort("INVALID", "候选票据摘要不一致")
            val outcome = commitLocked(sdb, owner, project, input, now)
            sdb.execSQL(
                "UPDATE graph_proposal SET status=?, committed_fid=? WHERE owner=? AND project=? AND proposal_id=?",
                arrayOf<Any?>(GraphProposalEntity.STATUS_COMMITTED, outcome.fid, owner, project, proposalId),
            )
            outcome
        }
    }

    private data class ProposalRow(
        val digest: String,
        val rid: String,
        val sub: String,
        val pred: String,
        val obj: String,
        val sid: String,
        val untilAt: Long,
        val replace: Boolean,
        val epoch: Long,
        val rev: Long,
        val expiresAt: Long,
        val status: String,
        val committedFid: String?,
    )

    suspend fun cancelProposal(
        owner: String = OWNER,
        project: String,
        proposalId: String,
    ): GraphResult<Boolean> = guarded {
        validateScope(owner, project)
        store.inTransaction {
            val changed = execUpdate(
                store.writable(),
                "UPDATE graph_proposal SET status=? WHERE owner=? AND project=? AND proposal_id=? AND status=?",
                arrayOf<Any?>(GraphProposalEntity.STATUS_CANCELLED, owner, project, proposalId, GraphProposalEntity.STATUS_PENDING),
            )
            changed > 0
        }
    }

    // ── 管理与遗忘（不依赖 graph_read / graph_write，永不因关闭图谱而隐藏）──────────

    suspend fun managementSnapshot(
        owner: String = OWNER,
        project: String,
    ): GraphResult<GraphSnapshot> = guarded {
        validateScope(owner, project)
        store.inTransaction {
            val sdb = store.readable
            val version = versionSync(sdb, owner, project)
            val limit = 500
            val nodes = queryList(
                sdb,
                "SELECT nid, kind, label FROM graph_node WHERE owner=? AND project=? ORDER BY kind, label, nid LIMIT ${limit + 1}",
                owner, project,
            ) { row -> GraphNodeView(row.string(0), row.string(1), row.string(2)) }
            val sources = queryList(
                sdb,
                "SELECT sid, kind, locator, expires_at, granted FROM graph_source WHERE owner=? AND project=? ORDER BY kind, locator, sid LIMIT ${limit + 1}",
                owner, project,
            ) { row -> GraphSourceView(row.string(0), row.string(1), row.string(2), row.long(3), row.long(4) == 1L) }
            val facts = queryList(
                sdb,
                """
                SELECT f.fid, f.sub, sn.label, f.pred, f.obj, on_.label, f.sid, s.kind, s.locator, f.since, f.until_ts, s.expires_at, s.granted
                FROM graph_fact f
                JOIN graph_source s ON s.owner=f.owner AND s.project=f.project AND s.sid=f.sid
                JOIN graph_node sn ON sn.owner=f.owner AND sn.project=f.project AND sn.nid=f.sub
                JOIN graph_node on_ ON on_.owner=f.owner AND on_.project=f.project AND on_.nid=f.obj
                WHERE f.owner=? AND f.project=? AND f.closed IS NULL
                ORDER BY f.pred, sn.label, on_.label, f.fid LIMIT ${limit + 1}
                """.trimIndent(),
                owner, project,
            ) { row ->
                GraphFactView(
                    id = row.string(0), subjectId = row.string(1), subjectLabel = row.string(2),
                    predicate = row.string(3), objectId = row.string(4), objectLabel = row.string(5),
                    sourceId = row.string(6), sourceKind = row.string(7), locator = row.string(8),
                    since = row.long(9), untilAt = row.long(10), sourceExpiresAt = row.long(11),
                    granted = row.long(12) == 1L,
                )
            }
            val proposals = queryList(
                sdb,
                """
                SELECT p.proposal_id, p.sub, sn.label, p.pred, p.obj, on_.label, p.sid, s.locator,
                       p.until_ts, p.replace_existing, p.expected_epoch, p.expected_rev, p.expires_at, p.status
                FROM graph_proposal p
                JOIN graph_source s ON s.owner=p.owner AND s.project=p.project AND s.sid=p.sid
                JOIN graph_node sn ON sn.owner=p.owner AND sn.project=p.project AND sn.nid=p.sub
                JOIN graph_node on_ ON on_.owner=p.owner AND on_.project=p.project AND on_.nid=p.obj
                WHERE p.owner=? AND p.project=? AND p.status='PENDING'
                ORDER BY p.created_at DESC LIMIT 101
                """.trimIndent(),
                owner, project,
            ) { row ->
                GraphProposalView(
                    id = row.string(0), subjectId = row.string(1), subjectLabel = row.string(2),
                    predicate = row.string(3), objectId = row.string(4), objectLabel = row.string(5),
                    sourceId = row.string(6), locator = row.string(7), untilAt = row.long(8),
                    replaceExisting = row.long(9) == 1L, expectedEpoch = row.long(10), expectedRev = row.long(11),
                    expiresAt = row.long(12), status = row.string(13),
                )
            }
            val truncated = nodes.size > limit || sources.size > limit || facts.size > limit || proposals.size > 100
            GraphSnapshot(
                version = version,
                nodes = nodes.take(limit),
                sources = sources.take(limit),
                facts = facts.take(limit),
                proposals = proposals.take(100),
                truncated = truncated,
            )
        }
    }

    suspend fun closeFact(
        owner: String = OWNER,
        project: String,
        fid: String,
        expectedVersion: GraphVersion? = null,
    ): GraphResult<GraphVersion> = guarded {
        validateScope(owner, project)
        store.inTransaction {
            val sdb = store.writable()
            val current = versionSync(sdb, owner, project)
            if (expectedVersion != null && expectedVersion != current) abort("STALE", "图谱版本已变化，请刷新")
            val changed = execUpdate(
                sdb,
                "UPDATE graph_fact SET closed=?, slot=NULL WHERE owner=? AND project=? AND fid=? AND closed IS NULL",
                arrayOf<Any?>(clock(), owner, project, fid),
            )
            if (changed > 0) bumpRevSync(sdb, owner, project)
            versionSync(sdb, owner, project)
        }
    }

    suspend fun setSourceGranted(
        owner: String = OWNER,
        project: String,
        sid: String,
        granted: Boolean,
    ): GraphResult<Boolean> = guarded {
        if (granted) requireWrite()
        validateScope(owner, project)
        store.inTransaction {
            val sdb = store.writable()
            val source = sourceSync(sdb, owner, project, sid) ?: abort("MISS", "来源不存在")
            if (source.granted != granted) {
                execUpdate(
                    sdb,
                    "UPDATE graph_source SET granted=? WHERE owner=? AND project=? AND sid=?",
                    arrayOf<Any?>(if (granted) 1 else 0, owner, project, sid),
                )
                bumpRevSync(sdb, owner, project)
            }
            true
        }
    }

    suspend fun forgetSource(
        owner: String = OWNER,
        project: String,
        sid: String,
        expectedVersion: GraphVersion? = null,
    ): GraphResult<GraphVersion> = guarded {
        validateScope(owner, project)
        store.inTransaction {
            val sdb = store.writable()
            val current = versionSync(sdb, owner, project)
            if (expectedVersion != null && expectedVersion != current) abort("STALE", "图谱版本已变化，请刷新")
            sdb.execSQL("DELETE FROM graph_source WHERE owner=? AND project=? AND sid=?", arrayOf<Any?>(owner, project, sid))
            // 撤回来源后禁止用旧回执/旧作业重放；关闭的旧版本也不会自动恢复。
            sdb.execSQL("DELETE FROM graph_receipt WHERE owner=? AND project=?", arrayOf<Any?>(owner, project))
            sdb.execSQL("DELETE FROM graph_proposal WHERE owner=? AND project=? AND sid=?", arrayOf<Any?>(owner, project, sid))
            bumpEpochAndRevSync(sdb, owner, project)
            versionSync(sdb, owner, project)
        }
    }

    suspend fun forgetNode(
        owner: String = OWNER,
        project: String,
        nid: String,
        expectedVersion: GraphVersion? = null,
    ): GraphResult<GraphVersion> = guarded {
        validateScope(owner, project)
        store.inTransaction {
            val sdb = store.writable()
            val current = versionSync(sdb, owner, project)
            if (expectedVersion != null && expectedVersion != current) abort("STALE", "图谱版本已变化，请刷新")
            sdb.execSQL("DELETE FROM graph_node WHERE owner=? AND project=? AND nid=?", arrayOf<Any?>(owner, project, nid))
            sdb.execSQL("DELETE FROM graph_proposal WHERE owner=? AND project=? AND (sub=? OR obj=?)", arrayOf<Any?>(owner, project, nid, nid))
            sdb.execSQL("DELETE FROM graph_receipt WHERE owner=? AND project=?", arrayOf<Any?>(owner, project))
            bumpEpochAndRevSync(sdb, owner, project)
            versionSync(sdb, owner, project)
        }
    }

    suspend fun clearProject(
        owner: String = OWNER,
        project: String,
        expectedVersion: GraphVersion? = null,
    ): GraphResult<GraphVersion> = guarded {
        validateScope(owner, project)
        store.inTransaction { clearProjectLocked(store.writable(), owner, project, expectedVersion) }
    }

    /** 项目本身被删除或备份覆盖时由宿主在同一事务调用；保留带新代数的屏障行。 */
    suspend fun clearProjectForHost(
        owner: String = OWNER,
        project: String,
    ) {
        store.inTransaction { clearProjectLocked(store.writable(), owner, project, null) }
    }

    /** 备份覆盖导入时清理所有 owner 的图谱副本；默认不把图谱导出到备份文件。 */
    suspend fun clearAllForHost() {
        store.inTransaction {
            val sdb = store.writable()
            val scopes = queryList(sdb, "SELECT owner, project FROM graph_space", ) { row -> row.string(0) to row.string(1) }
            scopes.forEach { (owner, project) -> clearProjectLocked(sdb, owner, project, null) }
        }
    }

    private fun clearProjectLocked(
        sdb: GraphSqlDb,
        owner: String,
        project: String,
        expectedVersion: GraphVersion?,
    ): GraphVersion {
        ensureSpaceSync(sdb, owner, project)
        val current = versionSync(sdb, owner, project)
        if (expectedVersion != null && expectedVersion != current) abort("STALE", "图谱版本已变化，未清空")
        bumpEpochAndRevSync(sdb, owner, project)
        sdb.execSQL("DELETE FROM graph_proposal WHERE owner=? AND project=?", arrayOf<Any?>(owner, project))
        sdb.execSQL("DELETE FROM graph_receipt WHERE owner=? AND project=?", arrayOf<Any?>(owner, project))
        sdb.execSQL("DELETE FROM graph_fact WHERE owner=? AND project=?", arrayOf<Any?>(owner, project))
        sdb.execSQL("DELETE FROM graph_alias WHERE owner=? AND project=?", arrayOf<Any?>(owner, project))
        sdb.execSQL("DELETE FROM graph_node WHERE owner=? AND project=?", arrayOf<Any?>(owner, project))
        sdb.execSQL("DELETE FROM graph_source WHERE owner=? AND project=?", arrayOf<Any?>(owner, project))
        return versionSync(sdb, owner, project)
    }

    // ── 内部 SQL 助手 ──────────────────────────────────────────────────────────

    private data class SourceRow(val id: String, val kind: String, val locator: String, val expiresAt: Long, val granted: Boolean)

    private fun nodeSync(sdb: GraphSqlDb, owner: String, project: String, nid: String): GraphNodeView? =
        queryList(sdb, "SELECT nid, kind, label FROM graph_node WHERE owner=? AND project=? AND nid=? LIMIT 2", owner, project, nid) {
            GraphNodeView(it.string(0), it.string(1), it.string(2))
        }.firstOrNull()

    private fun sourceSync(sdb: GraphSqlDb, owner: String, project: String, sid: String): SourceRow? =
        queryList(sdb, "SELECT sid, kind, locator, expires_at, granted FROM graph_source WHERE owner=? AND project=? AND sid=? LIMIT 2", owner, project, sid) {
            SourceRow(it.string(0), it.string(1), it.string(2), it.long(3), it.long(4) == 1L)
        }.firstOrNull()

    private fun versionSync(sdb: GraphSqlDb, owner: String, project: String): GraphVersion =
        queryList(sdb, "SELECT epoch, rev FROM graph_space WHERE owner=? AND project=? LIMIT 2", owner, project) {
            GraphVersion(it.long(0), it.long(1))
        }.firstOrNull() ?: GraphVersion()

    private fun ensureSpaceSync(sdb: GraphSqlDb, owner: String, project: String) {
        sdb.execSQL("INSERT OR IGNORE INTO graph_space(owner, project, epoch, rev) VALUES(?,?,0,0)", arrayOf<Any?>(owner, project))
    }

    private fun insertAliasIgnore(sdb: GraphSqlDb, owner: String, project: String, term: String, nid: String) {
        sdb.execSQL("INSERT OR IGNORE INTO graph_alias(owner, project, term, nid) VALUES(?,?,?,?)", arrayOf<Any?>(owner, project, term, nid))
    }

    private fun bumpRevSync(sdb: GraphSqlDb, owner: String, project: String) {
        execUpdate(sdb, "UPDATE graph_space SET rev=rev+1 WHERE owner=? AND project=?", arrayOf<Any?>(owner, project))
    }

    private fun bumpEpochAndRevSync(sdb: GraphSqlDb, owner: String, project: String) {
        execUpdate(sdb, "UPDATE graph_space SET epoch=epoch+1, rev=rev+1 WHERE owner=? AND project=?", arrayOf<Any?>(owner, project))
    }

    private fun pruneClosedSync(sdb: GraphSqlDb, owner: String, project: String, now: Long) {
        sdb.execSQL(
            "DELETE FROM graph_fact WHERE owner=? AND project=? AND closed IS NOT NULL AND (until_ts<=? OR closed<?)",
            arrayOf<Any?>(owner, project, now, now - 7L * 86_400L),
        )
    }

    private fun readEdges(
        sdb: GraphSqlDb,
        owner: String,
        project: String,
        anchor: String,
        pred: String,
        now: Long,
        grants: Set<String>?,
        reverse: Boolean,
    ): List<EdgeRead> {
        if (pred !in GraphPredicates.rules) abort("INVALID", "未知关系类型")
        validateGrants(grants)
        if (grants != null && grants.isEmpty()) return emptyList()
        val anchorCol = if (reverse) "obj" else "sub"
        val otherCol = if (reverse) "sub" else "obj"
        val grantClause = if (grants != null) " AND f.sid IN (${marks(grants.size)})" else ""
        val grantArgs = grants.orEmpty().sorted().toTypedArray()
        val rows = queryList(
            sdb,
            """
            SELECT n.nid, n.label, f.fid, f.sid, s.locator
            FROM graph_fact f
            JOIN graph_source s ON s.owner=f.owner AND s.project=f.project AND s.sid=f.sid
            JOIN graph_node n ON n.owner=f.owner AND n.project=f.project AND n.nid=f.$otherCol
            WHERE f.owner=? AND f.project=? AND f.$anchorCol=? AND f.pred=?
              AND f.closed IS NULL AND f.since<=? AND ?<f.until_ts AND ?<s.expires_at
              AND s.granted=1$grantClause
            ORDER BY n.nid, f.fid LIMIT 13
            """.trimIndent(),
            *arrayOf<Any?>(owner, project, anchor, pred, now, now, now, *grantArgs),
        ) { row -> EdgeRead(row.string(0), row.string(1), row.string(2), row.string(3), row.string(4)) }
        if (rows.size > GraphServiceLimits.MAX_FANOUT) abort("TOO_BROAD", "单个节点前置/反查超过 12 条，请缩小范围")
        return rows
    }

    private fun factDigest(input: GraphCommitInput): String = canonicalDigest(
        input.expected.epoch, input.expected.rev, input.subjectId, input.predicate,
        input.objectId, input.sourceId, input.replace, input.untilAt,
    )

    private fun canonicalDigest(vararg parts: Any?): String {
        val raw = buildString {
            parts.forEach { part ->
                val value = part?.toString() ?: "<null>"
                append(value.length).append(':').append(value).append('|')
            }
        }
        return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    private suspend fun requireWrite() {
        if (!settingsProvider().graphWrite) abort("GRAPH_WRITE_DISABLED", "图谱写入开关已关闭；仍可查看、撤回和遗忘")
    }

    private fun validateScope(owner: String, project: String) {
        if (owner.isBlank() || project.isBlank() || owner.length > 200 || project.length > 200 ||
            '\u0000' in owner || '\u0000' in project
        ) {
            abort("INVALID", "owner/project 作用域不合法")
        }
    }

    private fun validateScopeOrThrow(owner: String, project: String) {
        if (owner.isBlank() || project.isBlank()) throw IllegalArgumentException("Invalid graph scope")
    }

    private fun validateGrants(grants: Set<String>?) {
        if (grants != null && grants.size > GraphServiceLimits.MAX_GRANTS) abort("INVALID", "授权来源数量超过上限")
    }

    private fun requireSafeId(id: String) {
        if (!SAFE_ID.matches(id)) abort("INVALID", "ID 只能包含字母、数字、点、下划线或连字符，最长 80 字符")
    }

    private fun marks(count: Int): String = List(count) { "?" }.joinToString(", ")

    private fun abortResolve(outcome: GraphResolveOutcome): Nothing = when (outcome.status) {
        "AMBIGUOUS" -> abort("AMBIGUOUS", "名称对应多个对象，请改用稳定 ID 或更具体的名称", outcome.candidates.map { GraphCandidateInfo(it.id, it.label, it.kind) })
        else -> abort("MISS", "当前项目内找不到该名称对应的节点")
    }

    private fun abort(code: String, message: String, candidates: List<GraphCandidateInfo> = emptyList()): Nothing =
        throw GraphAbort(code, message, candidates)

    private suspend fun <T> guarded(block: suspend () -> T): GraphResult<T> = try {
        GraphResult.Success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: GraphAbort) {
        GraphResult.Failure(failure.code, failure.message, failure.candidates)
    } catch (constraint: SQLiteConstraintException) {
        GraphResult.Failure("INVALID", "关系端点、来源或唯一性约束不满足")
    } catch (error: Exception) {
        GraphResult.Failure("UNAVAILABLE", "图谱存储暂时不可用")
    }

    private fun execUpdate(sdb: GraphSqlDb, sql: String, args: Array<out Any?>): Int = sdb.update(sql, args)

    private fun <T> queryList(
        sdb: GraphSqlDb,
        sql: String,
        vararg args: Any?,
        mapper: (GraphRow) -> T,
    ): List<T> = sdb.queryRows(sql, args).map(mapper)
}
