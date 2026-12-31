package com.yuyua.agi.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert

@Dao
internal interface MemoryDao {
    @Query("SELECT epoch FROM memory_owners WHERE owner = :owner")
    suspend fun epoch(owner: String): Int?

    @Query("INSERT OR IGNORE INTO memory_owners(owner, epoch) VALUES(:owner, 0)")
    suspend fun ensureOwner(owner: String)

    @Query("UPDATE memory_owners SET epoch = epoch + 1 WHERE owner = :owner")
    suspend fun bumpEpoch(owner: String)

    @Query(
        "SELECT * FROM memory_items " +
            "WHERE owner = :owner AND scope = :scope AND key = :key AND state = 'active' LIMIT 1",
    )
    suspend fun activeItem(owner: String, scope: String, key: String): MemoryItemEntity?

    @Query("SELECT * FROM memory_items WHERE owner = :owner AND id = :id LIMIT 1")
    suspend fun itemById(owner: String, id: String): MemoryItemEntity?

    /** 可召回行：当前有效、未过期、只含个人级与给定项目级。project 为 NULL 时只命中个人级。 */
    @Query(
        "SELECT * FROM memory_items " +
            "WHERE owner = :owner AND state = 'active' AND expires_at > :now " +
            "AND (scope = 'u' OR scope = :project) " +
            "ORDER BY CASE WHEN scope = :project THEN 0 ELSE 1 END, created_at DESC",
    )
    suspend fun resolvable(owner: String, project: String?, now: Long): List<MemoryItemEntity>

    @Query("SELECT * FROM memory_items WHERE owner = :owner AND state = 'active' ORDER BY key, scope")
    suspend fun activeItems(owner: String): List<MemoryItemEntity>

    @Query("SELECT * FROM memory_items WHERE owner = :owner AND scope = :scope AND key = :key ORDER BY rev")
    suspend fun chain(owner: String, scope: String, key: String): List<MemoryItemEntity>

    @Upsert
    suspend fun upsertItem(entity: MemoryItemEntity)

    @Query(
        "UPDATE memory_items SET state = 'superseded', active_slot = NULL, superseded_at = :at " +
            "WHERE owner = :owner AND id = :id AND state = 'active'",
    )
    suspend fun supersede(owner: String, id: String, at: Long)

    @Query("DELETE FROM memory_items WHERE owner = :owner AND scope = :scope AND key = :key")
    suspend fun deleteChain(owner: String, scope: String, key: String)

    @Query("DELETE FROM memory_items WHERE owner = :owner")
    suspend fun deleteAllItems(owner: String)

    @Query("SELECT * FROM memory_receipts WHERE owner = :owner AND request_id = :requestId LIMIT 1")
    suspend fun receipt(owner: String, requestId: String): MemoryReceiptEntity?

    @Upsert
    suspend fun upsertReceipt(entity: MemoryReceiptEntity)

    @Query("DELETE FROM memory_receipts WHERE owner = :owner")
    suspend fun deleteAllReceipts(owner: String)

    /** 清理过期行：到期即不再命中，这里异步把整行删掉（含其回执）。 */
    @Query("DELETE FROM memory_items WHERE owner = :owner AND expires_at <= :now")
    suspend fun deleteExpired(owner: String, now: Long): Int

    /** 清理超过撤销窗口的旧版本：superseded 行只保留最近 [cutoff] 之后的。 */
    @Query(
        "DELETE FROM memory_items WHERE owner = :owner AND state = 'superseded' " +
            "AND superseded_at IS NOT NULL AND superseded_at < :cutoff",
    )
    suspend fun deleteSupersededBefore(owner: String, cutoff: Long): Int

    /** 指向已不存在条目的回执一并清掉。 */
    @Query("DELETE FROM memory_receipts WHERE owner = :owner AND result_id NOT IN (SELECT id FROM memory_items WHERE owner = :owner)")
    suspend fun deleteOrphanReceipts(owner: String): Int
}
