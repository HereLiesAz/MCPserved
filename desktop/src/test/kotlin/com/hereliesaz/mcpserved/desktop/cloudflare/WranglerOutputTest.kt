package com.hereliesaz.mcpserved.desktop.cloudflare

import org.junit.Assert.*
import org.junit.Test

class WranglerOutputTest {
    private val login = """
         ⛅️ wrangler 4.119.0
        ────────────────────
        Attempting to login via OAuth Device Authorization Grant...
        To authorize Wrangler, please visit:

          https://dash.cloudflare.com/oauth2/device

        and enter the code:

          jPqK6Qvs

        You have 5 minutes to approve this request.
    """.trimIndent()

    @Test fun readsTheDeviceCodeAndUrl() {
        val d = requireNotNull(WranglerOutput.deviceLogin(login))
        assertEquals("https://dash.cloudflare.com/oauth2/device", d.url)
        assertEquals("jPqK6Qvs", d.code)
    }

    @Test fun ignoresOutputWithoutACode() {
        assertNull(WranglerOutput.deviceLogin("Attempting to login via OAuth..."))
    }

    @Test fun detectsSuccess() {
        assertTrue(WranglerOutput.loggedIn("Successfully logged in."))
        assertFalse(WranglerOutput.loggedIn("You have 5 minutes"))
    }

    @Test fun findsTheWorkerUrlInDeployOutput() {
        val out = "Uploaded mcpserved-relay (2.1 sec)\nDeployed mcpserved-relay triggers\n  https://mcpserved-relay.someone.workers.dev\nCurrent Version ID: abc"
        assertEquals("https://mcpserved-relay.someone.workers.dev", WranglerOutput.workerUrl(out))
        assertNull(WranglerOutput.workerUrl("nothing deployed"))
    }
}
