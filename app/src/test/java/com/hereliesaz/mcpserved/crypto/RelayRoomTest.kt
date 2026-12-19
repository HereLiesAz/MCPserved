package com.hereliesaz.mcpserved.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.util.Base64

/** Shares its vector with the desktop's CryptoRelayRoomTest; the two must never diverge. */
class RelayRoomTest {
    private fun b(s: String) = Base64.getDecoder().decode(s)
    private val aPriv = b("AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=")
    private val aPub = b("pOCSkrZRwni5dyxWn1+puxPZBrRqtoyd+dwrRAn4ogk=")
    private val bPriv = b("AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI=")
    private val bPub = b("zo060cy2M+x7cMF4FKXHbs0CloUFDTRHRboFhw5YfVk=")

    @Test fun matchesTheSharedVector() {
        assertEquals("L2kS1DfoRIR7DvIi4nUIVA", RelayRoom.derive(aPriv, bPub, 0))
        assertEquals("CqhGQspmKyaIxOGqKCZxTg", RelayRoom.derive(aPriv, bPub, 1))
    }

    @Test fun bothEndsReachTheSameRoom() {
        assertEquals(RelayRoom.derive(aPriv, bPub), RelayRoom.derive(bPriv, aPub))
    }

    @Test fun rotationMovesTheRoom() {
        assertNotEquals(RelayRoom.derive(aPriv, bPub, 0), RelayRoom.derive(aPriv, bPub, 1))
    }
}
