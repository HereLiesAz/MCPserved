package com.hereliesaz.mcpserved.desktop.mcp

import com.hereliesaz.mcpserved.transport.QuickTunnelOutput
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI
import java.net.ProxySelector
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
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
        probe: ((String) -> Unit)? = null,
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
            verifyLocalOrigin(target, ca)
            args += listOf("--origin-ca-pool", ca.toString())
        }
        // Auto transport first, then explicitly try TCP/HTTP2 if the edge
        // cannot be reached. Respect upstream throttling with a bounded backoff.
        // StartupFailure is never thrown for an already advertised tunnel.
        var previous: StartupFailure? = null
        repeat(3) { attempt ->
            if (attempt > 0) {
                val throttled = previous?.message?.contains("status 429") == true
                Thread.sleep((if (throttled) 30_000L else 15_000L) * attempt)
            }
            try {
                val command = if (attempt == 0) args else args + listOf("--protocol", "http2")
                start(command, oauth, probe, onReady)
                return@withCloudflaredBinary Unit
            } catch (e: StartupFailure) {
                previous?.let(e::addSuppressed)
                previous = e
            }
        }
        throw checkNotNull(previous)
    }

    /**
     * Verify the actual HTTPS listener against the exact PEM cloudflared will
     * trust. Use an isolated trust store and a direct loopback connection;
     * never change the JVM or OS trust store or disable hostname validation.
     * A 401 is the expected response, proving that the listener rejects an
     * unauthenticated request before exposing any desktop tools.
     */
    internal fun verifyLocalOrigin(target: URI, ca: Path) {
        val certificates = Files.newInputStream(ca).use {
            CertificateFactory.getInstance("X.509").generateCertificates(it)
        }
        require(certificates.isNotEmpty()) { "The tunnel origin CA contains no certificates." }
        val trust = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            certificates.forEachIndexed { index, certificate ->
                setCertificateEntry("origin-$index", certificate)
            }
        }
        val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(trust)
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, managers.trustManagers, null) }
        val request = HttpRequest.newBuilder(target.resolve("/mcp"))
            .timeout(Duration.ofSeconds(5)).GET().build()
        try {
            HttpClient.newBuilder().sslContext(tls).proxy(ProxySelector.of(null))
                .connectTimeout(Duration.ofSeconds(5)).build().use { client ->
                    val status = client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()
                    check(status == 401) { "Local HTTPS listener rejected the verification probe (HTTP $status; expected 401)." }
                }
        } catch (e: java.io.IOException) {
            throw IllegalStateException(
                "Local HTTPS certificate or listener verification failed: ${e.javaClass.simpleName}: ${e.message.orEmpty().take(200)}",
                e,
            )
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

    private fun start(args: List<String>, oauth: HostOAuth, probe: ((String) -> Unit)?, onReady: (String, Path) -> Unit) {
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
                            val event = runCatching {
                                Json.parseToJsonElement(line) as? JsonObject
                            }.getOrNull()
                            fun field(key: String): String? =
                                (event?.get(key) as? JsonPrimitive)?.content
                            val message = field("message") ?: if (event == null) line else "cloudflared event"
                            // Prechecks use structured fields rather than message text.
                            // Keep only their documented diagnostics, never headers or
                            // raw JSON fields that may contain tunnel credentials.
                            val detail = when (message) {
                                "precheck", "precheck complete" -> listOfNotNull(
                                    field("component"), field("status"), field("details"),
                                    field("hard_fail")?.let { "hard_fail=$it" },
                                    field("suggested_protocol")?.let { "protocol=$it" },
                                ).joinToString(" ")
                                else -> ""
                            }
                            synchronized(output) {
                                if (output.size >= 12) output.removeFirst()
                                output.addLast(listOf(message, detail).filter(String::isNotBlank).joinToString(": ").take(350))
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
            if (probe != null) {
                probe(endpoint)
                return
            }
            val archive = exportPlugin(endpoint)
            onReady(endpoint, archive)
            val exit = process.waitFor()
            reader.join(2_000)
            check(exit == 0) { "The HTTPS tunnel stopped unexpectedly ($exit)." + diagnostic() }
        } finally {
            process.destroyForcibly()
            origin?.let { runCatching { oauth.disableOrigin(it) } }
            // Wait for native termination before removing staged executables.
            runCatching { process.waitFor(5, TimeUnit.SECONDS) }
            runCatching { Runtime.getRuntime().removeShutdownHook(shutdown) }
        }
    }

    private fun waitForDiscovery(origin: String, endpoint: String, process: Process) {
        val request = HttpRequest.newBuilder(URI("$origin/.well-known/oauth-protected-resource/mcp"))
            .timeout(Duration.ofSeconds(4)).GET().build()
        var lastFailure = "No public response received."
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build().use { client ->
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
            while (process.isAlive && System.nanoTime() < deadline) {
                try {
                    val response = client.send(request, HttpResponse.BodyHandlers.ofString())
                    if (response.statusCode() == 200) {
                        val body = Json.parseToJsonElement(response.body()) as? JsonObject
                        if ((body?.get("resource") as? JsonPrimitive)?.content == endpoint) return
                        lastFailure = "Public OAuth discovery returned HTTP 200 but did not identify this MCP endpoint."
                    } else {
                        lastFailure = "Public OAuth discovery returned HTTP ${response.statusCode()}."
                    }
                } catch (e: java.io.IOException) {
                    lastFailure = "Public HTTPS request failed: ${e.javaClass.simpleName}: ${e.message.orEmpty().take(200)}"
                } catch (_: IllegalArgumentException) {
                    lastFailure = "Public OAuth discovery did not return valid JSON."
                }
                Thread.sleep(1_000)
            }
        }
        val stopped = if (process.isAlive) "" else " cloudflared exited (${process.exitValue()})."
        error("Quick Tunnel was assigned but public OAuth discovery never became reachable. $lastFailure$stopped")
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
