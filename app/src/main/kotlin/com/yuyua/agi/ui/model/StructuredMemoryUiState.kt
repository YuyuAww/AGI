package com.yuyua.agi.ui.model

import androidx.compose.runtime.Immutable

/** 一条结构化偏好记录的管理页投影。 */
@Immutable
internal data class StructuredMemoryItemUi(
    val id: String,
    val scope: String,
    val scopeLabel: String,
    val key: String,
    val keyLabel: String,
    val value: String,
    val valueLabel: String,
    /** 该键允许的取值与显示名，按注册表顺序。 */
    val options: List<Pair<String, String>>,
    val expiresAtMs: Long,
    val expired: Boolean,
)

@Immutable
internal data class StructuredMemoryUiState(
    val loading: Boolean = true,
    val enabled: Boolean = true,
    val items: List<StructuredMemoryItemUi> = emptyList(),
    val notice: String? = null,
)
