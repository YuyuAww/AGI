package com.yuyua.agi.agent.runtime.archive

import com.yuyua.agi.agent.model.provider.AgentModelClient
import com.yuyua.agi.data.model.ReasoningEffort
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentExternalArchivePayloadTest {
    @Test
    fun roundTripPreservesArchiveFieldsAndOpaqueAdapterPayload() {
        val payload = AgentExternalArchivePayload(
            userText = "查一下系统状态",
            conversationKey = "session-1",
            title = "外部入口",
            thinkingEnabled = true,
            reasoningEffort = ReasoningEffort.XHIGH,
            adapterPayload = JSONObject()
                .put("recordId", "record-1")
                .put("roomId", "room-1"),
        )

        val restored = AgentExternalArchivePayload.from(payload.toJson())

        requireNotNull(restored)
        assertEquals(payload.userText, restored.userText)
        assertEquals(payload.conversationKey, restored.conversationKey)
        assertEquals(payload.title, restored.title)
        assertEquals(payload.thinkingEnabled, restored.thinkingEnabled)
        assertEquals(payload.reasoningEffort, restored.reasoningEffort)
        assertEquals("record-1", restored.adapterPayload.optString("recordId"))
        assertEquals("room-1", restored.adapterPayload.optString("roomId"))
        assertFalse(restored.agentInitiated)
        assertNull(restored.originSummary)
        assertNull(restored.briefSlug)
        assertNull(restored.dispatchId)
        assertNull(restored.pendingActionJson)
    }

    @Test
    fun legacyPayloadOmitsDefaultProactiveKeysAndStillRejectsBlankUserText() {
        val legacy = AgentExternalArchivePayload(
            userText = "明早八点提醒带证件",
            conversationKey = "scheduled:task-1",
            title = "每日提醒",
        )
        val rawJson = JSONObject(legacy.toJson())
        assertFalse(rawJson.has("agentInitiated"))
        assertFalse(rawJson.has("originSummary"))
        assertFalse(rawJson.has("briefSlug"))
        assertFalse(rawJson.has("dispatchId"))
        assertFalse(rawJson.has("pendingActionJson"))

        val blankLegacyJson = JSONObject()
            .put("type", "external_archive")
            .put("version", 1)
            .put("userText", "   ")
            .put("conversationKey", "scheduled:task-1")
            .put("title", "空白旧入口")
            .toString()
        assertNull(AgentExternalArchivePayload.from(blankLegacyJson))
    }

    @Test
    fun agentInitiatedPayloadAllowsEmptyUserTextAndRoundTripsOriginBrief() {
        val proactive = AgentExternalArchivePayload(
            userText = "",
            conversationKey = "mind_dispatch:disp-42",
            title = "周四下午复诊与评审会存在重叠",
            reasoningEffort = ReasoningEffort.MEDIUM,
            agentInitiated = true,
            originSummary = "源于日历变动与近期聊天记录交叉核实",
            briefSlug = "dental-followup",
            dispatchId = "disp-42",
        )

        val restored = AgentExternalArchivePayload.from(proactive.toJson())
        requireNotNull(restored)
        assertEquals("", restored.userText)
        assertEquals("mind_dispatch:disp-42", restored.conversationKey)
        assertTrue(restored.agentInitiated)
        assertEquals("源于日历变动与近期聊天记录交叉核实", restored.originSummary)
        assertEquals("dental-followup", restored.briefSlug)
        assertEquals("disp-42", restored.dispatchId)

        // 即使 agentInitiated 为 true，缺少 conversationKey 仍必须拒绝。
        val missingKeyJson = JSONObject(proactive.toJson())
            .put("conversationKey", " ")
            .toString()
        assertNull(AgentExternalArchivePayload.from(missingKeyJson))
    }

    @Test
    fun hasArchivableOutputRejectsEmptyProactiveGhostRunAndAcceptsReplyOrToolTranscript() {
        val proactive = AgentExternalArchivePayload(
            userText = "",
            conversationKey = "mind_dispatch:disp-ghost",
            title = "主动巡航",
            agentInitiated = true,
        )
        assertFalse(proactive.hasArchivableOutput(assistantContent = "   ", transcript = emptyList()))
        assertFalse(
            proactive.hasArchivableOutput(
                assistantContent = "",
                transcript = listOf(AgentModelClient.ConversationMessage(role = "assistant", content = " ")),
            ),
        )
        assertTrue(
            proactive.hasArchivableOutput(
                assistantContent = "我核对了一下明早的航班与日程，发现有 25 分钟重叠。",
                transcript = emptyList(),
            ),
        )
        assertTrue(
            proactive.hasArchivableOutput(
                assistantContent = "",
                transcript = listOf(
                    AgentModelClient.ConversationMessage(
                        role = "assistant",
                        toolCallsJson = """[{"id":"call_1","name":"mind_write_brief"}]""",
                    ),
                ),
            ),
        )
    }

    @Test
    fun fromRejectsNonArchivePayload() {
        assertNull(AgentExternalArchivePayload.from("""{"userText":"legacy"}"""))
    }
}
