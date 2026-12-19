package com.hereliesaz.mcpserved.desktop.pair

import org.junit.Assert.*
import org.junit.Test

class PairingQrTest {
    private val key = ByteArray(32) { 1 }
    private val token = ByteArray(16) { 2 }

    @Test fun withoutARelayTheCodeKeepsTheOriginalSixFields() {
        assertEquals(6, PairingFlow.qrFor(key, "192.168.1.5", token, null).split(":").size)
    }

    @Test fun aRelayAddsOneBase64urlFieldWithNoColonsInIt() {
        val qr = PairingFlow.qrFor(key, "192.168.1.5", token, "wss://mcpserved-relay.ada.workers.dev")
        val parts = qr.split(":")
        assertEquals(7, parts.size)
        assertEquals("wss://mcpserved-relay.ada.workers.dev", String(java.util.Base64.getUrlDecoder().decode(parts[6])))
    }
}
