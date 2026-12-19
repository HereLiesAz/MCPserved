package com.hereliesaz.mcpserved.crypto

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import java.nio.ByteBuffer
import java.util.Base64

/**
 * The relay room a pairing implies. Both endpoints compute it from the same X25519
 * secret, so phone and desktop meet in the same room with nothing copied between them.
 *
 * HKDF-SHA256 over the shared secret, the 4-byte big-endian [epoch] as salt and a fixed
 * info string, truncated to 16 bytes and base64url-encoded without padding: the same
 * shape as the random token it replaces. A relay sees only this one-way value. The
 * desktop's `Crypto.relayRoom` must stay byte-identical; both are pinned to one test
 * vector.
 */
object RelayRoom {
    private const val INFO = "mcpserved relay room v1"

    fun derive(privateRaw: ByteArray, peerPublicRaw: ByteArray, epoch: Int = 0): String {
        val shared = ByteArray(X25519PrivateKeyParameters.SECRET_SIZE)
        X25519Agreement().apply {
            init(X25519PrivateKeyParameters(privateRaw, 0))
            calculateAgreement(X25519PublicKeyParameters(peerPublicRaw, 0), shared, 0)
        }
        val out = ByteArray(16)
        HKDFBytesGenerator(SHA256Digest()).apply {
            init(HKDFParameters(shared, ByteBuffer.allocate(4).putInt(epoch).array(), INFO.toByteArray()))
            generateBytes(out, 0, out.size)
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(out)
    }
}
