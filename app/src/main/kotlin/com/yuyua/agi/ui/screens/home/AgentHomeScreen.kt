package com.yuyua.agi.ui.screens.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.yuyua.agi.R
import com.yuyua.agi.ui.components.chat.AgentChatBody
import com.yuyua.agi.ui.components.chat.AgentConversationLoadState
import com.yuyua.agi.ui.components.chat.LocalCompactionHistorySummaries
import com.yuyua.agi.ui.components.chat.extractCompactionHistoryIndex
import com.yuyua.agi.ui.components.LocalRoleplayChat
import com.yuyua.agi.ui.components.LocalAgentBrowserSession
import com.yuyua.agi.agent.browser.BrowserSessionRegistry
import com.yuyua.agi.ui.model.AgentChatHomeUiState
import com.yuyua.agi.ui.model.ConversationHistoryLoadState
import com.yuyua.agi.ui.model.AgentHomeAction
import com.yuyua.agi.ui.model.AgentModelPickerUiState
import com.yuyua.agi.ui.model.UserMessageUi
import com.yuyua.agi.ui.model.roleplayChatUi

/**
 * AgentChatHome：首屏为聊天主舞台。
 *
 * 顶部入口统一由 [com.yuyua.agi.ui.app.AgentAppShell] 提供，
 * 本 Screen 只负责消息流、Run trace、工具摘要和底部输入框。
 */
@Composable
internal fun AgentHomeScreen(
    state: AgentChatHomeUiState,
    modelPickerState: AgentModelPickerUiState,
    conversationKey: String?,
    onAction: (AgentHomeAction) -> Unit,
    isLoadingConversation: Boolean = false,
    conversationLoadFailed: Boolean = false,
    historyLoadState: ConversationHistoryLoadState = ConversationHistoryLoadState.Idle,
    isDrawerOpen: Boolean = false,
    isBranching: Boolean = false,
    topInset: Dp = 0.dp,
    onBrowserCompanionVisibilityChanged: (Boolean) -> Unit = {},
    emptyContent: (@Composable (Modifier) -> Unit)? = null,
    inputPlaceholderOverride: String? = null,
    modifier: Modifier = Modifier,
) {
    if (!state.isConversationLoaded) {
        AgentConversationLoadState(
            isLoading = isLoadingConversation,
            failed = conversationLoadFailed,
            onRetry = { onAction(AgentHomeAction.RetryConversationLoad) },
            modifier = modifier,
        )
    } else {
        val browser = remember(conversationKey) {
            BrowserSessionRegistry.get(conversationKey ?: BrowserSessionRegistry.MANUAL_SESSION_KEY)
        }
        val compactionHistorySummaries = remember(state.history) {
            extractCompactionHistoryIndex(state.history)
        }
        val resolvedPlaceholder = inputPlaceholderOverride
        CompositionLocalProvider(
            LocalRoleplayChat provides state.roleplayChatUi(),
            LocalAgentBrowserSession provides browser,
            LocalCompactionHistorySummaries provides compactionHistorySummaries,
        ) {
            AgentChatBody(
                conversationKey = conversationKey,
                messages = state.messages,
                modelPickerState = modelPickerState,
                topInset = topInset,
                isCompacting = state.isCompacting,
                isBranching = isBranching,
                input = state.input,
                isStreaming = state.isStreaming,
                reasoningEffort = state.reasoningEffort,
                availableReasoningEfforts = state.availableReasoningEfforts,
                pendingImages = state.pendingImages,
                pendingFileReferences = state.pendingFileReferences,
                queuedMessages = state.queuedMessages,
                inputSyncVersion = state.inputSyncVersion,
                focusInputOnSync = state.focusInputOnSync,
                messageEdit = state.messageEdit,
                onReasoningEffortChange = { onAction(AgentHomeAction.ReasoningEffortChanged(it)) },
                onCompactContext = { onAction(AgentHomeAction.CompactContext) },
                canCompactContext = state.canCompactContext,
                onModelSelected = { onAction(AgentHomeAction.ModelSelected(it)) },
                onSubmit = { text -> onAction(AgentHomeAction.SubmitMessage(text)) },
                onInterruptAndSubmit = { text -> onAction(AgentHomeAction.InterruptAndSubmitMessage(text)) },
                onSteerQueuedMessage = { id -> onAction(AgentHomeAction.SteerQueuedMessage(id)) },
                onRecallQueuedMessage = { id, draft -> onAction(AgentHomeAction.RecallQueuedMessage(id, draft)) },
                onRemoveQueuedMessage = { id -> onAction(AgentHomeAction.RemoveQueuedMessage(id)) },
                onStop = { onAction(AgentHomeAction.StopRun) },
                onAttachImage = { uri -> onAction(AgentHomeAction.ImageAttached(uri)) },
                onRemoveImage = { id -> onAction(AgentHomeAction.RemoveImage(id)) },
                onAttachFiles = { uris -> onAction(AgentHomeAction.FilesAttached(uris)) },
                onAttachFolder = { uri -> onAction(AgentHomeAction.FolderAttached(uri)) },
                onAttachFilePath = { path -> onAction(AgentHomeAction.FilePathAttached(path)) },
                onRemoveFileReference = { id -> onAction(AgentHomeAction.RemoveFileReference(id)) },
                onEditMessage = { id -> onAction(AgentHomeAction.EditMessage(id)) },
                onCancelMessageEdit = { onAction(AgentHomeAction.CancelMessageEdit) },
                onDeleteMessage = { id -> onAction(AgentHomeAction.DeleteMessage(id)) },
                onRegenerateMessage = { id -> onAction(AgentHomeAction.RegenerateMessage(id)) },
                onBranchMessage = { id ->
                    conversationKey?.let { onAction(AgentHomeAction.BranchConversation(it, id)) }
                },
                onSelectReplyCandidate = { id, index -> onAction(AgentHomeAction.SelectReplyCandidate(id, index)) },
                onSuggestionClick = { prompt ->
                    onAction(AgentHomeAction.SubmitMessage(prompt))
                },
                onRunTraceClick = { onAction(AgentHomeAction.ExpandRunTrace) },
                onOpenBrowser = { onAction(AgentHomeAction.OpenBrowser) },
                onBrowserCompanionVisibilityChanged = onBrowserCompanionVisibilityChanged,
                hasEarlierMessages = state.hasEarlierMessages,
                messageStartIndex = state.messageStartIndex,
                earlierStatsPrefix = state.earlierStatsPrefix,
                liveTurnUsage = state.liveTurnUsage,
                historyLoadState = historyLoadState,
                onLoadEarlierMessages = { onAction(AgentHomeAction.LoadEarlierMessages) },
                onHistoryViewportChanged = { onAction(AgentHomeAction.HistoryViewportChanged(it)) },
                isDrawerOpen = isDrawerOpen,
                emptyContent = emptyContent,
                inputPlaceholderOverride = resolvedPlaceholder,
                composerState = state.composerState,
                composerCallbacks = state.composerCallbacks,
                modifier = modifier,
            )
        }
    }
}
