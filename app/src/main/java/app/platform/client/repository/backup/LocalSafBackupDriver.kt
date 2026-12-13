package app.platform.client.repository.backup

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Storage Access Framework (SAF) driver for zero-cloud `.lqb3` backup export and import,
 * plus shared chunked transfer-progress & coroutine-cancellation helpers for all backup drivers.
 */
object LocalSafBackupDriver {

    internal const val MAX_SAF_BACKUP_BYTES = 128 * 1024 * 1024
    private const val STREAM_CHUNK_BYTES = 16 * 1024
    private val LQB3_MAGIC = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'B'.code.toByte(), '3'.code.toByte())

    fun suggestedFilename(backupVersion: Long): String =
        "lithoq_backup_v${backupVersion.coerceAtLeast(1L)}.lqb3"

    suspend fun writeLqb3ToUri(
        context: Context,
        uri: Uri,
        blobBytes: ByteArray,
        onProgress: ((Long, Long) -> Unit)? = null
    ): Result<Long> = withContext(Dispatchers.IO) {
        val corCtx = currentCoroutineContext()
        runCatching {
            require(blobBytes.size >= 46 + 29) { "Cannot write truncated LQB3 backup." }
            val total = blobBytes.size.toLong()
            context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                var offset = 0
                while (offset < blobBytes.size) {
                    if (corCtx[Job]?.isCancelled == true) throw CancellationException("Backup export cancelled.")
                    val chunk = minOf(STREAM_CHUNK_BYTES, blobBytes.size - offset)
                    out.write(blobBytes, offset, chunk)
                    offset += chunk
                    onProgress?.invoke(offset.toLong(), total)
                }
                out.flush()
            } ?: throw IllegalStateException("Unable to open chosen file destination for writing.")
            total
        }
    }

    suspend fun readLqb3FromUri(
        context: Context,
        uri: Uri,
        onProgress: ((Long, Long) -> Unit)? = null
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        val corCtx = currentCoroutineContext()
        runCatching {
            val expectedTotal = queryContentSize(context, uri)
            context.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(STREAM_CHUNK_BYTES)
                var total = 0L
                while (true) {
                    if (corCtx[Job]?.isCancelled == true) throw CancellationException("Backup import cancelled.")
                    val read = input.read(buf)
                    if (read == -1) break
                    total += read.toLong()
                    if (total > MAX_SAF_BACKUP_BYTES) {
                        throw SecurityException("Selected .lqb3 file exceeds maximum supported backup size.")
                    }
                    out.write(buf, 0, read)
                    onProgress?.invoke(total, maxOf(expectedTotal, total))
                }
                val bytes = out.toByteArray()
                require(bytes.size >= 46 + 29 && LQB3_MAGIC.indices.all { bytes[it] == LQB3_MAGIC[it] }) {
                    "Selected file is not a valid Lithoq LQB3 encrypted chat backup."
                }
                onProgress?.invoke(bytes.size.toLong(), bytes.size.toLong())
                bytes
            } ?: throw IllegalStateException("Unable to read selected .lqb3 backup file.")
        }
    }

    private fun queryContentSize(context: Context, uri: Uri): Long {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0 && cursor.moveToFirst() && !cursor.isNull(idx)) cursor.getLong(idx) else 0L
            } ?: 0L
        }.getOrDefault(0L)
    }
}

internal fun streamingBackupRequestBody(
    blobBytes: ByteArray,
    mediaType: MediaType,
    coroutineCtx: CoroutineContext,
    onProgress: ((Long, Long) -> Unit)? = null
): RequestBody = object : RequestBody() {
    override fun contentType(): MediaType = mediaType
    override fun contentLength(): Long = blobBytes.size.toLong()

    override fun writeTo(sink: BufferedSink) {
        val total = blobBytes.size.toLong()
        var offset = 0
        val chunkSize = 16 * 1024
        while (offset < blobBytes.size) {
            if (coroutineCtx[Job]?.isCancelled == true) {
                throw IOException("Backup upload cancelled by user.")
            }
            val len = minOf(chunkSize, blobBytes.size - offset)
            sink.write(blobBytes, offset, len)
            offset += len
            onProgress?.invoke(offset.toLong(), total)
        }
        sink.flush()
    }
}

internal suspend fun <T> executeBackupHttpCall(
    client: OkHttpClient,
    request: Request,
    block: (Response, CoroutineContext) -> T
): T = suspendCancellableCoroutine { cont ->
    val call = client.newCall(request)
    cont.invokeOnCancellation {
        call.cancel()
    }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) {
                cont.resumeWithException(e)
            }
        }

        override fun onResponse(call: Call, response: Response) {
            if (!cont.isActive) {
                response.close()
                return
            }
            try {
                val result = response.use { resp -> block(resp, cont.context) }
                if (cont.isActive) {
                    cont.resume(result)
                }
            } catch (t: Throwable) {
                if (cont.isActive) {
                    cont.resumeWithException(t)
                }
            }
        }
    })
}

internal fun readBackupResponseWithProgress(
    response: Response,
    coroutineCtx: CoroutineContext,
    maxBytes: Int = LocalSafBackupDriver.MAX_SAF_BACKUP_BYTES,
    onProgress: ((Long, Long) -> Unit)? = null
): ByteArray? {
    val body = response.body ?: return null
    val contentLength = body.contentLength().coerceAtLeast(0L)
    return body.byteStream().use { input ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var readTotal = 0L
        while (true) {
            if (coroutineCtx[Job]?.isCancelled == true) {
                throw CancellationException("Backup download cancelled by user.")
            }
            val read = input.read(buf)
            if (read == -1) break
            readTotal += read.toLong()
            if (readTotal > maxBytes) {
                throw SecurityException("Downloaded backup exceeds maximum supported size.")
            }
            out.write(buf, 0, read)
            onProgress?.invoke(readTotal, maxOf(contentLength, readTotal))
        }
        val bytes = out.toByteArray()
        onProgress?.invoke(bytes.size.toLong(), bytes.size.toLong())
        bytes
    }
}
