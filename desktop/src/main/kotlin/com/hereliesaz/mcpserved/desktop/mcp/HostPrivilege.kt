package com.hereliesaz.mcpserved.desktop.mcp

import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Enforces an unelevated process identity before the desktop listener opens. */
internal object HostPrivilege {
    private val windowsIntegritySid = Regex("""(?<=")S-1-16-[0-9]+(?=")""")
    private val linuxCapabilities = listOf("CapPrm", "CapEff", "CapAmb")

    /**
     * Rejects privileged identities and platforms where the launcher's privilege
     * level cannot be established. This check never requests elevation.
     */
    fun requireUnelevated() {
        val os = System.getProperty("os.name").lowercase(Locale.ROOT)
        val unelevated = runCatching {
            when {
                os.startsWith("windows") -> {
                    val systemDirectory = Path.of(checkNotNull(System.getenv("SystemRoot")), "System32")
                    val output = runProbe(systemDirectory.resolve("whoami.exe"), "/groups", "/fo", "csv", "/nh")
                    isWindowsMediumIntegrity(output)
                }
                os == "linux" -> isLinuxUnelevated(Files.readString(Path.of("/proc/self/status")))
                os == "mac os x" -> {
                    val id = Path.of("/usr/bin/id")
                    val effective = runProbe(id, "-u").trim().toLongOrNull()
                    val real = runProbe(id, "-ru").trim().toLongOrNull()
                    effective != null && effective > 0 && effective == real
                }
                else -> false
            }
        }.getOrDefault(false)
        check(unelevated) {
            "Unable to verify an unelevated desktop session. Start mcpserved host as a regular signed-in user."
        }
    }

    internal fun isWindowsMediumIntegrity(groups: String): Boolean =
        windowsIntegritySid.findAll(groups).map { it.value }.singleOrNull() == "S-1-16-8192"

    internal fun isLinuxUnelevated(status: String): Boolean {
        val fields = status.lineSequence().mapNotNull { line ->
            val separator = line.indexOf(':')
            if (separator < 0) null else line.substring(0, separator) to line.substring(separator + 1).trim()
        }.toMap()
        val uids = fields["Uid"]?.split(Regex("""\s+"""))?.map { it.toLongOrNull() } ?: return false
        val uid = uids.firstOrNull() ?: return false
        return uid > 0 && uids.size == 4 && uids.all { it == uid } &&
            linuxCapabilities.all { field -> fields[field]?.toULongOrNull(16) == 0uL }
    }

    private fun runProbe(executable: Path, vararg arguments: String): String {
        check(executable.isAbsolute && Files.isRegularFile(executable))
        val process = ProcessBuilder(listOf(executable.toString()) + arguments)
            .redirectErrorStream(true)
            .start()
        return try {
            check(process.waitFor(3, TimeUnit.SECONDS) && process.exitValue() == 0)
            process.inputStream.use { it.readNBytes(64 * 1024 + 1).also { bytes ->
                check(bytes.size <= 64 * 1024)
            }.decodeToString() }
        } finally {
            if (process.isAlive) process.destroyForcibly()
            process.inputStream.close()
        }
    }
}
