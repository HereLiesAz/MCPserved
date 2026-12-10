package com.hereliesaz.mcpserved.desktop.mcp

import com.hereliesaz.mcpserved.transport.McpOAuthEngine
import com.sun.net.httpserver.HttpExchange
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale

/** Binds the shared OAuth engine to the desktop's HTTPS listener. */
internal class HostOAuth(bearer: String) : HostHttps.OAuth {
    private val registrationKey = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))
    private val engine = McpOAuthEngine({ bearer }, { registrationKey }, desktop = true)

    /** Advertise OAuth only after a user-started tunnel reports its public origin. */
    fun enableOrigin(origin: String) = engine.enableOrigin(origin)

    /** Remove discovery and credentials when the corresponding native route ends. */
    fun disableOrigin(origin: String) = engine.disableOrigin(origin)

    override fun respond(exchange: HttpExchange): Boolean {
        val reply = engine.serve(Session(exchange)) ?: return false
        exchange.responseHeaders.set("Content-Type", reply.type)
        reply.headers.forEach { (name, value) -> exchange.responseHeaders.set(name, value) }
        val body = reply.body.toByteArray()
        exchange.sendResponseHeaders(reply.status.code, body.size.toLong().takeIf { it > 0 } ?: -1)
        if (body.isNotEmpty()) exchange.responseBody.write(body)
        return true
    }

    override fun accepts(exchange: HttpExchange, credential: String): Boolean =
        engine.accepts(Session(exchange), credential)

    override fun challenge(exchange: HttpExchange): String = engine.challenge(Session(exchange))

    private class Session(private val exchange: HttpExchange) : McpOAuthEngine.Request {
        override val uri get() = exchange.requestURI.rawPath
        override val method get() = exchange.requestMethod
        override val headers by lazy {
            exchange.requestHeaders.entries.associate { (key, values) ->
                key.lowercase(Locale.ROOT) to values.singleOrNull().orEmpty()
            }
        }
        override var parameters = decode(exchange.requestURI.rawQuery.orEmpty())

        override fun parseBody(): String {
            val expected = headers.getValue("content-length").toInt()
            val bytes = exchange.requestBody.readNBytes(expected)
            require(bytes.size == expected)
            val body = bytes.decodeToString(throwOnInvalidSequence = true)
            if (headers["content-type"]?.substringBefore(';')?.trim()
                    ?.equals("application/x-www-form-urlencoded", ignoreCase = true) == true) {
                parameters = decode(body)
            }
            return body
        }

        private fun decode(form: String): Map<String, List<String>> {
            if (form.isEmpty()) return emptyMap()
            return try {
                form.split('&').groupBy(
                    { URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) },
                    { URLDecoder.decode(it.substringAfter('=', ""), Charsets.UTF_8) },
                )
            } catch (_: IllegalArgumentException) {
                // A nonempty invalid entry is rejected in both GET and POST validation.
                mapOf("" to listOf("", ""))
            }
        }
    }
}
