package com.hereliesaz.mcpserved.desktop.cloudflare

import org.junit.Assert.*
import org.junit.Test

class RelayWorkerResourceTest {
    @Test fun theRelayWorkerShipsInsideTheApp() {
        val js = RelayWorkerResourceTest::class.java.getResource("/relay/worker.js")?.readText()
        assertNotNull("relay/cloudflare/worker.js must be bundled", js)
        assertTrue(js!!.contains("export class RelayRoom"))
    }

    @Test fun portableNodeRunsNpxThroughItsOwnEntryPoint() {
        val bin = java.nio.file.Files.createTempDirectory("n").resolve("node-vX/bin")
        val cli = bin.parent.resolve("lib/node_modules/npm/bin/npx-cli.js")
        java.nio.file.Files.createDirectories(cli.parent); java.nio.file.Files.writeString(cli, "")
        val cmd = WranglerRunner(NodeRuntime.Tooling(bin, NodeRuntime.Tooling.Source.PORTABLE), "Linux").command(listOf("deploy"))
        assertEquals(bin.resolve("node").toString(), cmd[0])
        assertEquals(cli.toString(), cmd[1])
        assertEquals(listOf("--yes", "wrangler@${WranglerRunner.WRANGLER_VERSION}", "deploy"), cmd.drop(2))
    }
}
