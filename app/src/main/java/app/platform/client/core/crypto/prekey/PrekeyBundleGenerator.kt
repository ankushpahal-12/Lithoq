package app.platform.client.core.crypto.prekey

import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.crypto.pqc.MlKemEngine
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64

/**
 * Quantum-Resistant Hybrid Pre-Key Bundle Generator.
 *
 * Generates initial and replenishment cryptographic key material:
 * - Classical Curve25519 (X25519 DH + Ed25519 Signatures)
 * - Post-Quantum ML-KEM-1024 (Kyber-1024 KEM)
 * - Per-device Post-Quantum ML-DSA-44 signing identity key for dual-signed prekeys
 * - 100 One-Time Prekey (OTPK) pairs for quantum forward secrecy
 */
object PrekeyBundleGenerator {

    private val DOMAIN_SPK_X25519_PQC_V1 =
        "LITHOQ_SPK_X25519_PQC_V1:".toByteArray(StandardCharsets.UTF_8)
    private val DOMAIN_SPK_MLKEM1024_PQC_V1 =
        "LITHOQ_SPK_MLKEM1024_PQC_V1:".toByteArray(StandardCharsets.UTF_8)

    fun buildSpkX25519PqcSigningPayload(signedPrekeyId: Int, signedPrekeyPublic: ByteArray): ByteArray {
        return buildDomainPrefixedSpkPayload(DOMAIN_SPK_X25519_PQC_V1, signedPrekeyId, signedPrekeyPublic)
    }

    fun buildSpkKyberPqcSigningPayload(signedPrekeyId: Int, kyberSignedPrekeyPublic: ByteArray): ByteArray {
        return buildDomainPrefixedSpkPayload(DOMAIN_SPK_MLKEM1024_PQC_V1, signedPrekeyId, kyberSignedPrekeyPublic)
    }

    private fun buildDomainPrefixedSpkPayload(domainPrefix: ByteArray, keyId: Int, keyBytes: ByteArray): ByteArray {
        return ByteBuffer.allocate(domainPrefix.size + 4 + keyBytes.size)
            .put(domainPrefix)
            .putInt(keyId)
            .put(keyBytes)
            .array()
    }

    data class OneTimePrekey(
        val id: Int,
        val curve25519KeyPair: Curve25519Engine.KeyPair,
        val kyberKeyPair: MlKemEngine.KeyPair
    )

    data class PrekeyBundle(
        val identityKeyPair: Curve25519Engine.KeyPair,
        val kyberIdentityKeyPair: MlKemEngine.KeyPair,
        val signedPrekeyId: Int,
        val signedPrekeyPair: Curve25519Engine.KeyPair,
        val signedPrekeySignature: ByteArray,
        val kyberSignedPrekeyPair: MlKemEngine.KeyPair,
        val kyberSignedPrekeySignature: ByteArray,
        val oneTimePrekeys: List<OneTimePrekey>,
        val pqcIdentityKeyPair: MlDsaEngine.KeyPair,
        val signedPrekeyPqcSignature: ByteArray,
        val kyberSignedPrekeyPqcSignature: ByteArray
    )

    data class Base64PrekeyBundle(
        val identityKeyPublic: String,
        val kyberIdentityKeyPublic: String,
        val signedPrekeyId: Int,
        val signedPrekeyPublic: String,
        val signedPrekeySignature: String,
        val kyberSignedPrekeyPublic: String,
        val kyberSignedPrekeySignature: String,
        val oneTimePrekeys: List<Base64OneTimePrekey>,
        val pqcIdentityKeyPublic: String,
        val signedPrekeyPqcSignature: String,
        val kyberSignedPrekeyPqcSignature: String
    )

    data class Base64OneTimePrekey(
        val keyId: Int,
        val oneTimePrekeyPublicBase64: String,
        val kyberOneTimePrekeyPublicBase64: String
    )

    /**
     * Generates a complete initial hybrid prekey bundle with Ed25519 + ML-DSA-44 dual signatures.
     */
    fun generateInitialBundle(
        identityKeyPair: Curve25519Engine.KeyPair,
        kyberIdentityKeyPair: MlKemEngine.KeyPair,
        signedPrekeyId: Int = 1,
        otpkCount: Int = 100,
        random: SecureRandom = SecureRandom(),
        pqcIdentityKeyPair: MlDsaEngine.KeyPair = MlDsaEngine.generateKeyPair(random)
    ): PrekeyBundle {
        // 1. Generate Classical Signed Prekey (Curve25519) + Dual Signatures
        val spkPair = Curve25519Engine.generateX25519KeyPair(random)
        val spkSig = Curve25519Engine.signEd25519(spkPair.publicKey, identityKeyPair.privateKey)
        val spkPqcSig = MlDsaEngine.sign(
            message = buildSpkX25519PqcSigningPayload(signedPrekeyId, spkPair.publicKey),
            privateKeyBytes = pqcIdentityKeyPair.privateKey,
            publicKeyBytes = pqcIdentityKeyPair.publicKey
        )

        // 2. Generate Post-Quantum Signed Prekey (ML-KEM-1024) + Dual Signatures
        val kyberSpkPair = MlKemEngine.generateKeyPair(random)
        val kyberSpkSig = Curve25519Engine.signEd25519(kyberSpkPair.publicKey, identityKeyPair.privateKey)
        val kyberSpkPqcSig = MlDsaEngine.sign(
            message = buildSpkKyberPqcSigningPayload(signedPrekeyId, kyberSpkPair.publicKey),
            privateKeyBytes = pqcIdentityKeyPair.privateKey,
            publicKeyBytes = pqcIdentityKeyPair.publicKey
        )

        // 3. Generate One-Time Prekeys pool
        val otpks = (1..otpkCount).map { id ->
            OneTimePrekey(
                id = id,
                curve25519KeyPair = Curve25519Engine.generateX25519KeyPair(random),
                kyberKeyPair = MlKemEngine.generateKeyPair(random)
            )
        }

        return PrekeyBundle(
            identityKeyPair = identityKeyPair,
            kyberIdentityKeyPair = kyberIdentityKeyPair,
            signedPrekeyId = signedPrekeyId,
            signedPrekeyPair = spkPair,
            signedPrekeySignature = spkSig,
            kyberSignedPrekeyPair = kyberSpkPair,
            kyberSignedPrekeySignature = kyberSpkSig,
            oneTimePrekeys = otpks,
            pqcIdentityKeyPair = pqcIdentityKeyPair,
            signedPrekeyPqcSignature = spkPqcSig,
            kyberSignedPrekeyPqcSignature = kyberSpkPqcSig
        )
    }

    /**
     * Generates a batch of new One-Time Prekeys for background replenishment.
     */
    fun generateReplenishmentPool(
        startId: Int,
        count: Int = 50,
        random: SecureRandom = SecureRandom()
    ): List<OneTimePrekey> {
        return (startId until (startId + count)).map { id ->
            OneTimePrekey(
                id = id,
                curve25519KeyPair = Curve25519Engine.generateX25519KeyPair(random),
                kyberKeyPair = MlKemEngine.generateKeyPair(random)
            )
        }
    }

    /**
     * Converts a PrekeyBundle into Base64 format ready for network JSON serialization.
     */
    fun toBase64Bundle(bundle: PrekeyBundle): Base64PrekeyBundle {
        val b64 = Base64.getEncoder()
        return Base64PrekeyBundle(
            identityKeyPublic = b64.encodeToString(bundle.identityKeyPair.publicKey),
            kyberIdentityKeyPublic = b64.encodeToString(bundle.kyberIdentityKeyPair.publicKey),
            signedPrekeyId = bundle.signedPrekeyId,
            signedPrekeyPublic = b64.encodeToString(bundle.signedPrekeyPair.publicKey),
            signedPrekeySignature = b64.encodeToString(bundle.signedPrekeySignature),
            kyberSignedPrekeyPublic = b64.encodeToString(bundle.kyberSignedPrekeyPair.publicKey),
            kyberSignedPrekeySignature = b64.encodeToString(bundle.kyberSignedPrekeySignature),
            oneTimePrekeys = bundle.oneTimePrekeys.map { otpk ->
                Base64OneTimePrekey(
                    keyId = otpk.id,
                    oneTimePrekeyPublicBase64 = b64.encodeToString(otpk.curve25519KeyPair.publicKey),
                    kyberOneTimePrekeyPublicBase64 = b64.encodeToString(otpk.kyberKeyPair.publicKey)
                )
            },
            pqcIdentityKeyPublic = b64.encodeToString(bundle.pqcIdentityKeyPair.publicKey),
            signedPrekeyPqcSignature = b64.encodeToString(bundle.signedPrekeyPqcSignature),
            kyberSignedPrekeyPqcSignature = b64.encodeToString(bundle.kyberSignedPrekeyPqcSignature)
        )
    }

    /**
     * Converts prekeys to network API DTO entries for atomic registration.
     */
    fun toNetworkPrekeys(bundle: PrekeyBundle): List<app.platform.client.core.network.api.OneTimePrekeyEntry> {
        val b64 = Base64.getEncoder()
        return bundle.oneTimePrekeys.map { otpk ->
            app.platform.client.core.network.api.OneTimePrekeyEntry(
                keyId = otpk.id,
                oneTimePrekeyPublicBase64 = b64.encodeToString(otpk.curve25519KeyPair.publicKey),
                kyberOneTimePrekeyPublicBase64 = b64.encodeToString(otpk.kyberKeyPair.publicKey)
            )
        }
    }
}
