package app.platform.client.core.security.storage

import android.content.Context
import android.media.MediaDataSource
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import app.platform.client.core.security.antiforensic.SecureZeroizer
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Client-Side Anti-Forensic Streaming Encrypted Media Cache (`LQM1`).
 *
 * Design guarantees:
 * - Zero plaintext chat media or staging bytes persisted to flash (supports streaming up to 100 MB with ~64 KB heap).
 * - Independent 64 KB AES-256-GCM blocks allow true O(1) random-access seeking for encrypted Audio, Video (`MediaDataSource`),
 *   PDF (`ProxyFileDescriptorCallback` -> `PdfRenderer`), and subsampled Image thumbnails (`BitmapFactory.decodeStream`).
 * - Persistent cache key lives in hardware-backed `FailClosedEncryptedPrefs` (`AndroidKeyStore AES256_GCM`).
 * - View-Once and transient upload staging use RAM-only volatile keys destroyed immediately on burn, close, cancel, or logout.
 */
object SovereignMediaCache {

    private val MAGIC = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'M'.code.toByte(), '1'.code.toByte())
    private const val HEADER_BYTES = 32 // 4B magic + 16B salt + 8B totalPlainBytes + 4B blockPlainSize
    private const val SALT_BYTES = 16
    const val BLOCK_PLAIN_BYTES = 65_536 // 64 KB
    private const val TAG_BYTES = 16
    private const val TAG_BITS = 128
    private const val IV_BYTES = 12
    private const val CIPHER_BLOCK_STRIDE = BLOCK_PLAIN_BYTES + TAG_BYTES
    const val MAX_CACHE_FILE_BYTES = 104_857_600L // 100 MB cap matching SovereignChunkCrypto.MAX_FILE_BYTES

    private const val MEDIA_CACHE_PREFS = "lithoq_media_cache_key_prefs"
    private const val KEY_MEDIA_ROOT_B64 = "media_cache_aes256_b64"
    private const val KEY_BYTES = 32

    private val keyLock = Any()
    private val rng = SecureRandom()
    private val volatileKeys = ConcurrentHashMap<String, ByteArray>()

    fun sanitizeScopeId(scopeId: String): String {
        return scopeId
            .replace(Regex("[^a-zA-Z0-9_-]"), "")
            .take(40)
            .ifBlank { "media" }
    }

    fun getOrCreatePersistentMasterKey(context: Context): ByteArray = synchronized(keyLock) {
        val appCtx = context.applicationContext ?: context
        val prefs = FailClosedEncryptedPrefs.open(appCtx, MEDIA_CACHE_PREFS)
        val existingB64 = prefs.getString(KEY_MEDIA_ROOT_B64, null)
        if (!existingB64.isNullOrBlank()) {
            val decoded = runCatching { Base64.getDecoder().decode(existingB64) }.getOrNull()
            if (decoded != null && decoded.size == KEY_BYTES) {
                return decoded
            }
            decoded?.let { SecureZeroizer.wipe(it) }
        }
        val fresh = ByteArray(KEY_BYTES).also { rng.nextBytes(it) }
        val encoded = Base64.getEncoder().encodeToString(fresh)
        prefs.edit().putString(KEY_MEDIA_ROOT_B64, encoded).commit()
        return fresh
    }

    fun readPersistentMasterKeyIfPresent(context: Context): ByteArray? = synchronized(keyLock) {
        val appCtx = context.applicationContext ?: context
        val prefs = runCatching { FailClosedEncryptedPrefs.open(appCtx, MEDIA_CACHE_PREFS) }.getOrNull()
            ?: return null
        val existingB64 = prefs.getString(KEY_MEDIA_ROOT_B64, null) ?: return null
        val decoded = runCatching { Base64.getDecoder().decode(existingB64) }.getOrNull() ?: return null
        if (decoded.size == KEY_BYTES) return decoded
        SecureZeroizer.wipe(decoded)
        return null
    }

    fun getOrCreateVolatileKey(scopeId: String): ByteArray {
        val norm = sanitizeScopeId(scopeId)
        val existing = volatileKeys[norm]
        if (existing != null && existing.size == KEY_BYTES) {
            return existing.copyOf()
        }
        val fresh = ByteArray(KEY_BYTES).also { rng.nextBytes(it) }
        val prior = volatileKeys.putIfAbsent(norm, fresh)
        return if (prior != null) {
            SecureZeroizer.wipe(fresh)
            prior.copyOf()
        } else {
            fresh.copyOf()
        }
    }

    fun readVolatileKeyIfPresent(scopeId: String): ByteArray? {
        val norm = sanitizeScopeId(scopeId)
        return volatileKeys[norm]?.copyOf()
    }

    fun burnVolatileKey(scopeId: String) {
        if (scopeId.isBlank()) return
        val norm = sanitizeScopeId(scopeId)
        volatileKeys.remove(norm)?.let { SecureZeroizer.wipe(it) }
    }

    fun purgeAllKeys(context: Context) {
        val appCtx = context.applicationContext ?: context
        synchronized(keyLock) {
            runCatching {
                FailClosedEncryptedPrefs.open(appCtx, MEDIA_CACHE_PREFS)
                    .edit()
                    .remove(KEY_MEDIA_ROOT_B64)
                    .commit()
            }
        }
        val snapshotKeys = volatileKeys.keys.toList()
        for (k in snapshotKeys) {
            volatileKeys.remove(k)?.let { SecureZeroizer.wipe(it) }
        }
    }

    fun resolveKeyForFile(
        context: Context,
        scopeId: String,
        isVolatile: Boolean,
        createIfMissing: Boolean
    ): ByteArray? {
        return if (isVolatile) {
            if (createIfMissing) getOrCreateVolatileKey(scopeId) else readVolatileKeyIfPresent(scopeId)
        } else {
            if (createIfMissing) getOrCreatePersistentMasterKey(context) else readPersistentMasterKeyIfPresent(context)
        }
    }

    internal data class LqmHeader(
        val fileSalt: ByteArray,
        val totalPlainBytes: Long,
        val blockPlainSize: Int
    ) {
        val totalBlocks: Int
            get() = ((totalPlainBytes + blockPlainSize.toLong() - 1L) / blockPlainSize.toLong()).toInt().coerceAtLeast(1)

        val expectedFileLength: Long
            get() = HEADER_BYTES.toLong() + totalPlainBytes + totalBlocks.toLong() * TAG_BYTES.toLong()
    }

    internal fun isEncryptedLqmFile(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() < HEADER_BYTES + TAG_BYTES + 1L) return false
        return try {
            val magic = ByteArray(4)
            FileInputStream(file).use { fis ->
                if (fis.read(magic) != 4) return false
            }
            magic.contentEquals(MAGIC)
        } catch (_: Throwable) {
            false
        }
    }

    fun isHealthyLqmFile(file: File): Boolean {
        if (!file.exists() || !file.isFile) return false
        val len = file.length()
        if (len < HEADER_BYTES + TAG_BYTES + 1L) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val hdr = readAndValidateHeader(raf) ?: return false
                len == hdr.expectedFileLength
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun readPlainLength(file: File): Long {
        if (!file.exists() || !file.isFile) return -1L
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val hdr = readAndValidateHeader(raf)
                hdr?.totalPlainBytes ?: if (file.name.endsWith(".lqm", ignoreCase = true)) -1L else file.length()
            }
        } catch (_: Throwable) {
            -1L
        }
    }

    internal fun validatePartialResumeFile(
        partFile: File,
        expectedTotalPlainBytes: Long,
        completedPlainPrefixBytes: Long
    ): Boolean {
        if (!partFile.exists() || !partFile.isFile) return false
        if (completedPlainPrefixBytes <= 0L || completedPlainPrefixBytes % BLOCK_PLAIN_BYTES != 0L) return false
        if (expectedTotalPlainBytes !in 1L..MAX_CACHE_FILE_BYTES) return false
        return try {
            RandomAccessFile(partFile, "r").use { raf ->
                val hdr = readAndValidateHeader(raf) ?: return false
                if (hdr.totalPlainBytes != expectedTotalPlainBytes || hdr.blockPlainSize != BLOCK_PLAIN_BYTES) {
                    return false
                }
                val completedBlocks = (completedPlainPrefixBytes / BLOCK_PLAIN_BYTES.toLong()).toLong()
                val expectedLen = HEADER_BYTES.toLong() + completedBlocks * CIPHER_BLOCK_STRIDE.toLong()
                partFile.length() == expectedLen
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun encryptBytesToLqmFile(
        masterKey32: ByteArray,
        scopeId: String,
        plainBytes: ByteArray,
        destFile: File
    ) {
        require(plainBytes.isNotEmpty() && plainBytes.size.toLong() <= MAX_CACHE_FILE_BYTES) {
            "Plaintext payload size out of bounds"
        }
        plainBytes.inputStream().use { input ->
            encryptStreamToLqmFile(
                masterKey32 = masterKey32,
                scopeId = scopeId,
                input = input,
                totalPlainBytes = plainBytes.size.toLong(),
                destFile = destFile
            )
        }
    }

    fun encryptFileToLqmFile(
        masterKey32: ByteArray,
        scopeId: String,
        srcPlainFile: File,
        destFile: File
    ) {
        val total = srcPlainFile.length()
        require(total in 1L..MAX_CACHE_FILE_BYTES) { "Source file size out of bounds: $total" }
        FileInputStream(srcPlainFile).use { input ->
            encryptStreamToLqmFile(
                masterKey32 = masterKey32,
                scopeId = scopeId,
                input = input,
                totalPlainBytes = total,
                destFile = destFile
            )
        }
    }

    fun encryptStreamToLqmFile(
        masterKey32: ByteArray,
        scopeId: String,
        input: InputStream,
        totalPlainBytes: Long,
        destFile: File
    ) {
        require(masterKey32.size == KEY_BYTES) { "Master key must be 32 bytes" }
        require(totalPlainBytes in 1L..MAX_CACHE_FILE_BYTES) { "Invalid plaintext byte length: $totalPlainBytes" }
        destFile.parentFile?.mkdirs()
        val tmpFile = File(destFile.parentFile, "${destFile.name}.${java.util.UUID.randomUUID().toString().take(8)}.tmp")
        val buf = ByteArray(BLOCK_PLAIN_BYTES)
        var writer: LqmStreamWriter? = null
        try {
            writer = LqmStreamWriter(
                targetFile = tmpFile,
                scopeId = scopeId,
                totalPlainBytes = totalPlainBytes,
                masterKey32 = masterKey32,
                resumeFromPlainOffset = 0L
            )
            var remaining = totalPlainBytes
            while (remaining > 0L) {
                val want = minOf(buf.size.toLong(), remaining).toInt()
                val n = input.read(buf, 0, want)
                if (n == -1) throw IOException("Unexpected EOF while encrypting cache stream")
                writer.writePlainSlice(buf, 0, n)
                remaining -= n.toLong()
            }
            writer.finishAndVerifyComplete()
            writer.close()
            writer = null

            if (destFile.exists()) {
                overwriteAndDeleteFile(destFile)
            }
            if (!tmpFile.renameTo(destFile)) {
                copyRawFile(tmpFile, destFile)
                overwriteAndDeleteFile(tmpFile)
            }
        } catch (t: Throwable) {
            try { writer?.close() } catch (_: Exception) {}
            overwriteAndDeleteFile(tmpFile)
            throw t
        } finally {
            SecureZeroizer.wipe(buf)
        }
    }

    fun rekeyLqmFile(
        srcFile: File,
        srcScopeId: String,
        srcMasterKey32: ByteArray,
        destFile: File,
        destScopeId: String,
        destMasterKey32: ByteArray
    ) {
        openRandomReader(srcFile, srcScopeId, srcMasterKey32).use { reader ->
            val plainSize = reader.totalPlainBytes
            destFile.parentFile?.mkdirs()
            val tmpFile = File(destFile.parentFile, "${destFile.name}.${java.util.UUID.randomUUID().toString().take(8)}.tmp")
            val buf = ByteArray(BLOCK_PLAIN_BYTES)
            var writer: LqmStreamWriter? = null
            try {
                writer = LqmStreamWriter(
                    targetFile = tmpFile,
                    scopeId = destScopeId,
                    totalPlainBytes = plainSize,
                    masterKey32 = destMasterKey32,
                    resumeFromPlainOffset = 0L
                )
                var pos = 0L
                while (pos < plainSize) {
                    val toRead = minOf(buf.size.toLong(), plainSize - pos).toInt()
                    val n = reader.readAt(pos, buf, 0, toRead)
                    if (n <= 0) throw IOException("Unexpected EOF rekeying cache")
                    writer.writePlainSlice(buf, 0, n)
                    pos += n.toLong()
                }
                writer.finishAndVerifyComplete()
                writer.close()
                writer = null

                if (destFile.exists()) {
                    overwriteAndDeleteFile(destFile)
                }
                if (!tmpFile.renameTo(destFile)) {
                    copyRawFile(tmpFile, destFile)
                    overwriteAndDeleteFile(tmpFile)
                }
            } catch (t: Throwable) {
                try { writer?.close() } catch (_: Exception) {}
                overwriteAndDeleteFile(tmpFile)
                throw t
            } finally {
                SecureZeroizer.wipe(buf)
            }
        }
    }

    fun decryptFileToPlainFile(
        srcLqmFile: File,
        scopeId: String,
        masterKey32: ByteArray,
        destPlainFile: File
    ) {
        destPlainFile.parentFile?.mkdirs()
        val tmpOut = File(destPlainFile.parentFile, "${destPlainFile.name}.${java.util.UUID.randomUUID().toString().take(8)}.tmp")
        val buf = ByteArray(BLOCK_PLAIN_BYTES)
        try {
            openRandomReader(srcLqmFile, scopeId, masterKey32).use { reader ->
                java.io.FileOutputStream(tmpOut).use { fos ->
                    var pos = 0L
                    val total = reader.totalPlainBytes
                    while (pos < total) {
                        val toRead = minOf(buf.size.toLong(), total - pos).toInt()
                        val n = reader.readAt(pos, buf, 0, toRead)
                        if (n <= 0) throw IOException("Unexpected EOF exporting media")
                        fos.write(buf, 0, n)
                        pos += n.toLong()
                    }
                    fos.flush()
                }
            }
            if (destPlainFile.exists()) overwriteAndDeleteFile(destPlainFile)
            if (!tmpOut.renameTo(destPlainFile)) {
                copyRawFile(tmpOut, destPlainFile)
                overwriteAndDeleteFile(tmpOut)
            }
        } catch (t: Throwable) {
            overwriteAndDeleteFile(tmpOut)
            throw t
        } finally {
            SecureZeroizer.wipe(buf)
        }
    }

    fun decryptFileToBytes(
        srcLqmFile: File,
        scopeId: String,
        masterKey32: ByteArray
    ): ByteArray {
        openRandomReader(srcLqmFile, scopeId, masterKey32).use { reader ->
            val total = reader.totalPlainBytes
            require(total in 1L..33_554_432L) { "File too large to load fully into memory: $total" }
            val out = ByteArray(total.toInt())
            var pos = 0
            while (pos < out.size) {
                val n = reader.readAt(pos.toLong(), out, pos, out.size - pos)
                if (n <= 0) throw IOException("Unexpected EOF reading encrypted media")
                pos += n
            }
            return out
        }
    }

    fun openDecryptedInputStream(
        srcLqmFile: File,
        scopeId: String,
        masterKey32: ByteArray
    ): InputStream {
        val reader = openRandomReader(srcLqmFile, scopeId, masterKey32)
        return object : InputStream() {
            private var cursor = 0L
            private val oneByte = ByteArray(1)

            override fun read(): Int {
                val n = read(oneByte, 0, 1)
                return if (n == -1) -1 else (oneByte[0].toInt() and 0xFF)
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                val n = reader.readAt(cursor, b, off, len)
                if (n > 0) cursor += n.toLong()
                return n
            }

            override fun available(): Int {
                return (reader.totalPlainBytes - cursor).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
            }

            override fun close() {
                SecureZeroizer.wipe(oneByte)
                reader.close()
            }
        }
    }

    fun openMediaDataSource(
        context: Context,
        file: File,
        scopeId: String,
        isVolatile: Boolean
    ): MediaDataSource? {
        if (!isEncryptedLqmFile(file)) return null
        val key = resolveKeyForFile(context, scopeId, isVolatile, createIfMissing = false) ?: return null
        return try {
            val reader = openRandomReader(file, scopeId, key)
            LqmMediaDataSource(reader)
        } catch (_: Throwable) {
            null
        } finally {
            SecureZeroizer.wipe(key)
        }
    }

    fun openDecryptedPdfFileDescriptor(
        context: Context,
        file: File,
        scopeId: String,
        isVolatile: Boolean
    ): Pair<ParcelFileDescriptor, Closeable>? {
        val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager ?: return null
        val key = resolveKeyForFile(context, scopeId, isVolatile, createIfMissing = false) ?: return null
        val reader = try {
            openRandomReader(file, scopeId, key)
        } catch (t: Throwable) {
            SecureZeroizer.wipe(key)
            return null
        } finally {
            SecureZeroizer.wipe(key)
        }

        val thread = HandlerThread("lithoq-pdf-fuse").apply { start() }
        val handler = Handler(thread.looper)
        val callback = object : ProxyFileDescriptorCallback() {
            override fun onGetSize(): Long = reader.totalPlainBytes

            override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                if (size <= 0) return 0
                return try {
                    val n = reader.readAt(offset, data, 0, minOf(size, data.size))
                    if (n < 0) 0 else n
                } catch (_: Throwable) {
                    throw ErrnoException("onRead", OsConstants.EIO)
                }
            }

            override fun onRelease() {
                reader.close()
                thread.quitSafely()
            }
        }

        return try {
            val pfd = sm.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, callback, handler)
            val cleanup = Closeable {
                try { reader.close() } catch (_: Exception) {}
                try { thread.quitSafely() } catch (_: Exception) {}
            }
            pfd to cleanup
        } catch (_: Throwable) {
            reader.close()
            thread.quitSafely()
            null
        }
    }

    fun openRandomReader(
        file: File,
        scopeId: String,
        masterKey32: ByteArray
    ): RandomReader {
        require(masterKey32.size == KEY_BYTES) { "Master key must be 32 bytes" }
        val raf = RandomAccessFile(file, "r")
        return try {
            val hdr = readAndValidateHeader(raf) ?: throw IOException("Invalid encrypted media header")
            if (file.length() != hdr.expectedFileLength) {
                throw IOException("Encrypted media cache length mismatch")
            }
            val fileKey = deriveFileKey(masterKey32, hdr.fileSalt, scopeId)
            RandomReader(raf, hdr, scopeId, fileKey)
        } catch (t: Throwable) {
            try { raf.close() } catch (_: Exception) {}
            throw t
        }
    }

    private class LqmMediaDataSource(
        private val reader: RandomReader
    ) : MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            return reader.readAt(position, buffer, offset, size)
        }

        override fun getSize(): Long = reader.totalPlainBytes

        override fun close() {
            reader.close()
        }
    }

    /**
     * Thread-safe, O(1)-seekable block reader that authenticates each 64 KB AES-GCM block
     * on demand and wipes its single-block buffer and file subkey on close.
     */
    class RandomReader internal constructor(
        private val raf: RandomAccessFile,
        private val header: LqmHeader,
        scopeId: String,
        private val fileKey: ByteArray
    ) : Closeable {
        val totalPlainBytes: Long get() = header.totalPlainBytes
        private val cleanScope = sanitizeScopeId(scopeId)
        private val lock = Any()
        private var cachedBlockIndex = -1
        private var cachedBlockPlain: ByteArray? = null
        @Volatile
        private var closed = false

        fun readAt(position: Long, outBuffer: ByteArray, outOffset: Int, requestedSize: Int): Int {
            if (closed) throw IOException("Reader closed")
            if (position < 0L) return -1
            if (position >= header.totalPlainBytes) return -1
            if (requestedSize <= 0 || outOffset < 0 || outOffset >= outBuffer.size) return 0

            val maxAvailable = minOf(
                requestedSize.toLong(),
                (outBuffer.size - outOffset).toLong(),
                header.totalPlainBytes - position
            ).toInt()
            if (maxAvailable <= 0) return 0

            synchronized(lock) {
                if (closed) throw IOException("Reader closed")
                var totalCopied = 0
                var cursor = position
                while (totalCopied < maxAvailable) {
                    val blockIndex = (cursor / header.blockPlainSize.toLong()).toInt()
                    val inBlockOffset = (cursor % header.blockPlainSize.toLong()).toInt()
                    val blockPlain = ensureBlockDecrypted(blockIndex)
                    val availInBlock = blockPlain.size - inBlockOffset
                    val toCopy = minOf(maxAvailable - totalCopied, availInBlock)
                    if (toCopy <= 0) break
                    System.arraycopy(blockPlain, inBlockOffset, outBuffer, outOffset + totalCopied, toCopy)
                    totalCopied += toCopy
                    cursor += toCopy.toLong()
                }
                return totalCopied
            }
        }

        private fun ensureBlockDecrypted(blockIndex: Int): ByteArray {
            val cached = cachedBlockPlain
            if (cachedBlockIndex == blockIndex && cached != null) {
                return cached
            }
            val blockSize = header.blockPlainSize
            val totalBlocks = header.totalBlocks
            val isLast = blockIndex == totalBlocks - 1
            val expectedPlainLen = if (isLast) {
                val rem = (header.totalPlainBytes % blockSize.toLong()).toInt()
                if (rem == 0) blockSize else rem
            } else {
                blockSize
            }
            val cipherOffset = HEADER_BYTES.toLong() + blockIndex.toLong() * CIPHER_BLOCK_STRIDE.toLong()
            val cipherLen = expectedPlainLen + TAG_BYTES
            val cipherBuf = ByteArray(cipherLen)
            val iv = deriveBlockIv(header.fileSalt, blockIndex, isLast)
            try {
                raf.seek(cipherOffset)
                var readDone = 0
                while (readDone < cipherLen) {
                    val n = raf.read(cipherBuf, readDone, cipherLen - readDone)
                    if (n == -1) throw IOException("Truncated encrypted media block $blockIndex")
                    readDone += n
                }
                val aad = buildBlockAad(cleanScope, blockIndex, isLast, expectedPlainLen)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(fileKey, "AES"), GCMParameterSpec(TAG_BITS, iv))
                cipher.updateAAD(aad)
                val plain = cipher.doFinal(cipherBuf)
                if (plain.size != expectedPlainLen) {
                    SecureZeroizer.wipe(plain)
                    throw IOException("Decrypted block length mismatch")
                }
                cachedBlockPlain?.let { SecureZeroizer.wipe(it) }
                cachedBlockIndex = blockIndex
                cachedBlockPlain = plain
                return plain
            } finally {
                SecureZeroizer.wipe(cipherBuf)
                SecureZeroizer.wipe(iv)
            }
        }

        override fun close() {
            synchronized(lock) {
                if (closed) return
                closed = true
                cachedBlockPlain?.let { SecureZeroizer.wipe(it) }
                cachedBlockPlain = null
                cachedBlockIndex = -1
                SecureZeroizer.wipe(fileKey)
                try { raf.close() } catch (_: Exception) {}
            }
        }
    }

    /**
     * Streaming 64 KB block AES-256-GCM writer supporting resumable chunk-aligned appends (`dl_part`).
     */
    class LqmStreamWriter(
        private val targetFile: File,
        scopeId: String,
        private val totalPlainBytes: Long,
        masterKey32: ByteArray,
        resumeFromPlainOffset: Long = 0L
    ) : Closeable {
        private val cleanScope = sanitizeScopeId(scopeId)
        private val raf: RandomAccessFile
        private val fileSalt: ByteArray
        private val fileKey: ByteArray
        private val stagingBuf = ByteArray(BLOCK_PLAIN_BYTES)
        private var stagingLen = 0
        private var currentBlockIndex: Int
        private var totalPlainWritten: Long
        private var closed = false

        init {
            require(masterKey32.size == KEY_BYTES) { "Master key must be 32 bytes" }
            require(totalPlainBytes in 1L..MAX_CACHE_FILE_BYTES) { "Invalid totalPlainBytes" }
            require(resumeFromPlainOffset >= 0L && resumeFromPlainOffset <= totalPlainBytes) {
                "Invalid resume offset"
            }
            targetFile.parentFile?.mkdirs()

            if (resumeFromPlainOffset > 0L) {
                require(resumeFromPlainOffset % BLOCK_PLAIN_BYTES.toLong() == 0L) {
                    "Resume offset must align cleanly to 64 KB LQM block boundary"
                }
                val r = RandomAccessFile(targetFile, "rw")
                val hdr = readAndValidateHeader(r)
                    ?: throw IOException("Corrupt LQM resume header")
                if (hdr.totalPlainBytes != totalPlainBytes || hdr.blockPlainSize != BLOCK_PLAIN_BYTES) {
                    r.close()
                    throw IOException("Mismatched LQM resume metadata")
                }
                val blockIdx = (resumeFromPlainOffset / BLOCK_PLAIN_BYTES.toLong()).toInt()
                val seekPos = HEADER_BYTES.toLong() + blockIdx.toLong() * CIPHER_BLOCK_STRIDE.toLong()
                if (r.length() < seekPos) {
                    r.close()
                    throw IOException("LQM resume file shorter than checkpoint")
                }
                r.setLength(seekPos)
                r.seek(seekPos)
                raf = r
                fileSalt = hdr.fileSalt
                fileKey = deriveFileKey(masterKey32, fileSalt, cleanScope)
                currentBlockIndex = blockIdx
                totalPlainWritten = resumeFromPlainOffset
            } else {
                val r = RandomAccessFile(targetFile, "rw")
                r.setLength(0L)
                val salt = ByteArray(SALT_BYTES).also { rng.nextBytes(it) }
                writeHeader(r, salt, totalPlainBytes, BLOCK_PLAIN_BYTES)
                raf = r
                fileSalt = salt
                fileKey = deriveFileKey(masterKey32, salt, cleanScope)
                currentBlockIndex = 0
                totalPlainWritten = 0L
            }
        }

        fun writePlainSlice(input: ByteArray, offset: Int, length: Int) {
            if (closed) throw IOException("Writer closed")
            if (length <= 0) return
            if (totalPlainWritten + length.toLong() > totalPlainBytes) {
                throw IOException("Write exceeds declared plaintext length")
            }

            var srcPos = offset
            var remaining = length
            while (remaining > 0) {
                val room = BLOCK_PLAIN_BYTES - stagingLen
                val take = minOf(room, remaining)
                System.arraycopy(input, srcPos, stagingBuf, stagingLen, take)
                stagingLen += take
                srcPos += take
                remaining -= take
                totalPlainWritten += take.toLong()

                val isAtEof = totalPlainWritten == totalPlainBytes
                if (stagingLen == BLOCK_PLAIN_BYTES || isAtEof) {
                    flushStagingBlock(isLast = isAtEof)
                }
            }
        }

        private fun flushStagingBlock(isLast: Boolean) {
            if (stagingLen <= 0) return
            val plainLen = stagingLen
            val iv = deriveBlockIv(fileSalt, currentBlockIndex, isLast)
            try {
                val aad = buildBlockAad(cleanScope, currentBlockIndex, isLast, plainLen)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(fileKey, "AES"), GCMParameterSpec(TAG_BITS, iv))
                cipher.updateAAD(aad)
                val cipherBytes = cipher.doFinal(stagingBuf, 0, plainLen)
                try {
                    raf.write(cipherBytes)
                } finally {
                    SecureZeroizer.wipe(cipherBytes)
                }
                currentBlockIndex++
                stagingLen = 0
            } finally {
                SecureZeroizer.wipe(stagingBuf)
                SecureZeroizer.wipe(iv)
            }
        }

        fun syncCheckpoint() {
            if (!closed) {
                try { raf.fd.sync() } catch (_: Exception) {}
            }
        }

        fun finishAndVerifyComplete() {
            if (stagingLen > 0) {
                flushStagingBlock(isLast = totalPlainWritten == totalPlainBytes)
            }
            if (totalPlainWritten != totalPlainBytes) {
                throw IOException("Incomplete LQM stream: $totalPlainWritten != $totalPlainBytes")
            }
            syncCheckpoint()
        }

        override fun close() {
            if (closed) return
            closed = true
            SecureZeroizer.wipe(stagingBuf)
            SecureZeroizer.wipe(fileKey)
            SecureZeroizer.wipe(fileSalt)
            try { raf.close() } catch (_: Exception) {}
        }
    }

    private fun readAndValidateHeader(raf: RandomAccessFile): LqmHeader? {
        if (raf.length() < HEADER_BYTES.toLong()) return null
        val hdr = ByteArray(HEADER_BYTES)
        raf.seek(0L)
        var read = 0
        while (read < hdr.size) {
            val n = raf.read(hdr, read, hdr.size - read)
            if (n == -1) return null
            read += n
        }
        for (i in MAGIC.indices) {
            if (hdr[i] != MAGIC[i]) return null
        }
        val salt = hdr.copyOfRange(4, 4 + SALT_BYTES)
        val bb = ByteBuffer.wrap(hdr, 20, 12).order(ByteOrder.BIG_ENDIAN)
        val totalPlain = bb.long
        val blockSize = bb.int
        if (totalPlain !in 1L..MAX_CACHE_FILE_BYTES || blockSize != BLOCK_PLAIN_BYTES) {
            return null
        }
        return LqmHeader(salt, totalPlain, blockSize)
    }

    private fun writeHeader(
        raf: RandomAccessFile,
        salt: ByteArray,
        totalPlainBytes: Long,
        blockPlainSize: Int
    ) {
        val hdr = ByteArray(HEADER_BYTES)
        System.arraycopy(MAGIC, 0, hdr, 0, MAGIC.size)
        System.arraycopy(salt, 0, hdr, 4, SALT_BYTES)
        ByteBuffer.wrap(hdr, 20, 12).order(ByteOrder.BIG_ENDIAN)
            .putLong(totalPlainBytes)
            .putInt(blockPlainSize)
        raf.seek(0L)
        raf.write(hdr)
    }

    private fun deriveFileKey(masterKey32: ByteArray, salt16: ByteArray, scopeId: String): ByteArray {
        val prkMac = Mac.getInstance("HmacSHA256")
        prkMac.init(SecretKeySpec(salt16, "HmacSHA256"))
        val prk = prkMac.doFinal(masterKey32)
        val info = "LITHOQ_MEDIA_CACHE_V1|${sanitizeScopeId(scopeId)}".toByteArray(StandardCharsets.UTF_8)
        return try {
            val expMac = Mac.getInstance("HmacSHA256")
            expMac.init(SecretKeySpec(prk, "HmacSHA256"))
            expMac.update(info)
            expMac.update(byteArrayOf(0x01))
            expMac.doFinal()
        } finally {
            SecureZeroizer.wipe(prk)
        }
    }

    private fun deriveBlockIv(fileSalt: ByteArray, blockIndex: Int, isLast: Boolean): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update("LQM1_IV|".toByteArray(StandardCharsets.US_ASCII))
        md.update(fileSalt)
        md.update(ByteBuffer.allocate(5).order(ByteOrder.BIG_ENDIAN).putInt(blockIndex).put(if (isLast) 1 else 0).array())
        return md.digest().copyOf(IV_BYTES)
    }

    private fun buildBlockAad(cleanScope: String, blockIndex: Int, isLast: Boolean, plainLen: Int): ByteArray {
        return "LQM1|$cleanScope|$blockIndex|${if (isLast) 1 else 0}|$plainLen".toByteArray(StandardCharsets.UTF_8)
    }

    private fun copyRawFile(src: File, dst: File) {
        val buf = ByteArray(65_536)
        FileInputStream(src).use { input ->
            java.io.FileOutputStream(dst).use { output ->
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    output.write(buf, 0, n)
                }
                output.flush()
            }
        }
    }

    internal fun overwriteAndDeleteFile(file: File) {
        if (!file.exists()) return
        try {
            if (file.isFile) {
                val len = file.length()
                val overwriteBytes = minOf(len, 1_048_576L)
                if (overwriteBytes > 0L) {
                    val zeroBuf = ByteArray(65_536)
                    RandomAccessFile(file, "rw").use { raf ->
                        raf.seek(0L)
                        var rem = overwriteBytes
                        while (rem > 0L) {
                            val n = minOf(zeroBuf.size.toLong(), rem).toInt()
                            raf.write(zeroBuf, 0, n)
                            rem -= n
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            try { file.delete() } catch (_: Throwable) {}
        }
    }
}
