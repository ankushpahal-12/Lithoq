package app.platform.client.core.crypto.ratchet

import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.crypto.pqc.MlKemEngine
import app.platform.client.core.crypto.prekey.PrekeyBundleGenerator
import app.platform.client.core.network.api.DevicePrekeyBundleResponse
import app.platform.client.core.network.api.JwkKeyEntry
import app.platform.client.core.network.api.JwksResponse
import app.platform.client.core.network.transport.SignedManifestVerifier
import org.bouncycastle.pqc.jcajce.provider.BouncyCastlePQCProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Security
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.Base64

class SealedSenderPqxdhVerificationTest {

    private data class ServerSigningMaterial(
        val rsaKeyPair: KeyPair,
        val pqcKeyPair: KeyPair,
        val jwks: JwksResponse,
        val pins: SignedManifestVerifier.TrustedManifestKeyPins
    )

    @Test
    fun endToEndPqxdhHandshake_withValidCompositeSealedSenderCert_succeeds() {
        val server = createServerSigningMaterial()
        val aliceEd = Curve25519Engine.generateEd25519KeyPair(SecureRandom())
        val aliceKyber = MlKemEngine.generateKeyPair(SecureRandom())
        val bobBundleSetup = createBobBundle()

        val aliceCert = mintSignedCertificate(
            server = server,
            accountId = "ALICE-1111-2222",
            deviceId = "alice-dev-1",
            ed25519Public = aliceEd.publicKey
        )

        val aliceResult = PqxdhHandshake.initiateAlice(
            aliceIdentityPrivate = aliceEd.privateKey,
            aliceKyberIdentityPrivate = aliceKyber.privateKey,
            bobBundle = bobBundleSetup.wireBundle,
            initialPlaintext = "Hello Bob".toByteArray(StandardCharsets.UTF_8),
            senderAccountId = "ALICE-1111-2222",
            senderDisplayName = "Alice",
            senderCertificate = aliceCert
        )

        val sealedEnvelope = SealedSenderEnvelope.seal(
            recipientIdentityPublicKey = bobBundleSetup.edIdentity.publicKey,
            innerFrameType = FrameType.KEY_EXCHANGE_INIT,
            innerSequenceNumber = 0L,
            innerPayload = aliceResult.initiationMessage.serialize(),
            senderCertificate = aliceCert
        )

        val opened = SealedSenderEnvelope.open(bobBundleSetup.edIdentity.privateKey, sealedEnvelope)
        val initMsg = PqxdhHandshake.PqxdhInitiationMessage.deserialize(opened.innerPayload)
        val bobResp = bobRespond(bobBundleSetup, initMsg)

        val verified = SealedSenderCertificateManager.verifyMandatoryHandshakeCertificates(
            context = null,
            outerSenderCertificate = opened.senderCertificate,
            innerSenderCertificate = bobResp.senderCertificate,
            expectedSenderAccountId = bobResp.senderAccountId,
            expectedSenderIdentityKeyPublic = initMsg.aliceIdentityKeyPublic,
            jwks = server.jwks,
            trustedManifestPins = server.pins
        )

        assertNotNull(verified)
        assertEquals("ALICE-1111-2222", verified!!.senderAccountId)
        assertEquals("alice-dev-1", verified.senderDeviceId)
        assertArrayEquals(aliceEd.publicKey, verified.senderIdentityKeyPublic)
        assertEquals("Hello Bob", String(bobResp.plaintext, StandardCharsets.UTF_8))
    }

    @Test
    fun mandatoryHandshakeCertCheck_rejectsEmptyCertificates() {
        val server = createServerSigningMaterial()
        val aliceEd = Curve25519Engine.generateEd25519KeyPair(SecureRandom())

        val verified = SealedSenderCertificateManager.verifyMandatoryHandshakeCertificates(
            context = null,
            outerSenderCertificate = ByteArray(0),
            innerSenderCertificate = ByteArray(0),
            expectedSenderAccountId = "ALICE-1111-2222",
            expectedSenderIdentityKeyPublic = aliceEd.publicKey,
            jwks = server.jwks,
            trustedManifestPins = server.pins
        )

        assertNull(verified)
    }

    @Test
    fun mandatoryHandshakeCertCheck_rejectsOfflineMissingOrEmptyJwks() {
        val server = createServerSigningMaterial()
        val aliceEd = Curve25519Engine.generateEd25519KeyPair(SecureRandom())
        val cert = mintSignedCertificate(server, "ALICE-1111-2222", "alice-dev-1", aliceEd.publicKey)

        assertNull(
            SealedSenderCertificateManager.verifyMandatoryHandshakeCertificates(
                context = null,
                outerSenderCertificate = cert,
                innerSenderCertificate = cert,
                expectedSenderAccountId = "ALICE-1111-2222",
                expectedSenderIdentityKeyPublic = aliceEd.publicKey,
                jwks = null,
                trustedManifestPins = server.pins
            )
        )

        assertNull(
            SealedSenderCertificateManager.verifyMandatoryHandshakeCertificates(
                context = null,
                outerSenderCertificate = cert,
                innerSenderCertificate = cert,
                expectedSenderAccountId = "ALICE-1111-2222",
                expectedSenderIdentityKeyPublic = aliceEd.publicKey,
                jwks = JwksResponse(emptyList()),
                trustedManifestPins = server.pins
            )
        )
    }

    @Test
    fun mandatoryHandshakeCertCheck_rejectsMismatchedOuterAndInnerCertificates() {
        val server = createServerSigningMaterial()
        val aliceEd = Curve25519Engine.generateEd25519KeyPair(SecureRandom())
        val certOne = mintSignedCertificate(server, "ALICE-1111-2222", "alice-dev-1", aliceEd.publicKey)
        val certTwo = mintSignedCertificate(server, "ALICE-1111-2222", "alice-dev-2", aliceEd.publicKey)

        val verified = SealedSenderCertificateManager.verifyMandatoryHandshakeCertificates(
            context = null,
            outerSenderCertificate = certOne,
            innerSenderCertificate = certTwo,
            expectedSenderAccountId = "ALICE-1111-2222",
            expectedSenderIdentityKeyPublic = aliceEd.publicKey,
            jwks = server.jwks,
            trustedManifestPins = server.pins
        )

        assertNull(verified)
    }

    @Test
    fun mandatoryHandshakeCertCheck_rejectsSenderImpersonationExpiredDowngradedOrUnpinned() {
        val server = createServerSigningMaterial()
        val aliceEd = Curve25519Engine.generateEd25519KeyPair(SecureRandom())
        val attackerEd = Curve25519Engine.generateEd25519KeyPair(SecureRandom())

        val aliceCert = mintSignedCertificate(server, "ALICE-1111-2222", "alice-dev-1", aliceEd.publicKey)

        // 1. Attacker uses attacker's key with Alice's cert / account ID
        assertNull(
            SealedSenderCertificateManager.verifyMandatoryHandshakeCertificates(
                context = null,
                outerSenderCertificate = aliceCert,
                innerSenderCertificate = aliceCert,
                expectedSenderAccountId = "ALICE-1111-2222",
                expectedSenderIdentityKeyPublic = attackerEd.publicKey,
                jwks = server.jwks,
                trustedManifestPins = server.pins
            )
        )

        // 2. Wrong expected sender account ID
        assertNull(
            SealedSenderCertificateManager.verifyMandatoryHandshakeCertificates(
                context = null,
                outerSenderCertificate = aliceCert,
                innerSenderCertificate = aliceCert,
                expectedSenderAccountId = "MALL-9999-8888",
                expectedSenderIdentityKeyPublic = aliceEd.publicKey,
                jwks = server.jwks,
                trustedManifestPins = server.pins
            )
        )

        // 3. Expired certificate
        val expiredCert = mintSignedCertificate(
            server = server,
            accountId = "ALICE-1111-2222",
            deviceId = "alice-dev-1",
            ed25519Public = aliceEd.publicKey,
            issuedAt = Instant.now().minusSeconds(7200),
            expiresAt = Instant.now().minusSeconds(60)
        )
        assertNull(
            SealedSenderCertificateManager.verifyMandatoryHandshakeCertificates(
                context = null,
                outerSenderCertificate = expiredCert,
                innerSenderCertificate = expiredCert,
                expectedSenderAccountId = "ALICE-1111-2222",
                expectedSenderIdentityKeyPublic = aliceEd.publicKey,
                jwks = server.jwks,
                trustedManifestPins = server.pins
            )
        )

        // 4. RSA-only signature downgrade (stripped ~<mldsa44>)
        val rsaOnlyToken = String(aliceCert, StandardCharsets.UTF_8).substringBefore("~").toByteArray(StandardCharsets.UTF_8)
        assertNull(
            SealedSenderCertificateManager.verifyMandatoryHandshakeCertificates(
                context = null,
                outerSenderCertificate = rsaOnlyToken,
                innerSenderCertificate = rsaOnlyToken,
                expectedSenderAccountId = "ALICE-1111-2222",
                expectedSenderIdentityKeyPublic = aliceEd.publicKey,
                jwks = server.jwks,
                trustedManifestPins = server.pins
            )
        )

        // 5. Wrong SPKI pins
        val wrongPins = SignedManifestVerifier.TrustedManifestKeyPins(
            server.pins.rsaSpkiSha256Pins,
            setOf("ff".repeat(32))
        )
        assertNull(
            SealedSenderCertificateManager.verifyMandatoryHandshakeCertificates(
                context = null,
                outerSenderCertificate = aliceCert,
                innerSenderCertificate = aliceCert,
                expectedSenderAccountId = "ALICE-1111-2222",
                expectedSenderIdentityKeyPublic = aliceEd.publicKey,
                jwks = server.jwks,
                trustedManifestPins = wrongPins
            )
        )

        // 6. Fail-closed release enforcement rejects missing SPKI pins
        assertNull(
            SealedSenderCertificateManager.verifyMandatoryHandshakeCertificates(
                context = null,
                outerSenderCertificate = aliceCert,
                innerSenderCertificate = aliceCert,
                expectedSenderAccountId = "ALICE-1111-2222",
                expectedSenderIdentityKeyPublic = aliceEd.publicKey,
                jwks = server.jwks,
                trustedManifestPins = SignedManifestVerifier.TrustedManifestKeyPins(emptySet(), emptySet()),
                allowUnpinnedInDebug = false
            )
        )
    }

    private data class BobBundleSetup(
        val edIdentity: Curve25519Engine.KeyPair,
        val bundle: PrekeyBundleGenerator.PrekeyBundle,
        val wireBundle: DevicePrekeyBundleResponse
    )

    private fun createBobBundle(): BobBundleSetup {
        val random = SecureRandom()
        val edIdentity = Curve25519Engine.generateEd25519KeyPair(random)
        val kyberIdentity = MlKemEngine.generateKeyPair(random)
        val bundle = PrekeyBundleGenerator.generateInitialBundle(
            identityKeyPair = edIdentity,
            kyberIdentityKeyPair = kyberIdentity,
            signedPrekeyId = 7,
            otpkCount = 1,
            random = random
        )
        val otpk = bundle.oneTimePrekeys.first()
        val b64 = Base64.getEncoder()
        val wire = DevicePrekeyBundleResponse(
            deviceId = "bob-dev-1",
            identityKeyPublicBase64 = b64.encodeToString(edIdentity.publicKey),
            kyberIdentityKeyPublicBase64 = b64.encodeToString(kyberIdentity.publicKey),
            signedPrekeyId = bundle.signedPrekeyId,
            signedPrekeyPublicBase64 = b64.encodeToString(bundle.signedPrekeyPair.publicKey),
            signedPrekeySignatureBase64 = b64.encodeToString(bundle.signedPrekeySignature),
            kyberSignedPrekeyPublicBase64 = b64.encodeToString(bundle.kyberSignedPrekeyPair.publicKey),
            kyberSignedPrekeySignatureBase64 = b64.encodeToString(bundle.kyberSignedPrekeySignature),
            oneTimePrekeyId = otpk.id,
            oneTimePrekeyPublicBase64 = b64.encodeToString(otpk.curve25519KeyPair.publicKey),
            kyberOneTimePrekeyPublicBase64 = b64.encodeToString(otpk.kyberKeyPair.publicKey),
            pqcIdentityKeyPublicBase64 = b64.encodeToString(bundle.pqcIdentityKeyPair.publicKey),
            signedPrekeyPqcSignatureBase64 = b64.encodeToString(bundle.signedPrekeyPqcSignature),
            kyberSignedPrekeyPqcSignatureBase64 = b64.encodeToString(bundle.kyberSignedPrekeyPqcSignature)
        )
        return BobBundleSetup(edIdentity, bundle, wire)
    }

    private fun bobRespond(
        bobSetup: BobBundleSetup,
        initMsg: PqxdhHandshake.PqxdhInitiationMessage
    ): PqxdhHandshake.BobHandshakeResult {
        val seed32 = bobSetup.edIdentity.privateKey.copyOfRange(0, 32)
        val bobX25519 = Curve25519Engine.ed25519PrivateSeedToX25519(seed32)
        val otpk = bobSetup.bundle.oneTimePrekeys.first()
        return PqxdhHandshake.respondBobSealed(
            bobIdentityKeyPair = bobX25519,
            bobSpkKeyPair = bobSetup.bundle.signedPrekeyPair,
            bobKyberSpkKeyPair = bobSetup.bundle.kyberSignedPrekeyPair,
            bobOpkKeyPair = otpk.curve25519KeyPair,
            bobKyberOpkKeyPair = otpk.kyberKeyPair,
            initiationMessage = initMsg
        )
    }

    private fun createServerSigningMaterial(): ServerSigningMaterial {
        if (Security.getProvider("BCPQC") == null) {
            Security.addProvider(BouncyCastlePQCProvider())
        }
        val rsaKp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pqcKp = KeyPairGenerator.getInstance("DILITHIUM2", "BCPQC").generateKeyPair()
        val rsaPub = rsaKp.public as RSAPublicKey

        fun encodeUnsigned(v: BigInteger): String {
            val raw = v.toByteArray()
            val unsigned = if (raw[0] == 0.toByte() && raw.size > 1) raw.copyOfRange(1, raw.size) else raw
            return Base64.getUrlEncoder().withoutPadding().encodeToString(unsigned)
        }

        val jwks = JwksResponse(
            keys = listOf(
                JwkKeyEntry(
                    kty = "RSA",
                    alg = "RS256",
                    kid = "identity-key-v1",
                    n = encodeUnsigned(rsaPub.modulus),
                    e = encodeUnsigned(rsaPub.publicExponent)
                ),
                JwkKeyEntry(
                    kty = "DILITHIUM2",
                    alg = "ML-DSA-44",
                    kid = "identity-pqc-v1",
                    x = Base64.getUrlEncoder().withoutPadding().encodeToString(pqcKp.public.encoded)
                )
            )
        )
        val pins = SignedManifestVerifier.TrustedManifestKeyPins.fromPublicKeys(
            rsaPublicKeys = listOf(rsaKp.public),
            pqcPublicKeys = listOf(pqcKp.public)
        )
        return ServerSigningMaterial(rsaKp, pqcKp, jwks, pins)
    }

    private fun mintSignedCertificate(
        server: ServerSigningMaterial,
        accountId: String,
        deviceId: String,
        ed25519Public: ByteArray,
        issuedAt: Instant = Instant.now().minusSeconds(10),
        expiresAt: Instant = Instant.now().plusSeconds(3600)
    ): ByteArray {
        val ikB64 = Base64.getEncoder().encodeToString(ed25519Public)
        val canonical = listOf(
            "LITHOQ_SEALED_SENDER_CERT_V1",
            "v1",
            accountId,
            deviceId,
            ikB64,
            issuedAt.toString(),
            expiresAt.toString()
        ).joinToString("|")
        val payloadBytes = canonical.toByteArray(StandardCharsets.UTF_8)
        val rsaSig = Signature.getInstance("SHA256withRSA").run {
            initSign(server.rsaKeyPair.private)
            update(payloadBytes)
            Base64.getUrlEncoder().withoutPadding().encodeToString(sign())
        }
        val pqcSig = Signature.getInstance("DILITHIUM2", "BCPQC").run {
            initSign(server.pqcKeyPair.private)
            update(payloadBytes)
            Base64.getUrlEncoder().withoutPadding().encodeToString(sign())
        }
        val wireToken = "$canonical#identity-key-v1#$rsaSig~$pqcSig"
        return wireToken.toByteArray(StandardCharsets.UTF_8)
    }
}
