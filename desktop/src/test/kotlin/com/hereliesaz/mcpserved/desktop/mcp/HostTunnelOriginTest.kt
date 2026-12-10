package com.hereliesaz.mcpserved.desktop.mcp

import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException

/** The production preflight must trust only the intended loopback certificate. */
class HostTunnelOriginTest {
    @Test fun acceptsTheListenerCertificateAndRejectsAnotherCertificate() {
        HostLoopbackTls.use { keyStore, password, ca ->
            HostHttps(InetAddress.getByName("127.0.0.1"), 0, keyStore, password, "a".repeat(64),
                { error("An unauthenticated probe must not reach dispatch") }).use { listener ->
                val target = URI("https://127.0.0.1:${listener.port()}")
                HostTunnel.verifyLocalOrigin(target, ca)
                HostLoopbackTls.use { _, _, unrelatedCa ->
                    assertThrows(IllegalStateException::class.java) {
                        HostTunnel.verifyLocalOrigin(target, unrelatedCa)
                    }
                }
            }
        }
    }

    @Test fun fallbackDnsUsesFallbackOnlyWhenSystemDnsThrowsUnknownHost() {
        val primaryAddr = InetAddress.getByName("127.0.0.1")
        val fallbackAddr = InetAddress.getByName("104.16.132.229")

        val primarySuccess = HostTunnel.fallbackDns(object : Dns {
            override fun lookup(hostname: String) = listOf(primaryAddr)
        }) {
            error("fallback should not be called when primary succeeds")
        }
        assertEquals(listOf(primaryAddr), primarySuccess.lookup("example.trycloudflare.com"))

        val primaryMiss = HostTunnel.fallbackDns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = throw UnknownHostException(hostname)
        }) {
            listOf(fallbackAddr)
        }
        assertEquals(listOf(fallbackAddr), primaryMiss.lookup("example.trycloudflare.com"))

        val bothMiss = HostTunnel.fallbackDns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = throw UnknownHostException(hostname)
        }) { emptyList() }
        assertThrows(UnknownHostException::class.java) {
            bothMiss.lookup("example.trycloudflare.com")
        }
    }

    @Test fun parseDohAddressesExtractsAAndAaaaRecordsOnly() {
        val json = """
            {
              "Status": 0,
              "Answer": [
                {"name": "example.trycloudflare.com", "type": 5, "data": "alias.trycloudflare.com"},
                {"name": "example.trycloudflare.com", "type": 1, "data": "104.16.132.229"},
                {"name": "example.trycloudflare.com", "type": 28, "data": "2606:4700::6810:84e5"}
              ]
            }
        """.trimIndent()
        assertEquals(
            listOf(
                InetAddress.getByName("104.16.132.229"),
                InetAddress.getByName("2606:4700::6810:84e5"),
            ),
            HostTunnel.parseDohAddresses(json),
        )
    }
}
