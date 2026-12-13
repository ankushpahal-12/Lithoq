package app.platform.client.core.crypto.vault

import app.platform.client.core.crypto.pqc.MlKemEngine
import app.platform.client.core.crypto.ratchet.PqTreeKemEngine
import app.platform.client.core.network.api.BackupOprfEnclaveKeyResponse
import app.platform.client.core.network.api.BackupOprfEvaluateResponse
import app.platform.client.core.network.api.JwkKeyEntry
import app.platform.client.core.network.api.JwksResponse
import app.platform.client.core.network.factory.HttpClientFactory
import app.platform.client.core.network.interceptor.SovereignCertificatePinner
import app.platform.client.core.network.security.HybridPqcTlsConfigurator
import app.platform.client.core.network.security.SovereignTlsValidator
import app.platform.client.core.network.transport.SignedManifestVerifier
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.bouncycastle.pqc.jcajce.provider.BouncyCastlePQCProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Security
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class BackupOprfPqEnvelopeTest {

    @Serializable
    private data class ServerInnerReq(
        val scope: String,
        val purpose: String,
        val blindedPointBase64: String,
        val duressBlindedPointBase64: String? = null,
        val responseKeyBase64: String,
        val requestNonce: String,
        val issuedAtMillis: Long
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun buildAndDecryptPqcOprfEnvelope_roundTripsAndRejectsTamperedAccountOrCiphertext() {
        val serverKp = MlKemEngine.generateKeyPair()
        val keyId = "oprf-mlkem1024-test01"
        val accountId = "AC-PQ-CLIENT-01"

        val ctx = BackupEnclaveOprfClient.buildPqcOprfEnvelope(
            accountId = accountId,
            serverKeyId = keyId,
            serverKemPubKey = serverKp.publicKey,
            scope = BackupEnclaveOprfClient.SCOPE_CHAT_BACKUP,
            purpose = "RECOVER",
            blindedPointBase64 = "BLINDED_CHAT_PT",
            duressBlindedPointBase64 = "BLINDED_DURESS_PT"
        )

        try {
            // Plaintext OPRF fields MUST be absent from outer wire payload
            assertEquals(1, ctx.request.pqcEnvelopeVersion)
            assertEquals(keyId, ctx.request.serverKeyId)
            assertNull(ctx.request.blindedPointBase64)
            assertNull(ctx.request.duressBlindedPointBase64)
            assertNull(ctx.request.scope)

            val b64 = Base64.getDecoder()
            val kemCt = b64.decode(ctx.request.kemCiphertextBase64!!)
            assertEquals(MlKemEngine.CIPHERTEXT_SIZE, kemCt.size)

            // Server side decapsulation & decryption
            val serverSs = MlKemEngine.decapsulate(kemCt, serverKp.privateKey)
            val reqAad = "LITHOQ-OPRF-PQ-REQ-V1|$accountId|$keyId"
            val reqKey = PqTreeKemEngine.hkdfSha3_512(serverSs, null, reqAad, 32)
            val reqEnv = b64.decode(ctx.request.encryptedRequestBase64!!)
            val reqBb = ByteBuffer.wrap(reqEnv)
            val reqIv = ByteArray(12).also { reqBb.get(it) }
            val reqCt = ByteArray(reqBb.remaining()).also { reqBb.get(it) }
            val reqCipher = Cipher.getInstance("AES/GCM/NoPadding")
            reqCipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(reqKey, "AES"), GCMParameterSpec(128, reqIv))
            reqCipher.updateAAD(reqAad.toByteArray(StandardCharsets.UTF_8))
            val innerReq = json.decodeFromString<ServerInnerReq>(
                String(reqCipher.doFinal(reqCt), StandardCharsets.UTF_8)
            )
            assertEquals("CHAT_BACKUP", innerReq.scope)
            assertEquals("RECOVER", innerReq.purpose)
            assertEquals("BLINDED_CHAT_PT", innerReq.blindedPointBase64)
            assertEquals("BLINDED_DURESS_PT", innerReq.duressBlindedPointBase64)
            assertTrue(b64.decode(innerReq.requestNonce).size >= 16)
            assertTrue(kotlin.math.abs(System.currentTimeMillis() - innerReq.issuedAtMillis) < 60_000L)

            // Server builds encrypted response
            val plainResp = BackupOprfEvaluateResponse(
                oprfVersion = 2,
                enclaveMode = "SOFTWARE_ENCLAVE",
                evaluatedPointBase64 = "EVALUATED_SECRET_POINT",
                duressEvaluatedPointBase64 = "EVALUATED_DURESS",
                challengeId = "chal-123",
                registrationScalarTicket = "ticket-456",
                remainingAttempts = 9,
                maxAttempts = 10,
                message = "OK"
            )
            val respKeyBytes = b64.decode(innerReq.responseKeyBase64)
            val ikm = ByteArray(respKeyBytes.size + serverSs.size)
            System.arraycopy(respKeyBytes, 0, ikm, 0, respKeyBytes.size)
            System.arraycopy(serverSs, 0, ikm, respKeyBytes.size, serverSs.size)
            val respAad = "LITHOQ-OPRF-PQ-RESP-V1|$accountId|$keyId"
            val respAesKey = PqTreeKemEngine.hkdfSha3_512(ikm, null, respAad, 32)
            val respIv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val respCipher = Cipher.getInstance("AES/GCM/NoPadding")
            respCipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(respAesKey, "AES"), GCMParameterSpec(128, respIv))
            respCipher.updateAAD(respAad.toByteArray(StandardCharsets.UTF_8))
            val respCt = respCipher.doFinal(json.encodeToString(plainResp).toByteArray(StandardCharsets.UTF_8))
            val respEnv = ByteBuffer.allocate(respIv.size + respCt.size).put(respIv).put(respCt).array()

            val outerResp = BackupOprfEvaluateResponse(
                oprfVersion = 2,
                pqcEnvelopeVersion = 1,
                serverKeyId = keyId,
                encryptedResponseBase64 = Base64.getEncoder().encodeToString(respEnv)
            )
            val decrypted = BackupEnclaveOprfClient.decryptPqcOprfResponse(ctx, outerResp)
            assertEquals("EVALUATED_SECRET_POINT", decrypted.evaluatedPointBase64)
            assertEquals("chal-123", decrypted.challengeId)
            assertEquals("ticket-456", decrypted.registrationScalarTicket)
            assertEquals(9, decrypted.remainingAttempts)

            // Reject non-enveloped responses (zero downgrade)
            assertThrows(SecurityException::class.java) {
                BackupEnclaveOprfClient.decryptPqcOprfResponse(
                    ctx,
                    BackupOprfEvaluateResponse(oprfVersion = 2, pqcEnvelopeVersion = 0, evaluatedPointBase64 = "LEAK")
                )
            }

            // Reject keyId mismatch or tampered AES ciphertext
            assertThrows(SecurityException::class.java) {
                BackupEnclaveOprfClient.decryptPqcOprfResponse(ctx, outerResp.copy(serverKeyId = "wrong-kid"))
            }
            val tampered = respEnv.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0xFF).toByte() }
            assertThrows(AEADBadTagException::class.java) {
                BackupEnclaveOprfClient.decryptPqcOprfResponse(
                    ctx,
                    outerResp.copy(encryptedResponseBase64 = Base64.getEncoder().encodeToString(tampered))
                )
            }
        } finally {
            ctx.wipe()
        }
    }

    @Test
    fun signedManifestVerifier_verifyOprfEnclaveKey_enforcesCompositeSignatureAndSpkiPins() {
        if (Security.getProvider("BCPQC") == null) {
            Security.addProvider(BouncyCastlePQCProvider())
        }
        val rsaKp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pqcKp = KeyPairGenerator.getInstance("DILITHIUM2", "BCPQC").generateKeyPair()
        val kemKp = MlKemEngine.generateKeyPair()

        val keyId = "oprf-mlkem1024-pinned"
        val kemPubB64 = Base64.getEncoder().encodeToString(kemKp.publicKey)
        val issued = Instant.now().minusSeconds(10).toString()
        val expires = Instant.now().plusSeconds(3600).toString()
        val canonical = "LITHOQ_OPRF_KEM_V1|$keyId|ML-KEM-1024|$kemPubB64|$issued|$expires"
        val bytes = canonical.toByteArray(StandardCharsets.UTF_8)

        val rsaSig = Signature.getInstance("SHA256withRSA").run {
            initSign(rsaKp.private)
            update(bytes)
            Base64.getUrlEncoder().withoutPadding().encodeToString(sign())
        }
        val pqcSig = Signature.getInstance("DILITHIUM2", "BCPQC").run {
            initSign(pqcKp.private)
            update(bytes)
            Base64.getUrlEncoder().withoutPadding().encodeToString(sign())
        }

        val enclaveKey = BackupOprfEnclaveKeyResponse(
            keyId = keyId,
            algorithm = "ML-KEM-1024",
            publicKeyBase64 = kemPubB64,
            issuedAt = issued,
            expiresAt = expires,
            signatureBase64 = "$rsaSig~$pqcSig"
        )

        val rsaPub = rsaKp.public as RSAPublicKey
        fun encodeBigInt(v: java.math.BigInteger): String {
            val raw = v.toByteArray()
            val unsigned = if (raw[0] == 0.toByte() && raw.size > 1) raw.copyOfRange(1, raw.size) else raw
            return Base64.getUrlEncoder().withoutPadding().encodeToString(unsigned)
        }

        val jwks = JwksResponse(
            keys = listOf(
                JwkKeyEntry(kty = "RSA", alg = "RS256", kid = "identity-key-v1", n = encodeBigInt(rsaPub.modulus), e = encodeBigInt(rsaPub.publicExponent)),
                JwkKeyEntry(kty = "DILITHIUM2", alg = "ML-DSA-44", kid = "identity-pqc-v1", x = Base64.getUrlEncoder().withoutPadding().encodeToString(pqcKp.public.encoded))
            )
        )
        val validPins = SignedManifestVerifier.TrustedManifestKeyPins.fromPublicKeys(
            rsaPublicKeys = listOf(rsaKp.public),
            pqcPublicKeys = listOf(pqcKp.public)
        )

        assertTrue(SignedManifestVerifier.verifyOprfEnclaveKey(null, enclaveKey, jwks, validPins))
        // Reject tampered KEM public key
        val forgedKemB64 = Base64.getEncoder().encodeToString(MlKemEngine.generateKeyPair().publicKey)
        assertFalse(SignedManifestVerifier.verifyOprfEnclaveKey(null, enclaveKey.copy(publicKeyBase64 = forgedKemB64), jwks, validPins))
        // Reject RSA-only signature downgrade
        assertFalse(SignedManifestVerifier.verifyOprfEnclaveKey(null, enclaveKey.copy(signatureBase64 = rsaSig), jwks, validPins))
        // Reject wrong pin
        val wrongPins = SignedManifestVerifier.TrustedManifestKeyPins(validPins.rsaSpkiSha256Pins, setOf("00".repeat(32)))
        assertFalse(SignedManifestVerifier.verifyOprfEnclaveKey(null, enclaveKey, jwks, wrongPins))
    }

    @Test
    fun httpClientFactory_configuresHybridPqcTlsSafelyAndPassesTlsValidator() {
        val pinner = SovereignCertificatePinner.create(
            productionHostname = "api.lithoq.org",
            isDebug = false,
            customPins = listOf("sha256/9hN7Q2xK8mR4vT1pZ6wJ3cB5dF8gL2nP0qS4uV7yX1zA=")
        )
        val client = HttpClientFactory.create(
            certificatePinner = pinner,
            isDebug = false
        )
        SovereignTlsValidator.assertCompliant(client, requireCertificatePinner = true)
        assertNotNull(SovereignCertificatePinner.getTransportPrivacyLevel())
        // Ensure platform probe executes safely cleanly without crashing regardless of JDK/Android level
        HybridPqcTlsConfigurator.isHybridPqcTlsSupportedByPlatform()
    }
}
