package com.hereliesaz.mcpserved.desktop.mcp

import com.hereliesaz.mcpserved.transport.QuickTunnelOutput
import org.junit.Assert.*
import org.junit.Test

class QuickTunnelOutputTest {
    @Test fun rejectsProvisioningApiAndSpoofedSuffix() {
        assertNull(QuickTunnelOutput.originIn("failed to request https://api.trycloudflare.com/tunnel"))
        assertNull(QuickTunnelOutput.originIn("https://API.TRYCLOUDFLARE.COM"))
        assertNull(QuickTunnelOutput.originIn("https://example.trycloudflare.com.example.org"))
    }

    @Test fun distinguishesAssignedUrlFromIncidentalUrlsAndActualRegistration() {
        assertEquals("https://special-lamp-cats.trycloudflare.com",
            QuickTunnelOutput.assignedOriginIn("|  https://special-lamp-cats.trycloudflare.com  |"))
        assertNull(QuickTunnelOutput.assignedOriginIn("failed to reach https://special-lamp-cats.trycloudflare.com"))
        assertNull(QuickTunnelOutput.assignedOriginIn("| https://api.trycloudflare.com |"))
        assertTrue(QuickTunnelOutput.isRegistered("Registered tunnel connection"))
        assertFalse(QuickTunnelOutput.isRegistered("Registering tunnel connection"))
        assertFalse(QuickTunnelOutput.isRegistered("Unregistered tunnel connection"))
        assertFalse(QuickTunnelOutput.isRegistered("precheck complete"))
    }

    @Test fun readsPlainAndJsonStartupRows() {
        assertEquals("https://special-lamp-cats.trycloudflare.com",
            QuickTunnelOutput.originIn("|  https://special-lamp-cats.trycloudflare.com  |"))
        assertEquals("https://special-lamp-cats.trycloudflare.com",
            QuickTunnelOutput.originIn("""{"level":"info","message":"https://special-lamp-cats.trycloudflare.com"}"""))
        assertEquals("https://special-lamp-cats.trycloudflare.com",
            QuickTunnelOutput.originIn("https://api.trycloudflare.com/tunnel then https://special-lamp-cats.trycloudflare.com"))
    }
}
