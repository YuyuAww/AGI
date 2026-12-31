package com.yuyua.agi.ui.screens.memory

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yuyua.agi.R
import com.yuyua.agi.data.graph.GraphFactView
import com.yuyua.agi.data.graph.GraphKinds
import com.yuyua.agi.data.graph.GraphNodeView
import com.yuyua.agi.data.graph.GraphProposalView
import com.yuyua.agi.ui.components.DialogActions
import com.yuyua.agi.ui.components.FooterHint
import com.yuyua.agi.ui.components.ScaffoldPage
import com.yuyua.agi.ui.components.SettingsTextField
import com.yuyua.agi.ui.components.currentGlassOverlayBackdrop
import com.yuyua.agi.ui.state.ProjectGraphUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class GraphFormKind { NODE, SOURCE, RELATION }

private class GraphConfirmRequest(
    val title: String,
    val summary: String,
    val action: () -> Unit,
)

/** 项目关系管理页：证据可点开核对、候选先预览再确认、关闭开关后仍能撤回与遗忘。 */
@Composable
internal fun ProjectGraphScreen(
    state: ProjectGraphUiState,
    onBack: () -> Unit,
    onSetGraphRead: (Boolean) -> Unit,
    onSetGraphWrite: (Boolean) -> Unit,
    onSetGraphSuggest: (Boolean) -> Unit,
    onSelectProject: (String) -> Unit,
    onAddNode: (String, String, String) -> Unit,
    onAddSource: (String, String, String) -> Unit,
    onAddProposal: (String, String, String, String?, Boolean, String) -> Unit,
    onConfirmProposal: (String) -> Unit,
    onCancelProposal: (String) -> Unit,
    onCloseFact: (String) -> Unit,
    onForgetNode: (String) -> Unit,
    onForgetSource: (String) -> Unit,
    onToggleSourceGranted: (String, Boolean) -> Unit,
    onAddAlias: (String, String) -> Unit,
    onClearProject: () -> Unit,
    onDismissNotice: () -> Unit,
) {
    var showProjectPicker by remember { mutableStateOf(false) }
    var activeForm by remember { mutableStateOf<GraphFormKind?>(null) }
    var confirmRequest by remember { mutableStateOf<GraphConfirmRequest?>(null) }
    var aliasTarget by remember { mutableStateOf<GraphNodeView?>(null) }
    var infoText by remember { mutableStateOf<String?>(null) }

    val selectedProject = state.projects.firstOrNull { it.id == state.selectedProjectId }
    val snapshot = state.snapshot

    ScaffoldPage(
        title = stringResource(R.string.project_graph_title),
        onBack = onBack,
        overlay = {
            GlassBottomSheet(
                show = showProjectPicker,
                backdrop = currentGlassOverlayBackdrop(),
                title = stringResource(R.string.project_graph_select_project),
                onDismissRequest = { showProjectPicker = false },
            ) { innerPadding ->
                if (showProjectPicker) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(innerPadding)
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        state.projects.forEach { project ->
                            ArrowPreference(
                                title = project.name,
                                summary = project.id,
                                onClick = {
                                    onSelectProject(project.id)
                                    showProjectPicker = false
                                },
                            )
                        }
                    }
                }
            }

            GraphFormSheet(
                kind = activeForm,
                sources = snapshot?.sources.orEmpty(),
                onDismiss = { activeForm = null },
                onAddNode = onAddNode,
                onAddSource = onAddSource,
                onAddProposal = onAddProposal,
            )

            GlassDialog(
                show = confirmRequest != null,
                backdrop = currentGlassOverlayBackdrop(),
                title = confirmRequest?.title.orEmpty(),
                summary = confirmRequest?.summary.orEmpty(),
                onDismissRequest = { confirmRequest = null },
            ) {
                if (confirmRequest != null) {
                    DialogActions(
                        confirmText = stringResource(R.string.project_graph_confirm),
                        destructive = true,
                        onCancel = { confirmRequest = null },
                        onConfirm = {
                            val run = confirmRequest?.action
                            confirmRequest = null
                            run?.invoke()
                        },
                    )
                }
            }

            GlassDialog(
                show = aliasTarget != null,
                backdrop = currentGlassOverlayBackdrop(),
                title = stringResource(R.string.project_graph_alias_title, aliasTarget?.label.orEmpty()),
                onDismissRequest = { aliasTarget = null },
            ) {
                if (aliasTarget != null) {
                    AliasDialogContent(
                        label = aliasTarget?.label.orEmpty(),
                        onSave = { alias ->
                            aliasTarget?.let { onAddAlias(it.id, alias) }
                            aliasTarget = null
                        },
                        onCancel = { aliasTarget = null },
                    )
                }
            }

            GlassDialog(
                show = infoText != null,
                backdrop = currentGlassOverlayBackdrop(),
                title = stringResource(R.string.project_graph_title),
                summary = infoText.orEmpty(),
                onDismissRequest = { infoText = null },
            ) {
                GlassDialogButton(
                    onClick = { infoText = null },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.project_graph_confirm))
                }
            }
        },
    ) {
        if (state.notice != null) {
            item(key = "graph_notice") {
                Text(
                    text = state.notice,
                    fontSize = MiuixTheme.textStyles.body2.fontSize,
                    color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .clickable(onClick = onDismissNotice),
                )
            }
        }

        item(key = "graph_switches") {
            SmallTitle(stringResource(R.string.project_graph_switch_section))
            Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                SwitchPreference(
                    title = stringResource(R.string.project_graph_read_switch),
                    summary = stringResource(R.string.project_graph_read_summary),
                    checked = state.settings.graphRead,
                    onCheckedChange = onSetGraphRead,
                )
                SwitchPreference(
                    title = stringResource(R.string.project_graph_write_switch),
                    summary = stringResource(R.string.project_graph_write_summary),
                    checked = state.settings.graphWrite,
                    onCheckedChange = onSetGraphWrite,
                )
                SwitchPreference(
                    title = stringResource(R.string.project_graph_suggest_switch),
                    summary = stringResource(R.string.project_graph_suggest_summary),
                    checked = state.settings.graphSuggest,
                    onCheckedChange = onSetGraphSuggest,
                )
            }
        }

        item(key = "graph_project") {
            SmallTitle(stringResource(R.string.project_graph_project_section))
            Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                ArrowPreference(
                    title = selectedProject?.name ?: stringResource(R.string.project_graph_no_project),
                    summary = selectedProject?.id,
                    enabled = state.projects.isNotEmpty(),
                    onClick = { showProjectPicker = true },
                )
            }
            if (state.projects.isEmpty() && !state.loading) {
                FooterHint(stringResource(R.string.project_graph_no_projects_hint))
            } else if (snapshot != null) {
                FooterHint(stringResource(R.string.project_graph_version_info, snapshot.version.epoch, snapshot.version.rev))
            }
        }

        if (selectedProject != null) {
            if (snapshot?.truncated == true) {
                item(key = "graph_truncated") {
                    Text(
                        text = stringResource(R.string.project_graph_truncated),
                        color = MiuixTheme.colorScheme.error,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }

            item(key = "graph_manage_actions") {
                SmallTitle(stringResource(R.string.project_graph_manage_section))
                Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    ArrowPreference(
                        title = stringResource(R.string.project_graph_add_node),
                        summary = stringResource(R.string.project_graph_add_node_summary),
                        onClick = { activeForm = GraphFormKind.NODE },
                    )
                    ArrowPreference(
                        title = stringResource(R.string.project_graph_add_source),
                        summary = stringResource(R.string.project_graph_add_source_summary),
                        onClick = { activeForm = GraphFormKind.SOURCE },
                    )
                    ArrowPreference(
                        title = stringResource(R.string.project_graph_add_relation),
                        summary = stringResource(R.string.project_graph_add_relation_summary),
                        onClick = { activeForm = GraphFormKind.RELATION },
                    )
                }
            }

            val pending = snapshot?.proposals.orEmpty()
            if (pending.isNotEmpty()) {
                item(key = "graph_pending_title") {
                    SmallTitle(stringResource(R.string.project_graph_pending_section))
                }
                pending.forEach { proposal ->
                    item(key = "proposal_${proposal.id}") {
                        val cardTitle = stringResource(R.string.project_graph_confirm_card_title)
                        val cardSummary = stringResource(
                            R.string.project_graph_confirm_card_summary,
                            "${proposal.subjectLabel} · ${proposal.predicate} · ${proposal.objectLabel}",
                            proposal.locator,
                        )
                        ProposalRow(
                            proposal = proposal,
                            onConfirm = {
                                confirmRequest = GraphConfirmRequest(
                                    title = cardTitle,
                                    summary = cardSummary,
                                    action = { onConfirmProposal(proposal.id) },
                                )
                            },
                            onCancel = { onCancelProposal(proposal.id) },
                        )
                    }
                }
            }

            item(key = "graph_edges_title") { SmallTitle(stringResource(R.string.project_graph_edges_section)) }
            if (snapshot?.facts.isNullOrEmpty() && !state.loading) {
                item(key = "graph_edges_empty") { FooterHint(stringResource(R.string.project_graph_no_edges)) }
            }
            snapshot?.facts.orEmpty().forEach { fact ->
                item(key = "fact_${fact.id}") {
                        val closeTitle = stringResource(R.string.project_graph_close_edge_title)
                        val closeSummary = stringResource(R.string.project_graph_close_edge_summary)
                        FactRow(
                            fact = fact,
                            onCloseRequest = {
                                confirmRequest = GraphConfirmRequest(
                                    closeTitle,
                                    closeSummary,
                                    { onCloseFact(fact.id) },
                                )
                            },
                            onInfo = {
                                infoText = "${fact.subjectLabel} · ${fact.predicate} · ${fact.objectLabel}\n${fact.id} / ${fact.sourceId}\n${fact.locator}"
                            },
                        ) }
            }

            item(key = "graph_nodes_title") { SmallTitle(stringResource(R.string.project_graph_nodes_section)) }
            snapshot?.nodes.orEmpty().forEach { node ->
                item(key = "node_${node.id}") {
                    val forgetTitle = stringResource(R.string.project_graph_forget_node_title)
                    val forgetSummary = stringResource(R.string.project_graph_forget_node_summary)
                    ArrowPreference(
                        title = "${node.kind} · ${node.label}",
                        summary = node.id,
                        onClick = { aliasTarget = node },
                        endActions = {
                            Text(
                                text = stringResource(R.string.project_graph_alias_action),
                                modifier = Modifier.padding(start = 8.dp).clickable { aliasTarget = node },
                            )
                            Text(
                                text = stringResource(R.string.project_graph_forget),
                                color = MiuixTheme.colorScheme.error,
                                modifier = Modifier.padding(start = 12.dp).clickable {
                                    confirmRequest = GraphConfirmRequest(
                                        forgetTitle,
                                        forgetSummary,
                                        { onForgetNode(node.id) },
                                    )
                                },
                            )
                        },
                    )
                }
            }

            item(key = "graph_sources_title") { SmallTitle(stringResource(R.string.project_graph_sources_section)) }
            snapshot?.sources.orEmpty().forEach { source ->
                item(key = "source_${source.id}") {
                    val revokeTitle = stringResource(R.string.project_graph_revoke_source_title)
                    val revokeSummary = stringResource(R.string.project_graph_revoke_source_summary)
                    ArrowPreference(
                        title = source.locator,
                        summary = "${source.kind} · ${source.sidShort()} · " +
                            (if (source.granted) stringResource(R.string.project_graph_granted) else stringResource(R.string.project_graph_ungranted)) +
                            " · " + stringResource(R.string.project_graph_valid_until, formatDay(source.expiresAt)),
                        onClick = { infoText = "${source.kind} · ${source.locator}\n${source.expiresAt}" },
                        endActions = {
                            Text(
                                text = stringResource(if (source.granted) R.string.project_graph_disable else R.string.project_graph_enable),
                                modifier = Modifier.padding(start = 8.dp).clickable {
                                    onToggleSourceGranted(source.id, source.granted)
                                },
                            )
                            Text(
                                text = stringResource(R.string.project_graph_revoke),
                                color = MiuixTheme.colorScheme.error,
                                modifier = Modifier.padding(start = 12.dp).clickable {
                                    confirmRequest = GraphConfirmRequest(
                                        revokeTitle,
                                        revokeSummary,
                                        { onForgetSource(source.id) },
                                    )
                                },
                            )
                        },
                    )
                }
            }

            item(key = "graph_clear") {
                val clearTitle = stringResource(R.string.project_graph_clear_project)
                val clearSummary = stringResource(R.string.project_graph_clear_summary)
                ArrowPreference(
                    title = stringResource(R.string.project_graph_clear_project),
                    summary = stringResource(R.string.project_graph_clear_summary),
                    onClick = {
                        confirmRequest = GraphConfirmRequest(
                            clearTitle,
                            clearSummary,
                            onClearProject,
                        )
                    },
                )
            }
        }
    }
}

private fun com.yuyua.agi.data.graph.GraphSourceView.sidShort(): String = id

@Composable
private fun ProposalRow(proposal: GraphProposalView, onConfirm: () -> Unit, onCancel: () -> Unit) {
    Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 8.dp)) {
        ArrowPreference(
            title = "${proposal.subjectLabel} · ${proposal.predicate} · ${proposal.objectLabel}",
            summary = proposal.locator + " · " + stringResource(R.string.project_graph_valid_until, formatDay(proposal.untilAt)) +
                (if (proposal.replaceExisting) " · 替换" else ""),
            onClick = onConfirm,
            endActions = {
                Text(
                    text = stringResource(R.string.project_graph_confirm),
                    color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 8.dp).clickable(onClick = onConfirm),
                )
                Text(
                    text = stringResource(R.string.project_graph_cancel),
                    modifier = Modifier.padding(start = 12.dp).clickable(onClick = onCancel),
                )
            },
        )
    }
}

@Composable
private fun FactRow(
    fact: GraphFactView,
    onCloseRequest: () -> Unit,
    onInfo: () -> Unit,
) {
    ArrowPreference(
        title = "${fact.subjectLabel} · ${fact.predicate} · ${fact.objectLabel}",
        summary = stringResource(R.string.project_graph_evidence_line, fact.sourceKind, fact.locator, formatDay(fact.untilAt)),
        onClick = onInfo,
        endActions = {
            Text(
                text = stringResource(R.string.project_graph_remove),
                color = MiuixTheme.colorScheme.error,
                modifier = Modifier.padding(start = 8.dp).clickable { onCloseRequest() },
            )
        },
    )
}

@Composable
private fun GraphFormSheet(
    kind: GraphFormKind?,
    sources: List<com.yuyua.agi.data.graph.GraphSourceView>,
    onDismiss: () -> Unit,
    onAddNode: (String, String, String) -> Unit,
    onAddSource: (String, String, String) -> Unit,
    onAddProposal: (String, String, String, String?, Boolean, String) -> Unit,
) {
    GlassBottomSheet(
        show = kind != null,
        backdrop = currentGlassOverlayBackdrop(),
        title = when (kind) {
            GraphFormKind.NODE -> stringResource(R.string.project_graph_add_node)
            GraphFormKind.SOURCE -> stringResource(R.string.project_graph_add_source)
            GraphFormKind.RELATION -> stringResource(R.string.project_graph_add_relation)
            null -> ""
        },
        onDismissRequest = onDismiss,
    ) { innerPadding ->
        if (kind != null) {
            val kinds = listOf(GraphKinds.TASK, GraphKinds.ROLE, GraphKinds.ARTIFACT)
            val sourceKinds = listOf("decision", "roster", "manifest")
            val predicates = listOf("NEEDS", "OWNER", "USES")
            var kindIndex by remember(kind) { mutableIntStateOf(0) }
            var sourceKindIndex by remember(kind) { mutableIntStateOf(0) }
            var predIndex by remember(kind) { mutableIntStateOf(0) }
            var label by remember(kind) { mutableStateOf("") }
            var aliases by remember(kind) { mutableStateOf("") }
            var locator by remember(kind) { mutableStateOf("") }
            var days by remember(kind) { mutableStateOf("30") }
            var subject by remember(kind) { mutableStateOf("") }
            var objectTerm by remember(kind) { mutableStateOf("") }
            var replace by remember(kind) { mutableStateOf(false) }

            val predicate = predicates[predIndex]
            val expectedSourceKind = when (predicate) {
                "NEEDS" -> "decision"
                "OWNER" -> "roster"
                else -> "manifest"
            }
            val matchingSources = sources.filter { it.kind == expectedSourceKind && it.granted }
            val chosenSource = matchingSources.getOrNull(if (matchingSources.isEmpty()) 0 else sourceKindIndex.mod(matchingSources.size))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(innerPadding)
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (kind) {
                    GraphFormKind.NODE -> {
                        ArrowPreference(
                            title = stringResource(R.string.project_graph_kind_label),
                            summary = kinds[kindIndex],
                            onClick = { kindIndex = (kindIndex + 1) % kinds.size },
                        )
                        SettingsTextField(stringResource(R.string.project_graph_label_input), label, onChange = { label = it })
                        SettingsTextField(stringResource(R.string.project_graph_aliases_input), aliases, onChange = { aliases = it })
                    }
                    GraphFormKind.SOURCE -> {
                        ArrowPreference(
                            title = stringResource(R.string.project_graph_source_picker),
                            summary = sourceKinds[sourceKindIndex],
                            onClick = { sourceKindIndex = (sourceKindIndex + 1) % sourceKinds.size },
                        )
                        SettingsTextField(stringResource(R.string.project_graph_locator_input), locator, onChange = { locator = it })
                        SettingsTextField(stringResource(R.string.project_graph_days_input), days, onChange = { days = it })
                    }
                    GraphFormKind.RELATION -> {
                        ArrowPreference(
                            title = stringResource(R.string.project_graph_predicate_label),
                            summary = predicate,
                            onClick = { predIndex = (predIndex + 1) % predicates.size },
                        )
                        SettingsTextField(stringResource(R.string.project_graph_subject_input), subject, onChange = { subject = it })
                        SettingsTextField(stringResource(R.string.project_graph_object_input), objectTerm, onChange = { objectTerm = it })
                        ArrowPreference(
                            title = stringResource(R.string.project_graph_source_picker),
                            summary = chosenSource?.locator ?: "—",
                            onClick = {
                                if (matchingSources.isNotEmpty()) sourceKindIndex = (sourceKindIndex + 1) % matchingSources.size
                            },
                        )
                        SwitchPreference(
                            title = stringResource(R.string.project_graph_replace_label),
                            checked = replace,
                            onCheckedChange = { replace = it },
                        )
                        SettingsTextField(stringResource(R.string.project_graph_days_input), days, onChange = { days = it })
                    }
                    null -> Unit
                }
                DialogActions(
                    confirmText = stringResource(R.string.project_graph_confirm),
                    confirmEnabled = when (kind) {
                        GraphFormKind.NODE -> label.isNotBlank()
                        GraphFormKind.SOURCE -> locator.isNotBlank()
                        GraphFormKind.RELATION -> subject.isNotBlank() && objectTerm.isNotBlank() && chosenSource != null
                        null -> false
                    },
                    onCancel = onDismiss,
                    onConfirm = {
                        when (kind) {
                            GraphFormKind.NODE -> onAddNode(kinds[kindIndex], label, aliases)
                            GraphFormKind.SOURCE -> onAddSource(sourceKinds[sourceKindIndex], locator, days)
                            GraphFormKind.RELATION -> onAddProposal(subject, predicate, objectTerm, chosenSource?.id, replace, days)
                            null -> Unit
                        }
                        onDismiss()
                    },
                )
            }
        }
    }
}

@Composable
private fun AliasDialogContent(label: String, onSave: (String) -> Unit, onCancel: () -> Unit) {
    var alias by remember(label) { mutableStateOf("") }
    Column {
        SettingsTextField(stringResource(R.string.project_graph_alias_input), alias, onChange = { alias = it })
        DialogActions(
            confirmText = stringResource(R.string.project_graph_confirm),
            confirmEnabled = alias.isNotBlank(),
            onCancel = onCancel,
            onConfirm = { onSave(alias) },
        )
    }
}

private fun formatDay(epochSec: Long): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(epochSec * 1_000L))
