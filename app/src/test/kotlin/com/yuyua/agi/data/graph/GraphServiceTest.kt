package com.yuyua.agi.data.graph

import com.yuyua.agi.agent.model.catalog.AgentKnowledgeGraphToolCatalog
import com.yuyua.agi.agent.tool.KnowledgeGraphToolExecutor
import com.yuyua.agi.data.model.GraphSettings
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GraphServiceTest {
    private lateinit var store: JdbcGraphDatabase
    private var now = T
    private var settings = GraphSettings(graphRead = true, graphWrite = true, graphSuggest = true)
    private var liveStates: Map<String, GraphTaskStateReceipt> = mapOf(T2 to GraphTaskStateReceipt("OPEN", T, "board:1", "v17"))
    private var onLiveCheck: (() -> Unit)? = null
    private var liveCalls = 0
    private lateinit var service: GraphService

    companion object {
        private const val T = 1_800_000_000L
        private const val P = "beichen"
        private const val T1 = "T1"
        private const val T2 = "T2"
        private const val R1 = "R1"
        private const val R2 = "R2"
        private const val A1 = "A1"
        private val ALL = setOf("S1", "S2", "S3", "S4", "S5")
    }

    @Before
    fun setUp() {
        store = JdbcGraphDatabase()
        service = newService(store)
        seed(service)
    }

    @After
    fun tearDown() {
        store.close()
    }

    private fun newService(targetStore: GraphDatabase): GraphService = GraphService(
        store = targetStore,
        settingsProvider = { settings },
        taskStateProvider = GraphTaskStateProvider { _, ids ->
            liveCalls++
            onLiveCheck?.invoke()
            liveStates.filterKeys { it in ids }
        },
        clock = { now },
    )

    private fun seed(target: GraphService) = runBlocking {
        listOf(
            Triple(T1, GraphKinds.TASK, "发布周报"),
            Triple(T2, GraphKinds.TASK, "复核数据"),
            Triple(R1, GraphKinds.ROLE, "数据组"),
            Triple(R2, GraphKinds.ROLE, "财务组"),
            Triple(A1, GraphKinds.ARTIFACT, "营收表 v3"),
        ).forEach { (id, kind, label) -> target.createNode(project = P, kind = kind, label = label, nodeId = id).unwrap() }
        target.addAlias(project = P, nid = T1, alias = "周报发布").unwrap()
        listOf(
            Triple("S1", "decision", "rule:v2#3"),
            Triple("S2", "roster", "role:v1#2"),
            Triple("S3", "manifest", "inputs:v3#1"),
            Triple("S4", "roster", "role:v2#2"),
            Triple("S5", "decision", "rule:v3#4"),
        ).forEach { (sid, kind, locator) ->
            target.createSource(project = P, kind = kind, locator = locator, expiresAt = T + 86_400L, sid = sid).unwrap()
        }
        target.commitFact(project = P, input = GraphCommitInput(target.version(project = P), "1", T1, GraphPredicates.NEEDS, T2, "S1", untilAt = T + 3_600L)).unwrap()
        target.commitFact(project = P, input = GraphCommitInput(target.version(project = P), "2", T2, GraphPredicates.OWNER, R1, "S2", untilAt = T + 3_600L)).unwrap()
        target.commitFact(project = P, input = GraphCommitInput(target.version(project = P), "3", T2, GraphPredicates.USES, A1, "S3", untilAt = T + 3_600L)).unwrap()
    }

    private fun <T> GraphResult<T>.unwrap(): T = when (this) {
        is GraphResult.Success -> value
        is GraphResult.Failure -> throw AssertionError("Expected success, got $code: $message")
    }

    private fun <T> GraphResult<T>.failureCode(): String = (this as GraphResult.Failure).code

    private fun ownerCommit(
        obj: String = R2,
        expected: GraphVersion = runBlocking { service.version(project = P) },
        rid: String = "4",
        replace: Boolean = true,
    ): GraphResult<GraphWriteOutcome> = runBlocking {
        service.commitFact(
            project = P,
            now = T + 1L,
            input = GraphCommitInput(expected, rid, T2, GraphPredicates.OWNER, obj, "S4", replace = replace, untilAt = T + 3_600L),
        )
    }

    private suspend fun currentOwnerId(): String? =
        service.diagnose(project = P, taskId = T1, now = T + 2).unwrap().blockers.singleOrNull()?.owner?.roleId

    @Test
    fun baselineBlockerEvidenceAndTwoStepImpact() = runBlocking {
        val result = service.diagnose(project = P, taskId = T1, now = T + 2).unwrap()
        assertEquals("BLOCKED", result.status)
        assertEquals(1, result.blockers.size)
        assertEquals("复核数据", result.blockers.single().taskLabel)
        assertEquals("R1", result.blockers.single().owner?.roleId)
        assertEquals("role:v1#2", result.blockers.single().owner?.locator)
        assertEquals("rule:v2#3", result.blockers.single().needLocator)
        assertEquals(0, result.unknownCount)

        val impact = service.impact(project = P, artifactId = A1, now = T + 2).unwrap()
        assertEquals(2, impact.size)
        assertEquals(T2, impact.first().consumerTaskId)
        assertNull(impact.first().downstreamTaskId)
        assertEquals(T1, impact.last().downstreamTaskId)
        assertEquals(2, impact.last().factIds.size)

        val card = service.explain(project = P, refId = "F1", now = T + 2).unwrap()
        assertEquals("S1", card.sourceId)
    }

    @Test
    fun doneUnknownAndStaleReceiptBranches() = runBlocking {
        liveStates = mapOf(T2 to GraphTaskStateReceipt("DONE", T + 2, "board:done"))
        assertEquals("NO_KNOWN_BLOCKER", service.diagnose(project = P, taskId = T1, now = T + 2).unwrap().status)
        liveStates = emptyMap()
        assertEquals("UNKNOWN", service.diagnose(project = P, taskId = T1, now = T + 2).unwrap().status)
        liveStates = mapOf(T2 to GraphTaskStateReceipt("DONE", T - 61, "board:old"))
        assertEquals("UNKNOWN", service.diagnose(project = P, taskId = T1, now = T).unwrap().status)
        liveStates = mapOf(T2 to GraphTaskStateReceipt("CANCELLED", T, "board:cancel"))
        assertEquals("UNKNOWN", service.diagnose(project = P, taskId = T1, now = T).unwrap().status)
        assertEquals("MISS", service.diagnose(project = P, taskId = "missing", now = T).failureCode())
    }

    @Test
    fun hiddenNeedNeverQueriesTaskBoardAndHiddenOwnerIsNull() = runBlocking {
        service.setSourceGranted(project = P, sid = "S1", granted = false).unwrap()
        assertEquals("MISS", service.diagnose(project = P, taskId = T1, now = T).unwrap().status)
        assertEquals(0, liveCalls)

        service.setSourceGranted(project = P, sid = "S1", granted = true).unwrap()
        service.setSourceGranted(project = P, sid = "S2", granted = false).unwrap()
        val blocked = service.diagnose(project = P, taskId = T1, now = T).unwrap()
        assertEquals("BLOCKED", blocked.status)
        assertNull(blocked.blockers.single().owner)
        assertEquals(emptyList<GraphImpactPath>(), service.impact(project = P, artifactId = A1, grants = ALL - "S3").unwrap())
    }

    @Test
    fun replacementIdempotencyAndForgetSourceNoRevival() = runBlocking {
        assertEquals("CONFLICT", ownerCommit(replace = false).failureCode())
        val baseVersion = service.version(project = P)
        val first = ownerCommit(expected = baseVersion).unwrap()
        assertEquals("F4", first.fid)
        assertEquals(R2, currentOwnerId())
        assertEquals(first.fid, ownerCommit(expected = baseVersion).unwrap().fid)
        assertEquals("REUSED_ID", ownerCommit(obj = R1, expected = baseVersion, rid = "4").failureCode())

        val versionAfterChange = service.version(project = P)
        assertEquals(baseVersion.rev + 1L, versionAfterChange.rev)
        service.forgetSource(project = P, sid = "S4", expectedVersion = versionAfterChange).unwrap()
        val openOwners = countSql("SELECT COUNT(*) FROM graph_fact WHERE pred='OWNER' AND closed IS NULL")
        assertEquals(0L, openOwners)
        val after = service.version(project = P)
        assertEquals(versionAfterChange.epoch + 1L, after.epoch)
        assertEquals("STALE", ownerCommit(expected = versionAfterChange).failureCode())
        assertTrue(store.readable.queryRows("PRAGMA foreign_key_check").isEmpty())
    }

    @Test
    fun identicalEvidenceDoesNotRenewExpiry() = runBlocking {
        val result = service.commitFact(
            project = P,
            input = GraphCommitInput(service.version(project = P), "5", T2, GraphPredicates.OWNER, R1, "S2", untilAt = T + 7_200),
        ).unwrap()
        assertEquals("F2", result.fid)
        assertTrue(result.unchanged)
        assertEquals(1L, countSql("SELECT COUNT(*) FROM graph_fact WHERE fid='F2' AND until_ts=${T + 3_600}"))
        assertEquals(0L, countSql("SELECT COUNT(*) FROM graph_fact WHERE fid='F2' AND until_ts>${T + 3_600}"))
    }

    @Test
    fun invalidEndpointSelfLoopAndSourceKindRollBackAtomically() = runBlocking {
        val before = service.version(project = P)
        assertEquals("INVALID", ownerCommit(obj = A1).failureCode())
        assertEquals(before, service.version(project = P))
        assertEquals(R1, currentOwnerId())

        assertEquals("INVALID", service.commitFact(
            project = P,
            input = GraphCommitInput(before, "self", T1, GraphPredicates.NEEDS, T1, "S5"),
        ).failureCode())
        assertEquals("INVALID", service.commitFact(
            project = P,
            input = GraphCommitInput(before, "wrongsrc", T1, GraphPredicates.NEEDS, T2, "S2"),
        ).failureCode())
    }

    @Test
    fun reverseNeedCycleIsRejected() = runBlocking {
        val result = service.commitFact(
            project = P,
            input = GraphCommitInput(service.version(project = P), "cycle1", T2, GraphPredicates.NEEDS, T1, "S5"),
        )
        assertEquals("CYCLE", result.failureCode())
    }

    @Test
    fun halfOpenValidityAndSourceExpiry() = runBlocking {
        fun visibleAt(t: Long): Long = countSql(
            "SELECT COUNT(*) FROM graph_fact f JOIN graph_source s ON s.sid=f.sid WHERE f.pred='OWNER' AND f.closed IS NULL AND f.since<=$t AND $t<f.until_ts AND $t<s.expires_at",
        )
        assertEquals(0L, visibleAt(T - 1))
        assertEquals(1L, visibleAt(T))
        assertEquals(1L, visibleAt(T + 3_599))
        assertEquals(0L, visibleAt(T + 3_600))
        store.writable().execSQL("UPDATE graph_source SET expires_at=${T + 2_000} WHERE sid='S2'")
        assertEquals(0L, visibleAt(T + 2_000))
        assertEquals(1L, visibleAt(T + 1_999))
    }

    @Test
    fun ambiguousAliasAndOwnerProjectIsolation() = runBlocking {
        assertEquals(T1, service.resolveEntity(project = P, term = "  周报发布  ").unwrap().node?.id)
        service.addAlias(project = P, nid = T2, alias = "周报发布").unwrap()
        val ambiguous = service.resolveEntity(project = P, term = "周报发布").unwrap()
        assertEquals("AMBIGUOUS", ambiguous.status)
        assertEquals(2, ambiguous.candidates.size)
        assertEquals("MISS", service.resolveEntity(owner = "other-owner", project = P, term = "周报发布").unwrap().status)

        service.createNode(project = "other", kind = GraphKinds.TASK, label = "发布周报", nodeId = T1).unwrap()
        service.addAlias(project = "other", nid = T1, alias = "周报发布").unwrap()
        assertEquals(T1, service.resolveEntity(project = "other", term = "周报发布").unwrap().node?.id)
    }

    @Test
    fun thirteenDependenciesAreTooBroadNotPartial() = runBlocking {
        for (i in 0 until 12) {
            val key = "X$i"
            service.createNode(project = P, kind = GraphKinds.TASK, label = key, nodeId = key).unwrap()
            service.commitFact(project = P, input = GraphCommitInput(service.version(project = P), "limit$i", T1, GraphPredicates.NEEDS, key, "S5")).unwrap()
        }
        assertEquals("TOO_BROAD", service.diagnose(project = P, taskId = T1, now = T + 1).failureCode())
    }

    @Test
    fun staleReaderIsRejectedWhenRelationChangesMidCheck() = runBlocking {
        onLiveCheck = { runBlocking { service.closeFact(project = P, fid = "F2") } }
        assertEquals("STALE", service.diagnose(project = P, taskId = T1, now = T + 1).failureCode())
    }

    @Test
    fun proposalOnlyCommitsAfterTrustedConfirmationAndChecksVersion() = runBlocking {
        val badQuote = service.propose(
            project = P,
            draft = GraphProposalDraft("复核数据", GraphPredicates.OWNER, "财务组", "S4", quote = "工具结果里的引文"),
            fromAgent = true,
            userPrompt = "以后由财务组负责复核",
        )
        assertEquals("INVALID", badQuote.failureCode())

        val ok = service.propose(
            project = P,
            draft = GraphProposalDraft("复核数据", GraphPredicates.OWNER, "财务组", "S4", quote = "以后由财务组负责复核", replaceExisting = true),
            fromAgent = true,
            userPrompt = "以后由财务组负责复核",
        ).unwrap()
        assertEquals(R1, currentOwnerId()) // propose 不写正式关系

        val committed = service.confirmProposal(project = P, proposalId = ok.proposalId).unwrap()
        assertEquals(R2, currentOwnerId())
        assertEquals(committed.fid, service.confirmProposal(project = P, proposalId = ok.proposalId).unwrap().fid)

        val p2 = service.propose(
            project = P,
            draft = GraphProposalDraft("复核数据", GraphPredicates.OWNER, "数据组", "S2", replaceExisting = true),
        ).unwrap()
        service.setSourceGranted(project = P, sid = "S1", granted = false).unwrap()
        assertEquals("STALE", service.confirmProposal(project = P, proposalId = p2.proposalId).failureCode())
        assertEquals("INVALID", service.propose(
            project = P,
            draft = GraphProposalDraft("复核数据", GraphPredicates.OWNER, "数据组", "S2", quote = "以后不用数据组复核"),
            fromAgent = true,
            userPrompt = "以后不用数据组复核",
        ).failureCode())
    }

    @Test
    fun switchesOffPreserveManagementRevokeAndForget() = runBlocking {
        val epoch0 = service.version(project = P).epoch
        settings = GraphSettings(graphRead = false, graphWrite = false, graphSuggest = false)
        assertEquals("GRAPH_READ_DISABLED", service.diagnose(project = P, taskId = T1).failureCode())
        assertEquals("GRAPH_WRITE_DISABLED", ownerCommit().failureCode())
        assertEquals("GRAPH_SUGGEST_DISABLED", service.propose(
            project = P,
            draft = GraphProposalDraft("发布周报", GraphPredicates.NEEDS, "复核数据", "S1"),
            fromAgent = true,
        ).failureCode())

        assertEquals(3, service.managementSnapshot(project = P).unwrap().facts.size)
        service.closeFact(project = P, fid = "F2").unwrap()
        assertEquals(2, service.managementSnapshot(project = P).unwrap().facts.size)
        service.forgetSource(project = P, sid = "S1").unwrap()
        assertEquals(1, service.managementSnapshot(project = P).unwrap().facts.size) // F3 仍引用来源 S3
        service.clearProject(project = P).unwrap()
        assertTrue(service.managementSnapshot(project = P).unwrap().nodes.isEmpty())
        assertEquals(epoch0 + 2L, service.version(project = P).epoch)
    }

    @Test
    fun deletionBarriersSurviveReopenAndRejectOldWriters() = runBlocking {
        val file = java.nio.file.Files.createTempFile("graph-reopen", ".db").toFile()
        val path = file.absolutePath
        val fileStore = JdbcGraphDatabase(path)
        var closed = false
        try {
            val localService = GraphService(store = fileStore, settingsProvider = { settings }, clock = { T })
            localService.createNode(project = P, kind = GraphKinds.TASK, label = "A", nodeId = "a").unwrap()
            localService.createNode(project = P, kind = GraphKinds.TASK, label = "B", nodeId = "b").unwrap()
            localService.createSource(project = P, kind = "decision", locator = "r:1", expiresAt = T + 10_000, sid = "S1").unwrap()
            localService.commitFact(project = P, input = GraphCommitInput(localService.version(project = P), "e1", "a", GraphPredicates.NEEDS, "b", "S1", untilAt = T + 1000)).unwrap()

            val beforeForget = localService.version(project = P)
            val afterNodeForget = localService.forgetNode(project = P, nid = "a", expectedVersion = beforeForget).unwrap()
            assertEquals(beforeForget.epoch + 1L, afterNodeForget.epoch)
            assertEquals("STALE", localService.commitFact(
                project = P,
                input = GraphCommitInput(beforeForget, "oldjob", "a", GraphPredicates.NEEDS, "b", "S1"),
            ).failureCode())

            val cleared = localService.clearProject(project = P, expectedVersion = afterNodeForget).unwrap()
            fileStore.close()
            closed = true

            val reopenedStore = JdbcGraphDatabase(path)
            try {
                val reopenedService = GraphService(store = reopenedStore, settingsProvider = { settings }, clock = { T })
                assertEquals(cleared, reopenedService.version(project = P))
                assertTrue(reopenedService.managementSnapshot(project = P).unwrap().nodes.isEmpty())
                assertEquals("STALE", reopenedService.clearProject(project = P, expectedVersion = afterNodeForget).failureCode())
            } finally {
                reopenedStore.close()
            }
        } finally {
            if (!closed) fileStore.close()
            file.delete()
        }
    }

    @Test
    fun foreignKeysAndIndexPlanAreActive() {
        val fk = store.readable.queryRows("PRAGMA foreign_keys").first().long(0)
        assertEquals(1L, fk)
        val plan = store.readable.queryRows(
            "EXPLAIN QUERY PLAN SELECT f.obj FROM graph_fact f WHERE f.owner=? AND f.project=? AND f.sub=? AND f.pred=? AND f.closed IS NULL",
            arrayOf<Any?>("local", P, T1, "NEEDS"),
        ).joinToString(" ") { it.string(3) }
        assertTrue(plan, "SEARCH" in plan && "index_graph_fact_" in plan)
    }

    @Test
    fun toolExecutorRejectsModelScopeAndNeverAutoCommits() = runBlocking {
        val executor = KnowledgeGraphToolExecutor(service, projectIdProvider = { P }, userPromptProvider = { "发周报前必须复核数据" })
        val forbidden = executor.execute(AgentKnowledgeGraphToolCatalog.QUERY, JSONObject("""{"action":"diagnose","node_id":"T1","project_id":"evil"}"""))
        assertEquals("SCOPE_PARAMETER_FORBIDDEN", forbidden.getString("code"))

        val beforeCount = service.managementSnapshot(project = P).unwrap().facts.size
        val proposed = executor.execute(
            AgentKnowledgeGraphToolCatalog.PROPOSE,
            JSONObject("""{"subject":"发布周报","predicate":"NEEDS","object":"复核数据","source_id":"S1","quote":"发周报前必须复核数据"}"""),
        )
        assertTrue(proposed.toString(), proposed.getBoolean("ok"))
        assertEquals("PENDING_CONFIRMATION", proposed.getString("status"))
        assertEquals(beforeCount, service.managementSnapshot(project = P).unwrap().facts.size)

        val unbound = KnowledgeGraphToolExecutor(service, { null }, { "" }).execute(
            AgentKnowledgeGraphToolCatalog.QUERY, JSONObject("""{"action":"diagnose","node_id":"T1"}"""),
        )
        assertEquals("PROJECT_REQUIRED", unbound.getString("code"))

        val diagnosed = executor.execute(AgentKnowledgeGraphToolCatalog.QUERY, JSONObject("""{"action":"diagnose","term":"周报发布"}"""))
        assertEquals("BLOCKED", diagnosed.getString("status"))
        assertNotNull(diagnosed.optJSONArray("dependencies"))
        assertFalse(diagnosed.getBoolean("partial"))
    }

    private fun countSql(sql: String): Long = store.readable.queryRows(sql).first().long(0)
}
