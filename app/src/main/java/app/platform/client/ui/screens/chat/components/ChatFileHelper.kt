package app.platform.client.ui.screens.chat.components

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.core.content.FileProvider
import app.platform.client.core.audio.ByteArrayMediaDataSource
import app.platform.client.core.audio.WaveformCodec
import app.platform.client.core.database.polls.PollWireCodec
import app.platform.client.core.network.api.FileTransferException
import app.platform.client.core.network.api.FileTransferFailureReason
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.security.privacy.MediaDisplayNames
import app.platform.client.core.security.privacy.SenderFileAliasStore
import app.platform.client.core.security.privacy.SovereignFileSanitizer
import app.platform.client.core.security.storage.FailClosedEncryptedPrefs
import app.platform.client.core.security.storage.SovereignMediaCache
import app.platform.client.core.text.LithoqRichTextCodec
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/**
 * File helpers for viewing decrypted attachments, querying URI stream bounds,
 * delegating zero-metadata canonical naming & pure-Kotlin container scrubbing,
 * stripping EXIF/GPS/camera metadata from images and identifying tags from audio/video/docs,
 * and generating tiny blurred preview thumbnails confined strictly inside the E2EE chat pointer.
 */
object ChatFileHelper {

    data class SanitizedImageResult(
        val cleanBytes: ByteArray,
        val outputMimeType: String,
        val blurredThumbB64Url: String
    )

    data class SanitizedAudioResult(
        val cleanBytes: ByteArray,
        val outputMimeType: String,
        val durationMs: Long,
        val waveformB64Url: String
    )

    sealed class SanitizedUploadPayload : java.io.Closeable {
        abstract val totalPlainBytes: Long
        abstract val outputMimeType: String
        abstract val blurredThumbB64Url: String
        abstract val durationMs: Long
        abstract fun openInputStream(): InputStream

        class MemoryBytes(
            private val bytes: ByteArray,
            override val outputMimeType: String,
            override val blurredThumbB64Url: String = "",
            override val durationMs: Long = 0L,
            private val shouldWipeOnClose: Boolean = true
        ) : SanitizedUploadPayload() {
            override val totalPlainBytes: Long get() = bytes.size.toLong()
            override fun openInputStream(): InputStream = ByteArrayInputStream(bytes)
            override fun close() {
                if (shouldWipeOnClose) {
                    SecureZeroizer.wipe(bytes)
                }
            }
        }

        class ScratchFile(
            val file: File,
            override val outputMimeType: String,
            override val blurredThumbB64Url: String = "",
            override val durationMs: Long = 0L
        ) : SanitizedUploadPayload() {
            override val totalPlainBytes: Long get() = file.length()
            override fun openInputStream(): InputStream = FileInputStream(file)
            override fun close() {
                wipeAndDeleteFile(file)
            }
        }
    }

    private val RASTER_IMAGE_MIMES = setOf(
        "image/jpeg", "image/jpg", "image/png", "image/webp", "image/heic", "image/heif"
    )

    const val AVATAR_MAX_DIMENSION = 512
    const val AVATAR_PRIVACY_SHIELD_DIMENSION = 320
    const val AVATAR_MAX_PLAIN_BYTES = 262_144 // 256 KB
    private const val AVATAR_CACHE_DIR = "avatar_cache"
    private const val ENCRYPTED_MEDIA_CACHE_DIR = "sovereign_media"
    private const val TRANSIENT_EXPORT_DIR = "decrypted_export"
    private const val AVATAR_CACHE_PREFS = "lithoq_avatar_cache_key_prefs"
    private const val AVATAR_CACHE_KEY_B64 = "avatar_cache_aes256_b64"
    private val AVATAR_CACHE_MAGIC = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte(), 0x01)
    private const val AVATAR_CACHE_IV_BYTES = 12
    private const val AVATAR_CACHE_TAG_BYTES = 16
    private const val AVATAR_CACHE_OVERHEAD_BYTES = 5 + AVATAR_CACHE_IV_BYTES + AVATAR_CACHE_TAG_BYTES
    private val avatarCacheKeyLock = Any()
    private val avatarCacheRng = SecureRandom()

    fun isRasterImageMime(mimeType: String): Boolean {
        return RASTER_IMAGE_MIMES.contains(mimeType.trim().lowercase().substringBefore(';').trim())
    }

    fun isAudioMime(mimeType: String): Boolean {
        return mimeType.trim().lowercase().startsWith("audio/")
    }

    fun extensionForMimeType(mimeType: String, originalFileName: String = ""): String {
        return SovereignFileSanitizer.extensionForMimeType(mimeType, originalFileName)
    }

    fun buildAnonymousFileName(
        blobId: String,
        mimeType: String,
        timestampMs: Long = System.currentTimeMillis(),
        originalFileName: String = ""
    ): String {
        return SovereignFileSanitizer.buildAnonymousFileName(blobId, mimeType, timestampMs, originalFileName)
    }

    fun resolveDisplayNames(
        context: Context,
        rawText: String,
        isFromMe: Boolean
    ): MediaDisplayNames {
        return SenderFileAliasStore.resolveDisplayNames(context, rawText, isFromMe)
    }

    fun formatMediaSnippet(
        context: Context,
        rawText: String,
        isFromMe: Boolean
    ): String {
        if (app.platform.client.core.network.api.SovereignChunkCrypto.isBurnedViewOnceText(rawText)) {
            return "Opened view-once media"
        }
        if (app.platform.client.core.network.api.SovereignChunkCrypto.isViewOnceSealed(rawText)) {
            val display = resolveDisplayNames(context, rawText, isFromMe)
            return display.primaryName
        }
        if (PollWireCodec.isPollMessage(rawText)) return PollWireCodec.plainSummary(rawText)
        if (!rawText.startsWith("[MEDIA:")) return LithoqRichTextCodec.plainText(rawText)
        if (rawText.startsWith("[MEDIA:audio/", ignoreCase = true)) return "🎤 Voice note"
        val display = resolveDisplayNames(context, rawText, isFromMe)
        return "📎 ${display.primaryName}"
    }

    /**
     * Strips identifying metadata from user-selected audio containers before E2EE upload:
     * - MP3: removes ID3v2 header tags and trailing ID3v1 "TAG" metadata.
     * - M4A/MP4/AAC: removes `udta`, `meta`, `free`, `skip`, `uuid`, zeroizes `mvhd`/`tkhd`/`mdhd`
     *   creation & modification timestamps, and shifts `stco`/`co64` chunk offsets cleanly.
     * - Extracts duration and quantized waveform in-memory (no temp files on disk).
     */
    fun sanitizeAudioAndExtractMetadata(
        rawBytes: ByteArray,
        mimeType: String
    ): SanitizedAudioResult {
        if (rawBytes.isEmpty()) {
            return SanitizedAudioResult(rawBytes, mimeType, 0L, "")
        }
        val normMime = mimeType.trim().lowercase().substringBefore(';').trim()
        val cleanBytes = SovereignFileSanitizer.sanitizeContainerBytes(rawBytes, normMime)
        val durationMs = extractAudioDurationMs(cleanBytes)
        val waveform = extractQuantizedWaveform(cleanBytes)
        val outMime = if (normMime.isBlank()) "audio/mp4" else normMime
        return SanitizedAudioResult(cleanBytes, outMime, durationMs, waveform)
    }

    private fun extractAudioDurationMs(audioBytes: ByteArray): Long {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(ByteArrayMediaDataSource(audioBytes))
            val durStr = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            durStr?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }
    }

    private fun extractQuantizedWaveform(audioBytes: ByteArray): String {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(ByteArrayMediaDataSource(audioBytes))
            if (extractor.trackCount <= 0) return WaveformCodec.encodeBars(emptyList())
            extractor.selectTrack(0)
            val samples = ArrayList<Float>(128)
            val buf = ByteBuffer.allocate(8192)
            while (samples.size < 256) {
                val n = extractor.readSampleData(buf, 0)
                if (n <= 0) break
                var acc = 0L
                val lim = minOf(n, 512)
                for (i in 0 until lim) {
                    acc += abs(buf.get(i).toInt())
                }
                val norm = (acc.toFloat() / (lim.coerceAtLeast(1) * 90f)).coerceIn(0.08f, 1f)
                samples.add(norm)
                buf.clear()
                extractor.advance()
            }
            WaveformCodec.encodeBars(samples)
        } catch (_: Throwable) {
            WaveformCodec.encodeBars(emptyList())
        } finally {
            try { extractor.release() } catch (_: Exception) {}
        }
    }

    /**
     * Re-encodes raster images from decoded pixels only, wiping 100% of EXIF, GPS coordinates,
     * camera make/model/lens, serial numbers, timestamps, XMP/IPTC/ICC profiles, and embedded
     * EXIF thumbnails before chunk encryption. Preserves upright orientation without keeping tags.
     */
    fun sanitizeImageAndBuildPreview(
        rawBytes: ByteArray,
        mimeType: String,
        maxDimension: Int = 2048
    ): SanitizedImageResult {
        if (!isRasterImageMime(mimeType) || rawBytes.isEmpty()) {
            return SanitizedImageResult(rawBytes, mimeType, "")
        }
        val orientation = try {
            ExifInterface(ByteArrayInputStream(rawBytes)).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val decoded = try {
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
        } catch (_: Throwable) {
            null
        } ?: return SanitizedImageResult(rawBytes, mimeType, "")

        return reencodeSanitizedBitmap(decoded, orientation, mimeType, maxDimension)
            ?: SanitizedImageResult(rawBytes, mimeType, "")
    }

    /**
     * Immediate on-pick circular avatar scrubber:
     * 1. Validates bounds (`inJustDecodeBounds`) without copying raw bytes to disk.
     * 2. Reads ONLY `ExifInterface.TAG_ORIENTATION` (stripping GPS, camera, thumbnails, ICC, XMP).
     * 3. Center-crops 1:1 square, scales to `<= 512x512` (or `<= 320x320` softened when
     *    `privacyShieldMode` is true), and adaptively re-encodes fresh pixels guaranteed `<= 256 KB`.
     */
    fun sanitizeAvatarFromUri(
        context: Context,
        uri: Uri,
        mimeType: String,
        maxDimension: Int = AVATAR_MAX_DIMENSION,
        privacyShieldMode: Boolean = false
    ): SanitizedImageResult? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
        } catch (_: Throwable) {
            return null
        }

        val resolvedMime = mimeType.trim().lowercase().substringBefore(';').trim()
            .ifBlank { boundsOpts.outMimeType?.trim()?.lowercase().orEmpty() }
        if (!isRasterImageMime(resolvedMime) && !isRasterImageMime(boundsOpts.outMimeType.orEmpty())) {
            return null
        }

        val rawW = boundsOpts.outWidth
        val rawH = boundsOpts.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        val orientation = try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        val targetMax = if (privacyShieldMode) {
            AVATAR_PRIVACY_SHIELD_DIMENSION
        } else {
            maxDimension.coerceIn(128, AVATAR_MAX_DIMENSION)
        }

        var sampleSize = 1
        while ((rawW / sampleSize) > targetMax * 2 || (rawH / sampleSize) > targetMax * 2) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            }
        } catch (_: Throwable) {
            null
        } ?: return null

        var oriented: Bitmap? = null
        return try {
            val matrix = buildExifAndScaleMatrix(orientation, decoded.width, decoded.height, 0)
            oriented = if (!matrix.isIdentity) {
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            } else {
                decoded
            }
            sanitizeOrientedAvatarBitmap(
                source = oriented,
                preferredMime = resolvedMime,
                maxDimension = maxDimension,
                privacyShieldMode = privacyShieldMode
            )
        } catch (_: Throwable) {
            null
        } finally {
            if (oriented != null && oriented !== decoded) oriented.recycle()
            decoded.recycle()
        }
    }

    /**
     * Immediately sanitizes an in-memory camera Bitmap (zero EXIF/GPS, square 1:1 crop, <= 512x512 or 320px shielded,
     * adaptive re-encode <= 256 KB). Does not recycle the caller's input bitmap.
     */
    fun sanitizeAvatarFromBitmap(
        bitmap: Bitmap,
        mimeType: String = "image/jpeg",
        maxDimension: Int = AVATAR_MAX_DIMENSION,
        privacyShieldMode: Boolean = false
    ): SanitizedImageResult? {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
        return try {
            sanitizeOrientedAvatarBitmap(
                source = bitmap,
                preferredMime = mimeType,
                maxDimension = maxDimension,
                privacyShieldMode = privacyShieldMode
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun sanitizeOrientedAvatarBitmap(
        source: Bitmap,
        preferredMime: String,
        maxDimension: Int,
        privacyShieldMode: Boolean
    ): SanitizedImageResult? {
        val targetMax = if (privacyShieldMode) {
            AVATAR_PRIVACY_SHIELD_DIMENSION
        } else {
            maxDimension.coerceIn(128, AVATAR_MAX_DIMENSION)
        }
        var squared: Bitmap? = null
        var scaled: Bitmap? = null
        var shielded: Bitmap? = null
        return try {
            val side = minOf(source.width, source.height)
            if (side <= 0) return null
            val left = (source.width - side) / 2
            val top = (source.height - side) / 2
            squared = if (left == 0 && top == 0 && source.width == side && source.height == side) {
                source
            } else {
                Bitmap.createBitmap(source, left, top, side, side)
            }

            val finalDim = minOf(side, targetMax)
            scaled = if (squared.width != finalDim || squared.height != finalDim) {
                Bitmap.createScaledBitmap(squared, finalDim, finalDim, true)
            } else {
                squared
            }

            val finalBitmap = if (privacyShieldMode && finalDim >= 160) {
                val half = (finalDim / 2).coerceAtLeast(96)
                val soft = Bitmap.createScaledBitmap(scaled, half, half, true)
                try {
                    Bitmap.createScaledBitmap(soft, finalDim, finalDim, true).also { shielded = it }
                } finally {
                    soft.recycle()
                }
            } else {
                scaled
            }

            val out = ByteArrayOutputStream(128 * 1024)
            var outMime = "image/jpeg"
            var encodedBytes: ByteArray? = null

            if (preferredMime.equals("image/png", ignoreCase = true)) {
                out.reset()
                if (finalBitmap.compress(Bitmap.CompressFormat.PNG, 100, out) &&
                    out.size() <= AVATAR_MAX_PLAIN_BYTES
                ) {
                    encodedBytes = out.toByteArray()
                    outMime = "image/png"
                }
            }

            if (encodedBytes == null) {
                outMime = "image/jpeg"
                for (q in intArrayOf(88, 80, 72, 64, 55, 45)) {
                    out.reset()
                    if (finalBitmap.compress(Bitmap.CompressFormat.JPEG, q, out) &&
                        out.size() <= AVATAR_MAX_PLAIN_BYTES
                    ) {
                        encodedBytes = out.toByteArray()
                        break
                    }
                }
                if (encodedBytes == null && finalDim > 256) {
                    val fallbackBmp = Bitmap.createScaledBitmap(finalBitmap, 256, 256, true)
                    try {
                        out.reset()
                        if (fallbackBmp.compress(Bitmap.CompressFormat.JPEG, 78, out) &&
                            out.size() <= AVATAR_MAX_PLAIN_BYTES
                        ) {
                            encodedBytes = out.toByteArray()
                        }
                    } finally {
                        fallbackBmp.recycle()
                    }
                }
            }

            val cleanBytes = stripUnsafeContainerMetadata(encodedBytes ?: return null)
            if (cleanBytes.isEmpty() || cleanBytes.size > AVATAR_MAX_PLAIN_BYTES) return null
            val thumb = buildBlurredThumbFromBitmap(finalBitmap)
            SanitizedImageResult(cleanBytes, outMime, thumb)
        } finally {
            if (shielded != null && shielded !== scaled) shielded?.recycle()
            if (scaled != null && scaled !== squared) scaled?.recycle()
            if (squared != null && squared !== source) squared?.recycle()
        }
    }

    /**
     * Defense-in-depth container metadata scrubber for JPEG (strips APP1 EXIF/XMP/GPS/thumbnails,
     * APP2 ICC, APP3..APP15, and COM markers) and PNG (strips eXIf, tEXt, zTXt, iTXt, pHYs, iCCP, tIME).
     */
    internal fun stripUnsafeContainerMetadata(encodedBytes: ByteArray): ByteArray {
        val mime = detectVerifiedAvatarMagicMime(encodedBytes) ?: return encodedBytes
        return when (mime) {
            "image/jpeg" -> stripJpegMetadataSegments(encodedBytes)
            "image/png" -> stripPngAncillaryChunks(encodedBytes)
            else -> encodedBytes
        }
    }

    private fun stripJpegMetadataSegments(src: ByteArray): ByteArray {
        if (src.size < 4 || src[0] != 0xFF.toByte() || src[1] != 0xD8.toByte()) return src
        val out = ByteArrayOutputStream(src.size)
        out.write(0xFF)
        out.write(0xD8)
        var pos = 2
        while (pos + 1 < src.size) {
            if (src[pos] != 0xFF.toByte()) {
                out.write(src, pos, src.size - pos)
                break
            }
            while (pos < src.size && src[pos] == 0xFF.toByte()) {
                pos++
            }
            if (pos >= src.size) break
            val marker = src[pos].toInt() and 0xFF
            pos++
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7) {
                out.write(0xFF)
                out.write(marker)
                continue
            }
            if (marker == 0xD9) { // EOI
                out.write(0xFF)
                out.write(0xD9)
                break
            }
            if (marker == 0xDA) { // SOS: scan entropy-coded stream to EOI verbatim
                out.write(0xFF)
                out.write(0xDA)
                out.write(src, pos, src.size - pos)
                break
            }
            if (pos + 1 >= src.size) break
            val segLen = ((src[pos].toInt() and 0xFF) shl 8) or (src[pos + 1].toInt() and 0xFF)
            if (segLen < 2 || pos + segLen > src.size) break
            val isMetadataMarker = (marker in 0xE1..0xEF) || marker == 0xFE // APP1..APP15, COM
            if (!isMetadataMarker) {
                out.write(0xFF)
                out.write(marker)
                out.write(src, pos, segLen)
            }
            pos += segLen
        }
        val cleaned = out.toByteArray()
        return if (cleaned.size >= 4) cleaned else src
    }

    private fun stripPngAncillaryChunks(src: ByteArray): ByteArray {
        if (src.size < 8) return src
        val out = ByteArrayOutputStream(src.size)
        out.write(src, 0, 8) // PNG signature
        var pos = 8
        val allowedChunks = setOf("IHDR", "PLTE", "IDAT", "IEND", "tRNS")
        while (pos + 12 <= src.size) {
            val length = ((src[pos].toInt() and 0xFF) shl 24) or
                ((src[pos + 1].toInt() and 0xFF) shl 16) or
                ((src[pos + 2].toInt() and 0xFF) shl 8) or
                (src[pos + 3].toInt() and 0xFF)
            if (length < 0 || pos.toLong() + 12L + length.toLong() > src.size.toLong()) break
            val typeStr = String(src, pos + 4, 4, java.nio.charset.StandardCharsets.US_ASCII)
            val totalChunkBytes = 12 + length
            if (typeStr in allowedChunks) {
                out.write(src, pos, totalChunkBytes)
            }
            pos += totalChunkBytes
            if (typeStr == "IEND") break
        }
        val cleaned = out.toByteArray()
        return if (cleaned.size >= 8) cleaned else src
    }

    /**
     * Strictly verifies inbound decrypted avatar bytes before decoding/rendering:
     * magic header (JPEG/PNG only), `<= 256 KB`, decoded bounds `<= 512x512`.
     */
    fun decodeVerifiedAvatarBytes(rawPlaintextBytes: ByteArray): Bitmap? {
        if (rawPlaintextBytes.isEmpty() || rawPlaintextBytes.size > AVATAR_MAX_PLAIN_BYTES) {
            return null
        }
        val expectedMime = detectVerifiedAvatarMagicMime(rawPlaintextBytes) ?: return null
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            BitmapFactory.decodeByteArray(rawPlaintextBytes, 0, rawPlaintextBytes.size, boundsOpts)
        } catch (_: Throwable) {
            return null
        }
        if (boundsOpts.outWidth !in 1..AVATAR_MAX_DIMENSION ||
            boundsOpts.outHeight !in 1..AVATAR_MAX_DIMENSION
        ) {
            return null
        }
        val decodedMime = boundsOpts.outMimeType?.trim()?.lowercase().orEmpty()
        if (decodedMime != expectedMime) {
            return null
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inMutable = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return try {
            BitmapFactory.decodeByteArray(rawPlaintextBytes, 0, rawPlaintextBytes.size, decodeOpts)
        } catch (_: Throwable) {
            null
        }
    }

    internal fun detectVerifiedAvatarMagicMime(bytes: ByteArray): String? {
        if (bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
        ) {
            return "image/jpeg"
        }
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte() &&
            bytes[4] == 0x0D.toByte() &&
            bytes[5] == 0x0A.toByte() &&
            bytes[6] == 0x1A.toByte() &&
            bytes[7] == 0x0A.toByte()
        ) {
            return "image/png"
        }
        return null
    }

    internal fun encryptAvatarCachePayload(
        cacheKey: String,
        key32: ByteArray,
        rawPlaintextBytes: ByteArray
    ): ByteArray {
        require(key32.size == 32) { "Avatar cache key must be 32 bytes" }
        require(rawPlaintextBytes.size in 1..AVATAR_MAX_PLAIN_BYTES) { "Avatar payload out of bounds" }
        require(detectVerifiedAvatarMagicMime(rawPlaintextBytes) != null) { "Unsupported avatar image format" }

        val safeKey = sanitizeScopeId(cacheKey)
        val iv = ByteArray(AVATAR_CACHE_IV_BYTES).also { avatarCacheRng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        return try {
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key32, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD("LITHOQ_AVATAR_CACHE_V1|$safeKey".toByteArray(Charsets.UTF_8))
            val encrypted = cipher.doFinal(rawPlaintextBytes)
            ByteArray(AVATAR_CACHE_MAGIC.size + iv.size + encrypted.size).apply {
                System.arraycopy(AVATAR_CACHE_MAGIC, 0, this, 0, AVATAR_CACHE_MAGIC.size)
                System.arraycopy(iv, 0, this, AVATAR_CACHE_MAGIC.size, iv.size)
                System.arraycopy(encrypted, 0, this, AVATAR_CACHE_MAGIC.size + iv.size, encrypted.size)
                SecureZeroizer.wipe(encrypted)
            }
        } finally {
            SecureZeroizer.wipe(iv)
        }
    }

    internal fun decryptAvatarCachePayload(
        cacheKey: String,
        key32: ByteArray,
        envelope: ByteArray
    ): ByteArray? {
        if (key32.size != 32) return null
        if (envelope.size <= AVATAR_CACHE_OVERHEAD_BYTES ||
            envelope.size > AVATAR_MAX_PLAIN_BYTES + AVATAR_CACHE_OVERHEAD_BYTES + 64
        ) {
            return null
        }
        for (i in AVATAR_CACHE_MAGIC.indices) {
            if (envelope[i] != AVATAR_CACHE_MAGIC[i]) return null
        }
        val safeKey = sanitizeScopeId(cacheKey)
        val ivStart = AVATAR_CACHE_MAGIC.size
        val ctStart = ivStart + AVATAR_CACHE_IV_BYTES
        val iv = envelope.copyOfRange(ivStart, ctStart)
        val ct = envelope.copyOfRange(ctStart, envelope.size)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key32, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD("LITHOQ_AVATAR_CACHE_V1|$safeKey".toByteArray(Charsets.UTF_8))
            val plain = cipher.doFinal(ct)
            if (plain.isEmpty() ||
                plain.size > AVATAR_MAX_PLAIN_BYTES ||
                detectVerifiedAvatarMagicMime(plain) == null
            ) {
                SecureZeroizer.wipe(plain)
                null
            } else {
                plain
            }
        } catch (_: Throwable) {
            null
        } finally {
            SecureZeroizer.wipe(iv)
            SecureZeroizer.wipe(ct)
        }
    }

    private fun getOrCreateAvatarCacheKey(context: Context): ByteArray = synchronized(avatarCacheKeyLock) {
        val appCtx = context.applicationContext ?: context
        val prefs = FailClosedEncryptedPrefs.open(appCtx, AVATAR_CACHE_PREFS)
        val existingB64 = prefs.getString(AVATAR_CACHE_KEY_B64, null)
        if (!existingB64.isNullOrBlank()) {
            val decoded = runCatching { Base64.getDecoder().decode(existingB64) }.getOrNull()
            if (decoded != null && decoded.size == 32) {
                return decoded
            }
            decoded?.let { SecureZeroizer.wipe(it) }
        }
        val fresh = ByteArray(32).also { avatarCacheRng.nextBytes(it) }
        val encoded = Base64.getEncoder().encodeToString(fresh)
        prefs.edit().putString(AVATAR_CACHE_KEY_B64, encoded).commit()
        return fresh
    }

    private fun readAvatarCacheKeyIfPresent(context: Context): ByteArray? = synchronized(avatarCacheKeyLock) {
        val appCtx = context.applicationContext ?: context
        val prefs = runCatching { FailClosedEncryptedPrefs.open(appCtx, AVATAR_CACHE_PREFS) }.getOrNull()
            ?: return null
        val existingB64 = prefs.getString(AVATAR_CACHE_KEY_B64, null) ?: return null
        val decoded = runCatching { Base64.getDecoder().decode(existingB64) }.getOrNull() ?: return null
        if (decoded.size == 32) return decoded
        SecureZeroizer.wipe(decoded)
        return null
    }

    fun persistVerifiedAvatarToCache(
        context: Context,
        cacheKey: String,
        rawPlaintextBytes: ByteArray
    ): File? {
        if (detectVerifiedAvatarMagicMime(rawPlaintextBytes) == null) return null
        val verifiedBitmap = decodeVerifiedAvatarBytes(rawPlaintextBytes) ?: return null
        verifiedBitmap.recycle()

        val appCtx = context.applicationContext ?: context
        val root = File(appCtx.noBackupFilesDir, AVATAR_CACHE_DIR).apply { mkdirs() }
        val safeKey = sanitizeScopeId(cacheKey)
        val destFile = File(root, "$safeKey.lqa")
        val tmpFile = File(root, "$safeKey.${UUID.randomUUID().toString().take(8)}.tmp")
        if (!destFile.canonicalPath.startsWith(root.canonicalPath + File.separator)) {
            throw SecurityException("Disallowed avatar cache path traversal.")
        }

        val cacheAesKey = getOrCreateAvatarCacheKey(appCtx)
        val sealedBytes = try {
            encryptAvatarCachePayload(safeKey, cacheAesKey, rawPlaintextBytes)
        } finally {
            SecureZeroizer.wipe(cacheAesKey)
        }

        return try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(sealedBytes)
                fos.flush()
            }
            if (destFile.exists()) {
                wipeAndDeleteFile(destFile)
            }
            if (!tmpFile.renameTo(destFile)) {
                FileOutputStream(destFile).use { fos ->
                    fos.write(sealedBytes)
                    fos.flush()
                }
                wipeAndDeleteFile(tmpFile)
            }
            // Remove any legacy unencrypted jpg/png files for the same avatar scope
            val legacyCacheRoot = File(appCtx.cacheDir, AVATAR_CACHE_DIR)
            for (legacyExt in arrayOf(".jpg", ".png")) {
                wipeAndDeleteFile(File(root, "$safeKey$legacyExt"))
                wipeAndDeleteFile(File(legacyCacheRoot, "$safeKey$legacyExt"))
            }
            wipeAndDeleteFile(File(legacyCacheRoot, "$safeKey.lqa"))
            destFile
        } catch (_: Throwable) {
            wipeAndDeleteFile(tmpFile)
            null
        } finally {
            SecureZeroizer.wipe(sealedBytes)
        }
    }

    fun readVerifiedAvatarCacheBytes(context: Context, localPath: String?): ByteArray? {
        if (localPath.isNullOrBlank()) return null
        val appCtx = context.applicationContext ?: context
        val file = File(localPath)
        if (!file.exists() || !file.isFile) return null
        val fileCanon = runCatching { file.canonicalPath }.getOrNull() ?: return null
        val allowedRoots = listOfNotNull(
            runCatching { File(appCtx.noBackupFilesDir, AVATAR_CACHE_DIR).canonicalPath }.getOrNull(),
            runCatching { File(appCtx.filesDir, AVATAR_CACHE_DIR).canonicalPath }.getOrNull(),
            runCatching { File(appCtx.cacheDir, AVATAR_CACHE_DIR).canonicalPath }.getOrNull()
        )
        if (allowedRoots.none { root -> fileCanon.startsWith(root + File.separator) }) {
            return null
        }

        val maxLen = AVATAR_MAX_PLAIN_BYTES.toLong() + AVATAR_CACHE_OVERHEAD_BYTES.toLong() + 64L
        if (file.length() !in 1L..maxLen) return null

        val envelope = runCatching { file.readBytes() }.getOrNull() ?: return null
        val cacheKey = sanitizeScopeId(file.nameWithoutExtension)
        val cacheAesKey = readAvatarCacheKeyIfPresent(appCtx) ?: run {
            SecureZeroizer.wipe(envelope)
            return null
        }
        return try {
            decryptAvatarCachePayload(cacheKey, cacheAesKey, envelope)
        } finally {
            SecureZeroizer.wipe(cacheAesKey)
            SecureZeroizer.wipe(envelope)
        }
    }

    fun isHealthyCachedAvatarFile(context: Context, localPath: String?): Boolean {
        val decoded = readVerifiedAvatarCacheBytes(context, localPath) ?: return false
        SecureZeroizer.wipe(decoded)
        return true
    }

    fun wipeAvatarCache(context: Context) {
        val appCtx = context.applicationContext ?: context
        synchronized(avatarCacheKeyLock) {
            wipeDirectory(File(appCtx.noBackupFilesDir, AVATAR_CACHE_DIR))
            wipeDirectory(File(appCtx.filesDir, AVATAR_CACHE_DIR))
            wipeDirectory(File(appCtx.cacheDir, AVATAR_CACHE_DIR))
            runCatching {
                FailClosedEncryptedPrefs.open(appCtx, AVATAR_CACHE_PREFS)
                    .edit()
                    .remove(AVATAR_CACHE_KEY_B64)
                    .commit()
            }
        }
    }

    /**
     * Stream-based raster image sanitization supporting arbitrary sizes (>25 MB / high-MP photos)
     * and URIs without OpenableColumns.SIZE via bounded subsampling (`inSampleSize`).
     */
    fun sanitizeImageFromUri(
        context: Context,
        uri: Uri,
        mimeType: String,
        maxDimension: Int = 2048
    ): SanitizedImageResult? {
        if (!isRasterImageMime(mimeType)) return null

        val orientation = try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
        } catch (_: Throwable) {
            return null
        }

        val rawW = boundsOpts.outWidth
        val rawH = boundsOpts.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        var sampleSize = 1
        val targetMax = maxDimension.coerceAtLeast(512)
        while ((rawW / sampleSize) > targetMax * 2 || (rawH / sampleSize) > targetMax * 2) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            }
        } catch (_: Throwable) {
            null
        } ?: return null

        return reencodeSanitizedBitmap(decoded, orientation, mimeType, maxDimension)
    }

    private fun reencodeSanitizedBitmap(
        decoded: Bitmap,
        orientation: Int,
        mimeType: String,
        maxDimension: Int
    ): SanitizedImageResult? {
        var transformed: Bitmap? = null
        return try {
            val matrix = buildExifAndScaleMatrix(orientation, decoded.width, decoded.height, maxDimension)
            transformed = if (!matrix.isIdentity) {
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            } else {
                decoded
            }

            val usePng = mimeType.equals("image/png", ignoreCase = true)
            val format = if (usePng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            val outMime = if (usePng) "image/png" else "image/jpeg"
            val quality = if (usePng) 100 else 88

            val out = ByteArrayOutputStream(512 * 1024)
            if (!transformed.compress(format, quality, out)) {
                return null
            }
            val cleanBytes = out.toByteArray()
            val thumb = buildBlurredThumbFromBitmap(transformed)
            SanitizedImageResult(cleanBytes, outMime, thumb)
        } catch (_: Throwable) {
            null
        } finally {
            if (transformed != null && transformed !== decoded) {
                transformed.recycle()
            }
            decoded.recycle()
        }
    }

    /**
     * Reads and scrubs non-image non-audio containers (PDF, DOCX/XLSX/PPTX, MP4/MOV video, etc.)
     * using pure-Kotlin container sanitizers before chunk encryption.
     * Videos stream via `cacheDir/sanitized_work` with 64 KB buffers to stay safe up to 100 MB.
     */
    fun prepareSanitizedContainerUpload(
        context: Context,
        uri: Uri,
        mimeType: String,
        originalFileName: String,
        knownSizeBytes: Long,
        maxBytes: Long,
        strictFlattenPdf: Boolean = false
    ): SanitizedUploadPayload {
        val normMime = mimeType.trim().lowercase().substringBefore(';').trim()
            .ifBlank { "application/octet-stream" }
        val ext = extensionForMimeType(normMime, originalFileName)
        val isMp4Video = SovereignFileSanitizer.isMp4ContainerMime(normMime) || ext in setOf("mp4", "mov")
        val isPdf = SovereignFileSanitizer.isPdfMimeOrExtension(normMime, originalFileName)
        val isAnyVideo = normMime.startsWith("video/") || ext in setOf("mp4", "mov", "webm")

        if (isPdf && strictFlattenPdf) {
            val workDir = File(context.cacheDir, "sanitized_work").apply { mkdirs() }
            val token = UUID.randomUUID().toString().replace("-", "").take(12)
            val srcTemp = File(workDir, "pdf_src_$token.tmp")
            val flatTemp = File(workDir, "pdf_flat_$token.pdf")
            try {
                copyUriBoundedToFile(context, uri, srcTemp, maxBytes)
                if (srcTemp.length() <= 0L) {
                    throw FileTransferException(
                        FileTransferFailureReason.EMPTY_OR_UNREADABLE,
                        "Cannot send empty PDF file."
                    )
                }
                strictFlattenPdfToScratch(srcTemp, flatTemp, maxBytes)
                return SanitizedUploadPayload.ScratchFile(flatTemp, "application/pdf")
            } catch (t: Throwable) {
                wipeAndDeleteFile(flatTemp)
                throw t
            } finally {
                wipeAndDeleteFile(srcTemp)
            }
        }

        if (isMp4Video || (knownSizeBytes > SovereignFileSanitizer.MAX_IN_MEMORY_SANITIZE_BYTES && knownSizeBytes <= maxBytes)) {
            val workDir = File(context.cacheDir, "sanitized_work").apply { mkdirs() }
            val token = UUID.randomUUID().toString().replace("-", "").take(12)
            val srcTemp = File(workDir, "src_$token.tmp")
            val dstTemp = File(workDir, "clean_$token.tmp")

            try {
                copyUriBoundedToFile(context, uri, srcTemp, maxBytes)
                if (srcTemp.length() <= 0L) {
                    throw IllegalArgumentException("Cannot send empty media file.")
                }
                if (isMp4Video && SovereignFileSanitizer.sanitizeMp4FileToScratch(srcTemp, dstTemp) && dstTemp.length() > 0L) {
                    wipeAndDeleteFile(srcTemp)
                    val (thumb, dur) = extractVideoPreviewAndDuration(dstTemp)
                    return SanitizedUploadPayload.ScratchFile(dstTemp, normMime, thumb, dur)
                }
                if (!isMp4Video && srcTemp.length() <= SovereignFileSanitizer.MAX_IN_MEMORY_SANITIZE_BYTES) {
                    val (thumb, dur) = if (isAnyVideo) {
                        extractVideoPreviewAndDuration(srcTemp)
                    } else {
                        "" to 0L
                    }
                    val rawBytes = srcTemp.readBytes()
                    wipeAndDeleteFile(srcTemp)
                    val clean = SovereignFileSanitizer.sanitizeContainerBytes(rawBytes, normMime, originalFileName)
                    if (clean !== rawBytes) {
                        SecureZeroizer.wipe(rawBytes)
                    }
                    return SanitizedUploadPayload.MemoryBytes(clean, normMime, thumb, dur)
                }
                wipeAndDeleteFile(dstTemp)
                val (thumb, dur) = if (isAnyVideo) {
                    extractVideoPreviewAndDuration(srcTemp)
                } else {
                    "" to 0L
                }
                return SanitizedUploadPayload.ScratchFile(srcTemp, normMime, thumb, dur)
            } catch (t: Throwable) {
                wipeAndDeleteFile(srcTemp)
                wipeAndDeleteFile(dstTemp)
                throw t
            }
        }

        val (thumb, dur) = if (isAnyVideo) {
            extractVideoPreviewAndDuration { mmr -> mmr.setDataSource(context, uri) }
        } else {
            "" to 0L
        }
        val rawBytes = readUriBoundedBytes(context, uri, maxBytes)
        if (rawBytes.isEmpty()) {
            throw IllegalArgumentException("Cannot send empty media file.")
        }
        val clean = SovereignFileSanitizer.sanitizeContainerBytes(rawBytes, normMime, originalFileName)
        if (clean !== rawBytes) {
            SecureZeroizer.wipe(rawBytes)
        }
        return SanitizedUploadPayload.MemoryBytes(clean, normMime, thumb, dur)
    }

    private fun extractVideoPreviewAndDuration(file: File): Pair<String, Long> {
        return extractVideoPreviewAndDuration { mmr -> mmr.setDataSource(file.absolutePath) }
    }

    private fun extractVideoPreviewAndDuration(configure: (MediaMetadataRetriever) -> Unit): Pair<String, Long> {
        val mmr = MediaMetadataRetriever()
        var frame: Bitmap? = null
        return try {
            configure(mmr)
            val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            frame = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
                mmr.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 160, 160)
            } else {
                null
            } ?: mmr.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: mmr.getFrameAtTime(-1L)
            val thumb = frame?.let { buildBlurredThumbFromBitmap(it) } ?: ""
            thumb to durMs
        } catch (_: Throwable) {
            "" to 0L
        } finally {
            try { frame?.recycle() } catch (_: Exception) {}
            try { mmr.release() } catch (_: Exception) {}
        }
    }

    private fun copyUriBoundedToFile(context: Context, uri: Uri, destFile: File, maxBytes: Long) {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw FileTransferException(
                FileTransferFailureReason.EMPTY_OR_UNREADABLE,
                "Unable to open selected file stream"
            )
        val buf = ByteArray(65_536)
        var total = 0L
        stream.use { input ->
            FileOutputStream(destFile).use { fos ->
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    total += n
                    if (total > maxBytes) {
                        throw FileTransferException(
                            FileTransferFailureReason.FILE_TOO_LARGE,
                            "File exceeds maximum sovereign limit of 100 MB."
                        )
                    }
                    fos.write(buf, 0, n)
                }
                fos.flush()
            }
        }
    }

    private fun readUriBoundedBytes(context: Context, uri: Uri, maxBytes: Long): ByteArray {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw FileTransferException(
                FileTransferFailureReason.EMPTY_OR_UNREADABLE,
                "Unable to open selected file stream"
            )
        val buf = ByteArray(16_384)
        val out = ByteArrayOutputStream()
        var total = 0L
        return stream.use { input ->
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                total += n
                if (total > maxBytes) {
                    throw FileTransferException(
                        FileTransferFailureReason.FILE_TOO_LARGE,
                        "File exceeds maximum sovereign limit of 100 MB."
                    )
                }
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }

    /**
     * Converts any PDF into flat rasterized page bitmaps rebuilt via PdfDocument +
     * PdfRenderer, permanently eliminating /ObjStm object streams, /JavaScript,
     * /OpenAction, /AA, /Launch, /EmbeddedFiles, forms, and hidden annotations.
     */
    fun strictFlattenPdfToScratch(
        srcPdfFile: File,
        destPdfFile: File,
        maxOutputBytes: Long
    ): Int {
        if (!srcPdfFile.exists() || srcPdfFile.length() < 8L) {
            throw FileTransferException(
                FileTransferFailureReason.EMPTY_OR_UNREADABLE,
                "Cannot read selected PDF file."
            )
        }
        val header = ByteArray(1024)
        val readHead = FileInputStream(srcPdfFile).use { it.read(header) }
        val probe = if (readHead > 0) String(header, 0, readHead, Charsets.ISO_8859_1) else ""
        if (!probe.contains("%PDF-")) {
            throw FileTransferException(
                FileTransferFailureReason.UNSUPPORTED_OR_CORRUPT_MEDIA,
                "Selected file does not have a valid PDF header."
            )
        }

        val pfd = try {
            android.os.ParcelFileDescriptor.open(srcPdfFile, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (t: Throwable) {
            throw FileTransferException(
                FileTransferFailureReason.EMPTY_OR_UNREADABLE,
                "Unable to open PDF for flattening.",
                cause = t
            )
        }

        val rawOutFile = File(destPdfFile.parentFile, "${destPdfFile.name}.raw")
        val outDoc = android.graphics.pdf.PdfDocument()
        try {
            android.graphics.pdf.PdfRenderer(pfd).use { renderer ->
                val pageCount = renderer.pageCount
                if (pageCount <= 0) {
                    throw FileTransferException(
                        FileTransferFailureReason.UNSUPPORTED_OR_CORRUPT_MEDIA,
                        "PDF contains no renderable pages."
                    )
                }
                if (pageCount > 200) {
                    throw FileTransferException(
                        FileTransferFailureReason.FILE_TOO_LARGE,
                        "PDF exceeds maximum 200 pages for strict flatten mode."
                    )
                }
                val maxEdgePx = when {
                    pageCount <= 25 -> 1654
                    pageCount <= 80 -> 1240
                    else -> 960
                }
                val jpegQuality = if (pageCount <= 40) 86 else 78

                for (pageIndex in 0 until pageCount) {
                    renderer.openPage(pageIndex).use { srcPage ->
                        val srcW = srcPage.width.coerceIn(72, 2400)
                        val srcH = srcPage.height.coerceIn(72, 2400)
                        val scale = maxEdgePx.toFloat() / maxOf(srcW, srcH).toFloat()
                        val bmpW = (srcW * scale).toInt().coerceIn(240, maxEdgePx)
                        val bmpH = (srcH * scale).toInt().coerceIn(240, maxEdgePx)

                        var renderBmp: Bitmap? = null
                        var flatBmp: Bitmap? = null
                        try {
                            renderBmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                            val bgCanvas = android.graphics.Canvas(renderBmp)
                            bgCanvas.drawColor(android.graphics.Color.WHITE)
                            srcPage.render(renderBmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                            val compressed = ByteArrayOutputStream(128 * 1024)
                            renderBmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality, compressed)
                            val jpegBytes = compressed.toByteArray()
                            flatBmp = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size) ?: renderBmp

                            val pageInfo = android.graphics.pdf.PdfDocument.PageInfo.Builder(srcW, srcH, pageIndex + 1).create()
                            val dstPage = outDoc.startPage(pageInfo)
                            try {
                                val dstRect = android.graphics.Rect(0, 0, srcW, srcH)
                                dstPage.canvas.drawColor(android.graphics.Color.WHITE)
                                dstPage.canvas.drawBitmap(flatBmp, null, dstRect, null)
                            } finally {
                                outDoc.finishPage(dstPage)
                            }
                        } finally {
                            if (flatBmp != null && flatBmp !== renderBmp) {
                                flatBmp.recycle()
                            }
                            renderBmp?.recycle()
                        }
                    }
                }
                FileOutputStream(rawOutFile).use { fos ->
                    outDoc.writeTo(fos)
                    fos.flush()
                }
                val renderedLen = rawOutFile.length()
                if (renderedLen <= 0L) {
                    throw FileTransferException(
                        FileTransferFailureReason.UNSUPPORTED_OR_CORRUPT_MEDIA,
                        "Strict flattened PDF produced empty output."
                    )
                }
                if (renderedLen > maxOutputBytes) {
                    throw FileTransferException(
                        FileTransferFailureReason.FILE_TOO_LARGE,
                        "Strict flattened PDF exceeds 100 MB attachment limit."
                    )
                }
                val rawBytes = rawOutFile.readBytes()
                val scrubbedBytes = SovereignFileSanitizer.sanitizePdfMetadata(rawBytes)
                if (scrubbedBytes !== rawBytes) {
                    SecureZeroizer.wipe(rawBytes)
                }
                try {
                    FileOutputStream(destPdfFile).use { fos ->
                        fos.write(scrubbedBytes)
                        fos.flush()
                    }
                } finally {
                    SecureZeroizer.wipe(scrubbedBytes)
                }
                return pageCount
            }
        } catch (fte: FileTransferException) {
            throw fte
        } catch (t: Throwable) {
            throw FileTransferException(
                FileTransferFailureReason.UNSUPPORTED_OR_CORRUPT_MEDIA,
                "Could not safely flatten PDF (it may be password-protected or corrupted).",
                cause = t
            )
        } finally {
            wipeAndDeleteFile(rawOutFile)
            try { outDoc.close() } catch (_: Exception) {}
            try { pfd.close() } catch (_: Exception) {}
        }
    }

    /**
     * Renders PDF bytes strictly flattened when raw ByteArray was passed (e.g. clipboard/in-memory PDF).
     */
    fun strictFlattenPdfBytes(
        context: Context,
        rawPdfBytes: ByteArray,
        maxOutputBytes: Long
    ): ByteArray {
        val workDir = getSanitizedWorkDir(context)
        val token = UUID.randomUUID().toString().replace("-", "").take(12)
        val srcFile = File(workDir, "flat_src_$token.pdf")
        val dstFile = File(workDir, "flat_dst_$token.pdf")
        return try {
            FileOutputStream(srcFile).use { it.write(rawPdfBytes); it.flush() }
            strictFlattenPdfToScratch(srcFile, dstFile, maxOutputBytes)
            dstFile.readBytes()
        } finally {
            wipeAndDeleteFile(srcFile)
            wipeAndDeleteFile(dstFile)
        }
    }

    /**
     * Resolves an isolated volatile encrypted cache file inside `cacheDir/view_once_ephemeral/<blobId>/`
     * keyed solely in RAM so View-Once plaintext never hits disk and is shredded immediately on close.
     */
    fun resolveViewOnceEphemeralFile(context: Context, blobId: String, rawFileName: String): File {
        val root = File(context.cacheDir, "view_once_ephemeral").apply { mkdirs() }
        val scopeDir = File(root, sanitizeScopeId(blobId)).apply { mkdirs() }
        val cleanName = sanitizeCacheLeafName(rawFileName, fallback = "viewonce.bin")
        val candidate = File(scopeDir, "$cleanName.lqm")
        if (!candidate.canonicalPath.startsWith(root.canonicalPath + File.separator)) {
            throw SecurityException("Disallowed view-once cache path traversal.")
        }
        return candidate
    }

    fun purgeViewOnceEphemeralForBlob(context: Context, blobId: String) {
        if (blobId.isBlank()) return
        MediaPreviewLoader.evictBlob(blobId)
        SovereignMediaCache.burnVolatileKey(blobId)
        val scopeDir = File(File(context.cacheDir, "view_once_ephemeral"), sanitizeScopeId(blobId))
        wipeDirectory(scopeDir)
    }

    fun purgeAllViewOnceEphemeral(context: Context) {
        val root = File(context.cacheDir, "view_once_ephemeral")
        root.listFiles()?.forEach { child ->
            SovereignMediaCache.burnVolatileKey(child.name)
        }
        wipeDirectory(root)
    }

    fun getSanitizedWorkDir(context: Context): File {
        return File(context.cacheDir, "sanitized_work").apply { mkdirs() }
    }

    fun createUploadStagingFile(context: Context, uploadKey: String): File {
        val safeKey = sanitizeScopeId(uploadKey)
        return File(getSanitizedWorkDir(context), "up_$safeKey.lqm")
    }

    fun stageBytesToUploadFile(context: Context, uploadKey: String, bytes: ByteArray): File {
        val target = createUploadStagingFile(context, uploadKey)
        val volatileKey = SovereignMediaCache.getOrCreateVolatileKey(uploadKey)
        try {
            SovereignMediaCache.encryptBytesToLqmFile(
                masterKey32 = volatileKey,
                scopeId = uploadKey,
                plainBytes = bytes,
                destFile = target
            )
        } finally {
            SecureZeroizer.wipe(volatileKey)
        }
        return target
    }

    fun stagePayloadToUploadFile(
        context: Context,
        uploadKey: String,
        payload: SanitizedUploadPayload
    ): File {
        val target = createUploadStagingFile(context, uploadKey)
        val volatileKey = SovereignMediaCache.getOrCreateVolatileKey(uploadKey)
        try {
            when (payload) {
                is SanitizedUploadPayload.ScratchFile -> {
                    SovereignMediaCache.encryptFileToLqmFile(
                        masterKey32 = volatileKey,
                        scopeId = uploadKey,
                        srcPlainFile = payload.file,
                        destFile = target
                    )
                    wipeAndDeleteFile(payload.file)
                }
                is SanitizedUploadPayload.MemoryBytes -> {
                    payload.openInputStream().use { input ->
                        SovereignMediaCache.encryptStreamToLqmFile(
                            masterKey32 = volatileKey,
                            scopeId = uploadKey,
                            input = input,
                            totalPlainBytes = payload.totalPlainBytes,
                            destFile = target
                        )
                    }
                    payload.close()
                }
            }
        } finally {
            SecureZeroizer.wipe(volatileKey)
        }
        return target
    }

    fun discardUploadStagingFile(uploadKey: String, stagedFile: File) {
        SovereignMediaCache.burnVolatileKey(uploadKey)
        wipeAndDeleteFile(stagedFile)
    }

    /**
     * Deterministic per-blob encrypted partial download staging files in `cacheDir/sanitized_work/`:
     * Pair(partialLqmFile, verifiedLeafHashesFile).
     */
    fun resolveDownloadPartFiles(context: Context, blobId: String): Pair<File, File> {
        val workDir = getSanitizedWorkDir(context)
        val safeBlob = sanitizeScopeId(blobId)
        return File(workDir, "dl_part_$safeBlob.lqm") to File(workDir, "dl_leaves_$safeBlob.bin")
    }

    /**
     * Produces a tiny blurred 16x16 JPEG thumbnail (~250-500 bytes) safe for inclusion inside
     * the 4KB encrypted Double Ratchet chat pointer (never sent to :8082 or :8083 unencrypted).
     */
    fun buildBlurredThumbFromBitmap(source: Bitmap): String {
        var tiny: Bitmap? = null
        return try {
            val aspect = if (source.height > 0) source.width.toFloat() / source.height.toFloat() else 1f
            val targetW = if (aspect >= 1f) 16 else (16f * aspect).toInt().coerceIn(8, 16)
            val targetH = if (aspect <= 1f) 16 else (16f / aspect).toInt().coerceIn(8, 16)
            tiny = Bitmap.createScaledBitmap(source, targetW, targetH, true)
            val out = ByteArrayOutputStream(512)
            tiny.compress(Bitmap.CompressFormat.JPEG, 40, out)
            val thumbBytes = out.toByteArray()
            if (thumbBytes.size > 600) "" else Base64.getUrlEncoder().withoutPadding().encodeToString(thumbBytes)
        } catch (_: Throwable) {
            ""
        } finally {
            if (tiny != null && tiny !== source) {
                tiny.recycle()
            }
        }
    }

    fun queryUriByteSize(context: Context, uri: Uri): Long {
        if (uri.scheme == "content") {
            try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (idx != -1 && cursor.moveToFirst() && !cursor.isNull(idx)) {
                        val size = cursor.getLong(idx)
                        if (size > 0L) return size
                    }
                }
            } catch (_: Exception) {}
        }
        return try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                if (afd.length > 0L) afd.length else -1L
            } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    fun openDecryptedFile(context: Context, file: File, mimeType: String) {
        openDecryptedFileChecked(context, file, mimeType).onFailure {
            Toast.makeText(context, "Saved: ${file.name}", Toast.LENGTH_SHORT).show()
        }
    }

    fun openDecryptedFileChecked(context: Context, file: File, mimeType: String): Result<Unit> {
        return try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType.ifBlank { "*/*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            Result.success(Unit)
        } catch (anf: ActivityNotFoundException) {
            Result.failure(
                FileTransferException(
                    FileTransferFailureReason.NO_VIEWER_APP,
                    "No installed app can open this file type",
                    cause = anf
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun shareDecryptedFile(context: Context, file: File, mimeType: String) {
        try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType.ifBlank { "*/*" }
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, "Share or open file").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        } catch (_: Exception) {
            Toast.makeText(context, "Saved: ${file.name}", Toast.LENGTH_SHORT).show()
        }
    }

    fun getFileNameFromUri(context: Context, uri: Uri): String? {
        var name: String? = null
        if (uri.scheme == "content") {
            try {
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex != -1 && cursor.moveToFirst()) {
                        name = cursor.getString(nameIndex)
                    }
                }
            } catch (_: Exception) {}
        }
        return name ?: uri.lastPathSegment
    }

    private fun sanitizeScopeId(blobOrTicketId: String): String {
        return blobOrTicketId
            .replace(Regex("[^a-zA-Z0-9_-]"), "")
            .take(40)
            .ifBlank { "media" }
    }

    private fun sanitizeCacheLeafName(rawFileName: String, fallback: String = "attachment.bin"): String {
        val leafRaw = rawFileName.substringAfterLast('/').substringAfterLast('\\')
        return leafRaw
            .replace("..", "_")
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .trim('.')
            .take(80)
            .ifBlank { fallback }
    }

    /**
     * Resolves the hardware-keyed AES-256-GCM encrypted `.lqm` cache file inside `noBackupFilesDir/sovereign_media/<blobId>/`
     * so cached chat attachments never hit flash unencrypted and are excluded from Android cloud backups.
     */
    fun resolveEncryptedMediaCacheFile(context: Context, blobOrTicketId: String, rawFileName: String): File {
        val appCtx = context.applicationContext ?: context
        val root = File(appCtx.noBackupFilesDir, ENCRYPTED_MEDIA_CACHE_DIR).apply { mkdirs() }
        val safeScope = sanitizeScopeId(blobOrTicketId)
        val scopeDir = File(root, safeScope).apply { mkdirs() }
        val cleanName = sanitizeCacheLeafName(rawFileName)
        val candidate = File(scopeDir, "$cleanName.lqm")
        val rootCanonical = root.canonicalPath
        val candCanonical = candidate.canonicalPath
        if (!candCanonical.startsWith(rootCanonical + File.separator)) {
            throw SecurityException("Disallowed encrypted cache path traversal.")
        }
        return candidate
    }

    /**
     * Resolves an existing cached media file (preferring encrypted `.lqm` under `noBackupFilesDir/sovereign_media/`).
     */
    fun resolveExistingMediaCacheFile(
        context: Context,
        blobOrTicketId: String,
        rawFileName: String
    ): File? {
        if (blobOrTicketId.isBlank() || blobOrTicketId == "pending" || rawFileName.isBlank()) return null
        val encFile = runCatching {
            resolveEncryptedMediaCacheFile(context, blobOrTicketId, rawFileName)
        }.getOrNull()
        if (encFile != null && SovereignMediaCache.isHealthyLqmFile(encFile)) {
            return encFile
        }
        return null
    }

    fun hasCachedMedia(context: Context, blobOrTicketId: String, rawFileName: String): Boolean {
        return resolveExistingMediaCacheFile(context, blobOrTicketId, rawFileName) != null
    }

    /**
     * Materializes a transient plaintext copy inside `cacheDir/decrypted_export/<scope>/` ONLY when
     * an external Android Intent / Share chooser explicitly needs a readable URI via FileProvider.
     */
    fun exportTransientFileForIntent(
        context: Context,
        cachedFile: File,
        blobOrTicketId: String,
        displayFileName: String
    ): File {
        if (!SovereignMediaCache.isEncryptedLqmFile(cachedFile)) {
            return cachedFile
        }
        val appCtx = context.applicationContext ?: context
        val exportRoot = File(appCtx.cacheDir, TRANSIENT_EXPORT_DIR).apply { mkdirs() }
        val safeScope = sanitizeScopeId(blobOrTicketId)
        val scopeDir = File(exportRoot, safeScope).apply { mkdirs() }
        val cleanName = sanitizeCacheLeafName(displayFileName.ifBlank { cachedFile.name.removeSuffix(".lqm") })
        val outFile = File(scopeDir, cleanName)
        if (!outFile.canonicalPath.startsWith(exportRoot.canonicalPath + File.separator)) {
            throw SecurityException("Disallowed transient export path traversal.")
        }
        val key = SovereignMediaCache.readPersistentMasterKeyIfPresent(appCtx)
            ?: throw IllegalStateException("Media cache key unavailable.")
        try {
            SovereignMediaCache.decryptFileToPlainFile(
                srcLqmFile = cachedFile,
                scopeId = blobOrTicketId,
                masterKey32 = key,
                destPlainFile = outFile
            )
        } finally {
            SecureZeroizer.wipe(key)
        }
        return outFile
    }

    fun purgeTransientExternalExports(context: Context) {
        val appCtx = context.applicationContext ?: context
        wipeDirectory(File(appCtx.cacheDir, TRANSIENT_EXPORT_DIR))
        wipeDirectory(File(appCtx.cacheDir, "decrypted_media"))
    }

    /**
     * Resolves a canonicalized, blob-scoped export/legacy file path inside `cacheDir/decrypted_media/<blobId>/`
     * preventing path-traversal filenames (../../) and cross-conversation filename collisions.
     */
    fun resolveSafeDecryptedCacheFile(context: Context, blobOrTicketId: String, rawFileName: String): File {
        val root = File(context.cacheDir, "decrypted_media").apply { mkdirs() }
        val safeScope = sanitizeScopeId(blobOrTicketId)
        val scopeDir = File(root, safeScope).apply { mkdirs() }
        val cleanName = sanitizeCacheLeafName(rawFileName)
        val candidate = File(scopeDir, cleanName)
        val rootCanonical = root.canonicalPath
        val candCanonical = candidate.canonicalPath
        if (!candCanonical.startsWith(rootCanonical + File.separator)) {
            throw SecurityException("Disallowed decrypted cache path traversal.")
        }
        return candidate
    }

    fun purgeMediaCacheForBlob(context: Context, blobOrTicketId: String) {
        if (blobOrTicketId.isBlank()) return
        val appCtx = context.applicationContext ?: context
        MediaPreviewLoader.evictBlob(blobOrTicketId)
        SovereignMediaCache.burnVolatileKey(blobOrTicketId)
        val scope = sanitizeScopeId(blobOrTicketId)
        wipeDirectory(File(File(appCtx.noBackupFilesDir, ENCRYPTED_MEDIA_CACHE_DIR), scope))
        wipeDirectory(File(File(appCtx.cacheDir, "decrypted_media"), scope))
        wipeDirectory(File(File(appCtx.cacheDir, TRANSIENT_EXPORT_DIR), scope))
        wipeDirectory(File(File(appCtx.cacheDir, "view_once_ephemeral"), scope))
    }

    /**
     * Overwrites and deletes all encrypted/staged attachment caches and shreds cache keys.
     */
    fun purgeDecryptedMediaCache(context: Context) {
        val appCtx = context.applicationContext ?: context
        MediaPreviewLoader.clearAll()
        SovereignMediaCache.purgeAllKeys(appCtx)
        wipeAvatarCache(appCtx)
        wipeDirectory(File(appCtx.noBackupFilesDir, ENCRYPTED_MEDIA_CACHE_DIR))
        for (dirName in listOf("decrypted_media", TRANSIENT_EXPORT_DIR, "sanitized_work", "view_once_ephemeral", AVATAR_CACHE_DIR)) {
            wipeDirectory(File(appCtx.cacheDir, dirName))
        }
    }

    private fun wipeDirectory(root: File) {
        if (!root.exists()) return
        root.walkBottomUp().forEach { entry ->
            try {
                if (entry.isFile) {
                    wipeAndDeleteFile(entry)
                } else {
                    entry.delete()
                }
            } catch (_: Exception) {}
        }
    }

    fun wipeAndDeleteFile(file: File) {
        if (!file.exists()) return
        try {
            if (file.isFile) {
                val len = file.length()
                val overwriteCap = if (len <= 33_554_432L) len else 1_048_576L
                if (overwriteCap > 0L) {
                    val zeroBuf = ByteArray(65_536)
                    java.io.RandomAccessFile(file, "rw").use { raf ->
                        raf.seek(0L)
                        var remaining = overwriteCap
                        while (remaining > 0L) {
                            val n = minOf(zeroBuf.size.toLong(), remaining).toInt()
                            raf.write(zeroBuf, 0, n)
                            remaining -= n
                        }
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            try { file.delete() } catch (_: Exception) {}
        }
    }

    private fun buildExifAndScaleMatrix(orientation: Int, width: Int, height: Int, maxDim: Int): Matrix {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
        }
        val maxSide = maxOf(width, height)
        if (maxDim > 0 && maxSide > maxDim) {
            val scale = maxDim.toFloat() / maxSide.toFloat()
            m.postScale(scale, scale)
        }
        return m
    }
}
