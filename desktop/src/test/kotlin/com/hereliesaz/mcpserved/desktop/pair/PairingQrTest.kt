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

class PairingRelayRefreshTest {
    @Test fun addsTheRelayToAPendingQrWithoutChangingItsIdentity() {
        val kp = com.hereliesaz.mcpserved.desktop.crypto.Crypto.generateKeyPair()
        val token = ByteArray(16) { 3 }
        val before = PairingFlow.Identity(kp, token, PairingFlow.qrFor(kp.publicKey, "192.168.1.5", token, null))
        val after = PairingFlow.withRelay(before, "wss://r.ada.workers.dev")
        assertEquals(6, before.qr.split(":").size)
        assertEquals(7, after.qr.split(":").size)
        assertEquals(before.qr.split(":").take(6), after.qr.split(":").take(6))
        assertSame(before.keyPair, after.keyPair)
        assertArrayEquals(before.token, after.token)
    }
}
