package app.platform.client.core.call.service

import android.content.Context
import android.util.Log
import app.platform.client.core.call.crypto.SealedCallInviteCrypto
import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.crypto.pqc.MlDsaEngine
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
 * - Exchanges dual-signed `"LQCT"` v2 wakeup aliases + pairwise 32B `pqCallPushKey` secrets inside
 *   PQXDH Sealed-Sender `FrameType.PROFILE_KEY_SYNC` frames with mandatory sender certificate verification
 * - Pins multi-device `wk_...` tokens & `pqCallPushKey` per peer (`PeerCallWakeupTokenDao`)
 * - Seals Hybrid Post-Quantum caller invites (`SealedCallInviteCrypto` "LQCI" v2) so `:8084` & FCM
 *   see ZERO social graph metadata and quantum traffic harvesting cannot decrypt caller identity
 */
object BlindCallTokenManager {

    private const val TAG = "BlindCallTokenManager"
    private val MAGIC = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'C'.code.toByte(), 'T'.code.toByte())
    private const val VERSION_V1: Byte = 0x01
    private const val VERSION_V2: Byte = 0x02
    private const val ED25519_SIG_LEN = 64
    private const val TOKEN_TTL_MS = 14L * 24L * 60L * 60L * 1000L
    private const val AUTO_REBROADCAST_INTERVAL_MS = 12L * 60L * 60L * 1000L
    private val SIG_DOMAIN_V1 = "LITHOQ_CALL_TOKEN_SYNC_V1".toByteArray(StandardCharsets.UTF_8)
    private val SIG_DOMAIN_V2 = "LITHOQ_CALL_TOKEN_SYNC_V2".toByteArray(StandardCharsets.UTF_8)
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
        expiresAtMs: Long = issuedAtMs + TOKEN_TTL_MS,
        pqCallPushKey: ByteArray? = null,
        mldsaPrivateKey: ByteArray? = null,
        mldsaPublicKey: ByteArray? = null
    ): ByteArray {
        val cleanToken = wakeupToken.trim()
        require(isValidWakeupToken(cleanToken)) { "Invalid blind call wakeup token format." }
        require(ed25519PrivateKey.size >= 32) { "Ed25519 private key missing." }
        val useV2 = pqCallPushKey != null && mldsaPrivateKey != null && mldsaPrivateKey.isNotEmpty()
        if (useV2) {
            require(pqCallPushKey!!.size == 32) { "pqCallPushKey must be strictly 32 bytes." }
        }

        val versionByte = if (useV2) VERSION_V2 else VERSION_V1
        val sigDomain = if (useV2) SIG_DOMAIN_V2 else SIG_DOMAIN_V1
        val bodyBytes = ByteArrayOutputStream().use { baos ->
            DataOutputStream(baos).use { dos ->
                dos.write(MAGIC)
                dos.writeByte(versionByte.toInt())
                dos.writeUTF(senderAccountId.trim().take(64))
                dos.writeUTF(deviceTag.trim().take(32))
                dos.writeUTF(cleanToken)
                dos.writeLong(issuedAtMs)
                dos.writeLong(expiresAtMs)
                if (useV2) {
                    dos.writeShort(32)
                    dos.write(pqCallPushKey!!)
                }
                dos.flush()
                baos.toByteArray()
            }
        }

        val sigInput = ByteArray(sigDomain.size + bodyBytes.size)
        System.arraycopy(sigDomain, 0, sigInput, 0, sigDomain.size)
        System.arraycopy(bodyBytes, 0, sigInput, sigDomain.size, bodyBytes.size)
        val edSig = try {
            Curve25519Engine.signEd25519(sigInput, ed25519PrivateKey)
        } catch (e: Exception) {
            SecureZeroizer.wipe(sigInput)
            throw e
        }
        require(edSig.size == ED25519_SIG_LEN) { "Invalid Ed25519 signature size." }

        val mldsaSig = try {
            if (useV2) {
                MlDsaEngine.sign(sigInput, mldsaPrivateKey!!, mldsaPublicKey)
            } else null
        } finally {
            SecureZeroizer.wipe(sigInput)
        }

        return ByteArrayOutputStream().use { baos ->
            DataOutputStream(baos).use { dos ->
                dos.write(bodyBytes)
                dos.write(edSig)
                if (mldsaSig != null) {
                    dos.writeInt(mldsaSig.size)
                    dos.write(mldsaSig)
                }
                dos.flush()
                baos.toByteArray()
            }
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

        val bais = ByteArrayInputStream(payloadBytes)
        val dis = DataInputStream(bais)
        val parsed = try {
            val magic = ByteArray(MAGIC.size).also { dis.readFully(it) }
            if (!magic.contentEquals(MAGIC)) return@withContext false
            val version = dis.readByte()
            if (version != VERSION_V1 && version != VERSION_V2) return@withContext false
            val senderAccountId = dis.readUTF().trim()
            val deviceTag = dis.readUTF().trim()
            val wakeupToken = dis.readUTF().trim()
            val issuedAtMs = dis.readLong()
            val expiresAtMs = dis.readLong()
            val pqCallPushKey = if (version == VERSION_V2) {
                val len = dis.readShort().toInt() and 0xFFFF
                if (len != 32) return@withContext false
                ByteArray(32).also { dis.readFully(it) }
            } else null

            val bodyLen = payloadBytes.size - bais.available()
            val bodyBytes = payloadBytes.copyOfRange(0, bodyLen)
            val edSig = ByteArray(ED25519_SIG_LEN).also { dis.readFully(it) }
            val mldsaSig = if (version == VERSION_V2) {
                val mldsaLen = dis.readInt()
                if (mldsaLen <= 0 || mldsaLen > 8192) return@withContext false
                ByteArray(mldsaLen).also { dis.readFully(it) }
            } else null
            if (dis.available() != 0) return@withContext false
            listOf(version, senderAccountId, deviceTag, wakeupToken, issuedAtMs, expiresAtMs, pqCallPushKey, bodyBytes, edSig, mldsaSig)
        } catch (_: Exception) {
            return@withContext false
        }

        val version = parsed[0] as Byte
        val senderAccountId = parsed[1] as String
        val deviceTag = parsed[2] as String
        val wakeupToken = parsed[3] as String
        val issuedAtMs = parsed[4] as Long
        val expiresAtMs = parsed[5] as Long
        val pqCallPushKey = parsed[6] as ByteArray?
        val bodyBytes = parsed[7] as ByteArray
        val edSig = parsed[8] as ByteArray
        val mldsaSig = parsed[9] as ByteArray?
        val nowMs = System.currentTimeMillis()

        if (senderAccountId.isBlank() || deviceTag.isBlank() || !isValidWakeupToken(wakeupToken)) {
            pqCallPushKey?.let { SecureZeroizer.wipe(it) }
            return@withContext false
        }
        if (expiresAtMs <= nowMs || issuedAtMs > nowMs + 5 * 60_000L) {
            pqCallPushKey?.let { SecureZeroizer.wipe(it) }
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
            var peerTrust = trustDao.getPeerTrust(senderAccountId)
            val missingEd = peerTrust?.identityKeyPublic?.takeIf { it.size == 32 } == null
            val missingPqc = version == VERSION_V2 && peerTrust?.pqcIdentityKeyPublic?.takeIf { it.isNotEmpty() } == null
            if (missingEd || missingPqc) {
                MessageRepository().refreshPeerTrustState(appCtx, senderAccountId)
                peerTrust = trustDao.getPeerTrust(senderAccountId)
            }
            val pinnedEd25519 = peerTrust?.identityKeyPublic?.takeIf { it.size == 32 }
                ?: return@withContext false

            // Enforce mandatory Sealed Sender certificate verification (fail closed if missing/unverified)
            SealedSenderCertificateManager.verifyMandatoryHandshakeSenderCertificate(
                context = appCtx,
                outerSenderCertificate = senderCertificate,
                innerSenderCertificate = ByteArray(0),
                expectedSenderAccountId = senderAccountId,
                expectedSenderIdentityKeyPublic = pinnedEd25519
            ) ?: return@withContext false

            val tokenDao = PeerCallWakeupTokenDao(db)
            if (version == VERSION_V1 &&
                (tokenDao.hasDevicePqCallPushKey(senderAccountId, deviceTag, nowMs) ||
                    tokenDao.getLatestPqCallPushKeyForPeer(senderAccountId, nowMs) != null)
            ) {
                Log.w(TAG, "Rejected LQCT v1 downgrade for PQC-synced peer $senderAccountId")
                return@withContext false
            }

            val sigDomain = if (version == VERSION_V2) SIG_DOMAIN_V2 else SIG_DOMAIN_V1
            val sigInput = ByteArray(sigDomain.size + bodyBytes.size)
            System.arraycopy(sigDomain, 0, sigInput, 0, sigDomain.size)
            System.arraycopy(bodyBytes, 0, sigInput, sigDomain.size, bodyBytes.size)
            val edOk = try {
                Curve25519Engine.verifyEd25519(sigInput, edSig, pinnedEd25519)
            } catch (_: Exception) {
                false
            }
            val fullSigOk = if (!edOk) {
                false
            } else if (version == VERSION_V2) {
                val pinnedMldsa = peerTrust.pqcIdentityKeyPublic?.takeIf { it.isNotEmpty() }
                pinnedMldsa != null && mldsaSig != null && MlDsaEngine.verify(sigInput, mldsaSig, pinnedMldsa)
            } else {
                true
            }
            SecureZeroizer.wipe(sigInput)
            if (!fullSigOk) {
                Log.w(TAG, "Rejected forged LQCT v$version blind call token frame from $senderAccountId")
                return@withContext false
            }

            tokenDao.upsertToken(
                PeerCallWakeupTokenRecord(
                    peerAccountId = senderAccountId,
                    deviceTag = deviceTag,
                    wakeupToken = wakeupToken,
                    issuedAtEpochMs = issuedAtMs,
                    expiresAtEpochMs = expiresAtMs,
                    updatedAtEpochMs = nowMs,
                    pqCallPushKey = pqCallPushKey
                )
            )
            true
        } catch (_: DatabaseAuthRequiredException) {
            false
        } catch (_: Exception) {
            false
        } finally {
            pqCallPushKey?.let { SecureZeroizer.wipe(it) }
            SecureZeroizer.wipe(bodyBytes)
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
            callPrefs.lastCallTokenBroadcastVersion >= 2 &&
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
            val masterPushKey = CallPrivacyPreferencesManager.getOrCreateOwnPqCallPushKey(appCtx)
            val sentVersion = if (idKeys.mldsaPrivateKey != null && idKeys.mldsaPrivateKey.isNotEmpty()) 2 else 1
            val sentCount = try {
                MessageRepository().broadcastPerPeerCallTokenSync(appCtx) { peerAccountId ->
                    val peerPqKey = SealedCallInviteCrypto.derivePeerPqCallPushKey(masterPushKey, peerAccountId)
                    try {
                        buildSignedCallTokenSyncPayload(
                            senderAccountId = accountId,
                            deviceTag = deviceTag,
                            wakeupToken = token,
                            ed25519PrivateKey = idKeys.ed25519PrivateKey,
                            issuedAtMs = nowMs,
                            pqCallPushKey = peerPqKey,
                            mldsaPrivateKey = idKeys.mldsaPrivateKey,
                            mldsaPublicKey = idKeys.mldsaPublicKey
                        )
                    } finally {
                        SecureZeroizer.wipe(peerPqKey)
                    }
                }
            } finally {
                SecureZeroizer.wipe(masterPushKey)
            }
            CallPrivacyPreferencesManager.recordCallTokenBroadcast(
                context = appCtx,
                token = token,
                peerCount = sentCount,
                timestampMs = nowMs,
                broadcastVersion = if (sentCount > 0) sentVersion else callPrefs.lastCallTokenBroadcastVersion
            )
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
            val masterPushKey = CallPrivacyPreferencesManager.getOrCreateOwnPqCallPushKey(appCtx)
            val peerPqKey = SealedCallInviteCrypto.derivePeerPqCallPushKey(masterPushKey, recipientAccountId)
            val payload = try {
                buildSignedCallTokenSyncPayload(
                    senderAccountId = accountId,
                    deviceTag = deviceTag,
                    wakeupToken = token,
                    ed25519PrivateKey = idKeys.ed25519PrivateKey,
                    pqCallPushKey = peerPqKey,
                    mldsaPrivateKey = idKeys.mldsaPrivateKey,
                    mldsaPublicKey = idKeys.mldsaPublicKey
                )
            } finally {
                SecureZeroizer.wipe(peerPqKey)
                SecureZeroizer.wipe(masterPushKey)
            }
            try {
                MessageRepository().sendCallTokenSyncToPeer(appCtx, recipientAccountId.trim(), payload)
            } finally {
                SecureZeroizer.wipe(payload)
            }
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
                val rotatedMasterKey = CallPrivacyPreferencesManager.rotateOwnPqCallPushKey(appCtx)
                SecureZeroizer.wipe(rotatedMasterKey)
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
            val tokenDao = PeerCallWakeupTokenDao(db)
            val tokens = tokenDao.getValidTokensForPeer(cleanPeer)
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

            val peerPqPushKey = tokenDao.getLatestPqCallPushKeyForPeer(cleanPeer)
            val (calleeProof, calleeAuthDigest) = SealedCallInviteCrypto.generateCalleeProofAndDigest()
            val sealedInvite = try {
                SealedCallInviteCrypto.sealInvite(
                    callerAccountId = myAccountId,
                    callerDisplayName = myDisplayName,
                    calleeProof = calleeProof,
                    isVideo = isVideo,
                    recipientEd25519PublicKey = recipientEd25519,
                    callerEd25519PrivateKey = idKeys.ed25519PrivateKey,
                    pqCallPushKey = peerPqPushKey
                )
            } finally {
                peerPqPushKey?.let { SecureZeroizer.wipe(it) }
            }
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
        val masterKeys = mutableListOf<ByteArray>()
        val candidatePushKeys = mutableListOf<Pair<String, ByteArray>>()
        return try {
            val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            val idKeys = IdentityKeyDao(db).getIdentityKeys()
                ?: return BlindInviteResolution(verifiedInvite = null, lockedUntilUnlock = false)
            val trustDao = PeerIdentityTrustDao(db)
            val tokenDao = PeerCallWakeupTokenDao(db)

            val peerIds = linkedSetOf<String>()
            trustDao.getAllTrustedPeerAccountIds().forEach { peerIds.add(it) }
            ConversationDao(db).getAllConversations().forEach {
                if (it.peerAccountId.isNotBlank() && !it.peerAccountId.startsWith("group_")) {
                    peerIds.add(it.peerAccountId)
                }
            }
            ContactDao(db).getAllContacts().forEach {
                val id = it.recipientAccountId
                if (!id.isNullOrBlank()) peerIds.add(id)
            }

            masterKeys.addAll(CallPrivacyPreferencesManager.getOwnPqCallPushMasterKeys(appCtx))
            for (masterKey in masterKeys) {
                for (peerId in peerIds) {
                    val derived = SealedCallInviteCrypto.derivePeerPqCallPushKey(masterKey, peerId)
                    candidatePushKeys.add(peerId to derived)
                }
            }

            val verified = SealedCallInviteCrypto.openAndVerify(
                sealedInviteB64 = inviteText,
                recipientEd25519PrivateKey = idKeys.ed25519PrivateKey,
                peerEd25519PublicKeyLookup = { senderId ->
                    trustDao.getPeerTrust(senderId)?.identityKeyPublic
                },
                peerPqPushKeyCandidates = candidatePushKeys,
                peerHasPinnedPqKeyLookup = { senderId ->
                    tokenDao.getLatestPqCallPushKeyForPeer(senderId) != null
                }
            )
            BlindInviteResolution(verifiedInvite = verified, lockedUntilUnlock = false)
        } catch (_: DatabaseAuthRequiredException) {
            BlindInviteResolution(verifiedInvite = null, lockedUntilUnlock = true)
        } catch (_: Exception) {
            BlindInviteResolution(verifiedInvite = null, lockedUntilUnlock = false)
        } finally {
            masterKeys.forEach { SecureZeroizer.wipe(it) }
            candidatePushKeys.forEach { (_, key) -> SecureZeroizer.wipe(key) }
        }
    }
}
