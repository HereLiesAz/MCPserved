package com.hereliesaz.mcpserved.desktop.mcp

import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.Certificate
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.ExtensionsGenerator
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.Date
import java.util.HexFormat

/** Creates session-local loopback TLS credentials for the desktop Quick Tunnel. */
internal object HostLoopbackTls {
    const val ADDRESS = "127.0.0.1"

    /** Present a private per-session keystore and public PEM to the tunnel launcher. */
    fun <T> use(block: (Path, CharArray, Path) -> T): T {
        val random = SecureRandom()
        val password = HexFormat.of().formatHex(ByteArray(24).also(random::nextBytes)).toCharArray()
        val keys = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"), random)
        }.generateKeyPair()
        val name = X500Name("CN=MCPServed loopback")
        val algorithm = AlgorithmIdentifier(X9ObjectIdentifiers.ecdsa_with_SHA256)
        val now = Instant.now()
        val extensions = ExtensionsGenerator().apply {
            addExtension(Extension.subjectAlternativeName, false, GeneralNames(GeneralName(GeneralName.iPAddress, ADDRESS)))
        }.generate()
        val tbs = V3TBSCertificateGenerator().apply {
            setSerialNumber(ASN1Integer(BigInteger(128, random).setBit(0)))
            setSignature(algorithm)
            setIssuer(name)
            setSubject(name)
            setStartDate(Time(Date.from(now.minus(5, ChronoUnit.MINUTES))))
            setEndDate(Time(Date.from(now.plus(2, ChronoUnit.DAYS))))
            setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(keys.public.encoded))
            setExtensions(extensions)
        }.generateTBSCertificate()
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(keys.private, random)
            update(tbs.encoded)
            sign()
        }
        val der = Certificate.getInstance(DERSequence(arrayOf(tbs, algorithm, DERBitString(signature)))).encoded
        val certificate = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream())
        val dir = Files.createTempDirectory("mcpserved-loopback-")
        val keyStore = dir.resolve("origin.p12")
        val ca = dir.resolve("origin.pem")
        try {
            val store = KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setKeyEntry("loopback", keys.private, password, arrayOf(certificate))
            }
            Files.newOutputStream(keyStore).use { store.store(it, password) }
            val encoded = Base64.getMimeEncoder(64, byteArrayOf(10)).encodeToString(der)
            Files.writeString(ca, "-----BEGIN CERTIFICATE-----\n$encoded\n-----END CERTIFICATE-----\n")
            return block(keyStore, password, ca)
        } finally {
            password.fill('\u0000')
            Files.deleteIfExists(keyStore)
            Files.deleteIfExists(ca)
            Files.deleteIfExists(dir)
        }
    }
}
