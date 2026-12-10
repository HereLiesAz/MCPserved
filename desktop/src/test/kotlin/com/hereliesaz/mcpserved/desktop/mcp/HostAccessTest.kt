package com.hereliesaz.mcpserved.desktop.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class HostAccessTest {
    private fun call(access: HostAccess, name: String, args: String = "{}"): JsonObject {
        val raw = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$name","arguments":$args}}"""
        return Json.parseToJsonElement(checkNotNull(HostMcp.dispatch(raw, access))).jsonObject["result"]!!.jsonObject
    }
    private fun denied(result: JsonObject) = result["isError"]!!.jsonPrimitive.content == "true"

    @Test fun authenticationAloneDoesNotGrantTools() {
        HostAccess(emptySet()).use { access ->
            assertTrue(denied(call(access, "session_begin")))
            assertTrue(denied(call(access, "host_list_directory", """{"path":"/"}""")))
            assertTrue(access.entries.value.any { it.denied })
        }
    }

    @Test fun scopeAndSessionAreBothRequired() {
        val file = Files.createTempFile("mcpserved-authority", ".txt")
        try {
            Files.writeString(file, "independent fixture")
            val args = """{"path":${JsonPrimitive(file.toString())}}"""
            HostAccess(setOf(HostAccess.Scope.OBSERVE)).use { access ->
                assertTrue(denied(call(access, "host_read_text", args)))
                assertFalse(denied(call(access, "session_begin", """{"ttlSec":30}""")))
                val result = call(access, "host_read_text", args)
                assertFalse(denied(result))
                assertTrue(result.toString().contains("independent fixture"))
                assertTrue(denied(call(access, "host_shell", """{"command":"not executed"}""")))
                assertFalse(denied(call(access, "session_end")))
                assertTrue(denied(call(access, "host_read_text", args)))
                access.revoke()
                assertTrue(denied(call(access, "session_begin")))
                assertTrue(access.entries.value.any { it.label == "revoke_all" })
                assertFalse(access.entries.value.toString().contains("independent fixture"))
            }
        } finally { Files.deleteIfExists(file) }
    }

    @Test fun revocationInterruptsAnAdmittedWorkerAndPreventsRenewal() {
        HostAccess(setOf(HostAccess.Scope.OBSERVE)).use { access ->
            access.begin(30)
            val entered = CountDownLatch(1)
            val finished = CountDownLatch(1)
            val failure = AtomicReference<Throwable?>()
            val thread = Thread {
                try {
                    access.execute("test_observe", HostAccess.Scope.OBSERVE) {
                        entered.countDown()
                        Thread.sleep(60_000)
                        JsonObject(mapOf("isError" to JsonPrimitive(false)))
                    }
                } catch (e: Throwable) {
                    failure.set(e)
                } finally {
                    finished.countDown()
                }
            }.apply { isDaemon = true }
            thread.start()
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                access.revoke()
                assertTrue(finished.await(5, TimeUnit.SECONDS))
                assertTrue(failure.get() is InterruptedException)
                assertNull(access.state.value)
                assertTrue(denied(call(access, "session_begin")))
            } finally {
                thread.interrupt()
            }
        }
    }

    @Test fun expiredGrantsCannotBeRenewedByClient() {
        var clock = 0L
        HostAccess(setOf(HostAccess.Scope.OBSERVE)) { clock }.use { access ->
            assertFalse(denied(call(access, "session_begin")))
            clock = 3_600_000_000_000L
            assertTrue(denied(call(access, "host_list_directory", """{"path":"/"}""")))
            assertTrue(denied(call(access, "session_begin")))
        }
    }
}
