package com.yuyua.agi.data.memory

/** 作用域：`u` 是该空间内的个人默认；`p:<项目 ID>` 是对话分组（项目）级。 */
internal object MemoryScope {
    const val PERSONAL = "u"
    private const val PROJECT_PREFIX = "p:"

    fun project(projectId: String): String = PROJECT_PREFIX + projectId

    fun projectId(scope: String): String? =
        if (scope.startsWith(PROJECT_PREFIX)) scope.removePrefix(PROJECT_PREFIX).takeIf { it.isNotEmpty() } else null

    fun isProject(scope: String): Boolean = projectId(scope) != null

    fun valid(scope: String): Boolean = scope == PERSONAL || isProject(scope)
}

internal data class MemoryItem(
    val id: String,
    val scope: String,
    val key: String,
    val value: String,
    val rev: Int,
    val sourceRef: String,
    val createdAtMs: Long,
    val expiresAtMs: Long,
    val expired: Boolean,
)

/** 从用户本人一句话里提取出的写入候选。 */
internal data class MemoryCandidate(
    val key: String,
    val scope: String,
    val value: String,
    val evidence: String,
)

internal sealed interface MemoryCommitResult {
    data class Saved(
        val id: String,
        val key: String,
        val scope: String,
        val value: String,
        val unchanged: Boolean,
    ) : MemoryCommitResult

    /** 版本或失效代数已变，候选作废，调用方须重新读取。 */
    data object Stale : MemoryCommitResult

    /** 隐身、关闭或策略禁止。 */
    data object Denied : MemoryCommitResult

    /** 键、值或作用域不合法。 */
    data object Invalid : MemoryCommitResult

    /** 存储不可用。 */
    data object Unavailable : MemoryCommitResult
}

internal data class MemoryEntry(
    val id: String,
    val key: String,
    val value: String,
    val scope: String,
    val reason: String,
)

internal enum class MemoryStatus { HIT, MISS, DENIED, STALE, UNAVAILABLE }

internal data class MemoryResolveResult(
    val status: MemoryStatus,
    val entries: List<MemoryEntry> = emptyList(),
)
