package app.platform.client.core.sync

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.crypto.pqc.MlKemEngine
import app.platform.client.core.crypto.shared.SharedCryptoCore
import app.platform.client.core.crypto.transparency.ContinuityAndGossipCodec
import app.platform.client.core.database.dao.AccountDao
import app.platform.client.core.database.dao.CallLogDao
import app.platform.client.core.database.dao.CallLogEntity
import app.platform.client.core.database.dao.ConversationDao
import app.platform.client.core.database.dao.ConversationRecord
import app.platform.client.core.database.dao.GroupMemberDao
import app.platform.client.core.database.dao.IdentityKeyDao
import app.platform.client.core.database.dao.MessageDao
import app.platform.client.core.database.dao.MessageRecord
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.database.polls.PollWireCodec
import app.platform.client.core.text.LithoqMentionMatcher
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.ApproveCompanionLinkRequest
import app.platform.client.core.network.api.ApproveCompanionLinkResponse
import app.platform.client.core.network.api.CompleteCompanionLinkRequest
import app.platform.client.core.network.api.CompanionLinkCompleteResponse
import app.platform.client.core.network.api.DeviceSyncAckRequest
import app.platform.client.core.network.api.DeviceSyncEnvelopeResponse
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
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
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
    private const val KEY_LOCAL_SYNC_SIGNING_KEYS = "local_sync_signing_keys_"
    private const val KEY_PINNED_PEER_SYNC_KEY = "pinned_peer_sync_key_"
    private const val KEY_PINNED_SENDER_EPOCH = "pinned_sender_epoch_"
    private const val KEY_PINNED_PRIMARY_DEVICE_ID = "pinned_primary_device_id_"

    private val PRIVILEGED_PRIMARY_ENVELOPES = setOf("ZERO_HISTORY_PURGE", "KEY_SYNC")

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
        val companionSigKeyHashBase64: String? = null,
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
        val issuedAtEpochMs: Long = System.currentTimeMillis(),
        val primaryEd25519PublicKeyBase64: String? = null,
        val primaryMldsaPublicKeyBase64: String? = null,
        val primaryKyberPublicKeyBase64: String? = null,
        val primaryContinuitySignatureBase64: String? = null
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

    @Serializable
    private data class StoredLocalSyncSigningKeys(
        val ed25519PublicB64: String,
        val ed25519PrivateB64: String,
        val mldsaPublicB64: String,
        val mldsaPrivateB64: String
    )

    @Serializable
    private data class StoredPinnedPeerSyncKey(
        val deviceId: String,
        val role: String,
        val ed25519PublicB64: String? = null,
        val mldsaPublicB64: String? = null,
        val companionSigKeyHashB64: String? = null
    )

    private data class LocalSyncSigningKeyMaterial(
        val ed25519PublicKey: ByteArray,
        val ed25519PrivateKey: ByteArray,
        val mldsaPublicKey: ByteArray,
        val mldsaPrivateKey: ByteArray,
        val kyberPublicKey: ByteArray? = null,
        val continuitySignature: ByteArray? = null
    ) {
        fun wipePrivate() {
            SecureZeroizer.wipe(ed25519PrivateKey)
            SecureZeroizer.wipe(mldsaPrivateKey)
        }
    }

    internal data class PinnedSyncPeerKeys(
        val deviceId: String,
        val role: String,
        val ed25519PublicKey: ByteArray? = null,
        val mldsaPublicKey: ByteArray? = null,
        val companionSigKeyHash: ByteArray? = null,
        val lastSeenEpoch: Long = 0L
    )

    internal data class VerifiedPulledEnvelopeResult(
        val plaintext: ByteArray,
        val resolvedRole: String,
        val resolvedEd25519PublicKey: ByteArray?,
        val resolvedMldsaPublicKey: ByteArray?,
        val newlyPromotedCompanionKeys: Boolean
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

        val signingKeys = getOrCreatePrefsSyncSigningKeys(context, companionDeviceId)
        val companionSigKeyHash = try {
            SharedCryptoCore.computeCompanionSigningKeyHash(
                mldsaPublicKey = signingKeys.mldsaPublicKey,
                ed25519PublicKey = signingKeys.ed25519PublicKey
            )
        } finally {
            signingKeys.wipePrivate()
        }
        val sigKeyHashB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(companionSigKeyHash)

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
            .appendQueryParameter("ds", sigKeyHashB64)
            .build()
            .toString()

        val verificationCode = computeVerificationCode(
            linkId = linkId,
            challengeHash = challengeHash,
            xPub = dhKp.publicKey,
            kemPub = kemKp.publicKey,
            companionSigKeyHash = companionSigKeyHash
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
        val dsB64 = uri.getQueryParameter("ds")?.trim()?.takeIf { it.isNotBlank() }
        val companionSigKeyHash = dsB64?.let {
            val decoded = decodeB64Flexible(it)
            require(decoded.size == 32) { "Companion signing key hash (ds) must be 32 bytes." }
            decoded
        }

        val code = computeVerificationCode(linkId, challengeHash, xPub, kemPub, companionSigKeyHash)
        return ParsedCompanionLinkUri(
            linkId = linkId,
            challengeHashBase64 = Base64.getEncoder().encodeToString(challengeHash),
            companionDeviceId = companionDeviceId,
            companionPlatform = companionPlatform,
            companionDeviceName = companionName,
            companionX25519Pub = xPub,
            companionMlKemPub = kemPub,
            companionSigKeyHashBase64 = companionSigKeyHash?.let { Base64.getEncoder().encodeToString(it) },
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

            val primaryKeys = resolveLocalSyncSigningKeys(
                context = context,
                deviceId = primaryDeviceId,
                db = db
            )
            val primaryEdPubB64 = Base64.getEncoder().encodeToString(primaryKeys.ed25519PublicKey)
            val primaryMldsaPubB64 = Base64.getEncoder().encodeToString(primaryKeys.mldsaPublicKey)
            val primaryKyberPubB64 = primaryKeys.kyberPublicKey?.let { Base64.getEncoder().encodeToString(it) }
            val primaryContinuitySigB64 = primaryKeys.continuitySignature?.let { Base64.getEncoder().encodeToString(it) }
            primaryKeys.wipePrivate()

            val syncSeed = getOrCreateAccountSyncSeed32(context, accountId)
            val bundleBytes = try {
                val bundle = ProvisionedAccountBundle(
                    version = 2,
                    accountId = accountId,
                    username = username,
                    displayName = displayName,
                    approvedByDeviceId = primaryDeviceId,
                    syncSeedBase64 = Base64.getEncoder().encodeToString(syncSeed),
                    syncCallsEnabled = CallHistoryRepository.getInstance(context).isLocalHistoryEnabled(),
                    primaryEd25519PublicKeyBase64 = primaryEdPubB64,
                    primaryMldsaPublicKeyBase64 = primaryMldsaPubB64,
                    primaryKyberPublicKeyBase64 = primaryKyberPubB64,
                    primaryContinuitySignatureBase64 = primaryContinuitySigB64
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
                wrappedProvisioningBundleBase64 = Base64.getEncoder().encodeToString(wrappedBundle),
                companionSigKeyHashBase64 = parsed.companionSigKeyHashBase64,
                primaryEd25519PublicKeyBase64 = primaryEdPubB64,
                primaryMldsaPublicKeyBase64 = primaryMldsaPubB64
            )

            val res = NetworkModule.execute(context) { api ->
                api.approveCompanionLink(request = req)
            }
            when (res) {
                is NetworkResult.Success -> {
                    val securePrefs = prefs(context)
                    securePrefs.edit()
                        .putString(KEY_PINNED_PRIMARY_DEVICE_ID + accountId, primaryDeviceId)
                        .apply()
                    if (!parsed.companionSigKeyHashBase64.isNullOrBlank()) {
                        savePinnedPeerSyncKey(
                            securePrefs = securePrefs,
                            accountId = accountId,
                            peer = StoredPinnedPeerSyncKey(
                                deviceId = parsed.companionDeviceId,
                                role = "COMPANION",
                                companionSigKeyHashB64 = parsed.companionSigKeyHashBase64
                            )
                        )
                    }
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

            val companionKeys = getOrCreatePrefsSyncSigningKeys(context, stored.companionDeviceId)
            val companionEdPubB64 = Base64.getEncoder().encodeToString(companionKeys.ed25519PublicKey)
            val companionMldsaPubB64 = Base64.getEncoder().encodeToString(companionKeys.mldsaPublicKey)
            companionKeys.wipePrivate()

            val res = NetworkModule.execute(context) { api ->
                api.completeCompanionLink(
                    platform = stored.companionPlatform,
                    deviceId = stored.companionDeviceId,
                    deviceName = Build.MODEL,
                    dpopHeader = null,
                    request = CompleteCompanionLinkRequest(
                        linkId = stored.linkId,
                        pairingSecretBase64 = stored.pairingSecretB64,
                        companionEd25519PublicKeyBase64 = companionEdPubB64,
                        companionMldsaPublicKeyBase64 = companionMldsaPubB64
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
                    require(bundle.accountId.equals(complete.session.accountId, ignoreCase = true)) {
                        "Provisioning bundle accountId mismatch."
                    }

                    val masterRecoveryPub = runCatching {
                        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                        AccountDao(db).getAccount()?.masterRecoveryPublicKey
                    }.getOrNull()
                    val verifiedPrimaryKeys = verifyPrimaryProvisioningKeys(
                        bundle = bundle,
                        response = complete,
                        masterRecoveryPublicKey = masterRecoveryPub
                    )
                    if (verifiedPrimaryKeys != null && bundle.approvedByDeviceId.isNotBlank()) {
                        savePinnedPeerSyncKey(
                            securePrefs = securePrefs,
                            accountId = bundle.accountId,
                            peer = StoredPinnedPeerSyncKey(
                                deviceId = bundle.approvedByDeviceId,
                                role = "PRIMARY",
                                ed25519PublicB64 = Base64.getEncoder().encodeToString(verifiedPrimaryKeys.first),
                                mldsaPublicB64 = Base64.getEncoder().encodeToString(verifiedPrimaryKeys.second)
                            )
                        )
                        securePrefs.edit()
                            .putString(KEY_PINNED_PRIMARY_DEVICE_ID + bundle.accountId, bundle.approvedByDeviceId)
                            .apply()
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

                val signingKeys = resolveLocalSyncSigningKeys(
                    context = context,
                    deviceId = senderDeviceId,
                    db = db
                )
                try {
                    val epoch1 = nextPushEpoch(context, accountId)
                    val historyBytes = json.encodeToString(
                        SyncHistoryDeltaPayload(
                            conversations = conversations,
                            messages = messages
                        )
                    ).toByteArray(StandardCharsets.UTF_8)
                    val histRes = try {
                        pushSignedV2Envelope(
                            context = context,
                            syncKey = syncKey,
                            accountId = accountId,
                            senderDeviceId = senderDeviceId,
                            targetDeviceId = targetDeviceId,
                            envelopeType = "HISTORY_DELTA",
                            syncEpoch = epoch1,
                            plaintext = historyBytes,
                            signingKeys = signingKeys
                        )
                    } finally {
                        SecureZeroizer.wipe(historyBytes)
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
                        val callRes = try {
                            pushSignedV2Envelope(
                                context = context,
                                syncKey = syncKey,
                                accountId = accountId,
                                senderDeviceId = senderDeviceId,
                                targetDeviceId = targetDeviceId,
                                envelopeType = "CALL_HISTORY_DELTA",
                                syncEpoch = epoch2,
                                plaintext = callBytes,
                                signingKeys = signingKeys
                            )
                        } finally {
                            SecureZeroizer.wipe(callBytes)
                        }
                        if (callRes is NetworkResult.Failure) {
                            return@withLock Result.failure(IllegalStateException(callRes.message))
                        }
                        pushedCalls = calls.size
                        finalEpoch = epoch2
                    } else if (!historyEnabled) {
                        val epoch2 = nextPushEpoch(context, accountId)
                        val purgeBytes = "{\"zeroHistory\":true}".toByteArray(StandardCharsets.UTF_8)
                        val purgeRes = pushSignedV2Envelope(
                            context = context,
                            syncKey = syncKey,
                            accountId = accountId,
                            senderDeviceId = senderDeviceId,
                            targetDeviceId = targetDeviceId,
                            envelopeType = "ZERO_HISTORY_PURGE",
                            syncEpoch = epoch2,
                            plaintext = purgeBytes,
                            signingKeys = signingKeys
                        )
                        if (purgeRes is NetworkResult.Failure) {
                            return@withLock Result.failure(IllegalStateException(purgeRes.message))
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
                    signingKeys.wipePrivate()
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

                    val pinnedPrimaryDeviceId = securePrefs.getString(KEY_PINNED_PRIMARY_DEVICE_ID + accountId, null)
                    for (env in envelopes) {
                        val pinnedPeer = loadPinnedPeerSyncKey(securePrefs, accountId, env.senderDeviceId)
                        val verified = runCatching {
                            verifyAndOpenPulledEnvelope(
                                syncKey32 = syncKey,
                                accountId = accountId,
                                envelope = env,
                                pinnedPeer = pinnedPeer,
                                pinnedPrimaryDeviceId = pinnedPrimaryDeviceId
                            )
                        }.getOrNull()

                        if (verified == null) {
                            // Quarantine/skip tampered, unauthenticated, downgraded, or rotated-seed envelope.
                            ackIds.add(env.envelopeId)
                            if (env.serverSeq > maxSeq) maxSeq = env.serverSeq
                            continue
                        }

                        if (verified.newlyPromotedCompanionKeys
                            && verified.resolvedEd25519PublicKey != null
                            && verified.resolvedMldsaPublicKey != null
                        ) {
                            savePinnedPeerSyncKey(
                                securePrefs = securePrefs,
                                accountId = accountId,
                                peer = StoredPinnedPeerSyncKey(
                                    deviceId = env.senderDeviceId,
                                    role = verified.resolvedRole,
                                    ed25519PublicB64 = Base64.getEncoder().encodeToString(verified.resolvedEd25519PublicKey),
                                    mldsaPublicB64 = Base64.getEncoder().encodeToString(verified.resolvedMldsaPublicKey),
                                    companionSigKeyHashB64 = pinnedPeer?.companionSigKeyHash
                                        ?.let { Base64.getEncoder().encodeToString(it) }
                                )
                            )
                        }
                        if (env.syncEpoch > (pinnedPeer?.lastSeenEpoch ?: 0L)) {
                            securePrefs.edit()
                                .putLong(KEY_PINNED_SENDER_EPOCH + accountId + "_" + env.senderDeviceId, env.syncEpoch)
                                .apply()
                        }

                        val pt = verified.plaintext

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
                                                    isConfidential = c.isConfidential,
                                                    unreadMentionCount = existing?.unreadMentionCount ?: 0
                                                )
                                            )
                                            mergedConversations++
                                        }
                                    }
                                    val viewerUsername = SessionManager.getInstance(context).getUsername()
                                        ?.takeIf { it.isNotBlank() }
                                        ?: AccountDao(db).getAccount()?.username
                                    val groupMemberDao = GroupMemberDao(db)
                                    val roleCache = HashMap<String, String?>()
                                    val syncedMentionConvIds = HashSet<String>()
                                    for (m in delta.messages) {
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
                                                    senderUsername = m.senderUsername,
                                                    isConfidential = m.isConfidential,
                                                    mentionsMe = mentionsMe
                                                )
                                            )
                                            if (mentionsMe && m.status != "READ") {
                                                syncedMentionConvIds.add(m.conversationId)
                                            }
                                            mergedMessages++
                                        }
                                    }
                                    syncedMentionConvIds.forEach { convId ->
                                        msgDao.refreshConversationUnreadMentionCount(convId)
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

    internal fun verifyPrimaryProvisioningKeys(
        bundle: ProvisionedAccountBundle,
        response: CompanionLinkCompleteResponse,
        masterRecoveryPublicKey: ByteArray?
    ): Pair<ByteArray, ByteArray>? {
        val bundleEd = bundle.primaryEd25519PublicKeyBase64?.takeIf { it.isNotBlank() }?.let { decodeB64Flexible(it) }
        val bundleMldsa = bundle.primaryMldsaPublicKeyBase64?.takeIf { it.isNotBlank() }?.let { decodeB64Flexible(it) }
        val respEd = response.primaryEd25519PublicKeyBase64?.takeIf { it.isNotBlank() }?.let { decodeB64Flexible(it) }
        val respMldsa = response.primaryMldsaPublicKeyBase64?.takeIf { it.isNotBlank() }?.let { decodeB64Flexible(it) }

        if (bundleEd != null && respEd != null && !bundleEd.contentEquals(respEd)) {
            throw SecurityException("Server response primary Ed25519 key conflicts with E2EE provisioning bundle.")
        }
        if (bundleMldsa != null && respMldsa != null && !bundleMldsa.contentEquals(respMldsa)) {
            throw SecurityException("Server response primary ML-DSA-44 key conflicts with E2EE provisioning bundle.")
        }

        val effectiveEd = bundleEd ?: respEd ?: return null
        val effectiveMldsa = bundleMldsa ?: respMldsa ?: return null
        require(effectiveEd.size == 32) { "Primary Ed25519 signing key must be 32 bytes." }

        if (masterRecoveryPublicKey != null && masterRecoveryPublicKey.isNotEmpty()
            && !bundle.primaryContinuitySignatureBase64.isNullOrBlank()
            && !bundle.primaryKyberPublicKeyBase64.isNullOrBlank()
        ) {
            val kyberPub = decodeB64Flexible(bundle.primaryKyberPublicKeyBase64)
            val continuityOk = ContinuityAndGossipCodec.verifyDeviceContinuity(
                accountId = bundle.accountId,
                deviceId = bundle.approvedByDeviceId,
                identityKeyPublic = effectiveEd,
                kyberIdentityKeyPublic = kyberPub,
                continuitySignatureBase64 = bundle.primaryContinuitySignatureBase64,
                masterRecoveryPublicKey = masterRecoveryPublicKey,
                pqcIdentityKeyPublic = effectiveMldsa
            )
            if (!continuityOk) {
                throw SecurityException("Primary device ML-DSA-44 continuity signature failed verification.")
            }
        }
        return effectiveEd to effectiveMldsa
    }

    internal fun verifyAndOpenPulledEnvelope(
        syncKey32: ByteArray,
        accountId: String,
        envelope: DeviceSyncEnvelopeResponse,
        pinnedPeer: PinnedSyncPeerKeys?,
        pinnedPrimaryDeviceId: String? = null
    ): VerifiedPulledEnvelopeResult {
        val wire = decodeB64Flexible(envelope.encryptedPayloadBase64)
        val normalizedType = envelope.envelopeType.trim().uppercase(Locale.ROOT)
        val detectedVer = SharedCryptoCore.parseSyncEnvelopeVersion(wire)

        val respEd = envelope.senderEd25519PublicKeyBase64?.takeIf { it.isNotBlank() }?.let { decodeB64Flexible(it) }
        val respMldsa = envelope.senderMldsaPublicKeyBase64?.takeIf { it.isNotBlank() }?.let { decodeB64Flexible(it) }

        val effectiveEd: ByteArray?
        val effectiveMldsa: ByteArray?
        val effectiveRole: String
        var newlyPromoted = false

        if (pinnedPeer?.ed25519PublicKey != null && pinnedPeer.mldsaPublicKey != null) {
            if (respEd != null && !respEd.contentEquals(pinnedPeer.ed25519PublicKey)) {
                throw SecurityException("Sender Ed25519 signing key mismatch against locally pinned key.")
            }
            if (respMldsa != null && !respMldsa.contentEquals(pinnedPeer.mldsaPublicKey)) {
                throw SecurityException("Sender ML-DSA-44 signing key mismatch against locally pinned key.")
            }
            effectiveEd = pinnedPeer.ed25519PublicKey
            effectiveMldsa = pinnedPeer.mldsaPublicKey
            effectiveRole = pinnedPeer.role.uppercase(Locale.ROOT)
        } else if (pinnedPeer?.companionSigKeyHash != null) {
            if (respEd == null || respMldsa == null) {
                throw SecurityException("Missing companion Ed25519 or ML-DSA-44 public key for QR-pinned peer.")
            }
            val computedHash = SharedCryptoCore.computeCompanionSigningKeyHash(respMldsa, respEd)
            if (!MessageDigest.isEqual(computedHash, pinnedPeer.companionSigKeyHash)) {
                throw SecurityException("Companion signing keys do not match QR commitment hash.")
            }
            effectiveEd = respEd
            effectiveMldsa = respMldsa
            effectiveRole = pinnedPeer.role.uppercase(Locale.ROOT)
            newlyPromoted = true
        } else {
            effectiveEd = respEd
            effectiveMldsa = respMldsa
            effectiveRole = envelope.senderDeviceRole?.trim()?.uppercase(Locale.ROOT) ?: "COMPANION"
        }

        if (normalizedType in PRIVILEGED_PRIMARY_ENVELOPES) {
            val respRole = envelope.senderDeviceRole?.trim()?.uppercase(Locale.ROOT)
            val matchesPinnedPrimary = pinnedPrimaryDeviceId == null || pinnedPrimaryDeviceId == envelope.senderDeviceId.trim()
            if (effectiveRole != "PRIMARY" || respRole != "PRIMARY" || !matchesPinnedPrimary) {
                throw SecurityException("Only an authenticated PRIMARY device may publish $normalizedType envelopes.")
            }
        }

        val lastEpoch = pinnedPeer?.lastSeenEpoch ?: 0L
        if (lastEpoch > 0L && envelope.syncEpoch <= lastEpoch) {
            throw SecurityException("Sync epoch replay or rollback detected for sender ${envelope.senderDeviceId}.")
        }

        if (envelope.formatVersion >= SharedCryptoCore.SYNC_ENVELOPE_VERSION_V2
            && detectedVer != SharedCryptoCore.SYNC_ENVELOPE_VERSION_V2
        ) {
            throw SecurityException("Mismatched LQSY envelope formatVersion metadata.")
        }

        if (detectedVer == SharedCryptoCore.SYNC_ENVELOPE_VERSION_V1) {
            val hasV2PinOrKey = pinnedPeer?.ed25519PublicKey != null
                || pinnedPeer?.companionSigKeyHash != null
                || respEd != null
                || respMldsa != null
                || envelope.formatVersion >= SharedCryptoCore.SYNC_ENVELOPE_VERSION_V2
            if (hasV2PinOrKey) {
                throw SecurityException("Unsigned LQSY v1 downgrade rejected; LQSY v2 signature required.")
            }
            val plaintext = SharedCryptoCore.openSyncEnvelope(
                syncKey32 = syncKey32,
                accountId = accountId,
                senderDeviceId = envelope.senderDeviceId,
                envelopeType = envelope.envelopeType,
                syncEpoch = envelope.syncEpoch,
                wire = wire
            )
            return VerifiedPulledEnvelopeResult(
                plaintext = plaintext,
                resolvedRole = effectiveRole,
                resolvedEd25519PublicKey = effectiveEd,
                resolvedMldsaPublicKey = effectiveMldsa,
                newlyPromotedCompanionKeys = newlyPromoted
            )
        }

        if (detectedVer != SharedCryptoCore.SYNC_ENVELOPE_VERSION_V2) {
            throw SecurityException("Unsupported LQSY envelope version: $detectedVer")
        }

        if (!envelope.payloadSha3512.isNullOrBlank()) {
            val actualDigest = SharedCryptoCore.sha3_512Hex(wire)
                .lowercase(Locale.ROOT)
                .toByteArray(StandardCharsets.UTF_8)
            val expectedDigest = envelope.payloadSha3512.trim()
                .lowercase(Locale.ROOT)
                .toByteArray(StandardCharsets.UTF_8)
            if (!MessageDigest.isEqual(actualDigest, expectedDigest)) {
                throw SecurityException("LQSY v2 SHA3-512 integrity digest mismatch.")
            }
        }

        if (effectiveEd == null || effectiveMldsa == null) {
            throw SecurityException("Missing pinned or verified signing keys for LQSY v2 envelope.")
        }

        val plaintext = SharedCryptoCore.verifyAndOpenSyncEnvelopeV2(
            syncKey32 = syncKey32,
            accountId = accountId,
            senderDeviceId = envelope.senderDeviceId,
            envelopeType = normalizedType,
            syncEpoch = envelope.syncEpoch,
            wire = wire,
            senderEd25519PublicKey = effectiveEd,
            senderMldsaPublicKey = effectiveMldsa
        )
        return VerifiedPulledEnvelopeResult(
            plaintext = plaintext,
            resolvedRole = effectiveRole,
            resolvedEd25519PublicKey = effectiveEd,
            resolvedMldsaPublicKey = effectiveMldsa,
            newlyPromotedCompanionKeys = newlyPromoted
        )
    }

    private suspend fun pushSignedV2Envelope(
        context: Context,
        syncKey: ByteArray,
        accountId: String,
        senderDeviceId: String,
        targetDeviceId: String?,
        envelopeType: String,
        syncEpoch: Long,
        plaintext: ByteArray,
        signingKeys: LocalSyncSigningKeyMaterial
    ): NetworkResult<DeviceSyncEnvelopeResponse> {
        val sealedWire = SharedCryptoCore.sealSyncEnvelopeV2(
            syncKey32 = syncKey,
            accountId = accountId,
            senderDeviceId = senderDeviceId,
            envelopeType = envelopeType,
            syncEpoch = syncEpoch,
            plaintext = plaintext,
            senderEd25519PrivateKey = signingKeys.ed25519PrivateKey,
            senderMldsaPrivateKey = signingKeys.mldsaPrivateKey,
            senderMldsaPublicKey = signingKeys.mldsaPublicKey
        )
        val sha3512 = SharedCryptoCore.sha3_512Hex(sealedWire)
        return NetworkModule.execute(context) { api ->
            api.pushDeviceSyncEnvelope(
                request = DeviceSyncPushRequest(
                    targetDeviceId = targetDeviceId,
                    envelopeType = envelopeType,
                    syncEpoch = syncEpoch,
                    encryptedPayloadBase64 = Base64.getEncoder().encodeToString(sealedWire),
                    formatVersion = SharedCryptoCore.SYNC_ENVELOPE_VERSION_V2,
                    payloadSha3512 = sha3512
                )
            )
        }
    }

    private fun resolveLocalSyncSigningKeys(
        context: Context,
        deviceId: String,
        db: SQLiteDatabase?
    ): LocalSyncSigningKeyMaterial {
        val ik = db?.let { runCatching { IdentityKeyDao(it).getIdentityKeys() }.getOrNull() }
        if (ik != null
            && ik.ed25519PublicKey.size == 32
            && ik.ed25519PrivateKey.size == 32
            && ik.mldsaPublicKey != null && ik.mldsaPublicKey.isNotEmpty()
            && ik.mldsaPrivateKey != null && ik.mldsaPrivateKey.isNotEmpty()
        ) {
            return LocalSyncSigningKeyMaterial(
                ed25519PublicKey = ik.ed25519PublicKey.copyOf(),
                ed25519PrivateKey = ik.ed25519PrivateKey.copyOf(),
                mldsaPublicKey = ik.mldsaPublicKey.copyOf(),
                mldsaPrivateKey = ik.mldsaPrivateKey.copyOf(),
                kyberPublicKey = ik.kyberPublicKey.copyOf(),
                continuitySignature = ik.continuitySignature?.copyOf()
            )
        }
        return getOrCreatePrefsSyncSigningKeys(context, deviceId)
    }

    private fun getOrCreatePrefsSyncSigningKeys(
        context: Context,
        deviceId: String
    ): LocalSyncSigningKeyMaterial {
        val securePrefs = prefs(context)
        val raw = securePrefs.getString(KEY_LOCAL_SYNC_SIGNING_KEYS + deviceId, null)
        if (!raw.isNullOrBlank()) {
            val stored = runCatching { json.decodeFromString<StoredLocalSyncSigningKeys>(raw) }.getOrNull()
            if (stored != null) {
                val edPub = runCatching { decodeB64Flexible(stored.ed25519PublicB64) }.getOrNull()
                val edPriv = runCatching { decodeB64Flexible(stored.ed25519PrivateB64) }.getOrNull()
                val mldsaPub = runCatching { decodeB64Flexible(stored.mldsaPublicB64) }.getOrNull()
                val mldsaPriv = runCatching { decodeB64Flexible(stored.mldsaPrivateB64) }.getOrNull()
                if (edPub != null && edPub.size == 32 && edPriv != null && edPriv.size == 32
                    && mldsaPub != null && mldsaPub.isNotEmpty() && mldsaPriv != null && mldsaPriv.isNotEmpty()
                ) {
                    return LocalSyncSigningKeyMaterial(
                        ed25519PublicKey = edPub,
                        ed25519PrivateKey = edPriv,
                        mldsaPublicKey = mldsaPub,
                        mldsaPrivateKey = mldsaPriv
                    )
                }
            }
        }
        val edKp = Curve25519Engine.generateEd25519KeyPair(CSPRNG)
        val mldsaKp = MlDsaEngine.generateKeyPair(CSPRNG)
        val toStore = StoredLocalSyncSigningKeys(
            ed25519PublicB64 = Base64.getEncoder().encodeToString(edKp.publicKey),
            ed25519PrivateB64 = Base64.getEncoder().encodeToString(edKp.privateKey),
            mldsaPublicB64 = Base64.getEncoder().encodeToString(mldsaKp.publicKey),
            mldsaPrivateB64 = Base64.getEncoder().encodeToString(mldsaKp.privateKey)
        )
        securePrefs.edit()
            .putString(KEY_LOCAL_SYNC_SIGNING_KEYS + deviceId, json.encodeToString(toStore))
            .apply()
        return LocalSyncSigningKeyMaterial(
            ed25519PublicKey = edKp.publicKey,
            ed25519PrivateKey = edKp.privateKey,
            mldsaPublicKey = mldsaKp.publicKey,
            mldsaPrivateKey = mldsaKp.privateKey
        )
    }

    private fun savePinnedPeerSyncKey(
        securePrefs: SharedPreferences,
        accountId: String,
        peer: StoredPinnedPeerSyncKey
    ) {
        securePrefs.edit()
            .putString(KEY_PINNED_PEER_SYNC_KEY + accountId + "_" + peer.deviceId, json.encodeToString(peer))
            .apply()
    }

    private fun loadPinnedPeerSyncKey(
        securePrefs: SharedPreferences,
        accountId: String,
        deviceId: String
    ): PinnedSyncPeerKeys? {
        val lastEpoch = securePrefs.getLong(KEY_PINNED_SENDER_EPOCH + accountId + "_" + deviceId, 0L)
        val raw = securePrefs.getString(KEY_PINNED_PEER_SYNC_KEY + accountId + "_" + deviceId, null)
            ?: return if (lastEpoch > 0L) PinnedSyncPeerKeys(deviceId = deviceId, role = "COMPANION", lastSeenEpoch = lastEpoch) else null
        val stored = runCatching { json.decodeFromString<StoredPinnedPeerSyncKey>(raw) }.getOrNull()
            ?: return null
        return PinnedSyncPeerKeys(
            deviceId = stored.deviceId,
            role = stored.role,
            ed25519PublicKey = stored.ed25519PublicB64?.takeIf { it.isNotBlank() }?.let { decodeB64Flexible(it) },
            mldsaPublicKey = stored.mldsaPublicB64?.takeIf { it.isNotBlank() }?.let { decodeB64Flexible(it) },
            companionSigKeyHash = stored.companionSigKeyHashB64?.takeIf { it.isNotBlank() }?.let { decodeB64Flexible(it) },
            lastSeenEpoch = lastEpoch
        )
    }

    private fun nextPushEpoch(context: Context, accountId: String): Long {
        val securePrefs = prefs(context)
        val prev = securePrefs.getLong(KEY_LAST_PUSH_EPOCH + accountId, 0L)
        val next = maxOf(System.currentTimeMillis(), prev + 1L)
        securePrefs.edit().putLong(KEY_LAST_PUSH_EPOCH + accountId, next).apply()
        return next
    }

    internal fun computeVerificationCode(
        linkId: String,
        challengeHash: ByteArray,
        xPub: ByteArray,
        kemPub: ByteArray,
        companionSigKeyHash: ByteArray? = null
    ): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(linkId.toByteArray(StandardCharsets.UTF_8))
        md.update(challengeHash)
        md.update(xPub)
        md.update(kemPub)
        if (companionSigKeyHash != null) {
            md.update(companionSigKeyHash)
        }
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
