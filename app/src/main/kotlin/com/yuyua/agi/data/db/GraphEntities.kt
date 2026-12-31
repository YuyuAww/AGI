package com.yuyua.agi.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(tableName = "graph_space", primaryKeys = ["owner", "project"])
internal data class GraphSpaceEntity(
    val owner: String,
    val project: String,
    val epoch: Long,
    val rev: Long,
)

@Entity(
    tableName = "graph_node",
    primaryKeys = ["owner", "project", "nid"],
    foreignKeys = [
        ForeignKey(
            entity = GraphSpaceEntity::class,
            parentColumns = ["owner", "project"],
            childColumns = ["owner", "project"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["owner", "project", "nid", "kind"], unique = true),
    ],
)
internal data class GraphNodeEntity(
    val owner: String,
    val project: String,
    val nid: String,
    val kind: String,
    val label: String,
)

@Entity(
    tableName = "graph_alias",
    primaryKeys = ["owner", "project", "term", "nid"],
    foreignKeys = [
        ForeignKey(
            entity = GraphNodeEntity::class,
            parentColumns = ["owner", "project", "nid"],
            childColumns = ["owner", "project", "nid"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["owner", "project", "nid"]),
    ],
)
internal data class GraphAliasEntity(
    val owner: String,
    val project: String,
    val term: String,
    val nid: String,
)

@Entity(
    tableName = "graph_source",
    primaryKeys = ["owner", "project", "sid"],
    foreignKeys = [
        ForeignKey(
            entity = GraphSpaceEntity::class,
            parentColumns = ["owner", "project"],
            childColumns = ["owner", "project"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
internal data class GraphSourceEntity(
    val owner: String,
    val project: String,
    val sid: String,
    val kind: String,
    val locator: String,
    @ColumnInfo(name = "expires_at") val expiresAt: Long,
    val granted: Boolean,
)

@Entity(
    tableName = "graph_fact",
    primaryKeys = ["owner", "project", "fid"],
    foreignKeys = [
        ForeignKey(
            entity = GraphNodeEntity::class,
            parentColumns = ["owner", "project", "nid", "kind"],
            childColumns = ["owner", "project", "sub", "sk"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = GraphNodeEntity::class,
            parentColumns = ["owner", "project", "nid", "kind"],
            childColumns = ["owner", "project", "obj", "ok"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = GraphSourceEntity::class,
            parentColumns = ["owner", "project", "sid"],
            childColumns = ["owner", "project", "sid"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["owner", "project", "sub", "sk"]),
        Index(value = ["owner", "project", "obj", "ok"]),
        Index(value = ["owner", "project", "sid"]),
        Index(value = ["owner", "project", "sub", "pred", "slot"], unique = true),
        Index(value = ["owner", "project", "sub", "pred", "closed"]),
        Index(value = ["owner", "project", "obj", "pred", "closed"]),
        Index(value = ["owner", "project", "until_ts"]),
    ],
)
internal data class GraphFactEntity(
    val owner: String,
    val project: String,
    val fid: String,
    val sub: String,
    val sk: String,
    val pred: String,
    val obj: String,
    val ok: String,
    val sid: String,
    val since: Long,
    @ColumnInfo(name = "until_ts") val untilTs: Long,
    val closed: Long?,
    /**
     * 开放行中 OWNER 固定为 ""，集合关系为 obj；关闭后为 NULL。
     * 用普通可空列实现 OWNER 单值槽位，避免 Room 无法声明的表达式索引。
     */
    val slot: String?,
)

@Entity(
    tableName = "graph_receipt",
    primaryKeys = ["owner", "project", "rid"],
    foreignKeys = [
        ForeignKey(
            entity = GraphFactEntity::class,
            parentColumns = ["owner", "project", "fid"],
            childColumns = ["owner", "project", "fid"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["owner", "project", "fid"]),
    ],
)
internal data class GraphReceiptEntity(
    val owner: String,
    val project: String,
    val rid: String,
    val digest: String,
    val fid: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

@Entity(
    tableName = "graph_proposal",
    primaryKeys = ["owner", "project", "proposal_id"],
    foreignKeys = [
        ForeignKey(
            entity = GraphSourceEntity::class,
            parentColumns = ["owner", "project", "sid"],
            childColumns = ["owner", "project", "sid"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["owner", "project", "sid"]),
        Index(value = ["owner", "project", "status"]),
    ],
)
internal data class GraphProposalEntity(
    val owner: String,
    val project: String,
    @ColumnInfo(name = "proposal_id") val proposalId: String,
    val digest: String,
    val rid: String,
    val sub: String,
    val pred: String,
    val obj: String,
    val sid: String,
    @ColumnInfo(name = "until_ts") val untilTs: Long,
    @ColumnInfo(name = "replace_existing") val replaceExisting: Boolean,
    @ColumnInfo(name = "expected_epoch") val expectedEpoch: Long,
    @ColumnInfo(name = "expected_rev") val expectedRev: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "expires_at") val expiresAt: Long,
    val status: String,
    @ColumnInfo(name = "committed_fid") val committedFid: String?,
) {
    companion object {
        const val STATUS_PENDING = "PENDING"
        const val STATUS_COMMITTED = "COMMITTED"
        const val STATUS_CANCELLED = "CANCELLED"
    }
}
