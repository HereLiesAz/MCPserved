package com.hereliesaz.mcpserved.desktop.avd

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

enum class TunnelOption(val cliValue: String) {
    FUNNEL("funnel"),
    SERVE("serve"),
    NONE("none")
}

data class AvdStackConfig(
    val tunnelMode: TunnelOption = TunnelOption.FUNNEL,
    val dualSlot: Boolean = true,
    val mode: String = "adb",
    val avdA: String = "",
    val avdB: String = "",
    val appA: String = "",
    val appB: String = ""
)

data class AvdStackState(
    val running: Boolean = false,
    val slotAUrl: String = "",
    val slotBUrl: String = "",
    val previewAUrl: String = "http://localhost:3200",
    val previewBUrl: String = "http://localhost:3201",
    val lastError: String? = null
)

class AvdStackController(
    private val scriptsDir: File,
    private val onLog: (String) -> Unit
) {
    private val _state = MutableStateFlow(AvdStackState())
    val state: StateFlow<AvdStackState> = _state.asStateFlow()

    @Volatile
    private var process: Process? = null

    suspend fun start(config: AvdStackConfig) = withContext(Dispatchers.IO) {
        if (process?.isAlive == true) return@withContext

        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        val cmd = if (isWindows) {
            val script = File(scriptsDir, "up.ps1")
            buildList {
                add("powershell.exe")
                addAll(listOf("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", script.absolutePath))
                addAll(listOf("-TunnelMode", config.tunnelMode.cliValue))
                addAll(listOf("-Mode", config.mode))
                if (config.dualSlot) add("-Dual")
                if (config.avdA.isNotBlank()) addAll(listOf("-AvdA", config.avdA))
                if (config.avdB.isNotBlank()) addAll(listOf("-AvdB", config.avdB))
                if (config.appA.isNotBlank()) addAll(listOf("-AppA", config.appA))
                if (config.appB.isNotBlank()) addAll(listOf("-AppB", config.appB))
            }
        } else {
            val script = File(scriptsDir, "connect-or-boot.sh")
            buildList {
                add("bash")
                add(script.absolutePath)
                addAll(listOf("--mode", config.mode))
                if (config.dualSlot) add("--dual")
                if (config.avdA.isNotBlank()) addAll(listOf("--avd-a", config.avdA))
                if (config.avdB.isNotBlank()) addAll(listOf("--avd-b", config.avdB))
                if (config.appA.isNotBlank()) addAll(listOf("--app-a", config.appA))
                if (config.appB.isNotBlank()) addAll(listOf("--app-b", config.appB))
            }
        }

        try {
            val proc = ProcessBuilder(cmd)
                .redirectErrorStream(true)
                .start()
            process = proc
            _state.value = _state.value.copy(running = true, lastError = null)

            proc.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    onLog(line)
                    refreshSessionEnv()
                }
            }
            proc.waitFor()
        } catch (t: Throwable) {
            _state.value = _state.value.copy(lastError = t.message)
            onLog("[avd-stack] Error: ${t.message}")
        } finally {
            process = null
            _state.value = _state.value.copy(running = false)
        }
    }

    fun stop() {
        process?.descendants()?.forEach { it.destroyForcibly() }
        process?.destroyForcibly()
        process = null
        _state.value = _state.value.copy(running = false)
    }

    fun readSessionEnv(): Map<String, String> {
        val envFile = File(System.getProperty("user.home"), ".mcpserved/session.env")
        if (!envFile.isFile) return emptyMap()
        return envFile.readLines()
            .mapNotNull { line ->
                val idx = line.indexOf('=')
                if (idx <= 0 || line.startsWith("#")) null
                else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
            }
            .toMap()
    }

    private fun refreshSessionEnv() {
        val env = readSessionEnv()
        val urlA = env["ANDROID_MCP_URL"].orEmpty()
        val urlB = env["ANDROID_MCP_URL_B"].orEmpty()
        if (urlA.isNotEmpty() || urlB.isNotEmpty()) {
            _state.value = _state.value.copy(slotAUrl = urlA, slotBUrl = urlB)
        }
    }
}
