package com.hereliesaz.mcpserved.desktop

import java.io.PrintWriter
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant

/**
 * Makes a failed GUI launch visible.
 *
 * The packaged Windows launcher has no console, and a throwable that escapes `main`
 * surfaces only as "Failed to launch JVM". This records the stack trace in a log and,
 * where a display exists, shows it in a dialog, so the real cause is never hidden.
 */
object CrashReport {
    val logPath: Path =
        Path.of(System.getProperty("user.home"), ".config", "mcpserved", "crash.log")

    /** Appends [error] to [path]; returns the full text written. Never throws. */
    fun record(error: Throwable, path: Path = logPath): String {
        val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        val text = "[${Instant.now()}] MCPserved ${System.getProperty("jpackage.app-version", "dev")} " +
            "on ${System.getProperty("os.name")} ${System.getProperty("os.arch")}, " +
            "Java ${System.getProperty("java.version")}\n$trace\n"
        runCatching {
            Files.createDirectories(path.parent)
            Files.writeString(path, text, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
        }
        return text
    }

    /** Records [error], prints it, and shows a dialog when a display is available. */
    fun reportGui(error: Throwable) {
        val text = record(error)
        System.err.println(text)
        runCatching {
            if (java.awt.GraphicsEnvironment.isHeadless()) return@runCatching
            val area = javax.swing.JTextArea("$text\nSaved to $logPath", 18, 90).apply { isEditable = false }
            javax.swing.JOptionPane.showMessageDialog(
                null, javax.swing.JScrollPane(area), "MCPserved failed to start",
                javax.swing.JOptionPane.ERROR_MESSAGE,
            )
        }
    }

    /** Runs the GUI; any failure on any thread is recorded and shown instead of vanishing. */
    fun guarded(block: () -> Unit) {
        Thread.setDefaultUncaughtExceptionHandler { _, e -> reportGui(e) }
        try {
            block()
        } catch (e: Throwable) {
            reportGui(e)
            System.exit(1)
        }
    }
}
