package com.hereliesaz.mcpserved.transport

import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Response

/** Adapts Android's HTTP sessions to the OAuth engine shared with desktop. */
internal class McpOAuth(
    bearer: () -> String,
    registrationKey: () -> String,
    clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val engine = McpOAuthEngine(bearer, registrationKey, clock)

    fun enableOrigin(url: String) = engine.enableOrigin(url)
    fun disableOrigin(url: String) = engine.disableOrigin(url)
    fun clear() = engine.clear()
    fun challenge(session: IHTTPSession) = engine.challenge(Session(session))
    fun accepts(session: IHTTPSession, presented: String?) = engine.accepts(Session(session), presented)

    fun serve(session: IHTTPSession): Response? = engine.serve(Session(session))?.let { reply ->
        NanoHTTPD.newFixedLengthResponse(Response.Status.lookup(reply.status.code), reply.type, reply.body)
            .apply { reply.headers.forEach { (name, value) -> addHeader(name, value) } }
    }

    private class Session(private val session: IHTTPSession) : McpOAuthEngine.Request {
        override val uri get() = session.uri
        override val method get() = session.method.name
        override val headers get() = session.headers
        override val parameters get() = session.parameters
        override fun parseBody(): String = HashMap<String, String>().also(session::parseBody)["postData"].orEmpty()
    }
}
