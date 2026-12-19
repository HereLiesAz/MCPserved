package com.hereliesaz.mcpserved.desktop.cloudflare

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Deploys the relay Worker to the user's own Cloudflare account and returns its address.
 *
 * Authorization is Cloudflare's OAuth: `wrangler login --device` shows a code the user
 * approves in a browser, after which every step here is scripted. Nothing runs through
 * anyone else's account. [NodeRuntime] supplies Node if the machine has none.
 *
 * Process work goes through [Runner] so the sequencing and failure handling are tested
 * without Cloudflare or Node.
 */
class RelayDeployer(
    private val runner: Runner,
    private val workerSource: () -> String,
    private val accountId: String? = null,
) {
    /** Runs `wrangler <args>` in [cwd], streaming each output line to [onLine]; returns the exit code. */
    fun interface Runner {
        fun wrangler(args: List<String>, cwd: Path, env: Map<String, String>, onLine: (String) -> Unit): Int
    }

    sealed interface Result {
        data class Success(val wssUrl: String) : Result
        data class Failure(val message: String) : Result
    }

    fun deploy(
        onStatus: (String) -> Unit = {},
        onDeviceCode: (url: String, code: String) -> Unit = { _, _ -> },
    ): Result {
        val dir = Files.createTempDirectory("mcpserved-relay-")
        try {
            val env = buildMap { accountId?.let { put("CLOUDFLARE_ACCOUNT_ID", it) } }

            onStatus("Checking your Cloudflare sign-in…")
            var signedOut = false
            val whoami = runner.wrangler(listOf("whoami"), dir, env) { if (it.contains("not authenticated", ignoreCase = true)) signedOut = true }
            val loggedIn = whoami == 0 && !signedOut
            if (!loggedIn) {
                onStatus("Approve the sign-in in your browser.")
                var approved = false
                var announced = false
                val seen = StringBuilder()
                val code = runner.wrangler(listOf("login", "--device"), dir, env) { line ->
                    // The URL and the code arrive on different lines, so parse what has accumulated.
                    seen.appendLine(line)
                    if (!announced) WranglerOutput.deviceLogin(seen.toString())?.let { announced = true; onDeviceCode(it.url, it.code) }
                    if (WranglerOutput.loggedIn(line)) approved = true
                }
                if (code != 0 || !approved) {
                    return Result.Failure("Cloudflare sign-in was not completed. Run Set up relay again and approve the request within five minutes.")
                }
            }

            onStatus("Uploading the relay to your account…")
            Files.writeString(dir.resolve("worker.js"), workerSource())
            Files.writeString(dir.resolve("wrangler.toml"), WRANGLER_TOML)
            val out = StringBuilder()
            val exit = runner.wrangler(listOf("deploy"), dir, env) { out.appendLine(it) }
            if (exit != 0) return Result.Failure(failureMessage(out.toString()))
            val url = WranglerOutput.workerUrl(out.toString())
                ?: return Result.Failure("The relay deployed, but Cloudflare did not report its address. Open Workers & Pages in your Cloudflare dashboard to copy it.")
            return Result.Success(RelaySettings.wssFrom(url))
        } catch (e: IOException) {
            return Result.Failure("Could not run the setup tools: ${e.message}")
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    internal fun failureMessage(output: String): String = when {
        output.contains("more than one account", ignoreCase = true) ->
            "Your Cloudflare login has more than one account. Choose one and try again with that account selected."
        output.contains("workers.dev subdomain", ignoreCase = true) ->
            "Your Cloudflare account has no workers.dev address yet. Open Workers & Pages in the Cloudflare dashboard once to create it, then try again."
        else -> "Cloudflare rejected the deploy: " + output.lines().lastOrNull { it.isNotBlank() }.orEmpty().take(300)
    }

    private companion object {
        /** Mirrors relay/cloudflare/wrangler.toml minus the commented-out custom-domain block. */
        val WRANGLER_TOML = """
            name = "mcpserved-relay"
            main = "worker.js"
            compatibility_date = "2024-09-01"

            [[durable_objects.bindings]]
            name = "RELAY_ROOM"
            class_name = "RelayRoom"

            [[migrations]]
            tag = "v1"
            new_sqlite_classes = ["RelayRoom"]
        """.trimIndent() + "\n"
    }
}
