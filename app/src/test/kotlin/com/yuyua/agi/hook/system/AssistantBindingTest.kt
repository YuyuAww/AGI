package com.yuyua.agi.hook.system

import com.yuyua.agi.config.AssistantControlProtocol
import com.yuyua.agi.config.PowerAssistantTarget
import com.yuyua.agi.core.ModuleConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantBindingTest {
    @Test
    fun `OEM target has no managed assistant binding`() {
        assertNull(assistantBindingFor(PowerAssistantTarget.OEM))
        assertFalse(
            shouldConfigureAssistant(
                autoConfigEnabled = true,
                target = PowerAssistantTarget.OEM,
            ),
        )
    }

    @Test
    fun `Gemini and AGI use their own packages and components`() {
        val gemini = requireNotNull(assistantBindingFor(PowerAssistantTarget.GEMINI))
        val agi = requireNotNull(assistantBindingFor(PowerAssistantTarget.AGI))

        assertEquals(ModuleConfig.GOOGLE_PACKAGE, gemini.packageName)
        assertEquals(ModuleConfig.GOOGLE_ASSISTANT_COMPONENT, gemini.componentName)
        assertEquals(ModuleConfig.AGI_PACKAGE, agi.packageName)
        assertEquals(ModuleConfig.AGI_VOICE_INTERACTION_COMPONENT, agi.componentName)
        assertEquals(
            flattenToShortComponentName(ModuleConfig.AGI_VOICE_INTERACTION_COMPONENT),
            agi.shortComponentName,
        )
        assertEquals(ModuleConfig.GOOGLE_ASSISTANT_COMPONENT, gemini.shortComponentName)
        assertEquals(
            "com.yuyua.agi/.agent.voice.AgiVoiceInteractionService",
            flattenToShortComponentName(
                "com.yuyua.agi/com.yuyua.agi.agent.voice.AgiVoiceInteractionService",
            ),
        )
        assertEquals(
            "com.yuyua.agi.debug/com.yuyua.agi.agent.voice.AgiVoiceInteractionService",
            flattenToShortComponentName(
                "com.yuyua.agi.debug/com.yuyua.agi.agent.voice.AgiVoiceInteractionService",
            ),
        )
        assertTrue(
            isSameComponentName(
                "com.yuyua.agi/com.yuyua.agi.agent.voice.AgiVoiceInteractionService",
                "com.yuyua.agi/.agent.voice.AgiVoiceInteractionService",
            ),
        )
        assertTrue(
            isSameComponentName(
                agi.componentName,
                agi.shortComponentName,
            ),
        )
        assertFalse(
            isSameComponentName(
                agi.componentName,
                gemini.componentName,
            ),
        )
    }

    @Test
    fun `automatic configuration requires enabled switch and unchanged target`() {
        assertTrue(
            isAssistantConfigurationCurrent(
                autoConfigEnabled = true,
                expectedTarget = PowerAssistantTarget.GEMINI,
                currentTarget = PowerAssistantTarget.GEMINI,
            ),
        )
        assertFalse(
            isAssistantConfigurationCurrent(
                autoConfigEnabled = false,
                expectedTarget = PowerAssistantTarget.GEMINI,
                currentTarget = PowerAssistantTarget.GEMINI,
            ),
        )
        assertFalse(
            isAssistantConfigurationCurrent(
                autoConfigEnabled = true,
                expectedTarget = PowerAssistantTarget.GEMINI,
                currentTarget = PowerAssistantTarget.AGI,
            ),
        )
    }

    @Test
    fun `preference changes configure managed targets and restore OEM`() {
        assertEquals(
            AssistantSelectionAction.CONFIGURE_MANAGED,
            assistantSelectionAction(true, PowerAssistantTarget.GEMINI),
        )
        assertEquals(
            AssistantSelectionAction.CONFIGURE_MANAGED,
            assistantSelectionAction(true, PowerAssistantTarget.AGI),
        )
        assertEquals(
            AssistantSelectionAction.NONE,
            assistantSelectionAction(false, PowerAssistantTarget.GEMINI),
        )
        assertEquals(
            AssistantSelectionAction.RESTORE_OEM,
            assistantSelectionAction(false, PowerAssistantTarget.OEM),
        )
    }

    @Test
    fun `configuration coordinator coalesces overlapping switches into a trailing resync`() {
        val coordinator = AssistantConfigurationCoordinator()

        assertTrue(coordinator.tryBegin(0))
        // 并发请求同一用户不会并行执行，但会标记结束后需要追平最新选择
        assertFalse(coordinator.tryBegin(0))
        assertFalse(coordinator.tryBegin(0))
        // 其他用户互不阻塞
        assertTrue(coordinator.tryBegin(10))
        assertFalse(coordinator.finish(10))

        assertTrue(coordinator.finish(0))
        assertTrue(coordinator.tryBegin(0))
        assertFalse(coordinator.finish(0))
    }

    @Test
    fun `assistant setting guard rewrites only xiaoai overwrites while auto config is enabled`() {
        val agiShortComponent = requireNotNull(assistantBindingFor(PowerAssistantTarget.AGI)).shortComponentName
        assertEquals(
            agiShortComponent,
            rewriteManagedAssistantSettingIfOverwritten(
                autoConfigEnabled = true,
                target = PowerAssistantTarget.AGI,
                key = ModuleConfig.SECURE_VOICE_INTERACTION_SERVICE,
                value = "com.miui.voiceassist/com.xiaomi.voiceassistant.AssistInteractionService",
            ),
        )
        assertNull(
            rewriteManagedAssistantSettingIfOverwritten(
                autoConfigEnabled = false,
                target = PowerAssistantTarget.AGI,
                key = ModuleConfig.SECURE_VOICE_INTERACTION_SERVICE,
                value = "com.miui.voiceassist/com.xiaomi.voiceassistant.AssistInteractionService",
            ),
        )
        assertNull(
            rewriteManagedAssistantSettingIfOverwritten(
                autoConfigEnabled = true,
                target = PowerAssistantTarget.OEM,
                key = ModuleConfig.SECURE_VOICE_INTERACTION_SERVICE,
                value = "com.miui.voiceassist/com.xiaomi.voiceassistant.AssistInteractionService",
            ),
        )
        assertNull(
            rewriteManagedAssistantSettingIfOverwritten(
                autoConfigEnabled = true,
                target = PowerAssistantTarget.AGI,
                key = ModuleConfig.SECURE_VOICE_INTERACTION_SERVICE,
                value = "com.google.android.googlequicksearchbox/com.google.android.voiceinteraction.GsaVoiceInteractionService",
            ),
        )
        assertNull(
            rewriteManagedAssistantSettingIfOverwritten(
                autoConfigEnabled = true,
                target = PowerAssistantTarget.AGI,
                key = ModuleConfig.SECURE_VOICE_INTERACTION_SERVICE,
                value = agiShortComponent,
            ),
        )
    }

    @Test
    fun `assistant control protocol validates sender uid, order, version, and target`() {
        assertEquals(PowerAssistantTarget.AGI, AssistantControlProtocol.parseTarget("agi"))
        assertEquals(PowerAssistantTarget.GEMINI, AssistantControlProtocol.parseTarget("gemini"))
        assertEquals(PowerAssistantTarget.OEM, AssistantControlProtocol.parseTarget("oem"))
        assertNull(AssistantControlProtocol.parseTarget("unknown"))
        assertNull(AssistantControlProtocol.parseTarget(null))

        assertTrue(
            AssistantControlProtocol.isRequestValid(
                action = AssistantControlProtocol.ACTION_SYNC_SELECTION,
                ordered = true,
                protocolVersion = AssistantControlProtocol.VERSION,
                senderUid = 10444,
                appUid = 10444,
                target = PowerAssistantTarget.GEMINI,
            ),
        )
        assertFalse(
            AssistantControlProtocol.isRequestValid(
                action = "wrong.action",
                ordered = true,
                protocolVersion = AssistantControlProtocol.VERSION,
                senderUid = 10444,
                appUid = 10444,
                target = PowerAssistantTarget.GEMINI,
            ),
        )
        assertFalse(
            AssistantControlProtocol.isRequestValid(
                action = AssistantControlProtocol.ACTION_SYNC_SELECTION,
                ordered = false,
                protocolVersion = AssistantControlProtocol.VERSION,
                senderUid = 10444,
                appUid = 10444,
                target = PowerAssistantTarget.GEMINI,
            ),
        )
        assertFalse(
            AssistantControlProtocol.isRequestValid(
                action = AssistantControlProtocol.ACTION_SYNC_SELECTION,
                ordered = true,
                protocolVersion = AssistantControlProtocol.VERSION + 1,
                senderUid = 10444,
                appUid = 10444,
                target = PowerAssistantTarget.GEMINI,
            ),
        )
        assertFalse(
            AssistantControlProtocol.isRequestValid(
                action = AssistantControlProtocol.ACTION_SYNC_SELECTION,
                ordered = true,
                protocolVersion = AssistantControlProtocol.VERSION,
                senderUid = 10001,
                appUid = 10444,
                target = PowerAssistantTarget.GEMINI,
            ),
        )
        assertFalse(
            AssistantControlProtocol.isRequestValid(
                action = AssistantControlProtocol.ACTION_SYNC_SELECTION,
                ordered = true,
                protocolVersion = AssistantControlProtocol.VERSION,
                senderUid = -1,
                appUid = -1,
                target = PowerAssistantTarget.GEMINI,
            ),
        )
        assertFalse(
            AssistantControlProtocol.isRequestValid(
                action = AssistantControlProtocol.ACTION_SYNC_SELECTION,
                ordered = true,
                protocolVersion = AssistantControlProtocol.VERSION,
                senderUid = 10444,
                appUid = 10444,
                target = null,
            ),
        )
    }
}
