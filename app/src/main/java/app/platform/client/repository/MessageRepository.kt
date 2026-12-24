package app.platform.client.repository

import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.compose.ui.graphics.Color
import app.platform.client.core.call.service.BlindCallTokenManager
import app.platform.client.core.crypto.AvatarSyncManager
import app.platform.client.core.crypto.SovereignAvatarCrypto
import app.platform.client.core.crypto.prekey.PrekeyReplenishmentManager
import app.platform.client.core.crypto.pow.HashcashSolver
import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.crypto.pqc.MlKemEngine
import app.platform.client.core.crypto.ratchet.*
import app.platform.client.core.crypto.transparency.ContinuityAndGossipCodec
import app.platform.client.core.crypto.transparency.InboundHandshakeIdentityState
import app.platform.client.core.crypto.transparency.PeerTrustCoordinator
import app.platform.client.core.crypto.transparency.PeerTrustEvaluation
import app.platform.client.core.database.dao.*
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.database.polls.PollWireCodec
import app.platform.client.core.database.polls.PollWirePayload
import app.platform.client.core.database.remainders.ReminderAlarmScheduler
import app.platform.client.core.database.scheduled.PreSealedOccurrence
import app.platform.client.core.database.scheduled.ScheduledEnvelopeVault
import app.platform.client.core.database.scheduled.ScheduledRuleCalculator
import app.platform.client.core.database.scheduled.ScheduledSendScheduler
import app.platform.client.core.diagnostics.FaultSeverity
import app.platform.client.core.diagnostics.FaultSource
import app.platform.client.core.diagnostics.GlobalFaultHandler
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.*
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.network.websocket.MessageWebSocketClient
import app.platform.client.core.notifications.BlockedGroupMessageMode
import app.platform.client.core.notifications.BlockedGroupPolicyManager
import app.platform.client.core.notifications.ChatNotificationSettingsManager
import app.platform.client.core.notifications.PushNotificationCoordinator
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.security.privacy.ConfidentialChatPolicy
import app.platform.client.core.security.privacy.SenderFileAliasStore
import app.platform.client.core.security.privacy.SovereignFileSanitizer
import app.platform.client.core.security.storage.SovereignMediaCache
import app.platform.client.core.session.ClientSessionState
import app.platform.client.core.session.SessionManager
import app.platform.client.core.text.LithoqMentionMatcher
import app.platform.client.core.text.LithoqRichTextCodec
import app.platform.client.ui.screens.chat.ChatItem
import app.platform.client.ui.screens.chat.ChatMessage
import app.platform.client.ui.screens.chat.DemoTestChatData
import app.platform.client.ui.screens.chat.components.ChatDateFormatter
import app.platform.client.ui.screens.chat.components.ChatFileHelper
import app.platform.client.ui.screens.chat.components.group.GroupMemberItem
import app.platform.client.ui.screens.chat.components.group.GroupRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.*
import java.util.Base64
import java.util.Collections
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Sovereign End-to-End Post-Quantum Message Repository.
 *
 * Coordinates:
 * 1. SQLCipher Encrypted Storage (MessageDao, ConversationDao, RatchetSessionDao)
 * 2. PQXDH Handshake Session Establishment (NIST FIPS 203 ML-KEM-1024 + RFC 7748 X25519)
 * 3. Continuous Post-Quantum Double Ratchet Ratcheting
 * 4. Anonymous 4KB Frame Padding (CryptoFramePadder)
 * 5. Ephemeral Blind Mailbox Dead-Drop Routing (MessagingApiService :8082)
 */
data class PeerSharedGroupInfo(
    val groupId: String,
    val groupName: String,
    val memberSummary: String,
    val avatarUri: String?
)

data class BlockableContactCandidate(
    val accountId: String,
    val displayName: String,
    val username: String
)

data class PeerUserProfileData(
    val peerId: String,
    val displayName: String,
    val username: String,
    val avatarLocalPath: String?,
    val isBlocked: Boolean,
    val isVerified: Boolean,
    val safetyNumber: String,
    val isMuted: Boolean,
    val disappearingSeconds: Long,
    val mediaMessages: List<ChatMessage>,
    val sharedGroups: List<PeerSharedGroupInfo>,
    val accountStatus: String = "ACTIVE",
    val backendSynced: Boolean = false,
    val conversationId: String = "",
    val isConfidential: Boolean = false
)

data class SearchableArchiveEntry(
    val message: ChatMessage,
    val conversationId: String,
    val chatName: String,
    val chatUsername: String,
    val isGroup: Boolean
)

class MessageRepository(
    private val messagingApi: MessagingApiService? = null
) {

    private fun getMessagingService(context: Context): MessagingApiService {
        return messagingApi ?: NetworkModule.getMessagingApiService(context)
    }

    private fun getAnonymousMessagingService(context: Context): MessagingApiService {
        return messagingApi ?: NetworkModule.getAnonymousMessagingApiService(context)
    }

    private fun quantizedTimestampMillis(): Long {
        val now = System.currentTimeMillis()
        return (now / 60_000L) * 60_000L
    }

    /**
     * Option A E2EE pre-sealing: encrypts upcoming occurrences for [record] into
     * [PreSealedOccurrence] ciphertexts without mutating SQLCipher ratchet/epoch counters in advance.
     */
    internal suspend fun preSealScheduledOccurrences(
        context: Context,
        db: net.zetetic.database.sqlcipher.SQLiteDatabase,
        record: ScheduledMessageRecord,
        occurrenceTimestampsMs: List<Long>
    ): List<PreSealedOccurrence> {
        if (occurrenceTimestampsMs.isEmpty()) return emptyList()
        if (record.status != ScheduledMessageRecord.STATUS_ACTIVE) return emptyList()

        val messageDao = MessageDao(db)
        val conversationDao = ConversationDao(db)
        val ratchetDao = RatchetSessionDao(db)
        val sessionManager = SessionManager.getInstance(context)
        val currentAccountId = sessionManager.getAccountId() ?: "local_user"
        val localAccount = AccountDao(db).getAccount()
        val myRawUsername = sessionManager.getUsername()?.takeIf { it.isNotBlank() }
            ?: localAccount?.username?.takeIf { it.isNotBlank() }
            ?: currentAccountId
        val myDisplayName = sessionManager.getDisplayName()?.takeIf { it.isNotBlank() }
            ?: localAccount?.displayName?.takeIf { it.isNotBlank() }
            ?: myRawUsername.removePrefix("@")
        val myHandle = GroupSenderEnvelope.normalizeHandle(myRawUsername, myDisplayName, currentAccountId)

        val rawIsGroup = record.isGroup || record.conversationId.startsWith("group_") || record.peerAccountId.startsWith("group_")
        val (effectiveConvId, effectivePeerId) = if (!rawIsGroup &&
            (record.conversationId.startsWith("peer_", ignoreCase = true) ||
                record.peerAccountId.startsWith("peer_", ignoreCase = true))
        ) {
            healLegacyPeerConversation(context, record.conversationId, record.peerAccountId)
        } else {
            record.conversationId to record.peerAccountId
        }
        val isGroup = rawIsGroup || effectiveConvId.startsWith("group_") || effectivePeerId.startsWith("group_")

        val convConfidential = conversationDao.isConfidential(effectiveConvId) ||
            (isGroup && GroupPolicyDao(db).getPolicies(effectiveConvId).isConfidential)
        val effectiveConfidential = record.isConfidential || convConfidential
        val wirePlaintext = ConfidentialChatPolicy.wrapOutboundContent(record.content, effectiveConfidential)
        val idKeys = IdentityKeyDao(db).getIdentityKeys() ?: return emptyList()
        if (idKeys.ed25519PublicKey.size != 32 || idKeys.ed25519PrivateKey.size < 32) {
            return emptyList()
        }

        val senderCert = runCatching {
            SealedSenderCertificateManager.getOrFetchOwnCertificateBytes(context, idKeys.ed25519PublicKey)
        }.getOrDefault(ByteArray(0))

        val encoder = Base64.getEncoder()
        val sealedNowMs = System.currentTimeMillis()
        val sealedList = mutableListOf<PreSealedOccurrence>()

        if (isGroup) {
            val group = GroupDao(db).getGroup(effectiveConvId) ?: return emptyList()
            if (group.isArchived) return emptyList()
            val roster = GroupMemberDao(db).getMembersForGroup(effectiveConvId)
            if (roster.isNotEmpty() && roster.none {
                    it.accountId.equals(currentAccountId, ignoreCase = true) ||
                        it.accountId.equals("self", ignoreCase = true)
                }
            ) {
                return emptyList()
            }

            // Cap pre-sealed group frames at lookaheadCounters (2) so peer group polling never loses sync.
            val groupTargets = occurrenceTimestampsMs.take(2)
            val sessionRecord = ratchetDao.getSession(effectivePeerId) ?: return emptyList()
            val simEpochState = GroupEpochState.deserialize(sessionRecord.serializedSnapshot)
            val treeKemEngine = PqTreeKemEngine()
            val rawContentBytes = wirePlaintext.toByteArray(StandardCharsets.UTF_8)
            try {
                for ((index, occMs) in groupTargets.withIndex()) {
                    simEpochState.messageCounter += 1L
                    val seqNumber = simEpochState.messageCounter
                    val envelopeBytes = GroupSenderEnvelope.seal(
                        groupId = simEpochState.groupId,
                        epoch = simEpochState.epoch,
                        sequenceNumber = seqNumber,
                        senderAccountId = currentAccountId,
                        senderUsername = myHandle,
                        senderDisplayName = myDisplayName,
                        contentBytes = rawContentBytes,
                        ed25519PublicKey = idKeys.ed25519PublicKey,
                        ed25519PrivateKey = idKeys.ed25519PrivateKey,
                        senderCertificate = senderCert,
                        mldsaPublicKey = idKeys.mldsaPublicKey,
                        mldsaPrivateKey = idKeys.mldsaPrivateKey
                    )
                    val encryptedFrame = treeKemEngine.encryptGroupMessage(simEpochState, envelopeBytes, seqNumber)
                    val groupMailboxHex = BlindMailboxManager.deriveGroupMailboxIdHex(
                        groupRendezvousSeed = simEpochState.groupRendezvousSeed,
                        epoch = simEpochState.epoch,
                        messageCounter = seqNumber
                    )
                    sealedList.add(
                        PreSealedOccurrence(
                            scheduleId = record.scheduleId,
                            occurrenceMs = occMs,
                            conversationId = effectiveConvId,
                            peerAccountId = effectivePeerId,
                            isGroup = true,
                            isConfidential = effectiveConfidential,
                            targetDeviceId = "squad-broadcast-sealed",
                            groupMailboxHex = groupMailboxHex,
                            groupEpoch = simEpochState.epoch,
                            wireSequenceNumber = seqNumber,
                            didStepAsymmetricRatchet = false,
                            sealedChunksBase64 = listOf(encoder.encodeToString(encryptedFrame)),
                            sealedAtMs = sealedNowMs,
                            repeatType = record.repeatType,
                            weekdaysMask = record.weekdaysMask,
                            dayOfMonth = record.dayOfMonth,
                            triggerHour = record.triggerHour,
                            triggerMinute = record.triggerMinute,
                            zoneId = record.zoneId,
                            endRule = record.endRule,
                            endDateMs = record.endDateMs,
                            maxCount = record.maxCount,
                            sentOrdinalAfterSend = record.sentCount + index + 1
                        )
                    )
                }
            } finally {
                SecureZeroizer.zeroize(rawContentBytes)
                simEpochState.zeroize()
            }
            return sealedList
        }

        // Direct 1:1 chat checks
        if (messageDao.isUserBlocked(effectivePeerId, ConversationDao(db).getConversation(effectiveConvId)?.peerUsername)) {
            return emptyList()
        }
        val trustDao = PeerIdentityTrustDao(db)
        var peerTrust = trustDao.getPeerTrust(effectivePeerId)
        if (peerTrust?.keyChangedUnverified == true) {
            return emptyList()
        }

        val existingSession = ratchetDao.getSession(effectivePeerId)
        if (existingSession == null) {
            val prekeyResp = runCatching {
                NetworkModule.getIdentityApiService(context).getRecipientPrekeyBundles(effectivePeerId)
            }.getOrNull()
            val bundleBody = prekeyResp?.body()
            val primaryBundle = bundleBody?.deviceBundles?.firstOrNull() ?: return emptyList()
            val ktCheck = auditPeerKeyInclusion(context, effectivePeerId, primaryBundle.deviceId)
            if (ktCheck is NetworkResult.Success && !ktCheck.data.isVerified) {
                return emptyList()
            }
            if (senderCert.isEmpty()) return emptyList()
            val bobIdentityEd25519 = runCatching {
                Base64.getDecoder().decode(primaryBundle.identityKeyPublicBase64.trim())
            }.getOrNull()?.takeIf { it.size == 32 } ?: return emptyList()

            val handshakePlaintext = encodePayloadWithGossip(context, wirePlaintext, maxAllowedBytes = 2000)
            val handshakeResult = PqxdhHandshake.initiateAlice(
                aliceIdentityPrivate = idKeys.ed25519PrivateKey,
                aliceKyberIdentityPrivate = idKeys.kyberPrivateKey,
                bobBundle = primaryBundle,
                initialPlaintext = handshakePlaintext,
                senderAccountId = currentAccountId,
                senderDisplayName = myDisplayName,
                senderCertificate = senderCert
            )
            val wirePayload = SealedSenderEnvelope.seal(
                recipientIdentityPublicKey = bobIdentityEd25519,
                innerFrameType = FrameType.KEY_EXCHANGE_INIT,
                innerSequenceNumber = 0L,
                innerPayload = handshakeResult.initiationMessage.serialize(),
                senderCertificate = senderCert
            )
            val chunks = SealedFrameFragmenter.splitIfNeeded(wirePayload)
            sealedList.add(
                PreSealedOccurrence(
                    scheduleId = record.scheduleId,
                    occurrenceMs = occurrenceTimestampsMs.first(),
                    conversationId = effectiveConvId,
                    peerAccountId = effectivePeerId,
                    isGroup = false,
                    isConfidential = effectiveConfidential,
                    targetDeviceId = "sealed-anonymous",
                    groupEpoch = 0L,
                    wireSequenceNumber = 0L,
                    didStepAsymmetricRatchet = false,
                    sealedChunksBase64 = chunks.map { encoder.encodeToString(it) },
                    sealedAtMs = sealedNowMs,
                    repeatType = record.repeatType,
                    weekdaysMask = record.weekdaysMask,
                    dayOfMonth = record.dayOfMonth,
                    triggerHour = record.triggerHour,
                    triggerMinute = record.triggerMinute,
                    zoneId = record.zoneId,
                    endRule = record.endRule,
                    endDateMs = record.endDateMs,
                    maxCount = record.maxCount,
                    sentOrdinalAfterSend = record.sentCount + 1
                )
            )
            return sealedList
        }

        var bobIdentityEd25519 = peerTrust?.identityKeyPublic?.takeIf { it.size == 32 }
        if (bobIdentityEd25519 == null) {
            val eval = refreshPeerTrustState(context, effectivePeerId)
            if (eval?.keyChangedUnverified == true) return emptyList()
            peerTrust = trustDao.getPeerTrust(effectivePeerId)
            bobIdentityEd25519 = eval?.peerEd25519Pub?.takeIf { it.size == 32 }
                ?: peerTrust?.identityKeyPublic?.takeIf { it.size == 32 }
        }
        if (bobIdentityEd25519 == null || bobIdentityEd25519.size != 32) {
            return emptyList()
        }

        val initialSnapshot = PqDoubleRatchet.RatchetStateSnapshot.deserialize(existingSession.serializedSnapshot)
        val simRatchet = PqDoubleRatchet.fromSnapshot(initialSnapshot)
        val plaintextBytes = encodePayloadWithGossip(context, wirePlaintext, maxAllowedBytes = 3600)
        try {
            for ((index, occMs) in occurrenceTimestampsMs.withIndex()) {
                val ratchetMsg = simRatchet.ratchetEncrypt(plaintextBytes)
                val seq = ratchetMsg.header.sequenceNumber.toLong()
                val wirePayload = SealedSenderEnvelope.seal(
                    recipientIdentityPublicKey = bobIdentityEd25519,
                    innerFrameType = FrameType.CHAT_MESSAGE,
                    innerSequenceNumber = seq,
                    innerPayload = ratchetMsg.serialize(),
                    senderCertificate = senderCert
                )
                val chunks = SealedFrameFragmenter.splitIfNeeded(wirePayload)
                sealedList.add(
                    PreSealedOccurrence(
                        scheduleId = record.scheduleId,
                        occurrenceMs = occMs,
                        conversationId = effectiveConvId,
                        peerAccountId = effectivePeerId,
                        isGroup = false,
                        isConfidential = effectiveConfidential,
                        targetDeviceId = "sealed-anonymous",
                        groupEpoch = 0L,
                        wireSequenceNumber = seq,
                        didStepAsymmetricRatchet = initialSnapshot.needsRatchetStepOnSend,
                        sealedChunksBase64 = chunks.map { encoder.encodeToString(it) },
                        sealedAtMs = sealedNowMs,
                        repeatType = record.repeatType,
                        weekdaysMask = record.weekdaysMask,
                        dayOfMonth = record.dayOfMonth,
                        triggerHour = record.triggerHour,
                        triggerMinute = record.triggerMinute,
                        zoneId = record.zoneId,
                        endRule = record.endRule,
                        endDateMs = record.endDateMs,
                        maxCount = record.maxCount,
                        sentOrdinalAfterSend = record.sentCount + index + 1
                    )
                )
            }
        } finally {
            SecureZeroizer.zeroize(plaintextBytes)
        }
        return sealedList
    }

    /**
     * Transmits an Option A [PreSealedOccurrence] without opening SQLCipher.
     * For 1:1 chats, wraps the sealed inner envelope into a fresh 4,096-byte frame addressed to
     * the live [BlindMailboxManager.currentEpochHour].
     */
    internal suspend fun transmitPreSealedScheduledOccurrence(
        context: Context,
        occurrence: PreSealedOccurrence
    ): Boolean {
        if (occurrence.sealedChunksBase64.isEmpty()) return false
        val decoder = Base64.getDecoder()
        val decodedChunks = try {
            occurrence.sealedChunksBase64.map { decoder.decode(it) }
        } catch (_: Exception) {
            return false
        }

        val mailboxHex: String
        val packedFrames: List<ByteArray>
        if (occurrence.isGroup) {
            mailboxHex = occurrence.groupMailboxHex?.takeIf { it.isNotBlank() } ?: return false
            packedFrames = decodedChunks
        } else {
            val epochHour = BlindMailboxManager.currentEpochHour()
            val mailboxHash = BlindMailboxManager.computeMailboxId(
                occurrence.peerAccountId.toByteArray(StandardCharsets.UTF_8),
                epochHour
            )
            mailboxHex = BlindMailboxManager.toHex(mailboxHash)
            val ts = quantizedTimestampMillis()
            packedFrames = decodedChunks.map { chunk ->
                CryptoFramePadder.packFrame(
                    type = FrameType.CHAT_MESSAGE,
                    sequenceNumber = 0L,
                    timestampMillis = ts,
                    blindedMailboxId = mailboxHash,
                    payload = chunk
                )
            }
        }

        return SessionManager.withPreSealedDispatch {
            packedFrames.all { frame ->
                transmitThreeTierMessage(
                    context = context,
                    paddedFrame = frame,
                    mailboxHex = mailboxHex,
                    targetDeviceId = occurrence.targetDeviceId,
                    sequenceNumber = 0L,
                    isOnionPreferred = true
                )
            }
        }
    }

    internal fun advanceLocalCryptoAfterLockedPreSealedSend(
        db: net.zetetic.database.sqlcipher.SQLiteDatabase,
        peerAccountId: String,
        isGroup: Boolean,
        wireSequenceNumber: Long,
        groupEpoch: Long,
        didStepAsymmetricRatchet: Boolean
    ) {
        val ratchetDao = RatchetSessionDao(db)
        val existing = ratchetDao.getSession(peerAccountId) ?: return
        if (isGroup) {
            val epochState = GroupEpochState.deserialize(existing.serializedSnapshot)
            try {
                if (epochState.epoch == groupEpoch && epochState.messageCounter < wireSequenceNumber) {
                    epochState.messageCounter = wireSequenceNumber
                    val updatedBytes = epochState.serialize()
                    ratchetDao.saveSession(
                        existing.copy(
                            serializedSnapshot = updatedBytes,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    val treeKemDao = GroupTreeKemDao(db)
                    treeKemDao.getEpochSession(peerAccountId)?.let { rec ->
                        if (rec.epoch == groupEpoch && rec.messageCounter < wireSequenceNumber) {
                            treeKemDao.saveEpochSession(
                                rec.copy(
                                    messageCounter = wireSequenceNumber,
                                    treeSnapshot = updatedBytes,
                                    updatedAt = System.currentTimeMillis()
                                )
                            )
                        }
                    }
                }
            } finally {
                epochState.zeroize()
            }
        } else if (!didStepAsymmetricRatchet) {
            val snapshot = PqDoubleRatchet.RatchetStateSnapshot.deserialize(existing.serializedSnapshot)
            if (!snapshot.needsRatchetStepOnSend && snapshot.sequenceNumberSending.toLong() <= wireSequenceNumber) {
                val ratchet = PqDoubleRatchet.fromSnapshot(snapshot)
                while (ratchet.exportState().sequenceNumberSending.toLong() <= wireSequenceNumber) {
                    ratchet.ratchetEncrypt(ByteArray(0))
                }
                ratchetDao.saveSession(
                    existing.copy(
                        serializedSnapshot = ratchet.exportState().serialize(),
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    internal suspend fun sendScheduledMessageNowLockedDb(
        context: Context,
        db: net.zetetic.database.sqlcipher.SQLiteDatabase,
        record: ScheduledMessageRecord,
        sentAtMs: Long
    ): ChatMessage? {
        val sessionManager = SessionManager.getInstance(context)
        val currentAccountId = sessionManager.getAccountId() ?: "local_user"
        val localAccount = AccountDao(db).getAccount()
        val myRawUsername = sessionManager.getUsername()?.takeIf { it.isNotBlank() }
            ?: localAccount?.username?.takeIf { it.isNotBlank() }
            ?: currentAccountId
        val myDisplayName = sessionManager.getDisplayName()?.takeIf { it.isNotBlank() }
            ?: localAccount?.displayName?.takeIf { it.isNotBlank() }
            ?: myRawUsername.removePrefix("@")
        val myHandle = GroupSenderEnvelope.normalizeHandle(myRawUsername, myDisplayName, currentAccountId)

        val rawIsGroup = record.isGroup || record.conversationId.startsWith("group_") || record.peerAccountId.startsWith("group_")
        val (effectiveConvId, effectivePeerId) = if (!rawIsGroup &&
            (record.conversationId.startsWith("peer_", ignoreCase = true) ||
                record.peerAccountId.startsWith("peer_", ignoreCase = true))
        ) {
            healLegacyPeerConversation(context, record.conversationId, record.peerAccountId)
        } else {
            record.conversationId to record.peerAccountId
        }
        val isGroup = rawIsGroup || effectiveConvId.startsWith("group_") || effectivePeerId.startsWith("group_")
        val convIsConfidential = record.isConfidential ||
            ConversationDao(db).isConfidential(effectiveConvId) ||
            (isGroup && GroupPolicyDao(db).getPolicies(effectiveConvId).isConfidential)
        val wireText = ConfidentialChatPolicy.wrapOutboundContent(record.content, convIsConfidential)

        val transmit = encryptAndTransmitE2eeFrame(
            context = context,
            db = db,
            effectiveConvId = effectiveConvId,
            effectivePeerId = effectivePeerId,
            currentAccountId = currentAccountId,
            myHandle = myHandle,
            myDisplayName = myDisplayName,
            wirePlaintext = wireText
        )
        if (!transmit.transmissionSuccess) return null
        return insertScheduledSentMessageRecord(
            db = db,
            conversationId = effectiveConvId,
            peerAccountId = effectivePeerId,
            content = record.content,
            sentAtMs = sentAtMs,
            sequenceNumber = transmit.seqNumber,
            isConfidential = convIsConfidential,
            isGroup = isGroup,
            currentAccountId = currentAccountId,
            senderHandle = myHandle
        )
    }

    internal fun insertScheduledSentMessageRecord(
        db: net.zetetic.database.sqlcipher.SQLiteDatabase,
        conversationId: String,
        peerAccountId: String,
        content: String,
        sentAtMs: Long,
        sequenceNumber: Long,
        isConfidential: Boolean,
        isGroup: Boolean,
        currentAccountId: String,
        senderHandle: String? = null
    ): ChatMessage {
        val messageDao = MessageDao(db)
        val conversationDao = ConversationDao(db)
        val msgId = UUID.randomUUID().toString()
        val disappearingSeconds = conversationDao.getDisappearingTimer(conversationId)
        val expiresAt = if (disappearingSeconds > 0L) sentAtMs + disappearingSeconds * 1000L else 0L
        val record = MessageRecord(
            messageId = msgId,
            conversationId = conversationId,
            senderAccountId = currentAccountId,
            recipientAccountId = peerAccountId,
            content = content,
            timestamp = sentAtMs,
            status = "SENT",
            isOutgoing = true,
            sequenceNumber = sequenceNumber,
            isStarred = false,
            isPinned = false,
            replyToId = null,
            senderDisplayName = if (isGroup) "Me" else null,
            messageType = "TEXT",
            expiresAt = expiresAt,
            senderUsername = if (isGroup) senderHandle else null,
            isConfidential = isConfidential
        )
        messageDao.insertMessage(record)
        conversationDao.updateLastMessage(
            conversationId = conversationId,
            lastMessage = content,
            timestamp = sentAtMs,
            incrementUnread = false
        )
        return ChatMessage(
            id = msgId,
            text = content,
            senderName = "Me",
            isFromMe = true,
            timestamp = formatTime(sentAtMs),
            timestampMillis = sentAtMs,
            status = "SENT",
            isDelivered = true,
            isRead = false,
            isEncrypted = true,
            isStarred = false,
            isPinned = false,
            senderDisplayName = if (isGroup) "Me" else null,
            messageType = "TEXT",
            expiresAt = expiresAt,
            senderAccountId = currentAccountId,
            senderUsername = if (isGroup) senderHandle.orEmpty() else "",
            isConfidential = isConfidential
        )
    }

    private data class UnwrappedInboundFrame(
        val effectiveFrame: NormalizedCryptoFrame,
        val senderCertificate: ByteArray
    )

    private suspend fun packNormalizedSealedFrames(
        context: Context,
        recipientIdentityKeyEd25519: ByteArray?,
        innerFrameType: FrameType,
        innerSequenceNumber: Long,
        mailboxHash: ByteArray,
        innerPayload: ByteArray,
        senderIdentityPublicKey: ByteArray? = null,
        senderCertificateOverride: ByteArray? = null
    ): List<ByteArray> {
        val senderCert = senderCertificateOverride ?: if (senderIdentityPublicKey != null && senderIdentityPublicKey.size == 32) {
            SealedSenderCertificateManager.getOrFetchOwnCertificateBytes(context, senderIdentityPublicKey)
        } else {
            ByteArray(0)
        }

        val hasValidRecipientKey = recipientIdentityKeyEd25519 != null && recipientIdentityKeyEd25519.size == 32
        if (!hasValidRecipientKey && (
                innerFrameType == FrameType.KEY_EXCHANGE_INIT ||
                innerFrameType == FrameType.GROUP_WELCOME ||
                innerFrameType == FrameType.PROFILE_KEY_SYNC ||
                innerFrameType == FrameType.GROUP_META_UPDATE
            )
        ) {
            throw SecurityException("Missing 32-byte recipient Ed25519 key; refusing unsealed $innerFrameType transmission.")
        }

        val wirePayload = if (hasValidRecipientKey) {
            SealedSenderEnvelope.seal(
                recipientIdentityPublicKey = recipientIdentityKeyEd25519!!,
                innerFrameType = innerFrameType,
                innerSequenceNumber = innerSequenceNumber,
                innerPayload = innerPayload,
                senderCertificate = senderCert
            )
        } else {
            innerPayload
        }

        val outerType = if (hasValidRecipientKey) {
            FrameType.CHAT_MESSAGE
        } else {
            innerFrameType
        }

        val chunks = SealedFrameFragmenter.splitIfNeeded(wirePayload)
        val ts = quantizedTimestampMillis()
        return chunks.map { chunk ->
            CryptoFramePadder.packFrame(
                type = outerType,
                sequenceNumber = 0L,
                timestampMillis = ts,
                blindedMailboxId = mailboxHash,
                payload = chunk
            )
        }
    }

    private fun unwrapInboundFrame(
        db: net.zetetic.database.sqlcipher.SQLiteDatabase,
        incomingFrame: NormalizedCryptoFrame
    ): UnwrappedInboundFrame? {
        val payload = if (SealedFrameFragmenter.isFragment(incomingFrame.payload)) {
            SealedFrameFragmenter.onChunkReceived(incomingFrame.payload) ?: return null
        } else {
            incomingFrame.payload
        }

        if (SealedSenderEnvelope.isSealedEnvelope(payload)) {
            val idKeys = IdentityKeyDao(db).getIdentityKeys() ?: return null
            val opened = try {
                SealedSenderEnvelope.open(idKeys.ed25519PrivateKey, payload)
            } catch (_: Exception) {
                return null
            }
            return UnwrappedInboundFrame(
                effectiveFrame = NormalizedCryptoFrame(
                    frameType = opened.innerFrameType,
                    sequenceNumber = opened.innerSequenceNumber,
                    timestampMillis = incomingFrame.timestampMillis,
                    blindedMailboxId = incomingFrame.blindedMailboxId,
                    payload = opened.innerPayload
                ),
                senderCertificate = opened.senderCertificate
            )
        }

        return UnwrappedInboundFrame(
            effectiveFrame = incomingFrame.copy(payload = payload),
            senderCertificate = ByteArray(0)
        )
    }

    /**
     * Loads all active conversations sorted by pinned status and latest timestamp.
     */
    suspend fun getConversations(context: Context): List<ChatItem> = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val records = ConversationDao(db).getAllConversations()
        val groupMemberDao = GroupMemberDao(db)
        val hideAvatars = app.platform.client.core.security.suicide.DuressSecurityManager.isDuressModeActive(context) ||
            AccountDao(db).getAccount()?.isPanicLocked == true

        records.map { record ->
            val isGroup = record.peerAccountId.startsWith("group_") || record.conversationId.startsWith("group_")
            val groupMembers = if (isGroup) {
                groupMemberDao.getMembersForGroup(record.conversationId).map { m ->
                    GroupMemberItem(
                        id = m.accountId,
                        name = m.displayName,
                        username = m.username,
                        role = when (m.role) {
                            "OWNER" -> GroupRole.OWNER
                            "ADMIN" -> GroupRole.ADMIN
                            else -> GroupRole.MEMBER
                        },
                        initials = m.initials,
                        avatarBg = Color(m.avatarBgColor.toULong()),
                        avatarColor = androidx.compose.ui.graphics.Color(m.avatarTextColor.toULong())
                    )
                }
            } else {
                emptyList()
            }

            val isBlocked = MessageDao(db).isUserBlocked(record.peerAccountId)

            ChatItem(
                id = record.conversationId,
                name = record.peerDisplayName,
                username = record.peerUsername,
                avatarUrl = if (isBlocked || hideAvatars) null else record.peerAvatarLocalPath,
                isGroup = isGroup,
                lastMessage = record.lastMessage,
                time = ChatDateFormatter.formatConversationTime(record.lastTimestamp),
                unreadCount = record.unreadCount,
                isPinned = record.isPinned,
                isMuted = record.isMuted,
                isVerified = record.isVerified,
                safetyNumber = record.safetyNumber.ifBlank { "00000 00000 00000 00000 00000" },
                groupMembers = groupMembers,
                isBlocked = isBlocked,
                disappearingSeconds = record.disappearingSeconds,
                isConfidential = record.isConfidential,
                unreadMentionCount = record.unreadMentionCount
            )
        }
    }

    /**
     * Retrieves decrypted chat history for a specific conversation.
     */
    suspend fun getMessages(context: Context, conversationId: String): List<ChatMessage> = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val messageDao = MessageDao(db)
        purgeExpiredMessagesWithAliases(context, messageDao, MessageReminderDao(db))
        val blockedIdentifiers = messageDao.getBlockedIdentifiersSet()
        val records = messageDao.getMessagesForConversation(conversationId)
        val recordMap = records.associateBy { it.messageId }
        val isGroup = conversationId.startsWith("group_")
        val membersByAccountUpper = if (isGroup) {
            GroupMemberDao(db).getMembersForGroup(conversationId)
                .associateBy { it.accountId.uppercase() }
        } else {
            emptyMap()
        }

        records.map { record ->
            val memberMeta = if (isGroup && !record.isOutgoing) {
                membersByAccountUpper[record.senderAccountId.uppercase()]
            } else {
                null
            }
            val resolvedUsername = record.senderUsername?.takeIf { it.isNotBlank() }
                ?: memberMeta?.username?.takeIf { it.isNotBlank() }
                ?: ""
            val resolvedDisplayName = record.senderDisplayName?.takeIf { it.isNotBlank() }
                ?: memberMeta?.displayName?.takeIf { it.isNotBlank() }

            val quoted = record.replyToId?.let { recordMap[it] ?: messageDao.getMessageById(it) }
            val replyText = quoted?.content
            val isReplyTargetBlocked = quoted != null && messageDao.isSenderInBlockedSet(
                blockedIdentifiers = blockedIdentifiers,
                senderAccountId = quoted.senderAccountId,
                senderUsername = quoted.senderUsername,
                isOutgoing = quoted.isOutgoing
            )
            val replySender = if (quoted != null) {
                if (quoted.isOutgoing) {
                    "You"
                } else {
                    val qMember = if (isGroup) membersByAccountUpper[quoted.senderAccountId.uppercase()] else null
                    quoted.senderUsername?.takeIf { it.isNotBlank() }
                        ?: qMember?.username?.takeIf { it.isNotBlank() }
                        ?: quoted.senderDisplayName?.takeIf { it.isNotBlank() }
                        ?: quoted.senderAccountId
                }
            } else null

            val resolvedSender = when {
                record.isOutgoing -> "Me"
                resolvedUsername.isNotBlank() -> resolvedUsername
                !resolvedDisplayName.isNullOrBlank() -> resolvedDisplayName
                else -> record.senderAccountId
            }

            ChatMessage(
                id = record.messageId,
                text = record.content,
                senderName = resolvedSender,
                isFromMe = record.isOutgoing,
                timestamp = formatTime(record.timestamp),
                timestampMillis = record.timestamp,
                status = record.status,
                isDelivered = record.status in listOf("DELIVERED", "READ"),
                isRead = record.status == "READ",
                isEncrypted = true,
                isStarred = record.isStarred,
                isPinned = record.isPinned,
                replyToId = record.replyToId,
                replyToText = replyText,
                replyToSender = replySender,
                senderDisplayName = resolvedDisplayName,
                messageType = record.messageType,
                expiresAt = record.expiresAt,
                senderAccountId = record.senderAccountId,
                senderUsername = resolvedUsername,
                isReplyTargetBlocked = isReplyTargetBlocked,
                isConfidential = record.isConfidential,
                mentionsMe = record.mentionsMe
            )
        }
    }

    suspend fun getUnreadMentionMessageIds(
        context: Context,
        conversationId: String
    ): List<String> = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        MessageDao(db).getUnreadMentionMessageIds(conversationId)
    }

    /**
     * Ensures an active conversation record exists in the local database.
     */
    suspend fun getOrCreateConversation(
        context: Context,
        conversationId: String,
        peerAccountId: String,
        peerUsername: String,
        peerDisplayName: String
    ): ConversationRecord = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val conversationDao = ConversationDao(db)
        val existingByConv = conversationDao.getConversation(conversationId)
        val existingByPeer = if (existingByConv == null &&
            !conversationId.startsWith("group_") &&
            !peerAccountId.startsWith("group_")
        ) {
            conversationDao.getAllConversations().firstOrNull {
                !it.conversationId.startsWith("group_") &&
                    it.peerAccountId.equals(peerAccountId, ignoreCase = true)
            }
        } else null
        var record = existingByConv ?: existingByPeer

        if (record == null) {
            val isGroup = conversationId.startsWith("group_") || peerAccountId.startsWith("group_")
            val safetyNumber = if (isGroup) {
                "PQ-MLS-TREEKEM-MLKEM1024-X25519-AUTHENTICATED"
            } else {
                calculateSafetyNumber(context, peerAccountId)
            }

            record = ConversationRecord(
                conversationId = conversationId,
                peerAccountId = peerAccountId,
                peerUsername = peerUsername,
                peerDisplayName = peerDisplayName,
                lastMessage = "",
                lastTimestamp = System.currentTimeMillis(),
                unreadCount = 0,
                isPinned = false,
                isMuted = false,
                safetyNumber = safetyNumber,
                isVerified = false
            )
            conversationDao.saveConversation(record)
        }
        record
    }

    /**
     * Repairs legacy local conversations created with synthetic "peer_<handle>" IDs
     * by resolving the canonical backend accountId and migrating local rows atomically.
     */
    suspend fun healLegacyPeerConversation(
        context: Context,
        conversationId: String,
        peerAccountId: String
    ): Pair<String, String> = withContext(Dispatchers.IO) {
        if (conversationId.startsWith("group_") || peerAccountId.startsWith("group_")) {
            return@withContext conversationId to peerAccountId
        }
        val needsHeal = conversationId.startsWith("peer_", ignoreCase = true) ||
            peerAccountId.startsWith("peer_", ignoreCase = true)
        if (!needsHeal) {
            return@withContext conversationId to peerAccountId
        }

        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val conversationDao = ConversationDao(db)
        val ratchetDao = RatchetSessionDao(db)
        val legacyConv = conversationDao.getConversation(conversationId)
        val lookupCandidate = legacyConv?.peerUsername
            ?.trim()
            ?.removePrefix("@")
            ?.takeIf { it.isNotBlank() }
            ?: peerAccountId.removePrefix("peer_").removePrefix("@").trim()

        if (lookupCandidate.isBlank()) {
            return@withContext conversationId to peerAccountId
        }

        val profileRes = NetworkModule.execute(context) { api ->
            api.getPeerProfile(targetIdentifier = lookupCandidate)
        }
        val dto = (profileRes as? NetworkResult.Success)?.data
            ?: return@withContext conversationId to peerAccountId

        val canonicalId = dto.accountId.trim().uppercase()
        if (canonicalId.isBlank()) {
            return@withContext conversationId to peerAccountId
        }
        val canonicalHandle = if (dto.username.startsWith("@")) dto.username else "@${dto.username}"
        val canonicalName = dto.displayName.ifBlank { dto.username }

        var finalConvId = canonicalId
        db.beginTransaction()
        try {
            val existingCanonical = conversationDao.getConversation(canonicalId)
                ?: conversationDao.getAllConversations().firstOrNull {
                    !it.conversationId.startsWith("group_") &&
                        it.peerAccountId.equals(canonicalId, ignoreCase = true)
                }
            finalConvId = existingCanonical?.conversationId ?: canonicalId

            if (existingCanonical == null) {
                conversationDao.saveConversation(
                    ConversationRecord(
                        conversationId = canonicalId,
                        peerAccountId = canonicalId,
                        peerUsername = canonicalHandle,
                        peerDisplayName = canonicalName,
                        lastMessage = legacyConv?.lastMessage.orEmpty(),
                        lastTimestamp = legacyConv?.lastTimestamp ?: System.currentTimeMillis(),
                        unreadCount = legacyConv?.unreadCount ?: 0,
                        isPinned = legacyConv?.isPinned ?: false,
                        isMuted = legacyConv?.isMuted ?: false,
                        safetyNumber = calculateSafetyNumber(context, canonicalId),
                        isVerified = legacyConv?.isVerified ?: false,
                        disappearingSeconds = legacyConv?.disappearingSeconds ?: 0L,
                        isConfidential = legacyConv?.isConfidential ?: false
                    )
                )
            }

            db.execSQL(
                "UPDATE messages SET conversation_id = ?, recipient_account_id = ? WHERE conversation_id = ?",
                arrayOf(finalConvId, canonicalId, conversationId)
            )
            db.execSQL(
                "UPDATE polls SET conversation_id = ? WHERE conversation_id = ?",
                arrayOf(finalConvId, conversationId)
            )
            ratchetDao.deleteSession(peerAccountId)
            if (legacyConv != null && legacyConv.conversationId != finalConvId) {
                conversationDao.deleteConversation(legacyConv.conversationId)
            }
            db.setTransactionSuccessful()
        } catch (_: Exception) {
            return@withContext conversationId to peerAccountId
        } finally {
            try { db.endTransaction() } catch (_: Exception) {}
        }

        finalConvId to canonicalId
    }

    /**
     * Cryptographically calculates a 60-digit Post-Quantum Safety Number (Fingerprint)
     * using SHA-512 over sorted account IDs, local identity keys, and active session identifiers.
     */
    fun calculateSafetyNumber(context: Context, peerAccountId: String): String {
        return try {
            val sessionManager = SessionManager.getInstance(context)
            val myAccountId = sessionManager.getAccountId() ?: "anonymous_user"

            if (isUiTestSession(context)) {
                val demoChat = DemoTestChatData.demoChats.firstOrNull {
                    it.id.equals(peerAccountId, ignoreCase = true) ||
                        it.username.removePrefix("@").equals(peerAccountId.removePrefix("@"), ignoreCase = true)
                }
                if (demoChat != null && demoChat.safetyNumber.isNotBlank()) {
                    return demoChat.safetyNumber
                }
                return formatSafetyDigest(myAccountId = myAccountId, peerAccountId = peerAccountId)
            }

            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val identityKeyDao = IdentityKeyDao(db)
            val myKeys = identityKeyDao.getIdentityKeys()
            val peerTrust = PeerIdentityTrustDao(db).getPeerTrust(peerAccountId)

            if (myKeys != null && peerTrust != null && peerTrust.identityKeyPublic.size == 32 && peerTrust.kyberIdentityKeyPublic.isNotEmpty()) {
                return ContinuityAndGossipCodec.computeCanonicalSafetyNumber(
                    myEd25519Pub = myKeys.ed25519PublicKey,
                    myKyberPub = myKeys.kyberPublicKey,
                    peerEd25519Pub = peerTrust.identityKeyPublic,
                    peerKyberPub = peerTrust.kyberIdentityKeyPublic
                )
            }

            val md = MessageDigest.getInstance("SHA-512")
            md.update("LITHOQ_POST_QUANTUM_SAFETY_NUMBER_V1".toByteArray(StandardCharsets.UTF_8))

            val sortedIds = listOf(myAccountId, peerAccountId).sorted()
            md.update(sortedIds[0].toByteArray(StandardCharsets.UTF_8))
            md.update(sortedIds[1].toByteArray(StandardCharsets.UTF_8))

            if (myKeys != null) {
                md.update(myKeys.ed25519PublicKey)
                md.update(myKeys.kyberPublicKey)
            }

            val sessionRecord = RatchetSessionDao(db).getSession(peerAccountId)
            if (sessionRecord != null) {
                md.update(sessionRecord.peerDeviceId.toByteArray(StandardCharsets.UTF_8))
            }

            val digest = md.digest()

            val sb = StringBuilder()
            for (i in 0 until 12) {
                val offset = (i * 4) % (digest.size - 4)
                val value = ((digest[offset].toInt() and 0x7F) shl 24) or
                        ((digest[offset + 1].toInt() and 0xFF) shl 16) or
                        ((digest[offset + 2].toInt() and 0xFF) shl 8) or
                        (digest[offset + 3].toInt() and 0xFF)
                val chunk = "%05d".format(value % 100000)
                if (i > 0) sb.append(" ")
                sb.append(chunk)
            }
            sb.toString()
        } catch (_: Exception) {
            "00000 00000 00000 00000 00000 00000 00000 00000 00000 00000 00000 00000"
        }
    }

    private fun formatSafetyDigest(myAccountId: String, peerAccountId: String): String {
        val md = MessageDigest.getInstance("SHA-512")
        md.update("LITHOQ_POST_QUANTUM_SAFETY_NUMBER_V1".toByteArray(StandardCharsets.UTF_8))
        val sortedIds = listOf(myAccountId, peerAccountId).sorted()
        md.update(sortedIds[0].toByteArray(StandardCharsets.UTF_8))
        md.update(sortedIds[1].toByteArray(StandardCharsets.UTF_8))
        val digest = md.digest()
        val sb = StringBuilder()
        for (i in 0 until 12) {
            val offset = (i * 4) % (digest.size - 4)
            val value = ((digest[offset].toInt() and 0x7F) shl 24) or
                ((digest[offset + 1].toInt() and 0xFF) shl 16) or
                ((digest[offset + 2].toInt() and 0xFF) shl 8) or
                (digest[offset + 3].toInt() and 0xFF)
            val chunk = "%05d".format(value % 100000)
            if (i > 0) sb.append(" ")
            sb.append(chunk)
        }
        return sb.toString()
    }

    /**
     * Cryptographically calculates a 60-digit Group Safety Number (Fingerprint)
     * bound to the group ID and TreeKEM MLS epoch confirmation tag.
     */
    fun calculateGroupFingerprint(groupId: String, confirmationTag: ByteArray): String {
        return try {
            val md = MessageDigest.getInstance("SHA-512")
            md.update("LITHOQ_GROUP_TREEKEM_MLS_FINGERPRINT_V1".toByteArray(StandardCharsets.UTF_8))
            md.update(groupId.toByteArray(StandardCharsets.UTF_8))
            md.update(confirmationTag)
            val digest = md.digest()

            val sb = StringBuilder()
            for (i in 0 until 12) {
                val offset = (i * 4) % (digest.size - 4)
                val value = ((digest[offset].toInt() and 0x7F) shl 24) or
                        ((digest[offset + 1].toInt() and 0xFF) shl 16) or
                        ((digest[offset + 2].toInt() and 0xFF) shl 8) or
                        (digest[offset + 3].toInt() and 0xFF)
                val chunk = "%05d".format(value % 100000)
                if (i > 0) sb.append(" ")
                sb.append(chunk)
            }
            sb.toString()
        } catch (_: Exception) {
            "00000 00000 00000 00000 00000 00000 00000 00000 00000 00000 00000 00000"
        }
    }

    suspend fun setSafetyNumberVerified(context: Context, conversationId: String, isVerified: Boolean) = withContext(Dispatchers.IO) {
        if (isUiTestSession(context)) return@withContext
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        ConversationDao(db).setSafetyNumberVerified(conversationId, isVerified)
        if (isVerified) {
            PeerIdentityTrustDao(db).clearWarningOnManualVerification(conversationId)
        }
    }

    data class PeerTrustUiStatus(
        val keyChangeWarning: String? = null,
        val continuityNotice: String? = null,
        val ktGossipAlert: String? = null,
        val safetyNumber: String? = null,
        val isVerified: Boolean = true
    )

    suspend fun getPeerTrustUiStatus(context: Context, peerAccountId: String): PeerTrustUiStatus = withContext(Dispatchers.IO) {
        if (isUiTestSession(context)) {
            return@withContext PeerTrustUiStatus(
                safetyNumber = calculateSafetyNumber(context, peerAccountId),
                isVerified = true
            )
        }
        try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val trust = PeerIdentityTrustDao(db).getPeerTrust(peerAccountId)
            val conv = ConversationDao(db).getConversation(peerAccountId)
            val equivocation = TransparencyAuditDao(db).getLatestEquivocationAlert()
            PeerTrustUiStatus(
                keyChangeWarning = if (trust?.keyChangedUnverified == true) trust.continuityNotice else null,
                continuityNotice = if (trust?.keyChangedUnverified == false && trust.continuityVerified) trust.continuityNotice else null,
                ktGossipAlert = equivocation,
                safetyNumber = conv?.safetyNumber,
                isVerified = conv?.isVerified ?: true
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            PeerTrustUiStatus()
        }
    }

    suspend fun dismissContinuityNotice(context: Context, peerAccountId: String) = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        PeerIdentityTrustDao(db).dismissNotice(peerAccountId)
    }

    suspend fun refreshPeerTrustState(context: Context, peerAccountId: String): PeerTrustEvaluation? = withContext(Dispatchers.IO) {
        if (!NetworkModule.isOnline(context)) return@withContext null
        try {
            val resp = NetworkModule.getIdentityApiService(context).getRecipientPrekeyBundles(peerAccountId)
            val body = if (resp.isSuccessful) resp.body() else null
            if (body == null) return@withContext null

            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val myAccountId = SessionManager.getInstance(context).getAccountId() ?: "my_account"
            val myKeys = IdentityKeyDao(db).getIdentityKeys()
            val eval = PeerTrustCoordinator.evaluateAndUpdatePeerBundles(
                db = db,
                myAccountId = myAccountId,
                myKeys = myKeys,
                response = body
            )
            if (eval?.keyChangedUnverified == true) {
                runCatching {
                    ScheduledMessageRepository.getInstance().onSafetyNumberChangedInDb(context, db, peerAccountId)
                }
            }
            val targetDeviceId = eval?.primaryDeviceId ?: body.deviceBundles.firstOrNull()?.deviceId
            val ktCheck = auditPeerKeyInclusion(context, peerAccountId, targetDeviceId)
            if (ktCheck is NetworkResult.Success && !ktCheck.data.isVerified) {
                ConversationDao(db).setSafetyNumberVerified(peerAccountId, false)
            }
            eval
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun auditPeerKeyInclusion(
        context: Context,
        peerAccountId: String,
        deviceId: String?
    ): NetworkResult<KeyInclusionAuditResult> {
        val ktCheck = KeyTransparencyRepository().verifyRecipientKeyInclusion(
            context = context,
            recipientAccountId = peerAccountId,
            deviceId = deviceId
        )
        when (ktCheck) {
            is NetworkResult.Success -> if (!ktCheck.data.isVerified) {
                GlobalFaultHandler.recordFault(
                    source = FaultSource.SECURITY_POLICY,
                    title = "Peer Key Inclusion Audit Failed",
                    message = "${ktCheck.data.message} ($peerAccountId)",
                    severity = FaultSeverity.CRITICAL,
                    endpointOrComponent = "GET /api/v1/keys/transparency/inclusion-proof",
                    surfaceAlert = true
                )
            }
            is NetworkResult.Failure -> {
                if (ktCheck !is NetworkResult.Failure.NoConnection &&
                    ktCheck !is NetworkResult.Failure.NetworkError &&
                    ktCheck !is NetworkResult.Failure.SessionExpired
                ) {
                    val code = (ktCheck as? NetworkResult.Failure.HttpError)?.code
                    GlobalFaultHandler.recordFault(
                        source = FaultSource.SECURITY_POLICY,
                        title = "Peer Inclusion Audit Unavailable",
                        message = ktCheck.message,
                        correlationId = ktCheck.correlationId,
                        severity = if (ktCheck is NetworkResult.Failure.SecurityViolation || (code != null && code >= 500)) {
                            FaultSeverity.ERROR
                        } else {
                            FaultSeverity.WARNING
                        },
                        endpointOrComponent = "GET /api/v1/keys/transparency/inclusion-proof",
                        httpStatus = code,
                        surfaceAlert = ktCheck is NetworkResult.Failure.SecurityViolation
                    )
                }
            }
        }
        return ktCheck
    }

    private suspend fun encodePayloadWithGossip(
        context: Context,
        plaintext: String,
        maxAllowedBytes: Int
    ): ByteArray {
        val raw = plaintext.toByteArray(StandardCharsets.UTF_8)
        val gossip = try {
            KeyTransparencyRepository().getLatestGossipableTreeHead(context)
        } catch (_: Exception) {
            null
        }
        return ContinuityAndGossipCodec.encodeWithGossip(raw, gossip, maxAllowedBytes)
    }

    private suspend fun decodeAndAuditInboundPayload(
        context: Context,
        decryptedBytes: ByteArray,
        peerAccountId: String
    ): Pair<String, String?> {
        val decoded = ContinuityAndGossipCodec.decodeWithGossip(decryptedBytes)
        var gossipAlert: String? = null
        if (decoded.gossip != null) {
            try {
                val obs = KeyTransparencyRepository().verifyGossipedTreeHead(
                    context = context,
                    gossip = decoded.gossip,
                    peerAccountId = peerAccountId
                )
                if (obs?.equivocationDetected == true) {
                    gossipAlert = obs.alertMessage
                }
            } catch (_: Exception) {}
        }
        return decoded.plaintext to gossipAlert
    }

    private data class E2eeTransmitResult(
        val transmissionSuccess: Boolean,
        val seqNumber: Long,
        val initiatedFreshSession: Boolean
    )

    private suspend fun encryptAndTransmitE2eeFrame(
        context: Context,
        db: net.zetetic.database.sqlcipher.SQLiteDatabase,
        effectiveConvId: String,
        effectivePeerId: String,
        currentAccountId: String,
        myHandle: String,
        myDisplayName: String,
        wirePlaintext: String
    ): E2eeTransmitResult {
        val ratchetDao = RatchetSessionDao(db)
        val isGroup = effectiveConvId.startsWith("group_") || effectivePeerId.startsWith("group_")
        val outboundFrames: List<ByteArray>
        val mailboxHex: String
        val seqNumber: Long
        val targetDevId: String
        var initiatedFreshSession = false

        if (isGroup) {
            val treeKemEngine = PqTreeKemEngine()
            var sessionRecord = ratchetDao.getSession(effectivePeerId)
            val epochState: GroupEpochState
            if (sessionRecord == null) {
                epochState = PqTreeKemEngine.createGenesisEpoch(effectivePeerId)
                ratchetDao.saveSession(
                    RatchetSessionRecord(
                        peerAccountId = effectivePeerId,
                        peerDeviceId = "squad-broadcast-sealed",
                        serializedSnapshot = epochState.serialize(),
                        updatedAt = System.currentTimeMillis()
                    )
                )
            } else {
                epochState = GroupEpochState.deserialize(sessionRecord.serializedSnapshot)
            }

            epochState.messageCounter += 1
            seqNumber = epochState.messageCounter
            targetDevId = "squad-broadcast-sealed"

            val rawContentBytes = wirePlaintext.toByteArray(StandardCharsets.UTF_8)
            val idKeys = IdentityKeyDao(db).getIdentityKeys()
                ?: throw SecurityException("Local E2EE identity keys unavailable; refusing unauthenticated group message.")
            if (idKeys.ed25519PublicKey.size != 32 || idKeys.ed25519PrivateKey.size < 32) {
                throw SecurityException("Local Ed25519 identity keys corrupt; refusing unauthenticated group message.")
            }
            val senderCert = SealedSenderCertificateManager.getOrFetchOwnCertificateBytes(
                context = context,
                identityKeyPublic = idKeys.ed25519PublicKey
            )
            val plaintextBytes = GroupSenderEnvelope.seal(
                groupId = epochState.groupId,
                epoch = epochState.epoch,
                sequenceNumber = seqNumber,
                senderAccountId = currentAccountId,
                senderUsername = myHandle,
                senderDisplayName = myDisplayName,
                contentBytes = rawContentBytes,
                ed25519PublicKey = idKeys.ed25519PublicKey,
                ed25519PrivateKey = idKeys.ed25519PrivateKey,
                senderCertificate = senderCert,
                mldsaPublicKey = idKeys.mldsaPublicKey,
                mldsaPrivateKey = idKeys.mldsaPrivateKey
            )
            outboundFrames = listOf(treeKemEngine.encryptGroupMessage(epochState, plaintextBytes, seqNumber))

            mailboxHex = BlindMailboxManager.deriveGroupMailboxIdHex(
                groupRendezvousSeed = epochState.groupRendezvousSeed,
                epoch = epochState.epoch,
                messageCounter = seqNumber
            )

            ratchetDao.saveSession(
                RatchetSessionRecord(
                    peerAccountId = effectivePeerId,
                    peerDeviceId = targetDevId,
                    serializedSnapshot = epochState.serialize(),
                    updatedAt = System.currentTimeMillis()
                )
            )
        } else {
            var sessionRecord = ratchetDao.getSession(effectivePeerId)
            initiatedFreshSession = sessionRecord == null
            val ratchet: PqDoubleRatchet

            if (sessionRecord == null) {
                val prekeyResponse = try {
                    NetworkModule.getIdentityApiService(context).getRecipientPrekeyBundles(effectivePeerId)
                } catch (_: Exception) {
                    null
                }

                val bundleBody = prekeyResponse?.body()
                val primaryBundle = bundleBody?.deviceBundles?.firstOrNull()
                if (primaryBundle != null) {
                    val ktCheck = auditPeerKeyInclusion(context, effectivePeerId, primaryBundle.deviceId)
                    if (ktCheck is NetworkResult.Success && !ktCheck.data.isVerified) {
                        throw SecurityException("Key Transparency audit failed for $effectivePeerId: ${ktCheck.data.message}")
                    } else if (ktCheck is NetworkResult.Failure) {
                        android.util.Log.w("MessageRepository", "Key Transparency inclusion check skipped (${ktCheck.message}) for $effectivePeerId")
                    }

                    val identityKeys = IdentityKeyDao(db).getIdentityKeys()
                        ?: throw SecurityException("Local E2EE identity keys unavailable; refusing PQXDH handshake without cryptographic identity.")
                    PeerTrustCoordinator.evaluateAndUpdatePeerBundles(
                        db = db,
                        myAccountId = currentAccountId,
                        myKeys = identityKeys,
                        response = bundleBody,
                        preferredDeviceId = primaryBundle.deviceId
                    )

                    val aliceIdentityPriv = identityKeys.ed25519PrivateKey
                    val aliceKyberPriv = identityKeys.kyberPrivateKey
                    if (aliceIdentityPriv.size < 32 || aliceKyberPriv.size < 3168) {
                        throw SecurityException("Corrupt local E2EE identity keys; refusing PQXDH handshake.")
                    }
                    val senderCertBytes = SealedSenderCertificateManager.getOrFetchOwnCertificateBytes(
                        context,
                        identityKeys.ed25519PublicKey
                    )
                    if (senderCertBytes.isEmpty()) {
                        throw SecurityException(
                            "Sealed sender delivery certificate unavailable for $currentAccountId; refusing uncertified PQXDH handshake."
                        )
                    }

                    val senderDisplay = AccountDao(db).getAccount()?.displayName
                        ?: SessionManager.getInstance(context).getUsername()
                        ?: currentAccountId

                    val handshakePlaintext = encodePayloadWithGossip(context, wirePlaintext, maxAllowedBytes = 2000)
                    val handshakeResult = PqxdhHandshake.initiateAlice(
                        aliceIdentityPrivate = aliceIdentityPriv,
                        aliceKyberIdentityPrivate = aliceKyberPriv,
                        bobBundle = primaryBundle,
                        initialPlaintext = handshakePlaintext,
                        senderAccountId = currentAccountId,
                        senderDisplayName = senderDisplay,
                        senderCertificate = senderCertBytes
                    )
                    ratchet = handshakeResult.ratchet
                    targetDevId = "sealed-anonymous"
                    seqNumber = 0L

                    val snapshotBytes = ratchet.exportState().serialize()
                    ratchetDao.saveSession(
                        RatchetSessionRecord(
                            peerAccountId = effectivePeerId,
                            peerDeviceId = primaryBundle.deviceId,
                            serializedSnapshot = snapshotBytes,
                            updatedAt = System.currentTimeMillis()
                        )
                    )

                    val serializedHandshake = handshakeResult.initiationMessage.serialize()
                    val epochHour = BlindMailboxManager.currentEpochHour()
                    val mailboxHash = BlindMailboxManager.computeMailboxId(effectivePeerId.toByteArray(StandardCharsets.UTF_8), epochHour)
                    mailboxHex = BlindMailboxManager.toHex(mailboxHash)
                    val bobIdentityEd25519 = try {
                        Base64.getDecoder().decode(primaryBundle.identityKeyPublicBase64.trim())
                    } catch (e: Exception) {
                        throw SecurityException("Invalid recipient Ed25519 identity key encoding for $effectivePeerId.", e)
                    }
                    if (bobIdentityEd25519.size != 32) {
                        throw SecurityException("Invalid recipient Ed25519 identity key length (${bobIdentityEd25519.size}) for $effectivePeerId.")
                    }

                    outboundFrames = packNormalizedSealedFrames(
                        context = context,
                        recipientIdentityKeyEd25519 = bobIdentityEd25519,
                        innerFrameType = FrameType.KEY_EXCHANGE_INIT,
                        innerSequenceNumber = seqNumber,
                        mailboxHash = mailboxHash,
                        innerPayload = serializedHandshake,
                        senderIdentityPublicKey = identityKeys.ed25519PublicKey,
                        senderCertificateOverride = senderCertBytes
                    )
                } else {
                    throw SecurityException(
                        "Recipient prekey bundle unavailable for $effectivePeerId; refusing insecure deterministic session fallback."
                    )
                }
            } else {
                val snapshot = PqDoubleRatchet.RatchetStateSnapshot.deserialize(sessionRecord.serializedSnapshot)
                ratchet = PqDoubleRatchet.fromSnapshot(snapshot)
                targetDevId = "sealed-anonymous"

                val plaintextBytes = encodePayloadWithGossip(context, wirePlaintext, maxAllowedBytes = 3600)
                val ratchetMsg = ratchet.ratchetEncrypt(plaintextBytes)
                seqNumber = ratchetMsg.header.sequenceNumber.toLong()

                val updatedSnapshotBytes = ratchet.exportState().serialize()
                ratchetDao.saveSession(
                    RatchetSessionRecord(
                        peerAccountId = effectivePeerId,
                        peerDeviceId = sessionRecord.peerDeviceId,
                        serializedSnapshot = updatedSnapshotBytes,
                        updatedAt = System.currentTimeMillis()
                    )
                )

                val serializedRatchetMsg = ratchetMsg.serialize()
                val epochHour = BlindMailboxManager.currentEpochHour()
                val mailboxHash = BlindMailboxManager.computeMailboxId(effectivePeerId.toByteArray(StandardCharsets.UTF_8), epochHour)
                mailboxHex = BlindMailboxManager.toHex(mailboxHash)
                val peerIdentityEd25519 = PeerIdentityTrustDao(db).getPeerTrust(effectivePeerId)?.identityKeyPublic

                outboundFrames = packNormalizedSealedFrames(
                    context = context,
                    recipientIdentityKeyEd25519 = peerIdentityEd25519,
                    innerFrameType = FrameType.CHAT_MESSAGE,
                    innerSequenceNumber = seqNumber,
                    mailboxHash = mailboxHash,
                    innerPayload = serializedRatchetMsg,
                    senderIdentityPublicKey = IdentityKeyDao(db).getIdentityKeys()?.ed25519PublicKey
                )
            }
        }

        val transmissionSuccess = outboundFrames.all { frame ->
            transmitThreeTierMessage(
                context = context,
                paddedFrame = frame,
                mailboxHex = mailboxHex,
                targetDeviceId = targetDevId,
                sequenceNumber = 0L,
                isOnionPreferred = true
            )
        }
        if (transmissionSuccess && initiatedFreshSession && !isGroup) {
            BlindCallTokenManager.sendOwnCallTokenToPeerAsync(context, effectivePeerId)
        }
        return E2eeTransmitResult(
            transmissionSuccess = transmissionSuccess,
            seqNumber = seqNumber,
            initiatedFreshSession = initiatedFreshSession
        )
    }

    /**
     * Encrypts and transmits an end-to-end post-quantum message.
     * Routes via Post-Quantum TreeKEM MLS for group chats, or PQ Double Ratchet for 1-on-1 chats.
     */
    suspend fun sendMessage(
        context: Context,
        conversationId: String,
        peerAccountId: String,
        text: String,
        replyToId: String? = null,
        forceConfidential: Boolean = false
    ): Result<ChatMessage> = withContext(Dispatchers.IO) {
        try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val messageDao = MessageDao(db)
            val conversationDao = ConversationDao(db)
            val sessionManager = SessionManager.getInstance(context)

            val currentAccountId = sessionManager.getAccountId() ?: "local_user"
            val localAccount = AccountDao(db).getAccount()
            val myRawUsername = sessionManager.getUsername()?.takeIf { it.isNotBlank() }
                ?: localAccount?.username?.takeIf { it.isNotBlank() }
                ?: currentAccountId
            val myDisplayName = sessionManager.getDisplayName()?.takeIf { it.isNotBlank() }
                ?: localAccount?.displayName?.takeIf { it.isNotBlank() }
                ?: myRawUsername.removePrefix("@")
            val myHandle = GroupSenderEnvelope.normalizeHandle(myRawUsername, myDisplayName, currentAccountId)

            val rawIsGroup = conversationId.startsWith("group_") || peerAccountId.startsWith("group_")
            val (effectiveConvId, effectivePeerId) = if (!rawIsGroup &&
                (conversationId.startsWith("peer_", ignoreCase = true) ||
                    peerAccountId.startsWith("peer_", ignoreCase = true))
            ) {
                healLegacyPeerConversation(context, conversationId, peerAccountId)
            } else {
                conversationId to peerAccountId
            }

            val isGroup = effectiveConvId.startsWith("group_") || effectivePeerId.startsWith("group_")
            val convIsConfidential = forceConfidential ||
                conversationDao.isConfidential(effectiveConvId) ||
                (isGroup && GroupPolicyDao(db).getPolicies(effectiveConvId).isConfidential)
            val wireText = ConfidentialChatPolicy.wrapOutboundContent(text, convIsConfidential)

            val isOnline = NetworkModule.isOnline(context)
            val transmit = encryptAndTransmitE2eeFrame(
                context = context,
                db = db,
                effectiveConvId = effectiveConvId,
                effectivePeerId = effectivePeerId,
                currentAccountId = currentAccountId,
                myHandle = myHandle,
                myDisplayName = myDisplayName,
                wirePlaintext = wireText
            )
            val transmissionSuccess = transmit.transmissionSuccess
            val seqNumber = transmit.seqNumber

            // Persist message locally in SQLCipher
            val msgId = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val status = if (transmissionSuccess) "SENT" else if (!isOnline) "QUEUED_OFFLINE" else "SENDING"

            val quoted = replyToId?.let { messageDao.getMessageById(it) }
            val replyText = quoted?.content
            val replySender = if (quoted != null) {
                if (quoted.isOutgoing) {
                    "You"
                } else {
                    quoted.senderUsername?.takeIf { it.isNotBlank() }
                        ?: quoted.senderDisplayName?.takeIf { it.isNotBlank() }
                        ?: quoted.senderAccountId
                }
            } else null

            val disappearingSeconds = conversationDao.getDisappearingTimer(effectiveConvId)
            val expiresAt = if (disappearingSeconds > 0L) now + disappearingSeconds * 1000L else 0L

            val messageRecord = MessageRecord(
                messageId = msgId,
                conversationId = effectiveConvId,
                senderAccountId = currentAccountId,
                recipientAccountId = effectivePeerId,
                content = text,
                timestamp = now,
                status = status,
                isOutgoing = true,
                sequenceNumber = seqNumber,
                isStarred = false,
                isPinned = false,
                replyToId = replyToId,
                senderDisplayName = if (isGroup) "Me" else null,
                messageType = if (PollWireCodec.isPollMessage(text)) "POLL" else "TEXT",
                expiresAt = expiresAt,
                senderUsername = if (isGroup) myHandle else null,
                isConfidential = convIsConfidential
            )
            messageDao.insertMessage(messageRecord)

            conversationDao.updateLastMessage(
                conversationId = effectiveConvId,
                lastMessage = text,
                timestamp = now,
                incrementUnread = false
            )
            runCatching {
                ScheduledMessageRepository.getInstance().onConversationCryptoAdvancedAsync(context, effectiveConvId)
            }

            val chatMsg = ChatMessage(
                id = msgId,
                text = text,
                senderName = "Me",
                isFromMe = true,
                timestamp = formatTime(now),
                timestampMillis = now,
                status = if (transmissionSuccess) "SENT" else "FAILED",
                isDelivered = transmissionSuccess,
                isRead = false,
                isEncrypted = true,
                isStarred = false,
                isPinned = false,
                replyToId = replyToId,
                replyToText = replyText,
                replyToSender = replySender,
                senderDisplayName = if (isGroup) "Me" else null,
                messageType = if (PollWireCodec.isPollMessage(text)) "POLL" else "TEXT",
                expiresAt = expiresAt,
                senderAccountId = currentAccountId,
                senderUsername = if (isGroup) myHandle else "",
                isConfidential = convIsConfidential
            )

            Result.success(chatMsg)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Encrypts, transmits, and atomically persists an E2EE poll (`messageType = "POLL"` + SQLCipher poll schema).
     */
    suspend fun sendPollMessage(
        context: Context,
        conversationId: String,
        peerAccountId: String,
        pollPayload: PollWirePayload,
        forceConfidential: Boolean = false
    ): Result<ChatMessage> = withContext(Dispatchers.IO) {
        try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val messageDao = MessageDao(db)
            val conversationDao = ConversationDao(db)
            val sessionManager = SessionManager.getInstance(context)

            val currentAccountId = sessionManager.getAccountId()?.trim()?.takeIf { it.isNotBlank() }
                ?: pollPayload.creatorAccountId.ifBlank { "local_user" }
            val localAccount = AccountDao(db).getAccount()
            val myRawUsername = sessionManager.getUsername()?.takeIf { it.isNotBlank() }
                ?: localAccount?.username?.takeIf { it.isNotBlank() }
                ?: currentAccountId
            val myDisplayName = sessionManager.getDisplayName()?.takeIf { it.isNotBlank() }
                ?: localAccount?.displayName?.takeIf { it.isNotBlank() }
                ?: myRawUsername.removePrefix("@")
            val myHandle = GroupSenderEnvelope.normalizeHandle(myRawUsername, myDisplayName, currentAccountId)

            val rawIsGroup = conversationId.startsWith("group_") || peerAccountId.startsWith("group_")
            val (effectiveConvId, effectivePeerId) = if (!rawIsGroup &&
                (conversationId.startsWith("peer_", ignoreCase = true) ||
                    peerAccountId.startsWith("peer_", ignoreCase = true))
            ) {
                healLegacyPeerConversation(context, conversationId, peerAccountId)
            } else {
                conversationId to peerAccountId
            }

            val isGroup = effectiveConvId.startsWith("group_") || effectivePeerId.startsWith("group_")
            val convIsConfidential = forceConfidential ||
                conversationDao.isConfidential(effectiveConvId) ||
                (isGroup && GroupPolicyDao(db).getPolicies(effectiveConvId).isConfidential)

            val normalizedPayload = pollPayload.copy(creatorAccountId = currentAccountId)
            val wireContent = PollWireCodec.encodePoll(normalizedPayload)
            val wireText = ConfidentialChatPolicy.wrapOutboundContent(wireContent, convIsConfidential)

            val isOnline = NetworkModule.isOnline(context)
            val transmit = encryptAndTransmitE2eeFrame(
                context = context,
                db = db,
                effectiveConvId = effectiveConvId,
                effectivePeerId = effectivePeerId,
                currentAccountId = currentAccountId,
                myHandle = myHandle,
                myDisplayName = myDisplayName,
                wirePlaintext = wireText
            )
            val transmissionSuccess = transmit.transmissionSuccess
            val seqNumber = transmit.seqNumber

            val msgId = UUID.randomUUID().toString()
            val now = normalizedPayload.createdAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
            val status = if (transmissionSuccess) "SENT" else if (!isOnline) "QUEUED_OFFLINE" else "SENDING"
            val disappearingSeconds = conversationDao.getDisappearingTimer(effectiveConvId)
            val expiresAt = if (disappearingSeconds > 0L) now + disappearingSeconds * 1000L else 0L

            val messageRecord = MessageRecord(
                messageId = msgId,
                conversationId = effectiveConvId,
                senderAccountId = currentAccountId,
                recipientAccountId = effectivePeerId,
                content = wireContent,
                timestamp = now,
                status = status,
                isOutgoing = true,
                sequenceNumber = seqNumber,
                isStarred = false,
                isPinned = normalizedPayload.autoPin,
                replyToId = null,
                senderDisplayName = if (isGroup) "Me" else null,
                messageType = "POLL",
                expiresAt = expiresAt,
                senderUsername = if (isGroup) myHandle else null,
                isConfidential = convIsConfidential
            )
            messageDao.insertMessage(messageRecord)
            if (normalizedPayload.autoPin) {
                messageDao.setMessagePinned(effectiveConvId, msgId, true)
            }

            PollRepository.getInstance().persistPollRecordInDb(
                db = db,
                conversationId = effectiveConvId,
                messageId = msgId,
                authenticatedSenderId = currentAccountId,
                isGroup = isGroup,
                senderIsBlocked = false,
                payload = normalizedPayload,
                fallbackTimestampMs = now
            )

            conversationDao.updateLastMessage(
                conversationId = effectiveConvId,
                lastMessage = wireContent,
                timestamp = now,
                incrementUnread = false
            )
            runCatching {
                ScheduledMessageRepository.getInstance().onConversationCryptoAdvancedAsync(context, effectiveConvId)
            }

            val chatMsg = ChatMessage(
                id = msgId,
                text = wireContent,
                senderName = "Me",
                isFromMe = true,
                timestamp = formatTime(now),
                timestampMillis = now,
                status = if (transmissionSuccess) "SENT" else "FAILED",
                isDelivered = transmissionSuccess,
                isRead = false,
                isEncrypted = true,
                isStarred = false,
                isPinned = normalizedPayload.autoPin,
                replyToId = null,
                replyToText = null,
                replyToSender = null,
                senderDisplayName = if (isGroup) "Me" else null,
                messageType = "POLL",
                expiresAt = expiresAt,
                senderAccountId = currentAccountId,
                senderUsername = if (isGroup) myHandle else "",
                isConfidential = convIsConfidential
            )
            Result.success(chatMsg)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Transmits an encrypted silent poll control packet (`[[LQVOTE:1|...]]`, `[[LQPOLL_OPT:1|...]]`,
     * `[[LQPOLL_CLOSE:1|...]]`) without inserting a visible message row.
     */
    suspend fun sendSilentPollControl(
        context: Context,
        conversationId: String,
        peerAccountId: String,
        rawControlPayload: String
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            if (!NetworkModule.isOnline(context)) return@withContext false
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val conversationDao = ConversationDao(db)
            val sessionManager = SessionManager.getInstance(context)

            val currentAccountId = sessionManager.getAccountId()?.trim()?.takeIf { it.isNotBlank() } ?: "local_user"
            val localAccount = AccountDao(db).getAccount()
            val myRawUsername = sessionManager.getUsername()?.takeIf { it.isNotBlank() }
                ?: localAccount?.username?.takeIf { it.isNotBlank() }
                ?: currentAccountId
            val myDisplayName = sessionManager.getDisplayName()?.takeIf { it.isNotBlank() }
                ?: localAccount?.displayName?.takeIf { it.isNotBlank() }
                ?: myRawUsername.removePrefix("@")
            val myHandle = GroupSenderEnvelope.normalizeHandle(myRawUsername, myDisplayName, currentAccountId)

            val rawIsGroup = conversationId.startsWith("group_") || peerAccountId.startsWith("group_")
            val (effectiveConvId, effectivePeerId) = if (!rawIsGroup &&
                (conversationId.startsWith("peer_", ignoreCase = true) ||
                    peerAccountId.startsWith("peer_", ignoreCase = true))
            ) {
                healLegacyPeerConversation(context, conversationId, peerAccountId)
            } else {
                conversationId to peerAccountId
            }

            val isGroup = effectiveConvId.startsWith("group_") || effectivePeerId.startsWith("group_")
            val convIsConfidential = conversationDao.isConfidential(effectiveConvId) ||
                (isGroup && GroupPolicyDao(db).getPolicies(effectiveConvId).isConfidential)
            val wireText = ConfidentialChatPolicy.wrapOutboundContent(rawControlPayload, convIsConfidential)

            val transmit = encryptAndTransmitE2eeFrame(
                context = context,
                db = db,
                effectiveConvId = effectiveConvId,
                effectivePeerId = effectivePeerId,
                currentAccountId = currentAccountId,
                myHandle = myHandle,
                myDisplayName = myDisplayName,
                wirePlaintext = wireText
            )
            if (transmit.transmissionSuccess) {
                runCatching {
                    ScheduledMessageRepository.getInstance().onConversationCryptoAdvancedAsync(context, effectiveConvId)
                }
            }
            transmit.transmissionSuccess
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Deletes a message locally from SQLCipher, updates conversation summary, and triggers remote pop-and-shred if requested.
     */
    suspend fun deleteMessage(
        context: Context,
        conversationId: String,
        messageId: String,
        forEveryone: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val messageDao = MessageDao(db)
        val conversationDao = ConversationDao(db)

        if (forEveryone) {
            try {
                // Pop-and-shred delivery frame remote call via MessagingApiService (Port 8082)
                NetworkModule.executeMessaging(context) { api ->
                    api.popAndShredDeliveryAck(messageId)
                }
            } catch (_: Exception) {}
        }

        val existingRecord = messageDao.getMessageById(messageId)
        val linkedReminder = runCatching { MessageReminderDao(db).getByMessageId(messageId) }.getOrNull()
        val deleted = messageDao.deleteMessage(messageId)
        if (deleted) {
            linkedReminder?.let {
                ReminderAlarmScheduler.cancelReminder(context, it.reminderId)
                ReminderRepository.notifyRemindersChanged()
            }
            if (existingRecord != null) {
                SenderFileAliasStore.removeAliasesFromDescriptors(context, listOf(existingRecord.content))
            }
        }

        // Resync conversation lastMessage to the latest remaining message in this chat
        val remaining = messageDao.getMessagesForConversation(conversationId, limit = 1).firstOrNull()
        if (remaining != null) {
            conversationDao.updateLastMessage(
                conversationId = conversationId,
                lastMessage = remaining.content,
                timestamp = remaining.timestamp,
                incrementUnread = false
            )
        } else {
            conversationDao.updateLastMessage(
                conversationId = conversationId,
                lastMessage = "",
                timestamp = System.currentTimeMillis(),
                incrementUnread = false
            )
        }
        deleted
    }

    /**
     * Toggles the starred state of a message in SQLCipher.
     */
    suspend fun toggleStarMessage(
        context: Context,
        messageId: String,
        isStarred: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        if (isUiTestSession(context)) return@withContext true
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        MessageDao(db).setMessageStarred(messageId, isStarred)
    }

    /**
     * Retrieves all starred messages for a specific conversation from SQLCipher.
     */
    suspend fun getStarredMessages(
        context: Context,
        conversationId: String
    ): List<ChatMessage> = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val messageDao = MessageDao(db)
        val records = messageDao.getStarredMessages(conversationId)
        val recordMap = records.associateBy { it.messageId }

        records.map { record ->
            val quoted = record.replyToId?.let { recordMap[it] ?: messageDao.getMessageById(it) }
            val resolvedSender = if (record.isOutgoing) {
                "Me"
            } else if (!record.senderDisplayName.isNullOrBlank()) {
                record.senderDisplayName
            } else {
                record.senderAccountId
            }

            ChatMessage(
                id = record.messageId,
                text = record.content,
                senderName = resolvedSender,
                isFromMe = record.isOutgoing,
                timestamp = formatTime(record.timestamp),
                timestampMillis = record.timestamp,
                status = record.status,
                isDelivered = record.status in listOf("DELIVERED", "READ"),
                isRead = record.status == "READ",
                isEncrypted = true,
                isStarred = true,
                isPinned = record.isPinned,
                replyToId = record.replyToId,
                replyToText = quoted?.content,
                senderDisplayName = record.senderDisplayName,
                messageType = record.messageType,
                isConfidential = record.isConfidential
            )
        }
    }

    /**
     * Searches messages inside a conversation matching the given query text from SQLCipher.
     */
    suspend fun searchMessages(
        context: Context,
        conversationId: String,
        query: String
    ): List<ChatMessage> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val messageDao = MessageDao(db)
        val blockedIds = messageDao.getBlockedIdentifiersSet()
        val records = messageDao.searchMessages(conversationId, query)
            .filter {
                !messageDao.isSenderInBlockedSet(
                    blockedIdentifiers = blockedIds,
                    senderAccountId = it.senderAccountId,
                    senderUsername = it.senderUsername,
                    isOutgoing = it.isOutgoing
                ) && LithoqRichTextCodec.plainText(it.content).contains(query, ignoreCase = true)
            }

        records.map { record ->
            val resolvedSender = if (record.isOutgoing) {
                "Me"
            } else if (!record.senderUsername.isNullOrBlank()) {
                record.senderUsername
            } else if (!record.senderDisplayName.isNullOrBlank()) {
                record.senderDisplayName
            } else {
                record.senderAccountId
            }

            ChatMessage(
                id = record.messageId,
                text = record.content,
                senderName = resolvedSender,
                isFromMe = record.isOutgoing,
                timestamp = formatTime(record.timestamp),
                timestampMillis = record.timestamp,
                status = record.status,
                isDelivered = record.status in listOf("DELIVERED", "READ"),
                isRead = record.status == "READ",
                isEncrypted = true,
                isStarred = record.isStarred,
                isPinned = record.isPinned,
                replyToId = record.replyToId,
                senderDisplayName = record.senderDisplayName,
                messageType = record.messageType,
                senderAccountId = record.senderAccountId,
                senderUsername = record.senderUsername.orEmpty(),
                isConfidential = record.isConfidential
            )
        }
    }

    /**
     * Toggles the pinned state of a message in SQLCipher for the given conversation.
     */
    suspend fun togglePinMessage(
        context: Context,
        conversationId: String,
        messageId: String,
        isPinned: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        MessageDao(db).setMessagePinned(conversationId, messageId, isPinned)
    }

    /**
     * Retrieves the currently active pinned message for a conversation.
     */
    suspend fun getPinnedMessage(
        context: Context,
        conversationId: String
    ): ChatMessage? = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val record = MessageDao(db).getPinnedMessage(conversationId) ?: return@withContext null
        val resolvedSender = when {
            record.isOutgoing -> "Me"
            !record.senderUsername.isNullOrBlank() -> record.senderUsername
            !record.senderDisplayName.isNullOrBlank() -> record.senderDisplayName
            else -> record.senderAccountId
        }
        ChatMessage(
            id = record.messageId,
            text = record.content,
            senderName = resolvedSender,
            isFromMe = record.isOutgoing,
            timestamp = formatTime(record.timestamp),
            timestampMillis = record.timestamp,
            status = record.status,
            isDelivered = record.status in listOf("DELIVERED", "READ"),
            isRead = record.status == "READ",
            isEncrypted = true,
            isStarred = record.isStarred,
            isPinned = record.isPinned,
            replyToId = record.replyToId,
            senderDisplayName = record.senderDisplayName,
            messageType = record.messageType,
            expiresAt = record.expiresAt,
            senderAccountId = record.senderAccountId,
            senderUsername = record.senderUsername.orEmpty(),
            isConfidential = record.isConfidential
        )
    }

    /**
     * Hardware-enforced sovereign user blocking persisted in SQLCipher and synced to backend :8081.
     */
    private fun isUiTestSession(context: Context): Boolean {
        val sm = SessionManager.getInstance(context)
        val accountId = sm.getAccountId()
        val token = sm.getAccessToken()
        return accountId == "TEST-8842-DEM9" || (token != null && token.startsWith("test_"))
    }

    private fun parseIsoEpochMs(raw: String?): Long {
        if (raw.isNullOrBlank()) return System.currentTimeMillis()
        return runCatching { Instant.parse(raw.trim()).toEpochMilli() }
            .getOrElse { System.currentTimeMillis() }
    }

    private fun isBlockedPeerOrUsername(
        db: net.zetetic.database.sqlcipher.SQLiteDatabase,
        peerIdentifier: String?
    ): Boolean {
        val clean = peerIdentifier?.trim().orEmpty()
        if (clean.isBlank()) return false
        val dao = MessageDao(db)
        if (dao.isUserBlocked(clean)) return true
        val conv = ConversationDao(db).getConversation(clean)
        if (conv != null && dao.isUserBlocked(conv.peerAccountId, conv.peerUsername)) {
            return true
        }
        return false
    }

    suspend fun blockUser(
        context: Context,
        peerAccountId: String,
        displayName: String? = null,
        username: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (isUiTestSession(context)) return@withContext true
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val messageDao = MessageDao(db)
        val conv = ConversationDao(db).getConversation(peerAccountId)
        val contactMeta = ContactDao(db).getAllContacts()
            .firstOrNull {
                it.recipientAccountId.equals(peerAccountId, ignoreCase = true) ||
                    (!username.isNullOrBlank() && String(it.encryptedPayload, Charsets.UTF_8)
                        .contains(username.removePrefix("@"), ignoreCase = true))
            }
            ?.let {
                val parts = String(it.encryptedPayload, Charsets.UTF_8).split("|")
                parts.getOrNull(0)?.trim().orEmpty() to parts.getOrNull(1)?.trim().orEmpty()
            }

        val resolvedName = displayName?.trim()?.takeIf { it.isNotBlank() }
            ?: conv?.peerDisplayName?.takeIf { it.isNotBlank() }
            ?: contactMeta?.first?.takeIf { it.isNotBlank() }
        val resolvedHandle = username?.trim()?.takeIf { it.isNotBlank() }
            ?: conv?.peerUsername?.takeIf { it.isNotBlank() }
            ?: contactMeta?.second?.takeIf { it.isNotBlank() }

        val localSaved = messageDao.blockUser(
            accountId = peerAccountId,
            displayName = resolvedName,
            username = resolvedHandle
        )
        if (!resolvedHandle.isNullOrBlank()) {
            AvatarSyncManager.purgePeerAvatarLocalCache(context, resolvedHandle)
        }
        AvatarSyncManager.purgePeerAvatarLocalCache(context, peerAccountId)
        refreshSharedGroupPreviews(db)

        if (!isUiTestSession(context) && NetworkModule.isOnline(context)) {
            val lookupTarget = when {
                peerAccountId.matches(Regex("[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}", RegexOption.IGNORE_CASE)) -> peerAccountId
                !resolvedHandle.isNullOrBlank() -> resolvedHandle.removePrefix("@")
                else -> peerAccountId
            }
            if (lookupTarget.isNotBlank()) {
                val remote = NetworkModule.execute(context) { api ->
                    api.blockUser(targetIdentifier = lookupTarget)
                }
                if (remote is NetworkResult.Success) {
                    val dto = remote.data
                    val remoteHandle = if (dto.username.startsWith("@")) dto.username else "@${dto.username}"
                    messageDao.blockUser(
                        accountId = dto.accountId,
                        displayName = dto.displayName,
                        username = remoteHandle,
                        blockedAt = parseIsoEpochMs(dto.blockedAt)
                    )
                    if (!dto.accountId.equals(peerAccountId, ignoreCase = true)) {
                        messageDao.blockUser(
                            accountId = peerAccountId,
                            displayName = dto.displayName,
                            username = remoteHandle,
                            blockedAt = parseIsoEpochMs(dto.blockedAt)
                        )
                        runCatching {
                            ScheduledMessageRepository.getInstance().onConversationBlockedOrLeft(
                                context = context,
                                db = db,
                                conversationId = dto.accountId,
                                reason = "Failed: recipient blocked"
                            )
                        }
                    }
                }
            }
        }
        if (localSaved) {
            runCatching {
                ScheduledMessageRepository.getInstance().onConversationBlockedOrLeft(
                    context = context,
                    db = db,
                    conversationId = peerAccountId,
                    reason = "Failed: recipient blocked"
                )
            }
        }
        localSaved
    }

    suspend fun unblockUser(
        context: Context,
        peerAccountId: String,
        username: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (isUiTestSession(context)) return@withContext true
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val messageDao = MessageDao(db)
        val conv = ConversationDao(db).getConversation(peerAccountId)
        val effectiveHandle = username?.trim()?.takeIf { it.isNotBlank() }
            ?: conv?.peerUsername?.takeIf { it.isNotBlank() }

        val localRemoved = messageDao.unblockUser(peerAccountId, effectiveHandle)
        refreshSharedGroupPreviews(db)

        if (!isUiTestSession(context) && NetworkModule.isOnline(context)) {
            val lookupTarget = when {
                peerAccountId.matches(Regex("[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}", RegexOption.IGNORE_CASE)) -> peerAccountId
                !effectiveHandle.isNullOrBlank() -> effectiveHandle.removePrefix("@")
                else -> peerAccountId
            }
            if (lookupTarget.isNotBlank()) {
                NetworkModule.execute(context) { api ->
                    api.unblockUser(targetIdentifier = lookupTarget)
                }
            }
        }
        localRemoved
    }

    private fun refreshSharedGroupPreviews(db: net.zetetic.database.sqlcipher.SQLiteDatabase) {
        val conversationDao = ConversationDao(db)
        val messageDao = MessageDao(db)
        conversationDao.getAllConversations()
            .filter { it.conversationId.startsWith("group_") }
            .forEach { conv ->
                val latestUnblocked = messageDao.getLastUnblockedMessage(conv.conversationId)
                val nextPreview = latestUnblocked?.content ?: "Group activity"
                val nextTimestamp = latestUnblocked?.timestamp ?: conv.lastTimestamp
                conversationDao.updateLastMessage(
                    conversationId = conv.conversationId,
                    lastMessage = nextPreview,
                    timestamp = nextTimestamp,
                    incrementUnread = false
                )
            }
    }

    suspend fun getBlockedIdentifiersSet(context: Context): Set<String> = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        MessageDao(db).getBlockedIdentifiersSet()
    }

    suspend fun isUserBlocked(context: Context, peerAccountId: String): Boolean = withContext(Dispatchers.IO) {
        if (isUiTestSession(context)) return@withContext false
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        isBlockedPeerOrUsername(db, peerAccountId)
    }

    suspend fun getBlockedUsers(
        context: Context,
        syncFromServer: Boolean = true
    ): List<BlockedUserRecord> = withContext(Dispatchers.IO) {
        if (isUiTestSession(context)) return@withContext emptyList()
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val messageDao = MessageDao(db)
        if (syncFromServer && !isUiTestSession(context) && NetworkModule.isOnline(context)) {
            val res = NetworkModule.execute(context) { api -> api.getBlockedUsers() }
            if (res is NetworkResult.Success) {
                val mapped = res.data.map { dto ->
                    val handle = if (dto.username.startsWith("@")) dto.username else "@${dto.username}"
                    BlockedUserRecord(
                        accountId = dto.accountId,
                        displayName = dto.displayName.ifBlank { dto.username },
                        username = handle,
                        blockedAt = parseIsoEpochMs(dto.blockedAt)
                    )
                }
                messageDao.replaceBlockedUsers(mapped)
            }
        }
        messageDao.getBlockedUserDetails()
    }

    suspend fun getBlockableCandidates(context: Context): List<BlockableContactCandidate> = withContext(Dispatchers.IO) {
        if (isUiTestSession(context)) return@withContext emptyList()
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val messageDao = MessageDao(db)
        val myAccountId = SessionManager.getInstance(context).getAccountId().orEmpty()
        val seenIds = linkedSetOf<String>()
        val candidates = mutableListOf<BlockableContactCandidate>()

        fun addCandidate(id: String, name: String, rawHandle: String) {
            val cleanId = id.trim()
            val handle = rawHandle.trim().let {
                if (it.isBlank()) "" else if (it.startsWith("@")) it else "@$it"
            }
            val key = cleanId.ifBlank { handle }.lowercase()
            if (key.isBlank() || cleanId.equals(myAccountId, ignoreCase = true) || cleanId == "self") return
            if (cleanId.startsWith("group_") || cleanId.startsWith("DECOY-")) return
            if (messageDao.isUserBlocked(cleanId, handle)) return
            if (seenIds.add(key)) {
                candidates.add(
                    BlockableContactCandidate(
                        accountId = cleanId.ifBlank { handle.removePrefix("@") },
                        displayName = name.ifBlank { handle.removePrefix("@") }.ifBlank { cleanId },
                        username = handle.ifBlank { "@$cleanId" }
                    )
                )
            }
        }

        ConversationDao(db).getAllConversations().forEach { conv ->
            if (!conv.conversationId.startsWith("group_") && !conv.peerAccountId.startsWith("group_")) {
                addCandidate(conv.peerAccountId, conv.peerDisplayName, conv.peerUsername)
            }
        }

        ContactDao(db).getAllContacts().forEach { contact ->
            val parts = String(contact.encryptedPayload, Charsets.UTF_8).split("|")
            val name = parts.getOrNull(0).orEmpty()
            val username = parts.getOrNull(1).orEmpty()
            addCandidate(contact.recipientAccountId.orEmpty(), name, username)
        }

        val groupMemberDao = GroupMemberDao(db)
        GroupDao(db).getAllActiveGroups().forEach { grp ->
            groupMemberDao.getMembersForGroup(grp.groupId).forEach { member ->
                addCandidate(member.accountId, member.displayName, member.username)
            }
        }

        candidates.sortedBy { it.displayName.lowercase() }
    }

    suspend fun updatePeerMuteState(
        context: Context,
        conversationId: String,
        mute: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        if (conversationId.isBlank()) return@withContext false
        if (mute) {
            ChatNotificationSettingsManager.setMutedForHours(context, conversationId, 0)
        } else {
            ChatNotificationSettingsManager.unmuteChat(context, conversationId)
        }
        if (!isUiTestSession(context)) {
            try {
                val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                ConversationDao(db).setMuted(conversationId, mute)
            } catch (_: Exception) {}
        }
        mute
    }

    private fun buildUiTestPeerUserProfile(
        context: Context,
        peerId: String,
        fallbackName: String,
        fallbackUsername: String
    ): PeerUserProfileData {
        val cleanPeerId = peerId.trim()
        val rawFallbackHandle = fallbackUsername.trim()
        val normalizedHandle = when {
            rawFallbackHandle.isBlank() -> ""
            rawFallbackHandle.startsWith("@") -> rawFallbackHandle
            else -> "@$rawFallbackHandle"
        }
        val handleKey = normalizedHandle.removePrefix("@")

        val matchedChat = DemoTestChatData.demoChats.firstOrNull { c ->
            !c.isGroup && (
                c.id.equals(cleanPeerId, ignoreCase = true) ||
                    (handleKey.isNotBlank() && c.username.removePrefix("@").equals(handleKey, ignoreCase = true))
                )
        }
        val groupChats = DemoTestChatData.demoChats.filter { it.isGroup }
        val matchedMember = groupChats.flatMap { it.groupMembers }.firstOrNull { m ->
            m.id != "self" && (
                m.id.equals(cleanPeerId, ignoreCase = true) ||
                    (handleKey.isNotBlank() && m.username.removePrefix("@").equals(handleKey, ignoreCase = true))
                )
        }

        val resolvedId = matchedChat?.id ?: matchedMember?.id ?: cleanPeerId
        val resolvedName = matchedChat?.name?.takeIf { it.isNotBlank() }
            ?: matchedMember?.name?.takeIf { it.isNotBlank() }
            ?: fallbackName.trim().takeIf { it.isNotBlank() }
            ?: resolvedId
        val resolvedUsername = matchedChat?.username?.takeIf { it.isNotBlank() }
            ?: matchedMember?.username?.takeIf { it.isNotBlank() }
            ?: normalizedHandle.takeIf { it.isNotBlank() }
            ?: "@${resolvedName.lowercase().replace(" ", "")}"
        val convId = matchedChat?.id.orEmpty()
        val isMuted = runCatching {
            val key = convId.ifBlank { resolvedId }
            ChatNotificationSettingsManager.isChatMutedNow(context, key) || (matchedChat?.isMuted == true)
        }.getOrDefault(matchedChat?.isMuted == true)

        val mediaMessages = if (convId.isNotBlank()) {
            DemoTestChatData.getInitialMessages(convId).filter { msg ->
                (msg.text.startsWith("[MEDIA:") || msg.messageType == "MEDIA") &&
                    !SovereignChunkCrypto.isViewOnceDescriptor(msg.text)
            }
        } else {
            emptyList()
        }

        val resolvedHandleKey = resolvedUsername.removePrefix("@")
        val sharedGroups = groupChats.mapNotNull { grp ->
            val inGroup = grp.groupMembers.any { m ->
                m.id.equals(resolvedId, ignoreCase = true) ||
                    (cleanPeerId.isNotBlank() && m.id.equals(cleanPeerId, ignoreCase = true)) ||
                    (resolvedHandleKey.isNotBlank() &&
                        m.username.removePrefix("@").equals(resolvedHandleKey, ignoreCase = true))
            }
            if (!inGroup) {
                null
            } else {
                val names = grp.groupMembers.map { it.name.ifBlank { it.username } }.filter { it.isNotBlank() }
                val summary = names.take(3).joinToString(", ") + if (names.size > 3) " & ${names.size - 3} more" else ""
                PeerSharedGroupInfo(
                    groupId = grp.id,
                    groupName = grp.name,
                    memberSummary = summary.ifBlank { "${grp.groupMembers.size} participants" },
                    avatarUri = grp.avatarUrl
                )
            }
        }

        return PeerUserProfileData(
            peerId = resolvedId,
            displayName = resolvedName,
            username = resolvedUsername,
            avatarLocalPath = matchedChat?.avatarUrl,
            isBlocked = matchedChat?.isBlocked == true,
            isVerified = matchedChat?.isVerified ?: true,
            safetyNumber = matchedChat?.safetyNumber?.ifBlank { null } ?: calculateSafetyNumber(context, resolvedId),
            isMuted = isMuted,
            disappearingSeconds = matchedChat?.disappearingSeconds ?: 0L,
            mediaMessages = mediaMessages,
            sharedGroups = sharedGroups,
            accountStatus = "ACTIVE",
            backendSynced = false,
            conversationId = convId
        )
    }

    suspend fun loadPeerUserProfile(
        context: Context,
        peerId: String,
        fallbackName: String = "",
        fallbackUsername: String = ""
    ): PeerUserProfileData = withContext(Dispatchers.IO) {
        if (isUiTestSession(context)) {
            return@withContext buildUiTestPeerUserProfile(
                context = context,
                peerId = peerId,
                fallbackName = fallbackName,
                fallbackUsername = fallbackUsername
            )
        }

        val cleanPeerId = peerId.trim()
        val normalizedFallbackHandle = fallbackUsername.trim().let {
            if (it.isBlank()) "" else if (it.startsWith("@")) it else "@$it"
        }

        var conv: ConversationRecord? = null
        var contactRecord: ContactRecord? = null
        var contactParts: List<String>? = null
        var resolvedId = cleanPeerId
        var resolvedName = fallbackName.trim().ifBlank { resolvedId }
        var resolvedUsername = normalizedFallbackHandle
        var resolvedBlocked = false
        var resolvedStatus = "ACTIVE"
        var backendSynced = false
        var dbHandle: net.zetetic.database.sqlcipher.SQLiteDatabase? = null
        var panicLocked = false

        try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            dbHandle = db
            val conversationDao = ConversationDao(db)
            val messageDao = MessageDao(db)
            val contactDao = ContactDao(db)

            conv = conversationDao.getConversation(cleanPeerId)
                ?: conversationDao.getAllConversations().firstOrNull {
                    !it.conversationId.startsWith("group_") &&
                        (it.peerAccountId.equals(cleanPeerId, ignoreCase = true) ||
                            (normalizedFallbackHandle.isNotBlank() &&
                                it.peerUsername.equals(normalizedFallbackHandle, ignoreCase = true)))
                }

            contactRecord = contactDao.getAllContacts().firstOrNull { c ->
                val parts = String(c.encryptedPayload, Charsets.UTF_8).split("|")
                val cUser = parts.getOrNull(1)?.trim().orEmpty()
                c.recipientAccountId.equals(cleanPeerId, ignoreCase = true) ||
                    (normalizedFallbackHandle.isNotBlank() &&
                        cUser.removePrefix("@").equals(normalizedFallbackHandle.removePrefix("@"), ignoreCase = true))
            }
            contactParts = contactRecord?.let { String(it.encryptedPayload, Charsets.UTF_8).split("|") }

            resolvedId = conv?.peerAccountId
                ?: contactRecord?.recipientAccountId?.takeIf { it.isNotBlank() }
                ?: cleanPeerId
            resolvedName = conv?.peerDisplayName?.takeIf { it.isNotBlank() }
                ?: fallbackName.trim().takeIf { it.isNotBlank() }
                ?: contactParts?.getOrNull(0)?.takeIf { it.isNotBlank() }
                ?: resolvedId
            resolvedUsername = conv?.peerUsername?.takeIf { it.isNotBlank() }
                ?: normalizedFallbackHandle.takeIf { it.isNotBlank() }
                ?: contactParts?.getOrNull(1)?.let { if (it.startsWith("@")) it else "@$it" }
                ?: ""
            resolvedBlocked = isBlockedPeerOrUsername(db, resolvedId) ||
                (resolvedUsername.isNotBlank() && messageDao.isUserBlocked(resolvedId, resolvedUsername))
            panicLocked = AccountDao(db).getAccount()?.isPanicLocked == true
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Fall back safely to provided display name/handle & network sync if SQLCipher is locked/unavailable
        }

        if (NetworkModule.isOnline(context)) {
            val lookupIdentifier = when {
                resolvedId.matches(Regex("[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}", RegexOption.IGNORE_CASE)) -> resolvedId
                resolvedUsername.isNotBlank() -> resolvedUsername.removePrefix("@")
                else -> resolvedId
            }
            if (lookupIdentifier.isNotBlank()) {
                val res = NetworkModule.execute(context) { api ->
                    api.getPeerProfile(targetIdentifier = lookupIdentifier)
                }
                if (res is NetworkResult.Success) {
                    val dto = res.data
                    resolvedId = dto.accountId
                    resolvedName = dto.displayName.ifBlank { dto.username }
                    resolvedUsername = if (dto.username.startsWith("@")) dto.username else "@${dto.username}"
                    resolvedStatus = dto.status
                    backendSynced = true
                    if (dbHandle != null) {
                        if (dto.isBlocked && !resolvedBlocked) {
                            runCatching {
                                MessageDao(dbHandle).blockUser(
                                    accountId = dto.accountId,
                                    displayName = resolvedName,
                                    username = resolvedUsername
                                )
                            }
                            resolvedBlocked = true
                        }
                        if (conv == null) {
                            conv = runCatching { ConversationDao(dbHandle).getConversation(resolvedId) }.getOrNull()
                        }
                    } else if (dto.isBlocked) {
                        resolvedBlocked = true
                    }
                }
            }
        }

        val hideAvatars = resolvedBlocked ||
            app.platform.client.core.security.suicide.DuressSecurityManager.isDuressModeActive(context) ||
            panicLocked

        val convId = conv?.conversationId.orEmpty()
        val mediaMessages = if (dbHandle != null && convId.isNotBlank() && !resolvedBlocked) {
            runCatching { getMediaMessages(context, convId) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        val sharedGroups = if (dbHandle != null) {
            runCatching {
                val groupMemberDao = GroupMemberDao(dbHandle)
                GroupDao(dbHandle).getAllActiveGroups().mapNotNull { grp ->
                    val members = groupMemberDao.getMembersForGroup(grp.groupId)
                    val peerInGroup = members.any { m ->
                        m.accountId.equals(resolvedId, ignoreCase = true) ||
                            (cleanPeerId.isNotBlank() && m.accountId.equals(cleanPeerId, ignoreCase = true)) ||
                            (resolvedUsername.isNotBlank() &&
                                m.username.removePrefix("@").equals(resolvedUsername.removePrefix("@"), ignoreCase = true))
                    }
                    if (!peerInGroup) {
                        null
                    } else {
                        val names = members.map { it.displayName.ifBlank { it.username } }.filter { it.isNotBlank() }
                        val summary = if (names.isEmpty()) {
                            "${members.size} participants"
                        } else {
                            names.take(3).joinToString(", ") + if (names.size > 3) " & ${names.size - 3} more" else ""
                        }
                        PeerSharedGroupInfo(
                            groupId = grp.groupId,
                            groupName = grp.groupName,
                            memberSummary = summary,
                            avatarUri = grp.groupAvatarUri
                        )
                    }
                }
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        val isMuted = if (convId.isNotBlank()) {
            runCatching {
                ChatNotificationSettingsManager.isChatMutedNow(context, convId) || (conv?.isMuted == true)
            }.getOrDefault(conv?.isMuted == true)
        } else {
            false
        }

        PeerUserProfileData(
            peerId = resolvedId,
            displayName = resolvedName,
            username = resolvedUsername.ifBlank { "@${resolvedName.lowercase().replace(" ", "")}" },
            avatarLocalPath = if (hideAvatars) null else conv?.peerAvatarLocalPath,
            isBlocked = resolvedBlocked,
            isVerified = conv?.isVerified ?: contactRecord?.isVerified ?: true,
            safetyNumber = conv?.safetyNumber?.ifBlank { contactRecord?.safetyNumber.orEmpty() }.orEmpty(),
            isMuted = isMuted,
            disappearingSeconds = conv?.disappearingSeconds ?: 0L,
            mediaMessages = mediaMessages,
            sharedGroups = sharedGroups,
            accountStatus = resolvedStatus,
            backendSynced = backendSynced,
            conversationId = convId,
            isConfidential = conv?.isConfidential == true
        )
    }

    /**
     * Updates disappearing messages duration in SQLCipher and appends a SYSTEM event notice bubble.
     */
    suspend fun updateDisappearingTimer(
        context: Context,
        conversationId: String,
        seconds: Long
    ): ChatMessage = withContext(Dispatchers.IO) {
        val durationLabel = when (seconds) {
            86400L -> "24 hours"
            604800L -> "7 days"
            7776000L -> "90 days"
            else -> "off"
        }
        val noticeText = if (seconds > 0L) {
            "You updated the disappearing messages timer. New messages will disappear from this chat $durationLabel after they are sent."
        } else {
            "You turned off disappearing messages. New messages will not disappear from this chat."
        }

        val now = System.currentTimeMillis()
        val sysMsgId = "sys_timer_${UUID.randomUUID().toString().take(8)}"
        if (!isUiTestSession(context)) {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val conversationDao = ConversationDao(db)
            val messageDao = MessageDao(db)

            conversationDao.updateDisappearingTimer(conversationId, seconds)
            val sysRecord = MessageRecord(
                messageId = sysMsgId,
                conversationId = conversationId,
                senderAccountId = "SYSTEM",
                recipientAccountId = conversationId,
                content = noticeText,
                timestamp = now,
                status = "DELIVERED",
                isOutgoing = true,
                sequenceNumber = 0L,
                messageType = "SYSTEM"
            )
            messageDao.insertMessage(sysRecord)
        }

        ChatMessage(
            id = sysMsgId,
            text = noticeText,
            senderName = "System",
            isFromMe = true,
            timestamp = formatTime(now),
            timestampMillis = now,
            status = "DELIVERED",
            messageType = "SYSTEM"
        )
    }

    suspend fun getDisappearingTimer(context: Context, conversationId: String): Long = withContext(Dispatchers.IO) {
        if (isUiTestSession(context)) return@withContext 0L
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        ConversationDao(db).getDisappearingTimer(conversationId)
    }

    /**
     * Toggles Per-Chat Confidentiality Lock locally in SQLCipher, transmits an encrypted
     * E2EE control packet to peers, and appends a WhatsApp-style inline notice.
     */
    suspend fun updateConfidentialMode(
        context: Context,
        conversationId: String,
        enabled: Boolean
    ): ChatMessage = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val sysMsgId = "sys_conf_${UUID.randomUUID().toString().take(8)}"
        val noticeText = ConfidentialChatPolicy.formatSystemNotice(isEnabled = enabled, isFromSelf = true)

        if (!isUiTestSession(context)) {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val conversationDao = ConversationDao(db)
            val messageDao = MessageDao(db)
            val sessionManager = SessionManager.getInstance(context)
            val currentAccountId = sessionManager.getAccountId() ?: "local_user"
            val localAccount = AccountDao(db).getAccount()
            val myRawUsername = sessionManager.getUsername()?.takeIf { it.isNotBlank() }
                ?: localAccount?.username?.takeIf { it.isNotBlank() }
                ?: currentAccountId
            val myDisplayName = sessionManager.getDisplayName()?.takeIf { it.isNotBlank() }
                ?: localAccount?.displayName?.takeIf { it.isNotBlank() }
                ?: myRawUsername.removePrefix("@")
            val myHandle = GroupSenderEnvelope.normalizeHandle(myRawUsername, myDisplayName, currentAccountId)

            val rawIsGroup = conversationId.startsWith("group_")
            val (effectiveConvId, effectivePeerId) = if (!rawIsGroup && conversationId.startsWith("peer_", ignoreCase = true)) {
                healLegacyPeerConversation(context, conversationId, conversationId)
            } else {
                conversationId to conversationId
            }
            val isGroup = effectiveConvId.startsWith("group_")
            if (!isGroup && conversationDao.getConversation(effectiveConvId) == null) {
                getOrCreateConversation(
                    context = context,
                    conversationId = effectiveConvId,
                    peerAccountId = effectivePeerId,
                    peerUsername = if (effectivePeerId.startsWith("@")) effectivePeerId else "@$effectivePeerId",
                    peerDisplayName = effectivePeerId.removePrefix("@")
                )
            }

            if (isGroup) {
                val policyDao = GroupPolicyDao(db)
                val existingPolicies = policyDao.getPolicies(effectiveConvId)
                val groupRoster = GroupMemberDao(db).getMembersForGroup(effectiveConvId)
                if (groupRoster.isNotEmpty()) {
                    val rolesByAccount = groupRoster.associate { it.accountId to it.role }
                    val canManage = ConfidentialChatPolicy.canSenderManageGroupPolicy(rolesByAccount, currentAccountId) ||
                        ConfidentialChatPolicy.canSenderManageGroupPolicy(rolesByAccount, "self")
                    if (!canManage) {
                        throw SecurityException("Only group owners or admins can update Confidential Chat policy.")
                    }
                }
                conversationDao.setConfidential(effectiveConvId, enabled)
                policyDao.savePolicies(existingPolicies.copy(isConfidential = enabled, updatedAt = now))
            } else {
                conversationDao.setConfidential(effectiveConvId, enabled)
            }

            try {
                val controlWire = ConfidentialChatPolicy.encodePolicyControl(enabled = enabled, updatedAt = now)
                encryptAndTransmitE2eeFrame(
                    context = context,
                    db = db,
                    effectiveConvId = effectiveConvId,
                    effectivePeerId = effectivePeerId,
                    currentAccountId = currentAccountId,
                    myHandle = myHandle,
                    myDisplayName = myDisplayName,
                    wirePlaintext = controlWire
                )
            } catch (_: Exception) {
                // Local SQLCipher policy lock and outbound message tagging stay enforced even if offline
            }

            val sysRecord = MessageRecord(
                messageId = sysMsgId,
                conversationId = effectiveConvId,
                senderAccountId = "SYSTEM",
                recipientAccountId = effectiveConvId,
                content = noticeText,
                timestamp = now,
                status = "DELIVERED",
                isOutgoing = true,
                sequenceNumber = 0L,
                messageType = "SYSTEM",
                isConfidential = false
            )
            messageDao.insertMessage(sysRecord)
            conversationDao.updateLastMessage(effectiveConvId, noticeText, now, incrementUnread = false)
            runCatching {
                ScheduledMessageRepository.getInstance().onConfidentialPolicyUpdated(
                    context = context,
                    db = db,
                    conversationId = effectiveConvId,
                    isConfidential = enabled
                )
            }
        }

        ChatMessage(
            id = sysMsgId,
            text = noticeText,
            senderName = "System",
            isFromMe = true,
            timestamp = formatTime(now),
            timestampMillis = now,
            status = "DELIVERED",
            messageType = "SYSTEM"
        )
    }

    suspend fun getConfidentialMode(context: Context, conversationId: String): Boolean = withContext(Dispatchers.IO) {
        if (isUiTestSession(context)) return@withContext false
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val convLocked = ConversationDao(db).isConfidential(conversationId)
        if (convLocked) return@withContext true
        if (conversationId.startsWith("group_")) {
            return@withContext GroupPolicyDao(db).getPolicies(conversationId).isConfidential
        }
        false
    }

    suspend fun purgeExpiredMessages(context: Context): Int = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        purgeExpiredMessagesWithAliases(context, MessageDao(db), MessageReminderDao(db))
    }

    suspend fun clearConversationMessages(
        context: Context,
        conversationId: String,
        deleteConversation: Boolean = false,
        preserveFailedSchedules: Boolean = false
    ) = withContext(Dispatchers.IO) {
        if (isUiTestSession(context)) return@withContext
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val messageDao = MessageDao(db)
        val mediaContents = messageDao.getMediaContentsByConversation(conversationId)
        if (mediaContents.isNotEmpty()) {
            SenderFileAliasStore.removeAliasesFromDescriptors(context, mediaContents)
        }
        var canceledReminders = false
        runCatching {
            MessageReminderDao(db).getRemindersForConversation(conversationId).forEach {
                ReminderAlarmScheduler.cancelReminder(context, it.reminderId)
                canceledReminders = true
            }
        }
        messageDao.deleteMessagesByConversation(conversationId)
        if (deleteConversation && !preserveFailedSchedules) {
            runCatching {
                ScheduledMessageRepository.getInstance().onConversationDeleted(context, db, conversationId)
            }
        }
        if (canceledReminders) {
            ReminderRepository.notifyRemindersChanged()
        }
        if (deleteConversation) {
            ConversationDao(db).deleteConversation(conversationId)
        } else {
            ConversationDao(db).updateLastMessage(
                conversationId = conversationId,
                lastMessage = "",
                timestamp = System.currentTimeMillis(),
                incrementUnread = false
            )
        }
    }

    private fun purgeExpiredMessagesWithAliases(
        context: Context,
        messageDao: MessageDao,
        reminderDao: MessageReminderDao? = null
    ): Int {
        val now = System.currentTimeMillis()
        val expiredMedia = messageDao.getExpiredMediaContents(now)
        if (expiredMedia.isNotEmpty()) {
            SenderFileAliasStore.removeAliasesFromDescriptors(context, expiredMedia)
        }
        var expiredReminderCount = 0
        if (reminderDao != null) {
            runCatching {
                val ids = reminderDao.getExpiredOrOrphanedReminderIds(now)
                expiredReminderCount = ids.size
                ids.forEach { id ->
                    ReminderAlarmScheduler.cancelReminder(context, id)
                }
            }
        }
        val purged = messageDao.purgeExpiredMessages(now)
        if (expiredReminderCount > 0 || purged > 0) {
            ReminderRepository.notifyRemindersChanged(now)
        }
        return purged
    }

    suspend fun getMediaMessages(context: Context, conversationId: String): List<ChatMessage> = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val messageDao = MessageDao(db)
        val blockedIds = messageDao.getBlockedIdentifiersSet()
        val records = messageDao.getMediaMessagesForConversation(conversationId)
            .filterNot { SovereignChunkCrypto.isViewOnceDescriptor(it.content) }
            .filterNot {
                messageDao.isSenderInBlockedSet(
                    blockedIdentifiers = blockedIds,
                    senderAccountId = it.senderAccountId,
                    senderUsername = it.senderUsername,
                    isOutgoing = it.isOutgoing
                )
            }
        records.map { record ->
            ChatMessage(
                id = record.messageId,
                text = record.content,
                senderName = if (record.isOutgoing) "Me" else (record.senderUsername ?: record.senderDisplayName ?: record.senderAccountId),
                isFromMe = record.isOutgoing,
                timestamp = formatTime(record.timestamp),
                timestampMillis = record.timestamp,
                status = record.status,
                isDelivered = record.status in listOf("DELIVERED", "READ"),
                isRead = record.status == "READ",
                isEncrypted = true,
                isStarred = record.isStarred,
                isPinned = record.isPinned,
                replyToId = record.replyToId,
                senderDisplayName = record.senderDisplayName,
                messageType = record.messageType,
                expiresAt = record.expiresAt,
                senderAccountId = record.senderAccountId,
                senderUsername = record.senderUsername.orEmpty(),
                isConfidential = record.isConfidential
            )
        }
    }

    /**
     * Loads decrypted archive messages for Media/Links/Docs/Audio or Global Search from SQLCipher,
     * excluding blocked contacts/senders, burned View-Once descriptors, and expired messages.
     */
    suspend fun loadSearchArchive(
        context: Context,
        conversationId: String? = null
    ): List<SearchableArchiveEntry> = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val messageDao = MessageDao(db)
        purgeExpiredMessagesWithAliases(context, messageDao, MessageReminderDao(db))
        val blockedIds = messageDao.getBlockedIdentifiersSet()
        val groupMemberDao = GroupMemberDao(db)
        val groupMembersCache = mutableMapOf<String, Map<String, GroupMemberRecord>>()

        messageDao.getSearchableMessages(conversationId = conversationId)
            .asSequence()
            .filterNot { row ->
                val content = row.message.content
                SovereignChunkCrypto.isViewOnceDescriptor(content) ||
                    SovereignChunkCrypto.isBurnedViewOnceText(content)
            }
            .filterNot { row ->
                val rec = row.message
                val isGroup = rec.conversationId.startsWith("group_")
                val senderBlocked = messageDao.isSenderInBlockedSet(
                    blockedIdentifiers = blockedIds,
                    senderAccountId = rec.senderAccountId,
                    senderUsername = rec.senderUsername,
                    isOutgoing = rec.isOutgoing
                )
                val peerChatBlocked = conversationId.isNullOrBlank() && !isGroup &&
                    messageDao.isSenderInBlockedSet(
                        blockedIdentifiers = blockedIds,
                        senderAccountId = row.peerAccountId,
                        senderUsername = row.peerUsername,
                        isOutgoing = false
                    )
                senderBlocked || peerChatBlocked
            }
            .map { row ->
                val rec = row.message
                val isGroup = rec.conversationId.startsWith("group_")
                val membersByAccountUpper = if (isGroup && !rec.isOutgoing) {
                    groupMembersCache.getOrPut(rec.conversationId) {
                        groupMemberDao.getMembersForGroup(rec.conversationId)
                            .associateBy { it.accountId.uppercase() }
                    }
                } else {
                    emptyMap()
                }
                val memberMeta = membersByAccountUpper[rec.senderAccountId.uppercase()]
                val resolvedUsername = rec.senderUsername?.takeIf { it.isNotBlank() }
                    ?: memberMeta?.username?.takeIf { it.isNotBlank() }
                    ?: ""
                val resolvedDisplayName = rec.senderDisplayName?.takeIf { it.isNotBlank() }
                    ?: memberMeta?.displayName?.takeIf { it.isNotBlank() }
                val resolvedSender = when {
                    rec.isOutgoing -> "Me"
                    resolvedUsername.isNotBlank() -> resolvedUsername
                    !resolvedDisplayName.isNullOrBlank() -> resolvedDisplayName
                    else -> rec.senderAccountId
                }

                val chatMsg = ChatMessage(
                    id = rec.messageId,
                    text = rec.content,
                    senderName = resolvedSender,
                    isFromMe = rec.isOutgoing,
                    timestamp = formatTime(rec.timestamp),
                    timestampMillis = rec.timestamp,
                    status = rec.status,
                    isDelivered = rec.status in listOf("DELIVERED", "READ"),
                    isRead = rec.status == "READ",
                    isEncrypted = true,
                    isStarred = rec.isStarred,
                    isPinned = rec.isPinned,
                    replyToId = rec.replyToId,
                    senderDisplayName = resolvedDisplayName,
                    messageType = rec.messageType,
                    expiresAt = rec.expiresAt,
                    senderAccountId = rec.senderAccountId,
                    senderUsername = resolvedUsername,
                    isConfidential = rec.isConfidential,
                    mentionsMe = rec.mentionsMe
                )

                val resolvedChatName = row.peerDisplayName.ifBlank {
                    row.peerUsername.removePrefix("@").ifBlank { rec.conversationId }
                }

                SearchableArchiveEntry(
                    message = chatMsg,
                    conversationId = rec.conversationId,
                    chatName = resolvedChatName,
                    chatUsername = row.peerUsername,
                    isGroup = isGroup
                )
            }
            .toList()
    }

    private fun getFileService(context: Context): FileApiService {
        return NetworkModule.getFileApiService(context)
    }

    private fun resolveUploadConcurrency(context: Context): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null && pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) {
                return 1
            }
        }
        return 2
    }

    /**
     * Zero Server-Knowledge Streaming N-Chunk Encrypted Media Upload (:8083) + 4KB Chat Pointer (:8082).
     *
     * Strips plaintext mimeType, fileName, and realByteSize completely out of :8082 and :8083.
     * Encrypts each 512 KB chunk with HKDF per-chunk subkey, 12B STREAM Nonce, 25B AAD,
     * Padmé tail chaff chunks, Merkle root verification, and Anti-Invisible-Salamanders commitTag.
     */
    suspend fun sendMediaAttachment(
        context: Context,
        conversationId: String,
        peerAccountId: String,
        rawMediaBytes: ByteArray,
        mimeType: String,
        fileName: String = "attachment",
        durationMs: Long = 0L,
        waveformB64Url: String = "",
        viewOnce: Boolean = false,
        strictFlattenPdf: Boolean = false
    ): Result<ChatMessage> {
        if (ChatFileHelper.isAudioMime(mimeType)) {
            val cleanAudio = if (durationMs > 0L && waveformB64Url.isNotBlank()) {
                ChatFileHelper.SanitizedAudioResult(rawMediaBytes, mimeType, durationMs, waveformB64Url)
            } else {
                ChatFileHelper.sanitizeAudioAndExtractMetadata(rawMediaBytes, mimeType)
            }
            return try {
                sendMediaStreamAttachment(
                    context = context,
                    conversationId = conversationId,
                    peerAccountId = peerAccountId,
                    inputStream = ByteArrayInputStream(cleanAudio.cleanBytes),
                    totalPlainBytes = cleanAudio.cleanBytes.size.toLong(),
                    mimeType = cleanAudio.outputMimeType,
                    fileName = fileName,
                    durationMs = if (viewOnce) 0L else cleanAudio.durationMs,
                    waveformB64Url = if (viewOnce) "" else cleanAudio.waveformB64Url,
                    viewOnce = viewOnce,
                    strictFlattenPdf = strictFlattenPdf
                )
            } finally {
                if (cleanAudio.cleanBytes !== rawMediaBytes) {
                    SecureZeroizer.wipe(cleanAudio.cleanBytes)
                }
            }
        }

        if (ChatFileHelper.isRasterImageMime(mimeType)) {
            val sanitized = ChatFileHelper.sanitizeImageAndBuildPreview(rawMediaBytes, mimeType)
            return try {
                sendMediaStreamAttachment(
                    context = context,
                    conversationId = conversationId,
                    peerAccountId = peerAccountId,
                    inputStream = ByteArrayInputStream(sanitized.cleanBytes),
                    totalPlainBytes = sanitized.cleanBytes.size.toLong(),
                    mimeType = sanitized.outputMimeType,
                    fileName = fileName,
                    blurredThumbB64Url = if (viewOnce) "" else sanitized.blurredThumbB64Url,
                    viewOnce = viewOnce,
                    strictFlattenPdf = strictFlattenPdf
                )
            } finally {
                if (sanitized.cleanBytes !== rawMediaBytes) {
                    SecureZeroizer.wipe(sanitized.cleanBytes)
                }
            }
        }

        val cleanBytes = SovereignFileSanitizer.sanitizeContainerBytes(rawMediaBytes, mimeType, fileName)
        return try {
            sendMediaStreamAttachment(
                context = context,
                conversationId = conversationId,
                peerAccountId = peerAccountId,
                inputStream = ByteArrayInputStream(cleanBytes),
                totalPlainBytes = cleanBytes.size.toLong(),
                mimeType = mimeType,
                fileName = fileName,
                viewOnce = viewOnce,
                strictFlattenPdf = strictFlattenPdf
            )
        } finally {
            if (cleanBytes !== rawMediaBytes) {
                SecureZeroizer.wipe(cleanBytes)
            }
        }
    }

    class UploadResumeCheckpoint {
        var secrets: SovereignChunkCrypto.FileSessionSecrets? = null
        var anonymousFileName: String = ""
        var realChunks: Int = 0
        var paddedChunks: Int = 0
        var uploadSessionToken: String? = null
        var leafHashes: Array<ByteArray?> = emptyArray()
        val uploadedIndices: MutableSet<Int> = Collections.synchronizedSet(mutableSetOf())

        fun resetForFreshSession() {
            secrets?.wipeSensitive()
            secrets = null
            anonymousFileName = ""
            realChunks = 0
            paddedChunks = 0
            uploadSessionToken = null
            leafHashes = emptyArray()
            uploadedIndices.clear()
        }

        fun wipeSecrets() {
            resetForFreshSession()
        }
    }

    /**
     * Resumable file/media upload with chunk-level progress, exponential auto-retry countdowns,
     * server `/status` gap recovery on resume, and zero-jargon typed failure mapping.
     */
    suspend fun sendMediaFileResumable(
        context: Context,
        conversationId: String,
        peerAccountId: String,
        transferKey: String,
        stagedFile: File,
        totalPlainBytes: Long,
        mimeType: String,
        fileName: String = "attachment",
        blurredThumbB64Url: String = "",
        durationMs: Long = 0L,
        waveformB64Url: String = "",
        viewOnce: Boolean = false,
        strictFlattenPdf: Boolean = false,
        forceConfidential: Boolean = false,
        checkpoint: UploadResumeCheckpoint = UploadResumeCheckpoint(),
        onProgress: ((MediaTransferProgress) -> Unit)? = null
    ): Result<ChatMessage> = withContext(Dispatchers.IO) {
        if (totalPlainBytes <= 0L || !stagedFile.exists() || stagedFile.length() <= 0L) {
            return@withContext Result.failure(
                FileTransferException(FileTransferFailureReason.EMPTY_OR_UNREADABLE, "Cannot send empty media file.")
            )
        }
        if (totalPlainBytes > SovereignChunkCrypto.MAX_FILE_BYTES) {
            return@withContext Result.failure(
                FileTransferException(FileTransferFailureReason.FILE_TOO_LARGE, "File exceeds maximum sovereign limit of 100 MB.")
            )
        }

        val realChunks = ((totalPlainBytes + SovereignChunkCrypto.CHUNK_PLAINTEXT_BYTES - 1) /
            SovereignChunkCrypto.CHUNK_PLAINTEXT_BYTES).toInt().coerceAtLeast(1)
        val paddedChunks = SovereignChunkCrypto.computeCoarseBucketChunks(realChunks)
        val online = NetworkModule.isOnline(context)

        try {
            // 1. Validate existing checkpoint against :8083 /status if resuming an initialized upload
            val existingSecrets = checkpoint.secrets
            val existingToken = checkpoint.uploadSessionToken
            if (online && existingSecrets != null && existingToken != null &&
                checkpoint.realChunks == realChunks && checkpoint.paddedChunks == paddedChunks
            ) {
                val blobIdStr = existingSecrets.blobId.toString()
                val statusPop = SovereignChunkCrypto.buildDownloadPopHeader(
                    downloadToken = existingSecrets.storageCapSecretToken,
                    blobId = blobIdStr,
                    method = "GET",
                    requestPath = "/api/v1/files/$blobIdStr/status"
                )
                when (val statusResult = SphinxFileTunnelClient.getBlobStatusChecked(
                    context = context,
                    blobId = blobIdStr,
                    downloadToken = existingSecrets.storageCapSecretToken,
                    downloadPop = statusPop
                )) {
                    is BlobStatusLookupResult.Alive -> {
                        checkpoint.uploadedIndices.clear()
                        checkpoint.uploadedIndices.addAll(statusResult.status.receivedChunks)
                    }
                    is BlobStatusLookupResult.ExpiredOrMissing -> {
                        checkpoint.resetForFreshSession()
                    }
                    is BlobStatusLookupResult.RateLimited -> {
                        throw FileTransferException(
                            reason = FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED,
                            message = "Status check rate-limited; retry in ${statusResult.retryAfterSeconds}s",
                            httpStatus = 429,
                            retryAfterSeconds = statusResult.retryAfterSeconds
                        )
                    }
                    is BlobStatusLookupResult.TransientUnavailable -> {
                        // Keep existing local upload checkpoint & session token cleanly on transient/debounced status check
                    }
                }
            }

            if (checkpoint.secrets == null) {
                val freshSecrets = SovereignChunkCrypto.createSessionSecrets()
                checkpoint.secrets = freshSecrets
                checkpoint.realChunks = realChunks
                checkpoint.paddedChunks = paddedChunks
                checkpoint.leafHashes = arrayOfNulls(paddedChunks)
                checkpoint.uploadedIndices.clear()
                checkpoint.uploadSessionToken = null
                checkpoint.anonymousFileName = SovereignFileSanitizer.buildAnonymousFileName(
                    blobId = freshSecrets.blobId.toString(),
                    mimeType = mimeType,
                    timestampMs = System.currentTimeMillis(),
                    originalFileName = fileName
                )
            }

            val secrets = checkpoint.secrets!!
            val blobIdStr = secrets.blobId.toString()
            val anonymousFileName = checkpoint.anonymousFileName
            val leafHashes = checkpoint.leafHashes

            val initialCompleted = checkpoint.uploadedIndices.size.coerceIn(0, paddedChunks)
            val initialBytes = if (paddedChunks > 0) {
                ((initialCompleted.toDouble() / paddedChunks.toDouble()) * totalPlainBytes).toLong()
            } else {
                0L
            }
            onProgress?.invoke(
                MediaTransferProgress(
                    transferKey = transferKey,
                    direction = TransferDirection.UPLOAD,
                    status = TransferStatus.ACTIVE,
                    bytesTransferred = initialBytes,
                    totalBytes = totalPlainBytes,
                    fileName = fileName,
                    canResume = true
                )
            )

            // 2. Initialize /init on :8083 if not yet created in this session
            if (online && checkpoint.uploadSessionToken == null) {
                val blockedWait = FileTransferRateLimiter.maxCooldownSeconds("voucher", "init", "global_file")
                if (blockedWait > 0) {
                    throw FileTransferException(
                        reason = FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED,
                        message = "Upload cooldown active ($blockedWait s remaining)",
                        httpStatus = 429,
                        retryAfterSeconds = blockedWait
                    )
                }
                val clientWindowWait = FileTransferRateLimiter.tryAcquireInitSlot()
                if (clientWindowWait > 0) {
                    throw FileTransferException(
                        reason = FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED,
                        message = "Too many uploads started in the last minute ($clientWindowWait s wait)",
                        httpStatus = 429,
                        retryAfterSeconds = clientWindowWait
                    )
                }

                val isGroup = conversationId.startsWith("group_") || peerAccountId.startsWith("group_")
                val maxDownloads = if (isGroup) {
                    try {
                        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                        GroupMemberDao(db).getMembersForGroup(conversationId).size.coerceIn(2, 256)
                    } catch (_: Exception) { 32 }
                } else {
                    1
                }

                val activeCountdownWorkers = AtomicInteger(0)
                val initBody = SphinxFileTunnelClient.executeWithRetryCountdown(
                    onRetryCountdown = { sec ->
                        activeCountdownWorkers.incrementAndGet()
                        onProgress?.invoke(
                            MediaTransferProgress(
                                transferKey = transferKey,
                                direction = TransferDirection.UPLOAD,
                                status = TransferStatus.AUTO_RETRYING,
                                bytesTransferred = initialBytes,
                                totalBytes = totalPlainBytes,
                                retryInSeconds = sec,
                                fileName = fileName,
                                canResume = true
                            )
                        )
                    },
                    onResumedAfterRetry = {
                        activeCountdownWorkers.decrementAndGet().coerceAtLeast(0)
                    }
                ) {
                    val blindVoucher = SphinxFileTunnelClient.fetchUnlinkedBlindVoucher(context)
                    SphinxFileTunnelClient.initUpload(
                        context = context,
                        blindVoucher = blindVoucher,
                        request = InitFileUploadRequest(
                            blobId = blobIdStr,
                            paddedChunks = paddedChunks,
                            chunkSizeBytes = SovereignChunkCrypto.CHUNK_CIPHERTEXT_BYTES,
                            downloadAuthVerifierHex = secrets.downloadAuthVerifierHex,
                            merkleRootHex = null,
                            maxDownloads = maxDownloads,
                            ttlMinutes = if (isGroup) 1440 else 60
                        )
                    )
                }
                checkpoint.uploadSessionToken = initBody.uploadSessionToken
            }

            val uploadSessionToken = checkpoint.uploadSessionToken
            val concurrency = resolveUploadConcurrency(context)
            val uploadSemaphore = Semaphore(concurrency)
            val completedCounter = AtomicInteger(initialCompleted)
            val retryingWorkers = AtomicInteger(0)
            val fileLock = Any()

            fun reportProgress(status: TransferStatus = TransferStatus.ACTIVE, retrySec: Int = 0) {
                val doneChunks = completedCounter.get().coerceIn(0, paddedChunks)
                val bytesDone = if (paddedChunks > 0) {
                    ((doneChunks.toDouble() / paddedChunks.toDouble()) * totalPlainBytes).toLong().coerceIn(0L, totalPlainBytes)
                } else {
                    0L
                }
                onProgress?.invoke(
                    MediaTransferProgress(
                        transferKey = transferKey,
                        direction = TransferDirection.UPLOAD,
                        status = status,
                        bytesTransferred = bytesDone,
                        totalBytes = totalPlainBytes,
                        retryInSeconds = retrySec,
                        fileName = fileName,
                        canResume = true
                    )
                )
            }

            // 3. Encrypt & upload only missing real + chaff chunks (reading transparently from encrypted .lqm staging)
            val useEncryptedStaging = SovereignMediaCache.isEncryptedLqmFile(stagedFile)
            val stagingKey = if (useEncryptedStaging) {
                SovereignMediaCache.resolveKeyForFile(
                    context = context,
                    scopeId = transferKey,
                    isVolatile = true,
                    createIfMissing = false
                ) ?: throw FileTransferException(
                    FileTransferFailureReason.EMPTY_OR_UNREADABLE,
                    "Upload staging key unavailable; re-select file to retry."
                )
            } else {
                null
            }
            val lqmReader = if (useEncryptedStaging && stagingKey != null) {
                SovereignMediaCache.openRandomReader(stagedFile, transferKey, stagingKey)
            } else {
                null
            }
            val plainRaf = if (!useEncryptedStaging) RandomAccessFile(stagedFile, "r") else null

            try {
                coroutineScope {
                    val jobs = mutableListOf<kotlinx.coroutines.Deferred<Unit>>()

                    for (index in 0 until realChunks) {
                        val needsUpload = online && !checkpoint.uploadedIndices.contains(index)
                        val needsLeaf = leafHashes[index] == null
                        if (!needsUpload && !needsLeaf) continue

                        val job = async(Dispatchers.IO) {
                            uploadSemaphore.withPermit {
                                val localBuf = ByteArray(SovereignChunkCrypto.CHUNK_PLAINTEXT_BYTES)
                                val offset = index.toLong() * SovereignChunkCrypto.CHUNK_PLAINTEXT_BYTES.toLong()
                                val filled = if (lqmReader != null) {
                                    var totalRead = 0
                                    while (totalRead < localBuf.size) {
                                        val n = lqmReader.readAt(offset + totalRead, localBuf, totalRead, localBuf.size - totalRead)
                                        if (n <= 0) break
                                        totalRead += n
                                    }
                                    totalRead
                                } else {
                                    synchronized(fileLock) {
                                        plainRaf!!.seek(offset)
                                        var totalRead = 0
                                        while (totalRead < localBuf.size) {
                                            val n = plainRaf.read(localBuf, totalRead, localBuf.size - totalRead)
                                            if (n == -1) break
                                            totalRead += n
                                        }
                                        totalRead
                                    }
                                }
                                if (filled <= 0) {
                                    SecureZeroizer.wipe(localBuf)
                                    throw FileTransferException(
                                        FileTransferFailureReason.EMPTY_OR_UNREADABLE,
                                        "Unexpected EOF while reading staged upload slice $index"
                                    )
                                }

                                val enc = try {
                                    SovereignChunkCrypto.encryptChunk(
                                        blobId = secrets.blobId,
                                        fileMasterKey = secrets.fileMasterKey,
                                        baseNonce = secrets.baseNonce,
                                        realChunks = realChunks,
                                        chunkIndex = index,
                                        plainSlice = localBuf,
                                        sliceLength = filled
                                    )
                                } finally {
                                    SecureZeroizer.wipe(localBuf)
                                }

                                try {
                                    leafHashes[index] = enc.leafHashBytes
                                    if (needsUpload) {
                                        SphinxFileTunnelClient.executeWithRetryCountdown(
                                            onRetryCountdown = { sec ->
                                                retryingWorkers.incrementAndGet()
                                                reportProgress(TransferStatus.AUTO_RETRYING, sec)
                                            },
                                            onResumedAfterRetry = {
                                                if (retryingWorkers.decrementAndGet().coerceAtLeast(0) == 0) {
                                                    reportProgress(TransferStatus.ACTIVE, 0)
                                                }
                                            }
                                        ) {
                                            SphinxFileTunnelClient.uploadChunk(
                                                context = context,
                                                blobId = blobIdStr,
                                                chunkIndex = index,
                                                chunkSha256Hex = enc.leafHashHex,
                                                uploadSessionToken = uploadSessionToken,
                                                cipherBytes = enc.cipherBytes
                                            )
                                        }
                                        checkpoint.uploadedIndices.add(index)
                                        val nowCount = checkpoint.uploadedIndices.size
                                        completedCounter.set(nowCount)
                                        if (retryingWorkers.get() == 0) {
                                            reportProgress(TransferStatus.ACTIVE, 0)
                                        }
                                    }
                                } finally {
                                    SecureZeroizer.wipe(enc.cipherBytes)
                                }
                            }
                        }
                        jobs.add(job)
                    }

                    for (chaffIdx in realChunks until paddedChunks) {
                        val needsLeaf = leafHashes[chaffIdx] == null
                        val needsUpload = online && (!checkpoint.uploadedIndices.contains(chaffIdx) || needsLeaf)
                        if (!needsUpload && !needsLeaf) continue

                        val job = async(Dispatchers.IO) {
                            uploadSemaphore.withPermit {
                                val chaff = SovereignChunkCrypto.generateChaffChunk()
                                try {
                                    leafHashes[chaffIdx] = chaff.leafHashBytes
                                    if (needsUpload) {
                                        SphinxFileTunnelClient.executeWithRetryCountdown(
                                            onRetryCountdown = { sec ->
                                                retryingWorkers.incrementAndGet()
                                                reportProgress(TransferStatus.AUTO_RETRYING, sec)
                                            },
                                            onResumedAfterRetry = {
                                                if (retryingWorkers.decrementAndGet().coerceAtLeast(0) == 0) {
                                                    reportProgress(TransferStatus.ACTIVE, 0)
                                                }
                                            }
                                        ) {
                                            SphinxFileTunnelClient.uploadChunk(
                                                context = context,
                                                blobId = blobIdStr,
                                                chunkIndex = chaffIdx,
                                                chunkSha256Hex = chaff.leafHashHex,
                                                uploadSessionToken = uploadSessionToken,
                                                cipherBytes = chaff.cipherBytes
                                            )
                                        }
                                        checkpoint.uploadedIndices.add(chaffIdx)
                                        val nowCount = checkpoint.uploadedIndices.size
                                        completedCounter.set(nowCount)
                                        if (retryingWorkers.get() == 0) {
                                            reportProgress(TransferStatus.ACTIVE, 0)
                                        }
                                    }
                                } finally {
                                    SecureZeroizer.wipe(chaff.cipherBytes)
                                }
                            }
                        }
                        jobs.add(job)
                    }

                    jobs.awaitAll()
                }
            } finally {
                try { lqmReader?.close() } catch (_: Exception) {}
                try { plainRaf?.close() } catch (_: Exception) {}
                stagingKey?.let { SecureZeroizer.wipe(it) }
            }

            // 4. Merkle root + Commit Tag + /finalize
            val merkleLeaves = leafHashes.map {
                it ?: throw FileTransferException(
                    FileTransferFailureReason.UNKNOWN_TRANSFER_ERROR,
                    "Missing upload verification leaf hash."
                )
            }
            val merkleRootHex = SovereignChunkCrypto.computeMerkleRootHex(merkleLeaves)
            val commitTagHex = computeSignedMediaCommitTag(
                context = context,
                secrets = secrets,
                realChunks = realChunks,
                paddedChunks = paddedChunks,
                totalPlainBytes = totalPlainBytes,
                mimeType = mimeType,
                viewOnce = viewOnce,
                strictFlattenPdf = strictFlattenPdf,
                merkleRootHex = merkleRootHex
            )

            if (online) {
                SphinxFileTunnelClient.executeWithRetryCountdown(
                    onRetryCountdown = { sec ->
                        onProgress?.invoke(
                            MediaTransferProgress(
                                transferKey = transferKey,
                                direction = TransferDirection.UPLOAD,
                                status = TransferStatus.AUTO_RETRYING,
                                bytesTransferred = totalPlainBytes,
                                totalBytes = totalPlainBytes,
                                retryInSeconds = sec,
                                fileName = fileName,
                                canResume = true
                            )
                        )
                    }
                ) {
                    SphinxFileTunnelClient.finalizeUpload(
                        context = context,
                        blobId = blobIdStr,
                        uploadSessionToken = uploadSessionToken,
                        request = FinalizeFileUploadRequest(merkleRootHex = merkleRootHex)
                    )
                }
            }

            // 5. Commit encrypted sender media cache cleanly only for normal (non-view-once) media
            if (!viewOnce) {
                try {
                    val localFile = ChatFileHelper.resolveEncryptedMediaCacheFile(context, blobIdStr, anonymousFileName)
                    if (!SovereignMediaCache.isHealthyLqmFile(localFile)) {
                        val persistentKey = SovereignMediaCache.getOrCreatePersistentMasterKey(context)
                        try {
                            if (SovereignMediaCache.isEncryptedLqmFile(stagedFile)) {
                                val srcKey = SovereignMediaCache.resolveKeyForFile(
                                    context = context,
                                    scopeId = transferKey,
                                    isVolatile = true,
                                    createIfMissing = false
                                )
                                if (srcKey != null) {
                                    try {
                                        SovereignMediaCache.rekeyLqmFile(
                                            srcFile = stagedFile,
                                            srcScopeId = transferKey,
                                            srcMasterKey32 = srcKey,
                                            destFile = localFile,
                                            destScopeId = blobIdStr,
                                            destMasterKey32 = persistentKey
                                        )
                                    } finally {
                                        SecureZeroizer.wipe(srcKey)
                                    }
                                }
                            } else {
                                SovereignMediaCache.encryptFileToLqmFile(
                                    masterKey32 = persistentKey,
                                    scopeId = blobIdStr,
                                    srcPlainFile = stagedFile,
                                    destFile = localFile
                                )
                            }
                        } finally {
                            SecureZeroizer.wipe(persistentKey)
                        }
                    }
                } catch (_: Exception) {}
            }

            val baseNonceB64Url = Base64.getUrlEncoder().withoutPadding().encodeToString(secrets.baseNonce)
            val envelope = buildSignedMediaEnvelope(
                context = context,
                blobId = blobIdStr,
                mimeType = mimeType,
                merkleRootHex = merkleRootHex,
                realChunks = realChunks,
                paddedChunks = paddedChunks,
                totalPlainBytes = totalPlainBytes,
                baseNonceB64Url = baseNonceB64Url,
                commitTagHex = commitTagHex,
                blurredThumbB64Url = if (viewOnce) "" else blurredThumbB64Url,
                durationMs = durationMs.coerceAtLeast(0L),
                waveformB64Url = if (viewOnce) "" else waveformB64Url,
                viewOnce = viewOnce,
                strictFlattenPdf = strictFlattenPdf
            )
            val mediaDescriptor = SovereignChunkCrypto.encodeV2ChatPointer(
                mimeType = mimeType,
                blobId = blobIdStr,
                downloadToken = secrets.storageCapSecretToken,
                fileMasterKey = secrets.fileMasterKey,
                merkleRootHex = merkleRootHex,
                fileName = anonymousFileName,
                envelope = envelope
            )

            if (!viewOnce) {
                SenderFileAliasStore.saveAlias(context, blobIdStr, fileName)
            }
            val sendRes = sendMessage(
                context = context,
                conversationId = conversationId,
                peerAccountId = peerAccountId,
                text = mediaDescriptor,
                forceConfidential = forceConfidential
            )
            if (sendRes.isFailure) {
                SenderFileAliasStore.removeAlias(context, blobIdStr)
                val underlying = sendRes.exceptionOrNull()
                return@withContext Result.failure(
                    FileTransferException(
                        FileTransferFailureReason.SESSION_EXPIRED_OR_DELIVERY_FAILED,
                        underlying?.message ?: "Encrypted pointer delivery failed",
                        cause = underlying
                    )
                )
            }

            onProgress?.invoke(
                MediaTransferProgress(
                    transferKey = transferKey,
                    direction = TransferDirection.UPLOAD,
                    status = TransferStatus.COMPLETED,
                    bytesTransferred = totalPlainBytes,
                    totalBytes = totalPlainBytes,
                    fileName = fileName,
                    canResume = false
                )
            )
            checkpoint.wipeSecrets()
            ChatFileHelper.discardUploadStagingFile(transferKey, stagedFile)
            sendRes
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val wrapped = if (e is FileTransferException) {
                e
            } else {
                FileTransferException(
                    reason = app.platform.client.ui.screens.chat.components.FileTransferErrorMapper.classifyThrowable(
                        throwable = e,
                        direction = TransferDirection.UPLOAD
                    ),
                    message = e.message ?: "Upload failed",
                    cause = e
                )
            }
            Result.failure(wrapped)
        }
    }

    suspend fun sendMediaStreamAttachment(
        context: Context,
        conversationId: String,
        peerAccountId: String,
        inputStream: InputStream,
        totalPlainBytes: Long,
        mimeType: String,
        fileName: String = "attachment",
        blurredThumbB64Url: String = "",
        durationMs: Long = 0L,
        waveformB64Url: String = "",
        viewOnce: Boolean = false,
        strictFlattenPdf: Boolean = false,
        forceConfidential: Boolean = false
    ): Result<ChatMessage> = withContext(Dispatchers.IO) {
        if (totalPlainBytes <= 0L) {
            return@withContext Result.failure(IllegalArgumentException("Cannot send empty media file."))
        }
        if (totalPlainBytes > SovereignChunkCrypto.MAX_FILE_BYTES) {
            return@withContext Result.failure(
                IllegalArgumentException("File exceeds maximum sovereign limit of 100 MB.")
            )
        }

        val realChunks = ((totalPlainBytes + SovereignChunkCrypto.CHUNK_PLAINTEXT_BYTES - 1) /
            SovereignChunkCrypto.CHUNK_PLAINTEXT_BYTES).toInt().coerceAtLeast(1)
        val paddedChunks = SovereignChunkCrypto.computeCoarseBucketChunks(realChunks)
        val secrets = SovereignChunkCrypto.createSessionSecrets()
        val blobIdStr = secrets.blobId.toString()
        val nowMs = System.currentTimeMillis()
        val anonymousFileName = SovereignFileSanitizer.buildAnonymousFileName(
            blobId = blobIdStr,
            mimeType = mimeType,
            timestampMs = nowMs,
            originalFileName = fileName
        )

        val readBuffer = ByteArray(SovereignChunkCrypto.CHUNK_PLAINTEXT_BYTES)
        var localCacheWriter: SovereignMediaCache.LqmStreamWriter? = null
        var localCacheKey: ByteArray? = null

        try {
            if (!viewOnce) {
                val localFile = ChatFileHelper.resolveEncryptedMediaCacheFile(context, blobIdStr, anonymousFileName)
                localCacheKey = SovereignMediaCache.getOrCreatePersistentMasterKey(context)
                localCacheWriter = try {
                    SovereignMediaCache.LqmStreamWriter(
                        targetFile = localFile,
                        scopeId = blobIdStr,
                        totalPlainBytes = totalPlainBytes,
                        masterKey32 = localCacheKey!!,
                        resumeFromPlainOffset = 0L
                    )
                } catch (_: Exception) {
                    null
                }
            }

            val leafHashes = arrayOfNulls<ByteArray>(paddedChunks)
            val online = NetworkModule.isOnline(context)
            var uploadSessionToken: String? = null

            if (online) {
                val isGroup = conversationId.startsWith("group_") || peerAccountId.startsWith("group_")
                val maxDownloads = if (isGroup) {
                    try {
                        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                        GroupMemberDao(db).getMembersForGroup(conversationId).size.coerceIn(2, 256)
                    } catch (_: Exception) { 32 }
                } else {
                    1
                }

                // Option A + Onion Tunnel: Mint unlinkable RSA Blind Voucher via :8081, then send /init through Sphinx/Tor
                val blindVoucher = SphinxFileTunnelClient.fetchUnlinkedBlindVoucher(context)
                val initBody = SphinxFileTunnelClient.initUpload(
                    context = context,
                    blindVoucher = blindVoucher,
                    request = InitFileUploadRequest(
                        blobId = blobIdStr,
                        paddedChunks = paddedChunks,
                        chunkSizeBytes = SovereignChunkCrypto.CHUNK_CIPHERTEXT_BYTES,
                        downloadAuthVerifierHex = secrets.downloadAuthVerifierHex,
                        merkleRootHex = null,
                        maxDownloads = maxDownloads,
                        ttlMinutes = if (isGroup) 1440 else 60
                    )
                )
                uploadSessionToken = initBody.uploadSessionToken
            }

            val concurrency = resolveUploadConcurrency(context)
            val uploadSemaphore = Semaphore(concurrency)

            coroutineScope {
                val jobs = mutableListOf<kotlinx.coroutines.Deferred<Unit>>()

                // 1. Stream, cache, encrypt, and upload real chunks 0 .. realChunks-1 in 1 pass
                for (index in 0 until realChunks) {
                    var filled = 0
                    while (filled < readBuffer.size) {
                        val n = inputStream.read(readBuffer, filled, readBuffer.size - filled)
                        if (n == -1) break
                        filled += n
                    }
                    if (filled == 0) {
                        throw IllegalStateException("Unexpected EOF while streaming chunk $index")
                    }
                    localCacheWriter?.writePlainSlice(readBuffer, 0, filled)

                    val enc = SovereignChunkCrypto.encryptChunk(
                        blobId = secrets.blobId,
                        fileMasterKey = secrets.fileMasterKey,
                        baseNonce = secrets.baseNonce,
                        realChunks = realChunks,
                        chunkIndex = index,
                        plainSlice = readBuffer,
                        sliceLength = filled
                    )
                    leafHashes[index] = enc.leafHashBytes

                    if (online) {
                        val job = async(Dispatchers.IO) {
                            uploadSemaphore.withPermit {
                                try {
                                    SphinxFileTunnelClient.uploadChunk(
                                        context = context,
                                        blobId = blobIdStr,
                                        chunkIndex = index,
                                        chunkSha256Hex = enc.leafHashHex,
                                        uploadSessionToken = uploadSessionToken,
                                        cipherBytes = enc.cipherBytes
                                    )
                                } finally {
                                    SecureZeroizer.wipe(enc.cipherBytes)
                                }
                            }
                        }
                        jobs.add(job)
                    } else {
                        SecureZeroizer.wipe(enc.cipherBytes)
                    }
                }

                // 2. Coarse bucket tail chaff chunks realChunks .. paddedChunks-1 (random white noise)
                for (chaffIdx in realChunks until paddedChunks) {
                    val chaff = SovereignChunkCrypto.generateChaffChunk()
                    leafHashes[chaffIdx] = chaff.leafHashBytes
                    if (online) {
                        val job = async(Dispatchers.IO) {
                            uploadSemaphore.withPermit {
                                try {
                                    SphinxFileTunnelClient.uploadChunk(
                                        context = context,
                                        blobId = blobIdStr,
                                        chunkIndex = chaffIdx,
                                        chunkSha256Hex = chaff.leafHashHex,
                                        uploadSessionToken = uploadSessionToken,
                                        cipherBytes = chaff.cipherBytes
                                    )
                                } finally {
                                    SecureZeroizer.wipe(chaff.cipherBytes)
                                }
                            }
                        }
                        jobs.add(job)
                    } else {
                        SecureZeroizer.wipe(chaff.cipherBytes)
                    }
                }

                jobs.awaitAll()
            }

            try { localCacheWriter?.finishAndVerifyComplete() } catch (_: Exception) {}
            try { localCacheWriter?.close(); localCacheWriter = null } catch (_: Exception) {}

            val merkleLeaves = leafHashes.map { it ?: throw IllegalStateException("Missing chunk leaf hash.") }
            val merkleRootHex = SovereignChunkCrypto.computeMerkleRootHex(merkleLeaves)
            val commitTagHex = computeSignedMediaCommitTag(
                context = context,
                secrets = secrets,
                realChunks = realChunks,
                paddedChunks = paddedChunks,
                totalPlainBytes = totalPlainBytes,
                mimeType = mimeType,
                viewOnce = viewOnce,
                strictFlattenPdf = strictFlattenPdf,
                merkleRootHex = merkleRootHex
            )

            if (online) {
                SphinxFileTunnelClient.finalizeUpload(
                    context = context,
                    blobId = blobIdStr,
                    uploadSessionToken = uploadSessionToken,
                    request = FinalizeFileUploadRequest(merkleRootHex = merkleRootHex)
                )
            }

            val baseNonceB64Url = Base64.getUrlEncoder().withoutPadding().encodeToString(secrets.baseNonce)
            val envelope = buildSignedMediaEnvelope(
                context = context,
                blobId = blobIdStr,
                mimeType = mimeType,
                merkleRootHex = merkleRootHex,
                realChunks = realChunks,
                paddedChunks = paddedChunks,
                totalPlainBytes = totalPlainBytes,
                baseNonceB64Url = baseNonceB64Url,
                commitTagHex = commitTagHex,
                blurredThumbB64Url = if (viewOnce) "" else blurredThumbB64Url,
                durationMs = durationMs.coerceAtLeast(0L),
                waveformB64Url = if (viewOnce) "" else waveformB64Url,
                viewOnce = viewOnce,
                strictFlattenPdf = strictFlattenPdf
            )
            val mediaDescriptor = SovereignChunkCrypto.encodeV2ChatPointer(
                mimeType = mimeType,
                blobId = blobIdStr,
                downloadToken = secrets.storageCapSecretToken,
                fileMasterKey = secrets.fileMasterKey,
                merkleRootHex = merkleRootHex,
                fileName = anonymousFileName,
                envelope = envelope
            )

            if (!viewOnce) {
                SenderFileAliasStore.saveAlias(context, blobIdStr, fileName)
            }
            val sendRes = sendMessage(
                context = context,
                conversationId = conversationId,
                peerAccountId = peerAccountId,
                text = mediaDescriptor,
                forceConfidential = forceConfidential
            )
            if (sendRes.isFailure) {
                SenderFileAliasStore.removeAlias(context, blobIdStr)
            }
            sendRes
        } catch (ce: CancellationException) {
            SenderFileAliasStore.removeAlias(context, secrets.blobId.toString())
            throw ce
        } catch (e: Exception) {
            SenderFileAliasStore.removeAlias(context, secrets.blobId.toString())
            Result.failure(e)
        } finally {
            try { localCacheWriter?.close() } catch (_: Exception) {}
            localCacheKey?.let { SecureZeroizer.wipe(it) }
            SecureZeroizer.wipe(readBuffer)
            secrets.wipeSensitive()
        }
    }

    /**
     * Resumable download-to-file returning a typed [Result] with per-chunk progress & backoff retries.
     * Supports resuming partial verified downloads cleanly via `dl_part_<blobId>.tmp` and
     * `dl_leaves_<blobId>.bin` while refusing tampered data and burning the vault blob on finish.
     */
    suspend fun downloadAndDecryptToFileChecked(
        context: Context,
        rawDescriptor: String,
        targetFile: java.io.File,
        onProgress: ((MediaTransferProgress) -> Unit)? = null,
        expectedSenderAccountId: String? = null
    ): Result<java.io.File> = withContext(Dispatchers.IO) {
        val parsed = SovereignChunkCrypto.decodeDescriptor(rawDescriptor)
            ?: return@withContext Result.failure(
                FileTransferException(FileTransferFailureReason.SAFETY_CHECK_FAILED, "Invalid media descriptor")
            )
        val provenance = try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            SovereignChunkCrypto.verifyMediaDescriptorProvenance(
                context = context,
                db = db,
                expectedSenderAccountId = expectedSenderAccountId,
                rawText = rawDescriptor,
                checkAntiDowngradePin = false
            )
        } catch (e: Exception) {
            return@withContext Result.failure(
                FileTransferException(
                    FileTransferFailureReason.SAFETY_CHECK_FAILED,
                    "Unable to verify media provenance",
                    cause = e
                )
            )
        }
        if (!provenance.accepted) {
            return@withContext Result.failure(
                FileTransferException(
                    FileTransferFailureReason.SAFETY_CHECK_FAILED,
                    provenance.reason.ifBlank { "Media provenance verification failed" }
                )
            )
        }

        val (partFile, leavesFile) = ChatFileHelper.resolveDownloadPartFiles(context, parsed.blobId)
        val isVolatileViewOnce = parsed.envelope?.vo == true || targetFile.canonicalPath.contains("view_once_ephemeral")
        var fileMasterKey: ByteArray? = null
        var baseNonce: ByteArray? = null
        var cacheMasterKey: ByteArray? = null

        try {
            if (!parsed.isV2 || parsed.envelope == null) {
                val legacyBytes = downloadAndDecryptMedia(
                    context = context,
                    ticketId = parsed.blobId,
                    downloadToken = parsed.downloadToken,
                    downloadUrl = parsed.legacyDownloadUrl,
                    mediaKeyBase64 = parsed.fileMasterKeyB64
                ) ?: return@withContext Result.failure(
                    FileTransferException(FileTransferFailureReason.CONNECTION_LOST_OR_TIMEOUT, "Legacy download unavailable")
                )
                try {
                    if (legacyBytes.isEmpty()) {
                        return@withContext Result.failure(
                            FileTransferException(FileTransferFailureReason.FILE_EXPIRED_OR_CONSUMED, "Empty legacy download")
                        )
                    }
                    val key = SovereignMediaCache.resolveKeyForFile(
                        context = context,
                        scopeId = parsed.blobId,
                        isVolatile = isVolatileViewOnce,
                        createIfMissing = true
                    )!!.also { cacheMasterKey = it }
                    SovereignMediaCache.encryptBytesToLqmFile(
                        masterKey32 = key,
                        scopeId = parsed.blobId,
                        plainBytes = legacyBytes,
                        destFile = partFile
                    )
                    if (!commitStagedDownload(partFile, targetFile)) {
                        return@withContext Result.failure(
                            FileTransferException(FileTransferFailureReason.DEVICE_STORAGE_FULL, "Unable to commit download")
                        )
                    }
                    ChatFileHelper.wipeAndDeleteFile(leavesFile)
                    return@withContext Result.success(targetFile)
                } finally {
                    SecureZeroizer.wipe(legacyBytes)
                }
            }

            val env = parsed.envelope
            if (env.sz <= 0L || env.sz > SovereignChunkCrypto.MAX_FILE_BYTES || env.n !in 1..SovereignChunkCrypto.MAX_CHUNKS || env.p !in env.n..SovereignChunkCrypto.MAX_CHUNKS) {
                return@withContext Result.failure(
                    FileTransferException(FileTransferFailureReason.SAFETY_CHECK_FAILED, "Invalid file bounds")
                )
            }

            val blobId = try {
                UUID.fromString(parsed.blobId)
            } catch (_: Exception) {
                return@withContext Result.failure(
                    FileTransferException(FileTransferFailureReason.SAFETY_CHECK_FAILED, "Malformed file identifier")
                )
            }
            val decodedKey = SovereignChunkCrypto.decodeBase64Flexible(parsed.fileMasterKeyB64).also { fileMasterKey = it }
            val decodedNonce = SovereignChunkCrypto.decodeBase64Flexible(env.iv).also { baseNonce = it }

            var startChunkIndex = 0
            val initialLeaves = mutableListOf<ByteArray>()
            val existingCacheKey = SovereignMediaCache.resolveKeyForFile(
                context = context,
                scopeId = parsed.blobId,
                isVolatile = isVolatileViewOnce,
                createIfMissing = false
            )
            if (existingCacheKey != null && leavesFile.exists() && partFile.exists() && leavesFile.length() % 32L == 0L) {
                val k = (leavesFile.length() / 32L).toInt()
                val expectedPrefixBytes = k.toLong() * SovereignChunkCrypto.CHUNK_PLAINTEXT_BYTES.toLong()
                if (k in 1 until env.n &&
                    SovereignMediaCache.validatePartialResumeFile(partFile, env.sz, expectedPrefixBytes)
                ) {
                    val rawLeaves = leavesFile.readBytes()
                    for (i in 0 until k) {
                        initialLeaves.add(rawLeaves.copyOfRange(i * 32, (i + 1) * 32))
                    }
                    startChunkIndex = k
                    cacheMasterKey = existingCacheKey
                } else {
                    SecureZeroizer.wipe(existingCacheKey)
                    ChatFileHelper.wipeAndDeleteFile(partFile)
                    ChatFileHelper.wipeAndDeleteFile(leavesFile)
                }
            } else {
                existingCacheKey?.let { SecureZeroizer.wipe(it) }
                ChatFileHelper.wipeAndDeleteFile(partFile)
                ChatFileHelper.wipeAndDeleteFile(leavesFile)
            }

            val activeCacheKey = cacheMasterKey ?: SovereignMediaCache.resolveKeyForFile(
                context = context,
                scopeId = parsed.blobId,
                isVolatile = isVolatileViewOnce,
                createIfMissing = true
            )!!.also { cacheMasterKey = it }

            var currentDecryptedBytes = startChunkIndex.toLong() * SovereignChunkCrypto.CHUNK_PLAINTEXT_BYTES.toLong()
            onProgress?.invoke(
                MediaTransferProgress(
                    transferKey = parsed.blobId,
                    direction = TransferDirection.DOWNLOAD,
                    status = TransferStatus.ACTIVE,
                    bytesTransferred = currentDecryptedBytes.coerceIn(0L, env.sz),
                    totalBytes = env.sz,
                    fileName = parsed.fileName,
                    canResume = true
                )
            )

            val lqmWriter = SovereignMediaCache.LqmStreamWriter(
                targetFile = partFile,
                scopeId = parsed.blobId,
                totalPlainBytes = env.sz,
                masterKey32 = activeCacheKey,
                resumeFromPlainOffset = currentDecryptedBytes
            )
            lqmWriter.use { writer ->
                val writerStream = object : java.io.OutputStream() {
                    private val single = ByteArray(1)
                    override fun write(b: Int) {
                        single[0] = b.toByte()
                        writer.writePlainSlice(single, 0, 1)
                    }
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        writer.writePlainSlice(b, off, len)
                    }
                    override fun flush() {
                        writer.syncCheckpoint()
                    }
                    override fun close() {
                        SecureZeroizer.wipe(single)
                    }
                }
                writerStream.use { outStream ->
                    FileOutputStream(leavesFile, startChunkIndex > 0).use { leafOut ->
                        SovereignChunkCrypto.decryptChunksStreamingChecked(
                            blobId = blobId,
                            fileMasterKey = decodedKey,
                            baseNonce = decodedNonce,
                            realChunks = env.n,
                            paddedChunks = env.p,
                            totalPlainBytes = env.sz,
                            merkleRootHex = parsed.merkleRootHex,
                            expectedCommitTagHex = env.ct,
                            envelopeVersion = env.v,
                            mimeType = parsed.mimeType,
                            viewOnce = env.vo,
                            flattenPdf = env.fp,
                            output = outStream,
                            startChunkIndex = startChunkIndex,
                            initialLeafHashes = initialLeaves,
                            onChunkVerified = { _, leafHashBytes, decryptedSoFar ->
                                outStream.flush()
                                try {
                                    leafOut.write(leafHashBytes)
                                    leafOut.flush()
                                } catch (ioe: IOException) {
                                    throw FileTransferException(
                                        FileTransferFailureReason.DEVICE_STORAGE_FULL,
                                        ioe.message ?: "Unable to write download checkpoint",
                                        cause = ioe
                                    )
                                }
                                currentDecryptedBytes = decryptedSoFar
                                onProgress?.invoke(
                                    MediaTransferProgress(
                                        transferKey = parsed.blobId,
                                        direction = TransferDirection.DOWNLOAD,
                                        status = TransferStatus.ACTIVE,
                                        bytesTransferred = decryptedSoFar,
                                        totalBytes = env.sz,
                                        fileName = parsed.fileName,
                                        canResume = true
                                    )
                                )
                            }
                        ) { index ->
                            val dlPath = "/api/v1/files/${parsed.blobId}/chunks/$index"
                            val dlPop = SovereignChunkCrypto.buildDownloadPopHeader(
                                downloadToken = parsed.downloadToken,
                                blobId = parsed.blobId,
                                method = "GET",
                                requestPath = dlPath
                            )
                            SphinxFileTunnelClient.executeWithRetryCountdown(
                                onRetryCountdown = { sec ->
                                    onProgress?.invoke(
                                        MediaTransferProgress(
                                            transferKey = parsed.blobId,
                                            direction = TransferDirection.DOWNLOAD,
                                            status = TransferStatus.AUTO_RETRYING,
                                            bytesTransferred = currentDecryptedBytes,
                                            totalBytes = env.sz,
                                            retryInSeconds = sec,
                                            fileName = parsed.fileName,
                                            canResume = true
                                        )
                                    )
                                },
                                onResumedAfterRetry = {
                                    onProgress?.invoke(
                                        MediaTransferProgress(
                                            transferKey = parsed.blobId,
                                            direction = TransferDirection.DOWNLOAD,
                                            status = TransferStatus.ACTIVE,
                                            bytesTransferred = currentDecryptedBytes,
                                            totalBytes = env.sz,
                                            fileName = parsed.fileName,
                                            canResume = true
                                        )
                                    )
                                }
                            ) {
                                SphinxFileTunnelClient.downloadChunkChecked(
                                    context = context,
                                    blobId = parsed.blobId,
                                    chunkIndex = index,
                                    downloadToken = parsed.downloadToken,
                                    downloadPop = dlPop
                                )
                            }
                        }
                    }
                }
                writer.finishAndVerifyComplete()
            }

            if (!commitStagedDownload(partFile, targetFile)) {
                return@withContext Result.failure(
                    FileTransferException(FileTransferFailureReason.DEVICE_STORAGE_FULL, "Failed to save downloaded file")
                )
            }
            ChatFileHelper.wipeAndDeleteFile(leavesFile)

            try {
                val consumePath = "/api/v1/files/${parsed.blobId}/consume"
                val consumePop = SovereignChunkCrypto.buildDownloadPopHeader(
                    downloadToken = parsed.downloadToken,
                    blobId = parsed.blobId,
                    method = "POST",
                    requestPath = consumePath
                )
                SphinxFileTunnelClient.consumeAndShred(context, parsed.blobId, parsed.downloadToken, consumePop)
            } catch (_: Exception) {}

            onProgress?.invoke(
                MediaTransferProgress(
                    transferKey = parsed.blobId,
                    direction = TransferDirection.DOWNLOAD,
                    status = TransferStatus.COMPLETED,
                    bytesTransferred = env.sz,
                    totalBytes = env.sz,
                    fileName = parsed.fileName,
                    canResume = false
                )
            )
            Result.success(targetFile)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val wrapped = if (e is FileTransferException) {
                e
            } else {
                FileTransferException(
                    reason = app.platform.client.ui.screens.chat.components.FileTransferErrorMapper.classifyThrowable(
                        throwable = e,
                        direction = TransferDirection.DOWNLOAD
                    ),
                    message = e.message ?: "Download failed",
                    cause = e
                )
            }
            if (wrapped.reason == FileTransferFailureReason.SAFETY_CHECK_FAILED ||
                wrapped.reason == FileTransferFailureReason.FILE_EXPIRED_OR_CONSUMED
            ) {
                ChatFileHelper.wipeAndDeleteFile(partFile)
                ChatFileHelper.wipeAndDeleteFile(leavesFile)
                ChatFileHelper.wipeAndDeleteFile(targetFile)
            }
            Result.failure(wrapped)
        } finally {
            cacheMasterKey?.let { SecureZeroizer.wipe(it) }
            fileMasterKey?.let { SecureZeroizer.wipe(it) }
            baseNonce?.let { SecureZeroizer.wipe(it) }
        }
    }

    /**
     * Permanently burns a View-Once attachment:
     * 1. Overwrites SQLCipher message content with [VIEW_ONCE_BURNED:...] so decryption keys
     *    cannot be recovered even on process kill or DB inspection.
     * 2. Wipes all local decrypted/preview files and bitmaps for the blob.
     * 3. Fires authenticated /consume on :8083 so remote vault DEK & shards are shredded.
     */
    suspend fun markViewOnceOpenedAndBurn(
        context: Context,
        messageId: String,
        rawDescriptor: String
    ): String = withContext(Dispatchers.IO) {
        val parsed = SovereignChunkCrypto.decodeDescriptor(rawDescriptor)
        val mimeType = parsed?.mimeType
            ?: SovereignChunkCrypto.parseBurnedViewOnceMime(rawDescriptor).ifBlank { "application/octet-stream" }
        val blobId = parsed?.blobId
            ?: SovereignChunkCrypto.parseBurnedViewOnceBlobId(rawDescriptor).ifBlank { "burned" }
        val redacted = SovereignChunkCrypto.encodeViewOnceBurned(mimeType, blobId)

        try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            runCatching {
                val reminderDao = MessageReminderDao(db)
                reminderDao.getByMessageId(messageId)?.let {
                    ReminderAlarmScheduler.cancelReminder(context, it.reminderId)
                    reminderDao.deleteByMessageId(messageId)
                    ReminderRepository.notifyRemindersChanged()
                }
            }
            MessageDao(db).updateMessageContentAndClearMetadata(
                messageId = messageId,
                redactedContent = redacted,
                messageType = "VIEW_ONCE_BURNED",
                status = "READ"
            )
        } catch (_: Exception) {}

        ChatFileHelper.purgeMediaCacheForBlob(context, blobId)
        SenderFileAliasStore.removeAlias(context, blobId)

        if (parsed != null && !blobId.startsWith("demo_")) {
            try {
                val consumePath = "/api/v1/files/${parsed.blobId}/consume"
                val consumePop = SovereignChunkCrypto.buildDownloadPopHeader(
                    downloadToken = parsed.downloadToken,
                    blobId = parsed.blobId,
                    method = "POST",
                    requestPath = consumePath
                )
                SphinxFileTunnelClient.consumeAndShred(context, parsed.blobId, parsed.downloadToken, consumePop)
            } catch (_: Exception) {}
        }
        redacted
    }

    /**
     * Streams, authenticates (commitTag + STREAM AAD + AES-256-GCM + Merkle root),
     * decrypts N chunks (512 KB at a time) into a staging scratch file, atomically commits
     * to [targetFile], and burns the single-fetch vault blob on :8083.
     *
     * Avoids allocating whole-file ByteArrays in JVM heap (prevents 100 MB OOM crashes).
     */
    suspend fun downloadAndDecryptToFile(
        context: Context,
        rawDescriptor: String,
        targetFile: java.io.File
    ): Boolean {
        return downloadAndDecryptToFileChecked(context, rawDescriptor, targetFile).isSuccess
    }

    private fun commitStagedDownload(tempFile: java.io.File, targetFile: java.io.File): Boolean {
        if (!tempFile.exists() || tempFile.length() <= 0L) return false
        targetFile.parentFile?.mkdirs()
        if (targetFile.exists()) {
            targetFile.delete()
        }
        if (tempFile.renameTo(targetFile)) {
            return true
        }
        val buf = ByteArray(65_536)
        return try {
            java.io.FileInputStream(tempFile).use { input ->
                java.io.FileOutputStream(targetFile).use { output ->
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        output.write(buf, 0, n)
                    }
                    output.flush()
                }
            }
            true
        } catch (_: Exception) {
            ChatFileHelper.wipeAndDeleteFile(targetFile)
            false
        } finally {
            ChatFileHelper.wipeAndDeleteFile(tempFile)
        }
    }

    /**
     * Legacy fallback downloader for cached v1 single-blob media descriptors.
     */
    suspend fun downloadAndDecryptMedia(
        context: Context,
        ticketId: String,
        downloadToken: String,
        downloadUrl: String,
        mediaKeyBase64: String
    ): ByteArray? = withContext(Dispatchers.IO) {
        try {
            val key = Base64.getDecoder().decode(mediaKeyBase64)
            val resolvedUrl = if (downloadUrl.isNotBlank()) {
                downloadUrl
            } else {
                "${NetworkModule.messagingBaseUrl}api/v1/media/blobs/$ticketId/download"
            }

            val downloadReq = okhttp3.Request.Builder()
                .url(resolvedUrl)
                .header("X-Capability-Token", downloadToken)
                .get()
                .build()

            val resp = NetworkModule.getOkHttpClient(context).newCall(downloadReq).execute()
            val encryptedBytes = resp.body?.bytes() ?: return@withContext null
            resp.close()

            if (encryptedBytes.size < 12) return@withContext null

            val iv = ByteArray(12)
            System.arraycopy(encryptedBytes, 0, iv, 0, 12)
            val ciphertext = ByteArray(encryptedBytes.size - 12)
            System.arraycopy(encryptedBytes, 12, ciphertext, 0, ciphertext.size)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            val plaintext = cipher.doFinal(ciphertext)

            try {
                getMessagingService(context).consumeMediaTicket(ticketId, downloadToken)
            } catch (_: Exception) {}

            plaintext
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Connects or resumes the real-time binary WebSocket connection.
     */
    fun startRealtimeSocket(context: Context) {
        NetworkModule.getMessageWebSocketClient(context).connect()
    }

    /**
     * Processes an inbound PQXDH Handshake initiation frame (NIST FIPS 203 ML-KEM-1024 + RFC 7748 X25519).
     * Initializes Bob's Double Ratchet, saves session and conversation to SQLCipher, and returns decrypted ChatMessage.
     */
    private fun persistUnwrappedDirectInbound(
        context: Context,
        db: net.zetetic.database.sqlcipher.SQLiteDatabase,
        conversationId: String,
        peerAccountId: String,
        myAccountId: String,
        msgId: String,
        senderDisplayName: String,
        rawDecryptedText: String,
        sequenceNumber: Long,
        now: Long,
        existingConv: ConversationRecord?
    ): ChatMessage? {
        val conversationDao = ConversationDao(db)
        val messageDao = MessageDao(db)
        val unwrapped = ConfidentialChatPolicy.unwrapInboundContent(rawDecryptedText)
        val control = unwrapped.policyControl

        if (control != null) {
            val actorLabel = existingConv?.peerUsername?.takeIf { it.isNotBlank() }
                ?: existingConv?.peerDisplayName?.takeIf { it.isNotBlank() }
                ?: senderDisplayName.ifBlank { peerAccountId }
            val noticeText = ConfidentialChatPolicy.formatSystemNotice(
                isEnabled = control.enabled,
                isFromSelf = false,
                actorLabel = actorLabel
            )
            conversationDao.setConfidential(conversationId, control.enabled)
            runCatching {
                ScheduledMessageRepository.getInstance().onConfidentialPolicyUpdatedSyncAndResealAsync(
                    context = context,
                    db = db,
                    conversationId = conversationId,
                    isConfidential = control.enabled
                )
            }
            val sysRecord = MessageRecord(
                messageId = msgId,
                conversationId = conversationId,
                senderAccountId = "SYSTEM",
                recipientAccountId = myAccountId,
                content = noticeText,
                timestamp = now,
                status = "DELIVERED",
                isOutgoing = false,
                sequenceNumber = sequenceNumber,
                messageType = "SYSTEM",
                isConfidential = false
            )
            messageDao.insertMessage(sysRecord)
            conversationDao.updateLastMessage(conversationId, noticeText, now, incrementUnread = false)
            return ChatMessage(
                id = msgId,
                text = noticeText,
                senderName = "System",
                isFromMe = false,
                timestamp = formatTime(now),
                timestampMillis = now,
                status = "DELIVERED",
                messageType = "SYSTEM"
            )
        }

        val cleanText = unwrapped.cleanContent
        val peerIsBlocked = isBlockedPeerOrUsername(db, peerAccountId)
        if (PollWireCodec.isPollControlPacket(cleanText)) {
            PollRepository.getInstance().handleInboundControlPacketInDb(
                db = db,
                conversationId = conversationId,
                authenticatedSenderId = peerAccountId,
                rawControlContent = cleanText,
                isGroup = false,
                senderIsBlocked = peerIsBlocked,
                nowMs = now
            )
            return null
        }

        val mediaProvenance = SovereignChunkCrypto.verifyMediaDescriptorProvenance(
            context = context,
            db = db,
            expectedSenderAccountId = peerAccountId,
            rawText = cleanText,
            checkAntiDowngradePin = true
        )
        if (!mediaProvenance.accepted) {
            return null
        }
        val convLocked = existingConv?.isConfidential == true || conversationDao.isConfidential(conversationId)
        val msgIsConfidential = unwrapped.isTaggedConfidential || convLocked
        val decodedPoll = PollWireCodec.decodePoll(cleanText)
        val resolvedType = if (decodedPoll != null) "POLL" else "TEXT"
        val resolvedPinned = decodedPoll?.autoPin == true && !peerIsBlocked
        conversationDao.updateLastMessage(conversationId, cleanText, now, incrementUnread = true)

        val record = MessageRecord(
            messageId = msgId,
            conversationId = conversationId,
            senderAccountId = peerAccountId,
            recipientAccountId = myAccountId,
            content = cleanText,
            timestamp = now,
            status = "DELIVERED",
            isOutgoing = false,
            sequenceNumber = sequenceNumber,
            isPinned = resolvedPinned,
            messageType = resolvedType,
            isConfidential = msgIsConfidential
        )
        messageDao.insertMessage(record)
        if (decodedPoll != null) {
            PollRepository.getInstance().persistPollRecordInDb(
                db = db,
                conversationId = conversationId,
                messageId = msgId,
                authenticatedSenderId = peerAccountId,
                isGroup = false,
                senderIsBlocked = peerIsBlocked,
                payload = decodedPoll,
                fallbackTimestampMs = now
            )
        }

        val convTitle = existingConv?.peerDisplayName?.ifBlank { senderDisplayName } ?: senderDisplayName
        runCatching {
            ScheduledMessageRepository.getInstance().onConversationCryptoAdvancedAsync(context, conversationId)
        }
        PushNotificationCoordinator.onIncomingChatMessage(
            context = context,
            conversationId = conversationId,
            peerAccountId = peerAccountId,
            senderDisplayName = senderDisplayName,
            conversationTitle = convTitle,
            messageText = cleanText,
            isGroup = false,
            timestampMs = now,
            forceHidePreview = msgIsConfidential || PollWireCodec.shouldRedactOutsideChat(cleanText)
        )

        return ChatMessage(
            id = msgId,
            text = cleanText,
            senderName = senderDisplayName,
            isFromMe = false,
            timestamp = formatTime(now),
            timestampMillis = now,
            status = "DELIVERED",
            isDelivered = true,
            isRead = false,
            isEncrypted = true,
            isPinned = resolvedPinned,
            messageType = resolvedType,
            isConfidential = msgIsConfidential
        )
    }

    private suspend fun processInboundHandshake(
        context: Context,
        payload: ByteArray,
        sequenceNumber: Long,
        blindedMailboxId: ByteArray,
        expectedPeerAccountId: String? = null,
        outerSenderCertificate: ByteArray = ByteArray(0)
    ): ChatMessage? = withContext(Dispatchers.IO) {
        try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val messageDao = MessageDao(db)
            val conversationDao = ConversationDao(db)
            val ratchetDao = RatchetSessionDao(db)
            val prekeyDao = PrekeyDao(db)
            val identityDao = IdentityKeyDao(db)
            val sessionManager = SessionManager.getInstance(context)
            val myAccountId = sessionManager.getAccountId() ?: "my_account"

            val initMsg = try {
                PqxdhHandshake.PqxdhInitiationMessage.deserialize(payload)
            } catch (_: Exception) {
                return@withContext null
            }

            val idKeyRecord = identityDao.getIdentityKeys() ?: return@withContext null
            val spkRecord = prekeyDao.getSignedPrekey(initMsg.bobSignedPrekeyId)
                ?: prekeyDao.getActiveSignedPrekey()
                ?: return@withContext null
            val kyberSpkRecord = prekeyDao.getKyberSignedPrekey(initMsg.bobSignedPrekeyId)
                ?: prekeyDao.getActiveKyberSignedPrekey()
                ?: return@withContext null
            val otpkRecord = initMsg.bobOneTimePrekeyId?.let { prekeyDao.getOtpk(it) }

            val bobSeed = if (idKeyRecord.ed25519PrivateKey.size >= 32) {
                idKeyRecord.ed25519PrivateKey.copyOfRange(0, 32)
            } else {
                ByteArray(32).apply { System.arraycopy(idKeyRecord.ed25519PrivateKey, 0, this, 0, idKeyRecord.ed25519PrivateKey.size) }
            }
            val bobIdentityKeyPair = Curve25519Engine.ed25519PrivateSeedToX25519(bobSeed)
            SecureZeroizer.zeroize(bobSeed)
            val bobSpkKeyPair = Curve25519Engine.KeyPair(spkRecord.curve25519PublicKey, spkRecord.curve25519PrivateKey)
            val bobKyberSpkKeyPair = MlKemEngine.KeyPair(kyberSpkRecord.kyberPublicKey, kyberSpkRecord.kyberPrivateKey)
            val bobOpkKeyPair = otpkRecord?.let { Curve25519Engine.KeyPair(it.curve25519PublicKey, it.curve25519PrivateKey) }
            val bobKyberOpkKeyPair = otpkRecord?.let { MlKemEngine.KeyPair(it.kyberPublicKey, it.kyberPrivateKey) }

            val sealedHandshake = try {
                PqxdhHandshake.respondBobSealed(
                    bobIdentityKeyPair = bobIdentityKeyPair,
                    bobSpkKeyPair = bobSpkKeyPair,
                    bobKyberSpkKeyPair = bobKyberSpkKeyPair,
                    bobOpkKeyPair = bobOpkKeyPair,
                    bobKyberOpkKeyPair = bobKyberOpkKeyPair,
                    initiationMessage = initMsg
                )
            } catch (_: Exception) {
                return@withContext null
            }

            // Only extract senderAccountId / senderDisplayName AFTER PQXDH AEAD decryption & key-binding check
            val senderAccountId = sealedHandshake.senderAccountId.trim()
            if (senderAccountId.isBlank()) {
                return@withContext null
            }
            if (isBlockedPeerOrUsername(db, senderAccountId)) {
                return@withContext null
            }
            if (expectedPeerAccountId != null && senderAccountId != expectedPeerAccountId) {
                return@withContext null
            }
            val senderDisplayName = sealedHandshake.senderDisplayName.ifBlank { senderAccountId }

            val verifiedCert = SealedSenderCertificateManager.verifyMandatoryHandshakeSenderCertificate(
                context = context,
                outerSenderCertificate = outerSenderCertificate,
                innerSenderCertificate = sealedHandshake.senderCertificate,
                expectedSenderAccountId = senderAccountId,
                expectedSenderIdentityKeyPublic = initMsg.aliceIdentityKeyPublic
            ) ?: return@withContext null

            val plaintextBytes = sealedHandshake.plaintext
            val bobRatchet = sealedHandshake.ratchet

            initMsg.bobOneTimePrekeyId?.let {
                prekeyDao.markPrekeyConsumed(it, "OTPK")
                if (prekeyDao.getAvailableOtpkCount() < PrekeyReplenishmentManager.LOW_WATER_THRESHOLD) {
                    PrekeyReplenishmentManager.onLowPrekeysAlertReceived(context)
                }
            }

            // Evaluate sender's identity key against pinned peer_identity_trust & ML-DSA-44 continuity proof
            var peerDeviceIdForSession = verifiedCert.senderDeviceId.ifBlank { "peer_default_dev" }
            var trustIsVerified = true
            when (PeerTrustCoordinator.checkInboundHandshakeIdentity(db, senderAccountId, initMsg.aliceIdentityKeyPublic)) {
                is InboundHandshakeIdentityState.Trusted -> {
                    val existingTrust = PeerIdentityTrustDao(db).getPeerTrust(senderAccountId)
                    peerDeviceIdForSession = existingTrust?.peerDeviceId ?: "peer_default_dev"
                    trustIsVerified = existingTrust?.keyChangedUnverified != true
                }
                InboundHandshakeIdentityState.NeedsBundleFetch,
                is InboundHandshakeIdentityState.KeyChangedNeedsBundleCheck -> {
                    val fetchedBody = if (NetworkModule.isOnline(context)) {
                        try {
                            val r = NetworkModule.getIdentityApiService(context).getRecipientPrekeyBundles(senderAccountId)
                            if (r.isSuccessful) r.body() else null
                        } catch (_: Exception) { null }
                    } else null

                    if (fetchedBody != null) {
                        val eval = PeerTrustCoordinator.evaluateAndUpdatePeerBundles(
                            db = db,
                            myAccountId = myAccountId,
                            myKeys = idKeyRecord,
                            response = fetchedBody,
                            expectedEd25519Pub = initMsg.aliceIdentityKeyPublic
                        )
                        if (eval != null) {
                            peerDeviceIdForSession = eval.primaryDeviceId ?: "peer_default_dev"
                            trustIsVerified = eval.isConversationVerified
                        }
                        val ktCheck = auditPeerKeyInclusion(context, senderAccountId, eval?.primaryDeviceId)
                        if (ktCheck is NetworkResult.Success && !ktCheck.data.isVerified) {
                            trustIsVerified = false
                        }
                    } else if (PeerIdentityTrustDao(db).getPeerTrust(senderAccountId) != null) {
                        PeerTrustCoordinator.flagUnverifiedOfflineKeyChange(
                            db = db,
                            myAccountId = myAccountId,
                            myKeys = idKeyRecord,
                            peerAccountId = senderAccountId,
                            peerDeviceId = peerDeviceIdForSession,
                            newEd25519Pub = initMsg.aliceIdentityKeyPublic
                        )
                        trustIsVerified = false
                    }
                }
            }

            val (decryptedText, _) = decodeAndAuditInboundPayload(context, plaintextBytes, senderAccountId)
            val now = System.currentTimeMillis()
            val msgId = UUID.randomUUID().toString()

            ratchetDao.saveSession(
                RatchetSessionRecord(
                    peerAccountId = senderAccountId,
                    peerDeviceId = peerDeviceIdForSession,
                    serializedSnapshot = bobRatchet.exportState().serialize(),
                    updatedAt = now
                )
            )

            var conv = conversationDao.getConversation(senderAccountId)
            if (conv == null) {
                val created = ConversationRecord(
                    conversationId = senderAccountId,
                    peerAccountId = senderAccountId,
                    peerUsername = "@$senderAccountId",
                    peerDisplayName = senderDisplayName,
                    lastMessage = "",
                    lastTimestamp = now,
                    unreadCount = 0,
                    isPinned = false,
                    isMuted = false,
                    safetyNumber = calculateSafetyNumber(context, senderAccountId),
                    isVerified = trustIsVerified
                )
                conversationDao.saveConversation(created)
                conv = created
            }

            val inboundChatMsg = persistUnwrappedDirectInbound(
                context = context,
                db = db,
                conversationId = senderAccountId,
                peerAccountId = senderAccountId,
                myAccountId = myAccountId,
                msgId = msgId,
                senderDisplayName = senderDisplayName,
                rawDecryptedText = decryptedText,
                sequenceNumber = sequenceNumber,
                now = now,
                existingConv = conv
            ) ?: return@withContext null
            BlindCallTokenManager.sendOwnCallTokenToPeerAsync(context, senderAccountId)
            if (!trustIsVerified) {
                runCatching {
                    ScheduledMessageRepository.getInstance().onSafetyNumberChangedInDb(context, db, senderAccountId)
                }
            }
            inboundChatMsg
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Processes an inbound Post-Quantum TreeKEM MLS Group Welcome frame (RFC 9420 Hardened).
     * Decapsulates the recipient's copath path secret, advances tree to Epoch 1 consensus,
     * and persists the group, its roster, and policies into SQLCipher.
     */
    private suspend fun processInboundGroupWelcome(
        context: Context,
        payload: ByteArray,
        sequenceNumber: Long,
        blindedMailboxId: ByteArray,
        outerSenderCertificate: ByteArray = ByteArray(0)
    ): ChatMessage? = withContext(Dispatchers.IO) {
        try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val messageDao = MessageDao(db)
            val conversationDao = ConversationDao(db)
            val ratchetDao = RatchetSessionDao(db)
            val groupMemberDao = GroupMemberDao(db)
            val groupPolicyDao = GroupPolicyDao(db)
            val prekeyDao = PrekeyDao(db)
            val trustDao = PeerIdentityTrustDao(db)
            val myKeys = IdentityKeyDao(db).getIdentityKeys()
            val sessionManager = SessionManager.getInstance(context)
            val myAccountId = sessionManager.getAccountId() ?: "my_account"

            val welcome = try {
                GroupWelcomeMessage.deserialize(payload)
            } catch (_: Exception) { return@withContext null }

            if (welcome.creatorAccountId.isBlank() || isBlockedPeerOrUsername(db, welcome.creatorAccountId)) {
                return@withContext null
            }

            var creatorTrust = trustDao.getPeerTrust(welcome.creatorAccountId)
            if ((creatorTrust?.pqcIdentityKeyPublic == null || creatorTrust.pqcIdentityKeyPublic.isEmpty()) &&
                NetworkModule.isOnline(context)
            ) {
                val creatorResp = try {
                    NetworkModule.getIdentityApiService(context).getRecipientPrekeyBundles(welcome.creatorAccountId)
                } catch (_: Exception) { null }
                val creatorBody = if (creatorResp?.isSuccessful == true) creatorResp.body() else null
                if (creatorBody != null) {
                    PeerTrustCoordinator.evaluateAndUpdatePeerBundles(
                        db = db,
                        myAccountId = myAccountId,
                        myKeys = myKeys,
                        response = creatorBody,
                        expectedEd25519Pub = null
                    )
                    creatorTrust = trustDao.getPeerTrust(welcome.creatorAccountId)
                }
            }
            if (!welcome.verifyCreatorSignature(creatorTrust?.pqcIdentityKeyPublic)) {
                return@withContext null
            }
            if (outerSenderCertificate.isNotEmpty()) {
                val creatorEdPub = creatorTrust?.identityKeyPublic
                    ?.takeIf { it.size == 32 }
                    ?: return@withContext null
                SealedSenderCertificateManager.verifyMandatoryHandshakeSenderCertificate(
                    context = context,
                    outerSenderCertificate = outerSenderCertificate,
                    innerSenderCertificate = ByteArray(0),
                    expectedSenderAccountId = welcome.creatorAccountId,
                    expectedSenderIdentityKeyPublic = creatorEdPub
                ) ?: return@withContext null
            }

            val spkRecord = prekeyDao.getActiveSignedPrekey() ?: return@withContext null
            val kyberSpkRecord = prekeyDao.getActiveKyberSignedPrekey() ?: return@withContext null

            val tree = TreeKemTree(welcome.totalLeaves)
            val myNodeIndex = TreeKemTree.leafToNodeIndex(welcome.myLeafIndex)

            val myDhKeyPair = Curve25519Engine.KeyPair(spkRecord.curve25519PublicKey, spkRecord.curve25519PrivateKey)
            val myKemKeyPair = MlKemEngine.KeyPair(kyberSpkRecord.kyberPublicKey, kyberSpkRecord.kyberPrivateKey)
            val myNodeHash = PqTreeKemEngine.computeNodeHash(myDhKeyPair.publicKey, myKemKeyPair.publicKey)

            tree.getNode(myNodeIndex).update(
                myDhKeyPair.publicKey,
                myDhKeyPair.privateKey,
                myKemKeyPair.publicKey,
                myKemKeyPair.privateKey,
                myNodeHash
            )

            val baseEpoch = PqTreeKemEngine.createGenesisEpoch(welcome.groupId)
            val treeKemEngine = PqTreeKemEngine()

            val groupCommit = GroupCommit(
                groupId = welcome.groupId,
                targetEpoch = 1L,
                senderLeafIndex = 0,
                copathEncapsulations = listOf(welcome.copathEncapsulation),
                confirmationTag = welcome.confirmationTag
            )

            val epoch1State = try {
                treeKemEngine.applyCommit(
                    tree = tree,
                    commit = groupCommit,
                    receiverLeafIndex = welcome.myLeafIndex,
                    currentEpoch = baseEpoch
                )
            } catch (_: Exception) {
                return@withContext null
            }

            // Persist Group Session in SQLCipher
            ratchetDao.saveSession(
                RatchetSessionRecord(
                    peerAccountId = welcome.groupId,
                    peerDeviceId = "squad-broadcast-sealed",
                    serializedSnapshot = epoch1State.serialize(),
                    updatedAt = System.currentTimeMillis()
                )
            )

            // Register Conversation in SQLCipher
            val now = System.currentTimeMillis()
            val existingConv = conversationDao.getConversation(welcome.groupId)
            val groupIsConfidential = welcome.policies?.isConfidential ?: existingConv?.isConfidential ?: false
            val record = ConversationRecord(
                conversationId = welcome.groupId,
                peerAccountId = welcome.groupId,
                peerUsername = existingConv?.peerUsername ?: "@${welcome.groupDisplayName.lowercase().replace(" ", "_")}",
                peerDisplayName = welcome.groupDisplayName,
                lastMessage = "Added by ${welcome.creatorDisplayName}",
                lastTimestamp = now,
                unreadCount = (existingConv?.unreadCount ?: 0) + 1,
                isPinned = existingConv?.isPinned ?: false,
                isMuted = existingConv?.isMuted ?: false,
                safetyNumber = calculateGroupFingerprint(welcome.groupId, welcome.confirmationTag),
                isVerified = true,
                disappearingSeconds = existingConv?.disappearingSeconds ?: 0L,
                isConfidential = groupIsConfidential
            )
            conversationDao.saveConversation(record)

            val groupDao = GroupDao(db)
            if (groupDao.getGroup(welcome.groupId) == null) {
                groupDao.saveGroup(
                    GroupRecord(
                        groupId = welcome.groupId,
                        groupName = welcome.groupDisplayName,
                        creatorAccountId = welcome.creatorAccountId,
                        currentEpoch = 1L,
                        treeKemRootFingerprint = calculateGroupFingerprint(welcome.groupId, welcome.confirmationTag),
                        createdAt = now,
                        updatedAt = now
                    )
                )
            }
            welcome.groupAvatarDescriptor?.let { avatarDesc ->
                AvatarSyncManager.applyVerifiedGroupAvatarDescriptor(
                    context = context,
                    senderAccountId = welcome.creatorAccountId,
                    descriptor = avatarDesc,
                    allowFromCreatorInWelcome = true
                )
            }

            // Persist Group Members
            if (welcome.roster.isNotEmpty()) {
                val memberRecords = welcome.roster.map { m ->
                    GroupMemberRecord(
                        groupId = welcome.groupId,
                        accountId = m.accountId,
                        displayName = m.displayName,
                        username = m.username,
                        role = m.role,
                        initials = m.initials,
                        avatarBgColor = m.avatarBgColor,
                        avatarTextColor = m.avatarTextColor,
                        joinedAt = now
                    )
                }
                groupMemberDao.saveMembers(memberRecords)
            }

            for (keyEntry in welcome.rosterKeys) {
                val cleanId = keyEntry.accountId.trim()
                if (cleanId.isNotBlank() &&
                    !cleanId.equals(myAccountId, ignoreCase = true) &&
                    keyEntry.ed25519PublicKey.size == 32 &&
                    trustDao.getPeerTrust(cleanId) == null
                ) {
                    trustDao.savePeerTrust(
                        PeerIdentityTrustRecord(
                            peerAccountId = cleanId,
                            peerDeviceId = null,
                            identityKeyPublic = keyEntry.ed25519PublicKey,
                            kyberIdentityKeyPublic = ByteArray(0),
                            masterRecoveryPublicKey = null,
                            continuityVerified = false,
                            keyChangedUnverified = false,
                            continuityNotice = null,
                            updatedAt = now,
                            pqcIdentityKeyPublic = keyEntry.pqcIdentityKeyPublic
                        )
                    )
                }
            }

            // Persist Group Policies
            val defaultPolicies = (welcome.policies ?: GroupPolicyRecord(groupId = welcome.groupId))
                .copy(groupId = welcome.groupId, isConfidential = groupIsConfidential)
            groupPolicyDao.savePolicies(defaultPolicies)

            // Insert Initial Welcome Message
            val msgId = UUID.randomUUID().toString()
            val welcomeText = "Joined group \"${welcome.groupDisplayName}\"."
            val creatorUsername = welcome.roster.firstOrNull {
                it.accountId.equals(welcome.creatorAccountId, ignoreCase = true)
            }?.username.orEmpty()
            val sysMsg = MessageRecord(
                messageId = msgId,
                conversationId = welcome.groupId,
                senderAccountId = welcome.creatorAccountId,
                recipientAccountId = myAccountId,
                content = welcomeText,
                timestamp = now,
                status = "DELIVERED",
                isOutgoing = false,
                sequenceNumber = sequenceNumber,
                senderDisplayName = welcome.creatorDisplayName,
                senderUsername = creatorUsername.ifBlank { null }
            )
            messageDao.insertMessage(sysMsg)

            PushNotificationCoordinator.onIncomingChatMessage(
                context = context,
                conversationId = welcome.groupId,
                peerAccountId = welcome.groupId,
                senderDisplayName = welcome.creatorDisplayName,
                conversationTitle = welcome.groupDisplayName,
                messageText = welcomeText,
                isGroup = true,
                timestampMs = now,
                forceHidePreview = groupIsConfidential
            )

            ChatMessage(
                id = msgId,
                text = welcomeText,
                senderName = creatorUsername.ifBlank { welcome.creatorDisplayName },
                isFromMe = false,
                timestamp = formatTime(now),
                timestampMillis = now,
                status = "DELIVERED",
                isDelivered = true,
                isRead = false,
                isEncrypted = true,
                senderDisplayName = welcome.creatorDisplayName,
                senderAccountId = welcome.creatorAccountId,
                senderUsername = creatorUsername
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Authenticates and persists an inbound TreeKEM group message payload.
     * Verifies [GroupSenderEnvelope] Ed25519 / Sealed Sender Certificate signatures inside
     * the encrypted group frame, updates local group member metadata, and preserves
     * backwards compatibility with unattributed legacy frames.
     */
    private data class GroupInboundOutcome(
        val message: ChatMessage?,
        val shouldAck: Boolean
    )

    private suspend fun processDecryptedGroupInboundMessage(
        context: Context,
        db: net.zetetic.database.sqlcipher.SQLiteDatabase,
        conversationId: String,
        groupDisplayName: String,
        epochState: GroupEpochState,
        decryptedBytes: ByteArray,
        sequenceNumber: Long,
        msgId: String,
        myAccountId: String,
        cachedJwks: JwksResponse?
    ): GroupInboundOutcome {
        val messageDao = MessageDao(db)
        if (messageDao.getMessageById(msgId) != null) return GroupInboundOutcome(null, shouldAck = false)

        val conversationDao = ConversationDao(db)
        val groupMemberDao = GroupMemberDao(db)
        val trustDao = PeerIdentityTrustDao(db)
        val roster = groupMemberDao.getMembersForGroup(conversationId)
        val rosterIds = roster.map { it.accountId }.toSet()

        val hasEnvelope = GroupSenderEnvelope.isEnvelope(decryptedBytes)
        if (!hasEnvelope) {
            return GroupInboundOutcome(null, shouldAck = false)
        }

        var activeJwks = cachedJwks
        var verified = GroupSenderEnvelope.openAndVerify(
            context = context,
            groupId = epochState.groupId,
            epoch = epochState.epoch,
            sequenceNumber = sequenceNumber,
            decryptedBytes = decryptedBytes,
            trustedPeerKeyLookup = { peerId -> trustDao.getPeerTrust(peerId)?.identityKeyPublic },
            trustedPeerPqcKeyLookup = { peerId -> trustDao.getPeerTrust(peerId)?.pqcIdentityKeyPublic },
            jwks = activeJwks,
            groupRosterAccountIds = rosterIds
        )

        if (verified == null || !verified.isSignatureVerified) {
            val candidateId = GroupSenderEnvelope.peekUnverifiedSenderAccountId(decryptedBytes)
            val allowedCandidate = candidateId != null &&
                !isBlockedPeerOrUsername(db, candidateId) &&
                (rosterIds.isEmpty() || rosterIds.any { it.equals(candidateId, ignoreCase = true) })
            if (allowedCandidate && NetworkModule.isOnline(context)) {
                val candidateTrust = trustDao.getPeerTrust(candidateId!!)
                if (candidateTrust == null || candidateTrust.pqcIdentityKeyPublic == null) {
                    val bundleResp = try {
                        NetworkModule.getIdentityApiService(context).getRecipientPrekeyBundles(candidateId)
                    } catch (_: Exception) { null }
                    val bundleBody = if (bundleResp?.isSuccessful == true) bundleResp.body() else null
                    if (bundleBody != null) {
                        val myKeys = IdentityKeyDao(db).getIdentityKeys()
                        PeerTrustCoordinator.evaluateAndUpdatePeerBundles(
                            db = db,
                            myAccountId = myAccountId,
                            myKeys = myKeys,
                            response = bundleBody,
                            expectedEd25519Pub = null
                        )
                    }
                }
                if (activeJwks == null) {
                    activeJwks = SealedSenderCertificateManager.refreshCachedJwksIfNeeded(context)
                }
                verified = GroupSenderEnvelope.openAndVerify(
                    context = context,
                    groupId = epochState.groupId,
                    epoch = epochState.epoch,
                    sequenceNumber = sequenceNumber,
                    decryptedBytes = decryptedBytes,
                    trustedPeerKeyLookup = { peerId -> trustDao.getPeerTrust(peerId)?.identityKeyPublic },
                    trustedPeerPqcKeyLookup = { peerId -> trustDao.getPeerTrust(peerId)?.pqcIdentityKeyPublic },
                    jwks = activeJwks,
                    groupRosterAccountIds = rosterIds
                )
            }
        }

        if (verified == null || !verified.isSignatureVerified) {
            return GroupInboundOutcome(null, shouldAck = false)
        }

        val contentText = String(verified.contentBytes, StandardCharsets.UTF_8)
        val storedSenderAccountId = verified.senderAccountId
        val storedSenderDisplayName = verified.senderDisplayName.ifBlank { null }
        val storedSenderUsername = verified.senderUsername.ifBlank { null }
        val uiSenderName = verified.senderUsername.ifBlank {
            verified.senderDisplayName.ifBlank { verified.senderAccountId }
        }

        if (
            verified.senderAccountId.isNotBlank() &&
            !verified.senderAccountId.equals(conversationId, ignoreCase = true) &&
            !verified.senderAccountId.equals(myAccountId, ignoreCase = true)
        ) {
            val existingMember = roster.firstOrNull {
                it.accountId.equals(verified.senderAccountId, ignoreCase = true)
            }
            val newName = verified.senderDisplayName.ifBlank { existingMember?.displayName ?: verified.senderAccountId }
            val newHandle = verified.senderUsername.ifBlank { existingMember?.username ?: "" }
            if (existingMember == null && roster.isEmpty()) {
                val initials = newName.trim().split(Regex("\\s+")).take(2)
                    .mapNotNull { it.firstOrNull()?.uppercaseChar() }
                    .joinToString("")
                    .ifBlank { verified.senderAccountId.take(2).uppercase() }
                groupMemberDao.saveMember(
                    GroupMemberRecord(
                        groupId = conversationId,
                        accountId = verified.senderAccountId,
                        displayName = newName,
                        username = newHandle,
                        role = "MEMBER",
                        initials = initials
                    )
                )
            } else if (existingMember != null &&
                (existingMember.displayName != newName || (newHandle.isNotBlank() && existingMember.username != newHandle))
            ) {
                groupMemberDao.saveMember(
                    existingMember.copy(
                        displayName = newName,
                        username = newHandle.ifBlank { existingMember.username }
                    )
                )
            }
        }

        val blockedIdentifiers = messageDao.getBlockedIdentifiersSet()
        val senderIsBlocked = messageDao.isSenderInBlockedSet(
            blockedIdentifiers = blockedIdentifiers,
            senderAccountId = storedSenderAccountId,
            senderUsername = storedSenderUsername,
            isOutgoing = false
        )
        if (senderIsBlocked && BlockedGroupPolicyManager.getMode(context) == BlockedGroupMessageMode.STRICT_DROP) {
            return GroupInboundOutcome(null, shouldAck = true)
        }

        val now = System.currentTimeMillis()
        val unwrappedGroup = ConfidentialChatPolicy.unwrapInboundContent(contentText)
        val groupControl = unwrappedGroup.policyControl
        if (groupControl != null) {
            if (senderIsBlocked) {
                return GroupInboundOutcome(null, shouldAck = true)
            }
            val groupPolicyDao = GroupPolicyDao(db)
            val currentPolicies = groupPolicyDao.getPolicies(conversationId)
            val rolesByAccount = roster.associate { it.accountId to it.role }
            val senderCanManagePolicy = ConfidentialChatPolicy.canSenderManageGroupPolicy(
                rosterRolesByAccountId = rolesByAccount,
                senderAccountId = storedSenderAccountId
            )
            if (!senderCanManagePolicy) {
                return GroupInboundOutcome(null, shouldAck = true)
            }

            groupPolicyDao.savePolicies(currentPolicies.copy(isConfidential = groupControl.enabled, updatedAt = now))
            conversationDao.setConfidential(conversationId, groupControl.enabled)
            runCatching {
                ScheduledMessageRepository.getInstance().onConfidentialPolicyUpdated(
                    context = context,
                    db = db,
                    conversationId = conversationId,
                    isConfidential = groupControl.enabled
                )
            }
            val actorLabel = storedSenderUsername?.takeIf { it.isNotBlank() }
                ?: storedSenderDisplayName?.takeIf { it.isNotBlank() }
                ?: uiSenderName
            val noticeText = ConfidentialChatPolicy.formatSystemNotice(
                isEnabled = groupControl.enabled,
                isFromSelf = false,
                actorLabel = actorLabel
            )
            val sysRecord = MessageRecord(
                messageId = msgId,
                conversationId = conversationId,
                senderAccountId = "SYSTEM",
                recipientAccountId = myAccountId,
                content = noticeText,
                timestamp = now,
                status = "DELIVERED",
                isOutgoing = false,
                sequenceNumber = sequenceNumber,
                messageType = "SYSTEM",
                isConfidential = false
            )
            messageDao.insertMessage(sysRecord)
            conversationDao.updateLastMessage(conversationId, noticeText, now, incrementUnread = false)
            return GroupInboundOutcome(
                message = ChatMessage(
                    id = msgId,
                    text = noticeText,
                    senderName = "System",
                    isFromMe = false,
                    timestamp = formatTime(now),
                    timestampMillis = now,
                    status = "DELIVERED",
                    messageType = "SYSTEM"
                ),
                shouldAck = true
            )
        }

        val cleanGroupContent = unwrappedGroup.cleanContent
        if (PollWireCodec.isPollControlPacket(cleanGroupContent)) {
            PollRepository.getInstance().handleInboundControlPacketInDb(
                db = db,
                conversationId = conversationId,
                authenticatedSenderId = storedSenderAccountId,
                rawControlContent = cleanGroupContent,
                isGroup = true,
                senderIsBlocked = senderIsBlocked,
                nowMs = now
            )
            return GroupInboundOutcome(message = null, shouldAck = true)
        }

        val groupMediaProvenance = SovereignChunkCrypto.verifyMediaDescriptorProvenance(
            context = context,
            db = db,
            expectedSenderAccountId = storedSenderAccountId,
            rawText = cleanGroupContent,
            checkAntiDowngradePin = true
        )
        if (!groupMediaProvenance.accepted) {
            return GroupInboundOutcome(message = null, shouldAck = true)
        }
        val groupLocked = conversationDao.isConfidential(conversationId) ||
            GroupPolicyDao(db).getPolicies(conversationId).isConfidential
        val msgIsConfidential = unwrappedGroup.isTaggedConfidential || groupLocked
        val decodedGroupPoll = PollWireCodec.decodePoll(cleanGroupContent)
        val groupMessageType = if (decodedGroupPoll != null) "POLL" else "TEXT"
        val groupPollPinned = decodedGroupPoll?.autoPin == true && !senderIsBlocked
        val isSelfSender = storedSenderAccountId.equals(myAccountId, ignoreCase = true)
        val decodedMentions = if (decodedGroupPoll == null) {
            LithoqRichTextCodec.decode(cleanGroupContent).mentions
        } else {
            emptyList()
        }
        val viewerUsername = SessionManager.getInstance(context).getUsername()
        val viewerRole = roster.firstOrNull { it.accountId.equals(myAccountId, ignoreCase = true) }?.role
            ?: if (GroupDao(db).getGroup(conversationId)?.creatorAccountId
                    ?.equals(myAccountId, ignoreCase = true) == true
            ) {
                "OWNER"
            } else {
                null
            }
        val mentionsViewer = !senderIsBlocked &&
            !isSelfSender &&
            !PollWireCodec.isPollMessage(cleanGroupContent) &&
            LithoqMentionMatcher.doesMentionTargetViewer(
                mentions = decodedMentions,
                viewerAccountId = myAccountId,
                viewerUsername = viewerUsername,
                viewerGroupRole = viewerRole,
                isGroup = true,
                isOutgoing = isSelfSender
            )

        val persistedStatus = if (senderIsBlocked) "QUARANTINED" else "DELIVERED"
        val record = MessageRecord(
            messageId = msgId,
            conversationId = conversationId,
            senderAccountId = storedSenderAccountId,
            recipientAccountId = myAccountId,
            content = cleanGroupContent,
            timestamp = now,
            status = persistedStatus,
            isOutgoing = false,
            sequenceNumber = sequenceNumber,
            isPinned = groupPollPinned,
            messageType = groupMessageType,
            senderDisplayName = storedSenderDisplayName,
            senderUsername = storedSenderUsername,
            isConfidential = msgIsConfidential,
            mentionsMe = mentionsViewer
        )
        messageDao.insertMessage(record)
        if (decodedGroupPoll != null) {
            PollRepository.getInstance().persistPollRecordInDb(
                db = db,
                conversationId = conversationId,
                messageId = msgId,
                authenticatedSenderId = storedSenderAccountId,
                isGroup = true,
                senderIsBlocked = senderIsBlocked,
                payload = decodedGroupPoll,
                fallbackTimestampMs = now
            )
        }

        if (!senderIsBlocked) {
            conversationDao.updateLastMessage(
                conversationId = conversationId,
                lastMessage = cleanGroupContent,
                timestamp = now,
                incrementUnread = true,
                incrementMention = mentionsViewer
            )
            PushNotificationCoordinator.onIncomingChatMessage(
                context = context,
                conversationId = conversationId,
                peerAccountId = conversationId,
                senderDisplayName = storedSenderDisplayName ?: storedSenderUsername ?: groupDisplayName.ifBlank { conversationId },
                conversationTitle = groupDisplayName.ifBlank { conversationId },
                messageText = cleanGroupContent,
                isGroup = true,
                timestampMs = now,
                forceHidePreview = msgIsConfidential || PollWireCodec.shouldRedactOutsideChat(cleanGroupContent),
                mentionsViewer = mentionsViewer
            )
        } else {
            val currentConv = conversationDao.getConversation(conversationId)
            if (currentConv != null && currentConv.lastMessage.isBlank()) {
                conversationDao.updateLastMessage(
                    conversationId = conversationId,
                    lastMessage = "Group activity",
                    timestamp = currentConv.lastTimestamp.takeIf { it > 0L } ?: now,
                    incrementUnread = false
                )
            }
        }

        return GroupInboundOutcome(
            message = ChatMessage(
                id = msgId,
                text = cleanGroupContent,
                senderName = uiSenderName,
                isFromMe = false,
                timestamp = formatTime(now),
                timestampMillis = now,
                status = persistedStatus,
                isDelivered = true,
                isRead = senderIsBlocked,
                isEncrypted = true,
                isPinned = groupPollPinned,
                messageType = groupMessageType,
                senderDisplayName = storedSenderDisplayName,
                senderAccountId = storedSenderAccountId,
                senderUsername = storedSenderUsername.orEmpty(),
                isConfidential = msgIsConfidential,
                mentionsMe = mentionsViewer
            ),
            shouldAck = true
        )
    }

    /**
     * Listens for real-time incoming 4KB binary frames pushed over WebSocket.
     */
    fun observeRealtimeMessages(context: Context): Flow<ChatMessage> = flow {
        val wsClient = NetworkModule.getMessageWebSocketClient(context)
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val messageDao = MessageDao(db)
        val conversationDao = ConversationDao(db)
        val ratchetDao = RatchetSessionDao(db)
        val sessionManager = SessionManager.getInstance(context)
        val myAccountId = sessionManager.getAccountId() ?: "my_account"
        runCatching { SealedSenderCertificateManager.refreshCachedJwksIfNeeded(context) }

        wsClient.incomingFrames.collect { rawFrame ->
            val unwrapped = unwrapInboundFrame(db, rawFrame) ?: return@collect
            val frame = unwrapped.effectiveFrame
            if (frame.frameType == FrameType.PROFILE_KEY_SYNC || frame.frameType == FrameType.GROUP_META_UPDATE) {
                handleInboundSealedAvatarFrame(
                    context = context,
                    frameType = frame.frameType,
                    payload = frame.payload,
                    senderCertificate = unwrapped.senderCertificate
                )
            } else if (frame.frameType == FrameType.GROUP_WELCOME) {
                try {
                    val chatMsg = processInboundGroupWelcome(
                        context = context,
                        payload = frame.payload,
                        sequenceNumber = frame.sequenceNumber,
                        blindedMailboxId = frame.blindedMailboxId,
                        outerSenderCertificate = unwrapped.senderCertificate
                    )
                    if (chatMsg != null) {
                        val ackFrame = CryptoFramePadder.packFrame(
                            type = FrameType.DELIVERY_ACK,
                            sequenceNumber = 0L,
                            timestampMillis = quantizedTimestampMillis(),
                            blindedMailboxId = frame.blindedMailboxId,
                            payload = chatMsg.id.toByteArray(StandardCharsets.UTF_8)
                        )
                        wsClient.sendFrame(ackFrame)
                        emit(chatMsg)
                    }
                } catch (_: Exception) {}
            } else if (frame.frameType == FrameType.KEY_EXCHANGE_INIT) {
                try {
                    val chatMsg = processInboundHandshake(
                        context = context,
                        payload = frame.payload,
                        sequenceNumber = frame.sequenceNumber,
                        blindedMailboxId = frame.blindedMailboxId,
                        outerSenderCertificate = unwrapped.senderCertificate
                    )
                    if (chatMsg != null) {
                        val ackFrame = CryptoFramePadder.packFrame(
                            type = FrameType.DELIVERY_ACK,
                            sequenceNumber = 0L,
                            timestampMillis = quantizedTimestampMillis(),
                            blindedMailboxId = frame.blindedMailboxId,
                            payload = chatMsg.id.toByteArray(StandardCharsets.UTF_8)
                        )
                        wsClient.sendFrame(ackFrame)
                        emit(chatMsg)
                    }
                } catch (_: Exception) {}
            } else if (frame.frameType == FrameType.CHAT_MESSAGE) {
                try {
                    val conversations = conversationDao.getAllConversations()

                    for (conv in conversations) {
                        val peerAccountId = conv.peerAccountId
                        val isGroup = conv.conversationId.startsWith("group_") || peerAccountId.startsWith("group_")
                        val sessionRecord = ratchetDao.getSession(peerAccountId) ?: continue

                        if (isGroup) {
                            try {
                                val epochState = GroupEpochState.deserialize(sessionRecord.serializedSnapshot)
                                val treeKemEngine = PqTreeKemEngine()
                                val plaintext = treeKemEngine.decryptGroupMessage(epochState, frame.payload, frame.sequenceNumber)
                                val cachedJwks = if (GroupSenderEnvelope.isEnvelope(plaintext)) {
                                    SealedSenderCertificateManager.refreshCachedJwksIfNeeded(context)
                                } else {
                                    null
                                }
                                val msgId = UUID.randomUUID().toString()
                                val outcome = processDecryptedGroupInboundMessage(
                                    context = context,
                                    db = db,
                                    conversationId = conv.conversationId,
                                    groupDisplayName = conv.peerDisplayName.ifBlank { peerAccountId },
                                    epochState = epochState,
                                    decryptedBytes = plaintext,
                                    sequenceNumber = frame.sequenceNumber,
                                    msgId = msgId,
                                    myAccountId = myAccountId,
                                    cachedJwks = cachedJwks
                                )
                                if (outcome.shouldAck) {
                                    val ackFrame = CryptoFramePadder.packFrame(
                                        type = FrameType.DELIVERY_ACK,
                                        sequenceNumber = frame.sequenceNumber,
                                        timestampMillis = System.currentTimeMillis(),
                                        blindedMailboxId = frame.blindedMailboxId,
                                        payload = msgId.toByteArray(StandardCharsets.UTF_8)
                                    )
                                    wsClient.sendFrame(ackFrame)
                                    if (outcome.message != null) {
                                        emit(outcome.message)
                                    }
                                    break
                                }
                            } catch (_: Exception) {
                                continue
                            }
                        } else {
                            val ratchetMsg = try {
                                PqDoubleRatchetMessage.deserialize(frame.payload)
                            } catch (_: Exception) { continue }

                            val snapshot = try {
                                PqDoubleRatchet.RatchetStateSnapshot.deserialize(sessionRecord.serializedSnapshot)
                            } catch (_: Exception) { continue }

                            val ratchet = PqDoubleRatchet.fromSnapshot(snapshot)
                            val decResult = try {
                                ratchet.ratchetDecryptWithMac(ratchetMsg)
                            } catch (_: Exception) {
                                // Ratchet tag authentication failed with this peer, try next conversation
                                continue
                            }

                            val (decryptedText, _) = decodeAndAuditInboundPayload(context, decResult.plaintext, peerAccountId)
                            val now = System.currentTimeMillis()
                            val msgId = UUID.randomUUID().toString()

                            if (isBlockedPeerOrUsername(db, peerAccountId)) {
                                // Advance Double Ratchet state silently and acknowledge server mailbox,
                                // but drop the message locally with zero persistence or notification.
                                val updatedSnapshot = ratchet.exportState().serialize()
                                ratchetDao.saveSession(
                                    RatchetSessionRecord(
                                        peerAccountId = peerAccountId,
                                        peerDeviceId = sessionRecord.peerDeviceId,
                                        serializedSnapshot = updatedSnapshot,
                                        updatedAt = now
                                    )
                                )
                                val ackFrame = CryptoFramePadder.packFrame(
                                    type = FrameType.DELIVERY_ACK,
                                    sequenceNumber = 0L,
                                    timestampMillis = quantizedTimestampMillis(),
                                    blindedMailboxId = frame.blindedMailboxId,
                                    payload = msgId.toByteArray(StandardCharsets.UTF_8)
                                )
                                wsClient.sendFrame(ackFrame)
                                break
                            }

                            val inboundChatMsg = persistUnwrappedDirectInbound(
                                context = context,
                                db = db,
                                conversationId = conv.conversationId,
                                peerAccountId = peerAccountId,
                                myAccountId = myAccountId,
                                msgId = msgId,
                                senderDisplayName = conv.peerDisplayName.ifBlank { peerAccountId },
                                rawDecryptedText = decryptedText,
                                sequenceNumber = frame.sequenceNumber,
                                now = now,
                                existingConv = conv
                            )

                            // Save updated ratchet snapshot
                            val updatedSnapshot = ratchet.exportState().serialize()
                            ratchetDao.saveSession(
                                RatchetSessionRecord(
                                    peerAccountId = peerAccountId,
                                    peerDeviceId = sessionRecord.peerDeviceId,
                                    serializedSnapshot = updatedSnapshot,
                                    updatedAt = now
                                )
                            )

                            // Send pop-and-shred delivery ACK frame back over socket
                            val ackFrame = CryptoFramePadder.packFrame(
                                type = FrameType.DELIVERY_ACK,
                                sequenceNumber = 0L,
                                timestampMillis = quantizedTimestampMillis(),
                                blindedMailboxId = frame.blindedMailboxId,
                                payload = msgId.toByteArray(StandardCharsets.UTF_8)
                            )
                            wsClient.sendFrame(ackFrame)

                            // OTR Plausible Deniability: Disclose expired MAC key without exposing sender/recipient device IDs
                            try {
                                val myMailboxHex = BlindMailboxManager.toHex(frame.blindedMailboxId)
                                val receiptReq = DeliveryReceiptRequest(
                                    frameId = msgId,
                                    sequenceNumber = 0L,
                                    status = "DELIVERED",
                                    recipientDeviceId = null,
                                    originalSenderDeviceId = null,
                                    blindedMailboxIdHex = myMailboxHex,
                                    disclosedMacKeyBase64 = decResult.disclosedMacKeyBase64
                                )
                                getMessagingService(context).submitDeliveryReceipt(receiptReq)
                            } catch (_: Exception) {}

                            if (inboundChatMsg != null) {
                                emit(inboundChatMsg)
                            }
                            break
                        }
                    }
                } catch (_: Exception) {
                    // Ignore decryption failures / malformed frames
                }
            } else if (frame.frameType == FrameType.DELIVERY_ACK) {
                try {
                    val ackText = String(frame.payload, StandardCharsets.UTF_8).trim()
                    if (ackText.startsWith("{")) {
                        // Real-time server forwarded delivery receipt: {"frameId":"UUID","seq":1,"status":"DELIVERED"|"READ"}
                        val frameId = ackText.substringAfter("\"frameId\":\"", "").substringBefore("\"")
                        val status = ackText.substringAfter("\"status\":\"", "DELIVERED").substringBefore("\"")
                        if (frameId.isNotBlank()) {
                            messageDao.updateStatus(frameId, status)
                            emit(
                                ChatMessage(
                                    id = frameId,
                                    text = "",
                                    senderName = "",
                                    isFromMe = true,
                                    timestamp = "",
                                    status = status,
                                    isDelivered = true,
                                    isRead = (status == "READ"),
                                    isEncrypted = true
                                )
                            )
                        }
                    } else if (ackText.isNotBlank()) {
                        messageDao.updateStatus(ackText, "DELIVERED")
                        emit(
                            ChatMessage(
                                id = ackText,
                                text = "",
                                senderName = "",
                                isFromMe = true,
                                timestamp = "",
                                status = "DELIVERED",
                                isDelivered = true,
                                isRead = false,
                                isEncrypted = true
                            )
                        )
                    }
                } catch (_: Exception) {}
            }
        }
    }

    /**
     * Polls the blind mailbox dead-drop for incoming messages and decrypts them.
     */
    suspend fun pollInboundMessages(
        context: Context,
        peerAccountId: String,
        conversationId: String
    ): List<ChatMessage> = withContext(Dispatchers.IO) {
        val newMessages = mutableListOf<ChatMessage>()
        try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val messageDao = MessageDao(db)
            val conversationDao = ConversationDao(db)
            val ratchetDao = RatchetSessionDao(db)

            val sessionManager = SessionManager.getInstance(context)
            val myAccountId = sessionManager.getAccountId() ?: "my_account"
            runCatching { SealedSenderCertificateManager.refreshCachedJwksIfNeeded(context) }

            val isGroup = conversationId.startsWith("group_") || peerAccountId.startsWith("group_")
            if (isGroup) {
                val sessionRecord = ratchetDao.getSession(peerAccountId) ?: return@withContext emptyList()
                val epochState = GroupEpochState.deserialize(sessionRecord.serializedSnapshot)
                val treeKemEngine = PqTreeKemEngine()

                val groupMailboxHex = BlindMailboxManager.deriveGroupMailboxIdHex(
                    epochState.groupRendezvousSeed,
                    epochState.epoch,
                    epochState.messageCounter
                )

                val pollResp = getMessagingService(context).pollMailbox(groupMailboxHex)
                if (pollResp.isSuccessful && pollResp.body() != null) {
                    val frames = pollResp.body()!!.frames
                    val convRecord = conversationDao.getConversation(conversationId)
                    val groupDisplayName = convRecord?.peerDisplayName?.ifBlank { peerAccountId } ?: peerAccountId
                    var cachedJwks: JwksResponse? = null
                    var fetchedJwks = false
                    for (transitFrame in frames) {
                        try {
                            val rawFrameBytes = Base64.getDecoder().decode(transitFrame.encryptedFrameBase64)
                            val plaintextBytes = treeKemEngine.decryptGroupMessage(epochState, rawFrameBytes, transitFrame.frameSequence)
                            if (!fetchedJwks && GroupSenderEnvelope.isEnvelope(plaintextBytes)) {
                                fetchedJwks = true
                                cachedJwks = SealedSenderCertificateManager.refreshCachedJwksIfNeeded(context)
                            }
                            val outcome = processDecryptedGroupInboundMessage(
                                context = context,
                                db = db,
                                conversationId = conversationId,
                                groupDisplayName = groupDisplayName,
                                epochState = epochState,
                                decryptedBytes = plaintextBytes,
                                sequenceNumber = transitFrame.frameSequence,
                                msgId = transitFrame.frameId,
                                myAccountId = myAccountId,
                                cachedJwks = cachedJwks
                            )
                            if (outcome.message != null) {
                                newMessages.add(outcome.message)
                            }
                            try {
                                getMessagingService(context).acknowledgeDelivery(transitFrame.frameId)
                            } catch (_: Exception) {}
                        } catch (_: Exception) {}
                    }
                }
                return@withContext newMessages
            }

            val epochHour = BlindMailboxManager.currentEpochHour()
            // Compute our incoming mailbox hash
            val myMailboxBytes = BlindMailboxManager.computeMailboxId(myAccountId.toByteArray(StandardCharsets.UTF_8), epochHour)
            val myMailboxHex = BlindMailboxManager.toHex(myMailboxBytes)

            val pollResp = getMessagingService(context).pollMailbox(myMailboxHex)
            if (!pollResp.isSuccessful || pollResp.body() == null) {
                return@withContext emptyList()
            }

            val frames = pollResp.body()!!.frames

            for (transitFrame in frames) {
                val rawFrameBytes = Base64.getDecoder().decode(transitFrame.encryptedFrameBase64)
                val rawUnpacked = try {
                    CryptoFramePadder.unpackFrame(rawFrameBytes)
                } catch (_: Exception) { continue }

                val unwrapped = unwrapInboundFrame(db, rawUnpacked) ?: continue
                val unpacked = unwrapped.effectiveFrame

                if (unpacked.frameType == FrameType.PROFILE_KEY_SYNC || unpacked.frameType == FrameType.GROUP_META_UPDATE) {
                    handleInboundSealedAvatarFrame(
                        context = context,
                        frameType = unpacked.frameType,
                        payload = unpacked.payload,
                        senderCertificate = unwrapped.senderCertificate
                    )
                    try {
                        getMessagingService(context).acknowledgeDelivery(transitFrame.frameId)
                    } catch (_: Exception) {}
                } else if (unpacked.frameType == FrameType.GROUP_WELCOME) {
                    val chatMsg = processInboundGroupWelcome(
                        context = context,
                        payload = unpacked.payload,
                        sequenceNumber = unpacked.sequenceNumber.takeIf { it > 0L } ?: transitFrame.frameSequence,
                        blindedMailboxId = unpacked.blindedMailboxId,
                        outerSenderCertificate = unwrapped.senderCertificate
                    )
                    if (chatMsg != null) {
                        newMessages.add(chatMsg)
                        try {
                            getMessagingService(context).acknowledgeDelivery(transitFrame.frameId)
                        } catch (_: Exception) {}
                    }
                } else if (unpacked.frameType == FrameType.KEY_EXCHANGE_INIT) {
                    val chatMsg = processInboundHandshake(
                        context = context,
                        payload = unpacked.payload,
                        sequenceNumber = unpacked.sequenceNumber.takeIf { it > 0L } ?: transitFrame.frameSequence,
                        blindedMailboxId = unpacked.blindedMailboxId,
                        expectedPeerAccountId = peerAccountId,
                        outerSenderCertificate = unwrapped.senderCertificate
                    )
                    if (chatMsg != null) {
                        newMessages.add(chatMsg)
                        try {
                            getMessagingService(context).acknowledgeDelivery(transitFrame.frameId)
                        } catch (_: Exception) {}
                    }
                } else if (unpacked.frameType == FrameType.CHAT_MESSAGE) {
                    if (isBlockedPeerOrUsername(db, peerAccountId)) {
                        try {
                            getMessagingService(context).acknowledgeDelivery(transitFrame.frameId)
                        } catch (_: Exception) {}
                        continue
                    }
                    val sessionRecord = ratchetDao.getSession(peerAccountId) ?: continue
                    val snapshot = try {
                        PqDoubleRatchet.RatchetStateSnapshot.deserialize(sessionRecord.serializedSnapshot)
                    } catch (_: Exception) { continue }
                    val ratchet = PqDoubleRatchet.fromSnapshot(snapshot)

                    val ratchetMsg = try {
                        PqDoubleRatchetMessage.deserialize(unpacked.payload)
                    } catch (_: Exception) { continue }
                    val decResult = try {
                        ratchet.ratchetDecryptWithMac(ratchetMsg)
                    } catch (_: Exception) { continue }
                    val (decryptedText, _) = decodeAndAuditInboundPayload(context, decResult.plaintext, peerAccountId)

                    val now = System.currentTimeMillis()
                    val msgId = transitFrame.frameId

                    var convRecord = conversationDao.getConversation(conversationId)
                    if (convRecord == null && !conversationId.startsWith("group_")) {
                        convRecord = getOrCreateConversation(
                            context = context,
                            conversationId = conversationId,
                            peerAccountId = peerAccountId,
                            peerUsername = if (peerAccountId.startsWith("@")) peerAccountId else "@$peerAccountId",
                            peerDisplayName = peerAccountId.removePrefix("@")
                        )
                    }
                    val inboundChatMsg = persistUnwrappedDirectInbound(
                        context = context,
                        db = db,
                        conversationId = conversationId,
                        peerAccountId = peerAccountId,
                        myAccountId = myAccountId,
                        msgId = msgId,
                        senderDisplayName = convRecord?.peerDisplayName?.ifBlank { peerAccountId } ?: peerAccountId,
                        rawDecryptedText = decryptedText,
                        sequenceNumber = unpacked.sequenceNumber.takeIf { it > 0L } ?: transitFrame.frameSequence,
                        now = now,
                        existingConv = convRecord
                    )
                    if (inboundChatMsg != null) {
                        newMessages.add(inboundChatMsg)
                    }

                    // Pop-and-shred delivery ACK + OTR Plausible Deniability MAC disclosure (sealed metadata)
                    try {
                        val receiptReq = DeliveryReceiptRequest(
                            frameId = transitFrame.frameId,
                            sequenceNumber = 0L,
                            status = "DELIVERED",
                            recipientDeviceId = null,
                            originalSenderDeviceId = null,
                            blindedMailboxIdHex = myMailboxHex,
                            disclosedMacKeyBase64 = decResult.disclosedMacKeyBase64
                        )
                        getMessagingService(context).submitDeliveryReceipt(receiptReq)
                    } catch (_: Exception) {}

                    // Guarantee Pop-and-Shred physical destruction on server
                    try {
                        getMessagingService(context).acknowledgeDelivery(transitFrame.frameId)
                    } catch (_: Exception) {}

                    // Save updated ratchet state after processing inbound messages
                    val updatedSnapshotBytes = ratchet.exportState().serialize()
                    ratchetDao.saveSession(
                        RatchetSessionRecord(
                            peerAccountId = peerAccountId,
                            peerDeviceId = sessionRecord.peerDeviceId,
                            serializedSnapshot = updatedSnapshotBytes,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                }
            }
        } catch (_: Exception) {}

        newMessages
    }

    /**
     * Sovereign Push Engine: Batch Blind Sync (POST /api/v1/messages/sync/batch)
     * Performs a single-flight query across all conversation blind mailboxes,
     * discovering which ones have pending transit frames and fetching only those.
     */
    suspend fun executeBatchSync(context: Context): List<ChatMessage> = withContext(Dispatchers.IO) {
        val newMessages = mutableListOf<ChatMessage>()
        try {
            val sessionManager = SessionManager.getInstance(context)
            val myAccountId = sessionManager.getAccountId() ?: return@withContext emptyList()
            val epochHour = BlindMailboxManager.currentEpochHour()

            // 1. Compute personal blind dead-drop mailbox hash
            val myMailboxBytes = BlindMailboxManager.computeMailboxId(myAccountId.toByteArray(StandardCharsets.UTF_8), epochHour)
            val myMailboxHex = BlindMailboxManager.toHex(myMailboxBytes)

            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val conversationDao = ConversationDao(db)
            val ratchetDao = RatchetSessionDao(db)

            val mailboxesToQuery = mutableListOf<String>()
            val mailboxToConversationMap = mutableMapOf<String, String>()

            // Personal mailbox
            mailboxesToQuery.add(myMailboxHex)
            mailboxToConversationMap[myMailboxHex] = myAccountId

            // 2. Discover all active group squad mailbox hashes
            for ((groupMailboxHex, groupId) in collectActiveGroupMailboxHashes(conversationDao, ratchetDao, lookaheadCounters = 0)) {
                mailboxesToQuery.add(groupMailboxHex)
                mailboxToConversationMap[groupMailboxHex] = groupId
            }

            // 3. Dispatch Batch Sync Request
            val batchReq = BatchSyncRequest(blindedMailboxHashes = mailboxesToQuery)
            val resp = getMessagingService(context).batchSync(batchReq)
            if (!resp.isSuccessful || resp.body() == null) {
                return@withContext emptyList()
            }

            val syncResult = resp.body()!!
            for ((mailboxHex, status) in syncResult.mailboxStatuses) {
                if (status.hasPendingFrames && status.pendingCount > 0) {
                    val convId = mailboxToConversationMap[mailboxHex] ?: ""
                    val polled = if (convId.startsWith("group_")) {
                        pollInboundMessages(context, convId, convId)
                    } else {
                        pollInboundMessages(context, myAccountId, myAccountId)
                    }
                    newMessages.addAll(polled)
                }
            }
            if (newMessages.isNotEmpty()) {
                PushNotificationCoordinator.refreshMailboxWakeupsAsync(context)
            }
        } catch (_: Exception) {}
        newMessages
    }

    /**
     * Registers current and upcoming rolling blind-mailbox hashes (7-hour 1-on-1 window + active
     * group turns) anonymously against the device's opaque wakeup alias on :8082 so OS-killed
     * deliveries trigger high-priority FCM wakeups without exposing identities to :8082 or FCM.
     */
    suspend fun syncMailboxWakeups(context: Context, wakeupToken: String): Boolean = withContext(Dispatchers.IO) {
        val cleanToken = wakeupToken.trim()
        if (cleanToken.isBlank()) return@withContext false
        try {
            val sessionManager = SessionManager.getInstance(context)
            val myAccountId = sessionManager.getAccountId()?.trim()?.takeIf { it.isNotBlank() }
                ?: return@withContext false
            val epochHour = BlindMailboxManager.currentEpochHour()
            val mailboxHashes = LinkedHashSet<String>()

            // Register current hour + next 6 hours (7h window overlaps 6h OS JobScheduler refresh)
            val accountBytes = myAccountId.toByteArray(StandardCharsets.UTF_8)
            for (hourOffset in 0L..6L) {
                val hashBytes = BlindMailboxManager.computeMailboxId(accountBytes, epochHour + hourOffset)
                mailboxHashes.add(BlindMailboxManager.toHex(hashBytes))
            }

            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val groupHashes = collectActiveGroupMailboxHashes(
                conversationDao = ConversationDao(db),
                ratchetDao = RatchetSessionDao(db),
                lookaheadCounters = 2
            )
            for ((groupMailboxHex, _) in groupHashes) {
                if (mailboxHashes.size >= 64) break
                mailboxHashes.add(groupMailboxHex)
            }

            if (mailboxHashes.isEmpty()) return@withContext false
            val response = getAnonymousMessagingService(context).subscribeMailboxWakeups(
                WakeupSubscriptionRequest(
                    wakeupToken = cleanToken,
                    blindedMailboxHashes = mailboxHashes.toList().take(64)
                )
            )
            response.isSuccessful
        } catch (_: Exception) {
            false
        }
    }

    private fun collectActiveGroupMailboxHashes(
        conversationDao: ConversationDao,
        ratchetDao: RatchetSessionDao,
        lookaheadCounters: Int
    ): List<Pair<String, String>> {
        val pairs = mutableListOf<Pair<String, String>>()
        for (conv in conversationDao.getAllConversations()) {
            if (!conv.conversationId.startsWith("group_")) continue
            val sessionRecord = ratchetDao.getSession(conv.conversationId) ?: continue
            try {
                val epochState = GroupEpochState.deserialize(sessionRecord.serializedSnapshot)
                for (offset in 0..lookaheadCounters) {
                    val groupMailboxHex = BlindMailboxManager.deriveGroupMailboxIdHex(
                        epochState.groupRendezvousSeed,
                        epochState.epoch,
                        epochState.messageCounter + offset
                    )
                    pairs.add(groupMailboxHex to conv.conversationId)
                }
            } catch (_: Exception) {}
        }
        return pairs
    }

    /**
     * Marks all incoming messages in a conversation as READ, updates unread counts in SQLCipher,
     * and dispatches READ delivery receipts (POST /api/v1/receipts) to notify the sender.
     */
    suspend fun markConversationAsRead(
        context: Context,
        conversationId: String,
        peerAccountId: String
    ) = withContext(Dispatchers.IO) {
        try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val messageDao = MessageDao(db)
            val conversationDao = ConversationDao(db)

            val unreadIncoming = messageDao.getUnreadIncomingMessages(conversationId)
            if (unreadIncoming.isEmpty()) {
                conversationDao.markAsRead(conversationId)
                return@withContext
            }

            // 1. Update SQLCipher status
            messageDao.markAllIncomingAsRead(conversationId)
            conversationDao.markAsRead(conversationId)

            // 2. Dispatch READ receipts over HTTP /api/v1/receipts if online
            if (NetworkModule.isOnline(context)) {
                val sessionManager = SessionManager.getInstance(context)
                val sessionRecord = RatchetSessionDao(db).getSession(peerAccountId)
                val epochHour = BlindMailboxManager.currentEpochHour()
                val myMailboxBytes = BlindMailboxManager.computeMailboxId(
                    (sessionManager.getAccountId() ?: "my_account").toByteArray(StandardCharsets.UTF_8),
                    epochHour
                )
                val myMailboxHex = BlindMailboxManager.toHex(myMailboxBytes)

                for (msg in unreadIncoming) {
                    try {
                        val receiptReq = DeliveryReceiptRequest(
                            frameId = msg.messageId,
                            sequenceNumber = 0L,
                            status = "READ",
                            recipientDeviceId = null,
                            originalSenderDeviceId = null,
                            blindedMailboxIdHex = myMailboxHex,
                            disclosedMacKeyBase64 = null
                        )
                        getMessagingService(context).submitDeliveryReceipt(receiptReq)
                    } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}
    }

    /**
     * Initializes a Post-Quantum TreeKEM MLS Group (Squad) up to 64 members.
     * Computes Genesis Epoch and saves both the conversation and group ratchet session.
     */
    suspend fun createGroupSquad(
        context: Context,
        groupId: String,
        groupDisplayName: String,
        members: List<GroupMemberItem> = emptyList(),
        policies: GroupPolicyRecord? = null,
        groupAvatarCleanBytes: ByteArray? = null,
        groupAvatarRotateDays: Int = 0
    ): Result<ConversationRecord> = withContext(Dispatchers.IO) {
        var preparedGroupAvatar: SovereignAvatarCrypto.PreparedAvatarUpload? = null
        try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val conversationDao = ConversationDao(db)
            val ratchetDao = RatchetSessionDao(db)
            val groupMemberDao = GroupMemberDao(db)
            val groupPolicyDao = GroupPolicyDao(db)

            val normalizedGroupId = if (groupId.startsWith("group_")) groupId else "group_$groupId"

            val sessionManager = SessionManager.getInstance(context)
            val currentAccountId = sessionManager.getAccountId() ?: "local_user"
            val myDisplayName = AccountDao(db).getAccount()?.displayName ?: sessionManager.getUsername() ?: currentAccountId

            val avatarNow = System.currentTimeMillis()
            val safeRotateDays = AvatarSyncManager.normalizeRotateDays(groupAvatarRotateDays)
            val initialAvatarVersion = maxOf(1L, avatarNow)
            var groupAvatarLocalPath: String? = null
            if (groupAvatarCleanBytes != null && groupAvatarCleanBytes.isNotEmpty()) {
                val bmpCheck = ChatFileHelper.decodeVerifiedAvatarBytes(groupAvatarCleanBytes)
                    ?: throw IllegalArgumentException("Invalid or corrupt group icon payload.")
                bmpCheck.recycle()
                val creatorKeys = IdentityKeyDao(db).getIdentityKeys()
                    ?: throw IllegalStateException("Identity keys unavailable for group avatar signing.")
                val uploadBundle = SovereignAvatarCrypto.prepareUploadAndSign(
                    scope = SovereignAvatarCrypto.AvatarScope.GROUP,
                    targetId = normalizedGroupId,
                    signerAccountId = currentAccountId,
                    version = initialAvatarVersion,
                    cleanImageBytes = groupAvatarCleanBytes,
                    identityKeyRecord = creatorKeys
                )
                preparedGroupAvatar = uploadBundle
                val blindVoucher = SphinxFileTunnelClient.fetchUnlinkedBlindVoucher(context)
                SphinxFileTunnelClient.uploadAvatarOverOnionTunnel(
                    context = context,
                    blobId = uploadBundle.blobId,
                    cipherBytes524304 = uploadBundle.cipherBytes524304,
                    downloadAuthVerifierHex = uploadBundle.downloadAuthVerifierHex,
                    shredAuthVerifierHex = uploadBundle.shredAuthVerifierHex,
                    blindVoucher = blindVoucher,
                    ttlMinutes = AvatarSyncManager.DEFAULT_AVATAR_TTL_MINUTES
                )
                groupAvatarLocalPath = ChatFileHelper.persistVerifiedAvatarToCache(
                    context = context,
                    cacheKey = "group_$normalizedGroupId",
                    rawPlaintextBytes = groupAvatarCleanBytes
                )?.absolutePath
            }

            val prekeyDao = PrekeyDao(db)
            val spkRecord = prekeyDao.getActiveSignedPrekey()
            val kyberSpkRecord = prekeyDao.getActiveKyberSignedPrekey()

            val epochState: GroupEpochState

            if (members.size > 1) {
                if (spkRecord == null || kyberSpkRecord == null) {
                    throw SecurityException("Local signed prekeys unavailable; refusing multi-member TreeKEM group creation.")
                }
                val defaultPolicies = policies ?: GroupPolicyRecord(groupId = normalizedGroupId)
                groupPolicyDao.savePolicies(defaultPolicies.copy(groupId = normalizedGroupId))

                val selfMember = members.firstOrNull {
                    it.id == "self" || it.id.equals(currentAccountId, ignoreCase = true)
                }
                val remoteMembers = members.filterNot {
                    it.id == "self" || it.id.equals(currentAccountId, ignoreCase = true)
                }
                val rosterForWelcome = buildRosterDtoList(members, currentAccountId)
                epochState = createTreeKemEpochAndDispatchWelcomes(
                    context = context,
                    db = db,
                    groupId = normalizedGroupId,
                    groupDisplayName = groupDisplayName,
                    creatorAccountId = currentAccountId,
                    creatorDisplayName = myDisplayName,
                    creatorDh = Curve25519Engine.KeyPair(spkRecord.curve25519PublicKey, spkRecord.curve25519PrivateKey),
                    creatorKem = MlKemEngine.KeyPair(kyberSpkRecord.kyberPublicKey, kyberSpkRecord.kyberPrivateKey),
                    remoteMembers = remoteMembers,
                    requiredRemoteIds = remoteMembers.map { it.id }.toSet(),
                    rosterDtoList = rosterForWelcome,
                    policies = defaultPolicies,
                    groupAvatarDescriptor = preparedGroupAvatar?.descriptor
                )
            } else {
                // Single-user squad or fallback
                epochState = PqTreeKemEngine.createGenesisEpoch(normalizedGroupId)
                val defaultPolicies = policies ?: GroupPolicyRecord(groupId = normalizedGroupId)
                groupPolicyDao.savePolicies(defaultPolicies.copy(groupId = normalizedGroupId))
            }

            // 6. Persist TreeKEM Group Session in SQLCipher
            ratchetDao.saveSession(
                RatchetSessionRecord(
                    peerAccountId = normalizedGroupId,
                    peerDeviceId = "squad-broadcast-sealed",
                    serializedSnapshot = epochState.serialize(),
                    updatedAt = System.currentTimeMillis()
                )
            )

            val groupTreeKemDao = GroupTreeKemDao(db)
            groupTreeKemDao.saveEpochSession(
                GroupTreeKemRecord(
                    groupId = normalizedGroupId,
                    epoch = epochState.epoch,
                    messageCounter = epochState.messageCounter,
                    groupRendezvousSeed = epochState.groupRendezvousSeed,
                    treeSnapshot = epochState.serialize(),
                    confirmationTag = epochState.confirmationTag,
                    updatedAt = System.currentTimeMillis()
                )
            )

            val nextAvatarRotationAt = if (safeRotateDays > 0 && preparedGroupAvatar != null) {
                avatarNow + safeRotateDays * 86_400_000L
            } else 0L
            val groupDao = GroupDao(db)
            groupDao.saveGroup(
                GroupRecord(
                    groupId = normalizedGroupId,
                    groupName = groupDisplayName,
                    groupAvatarUri = groupAvatarLocalPath,
                    creatorAccountId = currentAccountId,
                    currentEpoch = epochState.epoch,
                    treeKemRootFingerprint = calculateGroupFingerprint(normalizedGroupId, epochState.confirmationTag),
                    createdAt = avatarNow,
                    updatedAt = avatarNow,
                    groupAvatarBlobId = preparedGroupAvatar?.blobId,
                    groupAvatarVersion = if (preparedGroupAvatar != null) initialAvatarVersion else 0L,
                    groupAvatarRootKey = preparedGroupAvatar?.rootKey,
                    groupAvatarShredToken = preparedGroupAvatar?.ownerShredToken,
                    groupAvatarSha256 = preparedGroupAvatar?.ciphertextSha256Hex,
                    groupAvatarRotateDays = safeRotateDays,
                    groupAvatarNextRotationAt = nextAvatarRotationAt
                )
            )

            // 7. Register Conversation in SQLCipher
            val record = ConversationRecord(
                conversationId = normalizedGroupId,
                peerAccountId = normalizedGroupId,
                peerUsername = "@${groupDisplayName.lowercase().replace(" ", "_")}",
                peerDisplayName = groupDisplayName,
                lastMessage = "$myDisplayName created group \"$groupDisplayName\"",
                lastTimestamp = avatarNow,
                unreadCount = 0,
                isPinned = false,
                isMuted = false,
                safetyNumber = calculateGroupFingerprint(normalizedGroupId, epochState.confirmationTag),
                isVerified = true,
                peerAvatarBlobId = preparedGroupAvatar?.blobId,
                peerAvatarVersion = if (preparedGroupAvatar != null) initialAvatarVersion else 0L,
                peerAvatarRootKey = preparedGroupAvatar?.rootKey,
                peerAvatarLocalPath = groupAvatarLocalPath,
                peerAvatarSha256 = preparedGroupAvatar?.ciphertextSha256Hex
            )
            conversationDao.saveConversation(record)

            // Initial System Message in SQLCipher
            val messageDao = MessageDao(db)
            val sysMsgId = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            messageDao.insertMessage(
                MessageRecord(
                    messageId = sysMsgId,
                    conversationId = normalizedGroupId,
                    senderAccountId = currentAccountId,
                    recipientAccountId = normalizedGroupId,
                    content = "$myDisplayName created group \"$groupDisplayName\"",
                    timestamp = now,
                    status = "DELIVERED",
                    isOutgoing = true,
                    sequenceNumber = 0L,
                    senderDisplayName = myDisplayName,
                    messageType = "SYSTEM"
                )
            )

            // 8. Persist Group Members in SQLCipher
            if (members.isNotEmpty()) {
                val memberRecords = members.map { m ->
                    GroupMemberRecord(
                        groupId = normalizedGroupId,
                        accountId = m.id,
                        displayName = m.name,
                        username = m.username,
                        role = m.role.name,
                        initials = m.initials,
                        avatarBgColor = m.avatarBg.value.toLong(),
                        avatarTextColor = m.avatarColor.value.toLong(),
                        joinedAt = System.currentTimeMillis()
                    )
                }
                groupMemberDao.saveMembers(memberRecords)
            }

            PushNotificationCoordinator.refreshMailboxWakeupsAsync(context)
            Result.success(record)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            preparedGroupAvatar?.let {
                SecureZeroizer.wipe(it.cipherBytes524304)
                SecureZeroizer.wipe(it.rootKey)
                SecureZeroizer.wipe(it.descriptor.rootKey)
            }
        }
    }

    /**
     * Adds one or more new members to an existing group squad, updates SQLCipher roster,
     * refreshes the TreeKEM epoch across active members, and dispatches sealed GroupWelcome frames.
     */
    suspend fun addMembersToGroupSquad(
        context: Context,
        groupId: String,
        newMembers: List<GroupMemberItem>
    ): Result<List<GroupMemberItem>> = withContext(Dispatchers.IO) {
        try {
            val normalizedGroupId = if (groupId.startsWith("group_")) groupId else "group_$groupId"
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val groupDao = GroupDao(db)
            val groupMemberDao = GroupMemberDao(db)
            val groupPolicyDao = GroupPolicyDao(db)
            val ratchetDao = RatchetSessionDao(db)
            val treeKemDao = GroupTreeKemDao(db)
            val conversationDao = ConversationDao(db)
            val messageDao = MessageDao(db)
            val prekeyDao = PrekeyDao(db)

            val sessionManager = SessionManager.getInstance(context)
            val currentAccountId = sessionManager.getAccountId() ?: "local_user"
            val myDisplayName = AccountDao(db).getAccount()?.displayName
                ?: sessionManager.getUsername()
                ?: currentAccountId

            val existingGroup = groupDao.getGroup(normalizedGroupId)
            val existingConv = conversationDao.getConversation(normalizedGroupId)
            val groupDisplayName = existingGroup?.groupName
                ?: existingConv?.peerDisplayName
                ?: normalizedGroupId

            val existingMembers = getGroupMembers(context, normalizedGroupId)
            val policies = groupPolicyDao.getPolicies(normalizedGroupId)

            val selfMember = existingMembers.firstOrNull {
                it.id == "self" || it.id.equals(currentAccountId, ignoreCase = true)
            }
            if (policies.addMemberRole == "ADMINS" && selfMember?.role == GroupRole.MEMBER) {
                return@withContext Result.failure(SecurityException("Only group admins can add members."))
            }

            val existingIds = existingMembers.flatMap { m ->
                listOfNotNull(
                    m.id.trim().lowercase().takeIf { it.isNotBlank() },
                    if (m.id == "self") currentAccountId.trim().lowercase() else null
                )
            }.toSet()

            val dedupedNew = newMembers
                .filter { m ->
                    val normId = m.id.trim()
                    normId.isNotBlank() &&
                        normId != "self" &&
                        !normId.equals(currentAccountId, ignoreCase = true) &&
                        !normId.startsWith("peer_", ignoreCase = true) &&
                        !existingIds.contains(normId.lowercase())
                }
                .distinctBy { it.id.trim().lowercase() }
                .map { it.copy(role = GroupRole.MEMBER) }

            if (dedupedNew.isEmpty()) {
                return@withContext Result.success(existingMembers)
            }

            val spkRecord = prekeyDao.getActiveSignedPrekey()
            val kyberSpkRecord = prekeyDao.getActiveKyberSignedPrekey()
            if (spkRecord == null || kyberSpkRecord == null) {
                return@withContext Result.failure(
                    SecurityException("Local signed prekeys unavailable; cannot add group members.")
                )
            }

            val ownerOrSelfFallback = if (selfMember != null) {
                existingMembers
            } else {
                listOf(
                    GroupMemberItem(
                        id = "self",
                        name = myDisplayName,
                        username = sessionManager.getUsername()?.let {
                            if (it.startsWith("@")) it else "@$it"
                        } ?: "@${currentAccountId.lowercase()}",
                        role = GroupRole.OWNER,
                        initials = myDisplayName.take(2).uppercase()
                    )
                ) + existingMembers
            }

            val combinedRoster = ownerOrSelfFallback + dedupedNew
            val remoteMembers = combinedRoster.filterNot {
                it.id == "self" || it.id.equals(currentAccountId, ignoreCase = true)
            }
            val requiredNewIds = dedupedNew.map { it.id.trim().uppercase() }.toSet()
            val rosterDtoList = buildRosterDtoList(combinedRoster, currentAccountId)

            val newEpochState = createTreeKemEpochAndDispatchWelcomes(
                context = context,
                db = db,
                groupId = normalizedGroupId,
                groupDisplayName = groupDisplayName,
                creatorAccountId = currentAccountId,
                creatorDisplayName = myDisplayName,
                creatorDh = Curve25519Engine.KeyPair(spkRecord.curve25519PublicKey, spkRecord.curve25519PrivateKey),
                creatorKem = MlKemEngine.KeyPair(kyberSpkRecord.kyberPublicKey, kyberSpkRecord.kyberPrivateKey),
                remoteMembers = remoteMembers,
                requiredRemoteIds = requiredNewIds,
                rosterDtoList = rosterDtoList,
                policies = policies,
                groupAvatarDescriptor = null
            )

            try {
                val now = System.currentTimeMillis()
                val newMemberRecords = dedupedNew.map { m ->
                    GroupMemberRecord(
                        groupId = normalizedGroupId,
                        accountId = m.id.trim().uppercase(),
                        displayName = m.name,
                        username = m.username,
                        role = GroupRole.MEMBER.name,
                        initials = m.initials.ifBlank { m.name.take(2).uppercase() },
                        avatarBgColor = m.avatarBg.value.toLong(),
                        avatarTextColor = m.avatarColor.value.toLong(),
                        joinedAt = now
                    )
                }
                groupMemberDao.saveMembers(newMemberRecords)

                ratchetDao.saveSession(
                    RatchetSessionRecord(
                        peerAccountId = normalizedGroupId,
                        peerDeviceId = "squad-broadcast-sealed",
                        serializedSnapshot = newEpochState.serialize(),
                        updatedAt = now
                    )
                )
                treeKemDao.saveEpochSession(
                    GroupTreeKemRecord(
                        groupId = normalizedGroupId,
                        epoch = newEpochState.epoch,
                        messageCounter = newEpochState.messageCounter,
                        groupRendezvousSeed = newEpochState.groupRendezvousSeed,
                        treeSnapshot = newEpochState.serialize(),
                        confirmationTag = newEpochState.confirmationTag,
                        updatedAt = now
                    )
                )
                val fingerprint = calculateGroupFingerprint(normalizedGroupId, newEpochState.confirmationTag)
                if (existingGroup != null) {
                    val displayEpoch = maxOf(existingGroup.currentEpoch + 1L, newEpochState.epoch)
                    groupDao.updateEpoch(normalizedGroupId, displayEpoch, fingerprint)
                } else {
                    groupDao.saveGroup(
                        GroupRecord(
                            groupId = normalizedGroupId,
                            groupName = groupDisplayName,
                            groupAvatarUri = existingConv?.peerAvatarLocalPath,
                            creatorAccountId = currentAccountId,
                            currentEpoch = newEpochState.epoch,
                            treeKemRootFingerprint = fingerprint,
                            createdAt = now,
                            updatedAt = now
                        )
                    )
                }

                val addedNamesText = dedupedNew.joinToString(", ") { it.name }
                val sysText = "$myDisplayName added $addedNamesText"
                messageDao.insertMessage(
                    MessageRecord(
                        messageId = UUID.randomUUID().toString(),
                        conversationId = normalizedGroupId,
                        senderAccountId = currentAccountId,
                        recipientAccountId = normalizedGroupId,
                        content = sysText,
                        timestamp = now,
                        status = "DELIVERED",
                        isOutgoing = true,
                        sequenceNumber = 0L,
                        senderDisplayName = myDisplayName,
                        messageType = "SYSTEM"
                    )
                )
                conversationDao.updateLastMessage(
                    conversationId = normalizedGroupId,
                    lastMessage = sysText,
                    timestamp = now,
                    incrementUnread = false
                )
            } finally {
                newEpochState.zeroize()
            }

            PushNotificationCoordinator.refreshMailboxWakeupsAsync(context)
            runCatching {
                ScheduledMessageRepository.getInstance().onConversationCryptoAdvancedAsync(context, normalizedGroupId)
            }
            Result.success(getGroupMembers(context, normalizedGroupId))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Leaves a group conversation cleanly: removes self from group_members, advances & archives
     * the group in SQLCipher, purges local TreeKEM/ratchet session keys, and deletes the inbox thread.
     */
    suspend fun leaveGroupWithEpochRotation(
        context: Context,
        groupId: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val normalizedGroupId = if (groupId.startsWith("group_")) groupId else "group_$groupId"
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val groupDao = GroupDao(db)
            val groupMemberDao = GroupMemberDao(db)
            val treeKemDao = GroupTreeKemDao(db)
            val ratchetDao = RatchetSessionDao(db)
            val sessionManager = SessionManager.getInstance(context)
            val myAccountId = sessionManager.getAccountId()?.trim().orEmpty()

            if (myAccountId.isNotBlank()) {
                groupMemberDao.removeMember(normalizedGroupId, myAccountId)
            }
            groupMemberDao.removeMember(normalizedGroupId, "self")

            val group = groupDao.getGroup(normalizedGroupId)
            val existingEpochRec = treeKemDao.getEpochSession(normalizedGroupId)
            val oldEpochState = existingEpochRec?.treeSnapshot?.let { snapshot ->
                runCatching { GroupEpochState.deserialize(snapshot) }.getOrNull()
            }
            val nextEpoch = maxOf((group?.currentEpoch ?: 0L) + 1L, (oldEpochState?.epoch ?: 0L) + 1L)
            val rotationSeed = ByteArray(64).also { SecureRandom().nextBytes(it) }
            val nextTag = PqTreeKemEngine.computeConfirmationTagStatic(rotationSeed)
            try {
                if (group != null) {
                    groupDao.updateEpoch(
                        groupId = normalizedGroupId,
                        newEpoch = nextEpoch,
                        rootFingerprint = calculateGroupFingerprint(normalizedGroupId, nextTag)
                    )
                    groupDao.setArchived(normalizedGroupId, isArchived = true)
                }
            } finally {
                SecureZeroizer.zeroize(rotationSeed)
                SecureZeroizer.zeroize(nextTag)
                oldEpochState?.zeroize()
            }

            treeKemDao.deleteEpochSession(normalizedGroupId)
            ratchetDao.deleteSession(normalizedGroupId)
            runCatching {
                ScheduledMessageRepository.getInstance().onConversationBlockedOrLeft(
                    context = context,
                    db = db,
                    conversationId = normalizedGroupId,
                    reason = "Failed: left group"
                )
            }
            clearConversationMessages(
                context = context,
                conversationId = normalizedGroupId,
                deleteConversation = true,
                preserveFailedSchedules = true
            )

            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun buildRosterDtoList(
        members: List<GroupMemberItem>,
        currentAccountId: String
    ): List<GroupMemberDto> {
        return members.map { m ->
            val cleanMemberId = if (m.id == "self") currentAccountId else m.id
            GroupMemberDto(
                accountId = cleanMemberId,
                displayName = m.name,
                username = m.username,
                role = m.role.name,
                initials = m.initials,
                avatarBgColor = m.avatarBg.value.toLong(),
                avatarTextColor = m.avatarColor.value.toLong()
            )
        }
    }

    private suspend fun createTreeKemEpochAndDispatchWelcomes(
        context: Context,
        db: net.zetetic.database.sqlcipher.SQLiteDatabase,
        groupId: String,
        groupDisplayName: String,
        creatorAccountId: String,
        creatorDisplayName: String,
        creatorDh: Curve25519Engine.KeyPair,
        creatorKem: MlKemEngine.KeyPair,
        remoteMembers: List<GroupMemberItem>,
        requiredRemoteIds: Set<String>,
        rosterDtoList: List<GroupMemberDto>,
        policies: GroupPolicyRecord,
        groupAvatarDescriptor: SovereignAvatarCrypto.AvatarDescriptor?
    ): GroupEpochState {
        val treeKemMemberKeys = mutableListOf(TreeKemMemberKeys(0, creatorDh, creatorKem))
        val includedRemoteMembers = mutableListOf<GroupMemberItem>()
        val memberEd25519Keys = HashMap<String, ByteArray>()
        val myKeys = IdentityKeyDao(db).getIdentityKeys()
            ?: throw SecurityException("Local E2EE identity keys unavailable; cannot sign GroupWelcomeMessage.")
        val creatorMldsaPub = myKeys.mldsaPublicKey
        val creatorMldsaPriv = myKeys.mldsaPrivateKey
        if (creatorMldsaPub == null || creatorMldsaPub.isEmpty() ||
            creatorMldsaPriv == null || creatorMldsaPriv.isEmpty()
        ) {
            throw SecurityException("Device ML-DSA-44 signing key is missing; cannot sign GroupWelcomeMessage.")
        }
        val rosterKeyEntries = mutableListOf(
            GroupMemberKeyDto(
                accountId = creatorAccountId,
                ed25519PublicKey = myKeys.ed25519PublicKey,
                pqcIdentityKeyPublic = creatorMldsaPub
            )
        )

        for (member in remoteMembers) {
            val remoteId = member.id.trim()
            val isRequired = requiredRemoteIds.contains(remoteId.uppercase()) ||
                requiredRemoteIds.contains(remoteId)
            val bundleResp = try {
                NetworkModule.getIdentityApiService(context).getRecipientPrekeyBundles(remoteId)
            } catch (_: Exception) {
                null
            }
            val bundleBody = if (bundleResp?.isSuccessful == true) bundleResp.body() else null
            val bundle = bundleBody?.deviceBundles?.firstOrNull()
            if (bundleBody == null || bundle == null) {
                if (isRequired) {
                    throw SecurityException(
                        "Prekey bundle unavailable for group invitee $remoteId; refusing predictable TreeKEM leaf key fallback."
                    )
                }
                continue
            }

            val dhPub = Base64.getDecoder().decode(bundle.signedPrekeyPublicBase64.trim())
            val kemPub = Base64.getDecoder().decode(bundle.kyberSignedPrekeyPublicBase64.trim())
            val ed25519Pub = Base64.getDecoder().decode(bundle.identityKeyPublicBase64.trim())
            if (dhPub.size != 32 || kemPub.size != 1568 || ed25519Pub.size != 32) {
                if (isRequired) {
                    throw SecurityException("Invalid prekey bundle key material for group invitee $remoteId.")
                }
                continue
            }

            val trustEval = PeerTrustCoordinator.evaluateAndUpdatePeerBundles(
                db = db,
                myAccountId = creatorAccountId,
                myKeys = myKeys,
                response = bundleBody,
                preferredDeviceId = bundle.deviceId,
                expectedEd25519Pub = null
            )
            val pinnedMemberTrust = PeerIdentityTrustDao(db).getPeerTrust(remoteId)
            val verifiedEdPub = trustEval?.peerEd25519Pub?.takeIf { it.size == 32 } ?: ed25519Pub
            val verifiedPqcPub = pinnedMemberTrust?.pqcIdentityKeyPublic
                ?: bundle.pqcIdentityKeyPublicBase64?.takeIf { it.isNotBlank() }?.let {
                    try { Base64.getDecoder().decode(it.trim()) } catch (_: Exception) { null }
                }

            val leafIdx = treeKemMemberKeys.size
            memberEd25519Keys[remoteId] = verifiedEdPub
            rosterKeyEntries.add(
                GroupMemberKeyDto(
                    accountId = remoteId,
                    ed25519PublicKey = verifiedEdPub,
                    pqcIdentityKeyPublic = verifiedPqcPub
                )
            )
            includedRemoteMembers.add(member)
            treeKemMemberKeys.add(
                TreeKemMemberKeys(
                    leafIndex = leafIdx,
                    dhKeyPair = Curve25519Engine.KeyPair(dhPub, ByteArray(0)),
                    kemKeyPair = MlKemEngine.KeyPair(kemPub, ByteArray(0))
                )
            )
        }

        val treeKemEngine = PqTreeKemEngine()
        val initResult = treeKemEngine.createGroup(groupId, treeKemMemberKeys)
        val epochState = initResult.epochState
        val myEd25519Pub = myKeys.ed25519PublicKey

        for (idx in includedRemoteMembers.indices) {
            val leafIndex = idx + 1
            val targetMember = includedRemoteMembers[idx]
            val leafNodeIndex = TreeKemTree.leafToNodeIndex(leafIndex)
            val searchPath = mutableListOf(leafNodeIndex).apply {
                addAll(initResult.tree.directPath(leafIndex))
            }
            val matchingEnc = initResult.initialCommit.copathEncapsulations.firstOrNull { enc ->
                searchPath.contains(enc.targetNodeIndex)
            } ?: initResult.initialCommit.copathEncapsulations.firstOrNull()

            if (matchingEnc != null) {
                try {
                    val welcome = GroupWelcomeMessage(
                        groupId = groupId,
                        groupDisplayName = groupDisplayName,
                        creatorAccountId = creatorAccountId,
                        creatorDisplayName = creatorDisplayName,
                        myLeafIndex = leafIndex,
                        totalLeaves = treeKemMemberKeys.size,
                        copathEncapsulation = matchingEnc,
                        confirmationTag = epochState.confirmationTag,
                        roster = rosterDtoList,
                        policies = policies,
                        groupAvatarDescriptor = groupAvatarDescriptor,
                        rosterKeys = rosterKeyEntries
                    ).withCreatorSignature(
                        creatorPqcPublicKey = creatorMldsaPub,
                        creatorMldsaPrivateKey = creatorMldsaPriv
                    )

                    val epochHour = BlindMailboxManager.currentEpochHour()
                    val memberMailboxHash = BlindMailboxManager.computeMailboxId(
                        targetMember.id.toByteArray(StandardCharsets.UTF_8),
                        epochHour
                    )
                    val memberMailboxHex = BlindMailboxManager.toHex(memberMailboxHash)
                    val recipientEd25519 = memberEd25519Keys[targetMember.id]
                        ?: PeerIdentityTrustDao(db).getPeerTrust(targetMember.id)?.identityKeyPublic

                    val welcomeFrames = packNormalizedSealedFrames(
                        context = context,
                        recipientIdentityKeyEd25519 = recipientEd25519,
                        innerFrameType = FrameType.GROUP_WELCOME,
                        innerSequenceNumber = 0L,
                        mailboxHash = memberMailboxHash,
                        innerPayload = welcome.serialize(),
                        senderIdentityPublicKey = myEd25519Pub
                    )

                    for (welcomeFrame in welcomeFrames) {
                        transmitThreeTierMessage(
                            context = context,
                            paddedFrame = welcomeFrame,
                            mailboxHex = memberMailboxHex,
                            targetDeviceId = "squad-broadcast-sealed",
                            sequenceNumber = 0L,
                            isOnionPreferred = true
                        )
                    }
                } catch (_: Exception) {}
            }
        }

        return epochState
    }

    suspend fun getGroupMembers(context: Context, groupId: String): List<GroupMemberItem> = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val normalizedGroupId = if (groupId.startsWith("group_")) groupId else "group_$groupId"
        GroupMemberDao(db).getMembersForGroup(normalizedGroupId).map { m ->
            GroupMemberItem(
                id = m.accountId,
                name = m.displayName,
                username = m.username,
                role = when (m.role) {
                    "OWNER" -> GroupRole.OWNER
                    "ADMIN" -> GroupRole.ADMIN
                    else -> GroupRole.MEMBER
                },
                initials = m.initials,
                avatarBg = Color(m.avatarBgColor.toULong()),
                avatarColor = Color(m.avatarTextColor.toULong())
            )
        }
    }

    suspend fun getGroupPolicies(context: Context, groupId: String): GroupPolicyRecord = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val normalizedGroupId = if (groupId.startsWith("group_")) groupId else "group_$groupId"
        GroupPolicyDao(db).getPolicies(normalizedGroupId)
    }

    suspend fun updateGroupAdmins(context: Context, groupId: String, adminAccountIds: Set<String>) = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val normalizedGroupId = if (groupId.startsWith("group_")) groupId else "group_$groupId"
        GroupMemberDao(db).updateGroupAdmins(normalizedGroupId, adminAccountIds)
    }

    suspend fun updateGroupPolicies(context: Context, groupId: String, policies: GroupPolicyRecord) = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val normalizedGroupId = if (groupId.startsWith("group_")) groupId else "group_$groupId"
        GroupPolicyDao(db).savePolicies(policies.copy(groupId = normalizedGroupId, updatedAt = System.currentTimeMillis()))
        ConversationDao(db).setConfidential(normalizedGroupId, policies.isConfidential)
        runCatching {
            ScheduledMessageRepository.getInstance().onConfidentialPolicyUpdated(
                context = context,
                db = db,
                conversationId = normalizedGroupId,
                isConfidential = policies.isConfidential
            )
        }
    }

    /**
     * Flushes any pending or offline-queued messages when network connectivity resumes.
     */
    suspend fun flushQueuedOfflineMessages(context: Context): Int = withContext(Dispatchers.IO) {
        if (!NetworkModule.isOnline(context)) return@withContext 0
        if (SessionManager.getInstance(context).currentClientState(context) != ClientSessionState.ACTIVE) {
            return@withContext 0
        }

        flushOfflineMutex.withLock {
            if (!NetworkModule.isOnline(context)) return@withLock 0
            if (SessionManager.getInstance(context).currentClientState(context) != ClientSessionState.ACTIVE) {
                return@withLock 0
            }

            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val messageDao = MessageDao(db)
            val query = "SELECT * FROM messages WHERE status IN ('QUEUED_OFFLINE', 'SENDING') ORDER BY timestamp ASC"
            val pendingMessages = mutableListOf<MessageRecord>()
            db.rawQuery(query, null).use { cursor ->
                val confCol = cursor.getColumnIndex("is_confidential")
                while (cursor.moveToNext()) {
                    pendingMessages.add(
                        MessageRecord(
                            messageId = cursor.getString(cursor.getColumnIndexOrThrow("message_id")),
                            conversationId = cursor.getString(cursor.getColumnIndexOrThrow("conversation_id")),
                            senderAccountId = cursor.getString(cursor.getColumnIndexOrThrow("sender_account_id")),
                            recipientAccountId = cursor.getString(cursor.getColumnIndexOrThrow("recipient_account_id")),
                            content = cursor.getString(cursor.getColumnIndexOrThrow("content")),
                            timestamp = cursor.getLong(cursor.getColumnIndexOrThrow("timestamp")),
                            status = cursor.getString(cursor.getColumnIndexOrThrow("status")),
                            isOutgoing = cursor.getInt(cursor.getColumnIndexOrThrow("is_outgoing")) == 1,
                            sequenceNumber = cursor.getLong(cursor.getColumnIndexOrThrow("sequence_number")),
                            isConfidential = confCol >= 0 && !cursor.isNull(confCol) && cursor.getInt(confCol) == 1
                        )
                    )
                }
            }

            var flushedCount = 0
            val sessionManager = SessionManager.getInstance(context)
            val currentAccountId = sessionManager.getAccountId()?.trim()?.takeIf { it.isNotBlank() } ?: "local_user"
            val localAccount = AccountDao(db).getAccount()
            val myRawUsername = sessionManager.getUsername()?.takeIf { it.isNotBlank() }
                ?: localAccount?.username?.takeIf { it.isNotBlank() }
                ?: currentAccountId
            val myDisplayName = sessionManager.getDisplayName()?.takeIf { it.isNotBlank() }
                ?: localAccount?.displayName?.takeIf { it.isNotBlank() }
                ?: myRawUsername.removePrefix("@")
            val myHandle = GroupSenderEnvelope.normalizeHandle(myRawUsername, myDisplayName, currentAccountId)

            for (pending in pendingMessages) {
                if (PollWireCodec.isPollMessage(pending.content)) {
                    val rawIsGroup = pending.conversationId.startsWith("group_") || pending.recipientAccountId.startsWith("group_")
                    val (effectiveConvId, effectivePeerId) = if (!rawIsGroup &&
                        (pending.conversationId.startsWith("peer_", ignoreCase = true) ||
                            pending.recipientAccountId.startsWith("peer_", ignoreCase = true))
                    ) {
                        healLegacyPeerConversation(context, pending.conversationId, pending.recipientAccountId)
                    } else {
                        pending.conversationId to pending.recipientAccountId
                    }
                    val wireText = ConfidentialChatPolicy.wrapOutboundContent(pending.content, pending.isConfidential)
                    val transmitted = runCatching {
                        encryptAndTransmitE2eeFrame(
                            context = context,
                            db = db,
                            effectiveConvId = effectiveConvId,
                            effectivePeerId = effectivePeerId,
                            currentAccountId = currentAccountId,
                            myHandle = myHandle,
                            myDisplayName = myDisplayName,
                            wirePlaintext = wireText
                        ).transmissionSuccess
                    }.getOrDefault(false)
                    if (transmitted) {
                        messageDao.updateStatus(pending.messageId, "SENT")
                        flushedCount++
                    }
                } else {
                    val res = sendMessage(
                        context = context,
                        conversationId = pending.conversationId,
                        peerAccountId = pending.recipientAccountId,
                        text = pending.content,
                        forceConfidential = pending.isConfidential
                    )
                    if (res.isSuccess) {
                        messageDao.updateStatus(pending.messageId, "SENT")
                        flushedCount++
                    }
                }
            }
            flushedCount += runCatching { PollRepository.getInstance().flushPendingVotes(context) }.getOrDefault(0)
            flushedCount
        }
    }

    /**
     * Three-Tier Transmission Engine:
     * Tier 1: Local Peer Mesh (Nearby Lithoq Device via Wi-Fi P2P / Local LAN)
     * Tier 2: Cloud Multi-Hop Sphinx Onion Relay (Mixnet via /api/v1/onion/relay)
     * Tier 3: Direct Sovereign Sealed-Sender (WebSocket / HTTP Dead-Drop)
     */
    private suspend fun transmitThreeTierMessage(
        context: Context,
        paddedFrame: ByteArray,
        mailboxHex: String,
        targetDeviceId: String,
        sequenceNumber: Long,
        isOnionPreferred: Boolean = true
    ): Boolean {
        // --- TIER 1: Check Nearby Peer Mesh (P2P Local Relay) ---
        val localPeerHandled = tryTransmittingToLocalPeer(context, paddedFrame)
        if (localPeerHandled) {
            return true
        }

        val isOnline = NetworkModule.isOnline(context)
        if (!isOnline) {
            return false // Offline: message enqueued in SQLCipher
        }

        // --- TIER 2: Cloud Multi-Hop Sphinx Onion Relay Mesh ---
        if (isOnionPreferred) {
            val onionSuccess = trySphinxOnionRelay(context, paddedFrame, mailboxHex)
            if (onionSuccess) {
                return true
            }
        }

        // --- TIER 3: Direct Sovereign Sealed-Sender ---
        // Try 3A: High-Speed Sub-2ms Binary WebSocket
        val wsClient = NetworkModule.getMessageWebSocketClient(context)
        if (wsClient.isConnected) {
            val sent = wsClient.sendFrame(paddedFrame.copyOf())
            if (sent) return true
        }

        // Try 3B: Anonymous Ephemeral HTTP Dead-Drop Deposit (POST /api/v1/messages/deposit)
        return try {
            val encodedFrameBase64 = Base64.getEncoder().encodeToString(paddedFrame)
            val anonymousTargetDeviceId = if (targetDeviceId == "squad-broadcast-sealed") {
                targetDeviceId
            } else {
                "sealed-anonymous"
            }
            val depositReq = DepositEnvelopeRequest(
                blindedMailboxIdHex = mailboxHex,
                targetDeviceId = anonymousTargetDeviceId,
                encryptedFrameBase64 = encodedFrameBase64,
                frameSequence = 0L,
                deliveryCertificateBase64 = null
            )

            // Autonomous Proactive PoW Challenge Solving via anonymous client (zero JWT / zero device ID)
            var challengeId: String? = null
            var nonce: String? = null
            val anonApi = getAnonymousMessagingService(context)
            try {
                val powResp = anonApi.getPowChallenge()
                if (powResp.isSuccessful && powResp.body() != null) {
                    val chal = powResp.body()!!
                    val solution = HashcashSolver.solve(
                        challengeId = chal.challengeId,
                        challenge = chal.challenge,
                        requiredPrefix = chal.requiredPrefix
                    )
                    challengeId = solution.challengeId
                    nonce = solution.nonce
                }
            } catch (_: Exception) {
                // PoWChallengeInterceptor in OkHttpClient will autonomously handle HTTP 428 if challenged
            }

            val anonResp = anonApi.depositEnvelope(
                challengeId = challengeId,
                nonce = nonce,
                request = depositReq
            )
            if (anonResp.isSuccessful) {
                return true
            }
            if (anonResp.code() == 401 || anonResp.code() == 403) {
                // Fallback only if legacy relay requires authenticated channel while retaining sealed payload & zeroed metadata
                val authResp = getMessagingService(context).depositEnvelope(
                    challengeId = challengeId,
                    nonce = nonce,
                    request = depositReq
                )
                return authResp.isSuccessful
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Tier 1: Transmits to a physically proximate Lithoq device acting as local ingress relay.
     */
    private suspend fun tryTransmittingToLocalPeer(
        context: Context,
        paddedFrame: ByteArray
    ): Boolean {
        if (nearbyPeerMeshRegistry.isEmpty()) return false
        for (peerHost in nearbyPeerMeshRegistry) {
            try {
                val url = "http://$peerHost/api/v1/onion/relay"
                val mediaType = "application/json".toMediaTypeOrNull()
                val jsonPayload = "{\"onionPacket\":\"${Base64.getEncoder().encodeToString(paddedFrame)}\"}"
                val req = okhttp3.Request.Builder()
                    .url(url)
                    .post(jsonPayload.toRequestBody(mediaType))
                    .build()
                val resp = NetworkModule.getOkHttpClient(context).newCall(req).execute()
                if (resp.isSuccessful) {
                    resp.close()
                    return true
                }
                resp.close()
            } catch (_: Exception) {}
        }
        return false
    }

    /**
     * Tier 2: Cloud Sphinx Onion Relay: Fetches node key, wraps 4KB packet, and dispatches to mixnet.
     */
    private suspend fun trySphinxOnionRelay(
        context: Context,
        paddedFrame: ByteArray,
        mailboxHex: String
    ): Boolean {
        return try {
            // Mixnet relay must use unlinkable zero-identity client (zero JWT / DPoP / X-Device-Id)
            val api = getAnonymousMessagingService(context)
            val keyResp = api.getRelayNodePublicKey()
            if (!keyResp.isSuccessful || keyResp.body() == null) {
                return false
            }

            val pubKeyBase64 = keyResp.body()!!.relayPublicKey
            val pubKeyBytes = Base64.getDecoder().decode(pubKeyBase64)
            val kf = KeyFactory.getInstance("X25519")
            val relayPublicKey = if (pubKeyBytes.size == 32) {
                val x509Header = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x6e, 0x03, 0x21, 0x00)
                val fullKey = ByteArray(x509Header.size + 32)
                System.arraycopy(x509Header, 0, fullKey, 0, x509Header.size)
                System.arraycopy(pubKeyBytes, 0, fullKey, x509Header.size, 32)
                kf.generatePublic(X509EncodedKeySpec(fullKey))
            } else {
                kf.generatePublic(X509EncodedKeySpec(pubKeyBytes))
            }

            val mailboxBytes = hexToBytes(mailboxHex)
            val compactInnerFrame = compactNormalizedFrameForSphinx(paddedFrame)
            if (compactInnerFrame.size > 3970) {
                return false
            }
            val onionPacket = wrapSphinxOnionLayer(
                targetRelayPublicKey = relayPublicKey,
                nextAddressBytes = mailboxBytes,
                delayMillis = 0,
                innerPayload = compactInnerFrame
            )

            val relayResp = api.relayOnionPacket(SphinxRelayRequest(onionPacket = onionPacket))
            relayResp.isSuccessful
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Wraps an inner 4KB payload into a strict 4,096-byte Sphinx Onion Packet using AES-256-GCM AEAD.
     */
    private fun wrapSphinxOnionLayer(
        targetRelayPublicKey: PublicKey,
        nextAddressBytes: ByteArray,
        delayMillis: Short,
        innerPayload: ByteArray
    ): ByteArray {
        val kpg = KeyPairGenerator.getInstance("X25519")
        val ephemeralKeyPair = kpg.generateKeyPair()

        val ka = KeyAgreement.getInstance("X25519")
        ka.init(ephemeralKeyPair.private)
        ka.doPhase(targetRelayPublicKey, true)
        val dhSecret = ka.generateSecret()

        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(dhSecret, "HmacSHA256"))
        val gcmKey = mac.doFinal("Sphinx-AES-GCM-Encryption-Key-v2".toByteArray(StandardCharsets.UTF_8))

        val iv = ByteArray(12)
        SecureRandom().nextBytes(iv)

        // Additional Authenticated Data (AAD): hopType(1B) || nextAddress(32B) || delayMillis(2B) = 35 bytes
        val aadBuffer = ByteBuffer.allocate(35)
        aadBuffer.put(0x02.toByte()) // HopType.FINAL_DEAD_DROP = 0x02
        val normalizedAddr = ByteArray(32)
        System.arraycopy(nextAddressBytes, 0, normalizedAddr, 0, minOf(nextAddressBytes.size, 32))
        aadBuffer.put(normalizedAddr)
        aadBuffer.putShort(delayMillis)
        val aad = aadBuffer.array()

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(gcmKey, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        val gcmOutput = cipher.doFinal(innerPayload)

        // encryptedPayload layout: IV(12B) || GCM-ciphertext+tag
        val encryptedPayload = ByteBuffer.allocate(12 + gcmOutput.size)
            .put(iv)
            .put(gcmOutput)
            .array()

        val gcmTag = gcmOutput.copyOfRange(gcmOutput.size - 16, gcmOutput.size)

        // Build exact 4,096-byte wire frame matching SphinxOnionPacket.java
        val buffer = ByteArray(4096)
        val bb = ByteBuffer.wrap(buffer)
        bb.put(0x02.toByte()) // Version v2 (AES-GCM)
        val ephemPubEncoded = ephemeralKeyPair.public.encoded
        val ephemKeyField = ByteArray(44)
        System.arraycopy(ephemPubEncoded, 0, ephemKeyField, 0, minOf(ephemPubEncoded.size, 44))
        bb.put(ephemKeyField)
        bb.put(gcmTag)
        bb.put(0x02.toByte()) // FINAL_DEAD_DROP
        bb.put(normalizedAddr)
        bb.putShort(delayMillis)
        bb.putShort(encryptedPayload.size.toShort())
        bb.put(encryptedPayload)

        // Fill remaining tail with CSPRNG noise
        val remaining = 4096 - bb.position()
        if (remaining > 0) {
            val chaff = ByteArray(remaining)
            SecureRandom().nextBytes(chaff)
            bb.put(chaff)
        }

        return buffer
    }

    /**
     * Strips trailing tail chaff from a 4KB CryptoFramePadder frame so it fits within Sphinx's
     * 3,970-byte inner shell; the exit Sphinx relay restores exact 4,096-byte padding on FINAL_DEAD_DROP.
     */
    private fun compactNormalizedFrameForSphinx(frame: ByteArray): ByteArray {
        if (frame.size <= 3970) return frame
        if (frame.size == 4096) {
            val len = ((frame[1].toInt() and 0xFF) shl 8) or (frame[2].toInt() and 0xFF)
            val compactLen = 51 + len
            if (compactLen in 51..3970 && compactLen <= frame.size) {
                return frame.copyOfRange(0, compactLen)
            }
        }
        return frame
    }

    private fun hexToBytes(hex: String): ByteArray {
        val len = hex.length
        val data = ByteArray(len / 2)
        var i = 0
        while (i < len) {
            data[i / 2] = ((Character.digit(hex[i], 16) shl 4) + Character.digit(hex[i + 1], 16)).toByte()
            i += 2
        }
        return data
    }

    suspend fun broadcastProfileKeySync(
        context: Context,
        descriptor: SovereignAvatarCrypto.AvatarDescriptor,
        visibility: String
    ) = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val myAccountId = SessionManager.getInstance(context).getAccountId()
            ?: AccountDao(db).getAccount()?.accountId
            ?: return@withContext
        val myKeys = IdentityKeyDao(db).getIdentityKeys() ?: return@withContext
        val messageDao = MessageDao(db)

        val candidatePeers = linkedSetOf<String>()
        ConversationDao(db).getAllConversations().forEach { conv ->
            val peerId = conv.peerAccountId
            val isGroupConv = peerId.startsWith("group_") || conv.conversationId.startsWith("group_")
            if (!isGroupConv &&
                peerId.isNotBlank() &&
                peerId != myAccountId &&
                !peerId.startsWith("DECOY-") &&
                !messageDao.isUserBlocked(peerId)
            ) {
                candidatePeers.add(peerId)
            }
        }
        ContactDao(db).getAllContacts().forEach { contact ->
            val peerId = contact.recipientAccountId
            if (!peerId.isNullOrBlank() &&
                peerId != myAccountId &&
                !messageDao.isUserBlocked(peerId)
            ) {
                candidatePeers.add(peerId)
            }
        }

        val descriptorBytes = descriptor.serialize()
        for (peerId in candidatePeers) {
            runCatching {
                sendSealedAvatarDescriptorToPeer(
                    context = context,
                    db = db,
                    recipientAccountId = peerId,
                    frameType = FrameType.PROFILE_KEY_SYNC,
                    descriptorBytes = descriptorBytes,
                    myKeys = myKeys
                )
            }
        }
    }

    suspend fun broadcastCallTokenSync(
        context: Context,
        payloadBytes: ByteArray
    ): Int = broadcastPerPeerCallTokenSync(context) { payloadBytes }

    suspend fun broadcastPerPeerCallTokenSync(
        context: Context,
        payloadForPeer: (peerAccountId: String) -> ByteArray
    ): Int = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val myAccountId = SessionManager.getInstance(context).getAccountId()
            ?: AccountDao(db).getAccount()?.accountId
            ?: return@withContext 0
        val myKeys = IdentityKeyDao(db).getIdentityKeys() ?: return@withContext 0
        val messageDao = MessageDao(db)

        val candidatePeers = linkedSetOf<String>()
        ConversationDao(db).getAllConversations().forEach { conv ->
            val peerId = conv.peerAccountId
            val isGroupConv = peerId.startsWith("group_") || conv.conversationId.startsWith("group_")
            if (!isGroupConv &&
                peerId.isNotBlank() &&
                peerId != myAccountId &&
                !peerId.startsWith("DECOY-") &&
                !messageDao.isUserBlocked(peerId)
            ) {
                candidatePeers.add(peerId)
            }
        }
        ContactDao(db).getAllContacts().forEach { contact ->
            val peerId = contact.recipientAccountId
            if (!peerId.isNullOrBlank() &&
                peerId != myAccountId &&
                !messageDao.isUserBlocked(peerId)
            ) {
                candidatePeers.add(peerId)
            }
        }

        var deliveredPeers = 0
        for (peerId in candidatePeers) {
            val peerPayload = runCatching { payloadForPeer(peerId) }.getOrNull() ?: continue
            val ok = runCatching {
                sendSealedAvatarDescriptorToPeer(
                    context = context,
                    db = db,
                    recipientAccountId = peerId,
                    frameType = FrameType.PROFILE_KEY_SYNC,
                    descriptorBytes = peerPayload,
                    myKeys = myKeys
                )
                true
            }.getOrDefault(false)
            SecureZeroizer.wipe(peerPayload)
            if (ok) deliveredPeers++
        }
        deliveredPeers
    }

    suspend fun sendCallTokenSyncToPeer(
        context: Context,
        recipientAccountId: String,
        payloadBytes: ByteArray
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanPeer = recipientAccountId.trim()
        if (cleanPeer.isBlank()) return@withContext false
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val myAccountId = SessionManager.getInstance(context).getAccountId()
            ?: AccountDao(db).getAccount()?.accountId
            ?: return@withContext false
        if (cleanPeer == myAccountId || MessageDao(db).isUserBlocked(cleanPeer)) {
            return@withContext false
        }
        val myKeys = IdentityKeyDao(db).getIdentityKeys() ?: return@withContext false
        return@withContext runCatching {
            sendSealedAvatarDescriptorToPeer(
                context = context,
                db = db,
                recipientAccountId = cleanPeer,
                frameType = FrameType.PROFILE_KEY_SYNC,
                descriptorBytes = payloadBytes,
                myKeys = myKeys
            )
            true
        }.getOrDefault(false)
    }

    suspend fun broadcastGroupMetaUpdate(
        context: Context,
        groupId: String,
        descriptor: SovereignAvatarCrypto.AvatarDescriptor,
        excludedAccountIds: Set<String> = emptySet()
    ) = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val myAccountId = SessionManager.getInstance(context).getAccountId()
            ?: AccountDao(db).getAccount()?.accountId
            ?: return@withContext
        val myKeys = IdentityKeyDao(db).getIdentityKeys() ?: return@withContext
        val members = GroupMemberDao(db).getMembersForGroup(groupId)
        val descriptorBytes = descriptor.serialize()

        for (member in members) {
            val targetId = member.accountId
            if (targetId.isBlank() || targetId == myAccountId || targetId in excludedAccountIds) {
                continue
            }
            runCatching {
                sendSealedAvatarDescriptorToPeer(
                    context = context,
                    db = db,
                    recipientAccountId = targetId,
                    frameType = FrameType.GROUP_META_UPDATE,
                    descriptorBytes = descriptorBytes,
                    myKeys = myKeys
                )
            }
        }
    }

    /**
     * Removes a group member, rotates the TreeKEM epoch forward so forward/post-compromise secrecy holds,
     * and rotates + shreds the group avatar blob & rootKey so the evicted member loses fetch access.
     */
    suspend fun removeGroupMemberWithEpochRotation(
        context: Context,
        groupId: String,
        targetAccountId: String,
        rotateGroupIcon: Boolean = true
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val groupDao = GroupDao(db)
            val groupMemberDao = GroupMemberDao(db)
            val treeKemDao = GroupTreeKemDao(db)
            val group = groupDao.getGroup(groupId)
                ?: return@withContext Result.failure(IllegalStateException("Group $groupId not found locally."))

            groupMemberDao.removeMember(groupId, targetAccountId)

            val existingEpochRec = treeKemDao.getEpochSession(groupId)
            val oldEpochState = existingEpochRec?.treeSnapshot?.let { snapshot ->
                runCatching { GroupEpochState.deserialize(snapshot) }.getOrNull()
            }
            val nextEpoch = maxOf(group.currentEpoch + 1L, (oldEpochState?.epoch ?: 0L) + 1L)
            val newRootSecret = ByteArray(64).also { SecureRandom().nextBytes(it) }
            val newRendezvous = PqTreeKemEngine.hkdfSha3_512(
                newRootSecret,
                targetAccountId.toByteArray(StandardCharsets.UTF_8),
                "EPOCH-$nextEpoch-RENDEZVOUS",
                32
            )
            val newAppKey = PqTreeKemEngine.hkdfSha3_512(
                newRootSecret,
                targetAccountId.toByteArray(StandardCharsets.UTF_8),
                "EPOCH-$nextEpoch-APP",
                32
            )
            val newTag = PqTreeKemEngine.computeConfirmationTagStatic(newRootSecret)
            val newEpochState = GroupEpochState(
                groupId = groupId,
                epoch = nextEpoch,
                rootSecret = newRootSecret,
                groupRendezvousSeed = newRendezvous,
                groupAppKey = newAppKey,
                confirmationTag = newTag,
                messageCounter = 0L
            )
            try {
                treeKemDao.saveEpochSession(
                    GroupTreeKemRecord(
                        groupId = groupId,
                        epoch = nextEpoch,
                        messageCounter = 0L,
                        groupRendezvousSeed = newEpochState.groupRendezvousSeed,
                        treeSnapshot = newEpochState.serialize(),
                        confirmationTag = newEpochState.confirmationTag,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                groupDao.updateEpoch(
                    groupId = groupId,
                    newEpoch = nextEpoch,
                    rootFingerprint = calculateGroupFingerprint(groupId, newEpochState.confirmationTag)
                )
            } finally {
                SecureZeroizer.zeroize(newRootSecret)
                SecureZeroizer.zeroize(newRendezvous)
                SecureZeroizer.zeroize(newAppKey)
                newEpochState.zeroize()
                oldEpochState?.zeroize()
            }

            if (rotateGroupIcon) {
                AvatarSyncManager.rotateGroupAvatarForEpoch(
                    context = context,
                    groupId = groupId,
                    excludedAccountIds = setOf(targetAccountId)
                )
            }
            runCatching {
                ScheduledMessageRepository.getInstance().onConversationCryptoAdvancedAsync(context, groupId)
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun sendSealedAvatarDescriptorToPeer(
        context: Context,
        db: net.zetetic.database.sqlcipher.SQLiteDatabase,
        recipientAccountId: String,
        frameType: FrameType,
        descriptorBytes: ByteArray,
        myKeys: IdentityKeyRecord
    ) {
        val trustDao = PeerIdentityTrustDao(db)
        var peerEd25519 = trustDao.getPeerTrust(recipientAccountId)?.identityKeyPublic?.takeIf { it.size == 32 }
        if (peerEd25519 == null) {
            val eval = refreshPeerTrustState(context, recipientAccountId)
            peerEd25519 = eval?.peerEd25519Pub?.takeIf { it.size == 32 }
                ?: trustDao.getPeerTrust(recipientAccountId)?.identityKeyPublic?.takeIf { it.size == 32 }
        }
        if (peerEd25519 == null) return

        val epochHour = BlindMailboxManager.currentEpochHour()
        val mailboxHash = BlindMailboxManager.computeMailboxId(
            recipientAccountId.toByteArray(StandardCharsets.UTF_8),
            epochHour
        )
        val mailboxHex = BlindMailboxManager.toHex(mailboxHash)
        val outboundFrames = packNormalizedSealedFrames(
            context = context,
            recipientIdentityKeyEd25519 = peerEd25519,
            innerFrameType = frameType,
            innerSequenceNumber = System.currentTimeMillis(),
            mailboxHash = mailboxHash,
            innerPayload = descriptorBytes,
            senderIdentityPublicKey = myKeys.ed25519PublicKey
        )
        for (frame in outboundFrames) {
            transmitThreeTierMessage(
                context = context,
                paddedFrame = frame,
                mailboxHex = mailboxHex,
                targetDeviceId = "sealed-anonymous",
                sequenceNumber = 0L,
                isOnionPreferred = true
            )
        }
    }

    private suspend fun handleInboundSealedAvatarFrame(
        context: Context,
        frameType: FrameType,
        payload: ByteArray,
        senderCertificate: ByteArray
    ) {
        if (frameType == FrameType.PROFILE_KEY_SYNC &&
            app.platform.client.core.call.service.BlindCallTokenManager.isCallTokenSyncPayload(payload)
        ) {
            app.platform.client.core.call.service.BlindCallTokenManager.handleInboundCallTokenSync(
                context = context,
                payloadBytes = payload,
                senderCertificate = senderCertificate
            )
            return
        }
        val descriptor = runCatching { SovereignAvatarCrypto.AvatarDescriptor.deserialize(payload) }
            .getOrNull() ?: return
        val signerId = descriptor.signerAccountId
        if (signerId.isBlank()) return
        runCatching {
            val dbCheck = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            if (isBlockedPeerOrUsername(dbCheck, signerId)) return
        }

        if (senderCertificate.isNotEmpty()) {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val trustedEd25519 = PeerIdentityTrustDao(db).getPeerTrust(signerId)?.identityKeyPublic
            if (trustedEd25519 != null && trustedEd25519.size == 32) {
                SealedSenderCertificateManager.verifyMandatoryHandshakeSenderCertificate(
                    context = context,
                    outerSenderCertificate = senderCertificate,
                    innerSenderCertificate = ByteArray(0),
                    expectedSenderAccountId = signerId,
                    expectedSenderIdentityKeyPublic = trustedEd25519
                ) ?: return
            }
        }

        when (frameType) {
            FrameType.PROFILE_KEY_SYNC ->
                AvatarSyncManager.handleInboundProfileKeySync(context, signerId, payload)
            FrameType.GROUP_META_UPDATE ->
                AvatarSyncManager.handleInboundGroupMetaUpdate(context, signerId, payload)
            else -> {}
        }
    }

    companion object {
        private val flushOfflineMutex = Mutex()

        // In-memory registry of locally discovered nearby Lithoq peer hosts (e.g. "192.168.1.50:8082")
        val nearbyPeerMeshRegistry = CopyOnWriteArraySet<String>()

        fun registerNearbyPeer(peerHost: String) {
            nearbyPeerMeshRegistry.add(peerHost)
        }

        fun unregisterNearbyPeer(peerHost: String) {
            nearbyPeerMeshRegistry.remove(peerHost)
        }
    }

    /**
     * OTR Plausible Deniability Audit:
     * Queries the server for all disclosed MAC keys for a given mailbox, proving that any third party
     * could forge messages post-session (cryptographic plausible deniability).
     */
    suspend fun getDisclosedMacKeysForAudit(
        context: Context,
        mailboxHex: String
    ): List<DisclosedMacKeyDto> = withContext(Dispatchers.IO) {
        try {
            val resp = getMessagingService(context).getDisclosedMacKeys(mailboxHex)
            if (resp.isSuccessful && resp.body() != null) {
                resp.body()!!
            } else {
                emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun resolveLocalMediaSigner(context: Context): Triple<String, ByteArray, ByteArray?>? {
        return try {
            val accountId = SessionManager.getInstance(context).getAccountId()?.trim()
                ?.takeIf { it.isNotBlank() } ?: return null
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val idKeys = IdentityKeyDao(db).getIdentityKeys() ?: return null
            val mldsaPriv = idKeys.mldsaPrivateKey?.takeIf { it.isNotEmpty() } ?: return null
            Triple(accountId, mldsaPriv, idKeys.mldsaPublicKey)
        } catch (_: Exception) {
            null
        }
    }

    private fun computeSignedMediaCommitTag(
        context: Context,
        secrets: SovereignChunkCrypto.FileSessionSecrets,
        realChunks: Int,
        paddedChunks: Int,
        totalPlainBytes: Long,
        mimeType: String,
        viewOnce: Boolean,
        strictFlattenPdf: Boolean,
        merkleRootHex: String
    ): String {
        val signer = resolveLocalMediaSigner(context)
        return try {
            if (signer != null) {
                SovereignChunkCrypto.computeCommitTagHexV3(
                    fileMasterKey = secrets.fileMasterKey,
                    blobId = secrets.blobId,
                    realChunks = realChunks,
                    paddedChunks = paddedChunks,
                    totalPlainBytes = totalPlainBytes,
                    mimeType = mimeType,
                    viewOnce = viewOnce,
                    flattenPdf = strictFlattenPdf,
                    merkleRootHex = merkleRootHex
                )
            } else {
                SovereignChunkCrypto.computeCommitTagHex(
                    fileMasterKey = secrets.fileMasterKey,
                    blobId = secrets.blobId,
                    realChunks = realChunks,
                    paddedChunks = paddedChunks,
                    merkleRootHex = merkleRootHex
                )
            }
        } finally {
            signer?.second?.let { SecureZeroizer.wipe(it) }
        }
    }

    private fun buildSignedMediaEnvelope(
        context: Context,
        blobId: String,
        mimeType: String,
        merkleRootHex: String,
        realChunks: Int,
        paddedChunks: Int,
        totalPlainBytes: Long,
        baseNonceB64Url: String,
        commitTagHex: String,
        blurredThumbB64Url: String,
        durationMs: Long,
        waveformB64Url: String,
        viewOnce: Boolean,
        strictFlattenPdf: Boolean
    ): EncryptedPointerEnvelope {
        val baseEnvelope = EncryptedPointerEnvelope(
            v = 2,
            n = realChunks,
            p = paddedChunks,
            sz = totalPlainBytes,
            iv = baseNonceB64Url,
            ct = commitTagHex,
            tb = blurredThumbB64Url,
            dur = durationMs,
            wf = waveformB64Url,
            vo = viewOnce,
            fp = strictFlattenPdf
        )
        val signer = resolveLocalMediaSigner(context) ?: return baseEnvelope
        return try {
            if (commitTagHex.trim().length != 128) {
                baseEnvelope
            } else {
                SovereignChunkCrypto.signCreatorEnvelopeV3(
                    creatorAccountId = signer.first,
                    blobId = blobId,
                    mimeType = mimeType,
                    merkleRootHex = merkleRootHex,
                    envelope = baseEnvelope,
                    mldsaPrivateKey = signer.second,
                    mldsaPublicKey = signer.third
                )
            }
        } finally {
            SecureZeroizer.wipe(signer.second)
        }
    }

    fun prepareForwardedMediaContent(context: Context, rawText: String): String {
        val anonymized = SovereignChunkCrypto.anonymizeMediaDescriptor(rawText)
        if (!anonymized.startsWith("[MEDIA:")) return anonymized
        val signer = resolveLocalMediaSigner(context) ?: return anonymized
        return try {
            SovereignChunkCrypto.signForwardDescriptorV3(
                rawDescriptor = anonymized,
                forwarderAccountId = signer.first,
                mldsaPrivateKey = signer.second,
                mldsaPublicKey = signer.third
            )
        } finally {
            SecureZeroizer.wipe(signer.second)
        }
    }

    private fun formatTime(millis: Long): String {
        if (millis <= 0) return "Just now"
        val sdf = SimpleDateFormat("h:mm a", Locale.getDefault())
        return sdf.format(Date(millis))
    }
}
