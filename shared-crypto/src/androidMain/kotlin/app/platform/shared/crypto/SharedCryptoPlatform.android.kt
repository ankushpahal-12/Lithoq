package app.platform.shared.crypto

actual object SharedCryptoPlatform {
    actual fun engineName(): String = "android-jca-bc-parity"

    actual fun hkdfSha3512(ikm: ByteArray, salt: ByteArray?, info: ByteArray, outputLength: Int): ByteArray =
        JvmCryptoParity.hkdfSha3512(ikm, salt, info, outputLength)

    actual fun packFrame4096(
        frameType: Byte,
        sequenceNumber: Long,
        timestampMillis: Long,
        blindedMailboxId32: ByteArray,
        payload: ByteArray
    ): ByteArray = JvmCryptoParity.packFrame4096(frameType, sequenceNumber, timestampMillis, blindedMailboxId32, payload)

    actual fun deriveSFrameSenderSubkey(
        callId: String,
        epochNumber: Long,
        participantTag: String,
        mediaRootKey32: ByteArray
    ): ByteArray = JvmCryptoParity.deriveSFrameSenderSubkey(callId, epochNumber, participantTag, mediaRootKey32)

    actual fun deriveSyncKey(accountSyncSeed32: ByteArray, accountId: String): ByteArray =
        JvmCryptoParity.deriveSyncKey(accountSyncSeed32, accountId)

    actual fun sealSyncEnvelope(
        syncKey32: ByteArray,
        accountId: String,
        senderDeviceId: String,
        envelopeType: String,
        syncEpoch: Long,
        plaintext: ByteArray
    ): ByteArray = JvmCryptoParity.sealSyncEnvelope(syncKey32, accountId, senderDeviceId, envelopeType, syncEpoch, plaintext)

    actual fun openSyncEnvelope(
        syncKey32: ByteArray,
        accountId: String,
        senderDeviceId: String,
        envelopeType: String,
        syncEpoch: Long,
        wire: ByteArray
    ): ByteArray = JvmCryptoParity.openSyncEnvelope(syncKey32, accountId, senderDeviceId, envelopeType, syncEpoch, wire)
}
