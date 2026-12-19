package com.hereliesaz.mcpserved.desktop.cloudflare

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class RelayDeployerTest {
    private class Fake(val script: (List<String>, Path) -> Pair<Int, List<String>>) : RelayDeployer.Runner {
        val calls = mutableListOf<List<String>>()
        override fun wrangler(args: List<String>, cwd: Path, env: Map<String, String>, onLine: (String) -> Unit): Int {
            calls += args
            val (code, lines) = script(args, cwd)
            lines.forEach(onLine)
            return code
        }
    }

    private val deployOut = listOf("Uploaded mcpserved-relay", "  https://mcpserved-relay.ada.workers.dev")

    @Test fun skipsLoginWhenAlreadySignedIn() {
        val fake = Fake { args, cwd ->
            when (args.first()) {
                "whoami" -> 0 to listOf("You are logged in with an OAuth Token")
                else -> { assertTrue(Files.exists(cwd.resolve("worker.js"))); assertTrue(Files.exists(cwd.resolve("wrangler.toml"))); 0 to deployOut }
            }
        }
        val r = RelayDeployer(fake, { "export default {}" }).deploy()
        assertEquals(RelayDeployer.Result.Success("wss://mcpserved-relay.ada.workers.dev"), r)
        assertFalse(fake.calls.any { it.first() == "login" })
    }

    @Test fun signsInThenDeploysAndReportsTheCode() {
        var shown: Pair<String, String>? = null
        val fake = Fake { args, _ ->
            when (args.first()) {
                "whoami" -> 1 to listOf("You are not authenticated")
                "login" -> 0 to listOf("please visit:", "  https://dash.cloudflare.com/oauth2/device", "and enter the code:", "  jPqK6Qvs", "Successfully logged in.")
                else -> 0 to deployOut
            }
        }
        val r = RelayDeployer(fake, { "w" }).deploy(onDeviceCode = { u, c -> shown = u to c })
        assertTrue(r is RelayDeployer.Result.Success)
        assertEquals("https://dash.cloudflare.com/oauth2/device" to "jPqK6Qvs", shown)
        assertEquals(listOf("whoami", "login", "deploy"), fake.calls.map { it.first() }.distinct())
    }

    @Test fun anAbandonedSignInDoesNotDeploy() {
        val fake = Fake { args, _ -> if (args.first() == "whoami") 1 to emptyList() else 1 to listOf("expired") }
        val r = RelayDeployer(fake, { "w" }).deploy()
        assertTrue(r is RelayDeployer.Result.Failure)
        assertFalse(fake.calls.any { it.first() == "deploy" })
    }

    @Test fun explainsAMissingWorkersDevSubdomain() {
        val fake = Fake { args, _ ->
            when (args.first()) {
                "whoami" -> 0 to listOf("logged in")
                else -> 1 to listOf("You need to register a workers.dev subdomain before publishing")
            }
        }
        val r = RelayDeployer(fake, { "w" }).deploy() as RelayDeployer.Result.Failure
        assertTrue(r.message, r.message.contains("workers.dev"))
    }

    @Test fun cleansUpItsTempDirectory() {
        var seen: Path? = null
        val fake = Fake { args, cwd -> seen = cwd; if (args.first() == "whoami") 0 to listOf("ok") else 0 to deployOut }
        RelayDeployer(fake, { "w" }).deploy()
        assertFalse(Files.exists(requireNotNull(seen)))
    }

    @Test fun wssFromHttps() {
        assertEquals("wss://a.b.workers.dev", RelaySettings.wssFrom("https://a.b.workers.dev/"))
    }
}
