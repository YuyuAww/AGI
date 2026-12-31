package com.yuyua.agi.ui.screens.memory

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yuyua.agi.R
import com.yuyua.agi.ui.components.ScaffoldPage
import com.yuyua.agi.ui.model.StructuredMemoryItemUi
import com.yuyua.agi.ui.model.StructuredMemoryUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 结构化偏好记忆的管理页：总开关、逐条改值、逐条忘记、清空。 */
@Composable
internal fun StructuredMemoryScreen(
    state: StructuredMemoryUiState,
    onBack: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onCycleValue: (StructuredMemoryItemUi) -> Unit,
    onForget: (StructuredMemoryItemUi) -> Unit,
    onForgetAll: () -> Unit,
    onDismissNotice: () -> Unit,
) {
    // 清空不可撤销，第一次点击只进入确认态，再点一次才真正执行。
    var confirmingClear by remember { mutableStateOf(false) }
    ScaffoldPage(
        title = stringResource(R.string.route_memory),
        onBack = onBack,
    ) {
        if (state.notice != null) {
            item(key = "notice") {
                Text(
                    text = state.notice,
                    fontSize = MiuixTheme.textStyles.body2.fontSize,
                    color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .clickable(onClick = onDismissNotice),
                )
            }
        }
        item(key = "master_switch") {
            SwitchPreference(
                title = "启用记忆",
                summary = "关闭后不读取也不写入；已有记录保留，可在此查看和删除",
                checked = state.enabled,
                onCheckedChange = onToggleEnabled,
            )
        }
        if (!state.loading && state.items.isEmpty()) {
            item(key = "empty") {
                Text(
                    text = "还没有保存任何偏好。在对话里说「记住，我的周报默认用 Markdown」或「北辰项目的周报以后用 PDF」就会记在这里。",
                    fontSize = MiuixTheme.textStyles.body2.fontSize,
                    color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
        state.items.forEach { item ->
            item(key = "item_${item.id}") {
                ArrowPreference(
                    title = "${item.scopeLabel} · ${item.keyLabel}",
                    summary = "${item.valueLabel} · 有效至 ${formatDate(item.expiresAtMs)}" +
                        (if (item.expired) "（已过期）" else ""),
                    onClick = {
                        confirmingClear = false
                        onCycleValue(item)
                    },
                    endActions = {
                        var confirmingDelete by remember(item.id) { mutableStateOf(false) }
                        Text(
                            text = if (confirmingDelete) "确认删除" else "删除",
                            fontSize = MiuixTheme.textStyles.body2.fontSize,
                            color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .clickable {
                                    if (confirmingDelete) {
                                        confirmingDelete = false
                                        onForget(item)
                                    } else {
                                        confirmingDelete = true
                                    }
                                },
                        )
                    },
                )
            }
        }
        if (state.items.isNotEmpty()) {
            item(key = "forget_all") {
                ArrowPreference(
                    title = if (confirmingClear) "确认清空全部记忆" else "清空全部记忆",
                    summary = if (confirmingClear) {
                        "再点一次确认：将删除全部 ${state.items.size} 条记录，不可撤销"
                    } else {
                        "删除所有个人默认与项目例外，不可撤销"
                    },
                    onClick = {
                        if (confirmingClear) {
                            confirmingClear = false
                            onForgetAll()
                        } else {
                            confirmingClear = true
                        }
                    },
                )
            }
        }
    }
}

private fun formatDate(epochMs: Long): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(epochMs))
