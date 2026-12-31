package com.yuyua.agi.ui.components

import androidx.compose.runtime.staticCompositionLocalOf
import com.yuyua.agi.agent.browser.AgentBrowserSession

internal val LocalAgentBrowserSession = staticCompositionLocalOf<AgentBrowserSession?> { null }
