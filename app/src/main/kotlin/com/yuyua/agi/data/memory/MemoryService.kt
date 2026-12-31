package com.yuyua.agi.data.memory

import androidx.room.withTransaction
import com.yuyua.agi.data.db.AgiDatabase
import com.yuyua.agi.data.db.MemoryItemEntity
import com.yuyua.agi.data.db.MemoryReceiptEntity
import java.security.MessageDigest
import java.util.UUID

/**
 * 结构化偏好记忆的唯一入口：读取、写入、纠正、遗忘都走这里。
 *
 * 约定：单机单用户，owner 固定为 [OWNER]；作用域只有个人默认 `u` 与项目 `p:<对话分组 ID>`；
 * 删除（忘记）递增 epoch，使删除前创建的后台请求提交时得到 STALE。
 */
internal object MemoryService {
    const val OWNER = "local"

    suspend fun epoch(db: AgiDatabase): Int = db.memoryDao().epoch(OWNER) ?: 0

    suspend fun resolve(
        db: AgiDatabase,
        projectId: String?,
        overrides: Set<String> = emptySet(),
        now: Long = System.currentTimeMillis(),
    ): MemoryResolveResult = try {
        val project = projectId?.takeIf { it.isNotBlank() }?.let(MemoryScope::project)
        val rows = db.memoryDao().resolvable(OWNER, project, now)
        val picked = LinkedHashMap<String, MemoryEntry>()
        rows.forEach { row ->
            if (row.key in overrides || picked.containsKey(row.key)) return@forEach
            picked[row.key] = MemoryEntry(
                id = row.id,
                key = row.key,
                value = row.value,
                scope = row.scope,
                reason = if (row.scope == project) "project_override" else "personal_default",
            )
        }
        MemoryResolveResult(
            status = if (picked.isEmpty()) MemoryStatus.MISS else MemoryStatus.HIT,
            entries = picked.values.toList(),
        )
    } catch (_: Exception) {
        MemoryResolveResult(MemoryStatus.UNAVAILABLE)
    }

    /** 当前 active 行的 ID，供写接口做 expected_id 乐观并发校验。 */
    suspend fun currentId(db: AgiDatabase, scope: String, key: String): String? =
        db.memoryDao().activeItem(OWNER, scope, key)?.id

    /** 当前 active 行的值（含已过期行），只用于回执里的「旧值 → 新值」。 */
    suspend fun currentValue(db: AgiDatabase, scope: String, key: String): String? =
        db.memoryDao().activeItem(OWNER, scope, key)?.value

    suspend fun commit(
        db: AgiDatabase,
        candidate: MemoryCandidate,
        expectedId: String?,
        requestId: String,
        epoch: Int,
        now: Long = System.currentTimeMillis(),
    ): MemoryCommitResult {
        val spec = MemoryRegistry.spec(candidate.key) ?: return MemoryCommitResult.Invalid
        val value = MemoryRegistry.normalize(candidate.key, candidate.value) ?: return MemoryCommitResult.Invalid
        if (!MemoryScope.valid(candidate.scope)) return MemoryCommitResult.Invalid
        if (MemoryScope.isProject(candidate.scope) && !spec.projectScoped) return MemoryCommitResult.Invalid
        return try {
            db.withTransaction {
                val dao = db.memoryDao()
                dao.ensureOwner(OWNER)
                val currentEpoch = dao.epoch(OWNER) ?: 0
                if (epoch != currentEpoch) return@withTransaction MemoryCommitResult.Stale

                val receipt = dao.receipt(OWNER, requestId)
                if (receipt != null) {
                    val item = dao.itemById(OWNER, receipt.resultId)
                    return@withTransaction MemoryCommitResult.Saved(
                        id = receipt.resultId,
                        key = item?.key ?: candidate.key,
                        scope = item?.scope ?: candidate.scope,
                        value = item?.value ?: value,
                        unchanged = true,
                    )
                }

                val current = dao.activeItem(OWNER, candidate.scope, candidate.key)
                if (current?.id != expectedId) return@withTransaction MemoryCommitResult.Stale
                if (current != null && current.value == value && current.expiresAt > now) {
                    dao.upsertReceipt(MemoryReceiptEntity(OWNER, requestId, currentEpoch, current.id))
                    return@withTransaction MemoryCommitResult.Saved(
                        id = current.id,
                        key = current.key,
                        scope = current.scope,
                        value = current.value,
                        unchanged = true,
                    )
                }

                val id = "m_" + UUID.randomUUID().toString()
                if (current != null) dao.supersede(OWNER, current.id, now)
                dao.upsertItem(
                    MemoryItemEntity(
                        id = id,
                        owner = OWNER,
                        scope = candidate.scope,
                        key = candidate.key,
                        value = value,
                        rev = (current?.rev ?: 0) + 1,
                        state = MemoryItemEntity.STATE_ACTIVE,
                        activeSlot = candidate.key,
                        sourceRef = sourceRef(candidate.evidence),
                        createdAt = now,
                        expiresAt = now + MemoryRegistry.ttlMillis(candidate.key),
                    ),
                )
                dao.upsertReceipt(MemoryReceiptEntity(OWNER, requestId, currentEpoch, id))
                MemoryCommitResult.Saved(id, candidate.key, candidate.scope, value, unchanged = false)
            }
        } catch (_: Exception) {
            MemoryCommitResult.Unavailable
        }
    }

    suspend fun list(db: AgiDatabase, now: Long = System.currentTimeMillis()): List<MemoryItem> =
        db.memoryDao().activeItems(OWNER).map { it.toItem(now) }

    /**
     * 忘记一条：递增 epoch、删除整条版本链与全部回执，提交后新的读取立即不再命中。
     * 返回该槽位原本是否存在记录；不存在也照样递增 epoch，但回执据此决定措辞。
     */
    suspend fun forget(db: AgiDatabase, scope: String, key: String): Boolean = try {
        db.withTransaction {
            val dao = db.memoryDao()
            dao.ensureOwner(OWNER)
            val existed = dao.chain(OWNER, scope, key).isNotEmpty()
            dao.bumpEpoch(OWNER)
            dao.deleteChain(OWNER, scope, key)
            dao.deleteAllReceipts(OWNER)
            existed
        }
    } catch (_: Exception) {
        false
    }

    /** 该槽位是否还有记录（含过期行与历史版本），供回执判断措辞。 */
    suspend fun hasChain(db: AgiDatabase, scope: String, key: String): Boolean =
        runCatching { db.memoryDao().chain(OWNER, scope, key).isNotEmpty() }.getOrDefault(false)

    /** 撤销窗口：被覆盖的旧版本保留 7 天，过期后清理。 */
    const val UNDO_WINDOW_MS = 7L * 24 * 60 * 60 * 1000

    /**
     * 异步清理：删掉已到期行（到期即不再命中，这里只是回收）与超过撤销窗口的旧版本，
     * 并清掉指向已删除条目的回执。任何失败都不影响读取路径。
     */
    suspend fun purge(db: AgiDatabase, now: Long = System.currentTimeMillis()): Boolean = try {
        db.withTransaction {
            val dao = db.memoryDao()
            dao.deleteExpired(OWNER, now)
            dao.deleteSupersededBefore(OWNER, now - UNDO_WINDOW_MS)
            dao.deleteOrphanReceipts(OWNER)
        }
        true
    } catch (_: Exception) {
        false
    }

    /** 忘记全部。 */
    suspend fun forgetAll(db: AgiDatabase): Boolean = try {
        db.withTransaction {
            val dao = db.memoryDao()
            dao.ensureOwner(OWNER)
            dao.bumpEpoch(OWNER)
            dao.deleteAllItems(OWNER)
            dao.deleteAllReceipts(OWNER)
            true
        }
    } catch (_: Exception) {
        false
    }

    private fun MemoryItemEntity.toItem(now: Long): MemoryItem = MemoryItem(
        id = id,
        scope = scope,
        key = key,
        value = value,
        rev = rev,
        sourceRef = sourceRef,
        createdAtMs = createdAt,
        expiresAtMs = expiresAt,
        expired = expiresAt <= now,
    )

    /** 来源只保存可撤销的本地引用，不保存用户原话。 */
    private fun sourceRef(evidence: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(evidence.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        return "user_utterance:" + hex.take(16)
    }
}
