package app.platform.client.repository

import android.content.Context
import app.platform.client.core.crypto.vault.BackupEnclaveOprfClient
import app.platform.client.core.crypto.vault.ChatBackupCrypto
import app.platform.client.core.crypto.vault.HardwareSplitShareCustodyManager
import app.platform.client.core.database.dao.ContactDao
import app.platform.client.core.database.dao.ContactRecord
import app.platform.client.core.database.dao.ConversationDao
import app.platform.client.core.database.dao.ConversationRecord
import app.platform.client.core.database.dao.MessageDao
import app.platform.client.core.database.dao.MessageRecord
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.BackupOprfEvaluateRequest
import app.platform.client.core.network.api.ChatBackupStatusResponse
import app.platform.client.core.network.api.ConfigureDuressPinRequest
import app.platform.client.core.network.api.DownloadChatBackupRequest
import app.platform.client.core.network.api.ShredBackupVaultResponse
import app.platform.client.core.network.api.UploadChatBackupRequest
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.core.session.SessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Base64

data class ChatRestoreOutcome(
    val conversationsRestored: Int,
    val messagesRestored: Int,
    val contactsRestored: Int,
    val isDecoy: Boolean,
    val message: String
)

/**
 * Coordinates Zero-Friction Custody (Hardware Enclave Split-Shares), 6-Digit PIN Encrypted
 * Cloud Chat Backups (Upload & PIN-Gated New-Phone Decrypt), and Duress PIN configuration.
 */
class ChatBackupRepository {

    fun isZeroFrictionCustodyArmed(context: Context): Boolean {
        val accountId = SessionManager.getInstance(context).getAccountId() ?: return false
        return HardwareSplitShareCustodyManager.isCustodyArmedLocally(context, accountId)
    }

    suspend fun getChatBackupStatus(context: Context): NetworkResult<ChatBackupStatusResponse> =
        NetworkModule.execute(context) { api -> api.getEncryptedChatsStatus() }

    /**
     * Encrypts and uploads all SQLCipher chats.
     * - If [pin6] is supplied: arms/rotates 2-of-2 hardware enclave split-shares on this phone and
     *   registers the PIN-wrapped backup key on server.
     * - If [pin6] is null: reconstructs `chatBackupKey = Share_Enclave XOR Share_App` with zero friction
     *   (no PIN prompt needed!) and pushes a fresh encrypted archive.
     */
    suspend fun armCustodyAndUploadEncryptedChats(
        context: Context,
        pin6: String?
    ): NetworkResult<ChatBackupStatusResponse> = withContext(Dispatchers.Default) {
        var envelope: HardwareSplitShareCustodyManager.ArmedCustodyEnvelope? = null
        var oprfMaterial: BackupEnclaveOprfClient.OprfDerivedMaterials? = null
        try {
            val sessionManager = SessionManager.getInstance(context)
            val accountId = sessionManager.getAccountId()
                ?: return@withContext NetworkResult.Failure.NetworkError(
                    IllegalStateException("Please sign in before uploading encrypted chat backups.")
                )

            val cleanedPin = pin6?.trim()?.takeIf { it.isNotEmpty() }
            var authProofToSend: String? = null
            var scalarTicketToSend: String? = null

            envelope = if (cleanedPin != null) {
                if (!cleanedPin.matches(Regex("^[0-9]{6}$"))) {
                    return@withContext NetworkResult.Failure.NetworkError(
                        IllegalArgumentException("Backup PIN must be strictly 6 numeric digits.")
                    )
                }
                val blinded = BackupEnclaveOprfClient.blindPin(
                    BackupEnclaveOprfClient.SCOPE_CHAT_BACKUP, accountId, cleanedPin
                )
                val evalRes = NetworkModule.execute(context) { api ->
                    api.evaluateBackupOprf(
                        BackupOprfEvaluateRequest(
                            scope = BackupEnclaveOprfClient.SCOPE_CHAT_BACKUP,
                            purpose = "REGISTER",
                            blindedPointBase64 = blinded.blindedPointBase64
                        )
                    )
                }
                if (evalRes is NetworkResult.Failure) {
                    return@withContext evalRes
                }
                val evalBody = (evalRes as NetworkResult.Success).data
                oprfMaterial = BackupEnclaveOprfClient.unblindPinChallenge(blinded, evalBody.evaluatedPointBase64)
                authProofToSend = oprfMaterial.authProofBase64
                scalarTicketToSend = evalBody.registrationScalarTicket
                HardwareSplitShareCustodyManager.armSplitShareCustody(
                    context = context,
                    accountId = accountId,
                    pin6 = cleanedPin,
                    oprfHardeningSecret = oprfMaterial.keyWrapSecret
                )
            } else {
                HardwareSplitShareCustodyManager.reconstructZeroFrictionCustodyEnvelope(context, accountId)
                    ?: return@withContext NetworkResult.Failure.NetworkError(
                        IllegalStateException("Enter a 6-digit Backup PIN first to arm enclave split-share custody.")
                    )
            }

            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val conversations = ConversationDao(db).getAllConversations()
            val messages = MessageDao(db).getAllMessagesForBackup()
            val contacts = ContactDao(db).getAllContacts()

            val encrypted = ChatBackupCrypto.encryptChatArchive(
                accountId = accountId,
                conversations = conversations,
                messages = messages,
                contacts = contacts,
                chatBackupKey = envelope.chatBackupKey
            )

            NetworkModule.execute(context) { api ->
                api.uploadEncryptedChats(
                    UploadChatBackupRequest(
                        pin = null,
                        encryptedChatBlobBase64 = encrypted.encryptedChatBlobBase64,
                        chatSaltBase64 = envelope.chatSaltBase64,
                        wrappedChatKeyBase64 = envelope.wrappedChatKeyBase64,
                        blobSha256 = encrypted.blobSha256,
                        conversationCount = encrypted.conversationCount,
                        messageCount = encrypted.messageCount,
                        vaultAuthProofBase64 = authProofToSend,
                        registrationScalarTicket = scalarTicketToSend
                    )
                )
            }
        } catch (e: Exception) {
            NetworkResult.Failure.NetworkError(e)
        } finally {
            envelope?.chatBackupKey?.let { SecureZeroizer.wipe(it) }
            oprfMaterial?.wipe()
        }
    }

    /**
     * Strictly requires entering the user's 6-digit Backup PIN BEFORE server download & client
     * Argon2id + AES-256-GCM decryption onto a new phone. Also honors Duress PIN silently.
     */
    suspend fun downloadAndDecryptChatsWithPin(
        context: Context,
        pin6: String
    ): Result<ChatRestoreOutcome> = withContext(Dispatchers.Default) {
        var chatBackupKey: ByteArray? = null
        var oprfMaterial: BackupEnclaveOprfClient.OprfDerivedMaterials? = null
        var duressMaterial: BackupEnclaveOprfClient.OprfDerivedMaterials? = null
        try {
            val cleanPin = pin6.trim()
            if (!cleanPin.matches(Regex("^[0-9]{6}$"))) {
                return@withContext Result.failure(IllegalArgumentException("Enter all 6 numeric digits of your Backup PIN."))
            }

            val accountId = SessionManager.getInstance(context).getAccountId()
                ?: return@withContext Result.failure(IllegalStateException("Not authenticated."))

            val blindedChat = BackupEnclaveOprfClient.blindPin(BackupEnclaveOprfClient.SCOPE_CHAT_BACKUP, accountId, cleanPin)
            val blindedDuress = BackupEnclaveOprfClient.blindPin(BackupEnclaveOprfClient.SCOPE_DURESS, accountId, cleanPin)

            val evalRes = NetworkModule.execute(context) { api ->
                api.evaluateBackupOprf(
                    BackupOprfEvaluateRequest(
                        scope = BackupEnclaveOprfClient.SCOPE_CHAT_BACKUP,
                        purpose = "RECOVER",
                        blindedPointBase64 = blindedChat.blindedPointBase64,
                        duressBlindedPointBase64 = blindedDuress.blindedPointBase64
                    )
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
                    if (data.isDecoy || data.encryptedChatBlobBase64.isBlank()) {
                        // Server recognized Duress PIN: wipe locally & populate harmless decoy state
                        DuressSecurityManager.populateDecoyAfterRemoteDuress(context)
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

                    chatBackupKey = HardwareSplitShareCustodyManager.unwrapChatKeyWithPin(
                        pin6 = cleanPin,
                        wrappedChatKeyBase64 = data.wrappedChatKeyBase64,
                        chatSaltBase64 = data.chatSaltBase64,
                        oprfHardeningSecret = oprfMaterial?.keyWrapSecret
                    )

                    val archive = ChatBackupCrypto.decryptChatArchive(
                        accountId = accountId,
                        encryptedChatBlobBase64 = data.encryptedChatBlobBase64,
                        expectedSha256 = data.blobSha256,
                        chatBackupKey = chatBackupKey
                    )

                    val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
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
                                    disappearingSeconds = c.disappearingSeconds
                                )
                            )
                        }

                        archive.messages.forEach { m ->
                            if (msgDao.getMessageById(m.messageId) == null) {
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
                                        expiresAt = m.expiresAt
                                    )
                                )
                            }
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
                        oprfHardeningSecret = oprfMaterial?.keyWrapSecret
                    )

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
        } catch (e: Exception) {
            Result.failure(Exception("Decryption failed: check your 6-digit PIN or backup integrity (${e.message})."))
        } finally {
            chatBackupKey?.let { SecureZeroizer.wipe(it) }
            oprfMaterial?.wipe()
            duressMaterial?.wipe()
        }
    }

    suspend fun shredCloudChatBackup(
        context: Context,
        reason: String = "User requested chat backup shredding"
    ): NetworkResult<ShredBackupVaultResponse> {
        HardwareSplitShareCustodyManager.purgeCustodyShares(context)
        return NetworkModule.execute(context) { api -> api.shredEncryptedChats(reason) }
    }

    suspend fun configureAppLockAndDuressPin(
        context: Context,
        appLockPin: String?,
        duressPin: String?
    ): NetworkResult<Unit> = withContext(Dispatchers.Default) {
        try {
            val cleanLock = appLockPin?.trim()?.takeIf { it.isNotEmpty() }
            val cleanDuress = duressPin?.trim()?.takeIf { it.isNotEmpty() }

            if (cleanLock != null && !cleanLock.matches(Regex("^[0-9]{6,8}$"))) {
                return@withContext NetworkResult.Failure.NetworkError(
                    IllegalArgumentException("App Unlock PIN must be 6 to 8 numeric digits.")
                )
            }
            if (cleanDuress != null && !cleanDuress.matches(Regex("^[0-9]{6,8}$"))) {
                return@withContext NetworkResult.Failure.NetworkError(
                    IllegalArgumentException("Duress PIN must be 6 to 8 numeric digits.")
                )
            }
            if (cleanLock != null && cleanDuress != null && cleanLock == cleanDuress) {
                return@withContext NetworkResult.Failure.NetworkError(
                    IllegalArgumentException("App Unlock PIN and Duress PIN cannot be the same.")
                )
            }

            if (cleanDuress != null) {
                val accountId = SessionManager.getInstance(context).getAccountId().orEmpty()
                val duressReq = if (accountId.isNotBlank()) {
                    val blindedDuress = BackupEnclaveOprfClient.blindPin(
                        BackupEnclaveOprfClient.SCOPE_DURESS, accountId, cleanDuress
                    )
                    val evalRes = NetworkModule.execute(context) { api ->
                        api.evaluateBackupOprf(
                            BackupOprfEvaluateRequest(
                                scope = BackupEnclaveOprfClient.SCOPE_DURESS,
                                purpose = "REGISTER",
                                blindedPointBase64 = blindedDuress.blindedPointBase64
                            )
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
            val res = NetworkModule.execute(context) { api -> api.clearDuressPin() }
            if (res is NetworkResult.Failure) return@withContext res
            DuressSecurityManager.clearLocalDuressPin(context)
        }
        NetworkResult.Success(Unit)
    }

    suspend fun notifyServerDuressTriggered(context: Context) {
        try {
            NetworkModule.execute(context) { api -> api.triggerDuressWipe() }
        } catch (_: Exception) {}
    }
}
