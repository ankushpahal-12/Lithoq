package app.platform.client.ui.screens.chat.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.security.storage.SovereignMediaCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.util.Base64

/**
 * Thread-safe in-memory LRU Bitmap cache & async decoder for chat bubbles,
 * MediaLightBoxViewer, and filmstrip thumbnails.
 *
 * Ensures disk reads, image downsampling (`inSampleSize`), and video frame extraction
 * always run on `Dispatchers.IO`, never blocking Compose UI frames.
 */
object MediaPreviewLoader {

    private val maxCacheBytes: Int = run {
        val heapMbBytes = (Runtime.getRuntime().maxMemory() / 8L)
            .coerceIn(4L * 1024L * 1024L, 24L * 1024L * 1024L)
        heapMbBytes.toInt()
    }

    private val bitmapCache = object : LruCache<String, Bitmap>(maxCacheBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.allocationByteCount.coerceAtLeast(1)
        }
    }

    fun decodeBlurredThumb(tbB64Url: String): Bitmap? {
        if (tbB64Url.isBlank()) return null
        val cacheKey = "blur_${tbB64Url.hashCode()}_${tbB64Url.length}"
        bitmapCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }

        return try {
            val clean = tbB64Url.trim()
            val bytes = if (clean.contains('-') || clean.contains('_')) {
                Base64.getUrlDecoder().decode(clean)
            } else {
                Base64.getDecoder().decode(clean)
            }
            if (bytes.isEmpty()) return null
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            bitmapCache.put(cacheKey, bmp)
            bmp
        } catch (_: Throwable) {
            null
        }
    }

    fun getCachedPreviewBitmap(blobId: String, maxDimensionPx: Int): Bitmap? {
        if (blobId.isBlank()) return null
        val key = "${blobId}_$maxDimensionPx"
        return bitmapCache.get(key)?.takeIf { !it.isRecycled }
    }

    suspend fun loadPreviewBitmap(
        context: Context,
        blobId: String,
        localFile: File,
        mimeType: String,
        maxDimensionPx: Int,
        isVolatile: Boolean = false
    ): Bitmap? {
        if (blobId.isBlank() || !localFile.exists() || localFile.length() <= 0L) return null
        val key = "${blobId}_$maxDimensionPx"
        if (!isVolatile) {
            bitmapCache.get(key)?.takeIf { !it.isRecycled }?.let { return it }
        }

        return withContext(Dispatchers.IO) {
            if (!isVolatile) {
                bitmapCache.get(key)?.takeIf { !it.isRecycled }?.let { return@withContext it }
            }

            val decoded = if (mimeType.startsWith("video/", ignoreCase = true)) {
                decodeVideoPosterFrame(context, blobId, localFile, maxDimensionPx, isVolatile)
            } else {
                decodeDownsampledImage(context, blobId, localFile, maxDimensionPx, isVolatile)
            }

            if (decoded != null && !isVolatile) {
                bitmapCache.put(key, decoded)
            }
            decoded
        }
    }

    fun evictBlob(blobId: String) {
        if (blobId.isBlank()) return
        val snapshotKeys = bitmapCache.snapshot().keys
        for (k in snapshotKeys) {
            if (k.startsWith("${blobId}_")) {
                bitmapCache.remove(k)
            }
        }
    }

    fun clearAll() {
        bitmapCache.evictAll()
    }

    private fun decodeDownsampledImage(
        context: Context,
        blobId: String,
        file: File,
        maxDimensionPx: Int,
        isVolatile: Boolean
    ): Bitmap? {
        if (!SovereignMediaCache.isEncryptedLqmFile(file)) {
            return try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                val w = bounds.outWidth
                val h = bounds.outHeight
                if (w <= 0 || h <= 0) return null

                var sampleSize = 1
                val target = maxDimensionPx.coerceAtLeast(120)
                while ((w / sampleSize) > target * 2 || (h / sampleSize) > target * 2) {
                    sampleSize *= 2
                }
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                BitmapFactory.decodeFile(file.absolutePath, opts)
            } catch (_: Throwable) {
                null
            }
        }

        val masterKey = SovereignMediaCache.resolveKeyForFile(
            context = context,
            scopeId = blobId,
            isVolatile = isVolatile,
            createIfMissing = false
        ) ?: return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            SovereignMediaCache.openDecryptedInputStream(file, blobId, masterKey).use { input ->
                BufferedInputStream(input, 65_536).use { buffered ->
                    BitmapFactory.decodeStream(buffered, null, bounds)
                }
            }
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0) return null

            var sampleSize = 1
            val target = maxDimensionPx.coerceAtLeast(120)
            while ((w / sampleSize) > target * 2 || (h / sampleSize) > target * 2) {
                sampleSize *= 2
            }

            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            SovereignMediaCache.openDecryptedInputStream(file, blobId, masterKey).use { input ->
                BufferedInputStream(input, 65_536).use { buffered ->
                    BitmapFactory.decodeStream(buffered, null, opts)
                }
            }
        } catch (_: Throwable) {
            null
        } finally {
            SecureZeroizer.wipe(masterKey)
        }
    }

    private fun decodeVideoPosterFrame(
        context: Context,
        blobId: String,
        file: File,
        maxDimensionPx: Int,
        isVolatile: Boolean
    ): Bitmap? {
        val mmr = MediaMetadataRetriever()
        val dataSource = if (SovereignMediaCache.isEncryptedLqmFile(file)) {
            SovereignMediaCache.openMediaDataSource(context, file, blobId, isVolatile) ?: return null
        } else {
            null
        }
        return try {
            if (dataSource != null) {
                mmr.setDataSource(dataSource)
            } else {
                mmr.setDataSource(file.absolutePath)
            }
            val target = maxDimensionPx.coerceAtLeast(160)
            val scaled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                mmr.getScaledFrameAtTime(
                    0L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    target,
                    target
                )
            } else {
                null
            }
            scaled ?: mmr.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: mmr.getFrameAtTime(-1L)
        } catch (_: Throwable) {
            null
        } finally {
            try { dataSource?.close() } catch (_: Exception) {}
            try { mmr.release() } catch (_: Exception) {}
        }
    }
}
