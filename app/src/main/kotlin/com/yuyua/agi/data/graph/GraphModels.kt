package com.yuyua.agi.data.graph

import java.text.Normalizer
import java.util.Locale

internal object GraphKinds {
    const val TASK = "Task"
    const val ROLE = "Role"
    const val ARTIFACT = "Artifact"
    val all = setOf(TASK, ROLE, ARTIFACT)
}

internal data class GraphPredicateRule(
    val subjectKind: String,
    val objectKind: String,
    val sourceKind: String,
)

internal object GraphPredicates {
    const val NEEDS = "NEEDS"
    const val OWNER = "OWNER"
    const val USES = "USES"

    val rules = mapOf(
        NEEDS to GraphPredicateRule(GraphKinds.TASK, GraphKinds.TASK, "decision"),
        OWNER to GraphPredicateRule(GraphKinds.TASK, GraphKinds.ROLE, "roster"),
        USES to GraphPredicateRule(GraphKinds.TASK, GraphKinds.ARTIFACT, "manifest"),
    )

    val sourceKinds = setOf("decision", "roster", "manifest")
}

internal data class GraphVersion(val epoch: Long = 0L, val rev: Long = 0L)

internal data class GraphNodeView(
    val id: String,
    val kind: String,
    val label: String,
)

internal data class GraphSourceView(
    val id: String,
    val kind: String,
    val locator: String,
    val expiresAt: Long,
    val granted: Boolean,
)

internal data class GraphFactView(
    val id: String,
    val subjectId: String,
    val subjectLabel: String,
    val predicate: String,
    val objectId: String,
    val objectLabel: String,
    val sourceId: String,
    val sourceKind: String,
    val locator: String,
    val since: Long,
    val untilAt: Long,
    val sourceExpiresAt: Long,
    val granted: Boolean,
)

internal data class GraphProposalView(
    val id: String,
    val subjectId: String,
    val subjectLabel: String,
    val predicate: String,
    val objectId: String,
    val objectLabel: String,
    val sourceId: String,
    val locator: String,
    val untilAt: Long,
    val replaceExisting: Boolean,
    val expectedEpoch: Long,
    val expectedRev: Long,
    val expiresAt: Long,
    val status: String,
)

internal data class GraphSnapshot(
    val version: GraphVersion,
    val nodes: List<GraphNodeView>,
    val facts: List<GraphFactView>,
    val sources: List<GraphSourceView>,
    val proposals: List<GraphProposalView>,
    val truncated: Boolean = false,
)

internal data class GraphOwnerEvidence(
    val roleId: String,
    val roleLabel: String,
    val factId: String,
    val sourceId: String,
    val locator: String,
)

internal data class GraphDependencyStatus(
    val taskId: String,
    val taskLabel: String,
    val state: String,
    val needFactId: String,
    val needSourceId: String,
    val needLocator: String,
    val owner: GraphOwnerEvidence?,
    val stateObservedAt: Long? = null,
    val stateSourceRef: String? = null,
)

internal data class GraphDiagnosis(
    val status: String,
    val taskId: String,
    val taskLabel: String,
    val dependencies: List<GraphDependencyStatus>,
) {
    val blockers: List<GraphDependencyStatus> get() = dependencies.filter { it.state == "OPEN" }
    val unknownCount: Int get() = dependencies.count { it.state == "UNKNOWN" }
}

internal data class GraphImpactPath(
    val consumerTaskId: String,
    val consumerTaskLabel: String,
    val downstreamTaskId: String?,
    val downstreamTaskLabel: String?,
    val factIds: List<String>,
    val sourceIds: List<String>,
)

internal data class GraphEvidenceCard(
    val refType: String,
    val id: String,
    val summary: String,
    val sourceId: String,
    val sourceKind: String,
    val locator: String,
    val expiresAt: Long,
)

internal data class GraphProposalDraft(
    val subject: String,
    val predicate: String,
    val objectTerm: String,
    val sourceId: String,
    val quote: String = "ui_manual",
    val ttlSeconds: Long = GraphServiceLimits.DEFAULT_FACT_TTL_SECONDS,
    val replaceExisting: Boolean = false,
)

internal object GraphServiceLimits {
    const val DEFAULT_FACT_TTL_SECONDS = 30L * 86_400L
    const val MAX_FACT_TTL_SECONDS = 30L * 86_400L
    const val PROPOSAL_TTL_SECONDS = 24L * 3_600L
    const val MAX_FANOUT = 12
    const val MAX_IMPACT_PATHS = 24
    const val MAX_GRANTS = 64
    const val MAX_STATE_AGE_SECONDS = 60L
    const val MAX_CLOCK_SKEW_SECONDS = 30L
    const val MAX_CYCLE_VISITS = 1_000
}

internal data class GraphTaskStateReceipt(
    val state: String,
    val observedAt: Long,
    val sourceRef: String,
    val taskVersion: String = "",
)

internal fun interface GraphTaskStateProvider {
    suspend fun readStates(projectId: String, taskIds: List<String>): Map<String, GraphTaskStateReceipt>

    companion object {
        val UNKNOWN = GraphTaskStateProvider { _, _ -> emptyMap() }
    }
}

internal data class GraphCandidateInfo(
    val id: String,
    val label: String,
    val kind: String,
)

internal sealed interface GraphResult<out T> {
    data class Success<T>(val value: T) : GraphResult<T>
    data class Failure(
        val code: String,
        val message: String,
        val candidates: List<GraphCandidateInfo> = emptyList(),
    ) : GraphResult<Nothing>
}

internal data class GraphResolveOutcome(
    val status: String,
    val node: GraphNodeView? = null,
    val candidates: List<GraphNodeView> = emptyList(),
)

internal data class GraphCommitInput(
    val expected: GraphVersion,
    val requestId: String,
    val subjectId: String,
    val predicate: String,
    val objectId: String,
    val sourceId: String,
    val replace: Boolean = false,
    val untilAt: Long? = null,
    val grants: Set<String>? = null,
)

internal data class GraphWriteOutcome(
    val fid: String,
    val unchanged: Boolean,
    val version: GraphVersion,
)

internal data class GraphProposalOutcome(
    val proposalId: String,
    val subjectLabel: String,
    val predicate: String,
    val objectLabel: String,
    val sourceLocator: String,
    val untilAt: Long,
    val replaceExisting: Boolean,
    val version: GraphVersion,
)

internal fun normalizeGraphTerm(raw: String): String =
    Normalizer.normalize(raw, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT)
        .trim()
        .replace(Regex("\\s+"), " ")

internal fun graphSlot(predicate: String, obj: String): String =
    if (predicate == GraphPredicates.OWNER) "" else obj
