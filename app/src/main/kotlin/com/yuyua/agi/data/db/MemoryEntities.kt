package com.yuyua.agi.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 记忆空间与失效代数。删除（忘记）一次就递增一次 epoch，让删除前创建的后台请求提交时被拒绝。
 */
@Entity(tableName = "memory_owners")
internal data class MemoryOwnerEntity(
    @PrimaryKey val owner: String,
    val epoch: Int = 0,
)

/**
 * 一条结构化偏好及其版本链。
 *
 * 同一 (owner, scope, key) 只允许一条 active：`active_slot` 在 active 时等于 key、在 superseded 时为 NULL，
 * 由唯一索引兜底（SQLite 的唯一索引不约束多个 NULL）。过期由 `expires_at` 判定，过期行仍是 active。
 */
@Entity(
    tableName = "memory_items",
    indices = [
        Index(value = ["owner", "scope", "active_slot"], unique = true),
        Index(value = ["owner", "expires_at"]),
    ],
)
internal data class MemoryItemEntity(
    @PrimaryKey val id: String,
    val owner: String,
    val scope: String,
    val key: String,
    val value: String,
    val rev: Int,
    /** active 或 superseded。 */
    val state: String,
    @ColumnInfo(name = "active_slot") val activeSlot: String?,
    @ColumnInfo(name = "source_ref") val sourceRef: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "expires_at") val expiresAt: Long,
    @ColumnInfo(name = "superseded_at") val supersededAt: Long? = null,
) {
    companion object {
        const val STATE_ACTIVE = "active"
        const val STATE_SUPERSEDED = "superseded"
    }
}

/** 同一次提交的重试凭据：只记请求号与结果 ID，不保存原话与值。 */
@Entity(tableName = "memory_receipts", primaryKeys = ["owner", "request_id"])
internal data class MemoryReceiptEntity(
    val owner: String,
    @ColumnInfo(name = "request_id") val requestId: String,
    val epoch: Int,
    @ColumnInfo(name = "result_id") val resultId: String,
)
