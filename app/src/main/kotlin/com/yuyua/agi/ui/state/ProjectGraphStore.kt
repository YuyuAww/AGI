package com.yuyua.agi.ui.state

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yuyua.agi.R
import com.yuyua.agi.core.AppStrings
import com.yuyua.agi.data.datastore.SettingsDataStore
import com.yuyua.agi.data.graph.GraphPredicates
import com.yuyua.agi.data.graph.GraphProposalDraft
import com.yuyua.agi.data.graph.GraphResult
import com.yuyua.agi.data.graph.GraphService
import com.yuyua.agi.data.graph.GraphSnapshot
import com.yuyua.agi.data.model.GraphSettings
import com.yuyua.agi.data.model.Project
import com.yuyua.agi.data.repository.ProjectRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class ProjectGraphUiState(
    val loading: Boolean = true,
    val settings: GraphSettings = GraphSettings(),
    val projects: List<Project> = emptyList(),
    val selectedProjectId: String? = null,
    val snapshot: GraphSnapshot? = null,
    val notice: String? = null,
)

/** 项目关系管理页：开关、预览确认、纠正、撤回和遗忘；管理读取不受 graph_read 限制。 */
internal class ProjectGraphStore(
    context: Context,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext
    private val service = GraphService.create(appContext)

    var state by mutableStateOf(ProjectGraphUiState())
        private set

    fun refresh() {
        scope.launch { load(state.notice) }
    }

    fun selectProject(projectId: String) {
        state = state.copy(selectedProjectId = projectId, loading = true)
        scope.launch { load() }
    }

    fun setGraphRead(enabled: Boolean) = updateFlags { it.copy(graphRead = enabled) }
    fun setGraphWrite(enabled: Boolean) = updateFlags { it.copy(graphWrite = enabled) }
    fun setGraphSuggest(enabled: Boolean) = updateFlags { it.copy(graphSuggest = enabled) }

    private fun updateFlags(transform: (GraphSettings) -> GraphSettings) {
        scope.launch {
            withContext(Dispatchers.IO) {
                SettingsDataStore.setGraphSettings(transform(SettingsDataStore.graphSettings()))
            }
            load()
        }
    }

    fun addNode(kind: String, label: String, aliasesText: String) {
        val projectId = state.selectedProjectId ?: return
        runAction {
            val aliases = aliasesText.split(',', '，').map(String::trim).filter(String::isNotEmpty)
            service.createNode(project = projectId, kind = kind, label = label, aliases = aliases)
                .noticeText(savedText())
        }
    }

    fun addSource(kind: String, locator: String, daysText: String) {
        val projectId = state.selectedProjectId ?: return
        runAction {
            val days = daysText.toLongOrNull()?.coerceIn(1L, 365L) ?: 30L
            val expiresAt = System.currentTimeMillis() / 1_000L + days * 86_400L
            service.createSource(project = projectId, kind = kind, locator = locator, expiresAt = expiresAt)
                .noticeText(savedText())
        }
    }

    fun addProposal(
        subject: String,
        predicate: String,
        objectTerm: String,
        sourceId: String?,
        replaceExisting: Boolean,
        daysText: String,
    ) {
        val projectId = state.selectedProjectId ?: return
        if (sourceId.isNullOrBlank()) {
            scope.launch { load(failedText("MISSING_SOURCE")) }
            return
        }
        runAction {
            val days = daysText.toLongOrNull()?.coerceIn(1L, 30L) ?: 30L
            service.propose(
                project = projectId,
                draft = GraphProposalDraft(
                    subject = subject,
                    predicate = predicate,
                    objectTerm = objectTerm,
                    sourceId = sourceId,
                    ttlSeconds = days * 86_400L,
                    replaceExisting = replaceExisting,
                ),
                fromAgent = false,
            ).noticeText(savedText())
        }
    }

    fun confirmProposal(proposalId: String) {
        val projectId = state.selectedProjectId ?: return
        val expected = state.snapshot?.version
        runAction { service.confirmProposal(project = projectId, proposalId = proposalId, expectedVersion = expected).noticeText(savedText()) }
    }

    fun cancelProposal(proposalId: String) {
        val projectId = state.selectedProjectId ?: return
        runAction { service.cancelProposal(project = projectId, proposalId = proposalId).noticeText(savedText()) }
    }

    fun closeFact(fid: String) {
        val projectId = state.selectedProjectId ?: return
        val expected = state.snapshot?.version
        runAction { service.closeFact(project = projectId, fid = fid, expectedVersion = expected).noticeText(removedText()) }
    }

    fun forgetNode(nid: String) {
        val projectId = state.selectedProjectId ?: return
        val expected = state.snapshot?.version
        runAction { service.forgetNode(project = projectId, nid = nid, expectedVersion = expected).noticeText(removedText()) }
    }

    fun forgetSource(sid: String) {
        val projectId = state.selectedProjectId ?: return
        val expected = state.snapshot?.version
        runAction { service.forgetSource(project = projectId, sid = sid, expectedVersion = expected).noticeText(removedText()) }
    }

    fun toggleSourceGranted(sid: String, currentlyGranted: Boolean) {
        val projectId = state.selectedProjectId ?: return
        runAction { service.setSourceGranted(project = projectId, sid = sid, granted = !currentlyGranted).noticeText(savedText()) }
    }

    fun addAlias(nid: String, alias: String) {
        val projectId = state.selectedProjectId ?: return
        runAction { service.addAlias(project = projectId, nid = nid, alias = alias).noticeText(savedText()) }
    }

    fun clearProject() {
        val projectId = state.selectedProjectId ?: return
        val expected = state.snapshot?.version
        runAction { service.clearProject(project = projectId, expectedVersion = expected).noticeText(removedText()) }
    }

    fun dismissNotice() {
        state = state.copy(notice = null)
    }

    private fun runAction(block: suspend () -> String) {
        scope.launch {
            val message = withContext(Dispatchers.IO) { block() }
            load(message)
        }
    }

    private suspend fun load(notice: String? = null) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val settings = SettingsDataStore.graphSettings()
                val projects = ProjectRepository.list(appContext)
                val selected = state.selectedProjectId?.takeIf { id -> projects.any { it.id == id } }
                    ?: projects.firstOrNull()?.id
                val snapshot = selected?.let { projectId ->
                    when (val result = service.managementSnapshot(project = projectId)) {
                        is GraphResult.Success -> result.value
                        is GraphResult.Failure -> null
                    }
                }
                ProjectGraphUiState(
                    loading = false,
                    settings = settings,
                    projects = projects,
                    selectedProjectId = selected,
                    snapshot = snapshot,
                    notice = notice,
                )
            }
        }
        state = loaded.getOrElse { state.copy(loading = false, notice = failedText(it.javaClass.simpleName)) }
    }

    private fun <T> GraphResult<T>.noticeText(ok: String): String = when (this) {
        is GraphResult.Success -> ok
        is GraphResult.Failure -> when (code) {
            "STALE" -> AppStrings.get(R.string.project_graph_stale_notice, "图谱已变化，请刷新后重试")
            "GRAPH_WRITE_DISABLED", "GRAPH_READ_DISABLED", "GRAPH_SUGGEST_DISABLED" ->
                failedText(code)
            else -> failedText(code)
        }
    }

    private fun savedText() = AppStrings.get(R.string.project_graph_saved, "已保存")
    private fun removedText() = AppStrings.get(R.string.project_graph_removed, "已移除")
    private fun failedText(reason: String) = AppStrings.get(R.string.project_graph_failed, "图谱操作未完成：%1\$s", reason)
}
