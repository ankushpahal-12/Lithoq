package app.platform.shared.crypto

/**
 * Multiplatform cryptographic primitives backed by native Rust (`lithoq-crypto-ffi`)
 * where compiled, with pure JCA/BouncyCastle parity fallbacks on JVM/Android.
 */
expect object SharedCryptoPlatform {
    fun engineName(): String

    fun hkdfSha3512(
        ikm: ByteArray,
        salt: ByteArray?,
        info: ByteArray,
        outputLength: Int
    ): ByteArray

    fun packFrame4096(
        frameType: Byte,
        sequenceNumber: Long,
        timestampMillis: Long,
        blindedMailboxId32: ByteArray,
        payload: ByteArray
    ): ByteArray

    fun deriveSFrameSenderSubkey(
        callId: String,
        epochNumber: Long,
        participantTag: String,
        mediaRootKey32: ByteArray
    ): ByteArray

    fun deriveSyncKey(accountSyncSeed32: ByteArray, accountId: String): ByteArray

    fun sealSyncEnvelope(
        syncKey32: ByteArray,
        accountId: String,
        senderDeviceId: String,
        envelopeType: String,
        syncEpoch: Long,
        plaintext: ByteArray
    ): ByteArray

    fun openSyncEnvelope(
        syncKey32: ByteArray,
        accountId: String,
        senderDeviceId: String,
        envelopeType: String,
        syncEpoch: Long,
        wire: ByteArray
    ): ByteArray
}
