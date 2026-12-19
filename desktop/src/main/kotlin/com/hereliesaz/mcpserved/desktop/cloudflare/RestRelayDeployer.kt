package com.hereliesaz.mcpserved.desktop.cloudflare

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.UUID

/**
 * Deploys the relay Worker with an OAuth access token over Cloudflare's REST API: no Node,
 * no wrangler. It does what `wrangler deploy` does (find the account, make sure it has a
 * workers.dev subdomain, upload the script with its Durable Object binding, expose it) and
 * mirrors the phone's `CloudflareRelayDeployer`, including the quirks found there.
 */
class RestRelayDeployer(
    private val transport: Transport = JdkTransport(),
    private val workerSource: () -> String,
    private val scriptName: String = "mcpserved-relay",
) {
    data class Response(val status: Int, val body: String)

    fun interface Transport {
        fun send(method: String, url: String, token: String, contentType: String?, body: ByteArray?): Response
    }

    fun deploy(token: String, onStatus: (String) -> Unit = {}): RelayDeployer.Result {
        if (token.isBlank()) return RelayDeployer.Result.Failure("No Cloudflare token.")
        return try {
            onStatus("Finding your Cloudflare account…")
            val accounts = accounts(token)
            val account = when (accounts.size) {
                0 -> return RelayDeployer.Result.Failure("This Cloudflare sign-in has no accounts with Workers access.")
                1 -> accounts.single()
                else -> return RelayDeployer.Result.Failure(
                    "Your Cloudflare login has more than one account (${accounts.joinToString { it.second }}). Choose one and try again with that account selected.",
                )
            }
            onStatus("Preparing your workers.dev address…")
            val subdomain = subdomain(token, account.first)
                ?: return RelayDeployer.Result.Failure("Could not read or register a workers.dev address for this account. Create one in Workers & Pages in the Cloudflare dashboard, then try again.")
            onStatus("Uploading the relay to your account…")
            upload(token, account.first)?.let { return RelayDeployer.Result.Failure(it) }
            enableRoute(token, account.first)?.let { return RelayDeployer.Result.Failure(it) }
            RelayDeployer.Result.Success("wss://$scriptName.$subdomain.workers.dev")
        } catch (e: IOException) {
            RelayDeployer.Result.Failure("Network error reaching Cloudflare: ${e.message}")
        }
    }

    private fun json(text: String): JsonObject? = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()

    /** (id, name) for each account the token can use. */
    internal fun accounts(token: String): List<Pair<String, String>> {
        val r = transport.send("GET", "$API/accounts", token, null, null)
        val list = json(r.body)?.get("result") as? JsonArray ?: return emptyList()
        return list.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val id = o["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
            id to (o["name"]?.jsonPrimitive?.content ?: id)
        }
    }

    /** The account's workers.dev subdomain, registering one if none exists yet. */
    internal fun subdomain(token: String, accountId: String): String? {
        val get = transport.send("GET", "$API/accounts/$accountId/workers/subdomain", token, null, null)
        // Cloudflare answers "result": null (not {}) for an account that never registered one,
        // so this must be a safe cast, not `.jsonObject`.
        ((json(get.body)?.get("result") as? JsonObject)?.get("subdomain") as? JsonPrimitive)?.content
            ?.takeIf { it.isNotBlank() }?.let { return it }
        val candidate = "mcpserved-${accountId.take(12).lowercase()}"
        val put = transport.send(
            "PUT", "$API/accounts/$accountId/workers/subdomain", token, "application/json",
            buildJsonObject { put("subdomain", candidate) }.toString().toByteArray(),
        )
        return if (put.status in 200..299) candidate else null
    }

    private fun scriptExists(token: String, accountId: String) =
        transport.send("GET", "$API/accounts/$accountId/workers/scripts/$scriptName/settings", token, null, null).status in 200..299

    /** Null on success, else a plain-words error. */
    internal fun upload(token: String, accountId: String): String? {
        // A Durable Object migration tag can only be applied once; resending it on a redeploy
        // is rejected (HTTP 412), so it goes only on the script's first-ever deploy. Free-plan
        // accounts reject KV-backed classes (HTTP 403), so SQLite-backed storage is required.
        val first = !scriptExists(token, accountId)
        val metadata = buildJsonObject {
            put("main_module", "worker.js")
            put("compatibility_date", "2024-09-01")
            put("bindings", buildJsonArray {
                add(buildJsonObject {
                    put("type", "durable_object_namespace"); put("name", "RELAY_ROOM"); put("class_name", "RelayRoom")
                })
            })
            if (first) put("migrations", buildJsonObject {
                put("new_tag", "v1")
                put("new_sqlite_classes", buildJsonArray { add(JsonPrimitive("RelayRoom")) })
            })
        }
        val boundary = "----mcpserved-${UUID.randomUUID()}"
        val body = multipart(boundary, metadata.toString(), workerSource())
        val r = transport.send("PUT", "$API/accounts/$accountId/workers/scripts/$scriptName", token, "multipart/form-data; boundary=$boundary", body)
        return if (r.status in 200..299) null else "Cloudflare rejected the upload (HTTP ${r.status}): ${r.body.take(300)}"
    }

    private fun enableRoute(token: String, accountId: String): String? {
        val r = transport.send(
            "POST", "$API/accounts/$accountId/workers/scripts/$scriptName/subdomain", token, "application/json",
            buildJsonObject { put("enabled", true); put("previews_enabled", false) }.toString().toByteArray(),
        )
        return if (r.status in 200..299) null else "Cloudflare rejected enabling the workers.dev address (HTTP ${r.status})."
    }

    internal fun multipart(boundary: String, metadata: String, workerJs: String): ByteArray {
        fun part(name: String, filename: String?, type: String, content: String) = buildString {
            append("--$boundary\r\n")
            append("Content-Disposition: form-data; name=\"$name\"" + (filename?.let { "; filename=\"$it\"" } ?: "") + "\r\n")
            append("Content-Type: $type\r\n\r\n").append(content).append("\r\n")
        }
        return (part("metadata", null, "application/json", metadata) +
            part("worker.js", "worker.js", "application/javascript+module", workerJs) +
            "--$boundary--\r\n").toByteArray()
    }

    class JdkTransport(private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build()) : Transport {
        override fun send(method: String, url: String, token: String, contentType: String?, body: ByteArray?): Response {
            val req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bearer $token")
                .apply { contentType?.let { header("Content-Type", it) } }
                .method(method, body?.let { HttpRequest.BodyPublishers.ofByteArray(it) } ?: HttpRequest.BodyPublishers.noBody())
                .build()
            val r = http.send(req, HttpResponse.BodyHandlers.ofString())
            return Response(r.statusCode(), r.body())
        }
    }

    private companion object { const val API = "https://api.cloudflare.com/client/v4" }
}
