package app.platform.client.core.crypto.ratchet

import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.crypto.pqc.MlKemEngine
import app.platform.client.core.security.antiforensic.SecureZeroizer
import org.bouncycastle.crypto.digests.SHA3Digest
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.params.KeyParameter
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Sovereign Military-Grade Hybrid Post-Quantum Double Ratchet Engine.
 *
 * Fully interoperable with backend PqDoubleRatchetEngine.java:
 * - Classical Diffie-Hellman: RFC 7748 X25519
 * - Post-Quantum KEM: NIST FIPS 203 ML-KEM-1024 (Kyber-1024)
 * - Symmetric KDF: HMAC-SHA3-512 (HKDF-Extract & HKDF-Expand)
 * - Payload AEAD: AES-256-GCM with Ratchet Header authenticated as Associated Data (AAD)
 * - Bounded LRU Cache for out-of-order skipped message keys (Max 100 entries with memory zeroization)
 */
class PqDoubleRatchet private constructor() {

    companion object {
        private const val MAX_SKIPPED_KEYS = 100
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_LENGTH_BITS = 128
        private val SECURE_RANDOM = SecureRandom()

        private val SALT_HYBRID = "Sovereign-PQ-Hybrid-Ratchet-Salt-v2".toByteArray(StandardCharsets.UTF_8)
        private val INFO_HYBRID = "PQ-Double-Ratchet-HybridSecret-v2".toByteArray(StandardCharsets.UTF_8)
        private val INFO_ROOT_KEY = "PQ-Double-Ratchet-NextRootKey".toByteArray(StandardCharsets.UTF_8)
        private val INFO_CHAIN_KEY = "PQ-Double-Ratchet-ChainKey".toByteArray(StandardCharsets.UTF_8)
        private val INFO_MESSAGE_KEY = "MessageKeyDerivation".toByteArray(StandardCharsets.UTF_8)

        /**
         * Creates a baseline PqDoubleRatchet instance with an initial shared secret.
         */
        fun create(initialSharedSecret: ByteArray, isInitiator: Boolean): PqDoubleRatchet {
            val engine = PqDoubleRatchet()
            engine.rootKey = initialSharedSecret.copyOf()
            engine.needsRatchetStepOnSend = false
            return engine
        }

        /**
         * Initialize Alice (initiator of the ratchet session).
         */
        fun initAlice(
            initialSharedSecret: ByteArray,
            bobDhPublicKey: ByteArray,
            bobKemPublicKey: ByteArray
        ): PqDoubleRatchet {
            val engine = PqDoubleRatchet()
            engine.rootKey = initialSharedSecret.copyOf()
            engine.remoteDhPublicKey = bobDhPublicKey.copyOf()
            engine.remoteKemPublicKey = bobKemPublicKey.copyOf()

            // 1. Generate Alice's initial ephemeral keypairs
            engine.localDhKeyPair = Curve25519Engine.generateX25519KeyPair(SECURE_RANDOM)
            engine.localKemKeyPair = MlKemEngine.generateKeyPair(SECURE_RANDOM)

            // 2. Compute initial hybrid agreement
            val dhSecret = Curve25519Engine.computeSharedSecret(
                engine.localDhKeyPair!!.privateKey,
                engine.remoteDhPublicKey!!
            )
            val kemResult = MlKemEngine.encapsulate(engine.remoteKemPublicKey!!, SECURE_RANDOM)

            val hybridSecret = deriveHybridSharedSecret(dhSecret, kemResult.sharedSecret)
            SecureZeroizer.zeroize(dhSecret)
            SecureZeroizer.zeroize(kemResult.sharedSecret)

            // 3. Advance root KDF -> initial sending chain key
            val (nextRk, chainKey) = kdfRoot(engine.rootKey!!, hybridSecret)
            SecureZeroizer.zeroize(engine.rootKey!!)
            SecureZeroizer.zeroize(hybridSecret)

            engine.rootKey = nextRk
            engine.sendingChainKey = chainKey
            engine.pendingKemEncapsulation = kemResult.cipherText
            engine.needsRatchetStepOnSend = false

            return engine
        }

        /**
         * Initialize Bob (recipient awaiting Alice's first ratchet message).
         */
        fun initBob(
            initialSharedSecret: ByteArray,
            bobDhKeyPair: Curve25519Engine.KeyPair,
            bobKemKeyPair: MlKemEngine.KeyPair
        ): PqDoubleRatchet {
            val engine = PqDoubleRatchet()
            engine.rootKey = initialSharedSecret.copyOf()
            engine.localDhKeyPair = bobDhKeyPair
            engine.localKemKeyPair = bobKemKeyPair
            engine.sendingChainKey = null
            engine.receivingChainKey = null
            engine.remoteDhPublicKey = null
            engine.remoteKemPublicKey = null
            engine.needsRatchetStepOnSend = false
            return engine
        }

        fun fromSnapshot(snapshot: RatchetStateSnapshot): PqDoubleRatchet {
            val engine = PqDoubleRatchet()
            engine.rootKey = snapshot.rootKey?.copyOf()
            engine.sendingChainKey = snapshot.sendingChainKey?.copyOf()
            engine.receivingChainKey = snapshot.receivingChainKey?.copyOf()
            engine.localDhKeyPair = snapshot.localDhKeyPair
            engine.localKemKeyPair = snapshot.localKemKeyPair
            engine.remoteDhPublicKey = snapshot.remoteDhPublicKey?.copyOf()
            engine.remoteKemPublicKey = snapshot.remoteKemPublicKey?.copyOf()
            engine.sequenceNumberSending = snapshot.sequenceNumberSending
            engine.sequenceNumberReceiving = snapshot.sequenceNumberReceiving
            engine.previousChainLength = snapshot.previousChainLength
            engine.pendingKemEncapsulation = snapshot.pendingKemEncapsulation?.copyOf()
            engine.needsRatchetStepOnSend = snapshot.needsRatchetStepOnSend
            snapshot.skippedKeys.forEach { (k, v) -> engine.skippedMessageKeys[k] = v.copyOf() }
            return engine
        }

        // =====================================================================
        // Cryptographic KDF Primitives (HMAC-SHA3-512)
        // =====================================================================

        private fun hmacSha3_512(key: ByteArray, data: ByteArray): ByteArray {
            val hmac = HMac(SHA3Digest(512))
            hmac.init(KeyParameter(key))
            hmac.update(data, 0, data.size)
            val out = ByteArray(64)
            hmac.doFinal(out, 0)
            return out
        }

        private fun kdfRoot(currentRootKey: ByteArray, inputKeyMaterial: ByteArray): Pair<ByteArray, ByteArray> {
            val prk = hmacSha3_512(currentRootKey, inputKeyMaterial)

            // HKDF-Expand Step 1: Next Root Key
            val buf1 = ByteBuffer.allocate(INFO_ROOT_KEY.size + 1)
                .put(INFO_ROOT_KEY)
                .put(0x01.toByte())
                .array()
            val nextRk = hmacSha3_512(prk, buf1)

            // HKDF-Expand Step 2: Derived Chain Key
            val buf2 = ByteBuffer.allocate(nextRk.size + INFO_CHAIN_KEY.size + 1)
                .put(nextRk)
                .put(INFO_CHAIN_KEY)
                .put(0x02.toByte())
                .array()
            val chainKey = hmacSha3_512(prk, buf2)

            SecureZeroizer.zeroize(prk)
            return Pair(nextRk, chainKey)
        }

        private fun advanceChain(currentChainKey: ByteArray): ByteArray {
            return hmacSha3_512(currentChainKey, byteArrayOf(0x01))
        }

        private fun deriveMessageAndMacKeys(chainKey: ByteArray, seq: Int): RatchetKeys {
            val seqBytes = ByteBuffer.allocate(4).putInt(seq).array()
            val input = ByteBuffer.allocate(INFO_MESSAGE_KEY.size + seqBytes.size + 1)
                .put(INFO_MESSAGE_KEY)
                .put(seqBytes)
                .put(0x02.toByte())
                .array()

            val fullKeyBytes = hmacSha3_512(chainKey, input)
            val aesKey = fullKeyBytes.copyOfRange(0, 32)
            val macKey = fullKeyBytes.copyOfRange(32, 48)

            SecureZeroizer.zeroize(fullKeyBytes)
            return RatchetKeys(aesKey, macKey)
        }

        private fun deriveHybridSharedSecret(dhSecret: ByteArray, kemSecret: ByteArray): ByteArray {
            // IKM = DH_secret || KEM_secret
            val ikm = ByteArray(dhSecret.size + kemSecret.size)
            System.arraycopy(dhSecret, 0, ikm, 0, dhSecret.size)
            System.arraycopy(kemSecret, 0, ikm, dhSecret.size, kemSecret.size)

            val prk = hmacSha3_512(SALT_HYBRID, ikm)
            SecureZeroizer.zeroize(ikm)

            // HKDF-Expand to 64 bytes
            val input = ByteBuffer.allocate(INFO_HYBRID.size + 1)
                .put(INFO_HYBRID)
                .put(0x01.toByte())
                .array()
            val okm = hmacSha3_512(prk, input)

            SecureZeroizer.zeroize(prk)
            return okm
        }
    }

    // State Variables
    private var rootKey: ByteArray? = null
    private var sendingChainKey: ByteArray? = null
    private var receivingChainKey: ByteArray? = null

    private var localDhKeyPair: Curve25519Engine.KeyPair? = null
    private var localKemKeyPair: MlKemEngine.KeyPair? = null

    private var remoteDhPublicKey: ByteArray? = null
    private var remoteKemPublicKey: ByteArray? = null

    private var sequenceNumberSending: Int = 0
    private var sequenceNumberReceiving: Int = 0
    private var previousChainLength: Int = 0

    private var pendingKemEncapsulation: ByteArray? = null
    private var needsRatchetStepOnSend: Boolean = false

    private data class RatchetKeys(val aesKey: ByteArray, val macKey: ByteArray)

    // Bounded LRU cache for skipped message keys (Max 100 entries)
    private val skippedMessageKeys = object : LinkedHashMap<String, ByteArray>(MAX_SKIPPED_KEYS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean {
            if (size > MAX_SKIPPED_KEYS) {
                eldest?.value?.let { SecureZeroizer.zeroize(it) }
                return true
            }
            return false
        }
    }

    /**
     * Encrypts a plaintext byte array into a self-authenticating PQ Double Ratchet message envelope.
     */
    @Synchronized
    fun encrypt(plaintext: ByteArray): PqDoubleRatchetMessage {
        if (needsRatchetStepOnSend) {
            performAsymmetricRatchetStepSender()
            needsRatchetStepOnSend = false
        }

        val currentSendingChain = sendingChainKey
            ?: throw IllegalStateException("Sending chain not initialized")

        // Symmetric ratchet advancement
        val derivedKeys = deriveMessageAndMacKeys(currentSendingChain, sequenceNumberSending)
        sendingChainKey = advanceChain(currentSendingChain)
        SecureZeroizer.zeroize(currentSendingChain)

        // Assemble Header
        val dhPub = localDhKeyPair!!.publicKey
        val kemEnc = pendingKemEncapsulation
        val kemPub = localKemKeyPair?.publicKey

        val header = PqDoubleRatchetHeader(
            dhRatchetPublicKey = dhPub,
            kemEncapsulation = kemEnc,
            kemRatchetPublicKey = kemPub,
            sequenceNumber = sequenceNumberSending,
            previousChainLength = previousChainLength
        )

        pendingKemEncapsulation = null
        sequenceNumberSending++

        // Encrypt via AES-256-GCM with serialized Header as Associated Data (AAD)
        val iv = ByteArray(GCM_IV_LENGTH)
        SECURE_RANDOM.nextBytes(iv)

        val headerBytes = header.serialize()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(derivedKeys.aesKey, "AES"), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        cipher.updateAAD(headerBytes)
        val ciphertext = cipher.doFinal(plaintext)

        SecureZeroizer.zeroize(derivedKeys.aesKey)
        SecureZeroizer.zeroize(derivedKeys.macKey)

        return PqDoubleRatchetMessage(header, iv, ciphertext)
    }

    /**
     * Decrypts a received PQ Double Ratchet message envelope into plaintext.
     */
    data class DecryptedMessageResult(
        val plaintext: ByteArray,
        val disclosedMacKeyBase64: String
    )

    fun decrypt(message: PqDoubleRatchetMessage): ByteArray {
        return decryptWithMac(message).plaintext
    }

    @Synchronized
    fun decryptWithMac(message: PqDoubleRatchetMessage): DecryptedMessageResult {
        val header = message.header
        val dhRatchetPub = header.dhRatchetPublicKey
            ?: throw IllegalArgumentException("Missing DH ratchet public key in header")
        val remoteKeyFingerprint = Base64.getEncoder().encodeToString(dhRatchetPub)

        // Check if message key was previously skipped and cached
        val skippedKeyId = "${remoteKeyFingerprint}_${header.sequenceNumber}"
        if (skippedMessageKeys.containsKey(skippedKeyId)) {
            val mk = skippedMessageKeys.remove(skippedKeyId)!!
            try {
                val pt = decryptPayload(message, mk)
                return DecryptedMessageResult(pt, Base64.getEncoder().encodeToString(mk))
            } finally {
                SecureZeroizer.zeroize(mk)
            }
        }

        // Check if DH ratchet key has changed (new turn from peer)
        val isNewRatchetKey = remoteDhPublicKey == null || !remoteDhPublicKey!!.contentEquals(dhRatchetPub)

        if (isNewRatchetKey) {
            skipMessageKeys(header.previousChainLength)
            performAsymmetricRatchetStepReceiver(header)
        }

        skipMessageKeys(header.sequenceNumber)

        val currentReceivingChain = receivingChainKey
            ?: throw IllegalStateException("Receiving chain not initialized")

        val derivedKeys = deriveMessageAndMacKeys(currentReceivingChain, header.sequenceNumber)
        receivingChainKey = advanceChain(currentReceivingChain)
        SecureZeroizer.zeroize(currentReceivingChain)

        sequenceNumberReceiving = header.sequenceNumber + 1

        val macKeyBase64 = Base64.getEncoder().encodeToString(derivedKeys.macKey)
        val plaintext = decryptPayload(message, derivedKeys.aesKey)
        SecureZeroizer.zeroize(derivedKeys.aesKey)
        SecureZeroizer.zeroize(derivedKeys.macKey)

        return DecryptedMessageResult(plaintext, macKeyBase64)
    }

    private fun decryptPayload(message: PqDoubleRatchetMessage, aesKey: ByteArray): ByteArray {
        val headerBytes = message.header.serialize()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(GCM_TAG_LENGTH_BITS, message.iv))
        cipher.updateAAD(headerBytes)
        return cipher.doFinal(message.ciphertext)
    }

    private fun skipMessageKeys(untilSequence: Int) {
        if (receivingChainKey == null) return

        while (sequenceNumberReceiving < untilSequence) {
            val derivedKeys = deriveMessageAndMacKeys(receivingChainKey!!, sequenceNumberReceiving)
            val nextChain = advanceChain(receivingChainKey!!)
            SecureZeroizer.zeroize(receivingChainKey!!)
            receivingChainKey = nextChain

            val remoteKeyFingerprint = remoteDhPublicKey?.let { Base64.getEncoder().encodeToString(it) } ?: "INIT"
            skippedMessageKeys["${remoteKeyFingerprint}_${sequenceNumberReceiving}"] = derivedKeys.aesKey
            SecureZeroizer.zeroize(derivedKeys.macKey)

            sequenceNumberReceiving++
        }
    }

    private fun performAsymmetricRatchetStepReceiver(header: PqDoubleRatchetHeader) {
        previousChainLength = sequenceNumberSending
        sequenceNumberSending = 0
        sequenceNumberReceiving = 0

        remoteDhPublicKey = header.dhRatchetPublicKey
        if (header.kemRatchetPublicKey != null && header.kemRatchetPublicKey.isNotEmpty()) {
            remoteKemPublicKey = header.kemRatchetPublicKey
        }

        // 1. Decapsulate Kyber KEM secret if encapsulation payload is present
        val kemSecret = if (header.kemEncapsulation != null && header.kemEncapsulation.isNotEmpty()) {
            MlKemEngine.decapsulate(header.kemEncapsulation, localKemKeyPair!!.privateKey)
        } else {
            ByteArray(32)
        }

        // 2. Compute DH agreement with peer's new DH public key
        val dhSecret = Curve25519Engine.computeSharedSecret(localDhKeyPair!!.privateKey, remoteDhPublicKey!!)

        // 3. Derive hybrid secret
        val hybridSecret = deriveHybridSharedSecret(dhSecret, kemSecret)
        SecureZeroizer.zeroize(dhSecret)
        SecureZeroizer.zeroize(kemSecret)

        // 4. Update Root Key -> new receiving chain key
        val (nextRk, chainKey) = kdfRoot(rootKey!!, hybridSecret)
        SecureZeroizer.zeroize(rootKey!!)
        SecureZeroizer.zeroize(hybridSecret)

        rootKey = nextRk
        receivingChainKey = chainKey

        // Mark that our next outgoing message must execute an asymmetric step
        needsRatchetStepOnSend = true
    }

    private fun performAsymmetricRatchetStepSender() {
        localDhKeyPair = Curve25519Engine.generateX25519KeyPair(SECURE_RANDOM)
        localKemKeyPair = MlKemEngine.generateKeyPair(SECURE_RANDOM)

        val dhSecret = Curve25519Engine.computeSharedSecret(localDhKeyPair!!.privateKey, remoteDhPublicKey!!)
        val kemResult = MlKemEngine.encapsulate(remoteKemPublicKey!!, SECURE_RANDOM)

        val hybridSecret = deriveHybridSharedSecret(dhSecret, kemResult.sharedSecret)
        SecureZeroizer.zeroize(dhSecret)
        SecureZeroizer.zeroize(kemResult.sharedSecret)

        val (nextRk, chainKey) = kdfRoot(rootKey!!, hybridSecret)
        SecureZeroizer.zeroize(rootKey!!)
        SecureZeroizer.zeroize(hybridSecret)

        rootKey = nextRk
        sendingChainKey = chainKey
        pendingKemEncapsulation = kemResult.cipherText
        sequenceNumberSending = 0
    }

    fun ratchetEncrypt(plaintext: ByteArray): PqDoubleRatchetMessage = encrypt(plaintext)
    fun ratchetDecrypt(message: PqDoubleRatchetMessage): ByteArray = decrypt(message)
    fun ratchetDecryptWithMac(message: PqDoubleRatchetMessage): DecryptedMessageResult = decryptWithMac(message)

    fun exportState(): RatchetStateSnapshot {
        return RatchetStateSnapshot(
            rootKey = rootKey?.copyOf(),
            sendingChainKey = sendingChainKey?.copyOf(),
            receivingChainKey = receivingChainKey?.copyOf(),
            localDhKeyPair = localDhKeyPair,
            localKemKeyPair = localKemKeyPair,
            remoteDhPublicKey = remoteDhPublicKey?.copyOf(),
            remoteKemPublicKey = remoteKemPublicKey?.copyOf(),
            sequenceNumberSending = sequenceNumberSending,
            sequenceNumberReceiving = sequenceNumberReceiving,
            previousChainLength = previousChainLength,
            pendingKemEncapsulation = pendingKemEncapsulation?.copyOf(),
            needsRatchetStepOnSend = needsRatchetStepOnSend,
            skippedKeys = skippedMessageKeys.mapValues { it.value.copyOf() }
        )
    }

    data class RatchetStateSnapshot(
        val rootKey: ByteArray?,
        val sendingChainKey: ByteArray?,
        val receivingChainKey: ByteArray?,
        val localDhKeyPair: Curve25519Engine.KeyPair?,
        val localKemKeyPair: MlKemEngine.KeyPair?,
        val remoteDhPublicKey: ByteArray?,
        val remoteKemPublicKey: ByteArray?,
        val sequenceNumberSending: Int,
        val sequenceNumberReceiving: Int,
        val previousChainLength: Int,
        val pendingKemEncapsulation: ByteArray?,
        val needsRatchetStepOnSend: Boolean,
        val skippedKeys: Map<String, ByteArray>
    ) {
        fun serialize(): ByteArray {
            ByteArrayOutputStream().use { baos ->
                DataOutputStream(baos).use { dos ->
                    dos.writeByte(1) // version
                    writeNullableBytes(dos, rootKey)
                    writeNullableBytes(dos, sendingChainKey)
                    writeNullableBytes(dos, receivingChainKey)
                    if (localDhKeyPair != null) {
                        dos.writeBoolean(true)
                        writeBytes(dos, localDhKeyPair.publicKey)
                        writeBytes(dos, localDhKeyPair.privateKey)
                    } else {
                        dos.writeBoolean(false)
                    }
                    if (localKemKeyPair != null) {
                        dos.writeBoolean(true)
                        writeBytes(dos, localKemKeyPair.publicKey)
                        writeBytes(dos, localKemKeyPair.privateKey)
                    } else {
                        dos.writeBoolean(false)
                    }
                    writeNullableBytes(dos, remoteDhPublicKey)
                    writeNullableBytes(dos, remoteKemPublicKey)
                    dos.writeInt(sequenceNumberSending)
                    dos.writeInt(sequenceNumberReceiving)
                    dos.writeInt(previousChainLength)
                    writeNullableBytes(dos, pendingKemEncapsulation)
                    dos.writeBoolean(needsRatchetStepOnSend)
                    dos.writeInt(skippedKeys.size)
                    for ((k, v) in skippedKeys) {
                        dos.writeUTF(k)
                        writeBytes(dos, v)
                    }
                    dos.flush()
                    return baos.toByteArray()
                }
            }
        }

        companion object {
            private fun writeNullableBytes(dos: DataOutputStream, bytes: ByteArray?) {
                if (bytes != null) {
                    dos.writeBoolean(true)
                    writeBytes(dos, bytes)
                } else {
                    dos.writeBoolean(false)
                }
            }

            private fun writeBytes(dos: DataOutputStream, bytes: ByteArray) {
                dos.writeInt(bytes.size)
                dos.write(bytes)
            }

            private fun readNullableBytes(dis: DataInputStream): ByteArray? {
                return if (dis.readBoolean()) readBytes(dis) else null
            }

            private fun readBytes(dis: DataInputStream): ByteArray {
                val len = dis.readInt()
                val b = ByteArray(len)
                dis.readFully(b)
                return b
            }

            fun deserialize(bytes: ByteArray): RatchetStateSnapshot {
                ByteArrayInputStream(bytes).use { bais ->
                    DataInputStream(bais).use { dis ->
                        dis.readByte() // version check
                        val rootKey = readNullableBytes(dis)
                        val sendingChainKey = readNullableBytes(dis)
                        val receivingChainKey = readNullableBytes(dis)
                        val localDhKeyPair = if (dis.readBoolean()) {
                            Curve25519Engine.KeyPair(readBytes(dis), readBytes(dis))
                        } else null
                        val localKemKeyPair = if (dis.readBoolean()) {
                            MlKemEngine.KeyPair(readBytes(dis), readBytes(dis))
                        } else null
                        val remoteDhPublicKey = readNullableBytes(dis)
                        val remoteKemPublicKey = readNullableBytes(dis)
                        val sequenceNumberSending = dis.readInt()
                        val sequenceNumberReceiving = dis.readInt()
                        val previousChainLength = dis.readInt()
                        val pendingKemEncapsulation = readNullableBytes(dis)
                        val needsRatchetStepOnSend = dis.readBoolean()
                        val skippedCount = dis.readInt()
                        val skipped = mutableMapOf<String, ByteArray>()
                        for (i in 0 until skippedCount) {
                            val k = dis.readUTF()
                            val v = readBytes(dis)
                            skipped[k] = v
                        }
                        return RatchetStateSnapshot(
                            rootKey, sendingChainKey, receivingChainKey,
                            localDhKeyPair, localKemKeyPair,
                            remoteDhPublicKey, remoteKemPublicKey,
                            sequenceNumberSending, sequenceNumberReceiving,
                            previousChainLength, pendingKemEncapsulation,
                            needsRatchetStepOnSend, skipped
                        )
                    }
                }
            }
        }
    }
}

// =============================================================================
// Sovereign Post-Quantum TreeKEM MLS Group Messaging Engine (RFC 9420 Hardened)
// =============================================================================

data class TreeKemMemberKeys(
    val leafIndex: Int,
    val dhKeyPair: Curve25519Engine.KeyPair,
    val kemKeyPair: MlKemEngine.KeyPair
)

data class CopathEncapsulation(
    val targetNodeIndex: Int,
    val ephemeralDhPublicKey: ByteArray,
    val kemCiphertext: ByteArray,
    val encryptedPathSecret: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CopathEncapsulation) return false
        return targetNodeIndex == other.targetNodeIndex &&
                ephemeralDhPublicKey.contentEquals(other.ephemeralDhPublicKey) &&
                kemCiphertext.contentEquals(other.kemCiphertext) &&
                encryptedPathSecret.contentEquals(other.encryptedPathSecret)
    }

    override fun hashCode(): Int {
        var result = targetNodeIndex
        result = 31 * result + ephemeralDhPublicKey.contentHashCode()
        result = 31 * result + kemCiphertext.contentHashCode()
        result = 31 * result + encryptedPathSecret.contentHashCode()
        return result
    }
}

data class GroupCommit(
    val groupId: String,
    val targetEpoch: Long,
    val senderLeafIndex: Int,
    val copathEncapsulations: List<CopathEncapsulation>,
    val confirmationTag: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GroupCommit) return false
        return groupId == other.groupId &&
                targetEpoch == other.targetEpoch &&
                senderLeafIndex == other.senderLeafIndex &&
                copathEncapsulations == other.copathEncapsulations &&
                confirmationTag.contentEquals(other.confirmationTag)
    }

    override fun hashCode(): Int {
        var result = groupId.hashCode()
        result = 31 * result + targetEpoch.hashCode()
        result = 31 * result + senderLeafIndex
        result = 31 * result + copathEncapsulations.hashCode()
        result = 31 * result + confirmationTag.contentHashCode()
        return result
    }
}

class GroupEpochState(
    val groupId: String,
    val epoch: Long,
    rootSecret: ByteArray,
    groupRendezvousSeed: ByteArray,
    groupAppKey: ByteArray,
    confirmationTag: ByteArray,
    var messageCounter: Long = 0L
) {
    val rootSecret: ByteArray = rootSecret.copyOf()
    val groupRendezvousSeed: ByteArray = groupRendezvousSeed.copyOf()
    val groupAppKey: ByteArray = groupAppKey.copyOf()
    val confirmationTag: ByteArray = confirmationTag.copyOf()

    fun zeroize() {
        SecureZeroizer.zeroize(rootSecret)
        SecureZeroizer.zeroize(groupRendezvousSeed)
        SecureZeroizer.zeroize(groupAppKey)
        SecureZeroizer.zeroize(confirmationTag)
    }

    fun serialize(): ByteArray {
        ByteArrayOutputStream().use { baos ->
            DataOutputStream(baos).use { dos ->
                dos.writeByte(1) // version
                dos.writeUTF(groupId)
                dos.writeLong(epoch)
                dos.writeLong(messageCounter)
                dos.writeInt(rootSecret.size)
                dos.write(rootSecret)
                dos.writeInt(groupRendezvousSeed.size)
                dos.write(groupRendezvousSeed)
                dos.writeInt(groupAppKey.size)
                dos.write(groupAppKey)
                dos.writeInt(confirmationTag.size)
                dos.write(confirmationTag)
                dos.flush()
                return baos.toByteArray()
            }
        }
    }

    companion object {
        fun deserialize(bytes: ByteArray): GroupEpochState {
            ByteArrayInputStream(bytes).use { bais ->
                DataInputStream(bais).use { dis ->
                    dis.readByte() // version check
                    val groupId = dis.readUTF()
                    val epoch = dis.readLong()
                    val messageCounter = dis.readLong()

                    val rootSecretLen = dis.readInt()
                    val rootSecret = ByteArray(rootSecretLen)
                    dis.readFully(rootSecret)

                    val rendezvousLen = dis.readInt()
                    val rendezvous = ByteArray(rendezvousLen)
                    dis.readFully(rendezvous)

                    val appKeyLen = dis.readInt()
                    val appKey = ByteArray(appKeyLen)
                    dis.readFully(appKey)

                    val tagLen = dis.readInt()
                    val tag = ByteArray(tagLen)
                    dis.readFully(tag)

                    return GroupEpochState(
                        groupId, epoch, rootSecret, rendezvous, appKey, tag, messageCounter
                    )
                }
            }
        }
    }
}

class TreeKemNode(
    val nodeIndex: Int,
    var isBlank: Boolean = true,
    var dhPublicKey: ByteArray? = null,
    var dhPrivateKey: ByteArray? = null,
    var kemPublicKey: ByteArray? = null,
    var kemPrivateKey: ByteArray? = null,
    var nodeHash: ByteArray? = null,
    var pathSecret: ByteArray? = null
) {
    fun hasPrivateKey(): Boolean = dhPrivateKey != null || kemPrivateKey != null

    fun markBlank() {
        isBlank = true
        zeroizePrivateKeys()
        dhPublicKey = null
        kemPublicKey = null
        nodeHash = null
    }

    fun update(
        dhPub: ByteArray,
        dhPriv: ByteArray?,
        kemPub: ByteArray,
        kemPriv: ByteArray?,
        hash: ByteArray?
    ) {
        zeroizePrivateKeys()
        isBlank = false
        dhPublicKey = dhPub.copyOf()
        dhPrivateKey = dhPriv?.copyOf()
        kemPublicKey = kemPub.copyOf()
        kemPrivateKey = kemPriv?.copyOf()
        nodeHash = hash?.copyOf()
    }

    fun updatePublicOnly(dhPub: ByteArray, kemPub: ByteArray, hash: ByteArray?) {
        update(dhPub, null, kemPub, null, hash)
    }

    fun zeroizePrivateKeys() {
        dhPrivateKey?.let { SecureZeroizer.zeroize(it) }
        dhPrivateKey = null
        kemPrivateKey?.let { SecureZeroizer.zeroize(it) }
        kemPrivateKey = null
        pathSecret?.let { SecureZeroizer.zeroize(it) }
        pathSecret = null
    }

    companion object {
        fun blank(nodeIndex: Int): TreeKemNode = TreeKemNode(nodeIndex, isBlank = true)
    }
}

class TreeKemTree(val numLeaves: Int) {
    init {
        require(numLeaves > 0) { "Group must contain at least 1 member leaf." }
    }

    val treeSize: Int = (2 * numLeaves) - 1
    val rootIndex: Int = calculateRoot(numLeaves)
    private val nodes: MutableMap<Int, TreeKemNode> = HashMap()

    init {
        for (i in 0 until treeSize) {
            nodes[i] = TreeKemNode.blank(i)
        }
    }

    fun getNode(index: Int): TreeKemNode = nodes.getOrPut(index) { TreeKemNode.blank(index) }

    fun setNode(index: Int, node: TreeKemNode) {
        nodes[index] = node
    }

    fun blankNode(index: Int) {
        nodes[index]?.markBlank()
    }

    fun level(x: Int): Int = java.lang.Integer.numberOfTrailingZeros(x.inv())

    fun left(x: Int): Int {
        val k = level(x)
        require(k != 0) { "Leaf node $x has no children." }
        return x - (1 shl (k - 1))
    }

    fun right(x: Int): Int {
        val k = level(x)
        require(k != 0) { "Leaf node $x has no children." }
        var r = x + (1 shl (k - 1))
        while (r >= treeSize) {
            r = left(r)
        }
        return r
    }

    fun parent(x: Int): Int {
        require(x != rootIndex) { "Root node $x has no parent." }
        var curr = rootIndex
        var p = -1
        while (curr != x) {
            p = curr
            curr = if (x < curr) left(curr) else right(curr)
        }
        return p
    }

    fun directPath(leafIndex: Int): List<Int> {
        val leafNodeIndex = leafToNodeIndex(leafIndex)
        require(leafNodeIndex in 0 until treeSize && (leafNodeIndex % 2 == 0)) {
            "Invalid leaf index: $leafIndex"
        }
        val path = mutableListOf<Int>()
        var curr = leafNodeIndex
        while (curr != rootIndex) {
            val p = parent(curr)
            path.add(p)
            curr = p
        }
        return path
    }

    fun copath(leafIndex: Int): List<Int> {
        val leafNodeIndex = leafToNodeIndex(leafIndex)
        val path = directPath(leafIndex)
        val copath = mutableListOf<Int>()
        var curr = leafNodeIndex
        for (p in path) {
            val sib = if (curr == left(p)) right(p) else left(p)
            if (sib < treeSize) {
                copath.add(sib)
            }
            curr = p
        }
        return copath
    }

    fun resolve(nodeIndex: Int): List<TreeKemNode> {
        val result = mutableListOf<TreeKemNode>()
        resolveInternal(nodeIndex, result)
        return result
    }

    private fun resolveInternal(nodeIndex: Int, accumulator: MutableList<TreeKemNode>) {
        if (nodeIndex >= treeSize) return
        val node = nodes[nodeIndex]
        if (node != null && !node.isBlank) {
            accumulator.add(node)
            return
        }
        if (nodeIndex % 2 == 0) return // blank leaf
        resolveInternal(left(nodeIndex), accumulator)
        resolveInternal(right(nodeIndex), accumulator)
    }

    companion object {
        fun leafToNodeIndex(leafIndex: Int): Int = leafIndex * 2

        fun calculateRoot(n: Int): Int {
            if (n <= 1) return 0
            var w = 1
            while ((w shl 1) <= (2 * n - 1)) {
                w = w shl 1
            }
            return w - 1
        }
    }
}

data class GroupInitResult(
    val tree: TreeKemTree,
    val epochState: GroupEpochState,
    val initialCommit: GroupCommit
)

class PqTreeKemEngine {

    companion object {
        private val CSPRNG = SecureRandom()
        private const val AES_GCM = "AES/GCM/NoPadding"
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val GCM_IV_LENGTH_BYTES = 12
        const val EXACT_FRAME_SIZE = 4096

        fun createGenesisEpoch(groupId: String, genesisSalt: ByteArray = ByteArray(32).also { CSPRNG.nextBytes(it) }): GroupEpochState {
            require(genesisSalt.size == 32) { "Genesis salt must be exactly 32 bytes." }
            val groupIdBytes = groupId.toByteArray(StandardCharsets.UTF_8)
            val ikm = ByteArray(groupIdBytes.size + genesisSalt.size)
            System.arraycopy(groupIdBytes, 0, ikm, 0, groupIdBytes.size)
            System.arraycopy(genesisSalt, 0, ikm, groupIdBytes.size, genesisSalt.size)

            val initialRootSecret = hkdfSha3_512(ikm, null, "GENESIS-ROOT-0", 64)
            SecureZeroizer.zeroize(ikm)

            val rendezvous = hkdfSha3_512(initialRootSecret, null, "INIT-RENDEZVOUS", 32)
            val appKey = hkdfSha3_512(initialRootSecret, null, "INIT-APP", 32)
            val tag = computeConfirmationTagStatic(initialRootSecret)
            return GroupEpochState(groupId, 0L, initialRootSecret, rendezvous, appKey, tag)
        }

        fun hkdfSha3_512(ikm: ByteArray, salt: ByteArray?, info: String, outputLength: Int): ByteArray {
            val hashLen = 64
            val actualSalt = if (salt == null || salt.isEmpty()) ByteArray(hashLen) else salt

            // Extract: PRK = HMAC-SHA3-512(actualSalt, ikm)
            val prkHmac = HMac(SHA3Digest(512))
            prkHmac.init(KeyParameter(actualSalt))
            prkHmac.update(ikm, 0, ikm.size)
            val prk = ByteArray(hashLen)
            prkHmac.doFinal(prk, 0)

            // Expand: RFC 5869 counter loop
            val infoBytes = info.toByteArray(StandardCharsets.UTF_8)
            val okm = ByteArray(outputLength)
            var prev = ByteArray(0)
            var offset = 0
            var counter = 1

            val expandHmac = HMac(SHA3Digest(512))
            while (offset < outputLength) {
                expandHmac.init(KeyParameter(prk))
                if (prev.isNotEmpty()) {
                    expandHmac.update(prev, 0, prev.size)
                }
                expandHmac.update(infoBytes, 0, infoBytes.size)
                expandHmac.update(counter.toByte())
                prev = ByteArray(hashLen)
                expandHmac.doFinal(prev, 0)

                val toCopy = minOf(hashLen, outputLength - offset)
                System.arraycopy(prev, 0, okm, offset, toCopy)
                offset += toCopy
                counter++
            }

            SecureZeroizer.zeroize(prk)
            SecureZeroizer.zeroize(prev)
            return okm
        }

        fun deriveSubKey(ikm: ByteArray, info: String, len: Int): ByteArray {
            return hkdfSha3_512(ikm, null, info, len)
        }

        fun computeConfirmationTagStatic(epochSecret: ByteArray): ByteArray {
            val hmac = HMac(SHA3Digest(512))
            hmac.init(KeyParameter(epochSecret))
            val label = "CONFIRM-EPOCH-TAG".toByteArray(StandardCharsets.UTF_8)
            hmac.update(label, 0, label.size)
            val tag = ByteArray(64)
            hmac.doFinal(tag, 0)
            return tag
        }

        fun computeNodeHash(dhPub: ByteArray, kemPub: ByteArray): ByteArray {
            val digest = SHA3Digest(256)
            digest.update(dhPub, 0, dhPub.size)
            digest.update(kemPub, 0, kemPub.size)
            val out = ByteArray(32)
            digest.doFinal(out, 0)
            return out
        }
    }

    fun createGroup(groupId: String, members: List<TreeKemMemberKeys>): GroupInitResult {
        require(members.isNotEmpty()) { "Cannot create an empty TreeKEM squad." }

        val numLeaves = members.size
        val tree = TreeKemTree(numLeaves)

        for (m in members) {
            val nodeIdx = TreeKemTree.leafToNodeIndex(m.leafIndex)
            val nodeHash = computeNodeHash(m.dhKeyPair.publicKey, m.kemKeyPair.publicKey)
            val node = TreeKemNode(
                nodeIndex = nodeIdx,
                isBlank = false,
                dhPublicKey = m.dhKeyPair.publicKey,
                dhPrivateKey = m.dhKeyPair.privateKey,
                kemPublicKey = m.kemKeyPair.publicKey,
                kemPrivateKey = m.kemKeyPair.privateKey,
                nodeHash = nodeHash
            )
            tree.setNode(nodeIdx, node)
        }

        val baseEpoch = createGenesisEpoch(groupId)
        val commit = update(tree, 0, baseEpoch)
        val epoch1 = applyCommit(tree, commit, 0, baseEpoch)

        return GroupInitResult(tree, epoch1, commit)
    }

    fun update(tree: TreeKemTree, updaterLeafIndex: Int, currentEpoch: GroupEpochState): GroupCommit {
        val leafNodeIndex = TreeKemTree.leafToNodeIndex(updaterLeafIndex)
        val directPath = tree.directPath(updaterLeafIndex)
        val copath = tree.copath(updaterLeafIndex)

        var currentPathSecret = ByteArray(64).also { CSPRNG.nextBytes(it) }
        val encapsulations = mutableListOf<CopathEncapsulation>()

        var pathIdx = 0
        for (p in directPath) {
            val copathNode = copath[pathIdx]
            val parentPathSecret = deriveSubKey(currentPathSecret, "PARENT-PATH", 64)

            val newDhPair = Curve25519Engine.generateX25519KeyPair(CSPRNG)
            val newKemPair = MlKemEngine.generateKeyPair(CSPRNG)
            val nodeHash = computeNodeHash(newDhPair.publicKey, newKemPair.publicKey)

            tree.getNode(p).update(
                newDhPair.publicKey,
                newDhPair.privateKey,
                newKemPair.publicKey,
                newKemPair.privateKey,
                nodeHash
            )
            tree.getNode(p).pathSecret = parentPathSecret.copyOf()

            val resolution = tree.resolve(copathNode)
            for (resNode in resolution) {
                val enc = encapsulateToNode(resNode, parentPathSecret)
                encapsulations.add(enc)
            }

            currentPathSecret = parentPathSecret
            pathIdx++
        }

        val newRootSecret = currentPathSecret
        val targetEpoch = currentEpoch.epoch + 1
        val newEpochSecret = hkdfSha3_512(currentEpoch.rootSecret, newRootSecret, "EPOCH-TRANSITION", 64)
        val confirmationTag = computeConfirmationTagStatic(newEpochSecret)

        return GroupCommit(
            groupId = currentEpoch.groupId,
            targetEpoch = targetEpoch,
            senderLeafIndex = updaterLeafIndex,
            copathEncapsulations = encapsulations,
            confirmationTag = confirmationTag
        )
    }

    fun applyCommit(
        tree: TreeKemTree,
        commit: GroupCommit,
        receiverLeafIndex: Int,
        currentEpoch: GroupEpochState
    ): GroupEpochState {
        val leafNodeIndex = TreeKemTree.leafToNodeIndex(receiverLeafIndex)
        val newRootSecret: ByteArray

        if (receiverLeafIndex == commit.senderLeafIndex) {
            val rootNode = tree.getNode(tree.rootIndex)
            newRootSecret = rootNode.pathSecret ?: error("Sender root path secret is null.")
        } else {
            val directPath = tree.directPath(receiverLeafIndex)
            val searchPath = mutableListOf(leafNodeIndex).apply { addAll(directPath) }

            var matchingEnc: CopathEncapsulation? = null
            var matchedNodeIndex = -1

            for (enc in commit.copathEncapsulations) {
                if (searchPath.contains(enc.targetNodeIndex)) {
                    val localNode = tree.getNode(enc.targetNodeIndex)
                    if (localNode.hasPrivateKey()) {
                        matchingEnc = enc
                        matchedNodeIndex = enc.targetNodeIndex
                        break
                    }
                }
            }

            if (matchingEnc == null) {
                throw SecurityException("Evicted or invalid member: No decapsulation path available in GroupCommit.")
            }

            val decryptingNode = tree.getNode(matchedNodeIndex)
            val parentPathSecret = decapsulateFromNode(decryptingNode, matchingEnc)

            var curr = tree.parent(matchedNodeIndex)
            var pathSecret = parentPathSecret

            while (curr != tree.rootIndex) {
                pathSecret = deriveSubKey(pathSecret, "PARENT-PATH", 64)
                curr = tree.parent(curr)
            }
            newRootSecret = pathSecret
        }

        val nextEpoch = commit.targetEpoch
        val newEpochSecret = hkdfSha3_512(currentEpoch.rootSecret, newRootSecret, "EPOCH-TRANSITION", 64)
        val expectedTag = computeConfirmationTagStatic(newEpochSecret)

        if (!java.security.MessageDigest.isEqual(expectedTag, commit.confirmationTag)) {
            throw SecurityException("Epoch confirmation tag mismatch: Commit verification failed.")
        }

        val groupRendezvousSeed = deriveSubKey(newEpochSecret, "RENDEZVOUS-SEED", 32)
        val groupAppKey = deriveSubKey(newEpochSecret, "APP-KEY", 32)

        return GroupEpochState(
            commit.groupId,
            nextEpoch,
            newRootSecret,
            groupRendezvousSeed,
            groupAppKey,
            expectedTag
        )
    }

    fun evict(tree: TreeKemTree, evictorLeafIndex: Int, targetLeafIndex: Int, currentEpoch: GroupEpochState): GroupCommit {
        require(evictorLeafIndex != targetLeafIndex) { "Cannot evict self from group." }

        val targetNodeIndex = TreeKemTree.leafToNodeIndex(targetLeafIndex)
        tree.blankNode(targetNodeIndex)

        var curr = targetNodeIndex
        while (curr != tree.rootIndex) {
            val p = tree.parent(curr)
            tree.blankNode(p)
            curr = p
        }

        return update(tree, evictorLeafIndex, currentEpoch)
    }

    fun encryptGroupMessage(epochState: GroupEpochState, plaintext: ByteArray, messageCounter: Long): ByteArray {
        val msgKey = hkdfSha3_512(epochState.groupAppKey, ByteBuffer.allocate(8).putLong(messageCounter).array(), "MSG-KEY", 32)
        val iv = hkdfSha3_512(epochState.groupAppKey, ByteBuffer.allocate(8).putLong(messageCounter).array(), "MSG-IV", GCM_IV_LENGTH_BYTES)

        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(msgKey, "AES"), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))

        val aad = ByteBuffer.allocate(epochState.groupId.toByteArray(StandardCharsets.UTF_8).size + 16)
            .put(epochState.groupId.toByteArray(StandardCharsets.UTF_8))
            .putLong(epochState.epoch)
            .putLong(messageCounter)
            .array()
        cipher.updateAAD(aad)

        val ciphertext = cipher.doFinal(plaintext)
        require(ciphertext.size + 4 <= EXACT_FRAME_SIZE) { "Plaintext exceeds maximum 4KB frame capacity." }

        val frameBuffer = ByteBuffer.allocate(EXACT_FRAME_SIZE)
        frameBuffer.putInt(ciphertext.size)
        frameBuffer.put(ciphertext)

        val chaff = ByteArray(frameBuffer.remaining()).also { CSPRNG.nextBytes(it) }
        frameBuffer.put(chaff)

        SecureZeroizer.zeroize(msgKey)
        SecureZeroizer.zeroize(iv)
        SecureZeroizer.zeroize(chaff)

        return frameBuffer.array()
    }

    fun decryptGroupMessage(epochState: GroupEpochState, frame4KB: ByteArray, messageCounter: Long): ByteArray {
        require(frame4KB.size == EXACT_FRAME_SIZE) { "Frame violation: Frame must be exactly $EXACT_FRAME_SIZE bytes." }

        val frameBuffer = ByteBuffer.wrap(frame4KB)
        val ciphertextLen = frameBuffer.int
        require(ciphertextLen in 1..(EXACT_FRAME_SIZE - 4)) { "Corrupt ciphertext length header in group frame." }

        val ciphertext = ByteArray(ciphertextLen)
        frameBuffer.get(ciphertext)

        val msgKey = hkdfSha3_512(epochState.groupAppKey, ByteBuffer.allocate(8).putLong(messageCounter).array(), "MSG-KEY", 32)
        val iv = hkdfSha3_512(epochState.groupAppKey, ByteBuffer.allocate(8).putLong(messageCounter).array(), "MSG-IV", GCM_IV_LENGTH_BYTES)

        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(msgKey, "AES"), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))

        val aad = ByteBuffer.allocate(epochState.groupId.toByteArray(StandardCharsets.UTF_8).size + 16)
            .put(epochState.groupId.toByteArray(StandardCharsets.UTF_8))
            .putLong(epochState.epoch)
            .putLong(messageCounter)
            .array()
        cipher.updateAAD(aad)

        val plaintext = cipher.doFinal(ciphertext)

        SecureZeroizer.zeroize(msgKey)
        SecureZeroizer.zeroize(iv)
        return plaintext
    }

    private fun encapsulateToNode(targetNode: TreeKemNode, pathSecret: ByteArray): CopathEncapsulation {
        val ephDh = Curve25519Engine.generateX25519KeyPair(CSPRNG)
        val dhSecret = Curve25519Engine.computeSharedSecret(ephDh.privateKey, targetNode.dhPublicKey!!)
        val kemEnc = MlKemEngine.encapsulate(targetNode.kemPublicKey!!, CSPRNG)

        val hybridSecret = hkdfSha3_512(dhSecret, kemEnc.sharedSecret, "TREEKEM-HYBRID-NODE", 32)

        val iv = ByteArray(GCM_IV_LENGTH_BYTES).also { CSPRNG.nextBytes(it) }
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(hybridSecret, "AES"), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        cipher.updateAAD(ByteBuffer.allocate(4).putInt(targetNode.nodeIndex).array())
        val ciphertext = cipher.doFinal(pathSecret)

        val payload = ByteBuffer.allocate(GCM_IV_LENGTH_BYTES + ciphertext.size)
            .put(iv)
            .put(ciphertext)
            .array()

        SecureZeroizer.zeroize(dhSecret)
        SecureZeroizer.zeroize(kemEnc.sharedSecret)
        SecureZeroizer.zeroize(hybridSecret)

        return CopathEncapsulation(
            targetNodeIndex = targetNode.nodeIndex,
            ephemeralDhPublicKey = ephDh.publicKey,
            kemCiphertext = kemEnc.cipherText,
            encryptedPathSecret = payload
        )
    }

    private fun decapsulateFromNode(localNode: TreeKemNode, enc: CopathEncapsulation): ByteArray {
        val dhSecret = Curve25519Engine.computeSharedSecret(localNode.dhPrivateKey!!, enc.ephemeralDhPublicKey)
        val kemSecret = MlKemEngine.decapsulate(enc.kemCiphertext, localNode.kemPrivateKey!!)
        val hybridSecret = hkdfSha3_512(dhSecret, kemSecret, "TREEKEM-HYBRID-NODE", 32)

        val payloadBuffer = ByteBuffer.wrap(enc.encryptedPathSecret)
        val iv = ByteArray(GCM_IV_LENGTH_BYTES)
        payloadBuffer.get(iv)
        val ciphertext = ByteArray(payloadBuffer.remaining())
        payloadBuffer.get(ciphertext)

        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(hybridSecret, "AES"), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        cipher.updateAAD(ByteBuffer.allocate(4).putInt(localNode.nodeIndex).array())
        val pathSecret = cipher.doFinal(ciphertext)

        SecureZeroizer.zeroize(dhSecret)
        SecureZeroizer.zeroize(kemSecret)
        SecureZeroizer.zeroize(hybridSecret)

        return pathSecret
    }
}
