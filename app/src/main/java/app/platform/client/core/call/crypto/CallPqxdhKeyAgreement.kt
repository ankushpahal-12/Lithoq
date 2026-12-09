package app.platform.client.core.call.crypto

import app.platform.client.core.crypto.mnemonic.Bip39EnglishWordList
import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.crypto.pqc.MlKemEngine
import app.platform.client.core.security.antiforensic.SecureZeroizer
import kotlinx.serialization.Serializable
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Post-Quantum Hybrid Call Key Agreement (X25519 + ML-KEM-1024 + ML-DSA-44 + DTLS-SRTP Binding).
 *
 * Prevents relay/signaling DTLS substitution attacks by binding both peers' WebRTC
 * certificate fingerprints directly into the HKDF-SHA-512 salt before deriving:
 * - 256-bit SFrame / FrameCryptor media encryption key + ratchet salt
 * - 256-bit signaling envelope key (re-keyed on ratchets)
 * - 66-bit (6 BIP-39 words) Short Authentication String (SAS) for human voice verification
 */
object CallPqxdhKeyAgreement {

    private const val DOMAIN_PREFIX = "LITHOQ-CALL-PQXDH-v1"
    private const val MEDIA_RATCHET_INFO = "LITHOQ-CALL-MEDIA-RATCHET-v1"
    private const val SAS_WORD_COUNT = 6

    @Serializable
    data class PqxdhCallInit(
        val callId: String,
        val callerX25519PubB64: String,
        val callerMlKemPubB64: String,
        val callerDtlsFingerprint: String,
        val callerMlDsaPubB64: String,
        val signatureB64: String,
        val prekeyKemCiphertextB64: String? = null
    )

    @Serializable
    data class PqxdhCallResponse(
        val callId: String,
        val calleeX25519PubB64: String,
        val calleeMlKemCiphertextB64: String,
        val calleeDtlsFingerprint: String,
        val calleeMlDsaPubB64: String,
        val signatureB64: String
    )

    data class InitiatorPendingState(
        val callId: String,
        val x25519KeyPair: Curve25519Engine.KeyPair,
        val mlKemKeyPair: MlKemEngine.KeyPair,
        val localDtlsFingerprint: String,
        val prekeySharedSecret: ByteArray? = null
    ) {
        fun wipe() {
            SecureZeroizer.wipe(x25519KeyPair.privateKey)
            SecureZeroizer.wipe(mlKemKeyPair.privateKey)
            SecureZeroizer.wipe(prekeySharedSecret)
        }
    }

    data class DerivedCallSecrets(
        val mediaSFrameRootKey: ByteArray,
        val mediaRatchetSalt: ByteArray,
        val signalingKey: ByteArray,
        val sasWords: List<String>,
        val sasNumericCode: String
    ) {
        val sasDisplay: String get() = sasWords.joinToString(" • ")

        fun wipe() {
            SecureZeroizer.wipe(mediaSFrameRootKey)
            SecureZeroizer.wipe(mediaRatchetSalt)
            SecureZeroizer.wipe(signalingKey)
        }
    }

    fun beginInitiatorHandshake(
        callId: String,
        localDtlsFingerprint: String,
        callerMlDsaPrivateKey: ByteArray,
        callerMlDsaPublicKey: ByteArray,
        recipientPrekeyMlKemPublic: ByteArray? = null
    ): Pair<PqxdhCallInit, InitiatorPendingState> {
        require(callId.isNotBlank()) { "callId required for PQXDH init" }
        val normalizedFp = normalizeFingerprint(localDtlsFingerprint)
        require(normalizedFp.isNotBlank()) { "DTLS fingerprint required for PQXDH binding" }

        val ephX25519 = Curve25519Engine.generateX25519KeyPair()
        val ephMlKem = MlKemEngine.generateKeyPair()
        val prekeyEncap = recipientPrekeyMlKemPublic
            ?.takeIf { it.isNotEmpty() }
            ?.let { MlKemEngine.encapsulate(it) }

        val transcript = buildInitTranscript(
            callId = callId,
            x25519Pub = ephX25519.publicKey,
            mlKemPub = ephMlKem.publicKey,
            dtlsFingerprint = normalizedFp,
            prekeyCt = prekeyEncap?.cipherText
        )
        val signature = MlDsaEngine.sign(transcript, callerMlDsaPrivateKey, callerMlDsaPublicKey)

        val initMsg = PqxdhCallInit(
            callId = callId,
            callerX25519PubB64 = b64Encode(ephX25519.publicKey),
            callerMlKemPubB64 = b64Encode(ephMlKem.publicKey),
            callerDtlsFingerprint = normalizedFp,
            callerMlDsaPubB64 = b64Encode(callerMlDsaPublicKey),
            signatureB64 = b64Encode(signature),
            prekeyKemCiphertextB64 = prekeyEncap?.cipherText?.let { b64Encode(it) }
        )

        val state = InitiatorPendingState(
            callId = callId,
            x25519KeyPair = ephX25519,
            mlKemKeyPair = ephMlKem,
            localDtlsFingerprint = normalizedFp,
            prekeySharedSecret = prekeyEncap?.sharedSecret
        )
        return initMsg to state
    }

    fun respondToInitiatorHandshake(
        init: PqxdhCallInit,
        calleeDtlsFingerprint: String,
        calleeMlDsaPrivateKey: ByteArray,
        calleeMlDsaPublicKey: ByteArray,
        expectedCallerMlDsaPublicKey: ByteArray? = null,
        localPrekeyMlKemPrivateKey: ByteArray? = null
    ): Pair<PqxdhCallResponse, DerivedCallSecrets> {
        val callerX25519Pub = b64Decode(init.callerX25519PubB64)
        val callerMlKemPub = b64Decode(init.callerMlKemPubB64)
        val callerDsaPub = b64Decode(init.callerMlDsaPubB64)
        val signature = b64Decode(init.signatureB64)
        val prekeyCt = init.prekeyKemCiphertextB64?.let { b64Decode(it) }
        val callerFp = normalizeFingerprint(init.callerDtlsFingerprint)
        val calleeFp = normalizeFingerprint(calleeDtlsFingerprint)

        if (expectedCallerMlDsaPublicKey != null &&
            !MessageDigest.isEqual(expectedCallerMlDsaPublicKey, callerDsaPub)
        ) {
            throw SecurityException("Caller ML-DSA-44 identity key mismatch on PQXDH call init.")
        }

        val initTranscript = buildInitTranscript(
            callId = init.callId,
            x25519Pub = callerX25519Pub,
            mlKemPub = callerMlKemPub,
            dtlsFingerprint = callerFp,
            prekeyCt = prekeyCt
        )
        if (!MlDsaEngine.verify(initTranscript, signature, callerDsaPub)) {
            throw SecurityException("Caller ML-DSA-44 signature verification failed on PQXDH call init.")
        }

        val calleeX25519 = Curve25519Engine.generateX25519KeyPair()
        val x25519Ss = Curve25519Engine.computeSharedSecret(calleeX25519.privateKey, callerX25519Pub)
        val mlKemEncap = MlKemEngine.encapsulate(callerMlKemPub)
        val prekeySs = if (prekeyCt != null && localPrekeyMlKemPrivateKey != null) {
            MlKemEngine.decapsulate(prekeyCt, localPrekeyMlKemPrivateKey)
        } else {
            null
        }

        val responseTranscript = buildResponseTranscript(
            callId = init.callId,
            calleeX25519Pub = calleeX25519.publicKey,
            mlKemCiphertext = mlKemEncap.cipherText,
            calleeDtlsFingerprint = calleeFp,
            callerSignature = signature
        )
        val responseSig = MlDsaEngine.sign(responseTranscript, calleeMlDsaPrivateKey, calleeMlDsaPublicKey)

        val response = PqxdhCallResponse(
            callId = init.callId,
            calleeX25519PubB64 = b64Encode(calleeX25519.publicKey),
            calleeMlKemCiphertextB64 = b64Encode(mlKemEncap.cipherText),
            calleeDtlsFingerprint = calleeFp,
            calleeMlDsaPubB64 = b64Encode(calleeMlDsaPublicKey),
            signatureB64 = b64Encode(responseSig)
        )

        val secrets = try {
            deriveKeys(
                callId = init.callId,
                callerDtlsFingerprint = callerFp,
                calleeDtlsFingerprint = calleeFp,
                x25519SharedSecret = x25519Ss,
                mlKemSharedSecret = mlKemEncap.sharedSecret,
                prekeySharedSecret = prekeySs
            )
        } finally {
            SecureZeroizer.wipe(calleeX25519.privateKey)
            SecureZeroizer.wipe(x25519Ss)
            SecureZeroizer.wipe(mlKemEncap.sharedSecret)
            SecureZeroizer.wipe(prekeySs)
        }

        return response to secrets
    }

    fun finishInitiatorHandshake(
        pending: InitiatorPendingState,
        response: PqxdhCallResponse,
        initSignatureB64: String,
        expectedCalleeMlDsaPublicKey: ByteArray? = null
    ): DerivedCallSecrets {
        require(pending.callId == response.callId) { "Mismatched callId in PQXDH response." }
        val calleeX25519Pub = b64Decode(response.calleeX25519PubB64)
        val mlKemCiphertext = b64Decode(response.calleeMlKemCiphertextB64)
        val calleeDsaPub = b64Decode(response.calleeMlDsaPubB64)
        val responseSig = b64Decode(response.signatureB64)
        val initSig = b64Decode(initSignatureB64)
        val calleeFp = normalizeFingerprint(response.calleeDtlsFingerprint)

        if (expectedCalleeMlDsaPublicKey != null &&
            !MessageDigest.isEqual(expectedCalleeMlDsaPublicKey, calleeDsaPub)
        ) {
            throw SecurityException("Callee ML-DSA-44 identity key mismatch on PQXDH response.")
        }

        val respTranscript = buildResponseTranscript(
            callId = response.callId,
            calleeX25519Pub = calleeX25519Pub,
            mlKemCiphertext = mlKemCiphertext,
            calleeDtlsFingerprint = calleeFp,
            callerSignature = initSig
        )
        if (!MlDsaEngine.verify(respTranscript, responseSig, calleeDsaPub)) {
            throw SecurityException("Callee ML-DSA-44 signature verification failed on PQXDH response.")
        }

        val x25519Ss = Curve25519Engine.computeSharedSecret(pending.x25519KeyPair.privateKey, calleeX25519Pub)
        val mlKemSs = MlKemEngine.decapsulate(mlKemCiphertext, pending.mlKemKeyPair.privateKey)

        return try {
            deriveKeys(
                callId = pending.callId,
                callerDtlsFingerprint = pending.localDtlsFingerprint,
                calleeDtlsFingerprint = calleeFp,
                x25519SharedSecret = x25519Ss,
                mlKemSharedSecret = mlKemSs,
                prekeySharedSecret = pending.prekeySharedSecret
            )
        } finally {
            SecureZeroizer.wipe(x25519Ss)
            SecureZeroizer.wipe(mlKemSs)
            pending.wipe()
        }
    }

    /**
     * Derives rotated media root key when peer advances SFrame epoch via KEY_RATCHET.
     */
    fun ratchetMediaKey(currentKey: ByteArray, epochIndex: Int, callId: String): ByteArray {
        require(currentKey.size == 32) { "Media key must be 32 bytes" }
        val salt = MessageDigest.getInstance("SHA-512")
            .digest("$MEDIA_RATCHET_INFO|$callId".toByteArray(StandardCharsets.UTF_8))
        val info = ByteBuffer.allocate(MEDIA_RATCHET_INFO.length + 4)
            .put(MEDIA_RATCHET_INFO.toByteArray(StandardCharsets.US_ASCII))
            .putInt(epochIndex)
            .array()
        val prk = hkdfExtract(salt, currentKey)
        return try {
            hkdfExpand(prk, info, 32)
        } finally {
            SecureZeroizer.wipe(prk)
        }
    }

    private fun deriveKeys(
        callId: String,
        callerDtlsFingerprint: String,
        calleeDtlsFingerprint: String,
        x25519SharedSecret: ByteArray,
        mlKemSharedSecret: ByteArray,
        prekeySharedSecret: ByteArray?
    ): DerivedCallSecrets {
        val sortedFps = listOf(callerDtlsFingerprint, calleeDtlsFingerprint).sorted()
        val saltMaterial = "$DOMAIN_PREFIX|$callId|${sortedFps[0]}|${sortedFps[1]}"
            .toByteArray(StandardCharsets.UTF_8)
        val salt = MessageDigest.getInstance("SHA-512").digest(saltMaterial)

        val ikmLength = x25519SharedSecret.size + mlKemSharedSecret.size + (prekeySharedSecret?.size ?: 0)
        val ikm = ByteArray(ikmLength)
        var offset = 0
        System.arraycopy(x25519SharedSecret, 0, ikm, offset, x25519SharedSecret.size)
        offset += x25519SharedSecret.size
        System.arraycopy(mlKemSharedSecret, 0, ikm, offset, mlKemSharedSecret.size)
        offset += mlKemSharedSecret.size
        if (prekeySharedSecret != null) {
            System.arraycopy(prekeySharedSecret, 0, ikm, offset, prekeySharedSecret.size)
        }

        val prk = hkdfExtract(salt, ikm)
        SecureZeroizer.wipe(ikm)
        return try {
            val mediaKey = hkdfExpand(prk, "SFRAME-MEDIA-ROOT-V1".toByteArray(StandardCharsets.US_ASCII), 32)
            val ratchetSalt = hkdfExpand(prk, "SFRAME-RATCHET-SALT-V1".toByteArray(StandardCharsets.US_ASCII), 32)
            val signalingKey = hkdfExpand(prk, "SIGNALING-ENVELOPE-KEY-V1".toByteArray(StandardCharsets.US_ASCII), 32)
            val sasBytes = hkdfExpand(prk, "VOICE-SAS-BIP39-V1".toByteArray(StandardCharsets.US_ASCII), 16)
            val words = deriveSasWords(sasBytes)
            val numeric = deriveSasNumeric(sasBytes)
            SecureZeroizer.wipe(sasBytes)
            DerivedCallSecrets(
                mediaSFrameRootKey = mediaKey,
                mediaRatchetSalt = ratchetSalt,
                signalingKey = signalingKey,
                sasWords = words,
                sasNumericCode = numeric
            )
        } finally {
            SecureZeroizer.wipe(prk)
        }
    }

    private fun deriveSasWords(entropy: ByteArray): List<String> {
        val words = Bip39EnglishWordList.WORDS
        val count = words.size // 2048
        return (0 until SAS_WORD_COUNT).map { idx ->
            val raw = ((entropy[idx * 2].toInt() and 0xFF) shl 8) or (entropy[idx * 2 + 1].toInt() and 0xFF)
            words[(raw and 0x7FF) % count]
        }
    }

    private fun deriveSasNumeric(entropy: ByteArray): String {
        val v = ByteBuffer.wrap(entropy, 12, 4).int and 0x7FFF_FFFF
        return String.format("%06d", v % 1_000_000)
    }

    private fun buildInitTranscript(
        callId: String,
        x25519Pub: ByteArray,
        mlKemPub: ByteArray,
        dtlsFingerprint: String,
        prekeyCt: ByteArray?
    ): ByteArray {
        val sha = MessageDigest.getInstance("SHA-512")
        sha.update("$DOMAIN_PREFIX|INIT|".toByteArray(StandardCharsets.US_ASCII))
        sha.update(callId.toByteArray(StandardCharsets.UTF_8))
        sha.update(x25519Pub)
        sha.update(mlKemPub)
        sha.update(dtlsFingerprint.toByteArray(StandardCharsets.UTF_8))
        if (prekeyCt != null) sha.update(prekeyCt)
        return sha.digest()
    }

    private fun buildResponseTranscript(
        callId: String,
        calleeX25519Pub: ByteArray,
        mlKemCiphertext: ByteArray,
        calleeDtlsFingerprint: String,
        callerSignature: ByteArray
    ): ByteArray {
        val sha = MessageDigest.getInstance("SHA-512")
        sha.update("$DOMAIN_PREFIX|RESP|".toByteArray(StandardCharsets.US_ASCII))
        sha.update(callId.toByteArray(StandardCharsets.UTF_8))
        sha.update(calleeX25519Pub)
        sha.update(mlKemCiphertext)
        sha.update(calleeDtlsFingerprint.toByteArray(StandardCharsets.UTF_8))
        sha.update(callerSignature)
        return sha.digest()
    }

    private fun normalizeFingerprint(fp: String): String =
        fp.trim().lowercase().replace(" ", "")

    private fun hkdfExtract(salt: ByteArray, ikm: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA512")
        mac.init(SecretKeySpec(salt, "HmacSHA512"))
        return mac.doFinal(ikm)
    }

    private fun hkdfExpand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA512")
        val out = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter: Byte = 1
        while (offset < length) {
            mac.init(SecretKeySpec(prk, "HmacSHA512"))
            mac.update(t)
            mac.update(info)
            mac.update(counter)
            t = mac.doFinal()
            val copy = minOf(t.size, length - offset)
            System.arraycopy(t, 0, out, offset, copy)
            offset += copy
            counter++
        }
        SecureZeroizer.wipe(t)
        return out
    }

    private fun b64Encode(bytes: ByteArray): String =
        java.util.Base64.getEncoder().encodeToString(bytes)

    private fun b64Decode(b64: String): ByteArray =
        java.util.Base64.getDecoder().decode(b64.trim())
}
