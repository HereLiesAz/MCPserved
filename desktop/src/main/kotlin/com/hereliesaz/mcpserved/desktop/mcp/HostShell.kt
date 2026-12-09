package com.hereliesaz.mcpserved.desktop.mcp

import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.Base64
import java.util.Locale
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Runs a command with the desktop listener's existing OS identity. */
internal object HostShell {
    private const val MAX_OUTPUT_BYTES = 64 * 1024
    private const val OUTPUT_DRAIN_SECONDS = 2L
    private val serverSecrets = setOf(
        "MCPSERVED_HOST_TOKEN",
        "MCPSERVED_HOST_KEYSTORE",
        "MCPSERVED_HOST_KEYSTORE_PASSWORD",
    )

    /** Combined stdout and stderr, the shell exit status, and execution limits. */
    data class Result(val output: String, val truncated: Boolean, val exitCode: Int?, val timedOut: Boolean)

    /**
     * Invokes the platform shell without a terminal or inherited stdin.
     * Native permission checks and approval UI remain under OS control.
     */
    fun run(command: String, directory: Path?, timeoutSeconds: Long): Result {
        val builder = ProcessBuilder(shellArguments(command)).redirectErrorStream(true)
        if (directory != null) builder.directory(directory.toFile())
        builder.environment().keys.removeIf { it.uppercase(Locale.ROOT) in serverSecrets }
        val process = builder.start()
        val output = ByteArrayOutputStream()
        val drain = FutureTask {
            process.inputStream.use { input ->
                val buffer = ByteArray(8192)
                var truncated = false
                while (true) {
                    val size = input.read(buffer)
                    if (size < 0) break
                    synchronized(output) {
                        val retained = minOf(size, MAX_OUTPUT_BYTES - output.size())
                        output.write(buffer, 0, retained)
                        truncated = truncated || retained < size
                    }
                }
                truncated
            }
        }
        Thread.startVirtualThread(drain)
        try {
            process.outputStream.close()
            val exited = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!exited) stop(process)
            val truncated = try {
                drain.get(OUTPUT_DRAIN_SECONDS, TimeUnit.SECONDS)
            } catch (_: java.util.concurrent.TimeoutException) {
                true
            }
            val text = synchronized(output) { output.toByteArray().decodeToString() }
            return Result(text, truncated, if (exited) process.exitValue() else null, !exited)
        } finally {
            if (process.isAlive) stop(process)
            drain.cancel(true)
        }
    }

    private fun shellArguments(command: String): List<String> {
        if (!System.getProperty("os.name").lowercase(Locale.ROOT).startsWith("windows")) {
            return listOf("/bin/sh", "-c", command)
        }
        val shell = Path.of(checkNotNull(System.getenv("SystemRoot")), "System32",
            "WindowsPowerShell", "v1.0", "powershell.exe")
        val script = "\$ProgressPreference = 'SilentlyContinue'\n[Console]::OutputEncoding = [Text.UTF8Encoding]::new(\$false)\n$command"
        val encoded = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
        return listOf(shell.toString(), "-NoLogo", "-NoProfile", "-NonInteractive", "-OutputFormat", "Text", "-EncodedCommand", encoded)
    }

    private fun stop(process: Process) {
        val children = process.descendants().use { it.toList() }
        process.destroyForcibly()
        children.asReversed().forEach { it.destroyForcibly() }
    }
}
