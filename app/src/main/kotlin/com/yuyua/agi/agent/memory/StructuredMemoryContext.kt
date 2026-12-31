package com.yuyua.agi.agent.memory

/** 本轮注入给模型的一条已批准偏好：值 + 范围标签 + 选用原因。 */
internal data class StructuredMemoryEntry(
    val key: String,
    val value: String,
    val scope: String,
    val reason: String,
)

/**
 * 一轮请求的结构化记忆上下文：本轮召回到的偏好、本轮写入/遗忘的回执。
 *
 * 只有数据，没有指令；渲染与预算在 [com.yuyua.agi.agent.model.AgentPromptBuilder] 完成。
 */
internal data class StructuredMemoryContext(
    val enabled: Boolean,
    val entries: List<StructuredMemoryEntry> = emptyList(),
    val recorded: List<String> = emptyList(),
    val forgotten: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = entries.isEmpty() && recorded.isEmpty() && forgotten.isEmpty()

    companion object {
        val DISABLED = StructuredMemoryContext(enabled = false)
    }
}
