package app.platform.client.core.crypto.shared

/**
 * JNI bridge into native Rust `liblithoq_crypto_ffi.so` (`crypto-core/lithoq-crypto-ffi`).
 *
 * Returns [isAvailable] = false cleanly when native `.so` binaries have not yet been compiled
 * via `cargo ndk`, allowing [SharedCryptoCore] to seamlessly execute byte-for-byte identical
 * BouncyCastle/JCA fallbacks.
 */
object RustCryptoCoreNativeBridge {

    @Volatile
    private var loaded: Boolean = false

    @Volatile
    private var attempted: Boolean = false

    fun isAvailable(): Boolean {
        if (attempted) return loaded
        synchronized(this) {
            if (!attempted) {
                loaded = try {
                    System.loadLibrary("lithoq_crypto_ffi")
                    true
                } catch (_: UnsatisfiedLinkError) {
                    false
                } catch (_: SecurityException) {
                    false
                }
                attempted = true
            }
        }
        return loaded
    }

    @JvmStatic
    external fun nativeHkdfSha3512(
        ikm: ByteArray,
        salt: ByteArray?,
        info: ByteArray,
        outLen: Int
    ): ByteArray

    @JvmStatic
    external fun nativePackFrame4096(
        frameType: Byte,
        sequenceNumber: Long,
        timestampMillis: Long,
        mailboxId: ByteArray,
        payload: ByteArray
    ): ByteArray

    @JvmStatic
    external fun nativeSFrameSenderSubkey(
        callId: String,
        epochNumber: Long,
        participantTag: String,
        mediaRootKey: ByteArray
    ): ByteArray

    @JvmStatic
    external fun nativeDeriveSyncKey(
        syncSeed: ByteArray,
        accountId: String
    ): ByteArray

    @JvmStatic
    external fun nativeSealSyncEnvelope(
        syncKey: ByteArray,
        accountId: String,
        senderDeviceId: String,
        envelopeType: String,
        syncEpoch: Long,
        plaintext: ByteArray
    ): ByteArray

    @JvmStatic
    external fun nativeOpenSyncEnvelope(
        syncKey: ByteArray,
        accountId: String,
        senderDeviceId: String,
        envelopeType: String,
        syncEpoch: Long,
        wire: ByteArray
    ): ByteArray
}
