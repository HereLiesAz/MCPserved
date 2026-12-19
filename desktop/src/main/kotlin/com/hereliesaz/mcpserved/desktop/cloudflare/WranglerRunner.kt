package com.hereliesaz.mcpserved.desktop.cloudflare

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** Runs `wrangler` through the Node that [NodeRuntime] found or fetched. */
class WranglerRunner(
    private val tooling: NodeRuntime.Tooling,
    private val os: String = System.getProperty("os.name"),
) : RelayDeployer.Runner {

    override fun wrangler(args: List<String>, cwd: Path, env: Map<String, String>, onLine: (String) -> Unit): Int {
        val pb = ProcessBuilder(command(args)).directory(cwd.toFile()).redirectErrorStream(true)
        pb.environment().apply {
            putAll(env)
            put("NO_COLOR", "1")
            put("WRANGLER_SEND_METRICS", "false")
            put("WRANGLER_HIDE_BANNER", "true")
            if (tooling.source == NodeRuntime.Tooling.Source.PORTABLE) {
                val sep = if (NodeRuntime.isWindows(os)) ";" else ":"
                put("PATH", tooling.bin.toString() + sep + (get("PATH") ?: ""))
            }
        }
        val process = pb.start()
        process.outputStream.close() // never wait on a prompt nobody can answer
        val reader = Thread { process.inputStream.bufferedReader().forEachLine(onLine) }.apply { isDaemon = true; start() }
        val limit = if (args.firstOrNull() == "login") 6L else 4L
        if (!process.waitFor(limit, TimeUnit.MINUTES)) {
            process.destroyForcibly()
            throw IOException("wrangler ${args.first()} timed out after $limit minutes")
        }
        reader.join(2_000)
        return process.exitValue()
    }

    internal fun command(args: List<String>): List<String> {
        val tail = listOf("--yes", "wrangler@$WRANGLER_VERSION") + args
        return when {
            tooling.source == NodeRuntime.Tooling.Source.PORTABLE -> {
                // Run npm's own entry point with the private node: no shell, no .cmd shim.
                val root = tooling.bin.let { if (NodeRuntime.isWindows(os)) it else it.parent }
                val cli = if (NodeRuntime.isWindows(os)) root.resolve("node_modules/npm/bin/npx-cli.js")
                else root.resolve("lib/node_modules/npm/bin/npx-cli.js")
                check(Files.isRegularFile(cli)) { "The private Node is missing npx; delete ${root} and retry." }
                listOf(tooling.bin.resolve(NodeRuntime.executable("node")).toString(), cli.toString()) + tail
            }
            NodeRuntime.isWindows(os) -> listOf("cmd", "/c", "npx.cmd") + tail
            else -> listOf("npx") + tail
        }
    }

    companion object {
        /** The wrangler release the relay setup is exercised against (>= 4.119 for `login --device`). */
        const val WRANGLER_VERSION = "4.176.0"
    }
}
