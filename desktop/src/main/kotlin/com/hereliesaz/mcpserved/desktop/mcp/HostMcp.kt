package com.hereliesaz.mcpserved.desktop.mcp

import com.hereliesaz.mcpserved.desktop.net.str
import com.hereliesaz.mcpserved.desktop.service.ServiceInstaller
import kotlinx.serialization.json.*
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch

/** Opt-in MCP endpoint for the computer running the desktop application. */
object HostMcp {
    private const val PROTOCOL_VERSION = "2025-06-18"
    private const val MAX_FILE_BYTES = 64 * 1024
    private const val MAX_DIRECTORY_ENTRIES = 256
    private val supportedVersions = setOf("2025-03-26", PROTOCOL_VERSION)
    private val tools = mapOf(
        "session_begin" to "Open a bounded control session after the local operator grants authority.",
        "session_end" to "End the current local control session.",
        "host_shell" to "Run a shell command with the signed-in user's authority.",
        "host_list_directory" to "List up to $MAX_DIRECTORY_ENTRIES entries in an absolute host directory.",
        "host_read_text" to "Read a host UTF-8 text file up to $MAX_FILE_BYTES bytes by absolute path.",
    )
    private val sessionSchema = Json.parseToJsonElement("""{"type":"object","properties":{"ttlSec":{"type":"integer","minimum":30,"maximum":1800}},"additionalProperties":false}""")
    private val emptySchema = Json.parseToJsonElement("""{"type":"object","properties":{},"additionalProperties":false}""")
    private val pathSchema = Json.parseToJsonElement(
        """{"type":"object","properties":{"path":{"type":"string"}},"required":["path"],"additionalProperties":false}""",
    )

    private val shellSchema = Json.parseToJsonElement(
        """{"type":"object","properties":{"command":{"type":"string","minLength":1},"cwd":{"type":"string"},"timeoutSeconds":{"type":"integer","minimum":1,"maximum":120}},"required":["command"],"additionalProperties":false}""",
    )

    /** Start an authenticated TLS listener. The caller owns its lifetime. */
    internal fun open(
        bind: String, port: Int, keyStore: Path, password: CharArray, token: String, access: HostAccess, oauth: HostHttps.OAuth? = null,
    ): HostHttps {
        try {
            HostPrivilege.requireUnelevated()
            require(port in 1..65535) { "Port must be between 1 and 65535." }
            return HostHttps(InetAddress.getByName(bind), port, keyStore, password, token, { body -> dispatch(body, access) }, oauth)
        } finally {
            password.fill('\u0000')
        }
    }

    /** Start the HTTPS listener in the foreground until the launcher shuts down. */
    fun run() {
        run(environmentSettings())
    }

    /** Open an opt-in, temporary Cloudflare route for ChatGPT's OAuth flow. */
    internal fun runTunnel() {
        val settings = environmentSettings()
        val bind = requireNotNull(settings.str("bind"))
        require(InetAddress.getByName(bind).isLoopbackAddress) { "The Quick Tunnel requires a loopback bind." }
        val port = requireNotNull(settings.str("port")).toInt()
        val token = requireNotNull(settings.str("token"))
        val oauth = HostOAuth(token)
        val keyStore = Path.of(requireNotNull(settings.str("keystore")))
        val password = requireNotNull(settings.str("password")).toCharArray()
        HostAccess(HostAccess.parseScopes(settings.str("scopes"))).use { access ->
            open(bind, port, keyStore, password, token, access, oauth).use { HostTunnel.run(bind, it.port(), oauth) }
        }
    }

    /** Start an isolated loopback TLS server for the GUI's ChatGPT connection. */
    internal fun connectChatGpt(token: String, access: HostAccess, onReady: (String, Path) -> Unit) {
        HostPrivilege.requireUnelevated()
        withChatGptTunnel(token, { body -> dispatch(body, access) }, onReady = onReady)
    }

    /** Same listener, certificate, OAuth and tunnel path for production and the inert probe. */
    private fun withChatGptTunnel(
        token: String, handler: (String) -> String?, stopAfterReady: Boolean = false,
        onReady: (String, Path) -> Unit,
    ) {
        val oauth = HostOAuth(token)
        val address = HostLoopbackTls.ADDRESS
        HostLoopbackTls.use { keyStore, password, ca ->
            HostHttps(InetAddress.getByName(address), 0, keyStore, password, token, handler, oauth).use {
                HostTunnel.run(address, it.port(), oauth, ca, stopAfterReady, onReady)
            }
        }
    }

    /**
     * Native package live probe. No local host tool dispatcher is installed,
     * so even an elevated CI runner exposes no machine authority. The random
     * bearer is never printed and the ephemeral listener closes after the probe.
     */
    internal fun checkQuickTunnel() {
        val token = java.util.HexFormat.of().formatHex(ByteArray(32).also(java.security.SecureRandom()::nextBytes))
        val expected = """{"jsonrpc":"2.0","id":73,"result":{}}"""
        val input = """{"jsonrpc":"2.0","id":73,"method":"ping"}"""
        withChatGptTunnel(token, { body ->
            if (body == input) expected else """{"jsonrpc":"2.0","id":null,"error":{"code":-32601,"message":"Probe only"}}"""
        }, stopAfterReady = true) { endpoint, _ ->
            java.net.http.HttpClient.newBuilder()
                .connectTimeout(java.time.Duration.ofSeconds(10)).build().use { client ->
                    fun request(bearer: String?): java.net.http.HttpResponse<String> {
                        val builder = java.net.http.HttpRequest.newBuilder(java.net.URI(endpoint))
                            .timeout(java.time.Duration.ofSeconds(15)).header("Content-Type", "application/json")
                            .POST(java.net.http.HttpRequest.BodyPublishers.ofString(input))
                        if (bearer != null) builder.header("Authorization", "Bearer $bearer")
                        return client.send(builder.build(), java.net.http.HttpResponse.BodyHandlers.ofString())
                    }
                    check(request(null).statusCode() == 401) { "Public tunnel failed the unauthenticated rejection check." }
                    val result = request(token)
                    check(result.statusCode() == 200 && result.body() == expected) {
                        "Public tunnel failed authenticated MCP ping (HTTP ${result.statusCode()})."
                    }
                }
        }
        println("Quick Tunnel live smoke passed")
    }

    /** Register the listener using the same settings as the foreground command. */
    internal fun installService() {
        HostPrivilege.requireUnelevated()
        val settings = environmentSettings()
        val address = InetAddress.getByName(requireNotNull(settings.str("bind")))
        require(address.isLoopbackAddress || address.isSiteLocalAddress) { "Choose a loopback or private LAN address." }
        require((settings.str("port")?.toIntOrNull() ?: 0) in 1..65535) { "Port must be between 1 and 65535." }
        require(settings.str("token")?.matches(Regex("[a-fA-F0-9]{64}")) == true) {
            "The bearer token must be 64 hexadecimal characters."
        }
        ServiceInstaller.installHost(settings.toString())
    }

    /** Run inside the native per-user service manager using persisted settings. */
    internal fun runService() = run(Json.parseToJsonElement(ServiceInstaller.readHostConfig()).jsonObject)

    private fun environmentSettings(): JsonObject = buildJsonObject {
        put("bind", System.getenv("MCPSERVED_HOST_BIND") ?: "127.0.0.1")
        put("port", System.getenv("MCPSERVED_HOST_PORT") ?: "8792")
        put("keystore", Path.of(requiredEnv("MCPSERVED_HOST_KEYSTORE")).toAbsolutePath().toString())
        put("token", requiredEnv("MCPSERVED_HOST_TOKEN"))
        put("password", requiredEnv("MCPSERVED_HOST_KEYSTORE_PASSWORD"))
        put("scopes", HostAccess.parseScopes(System.getenv("MCPSERVED_HOST_SCOPES")).joinToString(",") { it.name })
    }

    private fun run(settings: JsonObject) {
        val bind = requireNotNull(settings.str("bind"))
        val port = requireNotNull(settings.str("port")).toInt()
        val keyStore = Path.of(requireNotNull(settings.str("keystore")))
        val token = requireNotNull(settings.str("token"))
        val password = requireNotNull(settings.str("password")).toCharArray()
        HostAccess(HostAccess.parseScopes(settings.str("scopes"))).use { access ->
            open(bind, port, keyStore, password, token, access).use { server ->
                val stop = CountDownLatch(1)
                val shutdown = Thread {
                    access.revoke()
                    server.close()
                    stop.countDown()
                }
                Runtime.getRuntime().addShutdownHook(shutdown)
                try {
                    System.err.println("MCPserved desktop HTTPS ready on port ${server.port()}, path /mcp")
                    stop.await()
                } finally {
                    if (stop.count > 0) Runtime.getRuntime().removeShutdownHook(shutdown)
                }
            }
        }
    }

    private fun requiredEnv(name: String): String =
        System.getenv(name)?.takeIf { it.isNotBlank() } ?: error("$name is required.")

    internal fun dispatch(body: String, access: HostAccess): String? {
        val message = try {
            Json.parseToJsonElement(body)
        } catch (_: IllegalArgumentException) {
            return response(JsonNull, "error", error(-32700, "Parse error"))
        }
        val request = message as? JsonObject
        val method = request?.get("method") as? JsonPrimitive
        val id = request?.get("id")
        if (request?.str("jsonrpc") != "2.0" || method?.isString != true ||
            (id != null && (id !is JsonPrimitive || id == JsonNull || id.booleanOrNull != null && !id.isString))) {
            return response(JsonNull, "error", error(-32600, "Invalid request"))
        }
        if (id == null) return null

        val params = request["params"] as? JsonObject
        val result = when (method.content) {
            "initialize" -> buildJsonObject {
                val requested = params?.str("protocolVersion")?.takeIf { it in supportedVersions }
                put("protocolVersion", requested ?: PROTOCOL_VERSION)
                putJsonObject("serverInfo") {
                    put("name", "mcpserved-desktop-host")
                    put("version", "0.1.0")
                }
                putJsonObject("capabilities") { putJsonObject("tools") {} }
            }
            "ping" -> buildJsonObject {}
            "tools/list" -> buildJsonObject {
                putJsonArray("tools") {
                    tools.forEach { (name, description) ->
                        addJsonObject {
                            put("name", name)
                            put("description", description)
                            put("inputSchema", when (name) {
                                "session_begin" -> sessionSchema
                                "session_end" -> emptySchema
                                "host_shell" -> shellSchema
                                else -> pathSchema
                            })
                        }
                    }
                }
            }
            "tools/call" -> {
                val name = params?.str("name")
                if (name !in tools.keys) return response(id, "error", error(-32602, "Unknown tool"))
                try {
                    val supplied = params?.get("arguments")
                    require(supplied == null || supplied is JsonObject) { "Arguments must be an object." }
                    val args = supplied as? JsonObject
                    when (name) {
                        "session_begin" -> {
                            require(args == null || args.keys.all { it == "ttlSec" }) { "Expected only ttlSec." }
                            val ttl = args?.get("ttlSec")?.let {
                                require(it is JsonPrimitive && !it.isString && it.intOrNull != null) { "ttlSec must be an integer." }
                                it.int
                            } ?: 300
                            val state = access.begin(ttl)
                            toolResult(buildJsonObject {
                                put("sessionId", state.id)
                                put("expiresAtEpochMs", state.expiresAtEpochMs)
                            }.toString())
                        }
                        "session_end" -> {
                            require(args == null || args.isEmpty()) { "Expected no arguments." }
                            access.end()
                            toolResult("Session ended.")
                        }
                        else -> access.execute(checkNotNull(name),
                            if (name == "host_shell") HostAccess.Scope.SHELL else HostAccess.Scope.OBSERVE) {
                            callTool(checkNotNull(name), args)
                        }
                    }
                } catch (e: Exception) {
                    toolResult(e.message ?: "Local control request failed.", failed = true)
                }
            }
            else -> return response(id, "error", error(-32601, "Method not found"))
        }
        return response(id, "result", result)
    }

    private fun callTool(name: String, args: JsonObject?): JsonObject {
        return try {
            if (name == "host_shell") return runShell(args)
            val pathValue = args?.get("path") as? JsonPrimitive
            require(pathValue?.isString == true && args.size == 1) { "An absolute path is required." }
            val path = Path.of(checkNotNull(pathValue).content)
            require(path.isAbsolute) { "An absolute path is required." }
            val output = when (name) {
                "host_list_directory" -> Files.list(path).use { entries ->
                    val names = entries.limit(MAX_DIRECTORY_ENTRIES.toLong() + 1).map {
                        JsonPrimitive(it.fileName.toString())
                    }.toList()
                    buildJsonObject {
                        put("entries", JsonArray(names.take(MAX_DIRECTORY_ENTRIES)))
                        put("truncated", names.size > MAX_DIRECTORY_ENTRIES)
                    }.toString()
                }
                "host_read_text" -> {
                    require(Files.isRegularFile(path)) { "The path must refer to a regular file." }
                    Files.newInputStream(path).use {
                        val bytes = it.readNBytes(MAX_FILE_BYTES + 1)
                        require(bytes.size <= MAX_FILE_BYTES) { "File exceeds $MAX_FILE_BYTES bytes." }
                        bytes.decodeToString(throwOnInvalidSequence = true)
                    }
                }
                else -> error("Unknown tool")
            }
            toolResult(output)
        } catch (e: java.nio.file.AccessDeniedException) {
            toolResult("The operating system denied access.", failed = true)
        } catch (e: Exception) {
            toolResult(e.message ?: "The requested host operation failed.", failed = true)
        }
    }

    private fun runShell(args: JsonObject?): JsonObject {
        require(args != null && args.keys.all { it == "command" || it == "cwd" || it == "timeoutSeconds" }) {
            "Expected command and optional cwd and timeoutSeconds."
        }
        val command = args["command"] as? JsonPrimitive
        require(command?.isString == true && command.content.isNotBlank()) { "A non-empty command is required." }
        val directory = args["cwd"]?.let {
            require(it is JsonPrimitive && it.isString) { "cwd must be an absolute directory path." }
            Path.of(it.content).also { path ->
                require(path.isAbsolute && Files.isDirectory(path)) { "cwd must be an absolute directory path." }
            }
        }
        val timeout = args["timeoutSeconds"]?.let {
            require(it is JsonPrimitive && !it.isString) { "timeoutSeconds must be an integer from 1 to 120." }
            val seconds = it.longOrNull
            require(seconds != null && seconds in 1..120) { "timeoutSeconds must be an integer from 1 to 120." }
            seconds
        } ?: 30
        val result = HostShell.run(command.content, directory, timeout)
        return toolResult(buildJsonObject {
            put("output", result.output)
            put("truncated", result.truncated)
            put("exitCode", result.exitCode?.let(::JsonPrimitive) ?: JsonNull)
            put("timedOut", result.timedOut)
        }.toString(), failed = result.timedOut || result.exitCode != 0)
    }

    private fun response(id: JsonElement, field: String, payload: JsonObject): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put(field, payload)
    }.toString()

    private fun error(code: Int, message: String): JsonObject = buildJsonObject {
        put("code", code)
        put("message", message)
    }

    private fun toolResult(text: String, failed: Boolean = false): JsonObject = buildJsonObject {
        put("isError", failed)
        putJsonArray("content") {
            addJsonObject {
                put("type", "text")
                put("text", text)
            }
        }
    }
}
