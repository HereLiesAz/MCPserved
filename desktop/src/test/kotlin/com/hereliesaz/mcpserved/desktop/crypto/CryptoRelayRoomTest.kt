package com.hereliesaz.mcpserved.desktop.crypto

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Base64

/** Shares its vector with the device's RelayRoomTest; the two must never diverge. */
class CryptoRelayRoomTest {
    private fun b(s: String) = Base64.getDecoder().decode(s)
    private val aPriv = b("AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=")
    private val bPub = b("zo060cy2M+x7cMF4FKXHbs0CloUFDTRHRboFhw5YfVk=")
    private val bPriv = b("AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI=")
    private val aPub = b("pOCSkrZRwni5dyxWn1+puxPZBrRqtoyd+dwrRAn4ogk=")

    @Test fun matchesTheSharedVector() {
        assertEquals("L2kS1DfoRIR7DvIi4nUIVA", Crypto.relayRoom(aPriv, bPub, 0))
        assertEquals("CqhGQspmKyaIxOGqKCZxTg", Crypto.relayRoom(aPriv, bPub, 1))
    }

    @Test fun bothEndsReachTheSameRoom() {
        assertEquals(Crypto.relayRoom(aPriv, bPub), Crypto.relayRoom(bPriv, aPub))
    }
}
