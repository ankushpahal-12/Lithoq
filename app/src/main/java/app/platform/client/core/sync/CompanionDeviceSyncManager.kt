package app.platform.client.core.sync

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.crypto.pqc.MlKemEngine
import app.platform.client.core.crypto.shared.SharedCryptoCore
import app.platform.client.core.database.dao.AccountDao
import app.platform.client.core.database.dao.CallLogDao
import app.platform.client.core.database.dao.CallLogEntity
import app.platform.client.core.database.dao.ConversationDao
import app.platform.client.core.database.dao.ConversationRecord
import app.platform.client.core.database.dao.MessageDao
import app.platform.client.core.database.dao.MessageRecord
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.ApproveCompanionLinkRequest
import app.platform.client.core.network.api.ApproveCompanionLinkResponse
import app.platform.client.core.network.api.CompleteCompanionLinkRequest
import app.platform.client.core.network.api.CompanionLinkCompleteResponse
import app.platform.client.core.network.api.DeviceSyncAckRequest
import app.platform.client.core.network.api.DeviceSyncPushRequest
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.security.storage.FailClosedEncryptedPrefs
import app.platform.client.core.session.SessionManager
import app.platform.client.repository.CallHistoryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-End Encrypted Companion Provisioning & Multi-Device History / Call Log Sync Manager.
 *
 * Security & Privacy Invariants:
 * 1. Primary Phone -> Companion provisioning wraps the sovereign sync seed inside a Hybrid
 *    X25519 + ML-KEM-1024 + AES-256-GCM ("LQCP") envelope bound to `(linkId, accountId, companionDeviceId)`.
 *    `:8081` never sees raw sync seeds, messages, or call logs.
 * 2. Companion -> `:8081` pairing completion requires proof-of-possession of `pairingSecret` whose
 *    SHA-256 equals the QR/URI `challengeHash` approved by the primary phone.
 * 3. Every multi-device delta (`HISTORY_DELTA`, `CALL_HISTORY_DELTA`, `ZERO_HISTORY_PURGE`) is
 *    sealed and opened through [SharedCryptoCore] (`"LQSY"` v1 AES-256-GCM bound to AAD
 *    `"LITHOQ-SYNC-V1|{accountId}|{senderDeviceId}|{envelopeType}|{syncEpoch}"`).
 * 4. Strict Zero-History Enforcement: When [CallHistoryRepository.isLocalHistoryEnabled] is `false`,
 *    local `call_logs` are NEVER exported and incoming `CALL_HISTORY_DELTA` envelopes are discarded
 *    without persisting to SQLCipher.
 */
object CompanionDeviceSyncManager {

    private const val PREFS_FILE = "lithoq_device_sync_vault"
    private const val KEY_SYNC_SEED_B64 = "sync_seed_b64_"
    private const val KEY_LAST_PULL_SEQ = "last_pull_seq_"
    private const val KEY_LAST_PUSH_EPOCH = "last_push_epoch_"
    private const val KEY_PENDING_PAIRING_PREFIX = "pending_pairing_"

    private val BUNDLE_MAGIC = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'C'.code.toByte(), 'P'.code.toByte())
    private const val BUNDLE_VERSION: Byte = 1
    private const val PROVISION_KDF_INFO = "LITHOQ-COMPANION-PROVISION-V1"
    private val CSPRNG = SecureRandom()
    private val syncMutex = Mutex()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    data class CompanionPairingSession(
        val linkId: String,
        val uri: String,
        val verificationCode: String,
        val companionDeviceId: String,
        val companionPlatform: String,
        val companionDeviceName: String
    )

    data class ParsedCompanionLinkUri(
        val linkId: String,
        val challengeHashBase64: String,
        val companionDeviceId: String,
        val companionPlatform: String,
        val companionDeviceName: String,
        val companionX25519Pub: ByteArray,
        val companionMlKemPub: ByteArray,
        val verificationCode: String
    )

    data class SyncExecutionReport(
        val pushedHistoryCount: Int,
        val pushedCallCount: Int,
        val pulledConversationCount: Int,
        val pulledMessageCount: Int,
        val pulledCallCount: Int,
        val cryptoEngine: String,
        val epoch: Long
    )

    @Serializable
    data class ProvisionedAccountBundle(
        val version: Int = 1,
        val accountId: String,
        val username: String,
        val displayName: String,
        val approvedByDeviceId: String,
        val syncSeedBase64: String,
        val syncCallsEnabled: Boolean = true,
        val issuedAtEpochMs: Long = System.currentTimeMillis()
    )

    @Serializable
    data class SyncConversationDto(
        val conversationId: String,
        val peerAccountId: String,
        val peerUsername: String,
        val peerDisplayName: String,
        val lastMessage: String,
        val lastTimestamp: Long,
        val unreadCount: Int,
        val isPinned: Boolean,
        val isMuted: Boolean,
        val safetyNumber: String,
        val isVerified: Boolean,
        val disappearingSeconds: Long = 0L,
        val isConfidential: Boolean = false
    )

    @Serializable
    data class SyncMessageDto(
        val messageId: String,
        val conversationId: String,
        val senderAccountId: String,
        val recipientAccountId: String,
        val content: String,
        val timestamp: Long,
        val status: String,
        val isOutgoing: Boolean,
        val sequenceNumber: Long,
        val isStarred: Boolean = false,
        val isPinned: Boolean = false,
        val replyToId: String? = null,
        val senderDisplayName: String? = null,
        val messageType: String = "TEXT",
        val expiresAt: Long = 0L,
        val senderUsername: String? = null,
        val isConfidential: Boolean = false
    )

    @Serializable
    data class SyncHistoryDeltaPayload(
        val exportedAtMs: Long = System.currentTimeMillis(),
        val conversations: List<SyncConversationDto> = emptyList(),
        val messages: List<SyncMessageDto> = emptyList()
    )

    @Serializable
    data class SyncCallLogDto(
        val callId: String,
        val peerKey: String,
        val peerAccountId: String? = null,
        val peerDisplayName: String,
        val peerUsername: String? = null,
        val direction: String,
        val isVideo: Boolean,
        val outcome: String,
        val startedAtEpochMs: Long,
        val connectedAtEpochMs: Long? = null,
        val endedAtEpochMs: Long,
        val durationSeconds: Long = 0L
    )

    @Serializable
    data class SyncCallDeltaPayload(
        val exportedAtMs: Long = System.currentTimeMillis(),
        val calls: List<SyncCallLogDto> = emptyList()
    )

    @Serializable
    private data class StoredCompanionEphemeralKeys(
        val linkId: String,
        val pairingSecretB64: String,
        val companionDeviceId: String,
        val companionPlatform: String,
        val x25519PrivateB64: String,
        val mlKemPrivateB64: String
    )

    private fun prefs(context: Context): SharedPreferences =
        FailClosedEncryptedPrefs.open(context.applicationContext ?: context, PREFS_FILE)

    fun createCompanionPairingRequest(
        context: Context,
        platform: String = "DESKTOP",
        deviceName: String? = null
    ): CompanionPairingSession {
        val normalizedPlatform = platform.trim().uppercase().takeIf {
            it == "WEB" || it == "DESKTOP" || it == "WINDOWS" || it == "MACOS" || it == "LINUX"
        } ?: "DESKTOP"

        val sessionManager = SessionManager.getInstance(context)
        val companionDeviceId = sessionManager.getDeviceId()
        val resolvedName = deviceName?.trim()?.takeIf { it.isNotBlank() }
            ?: listOf(Build.MANUFACTURER, Build.MODEL)
                .filter { !it.isNullOrBlank() }
                .joinToString(" ")
                .ifBlank { "Lithoq $normalizedPlatform" }

        val linkId = UUID.randomUUID().toString()
        val pairingSecret = ByteArray(32).also { CSPRNG.nextBytes(it) }
        val challengeHash = MessageDigest.getInstance("SHA-256").digest(pairingSecret)
        val dhKp = Curve25519Engine.generateX25519KeyPair(CSPRNG)
        val kemKp = MlKemEngine.generateKeyPair(CSPRNG)

        val stored = StoredCompanionEphemeralKeys(
            linkId = linkId,
            pairingSecretB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(pairingSecret),
            companionDeviceId = companionDeviceId,
            companionPlatform = normalizedPlatform,
            x25519PrivateB64 = Base64.getEncoder().encodeToString(dhKp.privateKey),
            mlKemPrivateB64 = Base64.getEncoder().encodeToString(kemKp.privateKey)
        )
        prefs(context).edit()
            .putString(KEY_PENDING_PAIRING_PREFIX + linkId, json.encodeToString(stored))
            .apply()

        SecureZeroizer.wipe(pairingSecret)
        SecureZeroizer.wipe(dhKp.privateKey)
        SecureZeroizer.wipe(kemKp.privateKey)

        val challengeB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(challengeHash)
        val xPubB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(dhKp.publicKey)
        val kemPubB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(kemKp.publicKey)

        val uri = Uri.Builder()
            .scheme("lithoq")
            .authority("link")
            .appendQueryParameter("linkId", linkId)
            .appendQueryParameter("ch", challengeB64)
            .appendQueryParameter("dev", companionDeviceId)
            .appendQueryParameter("plat", normalizedPlatform)
            .appendQueryParameter("name", resolvedName)
            .appendQueryParameter("xk", xPubB64)
            .appendQueryParameter("mk", kemPubB64)
            .build()
            .toString()

        val verificationCode = computeVerificationCode(
            linkId = linkId,
            challengeHash = challengeHash,
            xPub = dhKp.publicKey,
            kemPub = kemKp.publicKey
        )

        return CompanionPairingSession(
            linkId = linkId,
            uri = uri,
            verificationCode = verificationCode,
            companionDeviceId = companionDeviceId,
            companionPlatform = normalizedPlatform,
            companionDeviceName = resolvedName
        )
    }

    fun parseCompanionPairingUri(rawUri: String): ParsedCompanionLinkUri {
        val trimmed = rawUri.trim()
        val uri = Uri.parse(trimmed)
        require(uri.scheme == "lithoq" && uri.authority == "link") {
            "Expected lithoq://link?... pairing URI."
        }
        val linkId = uri.getQueryParameter("linkId")?.trim()?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Missing linkId in pairing URI.")
        val challengeHashB64 = uri.getQueryParameter("ch")?.trim()?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Missing challenge hash in pairing URI.")
        val companionDeviceId = uri.getQueryParameter("dev")?.trim()?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Missing companion deviceId in pairing URI.")
        val companionPlatform = uri.getQueryParameter("plat")?.trim()?.uppercase()?.takeIf { it.isNotBlank() }
            ?: "DESKTOP"
        require(companionPlatform != "MOBILE" && companionPlatform != "ANDROID" && companionPlatform != "IOS") {
            "Companion pairing rejects MOBILE targets; use primary account login for phones."
        }
        val companionName = uri.getQueryParameter("name")?.trim()?.takeIf { it.isNotBlank() }
            ?: "$companionPlatform Companion"
        val xPubB64 = uri.getQueryParameter("xk")?.trim()?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Missing companion X25519 key.")
        val kemPubB64 = uri.getQueryParameter("mk")?.trim()?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Missing companion ML-KEM-1024 key.")

        val challengeHash = decodeB64Flexible(challengeHashB64)
        require(challengeHash.size == 32) { "Companion challenge hash must be 32 bytes." }
        val xPub = decodeB64Flexible(xPubB64)
        require(xPub.size == 32) { "Companion X25519 public key must be 32 bytes." }
        val kemPub = decodeB64Flexible(kemPubB64)
        require(kemPub.size == 1568) { "Companion ML-KEM-1024 public key must be 1568 bytes." }

        val code = computeVerificationCode(linkId, challengeHash, xPub, kemPub)
        return ParsedCompanionLinkUri(
            linkId = linkId,
            challengeHashBase64 = Base64.getEncoder().encodeToString(challengeHash),
            companionDeviceId = companionDeviceId,
            companionPlatform = companionPlatform,
            companionDeviceName = companionName,
            companionX25519Pub = xPub,
            companionMlKemPub = kemPub,
            verificationCode = code
        )
    }

    suspend fun approveCompanionLinkFromPrimary(
        context: Context,
        rawPairingUri: String
    ): Result<ApproveCompanionLinkResponse> = withContext(Dispatchers.IO) {
        try {
            val parsed = parseCompanionPairingUri(rawPairingUri)
            val sessionManager = SessionManager.getInstance(context)
            val primaryDeviceId = sessionManager.getDeviceId()
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val localAccount = AccountDao(db).getAccount()
            val accountId = localAccount?.accountId ?: sessionManager.getAccountId()
                ?: throw IllegalStateException("No active local account available to authorize companion.")
            val username = localAccount?.username ?: sessionManager.getUsername().orEmpty()
            val displayName = localAccount?.displayName ?: sessionManager.getDisplayName() ?: username

            if (parsed.companionDeviceId == primaryDeviceId) {
                throw IllegalArgumentException("Cannot pair this primary phone with its own deviceId.")
            }

            val syncSeed = getOrCreateAccountSyncSeed32(context, accountId)
            val bundleBytes = try {
                val bundle = ProvisionedAccountBundle(
                    accountId = accountId,
                    username = username,
                    displayName = displayName,
                    approvedByDeviceId = primaryDeviceId,
                    syncSeedBase64 = Base64.getEncoder().encodeToString(syncSeed),
                    syncCallsEnabled = CallHistoryRepository.getInstance(context).isLocalHistoryEnabled()
                )
                json.encodeToString(bundle).toByteArray(StandardCharsets.UTF_8)
            } finally {
                SecureZeroizer.wipe(syncSeed)
            }

            val wrappedBundle = try {
                wrapProvisioningBundle(
                    linkId = parsed.linkId,
                    accountId = accountId,
                    companionDeviceId = parsed.companionDeviceId,
                    companionX25519Pub = parsed.companionX25519Pub,
                    companionMlKemPub = parsed.companionMlKemPub,
                    plaintextBundle = bundleBytes
                )
            } finally {
                SecureZeroizer.wipe(bundleBytes)
            }

            val req = ApproveCompanionLinkRequest(
                linkId = parsed.linkId,
                challengeHashBase64 = parsed.challengeHashBase64,
                companionDeviceId = parsed.companionDeviceId,
                companionPlatform = parsed.companionPlatform,
                companionDeviceName = parsed.companionDeviceName,
                wrappedProvisioningBundleBase64 = Base64.getEncoder().encodeToString(wrappedBundle)
            )

            val res = NetworkModule.execute(context) { api ->
                api.approveCompanionLink(request = req)
            }
            when (res) {
                is NetworkResult.Success -> {
                    // Push an initial E2EE delta targeted specifically for the newly approved companion
                    runCatching {
                        pushEncryptedHistoryAndCallSync(
                            context = context,
                            targetDeviceId = parsed.companionDeviceId,
                            forceCallSnapshot = true
                        )
                    }
                    Result.success(res.data)
                }
                is NetworkResult.Failure -> Result.failure(IllegalStateException(res.message))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun completeCompanionPairing(
        context: Context,
        linkId: String
    ): Result<CompanionLinkCompleteResponse> = withContext(Dispatchers.IO) {
        try {
            val securePrefs = prefs(context)
            val rawStored = securePrefs.getString(KEY_PENDING_PAIRING_PREFIX + linkId, null)
                ?: throw IllegalStateException("No local companion pairing state found for linkId.")
            val stored = json.decodeFromString<StoredCompanionEphemeralKeys>(rawStored)

            val res = NetworkModule.execute(context) { api ->
                api.completeCompanionLink(
                    platform = stored.companionPlatform,
                    deviceId = stored.companionDeviceId,
                    deviceName = Build.MODEL,
                    dpopHeader = null,
                    request = CompleteCompanionLinkRequest(
                        linkId = stored.linkId,
                        pairingSecretBase64 = stored.pairingSecretB64
                    )
                )
            }
            when (res) {
                is NetworkResult.Success -> {
                    val complete = res.data
                    val xPriv = Base64.getDecoder().decode(stored.x25519PrivateB64)
                    val kemPriv = Base64.getDecoder().decode(stored.mlKemPrivateB64)
                    val wire = decodeB64Flexible(complete.wrappedProvisioningBundleBase64)
                    val bundleBytes = try {
                        unwrapProvisioningBundle(
                            linkId = stored.linkId,
                            accountId = complete.session.accountId,
                            companionDeviceId = stored.companionDeviceId,
                            localX25519Priv = xPriv,
                            localMlKemPriv = kemPriv,
                            wire = wire
                        )
                    } finally {
                        SecureZeroizer.wipe(xPriv)
                        SecureZeroizer.wipe(kemPriv)
                    }

                    val bundle = try {
                        json.decodeFromString<ProvisionedAccountBundle>(String(bundleBytes, StandardCharsets.UTF_8))
                    } finally {
                        SecureZeroizer.wipe(bundleBytes)
                    }

                    val syncSeed = decodeB64Flexible(bundle.syncSeedBase64)
                    try {
                        require(syncSeed.size == 32) { "Invalid sync seed size in provisioning bundle." }
                        saveAccountSyncSeed32(context, bundle.accountId, syncSeed)
                    } finally {
                        SecureZeroizer.wipe(syncSeed)
                    }

                    SessionManager.getInstance(context).apply {
                        saveSession(complete.session)
                        saveDisplayName(bundle.displayName)
                    }
                    securePrefs.edit().remove(KEY_PENDING_PAIRING_PREFIX + linkId).apply()

                    runCatching { pullAndMergeEncryptedEnvelopes(context) }
                    Result.success(complete)
                }
                is NetworkResult.Failure -> Result.failure(IllegalStateException(res.message))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun pushEncryptedHistoryAndCallSync(
        context: Context,
        targetDeviceId: String? = null,
        forceCallSnapshot: Boolean = false
    ): Result<SyncExecutionReport> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            try {
                val sessionManager = SessionManager.getInstance(context)
                val accountId = sessionManager.getAccountId()
                    ?: throw IllegalStateException("Sign in before running device sync.")
                val senderDeviceId = sessionManager.getDeviceId()
                val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)

                val conversations = ConversationDao(db).getAllConversations().take(100).map {
                    SyncConversationDto(
                        conversationId = it.conversationId,
                        peerAccountId = it.peerAccountId,
                        peerUsername = it.peerUsername,
                        peerDisplayName = it.peerDisplayName,
                        lastMessage = it.lastMessage,
                        lastTimestamp = it.lastTimestamp,
                        unreadCount = it.unreadCount,
                        isPinned = it.isPinned,
                        isMuted = it.isMuted,
                        safetyNumber = it.safetyNumber,
                        isVerified = it.isVerified,
                        disappearingSeconds = it.disappearingSeconds,
                        isConfidential = it.isConfidential
                    )
                }
                val messages = MessageDao(db).getAllMessagesForBackup().takeLast(350).map {
                    SyncMessageDto(
                        messageId = it.messageId,
                        conversationId = it.conversationId,
                        senderAccountId = it.senderAccountId,
                        recipientAccountId = it.recipientAccountId,
                        content = it.content,
                        timestamp = it.timestamp,
                        status = it.status,
                        isOutgoing = it.isOutgoing,
                        sequenceNumber = it.sequenceNumber,
                        isStarred = it.isStarred,
                        isPinned = it.isPinned,
                        replyToId = it.replyToId,
                        senderDisplayName = it.senderDisplayName,
                        messageType = it.messageType,
                        expiresAt = it.expiresAt,
                        senderUsername = it.senderUsername,
                        isConfidential = it.isConfidential
                    )
                }

                val historyEnabled = CallHistoryRepository.getInstance(context).isLocalHistoryEnabled()
                val calls = if (historyEnabled) {
                    CallLogDao(db).getAllCalls(limit = 200).map {
                        SyncCallLogDto(
                            callId = it.callId,
                            peerKey = it.peerKey,
                            peerAccountId = it.peerAccountId,
                            peerDisplayName = it.peerDisplayName,
                            peerUsername = it.peerUsername,
                            direction = it.direction,
                            isVideo = it.isVideo,
                            outcome = it.outcome,
                            startedAtEpochMs = it.startedAtEpochMs,
                            connectedAtEpochMs = it.connectedAtEpochMs,
                            endedAtEpochMs = it.endedAtEpochMs,
                            durationSeconds = it.durationSeconds
                        )
                    }
                } else {
                    emptyList()
                }

                val syncSeed = getOrCreateAccountSyncSeed32(context, accountId)
                val syncKey = try {
                    SharedCryptoCore.deriveDeviceSyncKey(syncSeed, accountId)
                } finally {
                    SecureZeroizer.wipe(syncSeed)
                }

                try {
                    val epoch1 = nextPushEpoch(context, accountId)
                    val historyBytes = json.encodeToString(
                        SyncHistoryDeltaPayload(
                            conversations = conversations,
                            messages = messages
                        )
                    ).toByteArray(StandardCharsets.UTF_8)
                    val sealedHistory = SharedCryptoCore.sealSyncEnvelope(
                        syncKey32 = syncKey,
                        accountId = accountId,
                        senderDeviceId = senderDeviceId,
                        envelopeType = "HISTORY_DELTA",
                        syncEpoch = epoch1,
                        plaintext = historyBytes
                    )
                    SecureZeroizer.wipe(historyBytes)

                    val histRes = NetworkModule.execute(context) { api ->
                        api.pushDeviceSyncEnvelope(
                            request = DeviceSyncPushRequest(
                                targetDeviceId = targetDeviceId,
                                envelopeType = "HISTORY_DELTA",
                                syncEpoch = epoch1,
                                encryptedPayloadBase64 = Base64.getEncoder().encodeToString(sealedHistory)
                            )
                        )
                    }
                    if (histRes is NetworkResult.Failure) {
                        return@withLock Result.failure(IllegalStateException(histRes.message))
                    }

                    var pushedCalls = 0
                    var finalEpoch = epoch1
                    if (historyEnabled && (calls.isNotEmpty() || forceCallSnapshot)) {
                        val epoch2 = nextPushEpoch(context, accountId)
                        val callBytes = json.encodeToString(SyncCallDeltaPayload(calls = calls))
                            .toByteArray(StandardCharsets.UTF_8)
                        val sealedCalls = SharedCryptoCore.sealSyncEnvelope(
                            syncKey32 = syncKey,
                            accountId = accountId,
                            senderDeviceId = senderDeviceId,
                            envelopeType = "CALL_HISTORY_DELTA",
                            syncEpoch = epoch2,
                            plaintext = callBytes
                        )
                        SecureZeroizer.wipe(callBytes)
                        val callRes = NetworkModule.execute(context) { api ->
                            api.pushDeviceSyncEnvelope(
                                request = DeviceSyncPushRequest(
                                    targetDeviceId = targetDeviceId,
                                    envelopeType = "CALL_HISTORY_DELTA",
                                    syncEpoch = epoch2,
                                    encryptedPayloadBase64 = Base64.getEncoder().encodeToString(sealedCalls)
                                )
                            )
                        }
                        if (callRes is NetworkResult.Failure) {
                            return@withLock Result.failure(IllegalStateException(callRes.message))
                        }
                        pushedCalls = calls.size
                        finalEpoch = epoch2
                    } else if (!historyEnabled) {
                        val epoch2 = nextPushEpoch(context, accountId)
                        val purgeWire = SharedCryptoCore.sealSyncEnvelope(
                            syncKey32 = syncKey,
                            accountId = accountId,
                            senderDeviceId = senderDeviceId,
                            envelopeType = "ZERO_HISTORY_PURGE",
                            syncEpoch = epoch2,
                            plaintext = "{\"zeroHistory\":true}".toByteArray(StandardCharsets.UTF_8)
                        )
                        NetworkModule.execute(context) { api ->
                            api.pushDeviceSyncEnvelope(
                                request = DeviceSyncPushRequest(
                                    targetDeviceId = targetDeviceId,
                                    envelopeType = "ZERO_HISTORY_PURGE",
                                    syncEpoch = epoch2,
                                    encryptedPayloadBase64 = Base64.getEncoder().encodeToString(purgeWire)
                                )
                            )
                        }
                        finalEpoch = epoch2
                    }

                    Result.success(
                        SyncExecutionReport(
                            pushedHistoryCount = messages.size,
                            pushedCallCount = pushedCalls,
                            pulledConversationCount = 0,
                            pulledMessageCount = 0,
                            pulledCallCount = 0,
                            cryptoEngine = SharedCryptoCore.activeEngine(),
                            epoch = finalEpoch
                        )
                    )
                } finally {
                    SecureZeroizer.wipe(syncKey)
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    suspend fun pullAndMergeEncryptedEnvelopes(context: Context): Result<SyncExecutionReport> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            try {
                val sessionManager = SessionManager.getInstance(context)
                val accountId = sessionManager.getAccountId()
                    ?: throw IllegalStateException("No active account session.")
                val securePrefs = prefs(context)
                val afterSeq = securePrefs.getLong(KEY_LAST_PULL_SEQ + accountId, 0L)

                val pullRes = NetworkModule.execute(context) { api ->
                    api.pullDeviceSyncEnvelopes(afterSeq = afterSeq)
                }
                val envelopes = when (pullRes) {
                    is NetworkResult.Success -> pullRes.data
                    is NetworkResult.Failure -> return@withLock Result.failure(IllegalStateException(pullRes.message))
                }
                if (envelopes.isEmpty()) {
                    return@withLock Result.success(
                        SyncExecutionReport(
                            pushedHistoryCount = 0,
                            pushedCallCount = 0,
                            pulledConversationCount = 0,
                            pulledMessageCount = 0,
                            pulledCallCount = 0,
                            cryptoEngine = SharedCryptoCore.activeEngine(),
                            epoch = afterSeq
                        )
                    )
                }

                val seed = loadAccountSyncSeed32OrNull(context, accountId)
                    ?: return@withLock Result.failure(IllegalStateException("Missing device sync seed for account $accountId; re-link companion or push sync."))
                val syncKey = try {
                    SharedCryptoCore.deriveDeviceSyncKey(seed, accountId)
                } finally {
                    SecureZeroizer.wipe(seed)
                }

                var mergedConversations = 0
                var mergedMessages = 0
                var mergedCalls = 0
                var maxSeq = afterSeq
                val ackIds = mutableListOf<String>()

                try {
                    val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                    val convDao = ConversationDao(db)
                    val msgDao = MessageDao(db)
                    val callDao = CallLogDao(db)
                    val localHistoryEnabled = CallHistoryRepository.getInstance(context).isLocalHistoryEnabled()

                    for (env in envelopes) {
                        val wire = runCatching { decodeB64Flexible(env.encryptedPayloadBase64) }.getOrNull()
                        val pt = if (wire != null) {
                            runCatching {
                                SharedCryptoCore.openSyncEnvelope(
                                    syncKey32 = syncKey,
                                    accountId = accountId,
                                    senderDeviceId = env.senderDeviceId,
                                    envelopeType = env.envelopeType,
                                    syncEpoch = env.syncEpoch,
                                    wire = wire
                                )
                            }.getOrNull()
                        } else null

                        if (pt == null) {
                            // Quarantine/skip malformed or rotated-seed envelope so valid subsequent envelopes still sync.
                            ackIds.add(env.envelopeId)
                            if (env.serverSeq > maxSeq) maxSeq = env.serverSeq
                            continue
                        }

                        try {
                            when (env.envelopeType.uppercase()) {
                                "HISTORY_DELTA", "FULL_SNAPSHOT" -> {
                                    val delta = json.decodeFromString<SyncHistoryDeltaPayload>(String(pt, StandardCharsets.UTF_8))
                                    for (c in delta.conversations) {
                                        val existing = convDao.getConversation(c.conversationId)
                                        if (existing == null || c.lastTimestamp > existing.lastTimestamp) {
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
                                                    isConfidential = c.isConfidential
                                                )
                                            )
                                            mergedConversations++
                                        }
                                    }
                                    for (m in delta.messages) {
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
                                                    expiresAt = m.expiresAt,
                                                    senderUsername = m.senderUsername,
                                                    isConfidential = m.isConfidential
                                                )
                                            )
                                            mergedMessages++
                                        }
                                    }
                                }
                                "CALL_HISTORY_DELTA" -> {
                                    if (localHistoryEnabled) {
                                        val delta = json.decodeFromString<SyncCallDeltaPayload>(String(pt, StandardCharsets.UTF_8))
                                        for (call in delta.calls) {
                                            callDao.insertOrUpdate(
                                                CallLogEntity(
                                                    callId = call.callId,
                                                    peerKey = call.peerKey,
                                                    peerAccountId = call.peerAccountId,
                                                    peerDisplayName = call.peerDisplayName,
                                                    peerUsername = call.peerUsername,
                                                    direction = call.direction,
                                                    isVideo = call.isVideo,
                                                    outcome = call.outcome,
                                                    startedAtEpochMs = call.startedAtEpochMs,
                                                    connectedAtEpochMs = call.connectedAtEpochMs,
                                                    endedAtEpochMs = call.endedAtEpochMs,
                                                    durationSeconds = call.durationSeconds
                                                )
                                            )
                                            mergedCalls++
                                        }
                                    }
                                }
                                "ZERO_HISTORY_PURGE" -> {
                                    callDao.clearAll()
                                }
                            }
                        } finally {
                            SecureZeroizer.wipe(pt)
                        }
                        ackIds.add(env.envelopeId)
                        if (env.serverSeq > maxSeq) maxSeq = env.serverSeq
                    }
                } finally {
                    SecureZeroizer.wipe(syncKey)
                }

                if (ackIds.isNotEmpty()) {
                    val ackRes = runCatching {
                        NetworkModule.execute(context) { api ->
                            api.ackDeviceSyncEnvelopes(request = DeviceSyncAckRequest(envelopeIds = ackIds))
                        }
                    }.getOrNull()
                    if (ackRes is NetworkResult.Success) {
                        securePrefs.edit().putLong(KEY_LAST_PULL_SEQ + accountId, maxSeq).apply()
                    }
                }

                Result.success(
                    SyncExecutionReport(
                        pushedHistoryCount = 0,
                        pushedCallCount = 0,
                        pulledConversationCount = mergedConversations,
                        pulledMessageCount = mergedMessages,
                        pulledCallCount = mergedCalls,
                        cryptoEngine = SharedCryptoCore.activeEngine(),
                        epoch = maxSeq
                    )
                )
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    fun clearLocalSyncState(context: Context) {
        prefs(context).edit().clear().apply()
    }

    private fun wrapProvisioningBundle(
        linkId: String,
        accountId: String,
        companionDeviceId: String,
        companionX25519Pub: ByteArray,
        companionMlKemPub: ByteArray,
        plaintextBundle: ByteArray
    ): ByteArray {
        val ephDh = Curve25519Engine.generateX25519KeyPair(CSPRNG)
        val dhSecret = Curve25519Engine.computeSharedSecret(ephDh.privateKey, companionX25519Pub)
        val kemEnc = MlKemEngine.encapsulate(companionMlKemPub, CSPRNG)

        val ikm = ByteArray(dhSecret.size + kemEnc.sharedSecret.size)
        System.arraycopy(dhSecret, 0, ikm, 0, dhSecret.size)
        System.arraycopy(kemEnc.sharedSecret, 0, ikm, dhSecret.size, kemEnc.sharedSecret.size)

        val wrapKey = SharedCryptoCore.hkdfSha3512(
            ikm = ikm,
            salt = accountId.toByteArray(StandardCharsets.UTF_8),
            info = PROVISION_KDF_INFO,
            outputLength = 32
        )
        SecureZeroizer.wipe(ephDh.privateKey)
        SecureZeroizer.wipe(dhSecret)
        SecureZeroizer.wipe(kemEnc.sharedSecret)
        SecureZeroizer.wipe(ikm)

        try {
            val iv = ByteArray(12).also { CSPRNG.nextBytes(it) }
            val aad = "LITHOQ-LINK-V1|$linkId|$accountId|$companionDeviceId".toByteArray(StandardCharsets.UTF_8)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(wrapKey, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            val ct = cipher.doFinal(plaintextBundle)

            return ByteArrayOutputStream().use { baos ->
                DataOutputStream(baos).use { dos ->
                    dos.write(BUNDLE_MAGIC)
                    dos.writeByte(BUNDLE_VERSION.toInt())
                    dos.write(ephDh.publicKey)
                    dos.writeShort(kemEnc.cipherText.size)
                    dos.write(kemEnc.cipherText)
                    dos.write(iv)
                    dos.writeInt(ct.size)
                    dos.write(ct)
                    dos.flush()
                    baos.toByteArray()
                }
            }
        } finally {
            SecureZeroizer.wipe(wrapKey)
        }
    }

    private fun unwrapProvisioningBundle(
        linkId: String,
        accountId: String,
        companionDeviceId: String,
        localX25519Priv: ByteArray,
        localMlKemPriv: ByteArray,
        wire: ByteArray
    ): ByteArray {
        ByteArrayInputStream(wire).use { bais ->
            DataInputStream(bais).use { dis ->
                val magic = ByteArray(4).also { dis.readFully(it) }
                if (!magic.contentEquals(BUNDLE_MAGIC)) {
                    throw SecurityException("Invalid companion provisioning bundle magic.")
                }
                val version = dis.readByte()
                if (version != BUNDLE_VERSION) {
                    throw SecurityException("Unsupported provisioning bundle version: $version")
                }
                val ephPub = ByteArray(32).also { dis.readFully(it) }
                val kemCtLen = dis.readShort().toInt() and 0xFFFF
                val kemCt = ByteArray(kemCtLen).also { dis.readFully(it) }
                val iv = ByteArray(12).also { dis.readFully(it) }
                val ctLen = dis.readInt()
                require(ctLen > 16 && ctLen <= wire.size) { "Invalid provisioning ciphertext length." }
                val ct = ByteArray(ctLen).also { dis.readFully(it) }

                val dhSecret = Curve25519Engine.computeSharedSecret(localX25519Priv, ephPub)
                val kemSecret = MlKemEngine.decapsulate(kemCt, localMlKemPriv)
                val ikm = ByteArray(dhSecret.size + kemSecret.size)
                System.arraycopy(dhSecret, 0, ikm, 0, dhSecret.size)
                System.arraycopy(kemSecret, 0, ikm, dhSecret.size, kemSecret.size)

                val wrapKey = SharedCryptoCore.hkdfSha3512(
                    ikm = ikm,
                    salt = accountId.toByteArray(StandardCharsets.UTF_8),
                    info = PROVISION_KDF_INFO,
                    outputLength = 32
                )
                SecureZeroizer.wipe(dhSecret)
                SecureZeroizer.wipe(kemSecret)
                SecureZeroizer.wipe(ikm)

                try {
                    val aad = "LITHOQ-LINK-V1|$linkId|$accountId|$companionDeviceId"
                        .toByteArray(StandardCharsets.UTF_8)
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(wrapKey, "AES"), GCMParameterSpec(128, iv))
                    cipher.updateAAD(aad)
                    return cipher.doFinal(ct)
                } finally {
                    SecureZeroizer.wipe(wrapKey)
                }
            }
        }
    }

    private fun getOrCreateAccountSyncSeed32(context: Context, accountId: String): ByteArray {
        val securePrefs = prefs(context)
        val existingB64 = securePrefs.getString(KEY_SYNC_SEED_B64 + accountId, null)
        if (!existingB64.isNullOrBlank()) {
            val decoded = decodeB64Flexible(existingB64)
            if (decoded.size == 32) return decoded
        }
        val fresh = ByteArray(32).also { CSPRNG.nextBytes(it) }
        return try {
            saveAccountSyncSeed32(context, accountId, fresh)
            fresh.copyOf()
        } finally {
            SecureZeroizer.wipe(fresh)
        }
    }

    private fun loadAccountSyncSeed32OrNull(context: Context, accountId: String): ByteArray? {
        val existingB64 = prefs(context).getString(KEY_SYNC_SEED_B64 + accountId, null) ?: return null
        val decoded = runCatching { decodeB64Flexible(existingB64) }.getOrNull() ?: return null
        return decoded.takeIf { it.size == 32 }
    }

    private fun saveAccountSyncSeed32(context: Context, accountId: String, seed32: ByteArray) {
        prefs(context).edit()
            .putString(KEY_SYNC_SEED_B64 + accountId, Base64.getEncoder().encodeToString(seed32))
            .apply()
    }

    private fun nextPushEpoch(context: Context, accountId: String): Long {
        val securePrefs = prefs(context)
        val prev = securePrefs.getLong(KEY_LAST_PUSH_EPOCH + accountId, 0L)
        val next = maxOf(System.currentTimeMillis(), prev + 1L)
        securePrefs.edit().putLong(KEY_LAST_PUSH_EPOCH + accountId, next).apply()
        return next
    }

    private fun computeVerificationCode(
        linkId: String,
        challengeHash: ByteArray,
        xPub: ByteArray,
        kemPub: ByteArray
    ): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(linkId.toByteArray(StandardCharsets.UTF_8))
        md.update(challengeHash)
        md.update(xPub)
        md.update(kemPub)
        val d = md.digest()
        val num = (((d[0].toInt() and 0x7F) shl 24) or
            ((d[1].toInt() and 0xFF) shl 16) or
            ((d[2].toInt() and 0xFF) shl 8) or
            (d[3].toInt() and 0xFF)) % 1_000_000
        return String.format("%06d", num)
    }

    private fun decodeB64Flexible(raw: String): ByteArray {
        val cleaned = raw.trim()
        return if (cleaned.contains('-') || cleaned.contains('_')) {
            Base64.getUrlDecoder().decode(cleaned)
        } else {
            Base64.getDecoder().decode(cleaned)
        }
    }
}
