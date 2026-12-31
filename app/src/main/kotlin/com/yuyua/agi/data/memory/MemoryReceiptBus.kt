package com.yuyua.agi.data.memory

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 记忆写入/遗忘回执的进程内投递点。
 *
 * 记忆闸门在运行时进程里写库后把回执文案放进来，界面层取走展示给用户——
 * 模型说不说都不影响用户看到「记了什么、哪个范围、怎么撤」。
 */
internal object MemoryReceiptBus {
    private val _receipts = MutableStateFlow<List<String>>(emptyList())
    val receipts: StateFlow<List<String>> = _receipts

    fun publish(lines: List<String>) {
        if (lines.isEmpty()) return
        _receipts.value = _receipts.value + lines
    }

    /** 取走并清空，供界面展示一次。 */
    fun drain(): List<String> {
        val current = _receipts.value
        _receipts.value = emptyList()
        return current
    }
}
