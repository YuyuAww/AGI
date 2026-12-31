package com.yuyua.agi.agent.terminal.linux

import android.content.Context
import android.os.Build
import com.yuyua.agi.R
import com.yuyua.agi.core.AndroidAgentLogger
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import com.yuyua.agi.agent.terminal.LinuxDistribution
import com.yuyua.agi.agent.terminal.LinuxExecutionBackend
import com.yuyua.agi.agent.terminal.TerminalEnvironment
import com.yuyua.agi.agent.terminal.TerminalRuntime
import com.yuyua.agi.agent.terminal.shellQuote

internal enum class DebianEnvironmentState {
    NOT_INSTALLED,
    BASE_READY,
    READY,
}

internal data class DebianEnvironmentStatus(
    val state: DebianEnvironmentState,
    val version: String? = null,
)

internal data class DebianAptMirror(
    val id: String,
    val archiveBaseUrl: String,
    val securityBaseUrl: String,
)

internal enum class DebianInstallStage {
    CHECKING,
    DOWNLOADING,
    EXTRACTING,
    INSTALLING_TOOLS,
    COMPLETE,
}

internal data class DebianInstallProgress(
    val stage: DebianInstallStage,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = 0,
)

internal sealed interface DebianInstallResult {
    data object AlreadyReady : DebianInstallResult
    data class BaseInstalled(val version: String) : DebianInstallResult
    data class ToolsInstalled(val version: String) : DebianInstallResult
    data object BaseNotInstalled : DebianInstallResult
    data class UnsupportedAbi(val abi: String) : DebianInstallResult
    data object RootUnavailable : DebianInstallResult
    data object BusyBoxUnavailable : DebianInstallResult
    data object EnvironmentUnavailable : DebianInstallResult
    data class Failed(val stage: DebianInstallStage, val code: String? = null, val message: String? = null) : DebianInstallResult
}

/** 下载固定版本的 Debian glibc rootfs；Android 内核、挂载和会话仍由 AGI 复用。 */
internal class DebianEnvironmentInstaller(
    private val context: Context,
    httpClient: OkHttpClient = VerifiedArtifactDownloader.defaultHttpClient(),
) {
    private val artifactDownloader = VerifiedArtifactDownloader(httpClient)

    fun status(): DebianEnvironmentStatus {
        val rootfs = rootfsDir()
        val version = readInstalledVersion(rootfs)
        val state = when {
            commonToolsReady(rootfs) -> DebianEnvironmentState.READY
            baseRootfsReady(rootfs) -> DebianEnvironmentState.BASE_READY
            else -> DebianEnvironmentState.NOT_INSTALLED
        }
        return DebianEnvironmentStatus(state, version)
    }

    suspend fun installBase(
        onProgress: suspend (DebianInstallProgress) -> Unit = {},
    ): DebianInstallResult {
        installMutex.lock()
        return try {
            installBaseLocked(onProgress)
        } finally {
            installMutex.unlock()
        }
    }

    suspend fun installTools(
        onProgress: suspend (DebianInstallProgress) -> Unit = {},
    ): DebianInstallResult {
        installMutex.lock()
        return try {
            installToolsLocked(onProgress)
        } finally {
            installMutex.unlock()
        }
    }

    private suspend fun installBaseLocked(
        onProgress: suspend (DebianInstallProgress) -> Unit,
    ): DebianInstallResult = withContext(Dispatchers.IO) {
        val rootfs = rootfsDir()
        if (baseRootfsReady(rootfs)) {
            return@withContext DebianInstallResult.AlreadyReady
        }
        com.yuyua.agi.data.repository.LinuxEnvironmentSettingsRepository.selectBackend(
            LinuxDistribution.DEBIAN, LinuxEnvironmentPaths.backendOf(rootfs.absolutePath),
        )
        val artifact = artifactForAbis(Build.SUPPORTED_ABIS.toList())
            ?: return@withContext DebianInstallResult.UnsupportedAbi(
                Build.SUPPORTED_ABIS.firstOrNull().orEmpty().ifBlank { "unknown" },
            )

        onProgress(DebianInstallProgress(DebianInstallStage.CHECKING))
        preflightFailure()?.let { return@withContext it }

        val archive = File(context.cacheDir, artifact.fileName + ".download")
        try {
            onProgress(DebianInstallProgress(DebianInstallStage.DOWNLOADING))
            val downloaded = artifactDownloader.download(artifact, archive) { downloadedBytes, totalBytes ->
                onProgress(DebianInstallProgress(DebianInstallStage.DOWNLOADING, downloadedBytes, totalBytes))
            }
            if (!downloaded) return@withContext DebianInstallResult.Failed(DebianInstallStage.DOWNLOADING)
            coroutineContext.ensureActive()
            onProgress(DebianInstallProgress(DebianInstallStage.EXTRACTING))
            if (!installRootfs(artifact, archive, rootfs)) {
                return@withContext DebianInstallResult.Failed(DebianInstallStage.EXTRACTING)
            }
        } catch (failure: RootlessInstallFailure) {
            return@withContext DebianInstallResult.Failed(DebianInstallStage.EXTRACTING, failure.code, failure.message)
        } catch (_: java.io.IOException) {
            return@withContext DebianInstallResult.Failed(DebianInstallStage.EXTRACTING, "INSTALL_IO_FAILED", "安装文件无法读写，请检查内部存储空间并重试")
        } catch (_: IllegalArgumentException) {
            return@withContext DebianInstallResult.Failed(DebianInstallStage.EXTRACTING, "INVALID_ARCHIVE", "环境归档无效或包含不安全路径，请重新下载后重试")
        } finally {
            archive.delete()
        }

        onProgress(DebianInstallProgress(DebianInstallStage.COMPLETE))
        DebianInstallResult.BaseInstalled(artifact.version)
    }

    private suspend fun installToolsLocked(
        onProgress: suspend (DebianInstallProgress) -> Unit,
    ): DebianInstallResult = withContext(Dispatchers.IO) {
        val rootfs = rootfsDir()
        if (!baseRootfsReady(rootfs)) return@withContext DebianInstallResult.BaseNotInstalled
        if (commonToolsReady(rootfs)) return@withContext DebianInstallResult.AlreadyReady
        onProgress(DebianInstallProgress(DebianInstallStage.CHECKING))
        preflightFailure()?.let { return@withContext it }
        onProgress(DebianInstallProgress(DebianInstallStage.INSTALLING_TOOLS))
        val result = installCommonTools(rootfs)
        if (result.exitCode != 0) {
            val backend = LinuxEnvironmentPaths.backendOf(rootfs.absolutePath)
            return@withContext when (val failure = classifyToolsInstallFailure(result, backend)) {
                ToolsInstallFailure.BusyBoxUnavailable -> DebianInstallResult.BusyBoxUnavailable
                ToolsInstallFailure.BaseNotInstalled -> DebianInstallResult.BaseNotInstalled
                ToolsInstallFailure.EnvironmentUnavailable -> DebianInstallResult.EnvironmentUnavailable
                is ToolsInstallFailure.StageFailure -> DebianInstallResult.Failed(
                    DebianInstallStage.INSTALLING_TOOLS,
                    failure.code,
                    context.getString(failure.messageRes),
                )
            }
        }
        onProgress(DebianInstallProgress(DebianInstallStage.COMPLETE))
        DebianInstallResult.ToolsInstalled(readInstalledVersion(rootfs) ?: DEBIAN_VERSION)
    }

    private suspend fun preflightFailure(): DebianInstallResult? = when (runPreflight().exitCode) {
        0 -> null
        PREFLIGHT_ROOT_UNAVAILABLE -> DebianInstallResult.RootUnavailable
        PREFLIGHT_BUSYBOX_UNAVAILABLE, PREFLIGHT_BUSYBOX_INCOMPLETE ->
            DebianInstallResult.BusyBoxUnavailable
        PREFLIGHT_ENVIRONMENT_UNAVAILABLE -> DebianInstallResult.EnvironmentUnavailable
        else -> DebianInstallResult.Failed(DebianInstallStage.CHECKING)
    }

    private suspend fun runPreflight(): InstallerCommandResult {
        if (LinuxEnvironmentPaths.backendOf(rootfsDir().absolutePath) == LinuxExecutionBackend.PROOT) {
            return InstallerCommandResult(if (ProotCommandBuilder.available()) 0 else PREFLIGHT_ENVIRONMENT_UNAVAILABLE, "")
        }
        if (!TerminalRuntime.rootAvailable) return InstallerCommandResult(PREFLIGHT_ROOT_UNAVAILABLE, "")
        val requiredApplets = listOf(
            "ash", "awk", "chroot", "grep", "gzip", "mkdir", "mount", "sha256sum", "tar", "unshare", "xz",
        ).joinToString(" ")
        val command = """
            if [ "${'$'}(id -u)" != 0 ]; then exit $PREFLIGHT_ROOT_UNAVAILABLE; fi
            ${AndroidBusyBox.discoveryScript()}
            if [ -z "${'$'}agi_busybox" ]; then exit $PREFLIGHT_BUSYBOX_UNAVAILABLE; fi
            for agi_applet in $requiredApplets; do
              "${'$'}agi_busybox" --list | "${'$'}agi_busybox" grep -qx "${'$'}agi_applet" || exit $PREFLIGHT_BUSYBOX_INCOMPLETE
            done
            "${'$'}agi_busybox" unshare -m --propagation private \
              "${'$'}agi_busybox" chroot / /system/bin/sh -c ':' || exit $PREFLIGHT_ENVIRONMENT_UNAVAILABLE
        """.trimIndent()
        return InstallerShellRunner.run(command, 15, TerminalEnvironment.ANDROID)
    }

    private suspend fun installRootfs(artifact: VerifiedArtifact, archive: File, rootfs: File): Boolean {
        if (LinuxEnvironmentPaths.backendOf(rootfs.absolutePath) == LinuxExecutionBackend.PROOT) {
            return RootlessLinuxInstaller.installBase(artifact, archive, rootfs, LinuxDistribution.DEBIAN)
        }
        val parent = rootfs.parentFile ?: return false
        val temporaryRootfs = File(parent, "rootfs.installing")
        val markerBody = "version=${artifact.version}\\ndistribution=debian\\nsha256=${artifact.sha256}\\n"
        val command = """
            ${AndroidBusyBox.discoveryScript()}
            [ -n "${'$'}agi_busybox" ] || exit 127
            agi_archive=${shellQuote(archive.absolutePath)}
            agi_parent=${shellQuote(parent.absolutePath)}
            agi_rootfs=${shellQuote(rootfs.absolutePath)}
            agi_temporary=${shellQuote(temporaryRootfs.absolutePath)}
            agi_actual_sha=${'$'}("${'$'}agi_busybox" sha256sum "${'$'}agi_archive" | "${'$'}agi_busybox" awk '{print ${'$'}1}')
            [ "${'$'}agi_actual_sha" = ${shellQuote(artifact.sha256)} ] || exit 65
            "${'$'}agi_busybox" mkdir -p "${'$'}agi_parent" || exit 66
            "${'$'}agi_busybox" rm -rf "${'$'}agi_temporary"
            "${'$'}agi_busybox" mkdir -p "${'$'}agi_temporary" || exit 66
            "${'$'}agi_busybox" tar -xJf "${'$'}agi_archive" -C "${'$'}agi_temporary" --strip-components=1 || exit 67
            "${'$'}agi_busybox" mkdir -p \
              "${'$'}agi_temporary/proc" \
              "${'$'}agi_temporary/sys" \
              "${'$'}agi_temporary/dev" \
              "${'$'}agi_temporary/workspace" \
              "${'$'}agi_temporary/storage/emulated/0" \
              "${'$'}agi_temporary/data/local/tmp" \
              "${'$'}agi_temporary/tmp" || exit 67
            "${'$'}agi_busybox" chmod 1777 "${'$'}agi_temporary/tmp"
            "${'$'}agi_busybox" rm -f "${'$'}agi_temporary/sdcard"
            "${'$'}agi_busybox" ln -s /storage/emulated/0 "${'$'}agi_temporary/sdcard"
            cat > "${'$'}agi_temporary/etc/resolv.conf" <<'AGI_RESOLV_EOF'
            nameserver 223.5.5.5
            nameserver 119.29.29.29
            nameserver 1.1.1.1
            AGI_RESOLV_EOF
            "${'$'}agi_busybox" mkdir -p "${'$'}agi_temporary/etc/apt/apt.conf.d" "${'$'}agi_temporary/usr/local/bin"
            printf '%s\n' ${shellQuote(APT_NETWORK_CONFIG)} > "${'$'}agi_temporary/etc/apt/apt.conf.d/99agi-network" || exit 67
            printf '%s\n' \
              ${shellQuote("deb ${APT_MIRRORS.first().archiveBaseUrl} trixie main")} \
              ${shellQuote("deb ${APT_MIRRORS.first().archiveBaseUrl} trixie-updates main")} \
              ${shellQuote("deb ${APT_MIRRORS.first().securityBaseUrl} trixie-security main")} > "${'$'}agi_temporary/etc/apt/sources.list"
            printf '%s\n' ${aptMirrorScriptLines()} > "${'$'}agi_temporary/usr/local/bin/agi-apt" || exit 67
            "${'$'}agi_busybox" chmod 0755 "${'$'}agi_temporary/usr/local/bin/agi-apt"
            printf ${shellQuote(markerBody)} > "${'$'}agi_temporary/${LinuxEnvironmentPaths.READY_MARKER}"
            "${'$'}agi_busybox" chmod 0644 "${'$'}agi_temporary/${LinuxEnvironmentPaths.READY_MARKER}"
            "${'$'}agi_busybox" rm -rf "${'$'}agi_rootfs"
            "${'$'}agi_busybox" mv "${'$'}agi_temporary" "${'$'}agi_rootfs" || exit 69
        """.trimIndent()
        val result = InstallerShellRunner.run(command, 180, TerminalEnvironment.ANDROID)
        AndroidAgentLogger.info(
            "Debian environment action=extract outcome=${if (result.exitCode == 0) "succeeded" else "failed"} " +
                "exitCode=${result.exitCode} outputChars=${result.output.length}",
        )
        return result.exitCode == 0
    }

    private suspend fun installCommonTools(rootfs: File): InstallerCommandResult {
        val packages = AGENT_PACKAGES.joinToString(" ")
        val command = """
            export DEBIAN_FRONTEND=noninteractive
            mkdir -p /usr/local/bin
            printf '%s\n' ${aptMirrorScriptLines()} > /usr/local/bin/agi-apt || exit 70
            chmod 0755 /usr/local/bin/agi-apt || exit 70
            /usr/local/bin/agi-apt install $packages || exit ${'$'}?
            if command -v fdfind >/dev/null 2>&1; then ln -sf /usr/bin/fdfind /usr/local/bin/fd; fi
            cat > /${COMMON_TOOLS_MARKER} <<'AGI_TOOLSET_EOF'
            debian=$DEBIAN_VERSION
            toolset=$TOOLSET_REVISION
            profiles=agent
            AGI_TOOLSET_EOF
            chmod 0644 /${COMMON_TOOLS_MARKER}
        """.trimIndent()
        val result = InstallerShellRunner.run(
            command,
            COMMON_TOOLS_TIMEOUT_SECONDS,
            TerminalEnvironment.DEBIAN,
            rootfs.absolutePath,
        )
        val launchFailure = LinuxLaunchDiagnostics.extractFailureTag(result.exitCode, result.output)
        AndroidAgentLogger.info(
            "Debian environment action=install_tools outcome=${if (result.exitCode == 0) "succeeded" else "failed"} " +
                "exitCode=${result.exitCode} outputChars=${result.output.length}" +
                (launchFailure?.let { " failure=$it" }.orEmpty()),
        )
        return result
    }

    private fun rootfsDir(): File = LinuxEnvironmentPaths.rootfsDir(context, LinuxDistribution.DEBIAN)

    private fun commonToolsReady(rootfs: File): Boolean {
        val marker = File(rootfs, COMMON_TOOLS_MARKER)
        if (!baseRootfsReady(rootfs) || !marker.isFile) return false
        return runCatching {
            marker.useLines { lines -> lines.any { it.trim() == "toolset=$TOOLSET_REVISION" } }
        }.getOrDefault(false)
    }

    private fun readInstalledVersion(rootfs: File): String? = runCatching {
        File(rootfs, LinuxEnvironmentPaths.READY_MARKER).readLines()
            .firstOrNull { it.startsWith("version=") }
            ?.substringAfter('=')?.trim()
            ?.takeIf { it.matches(Regex("[0-9]+")) }
    }.getOrNull()

    internal sealed interface ToolsInstallFailure {
        data object BusyBoxUnavailable : ToolsInstallFailure
        data object BaseNotInstalled : ToolsInstallFailure
        data object EnvironmentUnavailable : ToolsInstallFailure
        data class StageFailure(val code: String, val messageRes: Int) : ToolsInstallFailure
    }

    companion object {
        internal fun classifyToolsInstallFailure(
            result: InstallerCommandResult,
            backend: LinuxExecutionBackend,
        ): ToolsInstallFailure {
            when (LinuxLaunchDiagnostics.classifyLaunchFailure(result.exitCode, result.output)) {
                LinuxLaunchDiagnostics.LaunchFailureKind.MOUNT_SETUP -> return ToolsInstallFailure.StageFailure(
                    code = if (backend == LinuxExecutionBackend.PROOT) "PROOT_WORKSPACE_FAILED" else "LINUX_MOUNT_FAILED",
                    messageRes = if (backend == LinuxExecutionBackend.PROOT) {
                        R.string.linux_proot_workspace_failed
                    } else {
                        R.string.linux_launch_mount_failed
                    },
                )
                LinuxLaunchDiagnostics.LaunchFailureKind.BUSYBOX_MISSING -> return ToolsInstallFailure.BusyBoxUnavailable
                LinuxLaunchDiagnostics.LaunchFailureKind.ENVIRONMENT_NOT_READY -> return ToolsInstallFailure.BaseNotInstalled
                LinuxLaunchDiagnostics.LaunchFailureKind.PROOT_UNAVAILABLE -> return ToolsInstallFailure.EnvironmentUnavailable
                null -> Unit
            }
            return when (result.exitCode) {
                APT_REPAIR_FAILED_EXIT_CODE -> ToolsInstallFailure.StageFailure("APT_REPAIR_FAILED", R.string.linux_debian_repair_failed)
                -1 -> ToolsInstallFailure.StageFailure("PROCESS_START_FAILED", R.string.linux_process_start_failed)
                -2 -> ToolsInstallFailure.StageFailure("INSTALL_TIMEOUT", R.string.linux_debian_install_timeout)
                else -> ToolsInstallFailure.StageFailure("APT_INSTALL_FAILED", R.string.linux_debian_install_failed)
            }
        }

        private const val DEBIAN_VERSION = "13"
        private const val COMMON_TOOLS_MARKER = ".agi-common-tools-ready"
        private const val TOOLSET_REVISION = 1
        private const val COMMON_TOOLS_TIMEOUT_SECONDS = 900L
        internal const val APT_REPAIR_FAILED_EXIT_CODE = 72
        private const val PREFLIGHT_ROOT_UNAVAILABLE = 40
        private const val PREFLIGHT_BUSYBOX_UNAVAILABLE = 41
        private const val PREFLIGHT_BUSYBOX_INCOMPLETE = 42
        private const val PREFLIGHT_ENVIRONMENT_UNAVAILABLE = 43
        private val installMutex = Mutex()

        internal fun baseRootfsReady(rootfs: File): Boolean =
            LinuxEnvironmentPaths.rootfsReady(rootfs.absolutePath)

        internal val AGENT_PACKAGES = listOf(
            "bash", "ca-certificates", "coreutils", "curl", "diffutils", "file", "findutils",
            "gawk", "git", "grep", "gzip", "jq", "less", "openssl", "openssh-client",
            "patch", "procps", "ripgrep", "rsync", "sed", "sqlite3", "tar", "unzip", "util-linux", "wget",
            "xz-utils", "zip", "zstd", "fd-find",
        )

        /** 真机链路只保留一个国内镜像和官方源，避免慢镜像串行拖长安装。 */
        internal val APT_MIRRORS = listOf(
            DebianAptMirror(
                id = "tuna",
                archiveBaseUrl = "https://mirrors.tuna.tsinghua.edu.cn/debian",
                securityBaseUrl = "https://security.debian.org/debian-security",
            ),
            DebianAptMirror(
                id = "official",
                archiveBaseUrl = "https://deb.debian.org/debian",
                securityBaseUrl = "https://security.debian.org/debian-security",
            ),
        )

        internal const val APT_NETWORK_CONFIG =
            "Acquire::Retries \"2\";\n" +
                "Acquire::http::Pipeline-Depth \"0\";\n" +
                "Acquire::https::Pipeline-Depth \"0\";\n" +
                "Acquire::http::Timeout \"30\";\n" +
                "Acquire::https::Timeout \"30\";\n" +
                "Acquire::ForceIPv4 \"true\";"

        /** 逐个尝试镜像并把成功者写回 sources.list，后续 apt 操作复用它。 */
        internal fun aptMirrorScript(): String = "#!/bin/sh\n${aptMirrorScriptBody()}"

        private fun aptMirrorScriptLines(): String =
            aptMirrorScript().trimEnd().lineSequence().joinToString(" ", transform = ::shellQuote)

        private fun aptMirrorScriptBody(): String {
            val mirrorCases = APT_MIRRORS.joinToString("\n") { mirror ->
                "${mirror.id}) agi_apt_archive=${shellQuote(mirror.archiveBaseUrl)}; " +
                    "agi_apt_security=${shellQuote(mirror.securityBaseUrl)} ;;"
            }
            return """
                set -u
                export LC_ALL=C DEBIAN_FRONTEND=noninteractive
                agi_apt() {
                  apt-get -o Acquire::Retries=2 -o Acquire::http::Pipeline-Depth=0 -o Acquire::http::Timeout=30 -o Acquire::https::Timeout=30 -o Acquire::ForceIPv4=true "${'$'}@"
                }
                agi_apt_write_sources() {
                  case "${'$'}1" in
                    $mirrorCases
                    *) return 64 ;;
                  esac
                  printf '%s\n' "deb ${'$'}agi_apt_archive trixie main" "deb ${'$'}agi_apt_archive trixie-updates main" "deb ${'$'}agi_apt_security trixie-security main" > /etc/apt/sources.list
                }
                agi_apt_healthy() {
                  agi_audit=${'$'}(dpkg --audit) || return 1
                  if [ -n "${'$'}agi_audit" ]; then
                    printf '%s\n' "${'$'}agi_audit" >&2
                    return 1
                  fi
                  agi_apt check
                }
                agi_apt_repair() {
                  agi_apt_healthy && return 0
                  # 配置可能被缺失依赖阻塞，交给 APT 修复后必须再次配置并验证。
                  if dpkg --configure -a && agi_apt_healthy; then return 0; fi
                  agi_apt --fix-broken --no-remove install -y --no-install-recommends || return 1
                  dpkg --configure -a && agi_apt_healthy
                }
                case "${'$'}{1:-}" in
                  install) agi_action=install; shift; [ "${'$'}#" -gt 0 ] || exit 64 ;;
                  update) agi_action=update ;;
                  *) echo 'usage: agi-apt install PACKAGE... | update' >&2; exit 64 ;;
                esac
                for agi_apt_mirror in ${APT_MIRRORS.joinToString(" ") { it.id }}; do
                  agi_apt_write_sources "${'$'}agi_apt_mirror" || exit 65
                  agi_apt --error-on=any update || continue
                  [ "${'$'}agi_action" != update ] || exit 0
                  agi_apt_repair || exit $APT_REPAIR_FAILED_EXIT_CODE
                  if agi_apt install -y --no-install-recommends "${'$'}@"; then
                    agi_apt_healthy || exit $APT_REPAIR_FAILED_EXIT_CODE
                    exit 0
                  fi
                  agi_apt_healthy || exit $APT_REPAIR_FAILED_EXIT_CODE
                done
                exit 1
            """.trimIndent()
        }

        internal fun artifactForAbis(abis: List<String>): VerifiedArtifact? =
            abis.firstNotNullOfOrNull { abi ->
                when (abi) {
                    "arm64-v8a" -> debianArtifact(
                        id = "debian-trixie-aarch64-pd-v4.29.0",
                        fileName = "debian-trixie-aarch64-pd-v4.29.0.tar.xz",
                        sha256 = "3834a11cbc6496935760bdc20cca7e2c25724d0cd8f5e4926da8fd5ca1857918",
                        sizeBytes = 35_409_704L,
                    )
                    "x86_64" -> debianArtifact(
                        id = "debian-trixie-x86_64-pd-v4.29.0",
                        fileName = "debian-trixie-x86_64-pd-v4.29.0.tar.xz",
                        sha256 = "4b8f33b80a10d734ff935e5934588572f860c0c38a68bf91db59af0580370716",
                        sizeBytes = 36_728_936L,
                    )
                    else -> null
                }
            }

        private fun debianArtifact(
            id: String,
            fileName: String,
            sha256: String,
            sizeBytes: Long,
        ): VerifiedArtifact {
            val officialUrl = "https://github.com/termux/proot-distro/releases/download/v4.29.0/$fileName"
            return VerifiedArtifact(
                id = id,
                version = DEBIAN_VERSION,
                fileName = fileName,
                url = officialUrl,
                sha256 = sha256,
                sizeBytes = sizeBytes,
                preferredUrls = GITHUB_PROXY_PREFIXES.map { prefix -> prefix + officialUrl },
            )
        }

        private val GITHUB_PROXY_PREFIXES = listOf(
            "https://gh-proxy.com/",
        )
    }
}
