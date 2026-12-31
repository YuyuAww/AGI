package com.yuyua.agi

import android.content.Context
import com.yuyua.agi.agent.device.RootAccess
import com.yuyua.agi.agent.magpie.MagpieGatewayHost
import com.yuyua.agi.agent.skill.SkillRuntime
import com.yuyua.agi.agent.terminal.TerminalRuntime
import com.yuyua.agi.agent.voice.asr.SpeechOssUpload
import com.yuyua.agi.core.AndroidAgentLogger
import com.yuyua.agi.core.safeLogType
import com.yuyua.agi.data.datastore.SettingsDataStore
import com.yuyua.agi.data.repository.AgentMemoryRepository
import com.yuyua.agi.data.repository.AppearanceSettingsRepository
import com.yuyua.agi.data.repository.LinuxEnvironmentSettingsRepository
import com.yuyua.agi.data.repository.McpServerRepository
import com.yuyua.agi.data.repository.ProviderRepository
import com.yuyua.agi.data.repository.ScheduledTaskRepository
import com.yuyua.agi.ui.app.PredictiveBackController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * 主进程显式依赖与运行时装配容器。
 *
 * 集中声明主进程存储、仓库、设备运行时的初始化顺序及后台预热任务，
 * 避免 `:voice` / `:recognition` 等辅助进程误触发主进程重型依赖，
 * 并作为后续逐步将全局单例仓库演进为构造器注入的统一入口。
 */
internal class AppContainer(
    private val appContext: Context,
) {
    val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val appearanceSettingsRepository: AppearanceSettingsRepository = AppearanceSettingsRepository
    val agentMemoryRepository: AgentMemoryRepository = AgentMemoryRepository
    val providerRepository: ProviderRepository = ProviderRepository
    val mcpServerRepository: McpServerRepository = McpServerRepository
    val scheduledTaskRepository: ScheduledTaskRepository = ScheduledTaskRepository
    val linuxEnvironmentSettingsRepository: LinuxEnvironmentSettingsRepository = LinuxEnvironmentSettingsRepository

    /**
     * 按依赖顺序完成主进程同步装配，并启动非阻塞后台预热任务。
     */
    fun initialize() {
        TerminalRuntime.initialize(appContext)
        MagpieGatewayHost.initialize(appContext)
        RootAccess.initialize(appContext)
        SettingsDataStore.init(appContext)

        val predictiveBackEnabled = runBlocking(Dispatchers.IO) {
            appearanceSettingsRepository.settings().predictiveBackEnabled
        }
        PredictiveBackController.apply(appContext.applicationInfo, predictiveBackEnabled)

        agentMemoryRepository.init(appContext)
        providerRepository.init(appContext)
        mcpServerRepository.init(appContext)
        scheduledTaskRepository.init(appContext)

        scheduleBackgroundWarmup()
    }

    private fun scheduleBackgroundWarmup() {
        applicationScope.launch {
            // 先等 Root 探测结果：启动时与探测抢跑会把无法确认的 root 任务当作运行中。
            RootAccess.awaitOrRetryIfPreviouslyGranted(appContext)
            TerminalRuntime.backgroundJobs(appContext).resume()
        }
        applicationScope.launch {
            runCatching {
                scheduledTaskRepository.reconcileAfterRestartOrClockChange(
                    recomputeAllSchedules = false,
                    rescheduleAlarm = true,
                    context = appContext,
                )
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                AndroidAgentLogger.warn(
                    "Scheduled task reconcile failed: type=${throwable.safeLogType()}",
                )
            }
        }
        applicationScope.launch {
            try {
                SpeechOssUpload(appContext).retryPending(appContext)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                AndroidAgentLogger.warn("AGI speech cleanup unavailable: type=${error.javaClass.simpleName}")
            }
        }
        applicationScope.launch {
            linuxEnvironmentSettingsRepository.initialize(appContext)
            runCatching {
                SkillRuntime.createIndexService(appContext).listInstalledSkills()
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                AndroidAgentLogger.warn(
                    "Agent skill index prewarm failed: type=${throwable.safeLogType()}",
                )
            }
        }
    }
}
