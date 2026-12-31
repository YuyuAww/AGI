package com.yuyua.agi.agent.memory

import android.content.Context
import com.yuyua.agi.data.datastore.SettingsDataStore
import com.yuyua.agi.data.db.AgiDatabase
import com.yuyua.agi.data.memory.MemoryCandidate
import com.yuyua.agi.data.memory.MemoryCommitResult
import com.yuyua.agi.data.memory.MemoryParser
import com.yuyua.agi.data.memory.MemoryReceiptBus
import com.yuyua.agi.data.memory.MemoryRegistry
import com.yuyua.agi.data.memory.MemoryScope
import com.yuyua.agi.data.memory.MemoryService
import com.yuyua.agi.data.memory.MemoryStatus
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * 一轮对话的记忆闸门：先处理用户本人这句话里的显式指令（忘记 → 写入），再按当前项目召回。
 *
 * 读取与写入都只从用户原话与宿主状态出发，模型不参与决定写入哪个范围或是否写入。
 * 记忆关闭时不召回、不写入，但仍执行「忘掉」——关闭读写不等于不能删。
 */
internal object MemoryGate {
    private const val MAX_ENTRIES = 6
    private const val MAX_PROMPT_TOKENS = 600

    suspend fun prepare(
        context: Context,
        conversationId: String?,
        prompt: String,
    ): StructuredMemoryContext {
        val enabled = runCatching { SettingsDataStore.settings().memoryEnabled }.getOrDefault(true)
        val db = AgiDatabase.get(context)
        val projectId = conversationId?.takeIf { it.isNotBlank() }?.let { id ->
            runCatching { db.conversationDao().conversationProjectId(id) }.getOrNull()
        }
        val projects = runCatching {
            db.projectDao().projects().map { MemoryParser.ProjectRef(it.id, it.name) }
        }.getOrDefault(emptyList())
        val parsed = MemoryParser.parse(prompt, projects, projectId)

        // 到期行与超过撤销窗口的旧版本在这里顺手回收；失败不影响本轮。
        runCatching { MemoryService.purge(db) }

        val recorded = mutableListOf<String>()
        val forgotten = mutableListOf<String>()

        parsed.forgets.forEach { request ->
            val key = request.key ?: return@forEach
            val scopes = request.scope?.let(::listOf)
                ?: listOfNotNull(MemoryScope.PERSONAL, projectId?.let(MemoryScope::project))
            val hitScopes = scopes.filter { scope -> MemoryService.hasChain(db, scope, key) }
            scopes.forEach { scope -> MemoryService.forget(db, scope, key) }
            if (hitScopes.isEmpty()) {
                forgotten += "原本就没有记录：${MemoryRegistry.label(key)}"
            } else {
                hitScopes.forEach { scope ->
                    forgotten += "已忘记：${describeScope(scope, projects)} ${MemoryRegistry.label(key)}"
                }
            }
        }
        if (parsed.unresolvedScope) {
            forgotten += "无法确定当前项目，本次未保存"
        }

        if (!enabled) {
            publish(recorded, forgotten)
            return StructuredMemoryContext(enabled = false, forgotten = forgotten)
        }

        // 遗忘会递增 epoch，写入前重新取一次。
        val epoch = MemoryService.epoch(db)
        parsed.writes.forEach { candidate ->
            recorded += commitCandidate(db, candidate, epoch, projects)
        }

        publish(recorded, forgotten)

        val resolved = MemoryService.resolve(db, projectId, overrides = parsed.overrideKeys)
        if (resolved.status == MemoryStatus.DENIED || resolved.status == MemoryStatus.UNAVAILABLE) {
            return StructuredMemoryContext(enabled = true, recorded = recorded, forgotten = forgotten)
        }

        val entries = mutableListOf<StructuredMemoryEntry>()
        var usedTokens = 0
        resolved.entries.forEach { entry ->
            if (entries.size >= MAX_ENTRIES) return@forEach
            val payload = JSONObject()
                .put("key", entry.key)
                .put("value", entry.value)
                .put("scope", describeScope(entry.scope, projects))
                .put("reason", entry.reason)
            val cost = estimateTokens(payload.toString()) + 4
            if (usedTokens + cost > MAX_PROMPT_TOKENS) return@forEach
            usedTokens += cost
            entries += StructuredMemoryEntry(
                key = entry.key,
                value = entry.value,
                scope = describeScope(entry.scope, projects),
                reason = entry.reason,
            )
        }
        return StructuredMemoryContext(
            enabled = true,
            entries = entries,
            recorded = recorded,
            forgotten = forgotten,
        )
    }

    private fun publish(recorded: List<String>, forgotten: List<String>) {
        MemoryReceiptBus.publish(recorded + forgotten)
    }

    private suspend fun commitCandidate(
        db: AgiDatabase,
        candidate: MemoryCandidate,
        epoch: Int,
        projects: List<MemoryParser.ProjectRef>,
    ): String {
        val previousId = MemoryService.currentId(db, candidate.scope, candidate.key)
        val previousValue = MemoryService.currentValue(db, candidate.scope, candidate.key)
        val result = MemoryService.commit(
            db = db,
            candidate = candidate,
            expectedId = previousId,
            requestId = UUID.randomUUID().toString(),
            epoch = epoch,
        )
        val label = MemoryRegistry.label(candidate.key)
        val scopeLabel = describeScope(candidate.scope, projects)
        return when (result) {
            is MemoryCommitResult.Saved -> {
                val next = MemoryRegistry.valueLabel(candidate.key, result.value)
                if (result.unchanged || previousValue == result.value) {
                    "已记录（未变化）：$scopeLabel $label = $next"
                } else if (previousValue != null) {
                    "已更新：$scopeLabel $label ${MemoryRegistry.valueLabel(candidate.key, previousValue)} → $next"
                } else {
                    "已记录：$scopeLabel $label = $next"
                }
            }
            MemoryCommitResult.Stale -> "记忆已被其他操作改动，本次未保存：$scopeLabel $label"
            MemoryCommitResult.Invalid -> "无法识别的记忆请求，本次未保存：$label"
            MemoryCommitResult.Denied -> "记忆已关闭，本次未保存：$scopeLabel $label"
            MemoryCommitResult.Unavailable -> "记忆暂时不可用，本次未保存：$scopeLabel $label"
        }
    }

    private fun describeScope(scope: String, projects: List<MemoryParser.ProjectRef>): String {
        if (scope == MemoryScope.PERSONAL) return "个人默认"
        val projectId = MemoryScope.projectId(scope)
        val name = projects.firstOrNull { it.id == projectId }?.name
        return name?.takeIf { it.isNotBlank() } ?: "当前项目"
    }

    /** 粗估 token：CJK 字符按 1 个计，其余按 4 字符 1 个计。 */
    private fun estimateTokens(text: String): Int {
        var cjk = 0
        var other = 0
        text.forEach { ch ->
            if (ch.code >= 0x2E80) cjk++ else other++
        }
        return cjk + (other + 3) / 4
    }
}
