package com.yuyua.agi.agent.model

import com.yuyua.agi.agent.mcp.McpRunSnapshot
import com.yuyua.agi.agent.model.provider.AgentModelClient
import com.yuyua.agi.agent.runtime.AgentContinuationBuilder
import com.yuyua.agi.agent.runtime.AgentRuntimeRunExecutor
import com.yuyua.agi.agent.runtime.ipc.AgentRuntimeWire
import com.yuyua.agi.agent.runtime.ipc.AgentUiHandoffPayload
import com.yuyua.agi.data.model.McpServerSetting
import com.yuyua.agi.data.model.McpToolDefinition
import com.yuyua.agi.data.model.ReasoningEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AgentComposerDirectivesTest {
    @Test
    fun messageCodec_roundTripsSkillsFilesRequestAndMentionHighlights() {
        val skills = listOf(
            AgentExplicitSkillInvocation(
                skillId = "release-check",
                skillName = "发版检查",
                description = "核对版本号、变更日志与打包产物",
                source = "builtin",
            ),
        )
        val files = listOf(
            AgentFileReference(
                displayName = "CHANGELOG.md",
                absolutePath = "/workspace/CHANGELOG.md",
                kind = AgentFileReferenceKind.File,
            ),
        )
        val request = "请结合 @memory 与 @CHANGELOG.md 以及 @MCP:github 核查，忽略邮箱 test@example.com。"

        val formatted = AgentComposerMessageCodec.format(
            request = request,
            fileReferences = files,
            explicitSkills = skills,
        )
        val parsed = AgentComposerMessageCodec.parse(formatted)

        assertEquals(skills, parsed.explicitSkills)
        assertEquals(files, parsed.fileReferences)
        assertEquals(request, parsed.request)
        assertTrue(parsed.hasVisibleContent)
        assertEquals(
            listOf("@memory", "@CHANGELOG.md", "@MCP:github"),
            parsed.mentionHighlights.map { it.label },
        )
        parsed.mentionHighlights.forEach { highlight ->
            assertEquals(highlight.label, parsed.request.substring(highlight.start, highlight.end))
        }
    }

    @Test
    fun messageCodec_highlightsChineseNaturalLabelsRelativePathsAndExemptsLegacyAnchorsAndEmails() {
        val files = listOf(
            AgentFileReference(
                displayName = "Main.kt",
                absolutePath = "/workspace/app/src/ui/Main.kt",
                kind = AgentFileReferenceKind.File,
            ),
            AgentFileReference(
                displayName = "docs",
                absolutePath = "/workspace/project/docs",
                kind = AgentFileReferenceKind.Directory,
            ),
            AgentFileReference(
                displayName = "screen.kt",
                absolutePath = "/workspace/src/screen.kt",
                kind = AgentFileReferenceKind.File,
            ),
        )
        val request =
            "请结合 @屏幕、@当前网页、@近期通知、@日历日程、@剪贴板、@长期记忆、@正在跟进、@提醒偏好、" +
                "@简报:本周复盘 与 @src/ui/Main.kt、@project/docs/、@screen.kt 分析，" +
                "忽略邮箱 dev@src/ui/Main.kt 和 a@b.com。"

        val formatted = AgentComposerMessageCodec.format(request = request, fileReferences = files)
        val parsed = AgentComposerMessageCodec.parse(formatted)

        assertEquals(
            listOf(
                "@长期记忆",
                "@正在跟进",
                "@提醒偏好",
                "@简报:本周复盘",
                "@src/ui/Main.kt",
                "@project/docs/",
                "@screen.kt",
            ),
            parsed.mentionHighlights.map { it.label },
        )
        parsed.mentionHighlights.forEach { highlight ->
            assertEquals(highlight.label, parsed.request.substring(highlight.start, highlight.end))
        }
    }

    @Test
    fun messageCodec_withoutSkillsMatchesFileReferenceCodecByteForByte() {
        val files = listOf(
            AgentFileReference(
                displayName = "notes",
                absolutePath = "/workspace/notes",
                kind = AgentFileReferenceKind.Directory,
            ),
        )
        assertEquals(
            AgentFileReferencePromptCodec.format("总结一下", files),
            AgentComposerMessageCodec.format("总结一下", files, emptyList()),
        )
        assertEquals(
            "纯文本请求",
            AgentComposerMessageCodec.format("纯文本请求", emptyList(), emptyList()),
        )
    }

    @Test
    fun messageCodec_supportsSkillOnlyMessageAndFailClosedOnMalformedHeader() {
        val skill = AgentExplicitSkillInvocation(
            skillId = "daily-brief",
            skillName = "每日速览",
            description = "",
            source = "user",
        )
        val skillOnly = AgentComposerMessageCodec.format(
            request = "",
            explicitSkills = listOf(skill),
        )
        val parsed = AgentComposerMessageCodec.parse(skillOnly)
        assertEquals("", parsed.request)
        assertEquals(listOf(skill), parsed.explicitSkills)
        assertTrue(parsed.hasVisibleContent)
        assertEquals(
            "每日速览",
            AgentComposerMessageCodec.titleSource(
                request = "",
                explicitSkills = listOf(skill),
            ),
        )

        val malformed = "# Skills invoked by the user:\n\n这不是合法的 Skill 行\n\n## My request:\n正文"
        val fallback = AgentComposerMessageCodec.parse(malformed)
        assertTrue(fallback.explicitSkills.isEmpty())
        assertEquals(malformed, fallback.request)
    }

    @Test
    fun mcpHint_roundTripsAcrossDirectivesCodecHandoffAndWireAndRejectsInvalidInput() {
        val serverHint = AgentContextReference.McpHint(
            serverId = "srv-github",
            serverName = "GitHub",
        )
        val toolHint = AgentContextReference.McpHint(
            serverId = "srv-github",
            serverName = "GitHub",
            toolName = "search_code",
        )
        assertEquals("mcp:srv-github", serverHint.canonicalKey)
        assertEquals("@MCP:GitHub", serverHint.displayLabel)
        assertEquals("mcp:srv-github:search_code", toolHint.canonicalKey)
        assertEquals("@MCP:GitHub/search_code", toolHint.displayLabel)

        val encoded = AgentComposerDirectivesCodec.encodeContextReferencesJson(
            listOf(
                serverHint,
                toolHint,
                serverHint.copy(serverName = "重复忽略"),
                AgentContextReference.McpHint(serverId = "", serverName = "空ID"),
                AgentContextReference.McpHint(serverId = "srv-bad", serverName = "Bad", toolName = "bad\ntool"),
            ),
        )
        assertTrue(encoded.contains(""""kind":"mcp_hint""""))
        val decoded = AgentComposerDirectivesCodec.decodeContextReferencesJson(encoded)
        assertEquals(listOf(serverHint, toolHint), decoded)

        val payload = AgentUiHandoffPayload(
            conversationId = "conv-mcp",
            contextReferences = listOf(serverHint, toolHint),
        )
        assertEquals(payload, AgentUiHandoffPayload.from(payload.toJson()))

        val request = AgentRuntimeWire.RunRequest(
            runId = "run-mcp",
            prompt = "查仓库代码",
            config = AgentModelClient.ModelConfig(
                baseUrl = "https://example.invalid/v1",
                apiKey = "fixture",
                model = "fixture",
                systemPrompt = "",
                reasoningEffort = ReasoningEffort.OFF,
            ),
            images = emptyList(),
            handoff = AgentRuntimeWire.EntryHandoff(
                id = "run-mcp",
                source = AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE,
                payload = payload.toJson(),
            ),
            contextReferences = listOf(serverHint, toolHint),
        )
        assertEquals(request, AgentRuntimeWire.runRequestFromBundle(AgentRuntimeWire.toLegacyBundle(request)))
    }

    @Test
    fun messageCodec_highlightsMcpMentionsWithToolSuffixAndExemptsEmails() {
        val request =
            "请调用 @MCP:github、@mcp:github/search_code、@MCP:文档检索/repo.query 和 @MCP:linear. 查一下，" +
                "不要高亮邮箱 dev@mcp:github 或 foo@bar.com。"

        val parsed = AgentComposerMessageCodec.parse(request)

        assertEquals(
            listOf(
                "@MCP:github",
                "@mcp:github/search_code",
                "@MCP:文档检索/repo.query",
                "@MCP:linear",
            ),
            parsed.mentionHighlights.map { it.label },
        )
        parsed.mentionHighlights.forEach { highlight ->
            assertEquals(highlight.label, parsed.request.substring(highlight.start, highlight.end))
        }
    }

    @Test
    fun messageCodec_highlightsSessionIdAndDirectConversationIdMentionsAndExemptsEmails() {
        val uuid = "550e8400-e29b-41d4-a716-446655440000"
        val convUuid = "conv-$uuid"
        val archiveId = "archive-a1b2c3d4e5f60718293a4b5c"
        val assistantId = "assistant-a1b2c3d4e5f60718293a4b5c"
        val request =
            "请参考 @session:conv-123、@SESSION:uuid_abc-42、@$convUuid.、@$archiveId、@$assistantId、@$uuid 与 @session:conv-77的结论，" +
                "不要高亮 user@$convUuid、@conv-demo.com 或 a@b.com。"

        val parsed = AgentComposerMessageCodec.parse(request)

        assertEquals(
            listOf(
                "@session:conv-123",
                "@SESSION:uuid_abc-42",
                "@$convUuid",
                "@$archiveId",
                "@$assistantId",
                "@$uuid",
                "@session:conv-77",
            ),
            parsed.mentionHighlights.map { it.label },
        )
        parsed.mentionHighlights.forEach { highlight ->
            assertEquals(highlight.label, parsed.request.substring(highlight.start, highlight.end))
        }
    }
}
