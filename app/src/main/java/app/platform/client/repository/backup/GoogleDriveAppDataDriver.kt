package app.platform.client.repository.backup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

class DriveUnauthorizedException(message: String) : SecurityException(message)
class DriveQuotaExceededException(message: String) : IllegalStateException(message)
class DriveBackupNotFoundForAccountException(message: String) : IllegalStateException(message)

/**
 * Direct OkHttp Google Drive v3 REST driver scoped to the hidden `appDataFolder`.
 * - Atomic create-new-file resumable uploads (never in-place PATCH overwrites).
 * - Non-PII SHA-256 `appProperties` tagging for wrong-account / missing-fileId lookup before OPRF.
 * - Validated resumable session URLs so OAuth tokens never leak off trusted hosts.
 */
class GoogleDriveAppDataDriver(
    private val httpClient: OkHttpClient = defaultDriveHttpClient(),
    private val driveApiBaseUrl: String = "https://www.googleapis.com",
    private val driveUploadBaseUrl: String = "https://www.googleapis.com"
) {

    data class DriveUploadResult(
        val fileId: String,
        val sizeBytes: Long
    )

    @Serializable
    private data class DriveCreateMetadataRequest(
        val name: String,
        val parents: List<String>,
        val mimeType: String,
        val appProperties: Map<String, String>
    )

    @Serializable
    internal data class DriveFileRecord(
        val id: String = "",
        val name: String = "",
        val size: String? = null,
        val appProperties: Map<String, String>? = null
    )

    @Serializable
    private data class DriveFileListResponse(
        val files: List<DriveFileRecord> = emptyList()
    )

    @Serializable
    private data class DriveAboutUser(
        val emailAddress: String? = null
    )

    @Serializable
    private data class DriveAboutResponse(
        val user: DriveAboutUser? = null
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun uploadSnapshot(
        accessToken: String,
        accountId: String,
        backupVersion: Long,
        blobBytes: ByteArray,
        onProgress: ((Long, Long) -> Unit)? = null
    ): DriveUploadResult = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank()) { "Google Drive access token is required." }
        require(blobBytes.isNotEmpty()) { "Backup ciphertext cannot be empty." }
        val corCtx = currentCoroutineContext()

        val cleanUploadBase = driveUploadBaseUrl.trimEnd('/')
        val metadataJson = json.encodeToString(
            DriveCreateMetadataRequest(
                name = "lithoq_chat_v$backupVersion.lqb3",
                parents = listOf("appDataFolder"),
                mimeType = "application/octet-stream",
                appProperties = mapOf(
                    "lithoqAccountHash" to accountTagHash(accountId),
                    "lithoqVersion" to backupVersion.toString(),
                    "lithoqFormat" to "LQB3"
                )
            )
        )

        val initReq = Request.Builder()
            .url("$cleanUploadBase/upload/drive/v3/files?uploadType=resumable&fields=id,size")
            .header("Authorization", "Bearer $accessToken")
            .header("X-Upload-Content-Type", "application/octet-stream")
            .header("X-Upload-Content-Length", blobBytes.size.toString())
            .post(metadataJson.toRequestBody("application/json; charset=UTF-8".toMediaType()))
            .build()

        val sessionUri = executeBackupHttpCall(httpClient, initReq) { resp, _ ->
            val errBody = if (!resp.isSuccessful) resp.body?.string().orEmpty() else ""
            throwIfDriveError(resp.code, errBody)
            val loc = resp.header("Location")?.trim()
                ?: throw IllegalStateException("Google Drive resumable upload did not return a Location URI.")
            validateSessionUri(loc)
        }

        val streamBody = streamingBackupRequestBody(
            blobBytes = blobBytes,
            mediaType = "application/octet-stream".toMediaType(),
            coroutineCtx = corCtx,
            onProgress = onProgress
        )
        val uploadReq = Request.Builder()
            .url(sessionUri)
            .header("Authorization", "Bearer $accessToken")
            .put(streamBody)
            .build()

        executeBackupHttpCall(httpClient, uploadReq) { resp, _ ->
            val body = resp.body?.string().orEmpty()
            throwIfDriveError(resp.code, body)
            val parsed = json.decodeFromString<DriveFileRecord>(body)
            val fileId = parsed.id.trim()
            if (fileId.isEmpty()) {
                throw IllegalStateException("Google Drive upload succeeded but returned an empty fileId.")
            }
            DriveUploadResult(fileId = fileId, sizeBytes = blobBytes.size.toLong())
        }
    }

    suspend fun downloadSnapshot(
        accessToken: String,
        accountId: String,
        preferredFileId: String?,
        expectedBackupVersion: Long,
        onProgress: ((Long, Long) -> Unit)? = null
    ): ByteArray = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank()) { "Google Drive access token is required." }
        val corCtx = currentCoroutineContext()

        val directId = preferredFileId?.trim()?.takeIf { it.isNotEmpty() }
        if (directId != null) {
            val directAttempt = fetchFileMedia(accessToken, directId, onProgress)
            if (directAttempt != null) {
                return@withContext directAttempt
            }
        }

        val candidates = listLithoqSnapshots(accessToken, accountId)
        val matched = selectSnapshotForVersion(candidates, expectedBackupVersion)
            ?: throw DriveBackupNotFoundForAccountException(
                if (candidates.isNotEmpty() && expectedBackupVersion > 0L) {
                    "This Google Drive account holds an older Lithoq snapshot but not backup v$expectedBackupVersion. Switch Google account to restore v$expectedBackupVersion."
                } else {
                    "No Lithoq backup found in this Google Drive account. Ensure you authorized the same Google account used during backup."
                }
            )

        fetchFileMedia(accessToken, matched.id, onProgress)
            ?: throw DriveBackupNotFoundForAccountException(
                "Backup file disappeared from Google Drive appDataFolder; check Google account selection."
            )
    }

    internal fun selectSnapshotForVersion(
        candidates: List<DriveFileRecord>,
        expectedBackupVersion: Long
    ): DriveFileRecord? {
        if (expectedBackupVersion <= 0L) return candidates.firstOrNull()
        return candidates.firstOrNull {
            it.appProperties?.get("lithoqVersion")?.toLongOrNull() == expectedBackupVersion
        }
    }

    /**
     * Deletes a single snapshot by its Drive `fileId`. Used during Phase-2 commit
     * rollback so only the uncommitted draft is removed and pre-existing healthy snapshots stay intact.
     */
    suspend fun deleteSnapshotById(
        accessToken: String,
        fileId: String
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanToken = accessToken.trim()
        val cleanId = fileId.trim()
        if (cleanToken.isEmpty() || cleanId.isEmpty()) return@withContext false
        deleteFileById(cleanToken, cleanId)
    }

    suspend fun deleteSnapshotsExcept(
        accessToken: String,
        accountId: String,
        keepFileId: String?
    ): Int = withContext(Dispatchers.IO) {
        if (accessToken.isBlank()) return@withContext 0
        val files = listLithoqSnapshots(accessToken, accountId)
        val cleanKeep = keepFileId?.trim()?.takeIf { it.isNotEmpty() }
        var deleted = 0
        for (file in files) {
            if (cleanKeep != null && file.id == cleanKeep) continue
            if (deleteFileById(accessToken, file.id)) {
                deleted++
            }
        }
        deleted
    }

    private fun listLithoqSnapshots(accessToken: String, accountId: String): List<DriveFileRecord> {
        val cleanBase = driveApiBaseUrl.trimEnd('/')
        val tagHash = accountTagHash(accountId)
        val query = "appProperties has { key='lithoqAccountHash' and value='$tagHash' }"
        val encodedQuery = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val fields = URLEncoder.encode("files(id,name,size,appProperties)", StandardCharsets.UTF_8.name())
        val orderBy = URLEncoder.encode("modifiedTime desc", StandardCharsets.UTF_8.name())
        val req = Request.Builder()
            .url("$cleanBase/drive/v3/files?spaces=appDataFolder&fields=$fields&orderBy=$orderBy&q=$encodedQuery")
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        return httpClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            throwIfDriveError(resp.code, body)
            json.decodeFromString<DriveFileListResponse>(body).files.filter { it.id.isNotBlank() }
        }
    }

    private suspend fun fetchFileMedia(
        accessToken: String,
        fileId: String,
        onProgress: ((Long, Long) -> Unit)?
    ): ByteArray? {
        val cleanBase = driveApiBaseUrl.trimEnd('/')
        val safeId = URLEncoder.encode(fileId.trim(), StandardCharsets.UTF_8.name())
        val req = Request.Builder()
            .url("$cleanBase/drive/v3/files/$safeId?alt=media")
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        return executeBackupHttpCall(httpClient, req) { resp, respCorCtx ->
            if (resp.code == 404) {
                return@executeBackupHttpCall null
            }
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string().orEmpty()
                throwIfDriveError(resp.code, errBody)
            }
            readBackupResponseWithProgress(resp, respCorCtx, onProgress = onProgress)
                ?: throw IllegalStateException("Google Drive returned an empty backup body.")
        }
    }

    /**
     * Fetches the currently authorized Google account email via Drive v3 `about.get` (allowed under
     * `drive.appdata` with zero extra OAuth scopes) and immediately masks it on-device (e.g.
     * `an***@gmail.com`) so raw Gmail PII never leaves the phone or hits identity-service.
     */
    suspend fun fetchMaskedAccountEmailHint(accessToken: String): String? = withContext(Dispatchers.IO) {
        if (accessToken.isBlank()) return@withContext null
        val cleanBase = driveApiBaseUrl.trimEnd('/')
        try {
            val req = Request.Builder()
                .url("$cleanBase/drive/v3/about?fields=user(emailAddress)")
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()
            executeBackupHttpCall(httpClient, req) { resp, _ ->
                if (!resp.isSuccessful) {
                    return@executeBackupHttpCall null
                }
                val rawBody = resp.body?.string().orEmpty()
                if (rawBody.isBlank()) return@executeBackupHttpCall null
                val parsed = json.decodeFromString<DriveAboutResponse>(rawBody)
                maskEmailAddress(parsed.user?.emailAddress)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    private fun deleteFileById(accessToken: String, fileId: String): Boolean {
        val cleanBase = driveApiBaseUrl.trimEnd('/')
        val safeId = URLEncoder.encode(fileId.trim(), StandardCharsets.UTF_8.name())
        val req = Request.Builder()
            .url("$cleanBase/drive/v3/files/$safeId")
            .header("Authorization", "Bearer $accessToken")
            .delete()
            .build()
        return httpClient.newCall(req).execute().use { resp ->
            if (resp.code == 404) return@use true
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string().orEmpty()
                throwIfDriveError(resp.code, errBody)
            }
            true
        }
    }

    private fun validateSessionUri(rawLocation: String): String {
        val parsed = rawLocation.toHttpUrlOrNull()
            ?: throw SecurityException("Invalid Google Drive upload session Location URL.")
        val baseParsed = driveUploadBaseUrl.toHttpUrlOrNull()
        val sameOriginAsBase = baseParsed != null
            && parsed.host.equals(baseParsed.host, ignoreCase = true)
            && parsed.scheme.equals(baseParsed.scheme, ignoreCase = true)
            && parsed.port == baseParsed.port
        val trustedGoogleHttps = parsed.isHttps
            && (parsed.host.equals("www.googleapis.com", ignoreCase = true)
                || parsed.host.endsWith(".googleapis.com", ignoreCase = true))
        if (!sameOriginAsBase && !trustedGoogleHttps) {
            throw SecurityException("Untrusted Google Drive upload redirect host: ${parsed.host}")
        }
        return parsed.toString()
    }

    private fun throwIfDriveError(code: Int, body: String) {
        if (code in 200..299) return
        if (code == 401) {
            throw DriveUnauthorizedException("Google Drive authorization expired; re-authenticating.")
        }
        if (code == 403 && body.contains("storageQuotaExceeded", ignoreCase = true)) {
            throw DriveQuotaExceededException("Google Drive storage quota is full. Free space or switch to Local .lqb3 File.")
        }
        if (code == 403 && body.contains("insufficient", ignoreCase = true)) {
            throw DriveUnauthorizedException("Google Drive appDataFolder permission needs re-authorization.")
        }
        throw IllegalStateException("Google Drive request failed (HTTP $code): ${body.take(180)}")
    }

    companion object {
        fun maskEmailAddress(rawEmail: String?): String? {
            if (rawEmail.isNullOrBlank()) return null
            val clean = rawEmail.trim().lowercase(Locale.ROOT)
            if (clean.length > 128 || clean.any { it.isWhitespace() || it.isISOControl() }) {
                return null
            }
            val atIdx = clean.indexOf('@')
            if (atIdx <= 0 || atIdx != clean.lastIndexOf('@') || atIdx >= clean.length - 3) {
                return null
            }
            val local = clean.substring(0, atIdx)
            val domain = clean.substring(atIdx + 1)
            if (domain.startsWith(".") || domain.endsWith(".") || !domain.contains(".")) {
                return null
            }
            val prefix = if (local.length >= 3) local.substring(0, 2) else local.substring(0, 1)
            return "$prefix***@$domain"
        }

        fun accountTagHash(accountId: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("LITHOQ_DRIVE_ACCT:${accountId.trim().uppercase()}".toByteArray(StandardCharsets.UTF_8))
            return digest.take(16).joinToString("") { "%02x".format(it) }
        }

        private fun defaultDriveHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
