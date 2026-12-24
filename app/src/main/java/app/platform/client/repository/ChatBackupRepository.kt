package app.platform.client.repository

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import app.platform.client.core.crypto.vault.BackupEnclaveOprfClient
import app.platform.client.core.crypto.vault.BackupStoragePreferences
import app.platform.client.core.crypto.vault.BackupStorageTarget
import app.platform.client.core.crypto.vault.ChatBackupCrypto
import app.platform.client.core.crypto.vault.HardwareSplitShareCustodyManager
import app.platform.client.core.database.dao.AccountDao
import app.platform.client.core.database.dao.ContactDao
import app.platform.client.core.database.dao.ContactRecord
import app.platform.client.core.database.dao.ConversationDao
import app.platform.client.core.database.dao.ConversationRecord
import app.platform.client.core.database.dao.GroupMemberDao
import app.platform.client.core.database.dao.IdentityKeyDao
import app.platform.client.core.database.dao.IdentityKeyRecord
import app.platform.client.core.database.dao.MessageDao
import app.platform.client.core.database.dao.MessageRecord
import app.platform.client.core.database.dao.PrekeyDao
import app.platform.client.core.database.dao.PrekeyRecord
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.database.polls.PollWireCodec
import app.platform.client.core.text.LithoqMentionMatcher
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.BackupOprfEvaluateRequest
import app.platform.client.core.network.api.ChatBackupManifestResponse
import app.platform.client.core.network.api.ChatBackupStatusResponse
import app.platform.client.core.network.api.ConfigureDuressPinRequest
import app.platform.client.core.network.api.DownloadChatBackupRequest
import app.platform.client.core.network.api.PrekeyInitRequest
import app.platform.client.core.network.api.RotateChatBackupPinRequest
import app.platform.client.core.network.api.ShredBackupVaultResponse
import app.platform.client.core.network.api.UploadChatBackupRequest
import app.platform.client.repository.backup.ByoWebDavDriver
import app.platform.client.repository.backup.DriveBackupNotFoundForAccountException
import app.platform.client.repository.backup.DriveQuotaExceededException
import app.platform.client.repository.backup.DriveUnauthorizedException
import app.platform.client.repository.backup.GoogleDriveAppDataDriver
import app.platform.client.repository.backup.GoogleDriveAuthManager
import app.platform.client.repository.backup.LocalSafBackupDriver
import app.platform.client.repository.backup.WebDavQuotaExceededException
import app.platform.client.repository.backup.WebDavUnauthorizedException
import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.crypto.pqc.MlKemEngine
import app.platform.client.core.crypto.prekey.PrekeyBundleGenerator
import net.zetetic.database.sqlcipher.SQLiteDatabase
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.core.session.SessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.Base64

data class ChatRestoreOutcome(
    val conversationsRestored: Int,
    val messagesRestored: Int,
    val contactsRestored: Int,
    val isDecoy: Boolean,
    val message: String
)

sealed class ChatBackupUploadOutcome {
    data class Success(val status: ChatBackupStatusResponse) : ChatBackupUploadOutcome()
    data class DriveConsentRequired(val pendingIntent: PendingIntent) : ChatBackupUploadOutcome()
    data class LocalFileDestinationRequired(val suggestedFilename: String) : ChatBackupUploadOutcome()
    data class WebDavConfigRequired(val reason: String? = null) : ChatBackupUploadOutcome()
    data class Failure(val message: String, val attentionCode: String? = null) : ChatBackupUploadOutcome()
}

sealed class RestorePreparationResult {
    data object ReadyInline : RestorePreparationResult()
    data object ReadyShreddedDuressOnly : RestorePreparationResult()
    data class ReadyExternal(
        val manifest: ChatBackupManifestResponse,
        val verifiedBlobBytes: ByteArray
    ) : RestorePreparationResult()
    data class DriveConsentRequired(
        val pendingIntent: PendingIntent,
        val manifest: ChatBackupManifestResponse
    ) : RestorePreparationResult()
    data class DriveAccountMismatchRequired(
        val manifest: ChatBackupManifestResponse,
        val message: String
    ) : RestorePreparationResult()
    data class LocalFilePickerRequired(
        val manifest: ChatBackupManifestResponse
    ) : RestorePreparationResult()
    data class WebDavCredentialsRequired(
        val manifest: ChatBackupManifestResponse,
        val message: String? = null
    ) : RestorePreparationResult()
    data class Failure(val message: String) : RestorePreparationResult()
}

class ChatBackupConsentRequiredException(val pendingIntent: PendingIntent) :
    IllegalStateException("Google Drive permission required before accessing backup.")

class ChatBackupDriveAccountMismatchException(
    val manifest: ChatBackupManifestResponse,
    message: String
) : IllegalStateException(message)

class ChatBackupLocalFileRequiredException(val manifest: ChatBackupManifestResponse) :
    IllegalStateException("Select your local .lqb3 backup file to continue.")

class ChatBackupWebDavCredentialsRequiredException(
    val manifest: ChatBackupManifestResponse,
    message: String
) : IllegalStateException(message)

/**
 * Coordinates Zero-Friction Custody (Hardware Enclave Split-Shares), User-Owned LQB3 Cloud Storage
 * (Google Drive appDataFolder, Local .lqb3 SAF & BYO WebDAV/Nextcloud), Pre-OPRF Restore Verification,
 * Silent Background Auto-Backup, and Duress PIN Shredding.
 */
class ChatBackupRepository(
    private val driveDriver: GoogleDriveAppDataDriver = GoogleDriveAppDataDriver(),
    private val webDavDriver: ByoWebDavDriver = ByoWebDavDriver()
) {

    fun isZeroFrictionCustodyArmed(context: Context): Boolean {
        val accountId = SessionManager.getInstance(context).getAccountId() ?: return false
        return HardwareSplitShareCustodyManager.isCustodyArmedLocally(context, accountId)
    }

    fun getSelectedStorageTarget(context: Context): BackupStorageTarget {
        val accountId = SessionManager.getInstance(context).getAccountId()
        return BackupStoragePreferences.getSelectedTarget(context, accountId)
    }

    suspend fun getChatBackupStatus(context: Context): NetworkResult<ChatBackupStatusResponse> =
        NetworkModule.execute(context) { api -> api.getEncryptedChatsStatus() }

    suspend fun getChatBackupManifest(context: Context): NetworkResult<ChatBackupManifestResponse> =
        NetworkModule.execute(context) { api -> api.getEncryptedChatsManifest() }

    fun isDriveConnected(context: Context): Boolean {
        val accountId = SessionManager.getInstance(context).getAccountId()
        return BackupStoragePreferences.isDriveConnected(context, accountId)
    }

    fun getDriveMaskedEmailHint(context: Context): String? {
        val accountId = SessionManager.getInstance(context).getAccountId()
        return BackupStoragePreferences.getDriveMaskedEmailHint(context, accountId)
    }

    suspend fun refreshDriveMaskedEmailHint(context: Context, accessToken: String): String? {
        val accountId = SessionManager.getInstance(context).getAccountId() ?: return null
        val hint = driveDriver.fetchMaskedAccountEmailHint(accessToken)
        BackupStoragePreferences.saveDriveMaskedEmailHint(context, accountId, hint)
        return hint
    }

    fun getSavedWebDavConfig(context: Context): BackupStoragePreferences.WebDavConfig? {
        val accountId = SessionManager.getInstance(context).getAccountId()
        return BackupStoragePreferences.getWebDavConfig(context, accountId)
    }

    fun saveWebDavConfig(context: Context, config: BackupStoragePreferences.WebDavConfig) {
        webDavDriver.normalizeAndValidateServerUrl(config.serverUrl)
        val accountId = SessionManager.getInstance(context).getAccountId() ?: return
        BackupStoragePreferences.saveWebDavConfig(context, accountId, config)
    }

    fun getBackupAttention(context: Context): BackupStoragePreferences.BackupAttentionState? {
        val accountId = SessionManager.getInstance(context).getAccountId()
        return BackupStoragePreferences.getBackupAttention(context, accountId)
    }

    suspend fun disconnectGoogleDrive(context: Context) {
        val accountId = SessionManager.getInstance(context).getAccountId()
        GoogleDriveAuthManager.revokeDriveAccess(context)
        if (!accountId.isNullOrBlank()) {
            BackupStoragePreferences.markDriveConnected(context, accountId, false)
            BackupStoragePreferences.clearBackupAttention(context)
        }
    }

    /**
     * Silent non-blocking zero-friction background sync triggered opportunistically after app startup.
     * Handles expired cached Drive tokens (401 clear+refresh) and surfaces non-intrusive quota/consent
     * badges in Settings without disrupting messaging or ever showing interactive OS prompts.
     */
    suspend fun silentZeroFrictionBackupSync(context: Context) {
        try {
            val sessionManager = SessionManager.getInstance(context)
            val accountId = sessionManager.getAccountId()?.takeIf { it.isNotBlank() } ?: return
            if (!HardwareSplitShareCustodyManager.isCustodyArmedLocally(context, accountId)) return

            val target = BackupStoragePreferences.getSelectedTarget(context, accountId)
            if (target == BackupStorageTarget.LOCAL_FILE || target == BackupStorageTarget.POSTGRES_INLINE) {
                return
            }

            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val dateCfg = BackupStoragePreferences.getDateRangeConfig(context, accountId)
            val dateValidation = BackupStoragePreferences.validateDateRange(dateCfg, target)
            if (!dateValidation.isValid) {
                BackupStoragePreferences.saveBackupAttention(
                    context,
                    accountId,
                    "INVALID_DATE_RANGE",
                    dateValidation.errorMessage ?: "Select a valid backup date range."
                )
                return
            }
            val (minTs, maxTs) = dateValidation.minTimestampMs to dateValidation.maxTimestampMs
            val msgCount = MessageDao(db).estimateBackupStatsInRange(minTs, maxTs).messageCount
            if (msgCount <= 0) return
            val narrowingCheck = BackupStoragePreferences.assessCloudHistoryNarrowing(
                target = target,
                hasActiveRemoteBackup = BackupStoragePreferences.getLastCloudRangeOption(context, accountId) != null,
                remoteMessageCount = 0,
                previousCloudRangeOption = BackupStoragePreferences.getLastCloudRangeOption(context, accountId),
                previousCloudSinceDate = BackupStoragePreferences.getLastCloudSinceDate(context, accountId),
                candidateConfig = dateCfg,
                estimatedFilteredMessageCount = msgCount
            )
            if (narrowingCheck.isNarrowing &&
                !BackupStoragePreferences.isCloudNarrowingConfirmed(context, accountId, dateCfg)
            ) {
                return
            }
            if (!BackupStoragePreferences.shouldRunSilentSync(context, accountId, msgCount)) return

            val silentToken = if (target == BackupStorageTarget.GOOGLE_DRIVE_APPDATA) {
                val t = GoogleDriveAuthManager.trySilentTokenOnly(context)
                if (t == null) {
                    BackupStoragePreferences.saveBackupAttention(
                        context,
                        accountId,
                        BackupStoragePreferences.CODE_DRIVE_CONSENT_REQUIRED,
                        "Google Drive authorization needed to resume automatic backups."
                    )
                    return
                }
                t
            } else {
                null
            }

            when (
                val out = armCustodyAndUploadEncryptedChatsWithTarget(
                    context = context,
                    pin6 = null,
                    targetProvider = target,
                    driveAccessToken = silentToken
                )
            ) {
                is ChatBackupUploadOutcome.Success -> {
                    BackupStoragePreferences.clearBackupAttention(context)
                    BackupStoragePreferences.recordSilentSyncCompleted(context, accountId, msgCount)
                }
                is ChatBackupUploadOutcome.DriveConsentRequired -> {
                    BackupStoragePreferences.saveBackupAttention(
                        context,
                        accountId,
                        BackupStoragePreferences.CODE_DRIVE_CONSENT_REQUIRED,
                        "Google Drive authorization needed to resume automatic backups."
                    )
                }
                is ChatBackupUploadOutcome.WebDavConfigRequired -> {
                    BackupStoragePreferences.saveBackupAttention(
                        context,
                        accountId,
                        BackupStoragePreferences.CODE_WEBDAV_AUTH_FAILED,
                        out.reason ?: "Enter HTTPS WebDAV credentials to resume automatic backups."
                    )
                }
                is ChatBackupUploadOutcome.Failure -> {
                    val code = out.attentionCode
                    if (code != null) {
                        BackupStoragePreferences.saveBackupAttention(context, accountId, code, out.message)
                    }
                }
                is ChatBackupUploadOutcome.LocalFileDestinationRequired -> Unit
            }
        } catch (_: Exception) {
        }
    }

    /**
     * Encrypts and uploads SQLCipher chats via two-phase commit:
     * Phase 1 writes the LQB3 archive to Google Drive `appDataFolder`, BYO WebDAV, or Local `.lqb3` SAF.
     * Phase 2 commits blind custody + ML-DSA-44 manifest metadata to `identity-service`.
     */
    suspend fun armCustodyAndUploadEncryptedChatsWithTarget(
        context: Context,
        pin6: String?,
        targetProvider: BackupStorageTarget? = null,
        driveAccessToken: String? = null,
        localExportUri: Uri? = null,
        webDavOverride: BackupStoragePreferences.WebDavConfig? = null,
        minTimestampMs: Long? = null,
        maxTimestampMs: Long? = null,
        applySavedDateRangeFilter: Boolean = true,
        existingChatBackupKeyOverride: ByteArray? = null,
        onProgress: ((stageLabel: String, currentBytes: Long, totalBytes: Long, percent: Int) -> Unit)? = null
    ): ChatBackupUploadOutcome = withContext(Dispatchers.Default) {
        var envelope: HardwareSplitShareCustodyManager.ArmedCustodyEnvelope? = null
        var oprfMaterial: BackupEnclaveOprfClient.OprfDerivedMaterials? = null
        var mldsaKeyPair: Pair<ByteArray, ByteArray>? = null
        try {
            val sessionManager = SessionManager.getInstance(context)
            val accountId = sessionManager.getAccountId()
                ?: return@withContext ChatBackupUploadOutcome.Failure(
                    "Please sign in before uploading encrypted chat backups."
                )
            val deviceId = sessionManager.getDeviceId().trim()
            if (deviceId.isEmpty()) {
                return@withContext ChatBackupUploadOutcome.Failure(
                    "Device identity is missing; cannot sign LQB3 backup manifest."
                )
            }

            val cleanedPin = pin6?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanedPin != null && !cleanedPin.matches(Regex("^[0-9]{6}$"))) {
                return@withContext ChatBackupUploadOutcome.Failure(
                    "Backup PIN must be strictly 6 numeric digits."
                )
            }

            val chosenTarget = (targetProvider ?: BackupStoragePreferences.getSelectedTarget(context, accountId))
                .let { if (it == BackupStorageTarget.POSTGRES_INLINE) BackupStorageTarget.GOOGLE_DRIVE_APPDATA else it }

            // Verify destination authorization/URI BEFORE arming split-shares or spending OPRF calls
            var activeDriveToken: String? = driveAccessToken?.takeIf { it.isNotBlank() }
            if (chosenTarget == BackupStorageTarget.GOOGLE_DRIVE_APPDATA && activeDriveToken == null) {
                when (val auth = GoogleDriveAuthManager.authorizeDriveAppData(context)) {
                    is GoogleDriveAuthManager.DriveAuthOutcome.Authorized -> {
                        activeDriveToken = auth.accessToken
                        BackupStoragePreferences.markDriveConnected(context, accountId, true)
                    }
                    is GoogleDriveAuthManager.DriveAuthOutcome.ResolutionRequired -> {
                        return@withContext ChatBackupUploadOutcome.DriveConsentRequired(auth.pendingIntent)
                    }
                    is GoogleDriveAuthManager.DriveAuthOutcome.Unavailable -> {
                        return@withContext ChatBackupUploadOutcome.Failure(auth.reason)
                    }
                }
            } else if (chosenTarget == BackupStorageTarget.GOOGLE_DRIVE_APPDATA && activeDriveToken != null) {
                BackupStoragePreferences.markDriveConnected(context, accountId, true)
            }

            var activeWebDavConfig: BackupStoragePreferences.WebDavConfig? = null
            if (chosenTarget == BackupStorageTarget.BYO_WEBDAV) {
                val candidate = webDavOverride ?: BackupStoragePreferences.getWebDavConfig(context, accountId)
                    ?: return@withContext ChatBackupUploadOutcome.WebDavConfigRequired(
                        "Configure your HTTPS WebDAV URL, username, and app password first."
                    )
                webDavDriver.normalizeAndValidateServerUrl(candidate.serverUrl)
                activeWebDavConfig = candidate
            }

            // Fetch server version state BEFORE touching OPRF or StrongBox split-shares
            val initialStatusRes = NetworkModule.execute(context) { api -> api.getEncryptedChatsStatus() }
            if (initialStatusRes is NetworkResult.Failure) {
                return@withContext ChatBackupUploadOutcome.Failure(initialStatusRes.message)
            }
            val serverVersion = (initialStatusRes as NetworkResult.Success).data.backupVersion.coerceAtLeast(0L)
            val localVersion = HardwareSplitShareCustodyManager.getLastCommittedBackupVersion(context, accountId)
            var targetVersion = maxOf(localVersion, serverVersion) + 1L

            if (chosenTarget == BackupStorageTarget.LOCAL_FILE && localExportUri == null) {
                return@withContext ChatBackupUploadOutcome.LocalFileDestinationRequired(
                    LocalSafBackupDriver.suggestedFilename(targetVersion)
                )
            }

            var authProofToSend: String? = null
            var scalarTicketToSend: String? = null

            envelope = if (cleanedPin != null) {
                val blinded = BackupEnclaveOprfClient.blindPin(
                    BackupEnclaveOprfClient.SCOPE_CHAT_BACKUP, accountId, cleanedPin
                )
                val evalRes = NetworkModule.execute(context) { api ->
                    BackupEnclaveOprfClient.evaluateWithPqcEnvelope(
                        context = context,
                        service = api,
                        accountId = accountId,
                        scope = BackupEnclaveOprfClient.SCOPE_CHAT_BACKUP,
                        purpose = "REGISTER",
                        blindedPointBase64 = blinded.blindedPointBase64
                    )
                }
                if (evalRes is NetworkResult.Failure) {
                    return@withContext ChatBackupUploadOutcome.Failure(evalRes.message)
                }
                val evalBody = (evalRes as NetworkResult.Success).data
                oprfMaterial = BackupEnclaveOprfClient.unblindPinChallenge(blinded, evalBody.evaluatedPointBase64)
                authProofToSend = oprfMaterial.authProofBase64
                scalarTicketToSend = evalBody.registrationScalarTicket
                HardwareSplitShareCustodyManager.armSplitShareCustody(
                    context = context,
                    accountId = accountId,
                    pin6 = cleanedPin,
                    existingChatBackupKey = existingChatBackupKeyOverride,
                    oprfHardeningSecret = oprfMaterial.keyWrapSecret
                )
            } else {
                HardwareSplitShareCustodyManager.reconstructZeroFrictionCustodyEnvelope(context, accountId)
                    ?: return@withContext ChatBackupUploadOutcome.Failure(
                        "Enter a 6-digit Backup PIN first to arm enclave split-share custody."
                    )
            }

            onProgress?.invoke("Encrypting & signing chats...", 0L, 0L, 5)
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val savedRangeConfig = if (applySavedDateRangeFilter && minTimestampMs == null && maxTimestampMs == null) {
                BackupStoragePreferences.getDateRangeConfig(context, accountId)
            } else {
                null
            }
            val resolvedBounds = if (savedRangeConfig != null) {
                BackupStoragePreferences.computeTimestampBounds(savedRangeConfig, chosenTarget)
            } else {
                minTimestampMs to maxTimestampMs
            }
            val (filterMinTs, filterMaxTs) = resolvedBounds
            val allConversations = ConversationDao(db).getAllConversations()
            val messages = MessageDao(db).getMessagesForBackupInRange(filterMinTs, filterMaxTs)
            val conversations = if (filterMinTs == null && filterMaxTs == null) {
                allConversations
            } else {
                val activeConvIds = messages.mapTo(HashSet()) { it.conversationId }
                allConversations.filter { it.conversationId in activeConvIds }
            }
            val contacts = ContactDao(db).getAllContacts()

            mldsaKeyPair = ensureAndGetDeviceMldsaKeys(context, db, forceServerSync = false)

            var finalOutcome: ChatBackupUploadOutcome? = null
            for (attempt in 0..1) {
                val activeMldsa = mldsaKeyPair!!
                val encrypted = ChatBackupCrypto.encryptChatArchiveBytes(
                    accountId = accountId,
                    conversations = conversations,
                    messages = messages,
                    contacts = contacts,
                    chatBackupKey = envelope.chatBackupKey,
                    backupVersion = targetVersion
                )
                val manifestTimestampMs = System.currentTimeMillis()
                val manifestSigB64 = ChatBackupCrypto.signManifestV3(
                    accountId = accountId,
                    backupVersion = encrypted.backupVersion,
                    formatVersion = encrypted.formatVersion,
                    epochNonceBase64 = encrypted.epochNonceBase64,
                    blobSha3_512Hex = encrypted.blobSha3_512,
                    conversationCount = encrypted.conversationCount,
                    messageCount = encrypted.messageCount,
                    signerDeviceId = deviceId,
                    manifestTimestampMs = manifestTimestampMs,
                    mldsaPrivateKey = activeMldsa.first,
                    mldsaPublicKey = activeMldsa.second,
                    storageProvider = chosenTarget.wireValue
                )

                var externalFileRef: String? = null
                var encryptedSizeBytes: Long = encrypted.blobBytes.size.toLong()
                var uploadedDriveFileId: String? = null
                var uploadedWebDavRef: String? = null
                var driveMaskedEmailHint: String? = null
                var commitSucceeded = false
                val progressReporter: (Long, Long) -> Unit = { written, total ->
                    val safeTotal = total.coerceAtLeast(1L)
                    val pct = 15 + ((written.coerceAtLeast(0L) * 73L) / safeTotal).toInt().coerceIn(0, 73)
                    val stage = when (chosenTarget) {
                        BackupStorageTarget.GOOGLE_DRIVE_APPDATA -> "Uploading to Google Drive..."
                        BackupStorageTarget.BYO_WEBDAV -> "Uploading to WebDAV..."
                        BackupStorageTarget.LOCAL_FILE -> "Writing local .lqb3 file..."
                        BackupStorageTarget.POSTGRES_INLINE -> "Uploading encrypted backup..."
                    }
                    onProgress?.invoke(stage, written, safeTotal, pct)
                }
                onProgress?.invoke("Starting transfer...", 0L, encryptedSizeBytes, 14)
                try {
                    when (chosenTarget) {
                        BackupStorageTarget.GOOGLE_DRIVE_APPDATA -> {
                            val token = activeDriveToken!!
                            val driveUpload = try {
                                driveDriver.uploadSnapshot(
                                    token,
                                    accountId,
                                    targetVersion,
                                    encrypted.blobBytes,
                                    onProgress = progressReporter
                                )
                            } catch (_: DriveUnauthorizedException) {
                                GoogleDriveAuthManager.clearCachedAccessToken(context, token)
                                when (val refreshed = GoogleDriveAuthManager.authorizeDriveAppData(context)) {
                                    is GoogleDriveAuthManager.DriveAuthOutcome.Authorized -> {
                                        activeDriveToken = refreshed.accessToken
                                        driveDriver.uploadSnapshot(
                                            refreshed.accessToken,
                                            accountId,
                                            targetVersion,
                                            encrypted.blobBytes,
                                            onProgress = progressReporter
                                        )
                                    }
                                    is GoogleDriveAuthManager.DriveAuthOutcome.ResolutionRequired -> {
                                        return@withContext ChatBackupUploadOutcome.DriveConsentRequired(refreshed.pendingIntent)
                                    }
                                    is GoogleDriveAuthManager.DriveAuthOutcome.Unavailable -> {
                                        return@withContext ChatBackupUploadOutcome.Failure(
                                            refreshed.reason,
                                            attentionCode = BackupStoragePreferences.CODE_DRIVE_CONSENT_REQUIRED
                                        )
                                    }
                                }
                            } catch (e: DriveQuotaExceededException) {
                                val msg = e.message ?: "Google Drive storage quota exceeded."
                                BackupStoragePreferences.saveBackupAttention(
                                    context,
                                    accountId,
                                    BackupStoragePreferences.CODE_DRIVE_QUOTA_EXCEEDED,
                                    msg
                                )
                                return@withContext ChatBackupUploadOutcome.Failure(
                                    msg,
                                    attentionCode = BackupStoragePreferences.CODE_DRIVE_QUOTA_EXCEEDED
                                )
                            }
                            uploadedDriveFileId = driveUpload.fileId
                            externalFileRef = driveUpload.fileId
                            encryptedSizeBytes = driveUpload.sizeBytes
                            val refreshedDriveHint = if (!driveAccessToken.isNullOrBlank()) {
                                driveDriver.fetchMaskedAccountEmailHint(activeDriveToken!!)?.also { hint ->
                                    BackupStoragePreferences.saveDriveMaskedEmailHint(context, accountId, hint)
                                } ?: BackupStoragePreferences.getDriveMaskedEmailHint(context, accountId)
                            } else {
                                BackupStoragePreferences.getDriveMaskedEmailHint(context, accountId)
                                    ?: driveDriver.fetchMaskedAccountEmailHint(activeDriveToken!!)?.also { hint ->
                                        BackupStoragePreferences.saveDriveMaskedEmailHint(context, accountId, hint)
                                    }
                            }
                            driveMaskedEmailHint = if (
                                BackupStoragePreferences.isSyncMaskedDriveEmailEnabled(context, accountId)
                            ) {
                                refreshedDriveHint
                            } else {
                                null
                            }
                        }
                        BackupStorageTarget.LOCAL_FILE -> {
                            val targetUri = localExportUri
                                ?: return@withContext ChatBackupUploadOutcome.LocalFileDestinationRequired(
                                    LocalSafBackupDriver.suggestedFilename(targetVersion)
                                )
                            val writeRes = LocalSafBackupDriver.writeLqb3ToUri(
                                context,
                                targetUri,
                                encrypted.blobBytes,
                                onProgress = progressReporter
                            )
                            val writtenBytes = writeRes.getOrElse { err ->
                                if (err is CancellationException) throw err
                                return@withContext ChatBackupUploadOutcome.Failure(
                                    err.message ?: "Failed saving local .lqb3 backup file."
                                )
                            }
                            externalFileRef = LocalSafBackupDriver.suggestedFilename(targetVersion)
                            encryptedSizeBytes = writtenBytes
                        }
                        BackupStorageTarget.BYO_WEBDAV -> {
                            val cfg = activeWebDavConfig!!
                            val davUpload = try {
                                webDavDriver.uploadSnapshot(
                                    cfg,
                                    accountId,
                                    targetVersion,
                                    encrypted.blobBytes,
                                    onProgress = progressReporter
                                )
                            } catch (e: WebDavUnauthorizedException) {
                                val msg = e.message ?: "WebDAV authentication failed."
                                BackupStoragePreferences.saveBackupAttention(
                                    context, accountId, BackupStoragePreferences.CODE_WEBDAV_AUTH_FAILED, msg
                                )
                                return@withContext ChatBackupUploadOutcome.WebDavConfigRequired(msg)
                            } catch (e: WebDavQuotaExceededException) {
                                val msg = e.message ?: "WebDAV server storage quota exceeded."
                                BackupStoragePreferences.saveBackupAttention(
                                    context, accountId, BackupStoragePreferences.CODE_WEBDAV_QUOTA_EXCEEDED, msg
                                )
                                return@withContext ChatBackupUploadOutcome.Failure(
                                    msg, attentionCode = BackupStoragePreferences.CODE_WEBDAV_QUOTA_EXCEEDED
                                )
                            }
                            uploadedWebDavRef = davUpload.objectRef
                            externalFileRef = davUpload.objectRef
                            encryptedSizeBytes = davUpload.sizeBytes
                        }
                        BackupStorageTarget.POSTGRES_INLINE -> Unit
                    }

                    onProgress?.invoke("Finalizing backup...", encryptedSizeBytes, encryptedSizeBytes, 92)

                    val uploadRes = NetworkModule.execute(context) { api ->
                        api.uploadEncryptedChats(
                            UploadChatBackupRequest(
                                pin = null,
                                encryptedChatBlobBase64 = if (chosenTarget == BackupStorageTarget.POSTGRES_INLINE) {
                                    Base64.getEncoder().encodeToString(encrypted.blobBytes)
                                } else {
                                    null
                                },
                                chatSaltBase64 = envelope.chatSaltBase64,
                                wrappedChatKeyBase64 = envelope.wrappedChatKeyBase64,
                                blobSha256 = encrypted.blobSha256,
                                conversationCount = encrypted.conversationCount,
                                messageCount = encrypted.messageCount,
                                vaultAuthProofBase64 = authProofToSend,
                                registrationScalarTicket = scalarTicketToSend,
                                kemCiphertextBase64 = envelope.kemCiphertextBase64,
                                formatVersion = encrypted.formatVersion,
                                targetBackupVersion = encrypted.backupVersion,
                                epochNonceBase64 = encrypted.epochNonceBase64,
                                blobSha3512 = encrypted.blobSha3_512,
                                manifestMldsaSigBase64 = manifestSigB64,
                                signerDeviceId = deviceId,
                                manifestTimestampMs = manifestTimestampMs,
                                storageProvider = chosenTarget.wireValue,
                                externalFileRef = externalFileRef,
                                encryptedSizeBytes = encryptedSizeBytes,
                                maskedDriveEmail = driveMaskedEmailHint
                            )
                        )
                    }

                    if (uploadRes is NetworkResult.Success) {
                        commitSucceeded = true
                        HardwareSplitShareCustodyManager.recordCommittedBackupVersion(
                            context,
                            accountId,
                            uploadRes.data.backupVersion
                        )
                        BackupStoragePreferences.saveSelectedTarget(context, accountId, chosenTarget)
                        BackupStoragePreferences.clearBackupAttention(context)
                        BackupStoragePreferences.recordSilentSyncCompleted(context, accountId, encrypted.messageCount)
                        savedRangeConfig?.let { cfg ->
                            BackupStoragePreferences.recordUploadedCloudHistoryScope(
                                context, accountId, chosenTarget, cfg
                            )
                        }
                        app.platform.client.core.crypto.prekey.ChatBackupAutoSyncJobService.scheduleOrCancel(
                            context = context,
                            forceReschedule = false
                        )
                        uploadRes.data.maskedDriveEmail?.let { hint ->
                            BackupStoragePreferences.saveDriveMaskedEmailHint(context, accountId, hint)
                        }
                        if (uploadedDriveFileId != null) {
                            BackupStoragePreferences.saveDriveFileRef(
                                context,
                                accountId,
                                uploadedDriveFileId,
                                uploadRes.data.backupVersion
                            )
                            val tokenToClean = activeDriveToken
                            if (!tokenToClean.isNullOrBlank()) {
                                try {
                                    driveDriver.deleteSnapshotsExcept(tokenToClean, accountId, keepFileId = uploadedDriveFileId)
                                } catch (_: Exception) {
                                }
                            }
                        }
                        if (uploadedWebDavRef != null && activeWebDavConfig != null) {
                            val previousRef = BackupStoragePreferences.getLastWebDavObjectRef(context, accountId)
                            BackupStoragePreferences.saveWebDavConfig(context, accountId, activeWebDavConfig)
                            BackupStoragePreferences.saveLastWebDavObjectRef(context, accountId, uploadedWebDavRef)
                            if (!previousRef.isNullOrBlank() && previousRef != uploadedWebDavRef) {
                                try {
                                    webDavDriver.deleteSnapshot(activeWebDavConfig, previousRef)
                                } catch (_: Exception) {
                                }
                            }
                        }
                        onProgress?.invoke("Backup complete!", encryptedSizeBytes, encryptedSizeBytes, 100)
                        finalOutcome = ChatBackupUploadOutcome.Success(uploadRes.data)
                        break
                    }

                    if (attempt == 0 && uploadRes is NetworkResult.Failure.HttpError) {
                        val errText = "${uploadRes.rawError.orEmpty()} ${uploadRes.message}"
                        if (uploadRes.code == 409 && errText.contains("BACKUP_VERSION_STALE", ignoreCase = true)) {
                            val refreshed = NetworkModule.execute(context) { api -> api.getEncryptedChatsStatus() }
                            if (refreshed is NetworkResult.Success) {
                                val latestLocal = HardwareSplitShareCustodyManager.getLastCommittedBackupVersion(context, accountId)
                                targetVersion = maxOf(
                                    targetVersion + 1L,
                                    maxOf(latestLocal, refreshed.data.backupVersion.coerceAtLeast(0L)) + 1L
                                )
                                continue
                            }
                        } else if (errText.contains("BACKUP_MLDSA_IDENTITY_MISSING", ignoreCase = true)) {
                            SecureZeroizer.wipe(activeMldsa.first)
                            mldsaKeyPair = ensureAndGetDeviceMldsaKeys(context, db, forceServerSync = true)
                            continue
                        }
                    }
                    finalOutcome = ChatBackupUploadOutcome.Failure(
                        (uploadRes as NetworkResult.Failure).message
                    )
                    break
                } finally {
                    SecureZeroizer.wipe(encrypted.blobBytes)
                    if (!commitSucceeded) {
                        rollbackUncommittedExternalDrafts(
                            driveAccessToken = activeDriveToken,
                            uploadedDriveFileId = uploadedDriveFileId,
                            webDavConfig = activeWebDavConfig,
                            uploadedWebDavRef = uploadedWebDavRef
                        )
                    }
                }
            }
            finalOutcome ?: ChatBackupUploadOutcome.Failure("Chat backup upload failed.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ChatBackupUploadOutcome.Failure(e.message ?: "Chat backup upload failed.")
        } finally {
            envelope?.chatBackupKey?.let { SecureZeroizer.wipe(it) }
            oprfMaterial?.wipe()
            mldsaKeyPair?.first?.let { SecureZeroizer.wipe(it) }
        }
    }

    internal suspend fun rollbackUncommittedExternalDrafts(
        driveAccessToken: String?,
        uploadedDriveFileId: String?,
        webDavConfig: BackupStoragePreferences.WebDavConfig? = null,
        uploadedWebDavRef: String? = null
    ) = withContext(NonCancellable) {
        val draftDriveId = uploadedDriveFileId?.trim()?.takeIf { it.isNotEmpty() }
        val token = driveAccessToken?.trim()?.takeIf { it.isNotEmpty() }
        if (draftDriveId != null && token != null) {
            try {
                driveDriver.deleteSnapshotById(token, draftDriveId)
            } catch (_: Exception) {
            }
        }
        val draftWebDavRef = uploadedWebDavRef?.trim()?.takeIf { it.isNotEmpty() }
        if (draftWebDavRef != null && webDavConfig != null) {
            try {
                webDavDriver.deleteSnapshot(webDavConfig, draftWebDavRef)
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Legacy convenience wrapper preserving [NetworkResult] for callers that do not pass an interactive
     * Drive consent / local SAF launcher handle directly.
     */
    suspend fun armCustodyAndUploadEncryptedChats(
        context: Context,
        pin6: String?
    ): NetworkResult<ChatBackupStatusResponse> {
        return when (val out = armCustodyAndUploadEncryptedChatsWithTarget(context, pin6)) {
            is ChatBackupUploadOutcome.Success -> NetworkResult.Success(out.status)
            is ChatBackupUploadOutcome.DriveConsentRequired ->
                NetworkResult.Failure.NetworkError(ChatBackupConsentRequiredException(out.pendingIntent))
            is ChatBackupUploadOutcome.LocalFileDestinationRequired ->
                NetworkResult.Failure.NetworkError(
                    IllegalStateException("Select a destination file to save ${out.suggestedFilename}.")
                )
            is ChatBackupUploadOutcome.WebDavConfigRequired ->
                NetworkResult.Failure.NetworkError(
                    IllegalStateException(out.reason ?: "WebDAV server configuration required.")
                )
            is ChatBackupUploadOutcome.Failure ->
                NetworkResult.Failure.NetworkError(IllegalStateException(out.message))
        }
    }

    /**
     * Step 5 Pre-OPRF Restore Preparation:
     * Fetches manifest, downloads external LQB3 blob from Google Drive, BYO WebDAV, or SAF, and verifies
     * anti-rollback + SHA3-512 + ML-DSA-44 signature BEFORE calling /oprf-evaluate (0 attempts burned).
     */
    suspend fun prepareRestoreSource(
        context: Context,
        driveAccessToken: String? = null,
        localFileUri: Uri? = null,
        webDavOverride: BackupStoragePreferences.WebDavConfig? = null,
        onProgress: ((currentBytes: Long, totalBytes: Long) -> Unit)? = null
    ): RestorePreparationResult = withContext(Dispatchers.Default) {
        val accountId = SessionManager.getInstance(context).getAccountId()
            ?: return@withContext RestorePreparationResult.Failure("Not authenticated.")

        val manifestRes = NetworkModule.execute(context) { api -> api.getEncryptedChatsManifest() }
        if (manifestRes is NetworkResult.Failure) {
            return@withContext RestorePreparationResult.Failure(manifestRes.message)
        }
        val manifest = (manifestRes as NetworkResult.Success).data
        if (!manifest.configured) {
            if (manifest.shredded && manifest.duressConfigured) {
                return@withContext RestorePreparationResult.ReadyShreddedDuressOnly
            }
            return@withContext RestorePreparationResult.Failure(
                if (manifest.shredded) {
                    "Encrypted chat backup has been permanently shredded and cannot be recovered."
                } else {
                    "No encrypted chat backup found for this account."
                }
            )
        }

        val localKnownVersion = HardwareSplitShareCustodyManager.getLastCommittedBackupVersion(context, accountId)
        if (manifest.formatVersion >= ChatBackupCrypto.FORMAT_VERSION_V3
            && localKnownVersion > 0L
            && manifest.backupVersion < localKnownVersion
        ) {
            return@withContext RestorePreparationResult.Failure(
                "Backup version rollback detected (server v${manifest.backupVersion} < local v$localKnownVersion)."
            )
        }

        return@withContext when (BackupStorageTarget.fromWire(manifest.storageProvider)) {
            BackupStorageTarget.POSTGRES_INLINE -> RestorePreparationResult.ReadyInline
            BackupStorageTarget.GOOGLE_DRIVE_APPDATA -> {
                var token = driveAccessToken?.takeIf { it.isNotBlank() }
                if (token == null) {
                    when (val auth = GoogleDriveAuthManager.authorizeDriveAppData(context)) {
                        is GoogleDriveAuthManager.DriveAuthOutcome.Authorized -> token = auth.accessToken
                        is GoogleDriveAuthManager.DriveAuthOutcome.ResolutionRequired -> {
                            return@withContext RestorePreparationResult.DriveConsentRequired(auth.pendingIntent, manifest)
                        }
                        is GoogleDriveAuthManager.DriveAuthOutcome.Unavailable -> {
                            return@withContext RestorePreparationResult.Failure(auth.reason)
                        }
                    }
                }
                val activeToken = token!!
                val downloadedBytes = try {
                    driveDriver.downloadSnapshot(
                        accessToken = activeToken,
                        accountId = accountId,
                        preferredFileId = manifest.externalFileRef,
                        expectedBackupVersion = manifest.backupVersion,
                        onProgress = onProgress
                    )
                } catch (_: DriveUnauthorizedException) {
                    GoogleDriveAuthManager.clearCachedAccessToken(context, activeToken)
                    when (val refreshed = GoogleDriveAuthManager.authorizeDriveAppData(context)) {
                        is GoogleDriveAuthManager.DriveAuthOutcome.Authorized -> {
                            try {
                                driveDriver.downloadSnapshot(
                                    accessToken = refreshed.accessToken,
                                    accountId = accountId,
                                    preferredFileId = manifest.externalFileRef,
                                    expectedBackupVersion = manifest.backupVersion,
                                    onProgress = onProgress
                                )
                            } catch (nf: DriveBackupNotFoundForAccountException) {
                                return@withContext RestorePreparationResult.DriveAccountMismatchRequired(
                                    manifest,
                                    formatDriveMismatchHintMessage(nf.message, manifest.maskedDriveEmail)
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                return@withContext RestorePreparationResult.Failure(
                                    e.message ?: "Failed downloading backup from Google Drive."
                                )
                            }
                        }
                        is GoogleDriveAuthManager.DriveAuthOutcome.ResolutionRequired -> {
                            return@withContext RestorePreparationResult.DriveConsentRequired(
                                refreshed.pendingIntent,
                                manifest
                            )
                        }
                        is GoogleDriveAuthManager.DriveAuthOutcome.Unavailable -> {
                            return@withContext RestorePreparationResult.Failure(refreshed.reason)
                        }
                    }
                } catch (nf: DriveBackupNotFoundForAccountException) {
                    return@withContext RestorePreparationResult.DriveAccountMismatchRequired(
                        manifest,
                        formatDriveMismatchHintMessage(nf.message, manifest.maskedDriveEmail)
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@withContext RestorePreparationResult.Failure(
                        e.message ?: "Failed downloading backup from Google Drive."
                    )
                }

                verifyExternalBytesAgainstManifest(context, accountId, manifest, downloadedBytes)
            }
            BackupStorageTarget.LOCAL_FILE -> {
                if (localFileUri == null) {
                    return@withContext RestorePreparationResult.LocalFilePickerRequired(manifest)
                }
                val fileBytes = LocalSafBackupDriver.readLqb3FromUri(
                    context,
                    localFileUri,
                    onProgress = onProgress
                ).getOrElse { err ->
                    if (err is CancellationException) throw err
                    return@withContext RestorePreparationResult.Failure(
                        err.message ?: "Failed reading selected .lqb3 backup file."
                    )
                }
                verifyExternalBytesAgainstManifest(context, accountId, manifest, fileBytes)
            }
            BackupStorageTarget.BYO_WEBDAV -> {
                val cfg = webDavOverride ?: BackupStoragePreferences.getWebDavConfig(context, accountId)
                    ?: return@withContext RestorePreparationResult.WebDavCredentialsRequired(
                        manifest,
                        "Enter your HTTPS WebDAV folder URL, username, and app password to download your backup."
                    )
                val davBytes = try {
                    webDavDriver.downloadSnapshot(
                        config = cfg,
                        accountId = accountId,
                        preferredObjectRef = manifest.externalFileRef,
                        expectedBackupVersion = manifest.backupVersion,
                        onProgress = onProgress
                    )
                } catch (e: WebDavUnauthorizedException) {
                    return@withContext RestorePreparationResult.WebDavCredentialsRequired(
                        manifest,
                        e.message ?: "WebDAV credentials incorrect; re-enter URL, username, and app password."
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@withContext RestorePreparationResult.Failure(
                        e.message ?: "Failed downloading backup from your WebDAV server."
                    )
                }
                verifyExternalBytesAgainstManifest(context, accountId, manifest, davBytes)
            }
        }
    }

    private fun verifyExternalBytesAgainstManifest(
        context: Context,
        accountId: String,
        manifest: ChatBackupManifestResponse,
        blobBytes: ByteArray
    ): RestorePreparationResult {
        return try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val localMasterPub = AccountDao(db).getAccount()?.masterRecoveryPublicKey
            ChatBackupCrypto.preVerifyExternalLqb3Blob(
                accountId = accountId,
                blobBytes = blobBytes,
                expectedBackupVersion = manifest.backupVersion,
                expectedFormatVersion = manifest.formatVersion,
                epochNonceBase64 = manifest.epochNonceBase64,
                expectedSha3_512 = manifest.blobSha3512,
                conversationCount = manifest.conversationCount,
                messageCount = manifest.messageCount,
                signerDeviceId = manifest.signerDeviceId,
                manifestTimestampMs = manifest.manifestTimestampMs,
                manifestMldsaSigBase64 = manifest.manifestMldsaSigBase64,
                signerPqcIdentityKeyPublicBase64 = manifest.signerPqcIdentityKeyPublicBase64,
                signerContinuitySignatureBase64 = manifest.signerContinuitySignatureBase64,
                signerIdentityKeyPublicBase64 = manifest.signerIdentityKeyPublicBase64,
                signerKyberIdentityKeyPublicBase64 = manifest.signerKyberIdentityKeyPublicBase64,
                localMasterRecoveryPublicKey = localMasterPub,
                storageProvider = manifest.storageProvider
            )
            RestorePreparationResult.ReadyExternal(manifest, blobBytes)
        } catch (e: Exception) {
            SecureZeroizer.wipe(blobBytes)
            RestorePreparationResult.Failure(
                e.message ?: "Backup verification failed before PIN check (0 PIN attempts spent)."
            )
        }
    }

    private sealed class CloudKeyVerificationResult {
        data object DuressTriggered : CloudKeyVerificationResult()
        data class Verified(
            val downloadResponse: app.platform.client.core.network.api.ChatBackupDownloadResponse,
            val chatBackupKey: ByteArray,
            val oprfMaterial: BackupEnclaveOprfClient.OprfDerivedMaterials?
        ) : CloudKeyVerificationResult()
        data class Failure(val message: String) : CloudKeyVerificationResult()
    }

    private suspend fun verifyPinAndFetchCloudKeyMaterial(
        context: Context,
        accountId: String,
        cleanPin: String
    ): CloudKeyVerificationResult {
        val blindedChat = BackupEnclaveOprfClient.blindPin(BackupEnclaveOprfClient.SCOPE_CHAT_BACKUP, accountId, cleanPin)
        val blindedDuress = BackupEnclaveOprfClient.blindPin(BackupEnclaveOprfClient.SCOPE_DURESS, accountId, cleanPin)
        var oprfMaterial: BackupEnclaveOprfClient.OprfDerivedMaterials? = null
        var duressMaterial: BackupEnclaveOprfClient.OprfDerivedMaterials? = null
        var unsealedPqPrivateKey: ByteArray? = null
        try {
            val evalRes = NetworkModule.execute(context) { api ->
                BackupEnclaveOprfClient.evaluateWithPqcEnvelope(
                    context = context,
                    service = api,
                    accountId = accountId,
                    scope = BackupEnclaveOprfClient.SCOPE_CHAT_BACKUP,
                    purpose = "RECOVER",
                    blindedPointBase64 = blindedChat.blindedPointBase64,
                    duressBlindedPointBase64 = blindedDuress.blindedPointBase64
                )
            }
            if (evalRes is NetworkResult.Failure) {
                return CloudKeyVerificationResult.Failure(evalRes.message)
            }
            val evalBody = (evalRes as NetworkResult.Success).data
            val downloadRequest = if (evalBody.oprfVersion >= 2 && evalBody.evaluatedPointBase64.isNotBlank()) {
                oprfMaterial = BackupEnclaveOprfClient.unblindPinChallenge(blindedChat, evalBody.evaluatedPointBase64)
                val duressProof = evalBody.duressEvaluatedPointBase64
                    ?.takeIf { it.isNotBlank() }
                    ?.let { evalPt ->
                        BackupEnclaveOprfClient.unblindPinChallenge(blindedDuress, evalPt).also { duressMaterial = it }.authProofBase64
                    }
                DownloadChatBackupRequest(
                    pin = null,
                    challengeId = evalBody.challengeId,
                    vaultAuthProofBase64 = oprfMaterial!!.authProofBase64,
                    duressAuthProofBase64 = duressProof
                )
            } else {
                DownloadChatBackupRequest(pin = cleanPin)
            }

            val downloadRes = NetworkModule.execute(context) { api ->
                api.downloadEncryptedChats(downloadRequest)
            }
            if (downloadRes is NetworkResult.Failure) {
                oprfMaterial?.wipe()
                return CloudKeyVerificationResult.Failure(downloadRes.message)
            }
            val data = (downloadRes as NetworkResult.Success).data
            val isInlineProvider = BackupStorageTarget.fromWire(data.storageProvider) == BackupStorageTarget.POSTGRES_INLINE
            if (data.isDecoy || (isInlineProvider && data.encryptedChatBlobBase64.isBlank())) {
                oprfMaterial?.wipe()
                DuressSecurityManager.populateDecoyAfterRemoteDuress(context)
                silentBestEffortDrivePurge(context, accountId)
                BackupStoragePreferences.clearAll(context)
                return CloudKeyVerificationResult.DuressTriggered
            }

            val pqPrivForUnwrap = if (!data.kemCiphertextBase64.isNullOrBlank()) {
                HardwareSplitShareCustodyManager.unsealPqBackupPrivateKey(context, accountId)
                    ?.also { unsealedPqPrivateKey = it }
                    ?: run {
                        oprfMaterial?.wipe()
                        return CloudKeyVerificationResult.Failure(
                            "This backup uses post-quantum key custody from your 24-word Sovereign Recovery. Unlock via Restore on login first."
                        )
                    }
            } else {
                null
            }

            val unwrapped = HardwareSplitShareCustodyManager.unwrapChatKeyWithPin(
                pin6 = cleanPin,
                wrappedChatKeyBase64 = data.wrappedChatKeyBase64,
                chatSaltBase64 = data.chatSaltBase64,
                oprfHardeningSecret = oprfMaterial?.keyWrapSecret,
                kemCiphertextBase64 = data.kemCiphertextBase64,
                pqPrivateKey = pqPrivForUnwrap,
                accountId = accountId
            )
            return CloudKeyVerificationResult.Verified(
                downloadResponse = data,
                chatBackupKey = unwrapped,
                oprfMaterial = oprfMaterial
            )
        } catch (e: CancellationException) {
            oprfMaterial?.wipe()
            throw e
        } catch (e: Exception) {
            oprfMaterial?.wipe()
            return CloudKeyVerificationResult.Failure(
                e.message ?: "Incorrect 6-digit Backup PIN or corrupted backup key."
            )
        } finally {
            duressMaterial?.wipe()
            unsealedPqPrivateKey?.let { SecureZeroizer.wipe(it) }
        }
    }

    /**
     * Verifies [pin6] against existing cloud custody (`purpose = "RECOVER"`) and arms 2-of-2
     * StrongBox split-shares on this phone WITHOUT overwriting existing cloud keys.
     */
    suspend fun verifyExistingPinAndArmCustodyOnly(
        context: Context,
        pin6: String
    ): Result<Boolean> = withContext(Dispatchers.Default) {
        val cleanPin = pin6.trim()
        if (!cleanPin.matches(Regex("^[0-9]{6}$"))) {
            return@withContext Result.failure(IllegalArgumentException("Enter all 6 numeric digits of your Backup PIN."))
        }
        val accountId = SessionManager.getInstance(context).getAccountId()
            ?: return@withContext Result.failure(IllegalStateException("Not authenticated."))

        when (val res = verifyPinAndFetchCloudKeyMaterial(context, accountId, cleanPin)) {
            is CloudKeyVerificationResult.Failure -> Result.failure(IllegalStateException(res.message))
            is CloudKeyVerificationResult.DuressTriggered -> Result.success(true)
            is CloudKeyVerificationResult.Verified -> {
                try {
                    val data = res.downloadResponse
                    HardwareSplitShareCustodyManager.armSplitShareCustody(
                        context = context,
                        accountId = accountId,
                        pin6 = cleanPin,
                        existingChatBackupKey = res.chatBackupKey,
                        existingWrappedKeyBase64 = data.wrappedChatKeyBase64,
                        existingSaltBase64 = data.chatSaltBase64,
                        oprfHardeningSecret = res.oprfMaterial?.keyWrapSecret,
                        existingKemCiphertextBase64 = data.kemCiphertextBase64
                    )
                    HardwareSplitShareCustodyManager.recordCommittedBackupVersion(context, accountId, data.backupVersion)
                    Result.success(false)
                } finally {
                    SecureZeroizer.wipe(res.chatBackupKey)
                    res.oprfMaterial?.wipe()
                }
            }
        }
    }

    /**
     * Rotates ONLY the 6-digit PIN key-wrapping custody (`/api/v1/backup/chats/rotate-pin`)
     * after verifying [currentPin6] and re-sealing local StrongBox split-shares, without
     * re-uploading or overwriting Drive / WebDAV / Local `.lqb3` backup snapshots.
     */
    suspend fun changeBackupPinWithVerification(
        context: Context,
        currentPin6: String,
        newPin6: String,
        hasCloudBackup: Boolean,
        targetProvider: BackupStorageTarget? = null,
        driveAccessToken: String? = null,
        localExportUri: Uri? = null,
        webDavOverride: BackupStoragePreferences.WebDavConfig? = null,
        onProgress: ((stageLabel: String, currentBytes: Long, totalBytes: Long, percent: Int) -> Unit)? = null
    ): ChatBackupUploadOutcome = withContext(Dispatchers.Default) {
        val cleanCurrent = currentPin6.trim()
        val cleanNew = newPin6.trim()
        if (!cleanCurrent.matches(Regex("^[0-9]{6}$")) || !cleanNew.matches(Regex("^[0-9]{6}$"))) {
            return@withContext ChatBackupUploadOutcome.Failure("Both current and new PINs must be 6 digits.")
        }
        if (cleanCurrent == cleanNew) {
            return@withContext ChatBackupUploadOutcome.Failure("New PIN must differ from your current PIN.")
        }
        val accountId = SessionManager.getInstance(context).getAccountId()
            ?: return@withContext ChatBackupUploadOutcome.Failure("Not authenticated.")

        if (!hasCloudBackup) {
            return@withContext ChatBackupUploadOutcome.Failure("No existing cloud backup found to rotate.")
        }

        var chatBackupKey: ByteArray? = null
        var oldOprfMaterial: BackupEnclaveOprfClient.OprfDerivedMaterials? = null
        var duressMaterial: BackupEnclaveOprfClient.OprfDerivedMaterials? = null
        var newOprfMaterial: BackupEnclaveOprfClient.OprfDerivedMaterials? = null
        try {
            onProgress?.invoke("Verifying current PIN...", 0L, 0L, 12)
            val localEnvelope = HardwareSplitShareCustodyManager.reconstructZeroFrictionCustodyEnvelope(context, accountId)
            val preservePqProtection: Boolean
            if (localEnvelope != null) {
                chatBackupKey = localEnvelope.chatBackupKey
                preservePqProtection = !localEnvelope.kemCiphertextBase64.isNullOrBlank()
            } else {
                when (val res = verifyPinAndFetchCloudKeyMaterial(context, accountId, cleanCurrent)) {
                    is CloudKeyVerificationResult.Failure -> {
                        return@withContext ChatBackupUploadOutcome.Failure(res.message)
                    }
                    is CloudKeyVerificationResult.DuressTriggered -> {
                        return@withContext ChatBackupUploadOutcome.Failure("Unable to rotate Backup PIN.")
                    }
                    is CloudKeyVerificationResult.Verified -> {
                        chatBackupKey = res.chatBackupKey.copyOf()
                        preservePqProtection = !res.downloadResponse.kemCiphertextBase64.isNullOrBlank()
                        SecureZeroizer.wipe(res.chatBackupKey)
                        res.oprfMaterial?.wipe()
                    }
                }
            }

            onProgress?.invoke("Verifying current PIN custody...", 0L, 0L, 32)
            val blindedOld = BackupEnclaveOprfClient.blindPin(
                BackupEnclaveOprfClient.SCOPE_CHAT_BACKUP, accountId, cleanCurrent
            )
            val blindedDuress = BackupEnclaveOprfClient.blindPin(
                BackupEnclaveOprfClient.SCOPE_DURESS, accountId, cleanCurrent
            )
            val oldEvalRes = NetworkModule.execute(context) { api ->
                BackupEnclaveOprfClient.evaluateWithPqcEnvelope(
                    context = context,
                    service = api,
                    accountId = accountId,
                    scope = BackupEnclaveOprfClient.SCOPE_CHAT_BACKUP,
                    purpose = "RECOVER",
                    blindedPointBase64 = blindedOld.blindedPointBase64,
                    duressBlindedPointBase64 = blindedDuress.blindedPointBase64
                )
            }
            if (oldEvalRes is NetworkResult.Failure) {
                return@withContext ChatBackupUploadOutcome.Failure(oldEvalRes.message)
            }
            val oldEvalBody = (oldEvalRes as NetworkResult.Success).data
            val currentChallengeId: String?
            val currentVaultAuthProof: String?
            val currentDuressAuthProof: String?
            val currentLegacyPin: String?
            if (oldEvalBody.oprfVersion >= 2 && oldEvalBody.evaluatedPointBase64.isNotBlank()) {
                oldOprfMaterial = BackupEnclaveOprfClient.unblindPinChallenge(blindedOld, oldEvalBody.evaluatedPointBase64)
                currentChallengeId = oldEvalBody.challengeId
                currentVaultAuthProof = oldOprfMaterial.authProofBase64
                currentDuressAuthProof = oldEvalBody.duressEvaluatedPointBase64
                    ?.takeIf { it.isNotBlank() }
                    ?.let { evalPt ->
                        BackupEnclaveOprfClient.unblindPinChallenge(blindedDuress, evalPt)
                            .also { duressMaterial = it }
                            .authProofBase64
                    }
                currentLegacyPin = null
            } else {
                currentChallengeId = null
                currentVaultAuthProof = null
                currentDuressAuthProof = null
                currentLegacyPin = cleanCurrent
            }

            onProgress?.invoke("Deriving new PIN custody key...", 0L, 0L, 58)
            val blindedNew = BackupEnclaveOprfClient.blindPin(
                BackupEnclaveOprfClient.SCOPE_CHAT_BACKUP, accountId, cleanNew
            )
            val newEvalRes = NetworkModule.execute(context) { api ->
                BackupEnclaveOprfClient.evaluateWithPqcEnvelope(
                    context = context,
                    service = api,
                    accountId = accountId,
                    scope = BackupEnclaveOprfClient.SCOPE_CHAT_BACKUP,
                    purpose = "REGISTER",
                    blindedPointBase64 = blindedNew.blindedPointBase64
                )
            }
            if (newEvalRes is NetworkResult.Failure) {
                return@withContext ChatBackupUploadOutcome.Failure(newEvalRes.message)
            }
            val newEvalBody = (newEvalRes as NetworkResult.Success).data
            val newPinToSend: String?
            val newAuthProofToSend: String?
            val newTicketToSend: String?
            val newKeyWrapSecret: ByteArray?
            if (newEvalBody.oprfVersion >= 2 && newEvalBody.evaluatedPointBase64.isNotBlank()) {
                newOprfMaterial = BackupEnclaveOprfClient.unblindPinChallenge(blindedNew, newEvalBody.evaluatedPointBase64)
                newPinToSend = null
                newAuthProofToSend = newOprfMaterial.authProofBase64
                newTicketToSend = newEvalBody.registrationScalarTicket
                newKeyWrapSecret = newOprfMaterial.keyWrapSecret
            } else {
                newPinToSend = cleanNew
                newAuthProofToSend = null
                newTicketToSend = null
                newKeyWrapSecret = null
            }

            val effectivelyPreservePq = preservePqProtection ||
                HardwareSplitShareCustodyManager.isPqBackupIdentityArmedLocally(context, accountId)
            val wrapped = HardwareSplitShareCustodyManager.wrapExistingChatKeyForPinRotation(
                context = context,
                accountId = accountId,
                newPin6 = cleanNew,
                existingChatBackupKey = chatBackupKey!!,
                oprfHardeningSecret = newKeyWrapSecret,
                preservePqProtection = effectivelyPreservePq
            )

            onProgress?.invoke("Updating encrypted PIN custody...", 0L, 0L, 80)
            val rotateRes = NetworkModule.execute(context) { api ->
                api.rotateEncryptedChatBackupPin(
                    RotateChatBackupPinRequest(
                        currentPin = currentLegacyPin,
                        currentChallengeId = currentChallengeId,
                        currentVaultAuthProofBase64 = currentVaultAuthProof,
                        duressAuthProofBase64 = currentDuressAuthProof,
                        newPin = newPinToSend,
                        newChatSaltBase64 = wrapped.chatSaltBase64,
                        newWrappedChatKeyBase64 = wrapped.wrappedChatKeyBase64,
                        newVaultAuthProofBase64 = newAuthProofToSend,
                        newRegistrationScalarTicket = newTicketToSend,
                        newKemCiphertextBase64 = wrapped.kemCiphertextBase64
                    )
                )
            }
            if (rotateRes is NetworkResult.Failure) {
                return@withContext ChatBackupUploadOutcome.Failure(rotateRes.message)
            }
            val rotatedStatus = (rotateRes as NetworkResult.Success).data
            if (rotatedStatus.shredded || !rotatedStatus.configured) {
                DuressSecurityManager.populateDecoyAfterRemoteDuress(context)
                silentBestEffortDrivePurge(context, accountId)
                BackupStoragePreferences.clearAll(context)
                return@withContext ChatBackupUploadOutcome.Failure("Unable to rotate Backup PIN.")
            }

            onProgress?.invoke("Sealing local enclave split-shares...", 0L, 0L, 95)
            HardwareSplitShareCustodyManager.armSplitShareCustody(
                context = context,
                accountId = accountId,
                pin6 = cleanNew,
                existingChatBackupKey = chatBackupKey,
                existingWrappedKeyBase64 = wrapped.wrappedChatKeyBase64,
                existingSaltBase64 = wrapped.chatSaltBase64,
                existingKemCiphertextBase64 = wrapped.kemCiphertextBase64
            )
            onProgress?.invoke("Backup PIN rotated cleanly", 1L, 1L, 100)
            ChatBackupUploadOutcome.Success(rotatedStatus)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ChatBackupUploadOutcome.Failure(e.message ?: "Unable to rotate Backup PIN.")
        } finally {
            chatBackupKey?.let { SecureZeroizer.wipe(it) }
            oldOprfMaterial?.wipe()
            duressMaterial?.wipe()
            newOprfMaterial?.wipe()
        }
    }

    /**
     * Strictly requires entering the user's 6-digit Backup PIN BEFORE custody release & decryption
     * onto a new phone. External backups (Drive / Local .lqb3) are downloaded and cryptographically
     * verified BEFORE `/oprf-evaluate` is invoked so failed downloads never spend PIN attempts.
     */
    suspend fun downloadAndDecryptChatsWithPin(
        context: Context,
        pin6: String,
        preVerifiedBlobBytes: ByteArray? = null,
        preVerifiedManifest: ChatBackupManifestResponse? = null,
        driveAccessToken: String? = null,
        localFileUri: Uri? = null,
        webDavOverride: BackupStoragePreferences.WebDavConfig? = null,
        onProgress: ((stageLabel: String, currentBytes: Long, totalBytes: Long, percent: Int) -> Unit)? = null
    ): Result<ChatRestoreOutcome> = withContext(Dispatchers.Default) {
        var chatBackupKey: ByteArray? = null
        var oprfMaterial: BackupEnclaveOprfClient.OprfDerivedMaterials? = null
        var duressMaterial: BackupEnclaveOprfClient.OprfDerivedMaterials? = null
        var unsealedPqPrivateKey: ByteArray? = null
        var stagedExternalBlobBytes: ByteArray? = preVerifiedBlobBytes
        var ownsStagedBlob = false
        var knownTotalBytes = preVerifiedBlobBytes?.size?.toLong() ?: 0L
        try {
            val cleanPin = pin6.trim()
            if (!cleanPin.matches(Regex("^[0-9]{6}$"))) {
                return@withContext Result.failure(IllegalArgumentException("Enter all 6 numeric digits of your Backup PIN."))
            }

            val accountId = SessionManager.getInstance(context).getAccountId()
                ?: return@withContext Result.failure(IllegalStateException("Not authenticated."))

            if (stagedExternalBlobBytes == null) {
                onProgress?.invoke("Checking backup metadata...", 0L, 0L, 6)
                when (
                    val prep = prepareRestoreSource(
                        context = context,
                        driveAccessToken = driveAccessToken,
                        localFileUri = localFileUri,
                        webDavOverride = webDavOverride,
                        onProgress = { cur, total ->
                            val safeTotal = total.coerceAtLeast(1L)
                            knownTotalBytes = safeTotal
                            val pct = 10 + ((cur.coerceAtLeast(0L) * 62L) / safeTotal).toInt().coerceIn(0, 62)
                            onProgress?.invoke("Downloading encrypted backup...", cur, safeTotal, pct)
                        }
                    )
                ) {
                    is RestorePreparationResult.ReadyInline,
                    is RestorePreparationResult.ReadyShreddedDuressOnly -> Unit
                    is RestorePreparationResult.ReadyExternal -> {
                        stagedExternalBlobBytes = prep.verifiedBlobBytes
                        knownTotalBytes = prep.verifiedBlobBytes.size.toLong()
                        ownsStagedBlob = true
                    }
                    is RestorePreparationResult.DriveConsentRequired -> {
                        return@withContext Result.failure(ChatBackupConsentRequiredException(prep.pendingIntent))
                    }
                    is RestorePreparationResult.DriveAccountMismatchRequired -> {
                        return@withContext Result.failure(
                            ChatBackupDriveAccountMismatchException(prep.manifest, prep.message)
                        )
                    }
                    is RestorePreparationResult.LocalFilePickerRequired -> {
                        return@withContext Result.failure(ChatBackupLocalFileRequiredException(prep.manifest))
                    }
                    is RestorePreparationResult.WebDavCredentialsRequired -> {
                        return@withContext Result.failure(
                            ChatBackupWebDavCredentialsRequiredException(
                                prep.manifest,
                                prep.message ?: "Enter HTTPS WebDAV credentials to restore."
                            )
                        )
                    }
                    is RestorePreparationResult.Failure -> {
                        return@withContext Result.failure(IllegalStateException(prep.message))
                    }
                }
            }

            onProgress?.invoke("Verifying PIN & signature...", knownTotalBytes, knownTotalBytes, 78)

            val blindedChat = BackupEnclaveOprfClient.blindPin(BackupEnclaveOprfClient.SCOPE_CHAT_BACKUP, accountId, cleanPin)
            val blindedDuress = BackupEnclaveOprfClient.blindPin(BackupEnclaveOprfClient.SCOPE_DURESS, accountId, cleanPin)

            val evalRes = NetworkModule.execute(context) { api ->
                BackupEnclaveOprfClient.evaluateWithPqcEnvelope(
                    context = context,
                    service = api,
                    accountId = accountId,
                    scope = BackupEnclaveOprfClient.SCOPE_CHAT_BACKUP,
                    purpose = "RECOVER",
                    blindedPointBase64 = blindedChat.blindedPointBase64,
                    duressBlindedPointBase64 = blindedDuress.blindedPointBase64
                )
            }
            if (evalRes is NetworkResult.Failure) {
                return@withContext Result.failure(Exception(evalRes.message))
            }
            val evalBody = (evalRes as NetworkResult.Success).data
            val downloadRequest = if (evalBody.oprfVersion >= 2 && evalBody.evaluatedPointBase64.isNotBlank()) {
                oprfMaterial = BackupEnclaveOprfClient.unblindPinChallenge(blindedChat, evalBody.evaluatedPointBase64)
                val duressProof = evalBody.duressEvaluatedPointBase64
                    ?.takeIf { it.isNotBlank() }
                    ?.let { evalPt ->
                        BackupEnclaveOprfClient.unblindPinChallenge(blindedDuress, evalPt).also { duressMaterial = it }.authProofBase64
                    }
                DownloadChatBackupRequest(
                    pin = null,
                    challengeId = evalBody.challengeId,
                    vaultAuthProofBase64 = oprfMaterial!!.authProofBase64,
                    duressAuthProofBase64 = duressProof
                )
            } else {
                DownloadChatBackupRequest(pin = cleanPin)
            }

            val downloadRes = NetworkModule.execute(context) { api ->
                api.downloadEncryptedChats(downloadRequest)
            }

            when (downloadRes) {
                is NetworkResult.Failure -> {
                    return@withContext Result.failure(Exception(downloadRes.message))
                }
                is NetworkResult.Success -> {
                    val data = downloadRes.data
                    val isInlineProvider = BackupStorageTarget.fromWire(data.storageProvider) == BackupStorageTarget.POSTGRES_INLINE
                    if (data.isDecoy || (isInlineProvider && data.encryptedChatBlobBase64.isBlank())) {
                        // Server recognized Duress PIN: wipe locally, purge Drive silently if cached, populate decoy state
                        DuressSecurityManager.populateDecoyAfterRemoteDuress(context)
                        silentBestEffortDrivePurge(context, accountId)
                        BackupStoragePreferences.clearAll(context)
                        return@withContext Result.success(
                            ChatRestoreOutcome(
                                conversationsRestored = 2,
                                messagesRestored = 4,
                                contactsRestored = 0,
                                isDecoy = true,
                                message = "Chats decrypted and restored."
                            )
                        )
                    }

                    val localKnownVersion = HardwareSplitShareCustodyManager.getLastCommittedBackupVersion(
                        context,
                        accountId
                    )
                    if (data.formatVersion >= ChatBackupCrypto.FORMAT_VERSION_V3
                        && localKnownVersion > 0L
                        && data.backupVersion < localKnownVersion
                    ) {
                        throw SecurityException(
                            "Backup version rollback detected (server v${data.backupVersion} < local v$localKnownVersion)."
                        )
                    }

                    val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                    val inlineBytesOrNull: ByteArray?
                    if (isInlineProvider) {
                        val decoded = Base64.getDecoder().decode(data.encryptedChatBlobBase64.trim())
                        if (data.formatVersion >= ChatBackupCrypto.FORMAT_VERSION_V3) {
                            val cleanEpochNonce = data.epochNonceBase64?.trim()
                                ?.takeIf { it.isNotEmpty() }
                                ?: throw SecurityException("LQB3 backup response missing epochNonceBase64.")
                            val cleanSha3 = data.blobSha3512?.trim()
                                ?.takeIf { it.length == 128 }
                                ?: throw SecurityException("LQB3 backup response missing SHA3-512 integrity digest.")
                            if (!java.security.MessageDigest.isEqual(
                                    ChatBackupCrypto.sha3_512Hex(decoded).lowercase().toByteArray(Charsets.UTF_8),
                                    cleanSha3.lowercase().toByteArray(Charsets.UTF_8)
                                )
                            ) {
                                throw SecurityException("Encrypted chat backup integrity check (SHA3-512) failed.")
                            }
                            val localMasterPub = AccountDao(db).getAccount()?.masterRecoveryPublicKey
                            ChatBackupCrypto.verifyManifestV3(
                                accountId = accountId,
                                backupVersion = data.backupVersion,
                                formatVersion = data.formatVersion,
                                epochNonceBase64 = cleanEpochNonce,
                                blobSha3_512Hex = cleanSha3,
                                conversationCount = data.conversationCount,
                                messageCount = data.messageCount,
                                signerDeviceId = data.signerDeviceId,
                                manifestTimestampMs = data.manifestTimestampMs,
                                manifestMldsaSigBase64 = data.manifestMldsaSigBase64,
                                signerPqcIdentityKeyPublicBase64 = data.signerPqcIdentityKeyPublicBase64,
                                signerContinuitySignatureBase64 = data.signerContinuitySignatureBase64,
                                signerIdentityKeyPublicBase64 = data.signerIdentityKeyPublicBase64,
                                signerKyberIdentityKeyPublicBase64 = data.signerKyberIdentityKeyPublicBase64,
                                localMasterRecoveryPublicKey = localMasterPub,
                                storageProvider = data.storageProvider
                            )
                        }
                        inlineBytesOrNull = decoded
                    } else {
                        val externalBytes = stagedExternalBlobBytes
                            ?: throw SecurityException("External .lqb3 backup payload was not staged before decryption.")
                        if (preVerifiedManifest != null && preVerifiedManifest.backupVersion != data.backupVersion) {
                            throw SecurityException("Backup manifest changed mid-restore; retry cleanly.")
                        }
                        val localMasterPub = AccountDao(db).getAccount()?.masterRecoveryPublicKey
                        ChatBackupCrypto.preVerifyExternalLqb3Blob(
                            accountId = accountId,
                            blobBytes = externalBytes,
                            expectedBackupVersion = data.backupVersion,
                            expectedFormatVersion = data.formatVersion,
                            epochNonceBase64 = data.epochNonceBase64,
                            expectedSha3_512 = data.blobSha3512,
                            conversationCount = data.conversationCount,
                            messageCount = data.messageCount,
                            signerDeviceId = data.signerDeviceId,
                            manifestTimestampMs = data.manifestTimestampMs,
                            manifestMldsaSigBase64 = data.manifestMldsaSigBase64,
                            signerPqcIdentityKeyPublicBase64 = data.signerPqcIdentityKeyPublicBase64,
                            signerContinuitySignatureBase64 = data.signerContinuitySignatureBase64,
                            signerIdentityKeyPublicBase64 = data.signerIdentityKeyPublicBase64,
                            signerKyberIdentityKeyPublicBase64 = data.signerKyberIdentityKeyPublicBase64,
                            localMasterRecoveryPublicKey = localMasterPub,
                            storageProvider = data.storageProvider
                        )
                        inlineBytesOrNull = externalBytes
                    }

                    val pqPrivForUnwrap = if (!data.kemCiphertextBase64.isNullOrBlank()) {
                        HardwareSplitShareCustodyManager.unsealPqBackupPrivateKey(context, accountId)
                            ?.also { unsealedPqPrivateKey = it }
                            ?: return@withContext Result.failure(
                                IllegalStateException(
                                    "This backup uses post-quantum key custody from your 24-word Sovereign Recovery. Unlock via Restore on login first."
                                )
                            )
                    } else {
                        null
                    }

                    chatBackupKey = HardwareSplitShareCustodyManager.unwrapChatKeyWithPin(
                        pin6 = cleanPin,
                        wrappedChatKeyBase64 = data.wrappedChatKeyBase64,
                        chatSaltBase64 = data.chatSaltBase64,
                        oprfHardeningSecret = oprfMaterial?.keyWrapSecret,
                        kemCiphertextBase64 = data.kemCiphertextBase64,
                        pqPrivateKey = pqPrivForUnwrap,
                        accountId = accountId
                    )

                    onProgress?.invoke("Decrypting & restoring chats...", knownTotalBytes, knownTotalBytes, 90)
                    val archive = try {
                        ChatBackupCrypto.decryptChatArchiveBytes(
                            accountId = accountId,
                            blobBytes = inlineBytesOrNull,
                            expectedSha256 = data.blobSha256,
                            chatBackupKey = chatBackupKey,
                            formatVersion = data.formatVersion,
                            expectedBackupVersion = data.backupVersion,
                            epochNonceBase64 = data.epochNonceBase64,
                            expectedSha3_512 = data.blobSha3512
                        )
                    } finally {
                        if (isInlineProvider) {
                            SecureZeroizer.wipe(inlineBytesOrNull)
                        }
                    }

                    val convDao = ConversationDao(db)
                    val msgDao = MessageDao(db)
                    val contactDao = ContactDao(db)
                    val b64 = Base64.getDecoder()

                    db.beginTransaction()
                    try {
                        archive.contacts.forEach { c ->
                            contactDao.saveContact(
                                ContactRecord(
                                    lookupHash = b64.decode(c.lookupHashBase64),
                                    encryptedPayload = b64.decode(c.encryptedPayloadBase64),
                                    recipientAccountId = c.recipientAccountId,
                                    safetyNumber = c.safetyNumber,
                                    isVerified = c.isVerified,
                                    updatedAt = c.updatedAt
                                )
                            )
                        }

                        archive.conversations.forEach { c ->
                            val existingConv = convDao.getConversation(c.conversationId)
                            val preservedConfidential = (existingConv?.isConfidential == true) || c.isConfidential
                            convDao.saveConversation(
                                ConversationRecord(
                                    conversationId = c.conversationId,
                                    peerAccountId = c.peerAccountId,
                                    peerUsername = c.peerUsername,
                                    peerDisplayName = c.peerDisplayName,
                                    lastMessage = c.lastMessage,
                                    lastTimestamp = c.lastTimestamp,
                                    unreadCount = c.unreadCount,
                                    isPinned = c.isPinned,
                                    isMuted = c.isMuted,
                                    safetyNumber = c.safetyNumber,
                                    isVerified = c.isVerified,
                                    disappearingSeconds = c.disappearingSeconds,
                                    isConfidential = preservedConfidential,
                                    unreadMentionCount = existingConv?.unreadMentionCount ?: 0
                                )
                            )
                            if (c.conversationId.startsWith("group_") && preservedConfidential) {
                                val policyDao = app.platform.client.core.database.dao.GroupPolicyDao(db)
                                val existingPolicy = policyDao.getPolicies(c.conversationId)
                                if (!existingPolicy.isConfidential) {
                                    policyDao.savePolicies(existingPolicy.copy(isConfidential = true))
                                }
                            }
                        }

                        val viewerUsername = SessionManager.getInstance(context).getUsername()
                            ?.takeIf { it.isNotBlank() }
                            ?: AccountDao(db).getAccount()?.username
                        val groupMemberDao = GroupMemberDao(db)
                        val roleCache = HashMap<String, String?>()
                        val restoredMentionConvIds = HashSet<String>()

                        archive.messages.forEach { m ->
                            if (msgDao.getMessageById(m.messageId) == null) {
                                val mentionsMe = LithoqMentionMatcher.evaluateRawContentTargetsViewer(
                                    rawContent = m.content,
                                    viewerAccountId = accountId,
                                    viewerUsername = viewerUsername,
                                    isGroup = m.conversationId.startsWith("group_"),
                                    isOutgoing = m.isOutgoing,
                                    isPollPacket = PollWireCodec.isPollMessage(m.content)
                                ) {
                                    roleCache.getOrPut(m.conversationId) {
                                        groupMemberDao.resolveMemberRoleWithCreatorFallback(
                                            groupId = m.conversationId,
                                            accountId = accountId
                                        )
                                    }
                                }
                                msgDao.insertMessage(
                                    MessageRecord(
                                        messageId = m.messageId,
                                        conversationId = m.conversationId,
                                        senderAccountId = m.senderAccountId,
                                        recipientAccountId = m.recipientAccountId,
                                        content = m.content,
                                        timestamp = m.timestamp,
                                        status = m.status,
                                        isOutgoing = m.isOutgoing,
                                        sequenceNumber = m.sequenceNumber,
                                        isStarred = m.isStarred,
                                        isPinned = m.isPinned,
                                        replyToId = m.replyToId,
                                        senderDisplayName = m.senderDisplayName,
                                        messageType = m.messageType,
                                        expiresAt = m.expiresAt,
                                        isConfidential = m.isConfidential,
                                        mentionsMe = mentionsMe
                                    )
                                )
                                if (mentionsMe && m.status != "READ") {
                                    restoredMentionConvIds.add(m.conversationId)
                                }
                            }
                        }
                        restoredMentionConvIds.forEach { convId ->
                            msgDao.refreshConversationUnreadMentionCount(convId)
                        }
                        db.setTransactionSuccessful()
                    } finally {
                        db.endTransaction()
                    }

                    // Seal restored chatBackupKey into THIS new device's StrongBox/TEE enclave split-shares
                    HardwareSplitShareCustodyManager.armSplitShareCustody(
                        context = context,
                        accountId = accountId,
                        pin6 = cleanPin,
                        existingChatBackupKey = chatBackupKey,
                        existingWrappedKeyBase64 = data.wrappedChatKeyBase64,
                        existingSaltBase64 = data.chatSaltBase64,
                        oprfHardeningSecret = oprfMaterial?.keyWrapSecret,
                        existingKemCiphertextBase64 = data.kemCiphertextBase64
                    )
                    HardwareSplitShareCustodyManager.recordCommittedBackupVersion(
                        context,
                        accountId,
                        data.backupVersion
                    )
                    val restoredTarget = BackupStorageTarget.fromWire(data.storageProvider)
                    BackupStoragePreferences.saveSelectedTarget(context, accountId, restoredTarget)
                    BackupStoragePreferences.clearBackupAttention(context)
                    if (restoredTarget == BackupStorageTarget.GOOGLE_DRIVE_APPDATA && !data.externalFileRef.isNullOrBlank()) {
                        BackupStoragePreferences.saveDriveFileRef(context, accountId, data.externalFileRef, data.backupVersion)
                        data.maskedDriveEmail?.let { hint ->
                            BackupStoragePreferences.saveDriveMaskedEmailHint(context, accountId, hint)
                        }
                    } else if (restoredTarget == BackupStorageTarget.BYO_WEBDAV) {
                        val effectiveDav = webDavOverride ?: BackupStoragePreferences.getWebDavConfig(context, accountId)
                        if (effectiveDav != null) {
                            BackupStoragePreferences.saveWebDavConfig(context, accountId, effectiveDav)
                        }
                        if (!data.externalFileRef.isNullOrBlank()) {
                            BackupStoragePreferences.saveLastWebDavObjectRef(context, accountId, data.externalFileRef)
                        }
                    }

                    onProgress?.invoke("Chats restored!", knownTotalBytes, knownTotalBytes, 100)
                    Result.success(
                        ChatRestoreOutcome(
                            conversationsRestored = archive.conversations.size,
                            messagesRestored = archive.messages.size,
                            contactsRestored = archive.contacts.size,
                            isDecoy = false,
                            message = "Decrypted ${archive.conversations.size} chats (${archive.messages.size} messages) and armed Hardware Enclave custody on this device."
                        )
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ChatBackupConsentRequiredException) {
            Result.failure(e)
        } catch (e: ChatBackupDriveAccountMismatchException) {
            Result.failure(e)
        } catch (e: ChatBackupLocalFileRequiredException) {
            Result.failure(e)
        } catch (e: ChatBackupWebDavCredentialsRequiredException) {
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(Exception("Decryption failed: check your 6-digit PIN or backup integrity (${e.message})."))
        } finally {
            chatBackupKey?.let { SecureZeroizer.wipe(it) }
            oprfMaterial?.wipe()
            duressMaterial?.wipe()
            unsealedPqPrivateKey?.let { SecureZeroizer.wipe(it) }
            if (ownsStagedBlob) {
                stagedExternalBlobBytes?.let { SecureZeroizer.wipe(it) }
            }
        }
    }

    suspend fun probeWebDavServer(
        config: BackupStoragePreferences.WebDavConfig
    ): Result<ByoWebDavDriver.WebDavProbeResult> = try {
        Result.success(webDavDriver.probeConnection(config))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    suspend fun shredCloudChatBackup(
        context: Context,
        reason: String = "User requested chat backup shredding",
        fallbackExternalFileRef: String? = null
    ): NetworkResult<ShredBackupVaultResponse> {
        val accountId = SessionManager.getInstance(context).getAccountId()
        if (!accountId.isNullOrBlank()) {
            silentBestEffortDrivePurge(context, accountId, fallbackExternalFileRef)
        }
        BackupStoragePreferences.clearAll(context)
        HardwareSplitShareCustodyManager.purgeCustodyShares(context)
        return NetworkModule.execute(context) { api -> api.shredEncryptedChats(reason) }
    }

    private suspend fun silentBestEffortDrivePurge(
        context: Context,
        accountId: String,
        fallbackExternalFileRef: String? = null
    ) {
        try {
            val token = GoogleDriveAuthManager.trySilentTokenOnly(context)
            if (!token.isNullOrBlank()) {
                driveDriver.deleteSnapshotsExcept(token, accountId, keepFileId = null)
            }
        } catch (_: Exception) {
        }
        try {
            val davConfig = BackupStoragePreferences.getWebDavConfig(context, accountId)
            if (davConfig != null) {
                var davObj = BackupStoragePreferences.getLastWebDavObjectRef(context, accountId)
                    ?: fallbackExternalFileRef?.trim()?.takeIf { it.isNotEmpty() }
                if (davObj == null) {
                    val statusRes = NetworkModule.execute(context) { api -> api.getEncryptedChatsStatus() }
                    if (statusRes is NetworkResult.Success &&
                        BackupStorageTarget.fromWire(statusRes.data.storageProvider) == BackupStorageTarget.BYO_WEBDAV
                    ) {
                        davObj = statusRes.data.externalFileRef?.trim()?.takeIf { it.isNotEmpty() }
                    }
                }
                if (!davObj.isNullOrBlank()) {
                    webDavDriver.deleteSnapshot(davConfig, davObj)
                }
            }
        } catch (_: Exception) {
        }
    }

    suspend fun configureAppLockAndDuressPin(
        context: Context,
        appLockPin: String?,
        duressPin: String?
    ): NetworkResult<Unit> = withContext(Dispatchers.Default) {
        try {
            val cleanLock = appLockPin?.trim()?.takeIf { it.isNotEmpty() }
            val cleanDuress = duressPin?.trim()?.takeIf { it.isNotEmpty() }

            if (cleanLock != null && !DuressSecurityManager.isValidNewPin(cleanLock)) {
                return@withContext NetworkResult.Failure.NetworkError(
                    IllegalArgumentException("App Unlock PIN must be strictly 6 numeric digits.")
                )
            }
            if (cleanDuress != null && !DuressSecurityManager.isValidNewPin(cleanDuress)) {
                return@withContext NetworkResult.Failure.NetworkError(
                    IllegalArgumentException("Duress PIN must be strictly 6 numeric digits.")
                )
            }
            if (cleanLock != null && cleanDuress != null && cleanLock == cleanDuress) {
                return@withContext NetworkResult.Failure.NetworkError(
                    IllegalArgumentException("App Unlock PIN and Duress PIN cannot be the same.")
                )
            }

            if (cleanDuress != null) {
                val sessionManager = SessionManager.getInstance(context)
                if (!sessionManager.isDemoSession()) {
                    val accountId = sessionManager.getAccountId().orEmpty()
                    val duressReq = if (accountId.isNotBlank()) {
                        val blindedDuress = BackupEnclaveOprfClient.blindPin(
                            BackupEnclaveOprfClient.SCOPE_DURESS, accountId, cleanDuress
                        )
                        val evalRes = NetworkModule.execute(context) { api ->
                            BackupEnclaveOprfClient.evaluateWithPqcEnvelope(
                                context = context,
                                service = api,
                                accountId = accountId,
                                scope = BackupEnclaveOprfClient.SCOPE_DURESS,
                                purpose = "REGISTER",
                                blindedPointBase64 = blindedDuress.blindedPointBase64
                            )
                        }
                        if (evalRes is NetworkResult.Failure) {
                            return@withContext evalRes
                        }
                        val evalBody = (evalRes as NetworkResult.Success).data
                        val mat = BackupEnclaveOprfClient.unblindPinChallenge(
                            blindedDuress, evalBody.evaluatedPointBase64
                        )
                        val proof = mat.authProofBase64
                        mat.wipe()
                        ConfigureDuressPinRequest(
                            duressPin = null,
                            duressAuthProofBase64 = proof,
                            registrationScalarTicket = evalBody.registrationScalarTicket
                        )
                    } else {
                        ConfigureDuressPinRequest(duressPin = cleanDuress)
                    }
                    val res = NetworkModule.execute(context) { api ->
                        api.configureDuressPin(duressReq)
                    }
                    if (res is NetworkResult.Failure) {
                        return@withContext res
                    }
                }
                if (!DuressSecurityManager.configureLocalDuressPin(context, cleanDuress)) {
                    return@withContext NetworkResult.Failure.NetworkError(
                        IllegalArgumentException("Duress PIN cannot match your App Unlock PIN.")
                    )
                }
            }

            if (cleanLock != null) {
                if (!DuressSecurityManager.configureLocalAppLockPin(context, cleanLock)) {
                    return@withContext NetworkResult.Failure.NetworkError(
                        IllegalArgumentException("App Unlock PIN cannot match your Duress PIN.")
                    )
                }
            }

            NetworkResult.Success(Unit)
        } catch (e: Exception) {
            NetworkResult.Failure.NetworkError(e)
        }
    }

    suspend fun clearDuressAndAppLock(
        context: Context,
        clearAppLock: Boolean,
        clearDuress: Boolean
    ): NetworkResult<Unit> = withContext(Dispatchers.Default) {
        if (clearAppLock) {
            DuressSecurityManager.disableAppLock(context)
        }
        if (clearDuress) {
            if (!SessionManager.getInstance(context).isDemoSession()) {
                val res = NetworkModule.execute(context) { api -> api.clearDuressPin() }
                if (res is NetworkResult.Failure) return@withContext res
            }
            DuressSecurityManager.clearLocalDuressPin(context)
        }
        NetworkResult.Success(Unit)
    }

    suspend fun notifyServerDuressTriggered(context: Context) {
        try {
            val accountId = SessionManager.getInstance(context).getAccountId()
            if (!accountId.isNullOrBlank()) {
                silentBestEffortDrivePurge(context, accountId)
            }
            BackupStoragePreferences.clearAll(context)
            NetworkModule.execute(context) { api -> api.triggerDuressWipe() }
        } catch (_: Exception) {}
    }

    /**
     * Ensures this device has an active ML-DSA-44 signing keypair in SQLCipher (auto-repairing
     * pre-V18 legacy installs without disturbing existing Curve25519 / ML-KEM-1024 E2EE identity keys)
     * and pushes pqcIdentityKeyPublic to identity-service when needed.
     */
    private suspend fun ensureAndGetDeviceMldsaKeys(
        context: Context,
        db: SQLiteDatabase,
        forceServerSync: Boolean
    ): Pair<ByteArray, ByteArray> {
        val ikDao = IdentityKeyDao(db)
        val existing = ikDao.getIdentityKeys()
        val hasLocalMldsa = existing?.mldsaPrivateKey != null
            && existing.mldsaPrivateKey.isNotEmpty()
            && existing.mldsaPublicKey != null
            && existing.mldsaPublicKey.isNotEmpty()
        if (!forceServerSync && hasLocalMldsa) {
            return Pair(existing!!.mldsaPrivateKey!!.copyOf(), existing.mldsaPublicKey!!.copyOf())
        }

        val c25519Kp = if (existing != null && existing.ed25519PublicKey.size == 32 && existing.ed25519PrivateKey.size == 32) {
            Curve25519Engine.KeyPair(existing.ed25519PublicKey, existing.ed25519PrivateKey)
        } else {
            Curve25519Engine.generateEd25519KeyPair()
        }
        val kyberKp = if (existing != null && existing.kyberPublicKey.size == 1568 && existing.kyberPrivateKey.isNotEmpty()) {
            MlKemEngine.KeyPair(existing.kyberPublicKey, existing.kyberPrivateKey)
        } else {
            MlKemEngine.generateKeyPair()
        }
        val mldsaKp = if (hasLocalMldsa) {
            MlDsaEngine.KeyPair(existing!!.mldsaPublicKey!!, existing.mldsaPrivateKey!!)
        } else {
            MlDsaEngine.generateKeyPair()
        }

        val now = System.currentTimeMillis()
        val spkId = ((now / 1000L) % 100_000L).toInt().coerceAtLeast(2)
        val bundle = PrekeyBundleGenerator.generateInitialBundle(
            identityKeyPair = c25519Kp,
            kyberIdentityKeyPair = kyberKp,
            signedPrekeyId = spkId,
            otpkCount = 25,
            pqcIdentityKeyPair = mldsaKp
        )
        val b64Bundle = PrekeyBundleGenerator.toBase64Bundle(bundle)
        val preservedContinuity = existing?.continuitySignature
            ?.takeIf { hasLocalMldsa && it.isNotEmpty() }
            ?.let { Base64.getEncoder().encodeToString(it) }

        val initRes = NetworkModule.execute(context) { api ->
            api.initializeDeviceKeys(
                PrekeyInitRequest(
                    identityKeyPublicBase64 = b64Bundle.identityKeyPublic,
                    kyberIdentityKeyPublicBase64 = b64Bundle.kyberIdentityKeyPublic,
                    signedPrekeyId = bundle.signedPrekeyId,
                    signedPrekeyPublicBase64 = b64Bundle.signedPrekeyPublic,
                    signedPrekeySignatureBase64 = b64Bundle.signedPrekeySignature,
                    kyberSignedPrekeyPublicBase64 = b64Bundle.kyberSignedPrekeyPublic,
                    kyberSignedPrekeySignatureBase64 = b64Bundle.kyberSignedPrekeySignature,
                    oneTimePrekeys = PrekeyBundleGenerator.toNetworkPrekeys(bundle),
                    continuitySignatureBase64 = preservedContinuity,
                    pqcIdentityKeyPublicBase64 = b64Bundle.pqcIdentityKeyPublic,
                    signedPrekeyPqcSignatureBase64 = b64Bundle.signedPrekeyPqcSignature,
                    kyberSignedPrekeyPqcSignatureBase64 = b64Bundle.kyberSignedPrekeyPqcSignature
                )
            )
        }
        if (initRes is NetworkResult.Failure) {
            throw IllegalStateException("Failed registering device ML-DSA-44 key for backup signing: ${initRes.message}")
        }

        ikDao.saveIdentityKeys(
            IdentityKeyRecord(
                ed25519PublicKey = c25519Kp.publicKey,
                ed25519PrivateKey = c25519Kp.privateKey,
                kyberPublicKey = kyberKp.publicKey,
                kyberPrivateKey = kyberKp.privateKey,
                createdAt = existing?.createdAt ?: now,
                continuitySignature = if (hasLocalMldsa) existing?.continuitySignature else null,
                mldsaPublicKey = mldsaKp.publicKey,
                mldsaPrivateKey = mldsaKp.privateKey
            )
        )
        val records = mutableListOf<PrekeyRecord>()
        records.add(
            PrekeyRecord(
                keyId = bundle.signedPrekeyId,
                keyType = "SIGNED_PREKEY",
                curve25519PublicKey = bundle.signedPrekeyPair.publicKey,
                curve25519PrivateKey = bundle.signedPrekeyPair.privateKey,
                kyberPublicKey = ByteArray(0),
                kyberPrivateKey = ByteArray(0),
                signature = bundle.signedPrekeySignature,
                isConsumed = false,
                createdAt = now,
                pqcSignature = bundle.signedPrekeyPqcSignature
            )
        )
        records.add(
            PrekeyRecord(
                keyId = bundle.signedPrekeyId,
                keyType = "KYBER_SIGNED_PREKEY",
                curve25519PublicKey = ByteArray(0),
                curve25519PrivateKey = ByteArray(0),
                kyberPublicKey = bundle.kyberSignedPrekeyPair.publicKey,
                kyberPrivateKey = bundle.kyberSignedPrekeyPair.privateKey,
                signature = bundle.kyberSignedPrekeySignature,
                isConsumed = false,
                createdAt = now,
                pqcSignature = bundle.kyberSignedPrekeyPqcSignature
            )
        )
        bundle.oneTimePrekeys.forEach { otpk ->
            records.add(
                PrekeyRecord(
                    keyId = otpk.id,
                    keyType = "OTPK",
                    curve25519PublicKey = otpk.curve25519KeyPair.publicKey,
                    curve25519PrivateKey = otpk.curve25519KeyPair.privateKey,
                    kyberPublicKey = otpk.kyberKeyPair.publicKey,
                    kyberPrivateKey = otpk.kyberKeyPair.privateKey,
                    signature = null,
                    isConsumed = false,
                    createdAt = now
                )
            )
        }
        PrekeyDao(db).savePrekeys(records)
        return Pair(mldsaKp.privateKey.copyOf(), mldsaKp.publicKey.copyOf())
    }

    private fun formatDriveMismatchHintMessage(rawDriverMessage: String?, maskedDriveEmail: String?): String {
        val hint = maskedDriveEmail?.trim()?.takeIf { it.isNotEmpty() }
        return if (hint != null) {
            "No Lithoq backup found in this Google Drive account. Switch Google account to $hint (0 PIN attempts spent)."
        } else {
            rawDriverMessage ?: "No Lithoq backup found in this Google Drive account. Ensure you authorized the same Google account used during backup."
        }
    }
}
