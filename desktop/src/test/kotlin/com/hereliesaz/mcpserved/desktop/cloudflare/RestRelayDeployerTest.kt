package com.hereliesaz.mcpserved.desktop.cloudflare

import org.junit.Assert.*
import org.junit.Test

class RestRelayDeployerTest {
    private class Fake(val routes: (String, String) -> RestRelayDeployer.Response) : RestRelayDeployer.Transport {
        val sent = mutableListOf<Triple<String, String, String?>>()
        override fun send(method: String, url: String, token: String, contentType: String?, body: ByteArray?): RestRelayDeployer.Response {
            sent += Triple(method, url.substringAfter("/v4"), body?.decodeToString())
            return routes(method, url.substringAfter("/v4"))
        }
    }

    private fun ok(body: String = "{}") = RestRelayDeployer.Response(200, body)
    private val oneAccount = ok("""{"result":[{"id":"acc123456789abc","name":"Ada"}]}""")

    @Test fun deploysToTheOnlyAccountWithAnExistingSubdomain() {
        val fake = Fake { m, p -> when {
            p == "/accounts" -> oneAccount
            p.endsWith("/workers/subdomain") && m == "GET" -> ok("""{"result":{"subdomain":"ada"}}""")
            p.endsWith("/settings") -> RestRelayDeployer.Response(404, "{}")
            else -> ok()
        } }
        val r = RestRelayDeployer(fake, { "export class RelayRoom {}" }).deploy("tok")
        assertEquals(RelayDeployer.Result.Success("wss://mcpserved-relay.ada.workers.dev"), r)
        val upload = fake.sent.first { it.second.endsWith("/scripts/mcpserved-relay") }
        assertTrue("first deploy carries the migration", upload.third!!.contains("new_sqlite_classes"))
    }

    @Test fun aRedeployDoesNotResendTheMigrationTag() {
        val fake = Fake { m, p -> when {
            p == "/accounts" -> oneAccount
            p.endsWith("/workers/subdomain") && m == "GET" -> ok("""{"result":{"subdomain":"ada"}}""")
            else -> ok() // /settings answers 200: the script exists
        } }
        RestRelayDeployer(fake, { "w" }).deploy("tok")
        val upload = fake.sent.first { it.second.endsWith("/scripts/mcpserved-relay") }
        assertFalse(upload.third!!.contains("new_tag"))
    }

    @Test fun registersASubdomainWhenResultIsNull() {
        val fake = Fake { m, p -> when {
            p == "/accounts" -> oneAccount
            p.endsWith("/workers/subdomain") && m == "GET" -> ok("""{"result":null}""")
            p.endsWith("/settings") -> RestRelayDeployer.Response(404, "{}")
            else -> ok()
        } }
        val r = RestRelayDeployer(fake, { "w" }).deploy("tok") as RelayDeployer.Result.Success
        assertEquals("wss://mcpserved-relay.mcpserved-acc123456789.workers.dev", r.wssUrl)
        assertTrue(fake.sent.any { it.first == "PUT" && it.second.endsWith("/workers/subdomain") })
    }

    @Test fun stopsAndNamesTheAccountsWhenThereAreSeveral() {
        val fake = Fake { _, _ -> ok("""{"result":[{"id":"a","name":"One"},{"id":"b","name":"Two"}]}""") }
        val r = RestRelayDeployer(fake, { "w" }).deploy("tok") as RelayDeployer.Result.Failure
        assertTrue(r.message, r.message.contains("One") && r.message.contains("Two"))
        assertTrue(fake.sent.none { it.first == "PUT" })
    }

    @Test fun reportsARejectedUploadInPlainWords() {
        val fake = Fake { m, p -> when {
            p == "/accounts" -> oneAccount
            p.endsWith("/workers/subdomain") && m == "GET" -> ok("""{"result":{"subdomain":"ada"}}""")
            p.endsWith("/settings") -> RestRelayDeployer.Response(404, "{}")
            m == "PUT" -> RestRelayDeployer.Response(403, "plan does not allow")
            else -> ok()
        } }
        val r = RestRelayDeployer(fake, { "w" }).deploy("tok") as RelayDeployer.Result.Failure
        assertTrue(r.message, r.message.contains("403"))
    }

    @Test fun multipartHasBothPartsAndAClosingBoundary() {
        val s = RestRelayDeployer(Fake { _, _ -> ok() }, { "w" }).multipart("B", """{"a":1}""", "code").decodeToString()
        assertTrue(s.contains("name=\"metadata\"")); assertTrue(s.contains("filename=\"worker.js\"")); assertTrue(s.trimEnd().endsWith("--B--"))
    }
}
