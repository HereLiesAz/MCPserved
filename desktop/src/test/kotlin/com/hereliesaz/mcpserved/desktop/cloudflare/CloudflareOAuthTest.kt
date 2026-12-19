package com.hereliesaz.mcpserved.desktop.cloudflare

import org.junit.Assert.*
import org.junit.Test

class CloudflareOAuthTest {
    @Test fun pkceChallengeMatchesTheRfc7636Example() {
        // RFC 7636 appendix B
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            CloudflareOAuth.challengeFor("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    @Test fun challengeNeverStartsWithADashOrUnderscore() {
        repeat(200) { assertTrue(CloudflareOAuth.newPkce().challenge.first().isLetterOrDigit()) }
    }

    @Test fun authorizeUrlCarriesPkceStateScopeAndTheLoopbackRedirect() {
        val q = CloudflareOAuth.parseQuery(CloudflareOAuth.authorizeUrl("cid", "st", "chal").rawQuery)
        assertEquals("code", q["response_type"]); assertEquals("cid", q["client_id"])
        assertEquals("S256", q["code_challenge_method"]); assertEquals("chal", q["code_challenge"])
        assertEquals("st", q["state"]); assertEquals(CloudflareOAuth.REDIRECT_URI, q["redirect_uri"])
        assertEquals(CloudflareOAuth.SCOPES.joinToString(" "), q["scope"])
        assertTrue(CloudflareOAuth.authorizeUrl("cid", "st", "chal").toString().startsWith("https://dash.cloudflare.com/oauth2/auth?"))
    }

    @Test fun readsATokenResponse() {
        val t = CloudflareOAuth.parseToken(200, """{"access_token":"cfoat_x","refresh_token":"r","expires_in":900}""")
        assertEquals("cfoat_x", t.accessToken); assertEquals("r", t.refreshToken); assertEquals(900, t.expiresInSec)
    }

    @Test fun explainsARefusedTokenRequest() {
        val e = assertThrows(IllegalStateException::class.java) {
            CloudflareOAuth.parseToken(400, """{"error":"invalid_grant","error_description":"code expired"}""")
        }
        assertTrue(e.message, e.message!!.contains("code expired"))
    }

    @Test fun isUnavailableUntilAClientIdIsConfigured() {
        assertFalse(CloudflareOAuth("").available)
        assertTrue(CloudflareOAuth("abc").available)
    }
}
