package com.hereliesaz.mcpserved.desktop.mcp

import com.hereliesaz.mcpserved.transport.QuickTunnelOutput
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Owns one temporary Cloudflare route and exports its private-plugin descriptor. */
internal object HostTunnel {
    private class StartupFailure(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

    /** Run in the foreground so stopping the launcher also closes its public route. */
    fun run(
        bind: String, port: Int, oauth: HostOAuth,
        originCa: Path? = null,
        stopAfterReady: Boolean = false,
        onReady: (String, Path) -> Unit = { endpoint, archive ->
            System.err.println("MCP endpoint: $endpoint")
            System.err.println("Private ChatGPT plugin: $archive")
        },
    ) = withCloudflaredBinary { binary ->
        val target = URI("https", null, bind, port, null, null, null)
        // The pinned CLI treats --config= as no config file. Do not read a
        // user's default named-tunnel YAML. Keep origin verification enabled.
        val args = mutableListOf(binary, "tunnel", "--config=", "--no-autoupdate",
            "--loglevel", "info", "--output", "json", "--url", target.toString(), "--no-tls-verify=false")
        (originCa ?: System.getenv("MCPSERVED_HOST_TUNNEL_CA")?.takeIf(String::isNotBlank)?.let(Path::of))?.let {
            val ca = it.toAbsolutePath()
            require(Files.isRegularFile(ca)) { "The tunnel origin CA must be a readable PEM file." }
            args += listOf("--origin-ca-pool", ca.toString())
        }
        try {
            start(args, oauth, stopAfterReady, onReady)
        } catch (e: StartupFailure) {
            // A short, bounded retry covers transient provisioning/edge failure.
            // Never reconnect silently after a tunnel has been advertised to the user.
            Thread.sleep(1_000)
            try {
                start(args, oauth, stopAfterReady, onReady)
            } catch (second: StartupFailure) {
                second.addSuppressed(e)
                throw second
            }
        }
    }

    /**
     * Resolve the installed helper without modifying the installation. Compose's
     * jpackage resource copy drops POSIX execute bits; stage such a resource in a
     * private, owner-only temporary directory for the lifetime of the invocation.
     * Explicit overrides are honored outside the installed-helper diagnostic.
     */
    private fun <T> withCloudflaredBinary(requireBundled: Boolean = false, action: (String) -> T): T {
        if (!requireBundled) {
            System.getenv("MCPSERVED_CLOUDFLARED")?.takeIf(String::isNotBlank)?.let { return action(it) }
        }
        val windows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
        val filename = if (windows) "cloudflared.exe" else "cloudflared"
        val resources = System.getProperty("compose.application.resources.dir")?.takeIf(String::isNotBlank)
        if (resources == null) {
            check(!requireBundled) { "No packaged application resources were provided." }
            return action(filename)
        }
        val bundled = Path.of(resources).resolve(filename).toAbsolutePath()
        check(Files.isRegularFile(bundled)) { "The installed MCPserved package is missing its bundled cloudflared. Reinstall the current release." }
        if (windows || Files.isExecutable(bundled)) return action(bundled.toString())

        val ownerOnly = PosixFilePermissions.fromString("rwx------")
        val directory = Files.createTempDirectory("mcpserved-cloudflared-", PosixFilePermissions.asFileAttribute(ownerOnly))
        val binary = directory.resolve(filename)
        try {
            Files.copy(bundled, binary)
            Files.setPosixFilePermissions(binary, ownerOnly)
            check(Files.isExecutable(binary)) { "The temporary cloudflared executable cannot be run." }
            return action(binary.toString())
        } finally {
            Files.deleteIfExists(binary)
            Files.deleteIfExists(directory)
        }
    }

    /** Verify the bundled helper through the same execution path as a tunnel, without network access. */
    fun checkBundledBinary(): String = withCloudflaredBinary(requireBundled = true) { binary ->
        val process = ProcessBuilder(binary, "--version").redirectErrorStream(true).start()
        try {
            check(process.waitFor(15, TimeUnit.SECONDS)) { "cloudflared version check timed out." }
            val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
            check(process.exitValue() == 0 && output.isNotBlank()) { "cloudflared version check failed." }
            output
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private fun start(args: List<String>, oauth: HostOAuth, stopAfterReady: Boolean, onReady: (String, Path) -> Unit) {
        val builder = ProcessBuilder(args).redirectErrorStream(true)
        builder.environment().keys.removeIf {
            it.startsWith("MCPSERVED_HOST_", ignoreCase = true) ||
                it.startsWith("TUNNEL_", ignoreCase = true) || it.equals("NO_TLS_VERIFY", ignoreCase = true) ||
                it.equals("NO_AUTOUPDATE", ignoreCase = true)
        }
        val process = try {
            builder.start()
        } catch (e: java.io.IOException) {
            throw IllegalStateException("Couldn’t start cloudflared. Reinstall MCPserved or set MCPSERVED_CLOUDFLARED to a working executable path.", e)
        }
        val shutdown = Thread { process.destroyForcibly() }
        Runtime.getRuntime().addShutdownHook(shutdown)
        val output = ArrayDeque<String>()
        fun diagnostic(): String = synchronized(output) {
            if (output.isEmpty()) "" else "\ncloudflared output:\n" + output.joinToString("\n")
        }
        var origin: String? = null
        try {
            val advertised = CompletableFuture<String>()
            val reader = Thread.startVirtualThread {
                try {
                    process.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                        lines.forEach { line ->
                            val message = runCatching {
                                (Json.parseToJsonElement(line) as? JsonObject)?.get("message")
                                    .let { (it as? JsonPrimitive)?.content }
                            }.getOrNull() ?: line
                            // Retain bounded human-readable messages, not structured fields
                            // (which can include credentials), headers or debug output.
                            synchronized(output) {
                                if (output.size >= 8) output.removeFirst()
                                output.addLast(message.take(300))
                            }
                            QuickTunnelOutput.originIn(message)?.let(advertised::complete)
                        }
                    }
                    val exit = process.waitFor()
                    advertised.completeExceptionally(StartupFailure(
                        "cloudflared exited ($exit) before reporting a Quick Tunnel URL." + diagnostic()))
                } catch (e: Exception) {
                    advertised.completeExceptionally(StartupFailure(
                        "Could not read cloudflared startup output." + diagnostic(), e))
                }
            }
            val readyOrigin = try {
                advertised.get(45, TimeUnit.SECONDS)
            } catch (e: ExecutionException) {
                throw (e.cause as? StartupFailure ?: StartupFailure("Quick Tunnel startup failed." + diagnostic(), e))
            } catch (e: TimeoutException) {
                throw StartupFailure("cloudflared did not announce a Quick Tunnel URL within 45 seconds." + diagnostic(), e)
            }
            origin = readyOrigin
            oauth.enableOrigin(readyOrigin)
            val endpoint = "$readyOrigin/mcp"
            try {
                waitForDiscovery(readyOrigin, endpoint, process)
            } catch (e: IllegalStateException) {
                throw StartupFailure(e.message.orEmpty() + diagnostic(), e)
            }
            if (stopAfterReady) {
                onReady(endpoint, Path.of("."))
                return
            }
            val archive = exportPlugin(endpoint)
            onReady(endpoint, archive)
            val exit = process.waitFor()
            reader.join(2_000)
            check(exit == 0) { "The HTTPS tunnel stopped unexpectedly ($exit)." + diagnostic() }
        } finally {
            origin?.let(oauth::disableOrigin)
            process.destroyForcibly()
            // Wait for native termination before removing staged executables.
            runCatching { process.waitFor(5, TimeUnit.SECONDS) }
            runCatching { Runtime.getRuntime().removeShutdownHook(shutdown) }
        }
    }

    private fun waitForDiscovery(origin: String, endpoint: String, process: Process) {
        val request = HttpRequest.newBuilder(URI("$origin/.well-known/oauth-protected-resource/mcp"))
            .timeout(Duration.ofSeconds(4)).GET().build()
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build().use { client ->
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
            while (process.isAlive && System.nanoTime() < deadline) {
                val ready = try {
                    val response = client.send(request, HttpResponse.BodyHandlers.ofString())
                    val body = if (response.statusCode() == 200) Json.parseToJsonElement(response.body()) as? JsonObject else null
                    (body?.get("resource") as? JsonPrimitive)?.content == endpoint
                } catch (_: java.io.IOException) {
                    false
                } catch (_: IllegalArgumentException) {
                    false
                }
                if (ready) return
                Thread.sleep(500)
            }
        }
        error("The tunnel did not reach the HTTPS listener. Verify the origin certificate and CA.")
    }

    private fun exportPlugin(endpoint: String): Path {
        val dir = Path.of(System.getProperty("user.home"), ".config", "mcpserved")
        Files.createDirectories(dir)
        val archive = dir.resolve("mcpserved-desktop-plugin.zip")
        val tmp = Files.createTempFile(dir, "desktop-plugin-", ".zip")
        try {
            ZipOutputStream(Files.newOutputStream(tmp)).use { zip ->
                fun entry(name: String, bytes: ByteArray) {
                    zip.putNextEntry(ZipEntry("mcpserved-desktop/$name"))
                    zip.write(bytes)
                    zip.closeEntry()
                }
                entry("plugin.json", """
                    {"${'$'}schema":"https://agent-plugins.org/schemas/1.0.0/plugin.schema.json",
                     "name":"mcpserved-desktop","version":"0.1.0",
                     "description":"Use the MCPServed HTTPS listener on your computer.",
                     "author":{"name":"HereLiesAz"},
                     "extensions":{"com.openai":{"interface":{
                       "displayName":"MCPServed Desktop","shortDescription":"Connect to your computer",
                       "longDescription":"Connect to the running desktop server through OAuth.",
                       "developerName":"HereLiesAz","category":"Productivity",
                       "logo":"assets/icon.png","composerIcon":"assets/icon.png"
                     }}}}
                """.trimIndent().toByteArray())
                entry("mcp.json", """
                    {"${'$'}schema":"https://agent-plugins.org/schemas/1.0.0/mcp.schema.json",
                     "mcpServers":{"mcpserved-desktop":{"type":"streamable-http","url":${JsonPrimitive(endpoint)}}}}
                """.trimIndent().toByteArray())
                val icon = checkNotNull(HostTunnel::class.java.getResourceAsStream("/icon.png"))
                entry("assets/icon.png", icon.use { it.readBytes() })
            }
            Files.move(tmp, archive, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return archive
        } finally {
            Files.deleteIfExists(tmp)
        }
    }
}
