package com.hereliesaz.mcpserved.desktop.ui

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities

/** Owns the Ubuntu AppIndicator helper for the lifetime of the desktop window. */
internal class LinuxPanelIndicator private constructor(
    private val process: Process,
    private val directory: Path,
    private val helper: Path,
    private val icon: Path,
) : AutoCloseable {
    private val closing = AtomicBoolean(false)

    private fun listen(onReady: () -> Unit, onOpen: () -> Unit, onQuit: () -> Unit, onClosed: () -> Unit) {
        Thread.startVirtualThread {
            try {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        val action = when (line) {
                            "ready" -> onReady
                            "open" -> onOpen
                            "quit" -> onQuit
                            else -> null
                        }
                        if (action != null) SwingUtilities.invokeLater { if (!closing.get()) action() }
                    }
                }
            } finally {
                if (!closing.get()) SwingUtilities.invokeLater(onClosed)
                close()
            }
        }
    }

    override fun close() {
        if (!closing.compareAndSet(false, true)) return
        process.destroy()
        Thread.startVirtualThread {
            try {
                if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
            } finally {
                clean(directory, helper, icon)
            }
        }
    }

    companion object {
        /** Return null when no Linux desktop indicator can be launched. */
        fun start(onReady: () -> Unit, onOpen: () -> Unit, onQuit: () -> Unit, onClosed: () -> Unit): LinuxPanelIndicator? {
            if (System.getProperty("os.name") != "Linux" || System.getenv("DBUS_SESSION_BUS_ADDRESS").isNullOrBlank()) return null
            val python = Path.of("/usr/bin/python3")
            if (!Files.isExecutable(python)) return null
            val directory = runCatching { Files.createTempDirectory("mcpserved-indicator-") }.getOrNull() ?: return null
            val helper = directory.resolve("linux-indicator.py")
            val icon = directory.resolve("mcpserved.png")
            return try {
                copyResource("/linux-indicator.py", helper)
                copyResource("/icon.png", icon)
                val process = ProcessBuilder(python.toString(), "-I", helper.toString(), icon.toString())
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
                LinuxPanelIndicator(process, directory, helper, icon).also {
                    it.listen(onReady, onOpen, onQuit, onClosed)
                }
            } catch (_: Exception) {
                clean(directory, helper, icon)
                null
            }
        }

        private fun copyResource(name: String, target: Path) {
            checkNotNull(LinuxPanelIndicator::class.java.getResourceAsStream(name)).use { Files.copy(it, target) }
        }

        private fun clean(directory: Path, helper: Path, icon: Path) {
            runCatching {
                Files.deleteIfExists(helper)
                Files.deleteIfExists(icon)
                Files.deleteIfExists(directory)
            }
        }
    }
}
