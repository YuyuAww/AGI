package com.yuyua.agi.agent.model.catalog

import com.yuyua.agi.agent.tool.AgentConsolidatedTools
import com.yuyua.agi.agent.tool.AgentToolCapabilities
import com.yuyua.agi.config.Prefs
import org.json.JSONArray

/** 声明模型可见的工具及其 JSON Schema；不包含任何执行逻辑。 */
internal object AgentToolCatalog {
    fun build(
        terminalTools: Boolean,
        browserTools: Boolean,
        deviceDirectTools: Boolean = true,
        deviceSensitiveReadTools: Boolean = false,
        deviceSensitiveActionTools: Boolean = false,
        skillGitHubDiscovery: Boolean = false,
        skillGitHubInstall: Boolean = false,
        memoryTools: Boolean = false,
        memoryWritable: Boolean = true,
        knowledgeGraphRead: Boolean = false,
        knowledgeGraphSuggest: Boolean = false,
        capabilities: AgentToolCapabilities = AgentToolCapabilities(rootAvailable = true),
        localWebSearch: Boolean = true,
        disabledTools: Set<String> = emptySet(),
    ): JSONArray =
        capabilities.project(JSONArray().also { tools ->
            AgentContextAppToolCatalog.appendTo(tools)
            AgentContextAppToolCatalog.appendAppFunctions(
                tools = tools,
                allowList = deviceDirectTools,
                allowExecute = deviceSensitiveActionTools,
            )
            AgentGestureToolCatalog.appendTo(tools)
            AgentTextSystemToolCatalog.appendTo(tools)
            AgentDeviceToolCatalog.appendTo(
                tools,
                directTools = deviceDirectTools,
                sensitiveReadTools = deviceSensitiveReadTools,
                sensitiveActionTools = deviceSensitiveActionTools,
            )
            if (browserTools) {
                AgentWebToolCatalog.appendTo(tools, includeSearch = localWebSearch)
                AgentBrowserToolCatalog.appendTo(tools)
            }
            AgentSkillToolCatalog.appendTo(
                tools,
                githubDiscovery = skillGitHubDiscovery,
                githubInstall = skillGitHubInstall,
            )
            if (memoryTools) {
            }
            if (knowledgeGraphRead || knowledgeGraphSuggest) {
                AgentKnowledgeGraphToolCatalog.appendTo(tools, knowledgeGraphRead, knowledgeGraphSuggest)
            }
            if (terminalTools) {
                AgentFileVisionToolCatalog.appendTo(tools)
                AgentTerminalToolCatalog.appendTo(tools)
                AgentFileToolCatalog.appendTo(tools)
            }
        }).let { projected ->
            if (disabledTools.isEmpty()) {
                projected
            } else {
                JSONArray().also { filtered ->
                    for (index in 0 until projected.length()) {
                        val tool = projected.getJSONObject(index)
                        val name = tool.getJSONObject("function").getString("name")
                        if (!Prefs.isToolEnabledInSet(name, disabledTools)) continue
                        if (AgentConsolidatedTools.find(name) != null) {
                            AgentConsolidatedTools.filterTool(tool) { member ->
                                Prefs.isToolEnabledInSet(member.legacyName, disabledTools)
                            }?.let(filtered::put)
                        } else {
                            filtered.put(tool)
                        }
                    }
                }
            }
        }
}
