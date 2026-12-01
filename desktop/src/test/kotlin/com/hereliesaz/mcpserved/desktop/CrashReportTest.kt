package com.hereliesaz.mcpserved.desktop

import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class CrashReportTest {
    @Test
    fun recordsStackTraceAndAppends() {
        val dir = Files.createTempDirectory("mcpserved-crash-")
        val log = dir.resolve("nested").resolve("crash.log")
        try {
            val first = CrashReport.record(IllegalStateException("boom-one"), log)
            CrashReport.record(RuntimeException("boom-two"), log)
            assertTrue(first.contains("boom-one") && first.contains("CrashReportTest"))
            val written = Files.readString(log)
            assertTrue(written.contains("boom-one") && written.contains("boom-two"))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun unwritableLogDoesNotThrow() {
        val file = Files.createTempFile("mcpserved-crash-", ".tmp")
        try {
            // Parent is a regular file, so the log cannot be created.
            CrashReport.record(RuntimeException("x"), file.resolve("crash.log"))
        } finally {
            Files.deleteIfExists(file)
        }
    }
}
