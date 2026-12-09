package com.hereliesaz.mcpserved.desktop.mcp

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
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Owns one temporary Cloudflare route and exports its private-plugin descriptor. */
internal object HostTunnel {
    private val quickUrl = Regex("""https://[a-z0-9-]+\.trycloudflare\.com(?=[\s|]|$)""")

    /** Run in the foreground so stopping the launcher also closes its public route. */
    fun run(bind: String, port: Int, oauth: HostOAuth) {
        val target = URI("https", null, bind, port, null, null, null)
        val binary = System.getenv("MCPSERVED_CLOUDFLARED")?.takeIf(String::isNotBlank) ?: "cloudflared"
        val args = mutableListOf(binary, "tunnel", "--url", target.toString(), "--no-tls-verify=false")
        System.getenv("MCPSERVED_HOST_TUNNEL_CA")?.takeIf(String::isNotBlank)?.let {
            val ca = Path.of(it).toAbsolutePath()
            require(Files.isRegularFile(ca)) { "The tunnel origin CA must be a readable PEM file." }
            args += listOf("--origin-ca-pool", ca.toString())
        }
        val config = Files.createTempFile("mcpserved-quick-tunnel-", ".yaml")
        try {
            Files.writeString(config, "{}\n")
            args += listOf("--config", config.toString())
            start(args, oauth)
        } finally {
            Files.deleteIfExists(config)
        }
    }

    private fun start(args: List<String>, oauth: HostOAuth) {
        val builder = ProcessBuilder(args).redirectErrorStream(true)
        builder.environment().keys.removeIf {
            it.startsWith("MCPSERVED_HOST_", ignoreCase = true) ||
                it.startsWith("TUNNEL_", ignoreCase = true) || it.equals("NO_TLS_VERIFY", ignoreCase = true)
        }
        val process = builder.start()
        val shutdown = Thread { process.destroyForcibly() }
        Runtime.getRuntime().addShutdownHook(shutdown)
        try {
            val advertised = CompletableFuture<String>()
            Thread.startVirtualThread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line -> quickUrl.find(line)?.value?.let(advertised::complete) }
                    }
                    advertised.completeExceptionally(IllegalStateException("cloudflared exited before reporting a Quick Tunnel URL."))
                } catch (e: Exception) {
                    advertised.completeExceptionally(e)
                }
            }
            val origin = advertised.get(45, TimeUnit.SECONDS)
            oauth.enableOrigin(origin)
            val endpoint = "$origin/mcp"
            waitForDiscovery(origin, endpoint, process)
            val archive = exportPlugin(endpoint)
            System.err.println("MCP endpoint: $endpoint")
            System.err.println("Private ChatGPT plugin: $archive")
            check(process.waitFor() == 0) { "The HTTPS tunnel stopped unexpectedly." }
        } finally {
            process.destroyForcibly()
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
