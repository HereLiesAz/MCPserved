package com.hereliesaz.mcpserved.desktop.cloudflare

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * One-click Cloudflare sign-in with MCPserved's own OAuth client: Authorization Code with
 * PKCE (S256), a public client (no secret), and a loopback redirect, the only flow
 * Cloudflare allows third-party clients. The user approves once in the browser; the
 * resulting access token deploys the relay over the REST API, so no Node is needed.
 *
 * The client itself is registered once in the project's Cloudflare account and made
 * public (see docs/guide/remote-access.md). Until its id is set in
 * `cloudflare-oauth.properties`, [clientId] is blank and the app falls back to the
 * `wrangler` sign-in in [RelayDeployer].
 */
class CloudflareOAuth(
    private val clientId: String = Config.clientId,
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build(),
    private val random: SecureRandom = SecureRandom(),
) {
    data class Pkce(val verifier: String, val challenge: String)
    data class Token(val accessToken: String, val refreshToken: String?, val expiresInSec: Long)

    val available: Boolean get() = clientId.isNotBlank()

    /**
     * Opens the browser (via [openBrowser]), waits for the redirect on the loopback port and
     * trades the code for a token. Throws on denial, timeout, a mismatched `state`, or an
     * unusable token response.
     */
    fun signIn(openBrowser: (URI) -> Unit, timeoutMinutes: Long = 5): Token {
        check(available) { "MCPserved's Cloudflare sign-in is not configured in this build." }
        val pkce = newPkce(random)
        val state = randomUrlSafe(16, random)
        val callback = CompletableFuture<Map<String, String>>()

        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), REDIRECT_PORT), 0)
        server.createContext(REDIRECT_PATH) { ex ->
            callback.complete(parseQuery(ex.requestURI.rawQuery.orEmpty()))
            val page = "<html><body style=\"font-family:sans-serif;background:#1c1117;color:#eee\"><h3>MCPserved is connected to Cloudflare.</h3><p>You can close this tab.</p></body></html>".toByteArray()
            ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            ex.sendResponseHeaders(200, page.size.toLong())
            ex.responseBody.use { it.write(page) }
        }
        server.start()
        try {
            openBrowser(authorizeUrl(clientId, state, pkce.challenge))
            val params = try {
                callback.get(timeoutMinutes, TimeUnit.MINUTES)
            } catch (e: java.util.concurrent.TimeoutException) {
                error("Cloudflare sign-in timed out. Press Set up relay and approve within $timeoutMinutes minutes.")
            }
            params["error"]?.let { error("Cloudflare sign-in was refused: ${params["error_description"] ?: it}") }
            check(params["state"] == state) { "Cloudflare sign-in returned an unexpected state; refusing it." }
            val code = params["code"] ?: error("Cloudflare sign-in returned no code.")
            return exchange(code, pkce.verifier)
        } finally {
            server.stop(0)
        }
    }

    private fun exchange(code: String, verifier: String): Token {
        val body = form(
            "grant_type" to "authorization_code", "code" to code, "client_id" to clientId,
            "redirect_uri" to REDIRECT_URI, "code_verifier" to verifier,
        )
        val response = http.send(
            HttpRequest.newBuilder(URI.create(TOKEN_URL)).timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        return parseToken(response.statusCode(), response.body())
    }

    object Config {
        /** Set from `cloudflare-oauth.properties` once the project's client is registered; blank until then. */
        val clientId: String by lazy {
            runCatching {
                java.util.Properties().apply {
                    CloudflareOAuth::class.java.getResourceAsStream("/cloudflare-oauth.properties")?.use { load(it) }
                }.getProperty("client_id").orEmpty().trim()
            }.getOrDefault("")
        }
    }

    companion object {
        const val AUTHORIZE_URL = "https://dash.cloudflare.com/oauth2/auth"
        const val TOKEN_URL = "https://dash.cloudflare.com/oauth2/token"
        const val REDIRECT_PORT = 19284
        const val REDIRECT_PATH = "/cloudflare/callback"
        const val REDIRECT_URI = "http://127.0.0.1:$REDIRECT_PORT$REDIRECT_PATH"

        /**
         * The least that deploys one Worker: edit Worker scripts, read their metadata (the
         * "does this script already exist" check that decides whether to send the migration),
         * and read account settings and memberships to find the account. Names as listed on the
         * registered client; the authorization endpoint rejects any scope the client lacks.
         */
        val SCOPES = listOf("workers-scripts.edit", "workers-scripts.metadata_read", "account-settings.read", "memberships.read")

        fun newPkce(random: SecureRandom = SecureRandom()): Pkce {
            // Cloudflare's docs warn a challenge starting with '-' or '_' can break URL parsing.
            while (true) {
                val verifier = randomUrlSafe(32, random)
                val challenge = challengeFor(verifier)
                if (challenge.first().isLetterOrDigit()) return Pkce(verifier, challenge)
            }
        }

        /** RFC 7636 S256: base64url(SHA-256(verifier)) without padding. */
        fun challengeFor(verifier: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

        fun authorizeUrl(clientId: String, state: String, challenge: String): URI = URI.create(
            AUTHORIZE_URL + "?" + form(
                "response_type" to "code", "client_id" to clientId, "redirect_uri" to REDIRECT_URI,
                "scope" to SCOPES.joinToString(" "), "state" to state,
                "code_challenge" to challenge, "code_challenge_method" to "S256",
            ),
        )

        fun parseQuery(raw: String): Map<String, String> = raw.split('&').filter { it.contains('=') }.associate {
            val (k, v) = it.split('=', limit = 2)
            URLDecoder.decode(k, Charsets.UTF_8) to URLDecoder.decode(v, Charsets.UTF_8)
        }

        fun parseToken(status: Int, body: String): Token {
            val json = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(body) as kotlinx.serialization.json.JsonObject }.getOrNull()
            val access = (json?.get("access_token") as? kotlinx.serialization.json.JsonPrimitive)?.content
            if (status !in 200..299 || access.isNullOrBlank()) {
                val why = (json?.get("error_description") ?: json?.get("error"))?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                error("Cloudflare would not issue a token (HTTP $status${why?.let { ": $it" }.orEmpty()}).")
            }
            return Token(
                accessToken = access,
                refreshToken = (json["refresh_token"] as? kotlinx.serialization.json.JsonPrimitive)?.content,
                expiresInSec = (json["expires_in"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull() ?: 900,
            )
        }

        private fun randomUrlSafe(bytes: Int, random: SecureRandom) =
            Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(bytes).also(random::nextBytes))

        private fun form(vararg pairs: Pair<String, String>) =
            pairs.joinToString("&") { (k, v) -> "${URLEncoder.encode(k, Charsets.UTF_8)}=${URLEncoder.encode(v, Charsets.UTF_8)}" }
    }
}
