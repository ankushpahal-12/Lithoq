package app.platform.client.repository.backup

import app.platform.client.core.crypto.vault.BackupStoragePreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class WebDavUnauthorizedException(message: String) : SecurityException(message)
class WebDavQuotaExceededException(message: String) : IllegalStateException(message)
class WebDavNotFoundException(message: String) : IllegalStateException(message)

/**
 * BYO Self-Hosted WebDAV / Nextcloud / OwnCloud / NAS storage driver.
 * - Strictly enforces HTTPS (`android:usesCleartextTraffic="false"` compatibility) in production.
 * - Keeps credentials local on-device via Basic Auth over TLS without redirects (`followRedirects = false`).
 * - Stores sanitized versioned filenames (`lithoq_<hash>_v<N>.lqb3`) so older backups remain intact until server commit.
 */
class ByoWebDavDriver(
    private val httpClient: OkHttpClient = defaultWebDavClient(),
    private val allowInsecureHttpForTests: Boolean = false
) {

    data class WebDavUploadResult(
        val objectRef: String,
        val sizeBytes: Long
    )

    fun normalizeAndValidateServerUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim().trimEnd('/')
        val parsed = trimmed.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Enter a valid HTTPS WebDAV / Nextcloud folder URL.")
        if (!parsed.isHttps && !(allowInsecureHttpForTests && parsed.scheme == "http")) {
            throw SecurityException("WebDAV backup requires HTTPS (cleartext http:// is blocked).")
        }
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            throw IllegalArgumentException("Do not embed credentials inside the WebDAV URL; use the Username and App Password fields.")
        }
        if (parsed.encodedQuery != null) {
            throw IllegalArgumentException("WebDAV folder URL cannot include query parameters.")
        }
        return parsed.toString().trimEnd('/')
    }

    suspend fun uploadSnapshot(
        config: BackupStoragePreferences.WebDavConfig,
        accountId: String,
        backupVersion: Long,
        blobBytes: ByteArray,
        onProgress: ((Long, Long) -> Unit)? = null
    ): WebDavUploadResult = withContext(Dispatchers.IO) {
        require(blobBytes.isNotEmpty()) { "Backup ciphertext cannot be empty." }
        val corCtx = currentCoroutineContext()
        val baseUrl = normalizeAndValidateServerUrl(config.serverUrl)
        val objectRef = objectFilenameForVersion(accountId, backupVersion)
        val targetUrl = "$baseUrl/$objectRef"

        val streamBody = streamingBackupRequestBody(
            blobBytes = blobBytes,
            mediaType = "application/octet-stream".toMediaType(),
            coroutineCtx = corCtx,
            onProgress = onProgress
        )
        val req = Request.Builder()
            .url(targetUrl)
            .header("Authorization", Credentials.basic(config.username.trim(), config.appPassword, StandardCharsets.UTF_8))
            .put(streamBody)
            .build()

        executeBackupHttpCall(httpClient, req) { resp, _ ->
            val errBody = if (!resp.isSuccessful) resp.body?.string().orEmpty() else ""
            throwIfWebDavError(resp.code, errBody)
            WebDavUploadResult(objectRef = objectRef, sizeBytes = blobBytes.size.toLong())
        }
    }

    suspend fun downloadSnapshot(
        config: BackupStoragePreferences.WebDavConfig,
        accountId: String,
        preferredObjectRef: String?,
        expectedBackupVersion: Long,
        onProgress: ((Long, Long) -> Unit)? = null
    ): ByteArray = withContext(Dispatchers.IO) {
        val corCtx = currentCoroutineContext()
        val baseUrl = normalizeAndValidateServerUrl(config.serverUrl)
        val cleanRef = preferredObjectRef?.trim()?.takeIf { it.isNotEmpty() }
            ?: objectFilenameForVersion(accountId, expectedBackupVersion)
        require(cleanRef.matches(Regex("^[A-Za-z0-9._:-]{4,256}$"))) {
            "Unsafe WebDAV object reference rejected."
        }
        val targetUrl = "$baseUrl/$cleanRef"

        val req = Request.Builder()
            .url(targetUrl)
            .header("Authorization", Credentials.basic(config.username.trim(), config.appPassword, StandardCharsets.UTF_8))
            .get()
            .build()

        executeBackupHttpCall(httpClient, req) { resp, respCorCtx ->
            if (resp.code == 404) {
                throw WebDavNotFoundException("Backup file ($cleanRef) not found on your WebDAV folder.")
            }
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string().orEmpty()
                throwIfWebDavError(resp.code, errBody)
            }
            readBackupResponseWithProgress(resp, respCorCtx, onProgress = onProgress)
                ?: throw IllegalStateException("WebDAV server returned an empty backup body.")
        }
    }

    suspend fun deleteSnapshot(
        config: BackupStoragePreferences.WebDavConfig,
        objectRef: String?
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanRef = objectRef?.trim()?.takeIf { it.isNotEmpty() } ?: return@withContext false
        if (!cleanRef.matches(Regex("^[A-Za-z0-9._:-]{4,256}$"))) return@withContext false
        val baseUrl = normalizeAndValidateServerUrl(config.serverUrl)
        val req = Request.Builder()
            .url("$baseUrl/$cleanRef")
            .header("Authorization", Credentials.basic(config.username.trim(), config.appPassword, StandardCharsets.UTF_8))
            .delete()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (resp.code == 404) return@use true
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string().orEmpty()
                throwIfWebDavError(resp.code, errBody)
            }
            true
        }
    }

    private fun throwIfWebDavError(code: Int, body: String) {
        if (code in 200..299) return
        if (code == 401 || code == 403) {
            throw WebDavUnauthorizedException("WebDAV authentication failed (HTTP $code). Verify your username and app password.")
        }
        if (code == 507 || code == 413) {
            throw WebDavQuotaExceededException("WebDAV server storage quota exceeded (HTTP $code).")
        }
        throw IllegalStateException("WebDAV backup failed (HTTP $code): ${body.take(160)}")
    }

    companion object {
        fun objectFilenameForVersion(accountId: String, backupVersion: Long): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("LITHOQ_WEBDAV_ACCT:${accountId.trim().uppercase()}".toByteArray(StandardCharsets.UTF_8))
            val tag = digest.take(8).joinToString("") { "%02x".format(it) }
            return "lithoq_${tag}_v${backupVersion.coerceAtLeast(1L)}.lqb3"
        }

        private fun defaultWebDavClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
