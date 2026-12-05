package app.platform.client.core.crypto.ratchet

import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.crypto.pqc.MlKemEngine
import app.platform.client.core.crypto.prekey.PrekeyBundleGenerator
import app.platform.client.core.network.api.DevicePrekeyBundleResponse
import app.platform.client.core.security.antiforensic.SecureZeroizer
import org.bouncycastle.crypto.digests.SHA3Digest
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.params.KeyParameter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Signal-Grade Post-Quantum Extended Triple Diffie-Hellman (PQXDH) Handshake Protocol.
 *
 * Combines:
 * - 4x X25519 Diffie-Hellman Agreements (DH1, DH2, DH3, DH4)
 * - 2x NIST FIPS 203 ML-KEM-1024 Encapsulations (KEM1 on SPK, KEM2 on OTPK)
 * - HMAC-SHA3-512 Master Key Derivation Function (HKDF)
 * - Produces the 64-byte initial shared root key (SK) to seed PqDoubleRatchet
 *
 * Wire format v3 strips all plaintext sender identity metadata (senderAccountId, senderDisplayName,
 * delivery certificate) out of unencrypted PQXDH headers and seals them inside the AEAD-encrypted
 * initial message payload bound to aliceIdentityKeyPublic.
 */
object PqxdhHandshake {

    private const val HEADER_VERSION_LEGACY_V1: Byte = 0x01
    private const val HEADER_VERSION_UNENCRYPTED_META_V2: Byte = 0x02
    private const val HEADER_VERSION_SEALED_META_V3: Byte = 0x03
    private val SEALED_INNER_MAGIC = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'P'.code.toByte(), '3'.code.toByte())

    private val SALT_PQXDH = "PQXDH-Master-Secret-Salt-v1".toByteArray(StandardCharsets.UTF_8)
    private val INFO_PQXDH = "Lithoq-PQXDH-Session-v1".toByteArray(StandardCharsets.UTF_8)
    private val SECURE_RANDOM = SecureRandom()

    data class PqxdhInitiationMessage(
        val aliceIdentityKeyPublic: ByteArray,
        val aliceEphemeralKeyPublic: ByteArray,
        val bobSignedPrekeyId: Int,
        val bobOneTimePrekeyId: Int?,
        val kem1Ciphertext: ByteArray,
        val kem2Ciphertext: ByteArray?,
        val encryptedMessage: PqDoubleRatchetMessage,
        val senderAccountId: String = "",
        val senderDisplayName: String = "",
        val wireVersion: Byte = HEADER_VERSION_SEALED_META_V3
    ) {
        fun serialize(): ByteArray {
            ByteArrayOutputStream().use { baos ->
                DataOutputStream(baos).use { dos ->
                    // Always emit metadata-stripped v3 wire header (never plaintext senderAccountId / senderDisplayName)
                    dos.writeByte(HEADER_VERSION_SEALED_META_V3.toInt())

                    dos.writeShort(aliceIdentityKeyPublic.size)
                    dos.write(aliceIdentityKeyPublic)

                    dos.writeShort(aliceEphemeralKeyPublic.size)
                    dos.write(aliceEphemeralKeyPublic)

                    dos.writeInt(bobSignedPrekeyId)

                    if (bobOneTimePrekeyId != null) {
                        dos.writeBoolean(true)
                        dos.writeInt(bobOneTimePrekeyId)
                    } else {
                        dos.writeBoolean(false)
                    }

                    dos.writeShort(kem1Ciphertext.size)
                    dos.write(kem1Ciphertext)

                    if (kem2Ciphertext != null && kem2Ciphertext.isNotEmpty()) {
                        dos.writeShort(kem2Ciphertext.size)
                        dos.write(kem2Ciphertext)
                    } else {
                        dos.writeShort(0)
                    }

                    val msgBytes = encryptedMessage.serialize()
                    dos.writeInt(msgBytes.size)
                    dos.write(msgBytes)

                    dos.flush()
                    return baos.toByteArray()
                }
            }
        }

        companion object {
            fun deserialize(bytes: ByteArray): PqxdhInitiationMessage {
                ByteArrayInputStream(bytes).use { bais ->
                    DataInputStream(bais).use { dis ->
                        val version = dis.readByte()
                        if (version == HEADER_VERSION_UNENCRYPTED_META_V2) {
                            throw SecurityException(
                                "Rejected PQXDH v2 packet carrying unencrypted sender metadata header."
                            )
                        }
                        if (version != HEADER_VERSION_SEALED_META_V3 && version != HEADER_VERSION_LEGACY_V1) {
                            throw IllegalArgumentException("Unsupported PQXDH initiation version: $version")
                        }

                        val ikLen = dis.readShort().toInt() and 0xFFFF
                        val ikPub = ByteArray(ikLen).also { dis.readFully(it) }

                        val ekLen = dis.readShort().toInt() and 0xFFFF
                        val ekPub = ByteArray(ekLen).also { dis.readFully(it) }

                        val spkId = dis.readInt()

                        val hasOpk = dis.readBoolean()
                        val opkId = if (hasOpk) dis.readInt() else null

                        val kem1Len = dis.readShort().toInt() and 0xFFFF
                        val kem1 = ByteArray(kem1Len).also { dis.readFully(it) }

                        val kem2Len = dis.readShort().toInt() and 0xFFFF
                        val kem2 = if (kem2Len > 0) ByteArray(kem2Len).also { dis.readFully(it) } else null

                        val msgLen = dis.readInt()
                        val msgBytes = ByteArray(msgLen).also { dis.readFully(it) }
                        val msg = PqDoubleRatchetMessage.deserialize(msgBytes)

                        return PqxdhInitiationMessage(
                            aliceIdentityKeyPublic = ikPub,
                            aliceEphemeralKeyPublic = ekPub,
                            bobSignedPrekeyId = spkId,
                            bobOneTimePrekeyId = opkId,
                            kem1Ciphertext = kem1,
                            kem2Ciphertext = kem2,
                            encryptedMessage = msg,
                            senderAccountId = "",
                            senderDisplayName = "",
                            wireVersion = version
                        )
                    }
                }
            }
        }
    }

    data class AliceHandshakeResult(
        val initiationMessage: PqxdhInitiationMessage,
        val ratchet: PqDoubleRatchet
    ) {
        val initialRootKey: ByteArray
            get() = ratchet.exportState().rootKey ?: ByteArray(64)
    }

    data class BobHandshakeResult(
        val plaintext: ByteArray,
        val ratchet: PqDoubleRatchet,
        val senderAccountId: String,
        val senderDisplayName: String,
        val senderCertificate: ByteArray
    )

    /**
     * Overload supporting separate identity private key and kyber private key bytes.
     */
    fun initiateAlice(
        aliceIdentityPrivate: ByteArray,
        aliceKyberIdentityPrivate: ByteArray,
        bobBundle: DevicePrekeyBundleResponse,
        initialPlaintext: ByteArray,
        senderAccountId: String = "",
        senderDisplayName: String = "",
        requirePqcDualSignatures: Boolean = true,
        senderCertificate: ByteArray = ByteArray(0)
    ): AliceHandshakeResult {
        val seed = if (aliceIdentityPrivate.size >= 32) aliceIdentityPrivate.copyOfRange(0, 32) else {
            ByteArray(32).apply { System.arraycopy(aliceIdentityPrivate, 0, this, 0, aliceIdentityPrivate.size) }
        }
        val edIdentityKeyPair = Curve25519Engine.generateEd25519KeyPairFromSeed(seed)
        val x25519KeyPair = Curve25519Engine.ed25519PrivateSeedToX25519(seed)
        return try {
            initiateAlice(
                aliceIdentityKeyPair = x25519KeyPair,
                bobBundle = bobBundle,
                initialPlaintext = initialPlaintext,
                senderAccountId = senderAccountId,
                senderDisplayName = senderDisplayName,
                requirePqcDualSignatures = requirePqcDualSignatures,
                aliceWireIdentityPublicKey = edIdentityKeyPair.publicKey,
                senderCertificate = senderCertificate
            )
        } finally {
            SecureZeroizer.zeroize(seed)
            SecureZeroizer.zeroize(edIdentityKeyPair.privateKey)
            SecureZeroizer.zeroize(x25519KeyPair.privateKey)
        }
    }

    /**
     * Alice initiates a post-quantum session using Bob's Prekey Bundle from identity-service.
     *
     * Verifies:
     * 1. Ed25519 signature over Bob's Curve25519 Signed Prekey
     * 2. Ed25519 signature over Bob's ML-KEM-1024 Signed Prekey (mandatory — fail-closed)
     * 3. Per-device ML-DSA-44 dual signatures over both X25519 and ML-KEM-1024 Signed Prekeys
     */
    fun initiateAlice(
        aliceIdentityKeyPair: Curve25519Engine.KeyPair,
        bobBundle: DevicePrekeyBundleResponse,
        initialPlaintext: ByteArray,
        senderAccountId: String = "",
        senderDisplayName: String = "",
        requirePqcDualSignatures: Boolean = true,
        aliceWireIdentityPublicKey: ByteArray? = null,
        senderCertificate: ByteArray = ByteArray(0)
    ): AliceHandshakeResult {
        val b64 = Base64.getDecoder()

        val bobIkPub = b64.decode(bobBundle.identityKeyPublicBase64.trim())
        val bobSpkPub = b64.decode(bobBundle.signedPrekeyPublicBase64.trim())
        val bobSpkSig = b64.decode(bobBundle.signedPrekeySignatureBase64.trim())
        val bobKyberSpkPub = b64.decode(bobBundle.kyberSignedPrekeyPublicBase64.trim())
        val bobKyberSpkSig = bobBundle.kyberSignedPrekeySignatureBase64
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { b64.decode(it) }

        if (bobIkPub.size != 32 || bobSpkPub.size != 32 || bobKyberSpkPub.size != 1568) {
            throw SecurityException("Bob's prekey bundle contains invalid key lengths.")
        }

        // 1A. Verify Bob's Classical Signed Prekey Ed25519 signature
        val isSpkValid = Curve25519Engine.verifyEd25519(bobSpkPub, bobSpkSig, bobIkPub)
        if (!isSpkValid) {
            throw SecurityException("Bob's Signed Prekey signature verification failed!")
        }

        // 1B. Verify Bob's Post-Quantum ML-KEM-1024 Signed Prekey Ed25519 signature (mandatory)
        if (bobKyberSpkSig == null || bobKyberSpkSig.size != 64 ||
            !Curve25519Engine.verifyEd25519(bobKyberSpkPub, bobKyberSpkSig, bobIkPub)
        ) {
            throw SecurityException("Bob's ML-KEM-1024 Signed Prekey signature is missing or verification failed!")
        }

        // 1C. Verify Dual Post-Quantum ML-DSA-44 Prekey Signatures (prevents classical Ed25519 substitution)
        val bobPqcIkPub = bobBundle.pqcIdentityKeyPublicBase64
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { b64.decode(it) }
        val bobSpkPqcSig = bobBundle.signedPrekeyPqcSignatureBase64
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { b64.decode(it) }
        val bobKyberSpkPqcSig = bobBundle.kyberSignedPrekeyPqcSignatureBase64
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { b64.decode(it) }

        val anyPqcFieldPresent = bobPqcIkPub != null || bobSpkPqcSig != null || bobKyberSpkPqcSig != null
        if (requirePqcDualSignatures || anyPqcFieldPresent) {
            if (bobPqcIkPub == null || bobPqcIkPub.isEmpty() ||
                bobSpkPqcSig == null || bobSpkPqcSig.isEmpty() ||
                bobKyberSpkPqcSig == null || bobKyberSpkPqcSig.isEmpty()
            ) {
                throw SecurityException(
                    "Post-Quantum ML-DSA-44 dual prekey signatures are required; missing or downgraded bundle rejected."
                )
            }
            val spkPqcPayload = PrekeyBundleGenerator.buildSpkX25519PqcSigningPayload(
                bobBundle.signedPrekeyId,
                bobSpkPub
            )
            if (!MlDsaEngine.verify(spkPqcPayload, bobSpkPqcSig, bobPqcIkPub)) {
                throw SecurityException("Bob's Curve25519 Signed Prekey ML-DSA-44 dual signature verification failed!")
            }
            val kyberPqcPayload = PrekeyBundleGenerator.buildSpkKyberPqcSigningPayload(
                bobBundle.signedPrekeyId,
                bobKyberSpkPub
            )
            if (!MlDsaEngine.verify(kyberPqcPayload, bobKyberSpkPqcSig, bobPqcIkPub)) {
                throw SecurityException("Bob's ML-KEM-1024 Signed Prekey ML-DSA-44 dual signature verification failed!")
            }
        }

        val bobOpkPub = bobBundle.oneTimePrekeyPublicBase64?.let { b64.decode(it.trim()) }
        val bobKyberOpkPub = bobBundle.kyberOneTimePrekeyPublicBase64?.let { b64.decode(it.trim()) }

        // 2. Generate Alice Ephemeral DH keypair (X25519) & map Bob's Ed25519 IK -> Montgomery X25519
        val aliceEkPair = Curve25519Engine.generateX25519KeyPair(SECURE_RANDOM)
        val bobIkX25519Pub = Curve25519Engine.ed25519PublicToX25519(bobIkPub)

        // 3. Compute Diffie-Hellman shared secrets
        val dh1 = Curve25519Engine.computeSharedSecret(aliceIdentityKeyPair.privateKey, bobSpkPub)
        val dh2 = Curve25519Engine.computeSharedSecret(aliceEkPair.privateKey, bobIkX25519Pub)
        val dh3 = Curve25519Engine.computeSharedSecret(aliceEkPair.privateKey, bobSpkPub)
        val dh4 = if (bobOpkPub != null) {
            Curve25519Engine.computeSharedSecret(aliceEkPair.privateKey, bobOpkPub)
        } else {
            ByteArray(0)
        }

        // 4. Compute ML-KEM-1024 Encapsulations
        val kem1Result = MlKemEngine.encapsulate(bobKyberSpkPub, SECURE_RANDOM)
        val kem2Result = if (bobKyberOpkPub != null) {
            MlKemEngine.encapsulate(bobKyberOpkPub, SECURE_RANDOM)
        } else null

        // 5. HKDF Combine all secrets into Master Root Key (SK)
        val initialMasterKey = derivePqxdhMasterKey(
            dh1, dh2, dh3, dh4,
            kem1Result.sharedSecret,
            kem2Result?.sharedSecret
        )

        SecureZeroizer.zeroize(dh1)
        SecureZeroizer.zeroize(dh2)
        SecureZeroizer.zeroize(dh3)
        if (dh4.isNotEmpty()) SecureZeroizer.zeroize(dh4)
        SecureZeroizer.zeroize(kem1Result.sharedSecret)
        kem2Result?.sharedSecret?.let { SecureZeroizer.zeroize(it) }

        // 6. Initialize Alice Double Ratchet
        val ratchet = PqDoubleRatchet.initAlice(
            initialSharedSecret = initialMasterKey,
            bobDhPublicKey = bobSpkPub,
            bobKemPublicKey = bobKyberSpkPub
        )
        SecureZeroizer.zeroize(initialMasterKey)

        // 7. Seal sender metadata + key binding inside the AEAD-encrypted initial message payload
        val wireIdentityPub = aliceWireIdentityPublicKey ?: aliceIdentityKeyPair.publicKey
        val sealedInnerPlaintext = encodeSealedInnerPayload(
            senderAccountId = senderAccountId,
            senderDisplayName = senderDisplayName,
            senderIdentityKeyPublic = wireIdentityPub,
            senderCertificate = senderCertificate,
            initialPlaintext = initialPlaintext
        )
        val initialEncryptedMessage = try {
            ratchet.encrypt(sealedInnerPlaintext)
        } finally {
            SecureZeroizer.zeroize(sealedInnerPlaintext)
        }

        val initiationMessage = PqxdhInitiationMessage(
            aliceIdentityKeyPublic = wireIdentityPub,
            aliceEphemeralKeyPublic = aliceEkPair.publicKey,
            bobSignedPrekeyId = bobBundle.signedPrekeyId,
            bobOneTimePrekeyId = bobBundle.oneTimePrekeyId,
            kem1Ciphertext = kem1Result.cipherText,
            kem2Ciphertext = kem2Result?.cipherText,
            encryptedMessage = initialEncryptedMessage,
            senderAccountId = "",
            senderDisplayName = "",
            wireVersion = HEADER_VERSION_SEALED_META_V3
        )

        return AliceHandshakeResult(initiationMessage, ratchet)
    }

    /**
     * Bob responds and processes Alice's inbound PQXDH handshake message, returning only
     * plaintext + ratchet while verifying embedded sealed sender metadata binding.
     */
    fun respondBob(
        bobIdentityKeyPair: Curve25519Engine.KeyPair,
        bobSpkKeyPair: Curve25519Engine.KeyPair,
        bobKyberSpkKeyPair: MlKemEngine.KeyPair,
        bobOpkKeyPair: Curve25519Engine.KeyPair?,
        bobKyberOpkKeyPair: MlKemEngine.KeyPair?,
        initiationMessage: PqxdhInitiationMessage,
        aliceIdentityIsEd25519: Boolean = true
    ): Pair<ByteArray, PqDoubleRatchet> {
        val sealedResult = respondBobSealed(
            bobIdentityKeyPair = bobIdentityKeyPair,
            bobSpkKeyPair = bobSpkKeyPair,
            bobKyberSpkKeyPair = bobKyberSpkKeyPair,
            bobOpkKeyPair = bobOpkKeyPair,
            bobKyberOpkKeyPair = bobKyberOpkKeyPair,
            initiationMessage = initiationMessage,
            aliceIdentityIsEd25519 = aliceIdentityIsEd25519
        )
        return Pair(sealedResult.plaintext, sealedResult.ratchet)
    }

    /**
     * Bob responds, decrypts, and extracts AEAD-authenticated sender identity metadata from inside
     * the encrypted initial payload (bound to [initiationMessage.aliceIdentityKeyPublic]).
     */
    fun respondBobSealed(
        bobIdentityKeyPair: Curve25519Engine.KeyPair,
        bobSpkKeyPair: Curve25519Engine.KeyPair,
        bobKyberSpkKeyPair: MlKemEngine.KeyPair,
        bobOpkKeyPair: Curve25519Engine.KeyPair?,
        bobKyberOpkKeyPair: MlKemEngine.KeyPair?,
        initiationMessage: PqxdhInitiationMessage,
        aliceIdentityIsEd25519: Boolean = true
    ): BobHandshakeResult {
        if (initiationMessage.wireVersion == HEADER_VERSION_UNENCRYPTED_META_V2) {
            throw SecurityException("Rejected PQXDH v2 message with unencrypted sender metadata.")
        }

        val aliceIkPub = if (aliceIdentityIsEd25519) {
            Curve25519Engine.ed25519PublicToX25519(initiationMessage.aliceIdentityKeyPublic)
        } else {
            initiationMessage.aliceIdentityKeyPublic
        }
        val aliceEkPub = initiationMessage.aliceEphemeralKeyPublic

        // 1. Recompute DH shared secrets
        val dh1 = Curve25519Engine.computeSharedSecret(bobSpkKeyPair.privateKey, aliceIkPub)
        val dh2 = Curve25519Engine.computeSharedSecret(bobIdentityKeyPair.privateKey, aliceEkPub)
        val dh3 = Curve25519Engine.computeSharedSecret(bobSpkKeyPair.privateKey, aliceEkPub)
        val dh4 = if (bobOpkKeyPair != null && initiationMessage.bobOneTimePrekeyId != null) {
            Curve25519Engine.computeSharedSecret(bobOpkKeyPair.privateKey, aliceEkPub)
        } else {
            ByteArray(0)
        }

        // 2. Decapsulate KEM secrets
        val kem1Secret = MlKemEngine.decapsulate(initiationMessage.kem1Ciphertext, bobKyberSpkKeyPair.privateKey)
        val kem2Secret = if (bobKyberOpkKeyPair != null && initiationMessage.kem2Ciphertext != null) {
            MlKemEngine.decapsulate(initiationMessage.kem2Ciphertext, bobKyberOpkKeyPair.privateKey)
        } else null

        // 3. Derive identical Master Root Key (SK)
        val masterKey = derivePqxdhMasterKey(
            dh1, dh2, dh3, dh4,
            kem1Secret,
            kem2Secret
        )

        SecureZeroizer.zeroize(dh1)
        SecureZeroizer.zeroize(dh2)
        SecureZeroizer.zeroize(dh3)
        if (dh4.isNotEmpty()) SecureZeroizer.zeroize(dh4)
        SecureZeroizer.zeroize(kem1Secret)
        kem2Secret?.let { SecureZeroizer.zeroize(it) }

        // 4. Initialize Bob's Double Ratchet
        val ratchet = PqDoubleRatchet.initBob(
            initialSharedSecret = masterKey,
            bobDhKeyPair = bobSpkKeyPair,
            bobKemKeyPair = bobKyberSpkKeyPair
        )
        SecureZeroizer.zeroize(masterKey)

        // 5. Decrypt initial message and unwrap authenticated sealed sender inner container
        val decryptedEnvelope = ratchet.decrypt(initiationMessage.encryptedMessage)
        return try {
            decodeSealedInnerPayload(
                decryptedEnvelope = decryptedEnvelope,
                wireAliceIdentityKeyPublic = initiationMessage.aliceIdentityKeyPublic,
                wireVersion = initiationMessage.wireVersion,
                ratchet = ratchet
            )
        } finally {
            SecureZeroizer.zeroize(decryptedEnvelope)
        }
    }

    private fun encodeSealedInnerPayload(
        senderAccountId: String,
        senderDisplayName: String,
        senderIdentityKeyPublic: ByteArray,
        senderCertificate: ByteArray,
        initialPlaintext: ByteArray
    ): ByteArray {
        ByteArrayOutputStream().use { baos ->
            DataOutputStream(baos).use { dos ->
                dos.write(SEALED_INNER_MAGIC)
                dos.writeUTF(senderAccountId)
                dos.writeUTF(senderDisplayName)
                dos.writeShort(senderIdentityKeyPublic.size)
                dos.write(senderIdentityKeyPublic)
                dos.writeShort(senderCertificate.size)
                if (senderCertificate.isNotEmpty()) {
                    dos.write(senderCertificate)
                }
                dos.writeInt(initialPlaintext.size)
                if (initialPlaintext.isNotEmpty()) {
                    dos.write(initialPlaintext)
                }
                dos.flush()
                return baos.toByteArray()
            }
        }
    }

    private fun decodeSealedInnerPayload(
        decryptedEnvelope: ByteArray,
        wireAliceIdentityKeyPublic: ByteArray,
        wireVersion: Byte,
        ratchet: PqDoubleRatchet
    ): BobHandshakeResult {
        if (wireVersion == HEADER_VERSION_LEGACY_V1 && !startsWithMagic(decryptedEnvelope)) {
            return BobHandshakeResult(
                plaintext = decryptedEnvelope.copyOf(),
                ratchet = ratchet,
                senderAccountId = "",
                senderDisplayName = "",
                senderCertificate = ByteArray(0)
            )
        }
        if (!startsWithMagic(decryptedEnvelope)) {
            throw SecurityException("PQXDH v3 message missing authenticated sealed sender inner envelope.")
        }

        ByteArrayInputStream(decryptedEnvelope).use { bais ->
            DataInputStream(bais).use { dis ->
                val magic = ByteArray(SEALED_INNER_MAGIC.size).also { dis.readFully(it) }
                if (!magic.contentEquals(SEALED_INNER_MAGIC)) {
                    throw SecurityException("Invalid PQXDH sealed sender magic.")
                }
                val senderAccountId = dis.readUTF()
                val senderDisplayName = dis.readUTF()

                val ikLen = dis.readShort().toInt() and 0xFFFF
                val embeddedIk = ByteArray(ikLen).also { dis.readFully(it) }
                if (!MessageDigest.isEqual(embeddedIk, wireAliceIdentityKeyPublic)) {
                    throw SecurityException("Sealed sender identity key does not match PQXDH wire key.")
                }

                val certLen = dis.readShort().toInt() and 0xFFFF
                val certBytes = if (certLen > 0) ByteArray(certLen).also { dis.readFully(it) } else ByteArray(0)

                val ptLen = dis.readInt()
                require(ptLen >= 0 && ptLen <= decryptedEnvelope.size) { "Invalid sealed plaintext length: $ptLen" }
                val plaintext = ByteArray(ptLen).also { dis.readFully(it) }

                return BobHandshakeResult(
                    plaintext = plaintext,
                    ratchet = ratchet,
                    senderAccountId = senderAccountId,
                    senderDisplayName = senderDisplayName,
                    senderCertificate = certBytes
                )
            }
        }
    }

    private fun startsWithMagic(bytes: ByteArray): Boolean {
        if (bytes.size < SEALED_INNER_MAGIC.size) return false
        for (i in SEALED_INNER_MAGIC.indices) {
            if (bytes[i] != SEALED_INNER_MAGIC[i]) return false
        }
        return true
    }

    private fun derivePqxdhMasterKey(
        dh1: ByteArray,
        dh2: ByteArray,
        dh3: ByteArray,
        dh4: ByteArray,
        kem1: ByteArray,
        kem2: ByteArray?
    ): ByteArray {
        val totalLen = dh1.size + dh2.size + dh3.size + dh4.size + kem1.size + (kem2?.size ?: 0)
        val ikm = ByteBuffer.allocate(totalLen)
            .put(dh1)
            .put(dh2)
            .put(dh3)
        if (dh4.isNotEmpty()) ikm.put(dh4)
        ikm.put(kem1)
        if (kem2 != null) ikm.put(kem2)

        val ikmBytes = ikm.array()

        // HKDF-Extract via HMAC-SHA3-512
        val hmac = HMac(SHA3Digest(512))
        hmac.init(KeyParameter(SALT_PQXDH))
        hmac.update(ikmBytes, 0, ikmBytes.size)
        val prk = ByteArray(64)
        hmac.doFinal(prk, 0)
        SecureZeroizer.zeroize(ikmBytes)

        // HKDF-Expand to 64 bytes
        val input = ByteBuffer.allocate(INFO_PQXDH.size + 1)
            .put(INFO_PQXDH)
            .put(0x01.toByte())
            .array()

        hmac.init(KeyParameter(prk))
        hmac.update(input, 0, input.size)
        val okm = ByteArray(64)
        hmac.doFinal(okm, 0)

        SecureZeroizer.zeroize(prk)
        return okm
    }
}
