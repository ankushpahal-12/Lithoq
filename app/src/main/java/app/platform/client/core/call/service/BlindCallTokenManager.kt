package app.platform.client.core.call.service

import android.content.Context
import android.util.Log
import app.platform.client.core.call.crypto.SealedCallInviteCrypto
import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.crypto.ratchet.SealedSenderCertificateManager
import app.platform.client.core.database.dao.AccountDao
import app.platform.client.core.database.dao.ContactDao
import app.platform.client.core.database.dao.ConversationDao
import app.platform.client.core.database.dao.IdentityKeyDao
import app.platform.client.core.database.dao.MessageDao
import app.platform.client.core.database.dao.PeerCallWakeupTokenDao
import app.platform.client.core.database.dao.PeerCallWakeupTokenRecord
import app.platform.client.core.database.dao.PeerIdentityTrustDao
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.database.security.DatabaseAuthRequiredException
import app.platform.client.core.notifications.NotificationPreferencesManager
import app.platform.client.core.notifications.PushNotificationCoordinator
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.session.SessionManager
import app.platform.client.repository.MessageRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * End-to-End Encrypted Option A Blind Call Token (`wk_...`) Sync & Preparation Manager.
 *
 * - Exchanges signed `"LQCT"` v1 wakeup aliases inside Sealed-Sender `FrameType.PROFILE_KEY_SYNC` frames
 * - Pins multi-device `wk_...` tokens per peer (`PeerCallWakeupTokenDao`) with anti-rollback timestamps
 * - Seals anonymous caller invites (`SealedCallInviteCrypto`) so `:8084` & Google FCM see ZERO social graph metadata
 */
object BlindCallTokenManager {

    private const val TAG = "BlindCallTokenManager"
    private val MAGIC = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'C'.code.toByte(), 'T'.code.toByte())
    private const val VERSION_V1: Byte = 0x01
    private const val ED25519_SIG_LEN = 64
    private const val TOKEN_TTL_MS = 14L * 24L * 60L * 60L * 1000L
    private const val AUTO_REBROADCAST_INTERVAL_MS = 12L * 60L * 60L * 1000L
    private val SIG_DOMAIN = "LITHOQ_CALL_TOKEN_SYNC_V1".toByteArray(StandardCharsets.UTF_8)
    private val WAKEUP_TOKEN_REGEX = Regex("^wk_[A-Za-z0-9_-]{20,88}$")

    private val syncScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    data class PreparedBlindCall(
        val wakeupTokens: List<String>,
        val sealedInvite: String,
        val calleeAuthDigest: String
    )

    data class BlindInviteResolution(
        val verifiedInvite: SealedCallInviteCrypto.VerifiedSealedCallInvite?,
        val lockedUntilUnlock: Boolean = false
    )

    fun isValidWakeupToken(token: String?): Boolean {
        val clean = token?.trim() ?: return false
        return WAKEUP_TOKEN_REGEX.matches(clean)
    }

    fun isCallTokenSyncPayload(payload: ByteArray?): Boolean {
        if (payload == null || payload.size < MAGIC.size + 1) return false
        for (i in MAGIC.indices) {
            if (payload[i] != MAGIC[i]) return false
        }
        return true
    }

    fun computeDeviceTag(accountId: String, deviceId: String): String {
        val material = "LITHOQ_CALL_DEVICE_TAG_V1|${accountId.trim()}|${deviceId.trim()}"
            .toByteArray(StandardCharsets.UTF_8)
        val hash = MessageDigest.getInstance("SHA-256").digest(material)
        return hash.take(8).joinToString("") { "%02x".format(it) }
    }

    fun buildSignedCallTokenSyncPayload(
        senderAccountId: String,
        deviceTag: String,
        wakeupToken: String,
        ed25519PrivateKey: ByteArray,
        issuedAtMs: Long = System.currentTimeMillis(),
        expiresAtMs: Long = issuedAtMs + TOKEN_TTL_MS
    ): ByteArray {
        val cleanToken = wakeupToken.trim()
        require(isValidWakeupToken(cleanToken)) { "Invalid blind call wakeup token format." }
        require(ed25519PrivateKey.size >= 32) { "Ed25519 private key missing." }

        val bodyBytes = ByteArrayOutputStream().use { baos ->
            DataOutputStream(baos).use { dos ->
                dos.write(MAGIC)
                dos.writeByte(VERSION_V1.toInt())
                dos.writeUTF(senderAccountId.trim().take(64))
                dos.writeUTF(deviceTag.trim().take(32))
                dos.writeUTF(cleanToken)
                dos.writeLong(issuedAtMs)
                dos.writeLong(expiresAtMs)
                dos.flush()
                baos.toByteArray()
            }
        }

        val sigInput = ByteArray(SIG_DOMAIN.size + bodyBytes.size)
        System.arraycopy(SIG_DOMAIN, 0, sigInput, 0, SIG_DOMAIN.size)
        System.arraycopy(bodyBytes, 0, sigInput, SIG_DOMAIN.size, bodyBytes.size)
        val sig = try {
            Curve25519Engine.signEd25519(sigInput, ed25519PrivateKey)
        } finally {
            SecureZeroizer.wipe(sigInput)
        }
        require(sig.size == ED25519_SIG_LEN) { "Invalid Ed25519 signature size." }

        return ByteArray(bodyBytes.size + ED25519_SIG_LEN).apply {
            System.arraycopy(bodyBytes, 0, this, 0, bodyBytes.size)
            System.arraycopy(sig, 0, this, bodyBytes.size, ED25519_SIG_LEN)
        }
    }

    suspend fun handleInboundCallTokenSync(
        context: Context,
        payloadBytes: ByteArray,
        senderCertificate: ByteArray = ByteArray(0)
    ): Boolean = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        if (!isCallTokenSyncPayload(payloadBytes) || payloadBytes.size <= MAGIC.size + 1 + ED25519_SIG_LEN) {
            return@withContext false
        }

        val bodyLen = payloadBytes.size - ED25519_SIG_LEN
        val bodyBytes = payloadBytes.copyOfRange(0, bodyLen)
        val signature = payloadBytes.copyOfRange(bodyLen, payloadBytes.size)

        val parsed = try {
            DataInputStream(ByteArrayInputStream(bodyBytes)).use { dis ->
                val magic = ByteArray(MAGIC.size).also { dis.readFully(it) }
                if (!magic.contentEquals(MAGIC)) return@withContext false
                if (dis.readByte() != VERSION_V1) return@withContext false
                val senderAccountId = dis.readUTF().trim()
                val deviceTag = dis.readUTF().trim()
                val wakeupToken = dis.readUTF().trim()
                val issuedAtMs = dis.readLong()
                val expiresAtMs = dis.readLong()
                if (dis.available() != 0) return@withContext false
                listOf(senderAccountId, deviceTag, wakeupToken, issuedAtMs, expiresAtMs)
            }
        } catch (_: Exception) {
            return@withContext false
        }

        val senderAccountId = parsed[0] as String
        val deviceTag = parsed[1] as String
        val wakeupToken = parsed[2] as String
        val issuedAtMs = parsed[3] as Long
        val expiresAtMs = parsed[4] as Long
        val nowMs = System.currentTimeMillis()

        if (senderAccountId.isBlank() || deviceTag.isBlank() || !isValidWakeupToken(wakeupToken)) {
            return@withContext false
        }
        if (expiresAtMs <= nowMs || issuedAtMs > nowMs + 5 * 60_000L) {
            return@withContext false
        }

        return@withContext try {
            val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            val myAccountId = SessionManager.getInstance(appCtx).getAccountId()
            if (myAccountId != null && senderAccountId.equals(myAccountId, ignoreCase = true)) {
                return@withContext false
            }
            if (MessageDao(db).isUserBlocked(senderAccountId)) {
                return@withContext false
            }

            val trustDao = PeerIdentityTrustDao(db)
            var pinnedEd25519 = trustDao.getPeerTrust(senderAccountId)?.identityKeyPublic?.takeIf { it.size == 32 }
            if (pinnedEd25519 == null) {
                MessageRepository().refreshPeerTrustState(appCtx, senderAccountId)
                pinnedEd25519 = trustDao.getPeerTrust(senderAccountId)?.identityKeyPublic?.takeIf { it.size == 32 }
            }
            if (pinnedEd25519 == null) {
                return@withContext false
            }

            if (senderCertificate.isNotEmpty()) {
                val jwks = SealedSenderCertificateManager.refreshCachedJwksIfNeeded(appCtx)
                if (jwks != null) {
                    val certValid = SealedSenderCertificateManager.verifyCertificateToken(
                        context = appCtx,
                        tokenBytes = senderCertificate,
                        expectedSenderAccountId = senderAccountId,
                        expectedSenderIdentityKeyPublic = pinnedEd25519,
                        jwks = jwks
                    )
                    if (certValid == null) return@withContext false
                }
            }

            val sigInput = ByteArray(SIG_DOMAIN.size + bodyBytes.size)
            System.arraycopy(SIG_DOMAIN, 0, sigInput, 0, SIG_DOMAIN.size)
            System.arraycopy(bodyBytes, 0, sigInput, SIG_DOMAIN.size, bodyBytes.size)
            val sigOk = try {
                Curve25519Engine.verifyEd25519(sigInput, signature, pinnedEd25519)
            } finally {
                SecureZeroizer.wipe(sigInput)
            }
            if (!sigOk) {
                Log.w(TAG, "Rejected forged LQCT blind call token frame from $senderAccountId")
                return@withContext false
            }

            PeerCallWakeupTokenDao(db).upsertToken(
                PeerCallWakeupTokenRecord(
                    peerAccountId = senderAccountId,
                    deviceTag = deviceTag,
                    wakeupToken = wakeupToken,
                    issuedAtEpochMs = issuedAtMs,
                    expiresAtEpochMs = expiresAtMs,
                    updatedAtEpochMs = nowMs
                )
            )
            true
        } catch (_: DatabaseAuthRequiredException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    suspend fun broadcastOwnCallWakeupTokenIfNeeded(
        context: Context,
        explicitWakeupToken: String? = null,
        force: Boolean = false
    ): Int = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        val sm = SessionManager.getInstance(appCtx)
        if (!sm.isLoggedIn()) return@withContext 0

        val callPrefs = CallPrivacyPreferencesManager.getPreferences(appCtx)
        val notifPrefs = NotificationPreferencesManager.getPreferences(appCtx)
        val token = explicitWakeupToken?.trim()?.takeIf { isValidWakeupToken(it) }
            ?: notifPrefs.wakeupAliasToken?.trim()?.takeIf { isValidWakeupToken(it) }
            ?: callPrefs.ownCallWakeupToken?.trim()?.takeIf { isValidWakeupToken(it) }
            ?: return@withContext 0

        CallPrivacyPreferencesManager.recordOwnCallWakeupToken(appCtx, token)

        val nowMs = System.currentTimeMillis()
        val sameTokenRecentlySent = !force &&
            callPrefs.ownCallWakeupToken == token &&
            callPrefs.lastCallTokenBroadcastPeerCount > 0 &&
            (nowMs - callPrefs.lastCallTokenBroadcastEpochMs) < AUTO_REBROADCAST_INTERVAL_MS
        if (sameTokenRecentlySent) {
            return@withContext callPrefs.lastCallTokenBroadcastPeerCount
        }

        return@withContext try {
            val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            val accountId = sm.getAccountId() ?: AccountDao(db).getAccount()?.accountId ?: return@withContext 0
            val idKeys = IdentityKeyDao(db).getIdentityKeys() ?: return@withContext 0
            val deviceTag = computeDeviceTag(accountId, sm.getDeviceId())
            val payload = buildSignedCallTokenSyncPayload(
                senderAccountId = accountId,
                deviceTag = deviceTag,
                wakeupToken = token,
                ed25519PrivateKey = idKeys.ed25519PrivateKey,
                issuedAtMs = nowMs
            )
            val sentCount = MessageRepository().broadcastCallTokenSync(appCtx, payload)
            CallPrivacyPreferencesManager.recordCallTokenBroadcast(appCtx, token, sentCount, nowMs)
            sentCount
        } catch (_: Exception) {
            0
        }
    }

    fun sendOwnCallTokenToPeerAsync(context: Context, recipientAccountId: String) {
        if (recipientAccountId.isBlank()) return
        val appCtx = context.applicationContext ?: context
        syncScope.launch {
            sendOwnCallTokenToPeer(appCtx, recipientAccountId)
        }
    }

    suspend fun sendOwnCallTokenToPeer(context: Context, recipientAccountId: String): Boolean = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        if (recipientAccountId.isBlank()) return@withContext false
        val sm = SessionManager.getInstance(appCtx)
        if (!sm.isLoggedIn()) return@withContext false

        val token = NotificationPreferencesManager.getPreferences(appCtx).wakeupAliasToken?.trim()
            ?.takeIf { isValidWakeupToken(it) }
            ?: CallPrivacyPreferencesManager.getPreferences(appCtx).ownCallWakeupToken?.trim()
                ?.takeIf { isValidWakeupToken(it) }
            ?: return@withContext false

        return@withContext try {
            val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            val accountId = sm.getAccountId() ?: AccountDao(db).getAccount()?.accountId ?: return@withContext false
            val idKeys = IdentityKeyDao(db).getIdentityKeys() ?: return@withContext false
            val deviceTag = computeDeviceTag(accountId, sm.getDeviceId())
            val payload = buildSignedCallTokenSyncPayload(
                senderAccountId = accountId,
                deviceTag = deviceTag,
                wakeupToken = token,
                ed25519PrivateKey = idKeys.ed25519PrivateKey
            )
            MessageRepository().sendCallTokenSyncToPeer(appCtx, recipientAccountId.trim(), payload)
        } catch (_: Exception) {
            false
        }
    }

    suspend fun rotateOwnCallWakeupToken(context: Context): Result<Pair<String, Int>> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        return@withContext try {
            val rotated = PushNotificationCoordinator.syncPushTokenWithBackend(
                context = appCtx,
                rotateWakeupToken = true
            )
            val newToken = NotificationPreferencesManager.getPreferences(appCtx).wakeupAliasToken
                ?.trim()
                ?.takeIf { isValidWakeupToken(it) }
            if (!rotated || newToken == null) {
                Result.failure(IllegalStateException("Unable to rotate blind call token with identity-service."))
            } else {
                CallPrivacyPreferencesManager.recordOwnCallWakeupToken(appCtx, newToken)
                val peerCount = broadcastOwnCallWakeupTokenIfNeeded(appCtx, explicitWakeupToken = newToken, force = true)
                Result.success(newToken to peerCount)
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    fun getSyncedPeersCount(context: Context): Int {
        val appCtx = context.applicationContext ?: context
        return try {
            val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            PeerCallWakeupTokenDao(db).countDistinctPeersWithValidTokens()
        } catch (_: Exception) {
            0
        }
    }

    fun getValidTokensForPeer(context: Context, peerAccountId: String): List<String> {
        if (peerAccountId.isBlank()) return emptyList()
        val appCtx = context.applicationContext ?: context
        return try {
            val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            PeerCallWakeupTokenDao(db).getValidTokensForPeer(peerAccountId.trim())
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun isPeerVerifiedForDirectP2P(context: Context, peerAccountId: String?): Boolean {
        val cleanPeer = peerAccountId?.trim()?.takeIf { it.isNotBlank() } ?: return false
        val appCtx = context.applicationContext ?: context
        return try {
            val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            if (MessageDao(db).isUserBlocked(cleanPeer)) return false
            val trust = PeerIdentityTrustDao(db).getPeerTrust(cleanPeer)
            if (trust?.keyChangedUnverified == true) return false
            val convVerified = ConversationDao(db).getConversation(cleanPeer)?.isVerified == true
            val contactVerified = ContactDao(db).getAllContacts()
                .firstOrNull { it.recipientAccountId.equals(cleanPeer, ignoreCase = true) }
                ?.isVerified == true
            val continuityVerified = trust?.continuityVerified == true
            convVerified || contactVerified || continuityVerified
        } catch (_: Exception) {
            false
        }
    }

    suspend fun prepareOutgoingBlindCall(
        context: Context,
        peerAccountId: String,
        fallbackPeerDisplayName: String,
        isVideo: Boolean
    ): PreparedBlindCall? = withContext(Dispatchers.IO) {
        val cleanPeer = peerAccountId.trim()
        if (cleanPeer.isBlank()) return@withContext null
        val appCtx = context.applicationContext ?: context

        return@withContext try {
            val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            val tokens = PeerCallWakeupTokenDao(db).getValidTokensForPeer(cleanPeer)
            if (tokens.isEmpty()) return@withContext null

            val recipientEd25519 = PeerIdentityTrustDao(db).getPeerTrust(cleanPeer)?.identityKeyPublic
                ?.takeIf { it.size == 32 } ?: return@withContext null

            val idKeys = IdentityKeyDao(db).getIdentityKeys() ?: return@withContext null
            val account = AccountDao(db).getAccount()
            val sm = SessionManager.getInstance(appCtx)
            val myAccountId = sm.getAccountId() ?: account?.accountId ?: return@withContext null
            val myDisplayName = account?.displayName?.takeIf { it.isNotBlank() }
                ?: sm.getUsername()?.takeIf { it.isNotBlank() }
                ?: "Lithoq"

            val (calleeProof, calleeAuthDigest) = SealedCallInviteCrypto.generateCalleeProofAndDigest()
            val sealedInvite = SealedCallInviteCrypto.sealInvite(
                callerAccountId = myAccountId,
                callerDisplayName = myDisplayName,
                calleeProof = calleeProof,
                isVideo = isVideo,
                recipientEd25519PublicKey = recipientEd25519,
                callerEd25519PrivateKey = idKeys.ed25519PrivateKey
            )
            PreparedBlindCall(
                wakeupTokens = tokens,
                sealedInvite = sealedInvite,
                calleeAuthDigest = calleeAuthDigest
            )
        } catch (_: Exception) {
            null
        }
    }

    fun resolveIncomingBlindInvite(context: Context, sealedInviteB64: String?): BlindInviteResolution {
        val inviteText = sealedInviteB64?.trim()?.takeIf { it.isNotBlank() }
            ?: return BlindInviteResolution(verifiedInvite = null, lockedUntilUnlock = false)
        val appCtx = context.applicationContext ?: context
        return try {
            val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            val idKeys = IdentityKeyDao(db).getIdentityKeys()
                ?: return BlindInviteResolution(verifiedInvite = null, lockedUntilUnlock = false)
            val trustDao = PeerIdentityTrustDao(db)
            val verified = SealedCallInviteCrypto.openAndVerify(
                sealedInviteB64 = inviteText,
                recipientEd25519PrivateKey = idKeys.ed25519PrivateKey,
                peerEd25519PublicKeyLookup = { senderId ->
                    trustDao.getPeerTrust(senderId)?.identityKeyPublic
                }
            )
            BlindInviteResolution(verifiedInvite = verified, lockedUntilUnlock = false)
        } catch (_: DatabaseAuthRequiredException) {
            BlindInviteResolution(verifiedInvite = null, lockedUntilUnlock = true)
        } catch (_: Exception) {
            BlindInviteResolution(verifiedInvite = null, lockedUntilUnlock = false)
        }
    }
}
