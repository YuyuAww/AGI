package com.yuyua.agi.ui.state

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yuyua.agi.data.datastore.SettingsDataStore
import com.yuyua.agi.data.db.AgiDatabase
import com.yuyua.agi.data.memory.MemoryCandidate
import com.yuyua.agi.data.memory.MemoryCommitResult
import com.yuyua.agi.data.memory.MemoryRegistry
import com.yuyua.agi.data.memory.MemoryScope
import com.yuyua.agi.data.memory.MemoryService
import com.yuyua.agi.ui.model.StructuredMemoryItemUi
import com.yuyua.agi.ui.model.StructuredMemoryUiState
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 结构化记忆管理页的状态与动作：列出、改值、删除、总开关。 */
internal class StructuredMemoryStore(
    context: Context,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext

    var state by mutableStateOf(StructuredMemoryUiState())
        private set

    fun refresh() {
        scope.launch { load() }
    }

    fun setEnabled(enabled: Boolean) {
        scope.launch {
            withContext(Dispatchers.IO) { SettingsDataStore.setMemoryEnabled(enabled) }
            load()
        }
    }

    fun cycleValue(item: StructuredMemoryItemUi) {
        val options = item.options
        if (options.isEmpty()) return
        val index = options.indexOfFirst { it.first == item.value }
        val next = options[(index + 1).mod(options.size)].first
        scope.launch {
            val notice = withContext(Dispatchers.IO) {
                val db = AgiDatabase.get(appContext)
                val epoch = MemoryService.epoch(db)
                val expected = MemoryService.currentId(db, item.scope, item.key)
                val result = MemoryService.commit(
                    db = db,
                    candidate = MemoryCandidate(item.key, item.scope, next, "ui_edit"),
                    expectedId = expected,
                    requestId = UUID.randomUUID().toString(),
                    epoch = epoch,
                )
                when (result) {
                    is MemoryCommitResult.Saved ->
                        "已改为 ${MemoryRegistry.valueLabel(item.key, result.value)}"
                    MemoryCommitResult.Stale -> "这条记忆已被其他操作改动，请刷新后再试"
                    MemoryCommitResult.Invalid -> "这个值不被允许"
                    MemoryCommitResult.Denied -> "记忆已关闭，未保存"
                    MemoryCommitResult.Unavailable -> "存储暂时不可用，未保存"
                }
            }
            load(notice)
        }
    }

    fun forget(item: StructuredMemoryItemUi) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                MemoryService.forget(AgiDatabase.get(appContext), item.scope, item.key)
            }
            load(if (ok) "已忘记：${item.scopeLabel} · ${item.keyLabel}" else "删除失败，请重试")
        }
    }

    fun forgetAll() {
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                MemoryService.forgetAll(AgiDatabase.get(appContext))
            }
            load(if (ok) "已清空全部记忆" else "清空失败，请重试")
        }
    }

    fun dismissNotice() {
        state = state.copy(notice = null)
    }

    private suspend fun load(notice: String? = null) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val db = AgiDatabase.get(appContext)
                val enabled = SettingsDataStore.settings().memoryEnabled
                val projectNames = db.projectDao().projects().associate { it.id to it.name }
                val items = MemoryService.list(db).map { item ->
                    val spec = MemoryRegistry.spec(item.key)
                    StructuredMemoryItemUi(
                        id = item.id,
                        scope = item.scope,
                        scopeLabel = scopeLabel(item.scope, projectNames),
                        key = item.key,
                        keyLabel = MemoryRegistry.label(item.key),
                        value = item.value,
                        valueLabel = MemoryRegistry.valueLabel(item.key, item.value),
                        options = spec?.values.orEmpty().map { it to MemoryRegistry.valueLabel(item.key, it) },
                        expiresAtMs = item.expiresAtMs,
                        expired = item.expired,
                    )
                }
                StructuredMemoryUiState(loading = false, enabled = enabled, items = items, notice = notice)
            }
        }
        state = loaded.getOrElse {
            state.copy(loading = false, notice = notice ?: "记忆暂时无法读取")
        }
    }

    private fun scopeLabel(scope: String, projectNames: Map<String, String>): String {
        if (scope == MemoryScope.PERSONAL) return "个人默认"
        val name = MemoryScope.projectId(scope)?.let { projectNames[it] }
        return name?.takeIf { it.isNotBlank() } ?: "当前项目"
    }
}
