package com.yuyua.agi.data.model

import kotlinx.serialization.Serializable

/**
 * 图谱三个独立开关：运行时查询、显式确认写入、模型建议候选。
 * 关闭任一开关都不影响管理页查看（管理快照）、撤回与遗忘。
 */
@Serializable
internal data class GraphSettings(
    val graphRead: Boolean = true,
    val graphWrite: Boolean = false,
    val graphSuggest: Boolean = false,
)
