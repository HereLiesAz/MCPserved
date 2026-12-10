package com.hereliesaz.mcpserved.desktop.mcp

import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.InetAddress
import java.net.URI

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
}
