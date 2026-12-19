package com.hereliesaz.mcpserved.crypto

import android.util.Base64
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DesktopPairingRequestTest {
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING)
    private val base = listOf("mcpserved-pair", "1", b64(ByteArray(32) { 1 }), "192.168.1.5", "8793", b64(ByteArray(16) { 2 }))

    @Test fun readsTheOriginalSixFieldCode() {
        val r = Pairing.DesktopPairingRequest.decode(base.joinToString(":"))!!
        assertEquals("192.168.1.5", r.host)
        assertNull(r.relayUrl)
    }

    @Test fun readsTheRelayAddressFromTheSeventhField() {
        val code = (base + b64("wss://mcpserved-relay.ada.workers.dev".toByteArray())).joinToString(":")
        assertEquals("wss://mcpserved-relay.ada.workers.dev", Pairing.DesktopPairingRequest.decode(code)!!.relayUrl)
    }

    @Test fun ignoresARelayThatIsNotWss() {
        val code = (base + b64("http://evil.example".toByteArray())).joinToString(":")
        val r = Pairing.DesktopPairingRequest.decode(code)!!
        assertNull(r.relayUrl)
        assertEquals("192.168.1.5", r.host)
    }

    @Test fun stillRejectsTooManyFields() {
        assertNull(Pairing.DesktopPairingRequest.decode((base + "a" + "b").joinToString(":")))
    }
}
