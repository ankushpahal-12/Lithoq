package app.platform.shared.crypto

import app.platform.shared.crypto.ffi.LITHOQ_OK
import app.platform.shared.crypto.ffi.lithoq_derive_sync_key
import app.platform.shared.crypto.ffi.lithoq_hkdf_sha3_512
import app.platform.shared.crypto.ffi.lithoq_open_sync_envelope
import app.platform.shared.crypto.ffi.lithoq_pack_frame_4096
import app.platform.shared.crypto.ffi.lithoq_seal_sync_envelope
import app.platform.shared.crypto.ffi.lithoq_sframe_sender_subkey
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.posix.size_tVar

@OptIn(ExperimentalForeignApi::class)
actual object SharedCryptoPlatform {
    actual fun engineName(): String = "apple-rust-ffi"

    actual fun hkdfSha3512(
        ikm: ByteArray,
        salt: ByteArray?,
        info: ByteArray,
        outputLength: Int
    ): ByteArray {
        require(outputLength in 1..16_320) { "HKDF output length must be 1..16320 bytes" }
        val out = ByteArray(outputLength)
        val rc = ikm.usePinned { ikmPin ->
            info.usePinned { infoPin ->
                out.usePinned { outPin ->
                    val ikmPtr = if (ikm.isEmpty()) null else ikmPin.addressOf(0).reinterpret<UByteVar>()
                    val infoPtr = if (info.isEmpty()) null else infoPin.addressOf(0).reinterpret<UByteVar>()
                    val outPtr = outPin.addressOf(0).reinterpret<UByteVar>()
                    if (salt == null || salt.isEmpty()) {
                        lithoq_hkdf_sha3_512(
                            ikmPtr, ikm.size.toULong(),
                            null, 0u,
                            infoPtr, info.size.toULong(),
                            outPtr, outputLength.toULong()
                        )
                    } else {
                        salt.usePinned { saltPin ->
                            lithoq_hkdf_sha3_512(
                                ikmPtr, ikm.size.toULong(),
                                saltPin.addressOf(0).reinterpret<UByteVar>(), salt.size.toULong(),
                                infoPtr, info.size.toULong(),
                                outPtr, outputLength.toULong()
                            )
                        }
                    }
                }
            }
        }
        check(rc == LITHOQ_OK) { "lithoq_hkdf_sha3_512 failed: $rc" }
        return out
    }

    actual fun packFrame4096(
        frameType: Byte,
        sequenceNumber: Long,
        timestampMillis: Long,
        blindedMailboxId32: ByteArray,
        payload: ByteArray
    ): ByteArray {
        require(blindedMailboxId32.size == 32) { "mailboxId must be 32 bytes" }
        val out = ByteArray(4096)
        val rc = blindedMailboxId32.usePinned { mbPin ->
            payload.usePinned { payloadPin ->
                out.usePinned { outPin ->
                    lithoq_pack_frame_4096(
                        frameType.toUByte(),
                        sequenceNumber,
                        timestampMillis,
                        mbPin.addressOf(0).reinterpret<UByteVar>(),
                        if (payload.isEmpty()) null else payloadPin.addressOf(0).reinterpret<UByteVar>(),
                        payload.size.toULong(),
                        outPin.addressOf(0).reinterpret<UByteVar>()
                    )
                }
            }
        }
        check(rc == LITHOQ_OK) { "lithoq_pack_frame_4096 failed: $rc" }
        return out
    }

    actual fun deriveSFrameSenderSubkey(
        callId: String,
        epochNumber: Long,
        participantTag: String,
        mediaRootKey32: ByteArray
    ): ByteArray {
        require(mediaRootKey32.size == 32) { "mediaRootKey must be 32 bytes" }
        val out = ByteArray(32)
        val rc = mediaRootKey32.usePinned { rootPin ->
            out.usePinned { outPin ->
                lithoq_sframe_sender_subkey(
                    callId,
                    epochNumber,
                    participantTag,
                    rootPin.addressOf(0).reinterpret<UByteVar>(),
                    outPin.addressOf(0).reinterpret<UByteVar>()
                )
            }
        }
        check(rc == LITHOQ_OK) { "lithoq_sframe_sender_subkey failed: $rc" }
        return out
    }

    actual fun deriveSyncKey(accountSyncSeed32: ByteArray, accountId: String): ByteArray {
        require(accountSyncSeed32.size == 32) { "sync seed must be 32 bytes" }
        val out = ByteArray(32)
        val rc = accountSyncSeed32.usePinned { seedPin ->
            out.usePinned { outPin ->
                lithoq_derive_sync_key(
                    seedPin.addressOf(0).reinterpret<UByteVar>(),
                    accountId,
                    outPin.addressOf(0).reinterpret<UByteVar>()
                )
            }
        }
        check(rc == LITHOQ_OK) { "lithoq_derive_sync_key failed: $rc" }
        return out
    }

    actual fun sealSyncEnvelope(
        syncKey32: ByteArray,
        accountId: String,
        senderDeviceId: String,
        envelopeType: String,
        syncEpoch: Long,
        plaintext: ByteArray
    ): ByteArray = memScoped {
        require(syncKey32.size == 32) { "sync key must be 32 bytes" }
        val out = ByteArray(plaintext.size + 64)
        val outLen = alloc<size_tVar>()
        outLen.value = out.size.toULong()
        val rc = syncKey32.usePinned { keyPin ->
            plaintext.usePinned { ptPin ->
                out.usePinned { outPin ->
                    lithoq_seal_sync_envelope(
                        keyPin.addressOf(0).reinterpret<UByteVar>(),
                        accountId,
                        senderDeviceId,
                        envelopeType,
                        syncEpoch,
                        if (plaintext.isEmpty()) null else ptPin.addressOf(0).reinterpret<UByteVar>(),
                        plaintext.size.toULong(),
                        outPin.addressOf(0).reinterpret<UByteVar>(),
                        outLen.ptr
                    )
                }
            }
        }
        check(rc == LITHOQ_OK) { "lithoq_seal_sync_envelope failed: $rc" }
        out.copyOf(outLen.value.toInt())
    }

    actual fun openSyncEnvelope(
        syncKey32: ByteArray,
        accountId: String,
        senderDeviceId: String,
        envelopeType: String,
        syncEpoch: Long,
        wire: ByteArray
    ): ByteArray = memScoped {
        require(syncKey32.size == 32) { "sync key must be 32 bytes" }
        require(wire.size > 33) { "truncated sync envelope" }
        val out = ByteArray(wire.size)
        val outLen = alloc<size_tVar>()
        outLen.value = out.size.toULong()
        val rc = syncKey32.usePinned { keyPin ->
            wire.usePinned { wirePin ->
                out.usePinned { outPin ->
                    lithoq_open_sync_envelope(
                        keyPin.addressOf(0).reinterpret<UByteVar>(),
                        accountId,
                        senderDeviceId,
                        envelopeType,
                        syncEpoch,
                        wirePin.addressOf(0).reinterpret<UByteVar>(),
                        wire.size.toULong(),
                        outPin.addressOf(0).reinterpret<UByteVar>(),
                        outLen.ptr
                    )
                }
            }
        }
        check(rc == LITHOQ_OK) { "lithoq_open_sync_envelope failed: $rc" }
        out.copyOf(outLen.value.toInt())
    }
}
