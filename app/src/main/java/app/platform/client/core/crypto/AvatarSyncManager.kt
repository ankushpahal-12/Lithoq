package app.platform.client.core.crypto

import android.content.Context
import android.util.Log
import app.platform.client.core.database.dao.AccountDao
import app.platform.client.core.database.dao.AccountRecord
import app.platform.client.core.database.dao.ConversationDao
import app.platform.client.core.database.dao.GroupDao
import app.platform.client.core.database.dao.GroupMemberDao
import app.platform.client.core.database.dao.GroupRecord
import app.platform.client.core.database.dao.IdentityKeyDao
import app.platform.client.core.database.dao.PeerIdentityTrustDao
import app.platform.client.core.database.dao.PeerIdentityTrustRecord
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.FileTransferException
import app.platform.client.core.network.api.FileTransferFailureReason
import app.platform.client.core.network.api.FileTransferRateLimiter
import app.platform.client.core.network.api.SphinxFileTunnelClient
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.network.transport.CensorshipResilientTransportManager
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.session.SessionManager
import app.platform.client.repository.AccountRepository
import app.platform.client.repository.MessageRepository
import app.platform.client.ui.screens.chat.components.ChatFileHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates end-to-end encrypted circular User Profile Avatars (U2) and Group Icons (G1):
 * - Fail-closed Sphinx Onion Tunnel (/api/v1/onion/file-tunnel) + Chaumian blind vouchers.
 * - ML-DSA-44 descriptor authentication & version rollback protection.
 * - Immediate old-blob crypto-shredding via X-Shred-Token on rotation, removal, or group eviction.
 * - Background due auto-rotation (7d / 30d) & bounded timing-obfuscation onion decoy chaff.
 */
object AvatarSyncManager {

    private const val TAG = "AvatarSyncManager"
    const val DEFAULT_AVATAR_TTL_MINUTES = 64_800 // 45 days on :8083 NVMe warm tier
    private const val DAY_MS = 86_400_000L
    private const val PASSIVE_SYNC_MIN_INTERVAL_MS = 2 * 60_000L
    private const val CHAFF_MIN_INTERVAL_MS = 4 * 60_000L
    private const val CHAFF_MAX_INTERVAL_MS = 12 * 60_000L

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val inFlightFetches = ConcurrentHashMap<String, Deferred<File?>>()
    private val rotationMutex = Mutex()
    private val passiveSyncInProgress = AtomicBoolean(false)
    private val secureRandom = SecureRandom()

    @Volatile
    private var lastPassiveSyncMs: Long = 0L

    @Volatile
    private var nextChaffAtMs: Long = 0L

    fun normalizeVisibility(visibility: String?): String {
        return when (visibility?.trim()?.uppercase()) {
            "NOBODY" -> "NOBODY"
            "EVERYONE" -> "EVERYONE"
            else -> "CONTACTS_ONLY"
        }
    }

    fun normalizeRotateDays(days: Int): Int {
        return when (days) {
            7, 30 -> days
            else -> 0
        }
    }

    private fun computeNextRotationAt(rotateDays: Int, nowMs: Long = System.currentTimeMillis()): Long {
        val safeDays = normalizeRotateDays(rotateDays)
        return if (safeDays > 0) nowMs + safeDays * DAY_MS else 0L
    }

    fun triggerPassiveSync(context: Context) {
        val appCtx = context.applicationContext ?: context
        val session = SessionManager.getInstance(appCtx)
        if (!session.isLoggedIn()) return

        val now = System.currentTimeMillis()
        if (now - lastPassiveSyncMs < PASSIVE_SYNC_MIN_INTERVAL_MS) return
        if (!passiveSyncInProgress.compareAndSet(false, true)) return

        scope.launch {
            try {
                lastPassiveSyncMs = System.currentTimeMillis()
                rotateDueAvatarsIfNeeded(appCtx)
                maybeDispatchDecoyChaff(appCtx)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "Passive avatar sync skipped: ${e.message}")
            } finally {
                passiveSyncInProgress.set(false)
            }
        }
    }

    /**
     * Encrypts, pads (524,304 B), uploads via blind voucher + Sphinx onion tunnel,
     * broadcasts E2EE PROFILE_KEY_SYNC to permitted peers, updates :8081 visibility pointer,
     * and crypto-shreds any superseded user avatar blob.
     */
    suspend fun uploadAndPublishUserAvatar(
        context: Context,
        cleanImageBytes: ByteArray,
        visibility: String = "CONTACTS_ONLY",
        rotateDays: Int = 0
    ): Result<AccountRecord> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        val plainCopy = cleanImageBytes.copyOf()
        var prepared: SovereignAvatarCrypto.PreparedAvatarUpload? = null
        try {
            if (plainCopy.isEmpty() || plainCopy.size > SovereignAvatarCrypto.MAX_AVATAR_IMAGE_BYTES) {
                return@withContext Result.failure(
                    IllegalArgumentException("Avatar image exceeds 256 KB stripped safety cap.")
                )
            }
            val verifiedBitmap = ChatFileHelper.decodeVerifiedAvatarBytes(plainCopy)
                ?: return@withContext Result.failure(
                    IllegalArgumentException("Invalid or corrupt avatar image payload.")
                )
            verifiedBitmap.recycle()

            val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            val accountDao = AccountDao(db)
            val account = accountDao.getAccount()
                ?: return@withContext Result.failure(IllegalStateException("Local account record unavailable."))
            if (account.isPanicLocked) {
                return@withContext Result.failure(SecurityException("Account is panic-locked."))
            }
            val identityKeys = IdentityKeyDao(db).getIdentityKeys()
                ?: return@withContext Result.failure(IllegalStateException("Identity keys unavailable."))

            val normalizedVisibility = normalizeVisibility(visibility)
            val safeRotateDays = normalizeRotateDays(rotateDays)
            val now = System.currentTimeMillis()
            val newVersion = maxOf(account.avatarVersion + 1L, now)

            val uploadBundle = SovereignAvatarCrypto.prepareUploadAndSign(
                scope = SovereignAvatarCrypto.AvatarScope.USER,
                targetId = account.accountId,
                signerAccountId = account.accountId,
                version = newVersion,
                cleanImageBytes = plainCopy,
                identityKeyRecord = identityKeys
            )
            prepared = uploadBundle

            val blindVoucher = SphinxFileTunnelClient.fetchUnlinkedBlindVoucher(appCtx)
            SphinxFileTunnelClient.uploadAvatarOverOnionTunnel(
                context = appCtx,
                blobId = uploadBundle.blobId,
                cipherBytes524304 = uploadBundle.cipherBytes524304,
                downloadAuthVerifierHex = uploadBundle.downloadAuthVerifierHex,
                shredAuthVerifierHex = uploadBundle.shredAuthVerifierHex,
                blindVoucher = blindVoucher,
                ttlMinutes = DEFAULT_AVATAR_TTL_MINUTES
            )

            val oldBlobId = account.avatarBlobId
            val oldShredToken = account.avatarShredToken
            val cachedFile = ChatFileHelper.persistVerifiedAvatarToCache(
                context = appCtx,
                cacheKey = "user_${account.accountId}",
                rawPlaintextBytes = plainCopy
            )
            val nextRotationAt = computeNextRotationAt(safeRotateDays, now)

            accountDao.updateAvatarState(
                accountId = account.accountId,
                blobId = uploadBundle.blobId,
                version = newVersion,
                visibility = normalizedVisibility,
                rootKey = uploadBundle.rootKey,
                shredToken = uploadBundle.ownerShredToken,
                localPath = cachedFile?.absolutePath ?: account.avatarLocalPath,
                rotateDays = safeRotateDays,
                nextRotationAt = nextRotationAt
            )

            // Update :8081 zero-knowledge visibility pointer (null blobId when CONTACTS_ONLY or NOBODY).
            val pointerBlobId = if (normalizedVisibility == "EVERYONE") uploadBundle.blobId else null
            val pointerResult = AccountRepository().updateAvatarPointer(
                context = appCtx,
                avatarBlobId = pointerBlobId,
                avatarVersion = newVersion,
                avatarVisibility = normalizedVisibility
            )
            if (pointerResult is NetworkResult.Failure) {
                Log.w(TAG, "Identity avatar pointer sync warning: ${pointerResult.message}")
            }

            // Broadcast signed E2EE PROFILE_KEY_SYNC (full key for CONTACTS_ONLY, tombstone for NOBODY).
            val outboundDescriptor = if (normalizedVisibility == "NOBODY") {
                SovereignAvatarCrypto.signDescriptor(
                    descriptor = SovereignAvatarCrypto.AvatarDescriptor(
                        scope = SovereignAvatarCrypto.AvatarScope.USER,
                        targetId = account.accountId,
                        signerAccountId = account.accountId,
                        version = newVersion,
                        removed = true,
                        updatedAt = now
                    ),
                    identityKeyRecord = identityKeys
                )
            } else {
                uploadBundle.descriptor
            }
            MessageRepository().broadcastProfileKeySync(
                context = appCtx,
                descriptor = outboundDescriptor,
                visibility = normalizedVisibility
            )

            if (!oldBlobId.isNullOrBlank() &&
                oldBlobId != uploadBundle.blobId &&
                !oldShredToken.isNullOrBlank()
            ) {
                runCatching {
                    SphinxFileTunnelClient.shredAvatarOverOnionTunnel(
                        context = appCtx,
                        blobId = oldBlobId,
                        ownerShredToken = oldShredToken
                    )
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    Log.w(TAG, "Old user avatar shred skipped/deferred ($oldBlobId): ${err.message}")
                }
            }

            val updated = accountDao.getAccount() ?: account.copy(
                avatarBlobId = uploadBundle.blobId,
                avatarVersion = newVersion,
                avatarVisibility = normalizedVisibility,
                avatarRootKey = uploadBundle.rootKey.copyOf(),
                avatarShredToken = uploadBundle.ownerShredToken,
                avatarLocalPath = cachedFile?.absolutePath ?: account.avatarLocalPath,
                avatarRotateDays = safeRotateDays,
                avatarNextRotationAt = nextRotationAt
            )
            Result.success(updated)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            SecureZeroizer.wipe(plainCopy)
            prepared?.let {
                SecureZeroizer.wipe(it.cipherBytes524304)
                SecureZeroizer.wipe(it.rootKey)
                SecureZeroizer.wipe(it.descriptor.rootKey)
            }
        }
    }

    /**
     * Removes the user's avatar: broadcasts signed tombstone PROFILE_KEY_SYNC,
     * clears :8081 pointer, shreds vault blob strictly via Sphinx onion tunnel, and wipes local cache.
     */
    suspend fun removeUserAvatar(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        try {
            val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            val accountDao = AccountDao(db)
            val account = accountDao.getAccount()
                ?: return@withContext Result.failure(IllegalStateException("Local account record unavailable."))
            val identityKeys = IdentityKeyDao(db).getIdentityKeys()

            val now = System.currentTimeMillis()
            val newVersion = maxOf(account.avatarVersion + 1L, now)
            val oldBlobId = account.avatarBlobId
            val oldShredToken = account.avatarShredToken
            val oldLocalPath = account.avatarLocalPath

            if (identityKeys?.mldsaPrivateKey != null) {
                val tombstone = SovereignAvatarCrypto.signDescriptor(
                    descriptor = SovereignAvatarCrypto.AvatarDescriptor(
                        scope = SovereignAvatarCrypto.AvatarScope.USER,
                        targetId = account.accountId,
                        signerAccountId = account.accountId,
                        version = newVersion,
                        removed = true,
                        updatedAt = now
                    ),
                    identityKeyRecord = identityKeys
                )
                runCatching {
                    MessageRepository().broadcastProfileKeySync(
                        context = appCtx,
                        descriptor = tombstone,
                        visibility = account.avatarVisibility
                    )
                }
            }

            AccountRepository().clearAvatarPointer(appCtx)

            if (!oldBlobId.isNullOrBlank() && !oldShredToken.isNullOrBlank()) {
                runCatching {
                    SphinxFileTunnelClient.shredAvatarOverOnionTunnel(
                        context = appCtx,
                        blobId = oldBlobId,
                        ownerShredToken = oldShredToken
                    )
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    Log.w(TAG, "User avatar shred skipped/deferred ($oldBlobId): ${err.message}")
                }
            }

            wipeAvatarCacheEntry(appCtx, oldLocalPath, "user_${account.accountId}")
            accountDao.updateAvatarState(
                accountId = account.accountId,
                blobId = null,
                version = newVersion,
                visibility = account.avatarVisibility,
                rootKey = null,
                shredToken = null,
                localPath = null,
                rotateDays = 0,
                nextRotationAt = 0L
            )
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Updates user avatar visibility ("CONTACTS_ONLY" / "NOBODY") and auto-rotation cadence (0, 7, 30 days).
     */
    suspend fun setUserAvatarPrivacyAndRotation(
        context: Context,
        visibility: String,
        rotateDays: Int
    ): Result<AccountRecord> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        try {
            val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            val accountDao = AccountDao(db)
            val account = accountDao.getAccount()
                ?: return@withContext Result.failure(IllegalStateException("Local account record unavailable."))
            if (account.isPanicLocked) {
                return@withContext Result.failure(SecurityException("Account is panic-locked."))
            }

            val normalizedVisibility = normalizeVisibility(visibility)
            val safeRotateDays = normalizeRotateDays(rotateDays)
            val now = System.currentTimeMillis()
            val nextRotationAt = if (!account.avatarLocalPath.isNullOrBlank() || !account.avatarBlobId.isNullOrBlank()) {
                computeNextRotationAt(safeRotateDays, now)
            } else {
                0L
            }

            if (normalizedVisibility == account.avatarVisibility) {
                accountDao.updateAvatarState(
                    accountId = account.accountId,
                    blobId = account.avatarBlobId,
                    version = account.avatarVersion,
                    visibility = normalizedVisibility,
                    rootKey = account.avatarRootKey,
                    shredToken = account.avatarShredToken,
                    localPath = account.avatarLocalPath,
                    rotateDays = safeRotateDays,
                    nextRotationAt = nextRotationAt
                )
                return@withContext Result.success(
                    accountDao.getAccount() ?: account.copy(
                        avatarVisibility = normalizedVisibility,
                        avatarRotateDays = safeRotateDays,
                        avatarNextRotationAt = nextRotationAt
                    )
                )
            }

            val newVersion = maxOf(account.avatarVersion + 1L, now)
            if (normalizedVisibility == "NOBODY") {
                throwIfAvatarRateLimited(
                    AccountRepository().updateAvatarPointer(
                        context = appCtx,
                        avatarBlobId = null,
                        avatarVersion = newVersion,
                        avatarVisibility = "NOBODY"
                    )
                )
                IdentityKeyDao(db).getIdentityKeys()?.takeIf { it.mldsaPrivateKey != null }?.let { ik ->
                    val tombstone = SovereignAvatarCrypto.signDescriptor(
                        descriptor = SovereignAvatarCrypto.AvatarDescriptor(
                            scope = SovereignAvatarCrypto.AvatarScope.USER,
                            targetId = account.accountId,
                            signerAccountId = account.accountId,
                            version = newVersion,
                            removed = true,
                            updatedAt = now
                        ),
                        identityKeyRecord = ik
                    )
                    runCatching {
                        MessageRepository().broadcastProfileKeySync(
                            context = appCtx,
                            descriptor = tombstone,
                            visibility = "NOBODY"
                        )
                    }
                }
                accountDao.updateAvatarState(
                    accountId = account.accountId,
                    blobId = account.avatarBlobId,
                    version = newVersion,
                    visibility = "NOBODY",
                    rootKey = account.avatarRootKey,
                    shredToken = account.avatarShredToken,
                    localPath = account.avatarLocalPath,
                    rotateDays = safeRotateDays,
                    nextRotationAt = nextRotationAt
                )
                return@withContext Result.success(accountDao.getAccount() ?: account)
            }

            // Transitioning to CONTACTS_ONLY or EVERYONE:
            if (account.avatarVisibility != "NOBODY" && !account.avatarBlobId.isNullOrBlank()) {
                val ptrBlobId = if (normalizedVisibility == "EVERYONE") account.avatarBlobId else null
                throwIfAvatarRateLimited(
                    AccountRepository().updateAvatarPointer(
                        context = appCtx,
                        avatarBlobId = ptrBlobId,
                        avatarVersion = newVersion,
                        avatarVisibility = normalizedVisibility
                    )
                )
                accountDao.updateAvatarState(
                    accountId = account.accountId,
                    blobId = account.avatarBlobId,
                    version = newVersion,
                    visibility = normalizedVisibility,
                    rootKey = account.avatarRootKey,
                    shredToken = account.avatarShredToken,
                    localPath = account.avatarLocalPath,
                    rotateDays = safeRotateDays,
                    nextRotationAt = nextRotationAt
                )
                return@withContext Result.success(accountDao.getAccount() ?: account)
            }

            // Switching from NOBODY -> CONTACTS_ONLY/EVERYONE: re-upload & mint a fresh blob + E2EE descriptor if local avatar exists.
            val localBytes = readVerifiedAvatarFileBytes(appCtx, account.avatarLocalPath)
            if (localBytes != null) {
                try {
                    return@withContext uploadAndPublishUserAvatar(
                        context = appCtx,
                        cleanImageBytes = localBytes,
                        visibility = normalizedVisibility,
                        rotateDays = safeRotateDays
                    )
                } finally {
                    SecureZeroizer.wipe(localBytes)
                }
            }

            val safeNoBlobVis = if (normalizedVisibility == "EVERYONE") "CONTACTS_ONLY" else normalizedVisibility
            AccountRepository().updateAvatarPointer(
                context = appCtx,
                avatarBlobId = null,
                avatarVersion = newVersion,
                avatarVisibility = safeNoBlobVis
            )
            accountDao.updateAvatarState(
                accountId = account.accountId,
                blobId = null,
                version = newVersion,
                visibility = safeNoBlobVis,
                rootKey = null,
                shredToken = null,
                localPath = null,
                rotateDays = safeRotateDays,
                nextRotationAt = 0L
            )
            Result.success(accountDao.getAccount() ?: account)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Encrypts, pads, uploads, and broadcasts an E2EE circular Group Icon (G1) via GROUP_META_UPDATE frames.
     */
    suspend fun uploadAndBroadcastGroupAvatar(
        context: Context,
        groupId: String,
        cleanImageBytes: ByteArray,
        rotateDays: Int = 0,
        excludeAccountIds: Set<String> = emptySet()
    ): Result<GroupRecord> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        val plainCopy = cleanImageBytes.copyOf()
        var prepared: SovereignAvatarCrypto.PreparedAvatarUpload? = null
        try {
            if (plainCopy.isEmpty() || plainCopy.size > SovereignAvatarCrypto.MAX_AVATAR_IMAGE_BYTES) {
                return@withContext Result.failure(
                    IllegalArgumentException("Group icon exceeds 256 KB stripped safety cap.")
                )
            }
            val verifiedBitmap = ChatFileHelper.decodeVerifiedAvatarBytes(plainCopy)
                ?: return@withContext Result.failure(
                    IllegalArgumentException("Invalid or corrupt group icon payload.")
                )
            verifiedBitmap.recycle()

            val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            val groupDao = GroupDao(db)
            val convDao = ConversationDao(db)
            val group = groupDao.getGroup(groupId)
                ?: return@withContext Result.failure(IllegalStateException("Group $groupId not found locally."))
            val myAccountId = SessionManager.getInstance(appCtx).getAccountId()
                ?: AccountDao(db).getAccount()?.accountId
                ?: return@withContext Result.failure(IllegalStateException("Authenticated account unavailable."))
            val identityKeys = IdentityKeyDao(db).getIdentityKeys()
                ?: return@withContext Result.failure(IllegalStateException("Identity keys unavailable."))

            val safeRotateDays = normalizeRotateDays(rotateDays)
            val now = System.currentTimeMillis()
            val newVersion = maxOf(group.groupAvatarVersion + 1L, now)

            val uploadBundle = SovereignAvatarCrypto.prepareUploadAndSign(
                scope = SovereignAvatarCrypto.AvatarScope.GROUP,
                targetId = groupId,
                signerAccountId = myAccountId,
                version = newVersion,
                cleanImageBytes = plainCopy,
                identityKeyRecord = identityKeys
            )
            prepared = uploadBundle

            val blindVoucher = SphinxFileTunnelClient.fetchUnlinkedBlindVoucher(appCtx)
            SphinxFileTunnelClient.uploadAvatarOverOnionTunnel(
                context = appCtx,
                blobId = uploadBundle.blobId,
                cipherBytes524304 = uploadBundle.cipherBytes524304,
                downloadAuthVerifierHex = uploadBundle.downloadAuthVerifierHex,
                shredAuthVerifierHex = uploadBundle.shredAuthVerifierHex,
                blindVoucher = blindVoucher,
                ttlMinutes = DEFAULT_AVATAR_TTL_MINUTES
            )

            val oldBlobId = group.groupAvatarBlobId
            val oldShredToken = group.groupAvatarShredToken
            val cachedFile = ChatFileHelper.persistVerifiedAvatarToCache(
                context = appCtx,
                cacheKey = "group_$groupId",
                rawPlaintextBytes = plainCopy
            )
            val localPath = cachedFile?.absolutePath ?: group.groupAvatarUri
            val nextRotationAt = computeNextRotationAt(safeRotateDays, now)

            MessageRepository().broadcastGroupMetaUpdate(
                context = appCtx,
                groupId = groupId,
                descriptor = uploadBundle.descriptor,
                excludedAccountIds = excludeAccountIds
            )

            groupDao.updateGroupAvatarState(
                groupId = groupId,
                avatarUri = localPath,
                blobId = uploadBundle.blobId,
                version = newVersion,
                rootKey = uploadBundle.rootKey,
                shredToken = uploadBundle.ownerShredToken,
                sha256 = uploadBundle.ciphertextSha256Hex,
                rotateDays = safeRotateDays,
                nextRotationAt = nextRotationAt
            )
            convDao.updatePeerAvatarState(
                peerAccountId = groupId,
                blobId = uploadBundle.blobId,
                version = newVersion,
                rootKey = uploadBundle.rootKey,
                localPath = localPath,
                sha256 = uploadBundle.ciphertextSha256Hex
            )

            if (!oldBlobId.isNullOrBlank() &&
                oldBlobId != uploadBundle.blobId &&
                !oldShredToken.isNullOrBlank()
            ) {
                runCatching {
                    SphinxFileTunnelClient.shredAvatarOverOnionTunnel(
                        context = appCtx,
                        blobId = oldBlobId,
                        ownerShredToken = oldShredToken
                    )
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    Log.w(TAG, "Old group avatar shred skipped/deferred ($oldBlobId): ${err.message}")
                }
            }

            Result.success(groupDao.getGroup(groupId) ?: group)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            SecureZeroizer.wipe(plainCopy)
            prepared?.let {
                SecureZeroizer.wipe(it.cipherBytes524304)
                SecureZeroizer.wipe(it.rootKey)
                SecureZeroizer.wipe(it.descriptor.rootKey)
            }
        }
    }

    /**
     * Rotates group avatar rootKey & blobId on TreeKEM epoch change (e.g., member removal) and
     * shreds the previous blob so evicted members cannot retain fetch capability.
     */
    suspend fun rotateGroupAvatarForEpoch(
        context: Context,
        groupId: String,
        excludedAccountIds: Set<String> = emptySet()
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        var plainBytes: ByteArray? = null
        try {
            val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            val group = GroupDao(db).getGroup(groupId) ?: return@withContext Result.success(false)
            plainBytes = readVerifiedAvatarFileBytes(appCtx, group.groupAvatarUri)
            if (plainBytes == null &&
                !group.groupAvatarBlobId.isNullOrBlank() &&
                group.groupAvatarRootKey != null &&
                group.groupAvatarRootKey.size == SovereignAvatarCrypto.ROOT_KEY_BYTES
            ) {
                val blobUuid = runCatching { UUID.fromString(group.groupAvatarBlobId) }.getOrNull()
                if (blobUuid != null) {
                    val derived = SovereignAvatarCrypto.deriveKeys(group.groupAvatarRootKey, blobUuid)
                    var cipher: ByteArray? = null
                    try {
                        cipher = SphinxFileTunnelClient.downloadAvatarOverOnionTunnel(
                            context = appCtx,
                            blobId = group.groupAvatarBlobId,
                            vaultReadToken = derived.vaultReadToken,
                            applyJitter = false
                        )
                        plainBytes = SovereignAvatarCrypto.decryptAndUnpadAvatar(
                            rootKey32 = group.groupAvatarRootKey,
                            blobUuid = blobUuid,
                            scope = SovereignAvatarCrypto.AvatarScope.GROUP,
                            targetId = groupId,
                            version = group.groupAvatarVersion,
                            cipherBytes = cipher,
                            expectedCiphertextSha256 = group.groupAvatarSha256
                        )
                    } finally {
                        cipher?.let { SecureZeroizer.wipe(it) }
                        derived.wipeSensitive()
                    }
                }
            }

            val bytesToRotate = plainBytes ?: return@withContext Result.success(false)
            val result = uploadAndBroadcastGroupAvatar(
                context = appCtx,
                groupId = groupId,
                cleanImageBytes = bytesToRotate,
                rotateDays = group.groupAvatarRotateDays,
                excludeAccountIds = excludedAccountIds
            )
            result.map { true }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            plainBytes?.let { SecureZeroizer.wipe(it) }
        }
    }

    suspend fun removeGroupAvatar(context: Context, groupId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        try {
            val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            val groupDao = GroupDao(db)
            val convDao = ConversationDao(db)
            val group = groupDao.getGroup(groupId)
                ?: return@withContext Result.failure(IllegalStateException("Group $groupId not found locally."))
            val myAccountId = SessionManager.getInstance(appCtx).getAccountId()
                ?: AccountDao(db).getAccount()?.accountId
                ?: return@withContext Result.failure(IllegalStateException("Authenticated account unavailable."))
            val identityKeys = IdentityKeyDao(db).getIdentityKeys()

            val now = System.currentTimeMillis()
            val newVersion = maxOf(group.groupAvatarVersion + 1L, now)
            val oldBlobId = group.groupAvatarBlobId
            val oldShredToken = group.groupAvatarShredToken
            val oldUri = group.groupAvatarUri

            if (identityKeys?.mldsaPrivateKey != null) {
                val tombstone = SovereignAvatarCrypto.signDescriptor(
                    descriptor = SovereignAvatarCrypto.AvatarDescriptor(
                        scope = SovereignAvatarCrypto.AvatarScope.GROUP,
                        targetId = groupId,
                        signerAccountId = myAccountId,
                        version = newVersion,
                        removed = true,
                        updatedAt = now
                    ),
                    identityKeyRecord = identityKeys
                )
                runCatching {
                    MessageRepository().broadcastGroupMetaUpdate(
                        context = appCtx,
                        groupId = groupId,
                        descriptor = tombstone
                    )
                }
            }

            if (!oldBlobId.isNullOrBlank() && !oldShredToken.isNullOrBlank()) {
                runCatching {
                    SphinxFileTunnelClient.shredAvatarOverOnionTunnel(
                        context = appCtx,
                        blobId = oldBlobId,
                        ownerShredToken = oldShredToken
                    )
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    Log.w(TAG, "Group avatar shred skipped/deferred ($oldBlobId): ${err.message}")
                }
            }

            wipeAvatarCacheEntry(appCtx, oldUri, "group_$groupId")
            groupDao.updateGroupAvatarState(
                groupId = groupId,
                avatarUri = null,
                blobId = null,
                version = newVersion,
                rootKey = null,
                shredToken = null,
                sha256 = null,
                rotateDays = 0,
                nextRotationAt = 0L
            )
            convDao.updatePeerAvatarState(
                peerAccountId = groupId,
                blobId = null,
                version = newVersion,
                rootKey = null,
                localPath = null,
                sha256 = null
            )
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Verifies and applies an inbound E2EE PROFILE_KEY_SYNC descriptor for a direct peer.
     */
    suspend fun handleInboundProfileKeySync(
        context: Context,
        senderAccountId: String,
        payloadBytes: ByteArray
    ): Boolean = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        val descriptor = runCatching { SovereignAvatarCrypto.AvatarDescriptor.deserialize(payloadBytes) }
            .getOrNull() ?: return@withContext false

        if (descriptor.scope != SovereignAvatarCrypto.AvatarScope.USER ||
            descriptor.targetId != senderAccountId ||
            descriptor.signerAccountId != senderAccountId
        ) {
            Log.w(TAG, "Rejected mismatched USER avatar descriptor from $senderAccountId")
            return@withContext false
        }

        val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
        val convDao = ConversationDao(db)
        val existingConv = convDao.getConversation(senderAccountId)
        if (existingConv != null && descriptor.version <= existingConv.peerAvatarVersion) {
            return@withContext false // Monotonic anti-rollback guard
        }

        val trustRecord = resolvePinnedPeerTrust(appCtx, senderAccountId)
        if (!SovereignAvatarCrypto.verifyDescriptor(descriptor, trustRecord)) {
            Log.w(TAG, "Rejected forged/unverified USER avatar descriptor from $senderAccountId")
            return@withContext false
        }

        if (descriptor.removed || descriptor.blobId.isNullOrBlank() || descriptor.rootKey.isEmpty()) {
            wipeAvatarCacheEntry(appCtx, existingConv?.peerAvatarLocalPath, "user_$senderAccountId")
            convDao.updatePeerAvatarState(
                peerAccountId = senderAccountId,
                blobId = null,
                version = descriptor.version,
                rootKey = null,
                localPath = null,
                sha256 = null
            )
            return@withContext true
        }

        val reuseCached = existingConv?.peerAvatarBlobId == descriptor.blobId &&
            existingConv.peerAvatarSha256.equals(descriptor.ciphertextSha256, ignoreCase = true) &&
            ChatFileHelper.isHealthyCachedAvatarFile(appCtx, existingConv.peerAvatarLocalPath)
        val initialLocalPath = if (reuseCached) existingConv?.peerAvatarLocalPath else null
        convDao.updatePeerAvatarState(
            peerAccountId = senderAccountId,
            blobId = descriptor.blobId,
            version = descriptor.version,
            rootKey = descriptor.rootKey,
            localPath = initialLocalPath,
            sha256 = descriptor.ciphertextSha256
        )

        if (!reuseCached) {
            fetchAndCacheAvatarOverOnionTunnel(appCtx, descriptor)
        }
        true
    }

    /**
     * Verifies and applies an inbound GROUP_META_UPDATE descriptor for a group chat icon.
     */
    suspend fun handleInboundGroupMetaUpdate(
        context: Context,
        senderAccountId: String,
        payloadBytes: ByteArray
    ): Boolean = withContext(Dispatchers.IO) {
        val descriptor = runCatching { SovereignAvatarCrypto.AvatarDescriptor.deserialize(payloadBytes) }
            .getOrNull() ?: return@withContext false
        applyVerifiedGroupAvatarDescriptor(
            context = context,
            senderAccountId = senderAccountId,
            descriptor = descriptor,
            allowFromCreatorInWelcome = false
        )
    }

    suspend fun applyVerifiedGroupAvatarDescriptor(
        context: Context,
        senderAccountId: String,
        descriptor: SovereignAvatarCrypto.AvatarDescriptor,
        allowFromCreatorInWelcome: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        if (descriptor.scope != SovereignAvatarCrypto.AvatarScope.GROUP ||
            descriptor.signerAccountId != senderAccountId
        ) {
            return@withContext false
        }

        val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
        val groupDao = GroupDao(db)
        val convDao = ConversationDao(db)
        val group = groupDao.getGroup(descriptor.targetId)

        if (!allowFromCreatorInWelcome) {
            if (group == null) return@withContext false
            val members = GroupMemberDao(db).getMembersForGroup(descriptor.targetId)
            val adminRoles = setOf("OWNER", "ADMIN", "CREATOR")
            val hasExplicitAdmins = members.any { it.role.uppercase() in adminRoles }
            val senderIsAuthorized = senderAccountId == group.creatorAccountId ||
                members.any { it.accountId == senderAccountId && (it.role.uppercase() in adminRoles || !hasExplicitAdmins) }
            if (!senderIsAuthorized) {
                Log.w(TAG, "Rejected unauthorized group avatar update from $senderAccountId for ${descriptor.targetId}")
                return@withContext false
            }
        }

        if (group != null && descriptor.version <= group.groupAvatarVersion) {
            return@withContext false
        }

        val trustRecord = resolvePinnedPeerTrust(appCtx, senderAccountId)
        if (!SovereignAvatarCrypto.verifyDescriptor(descriptor, trustRecord)) {
            Log.w(TAG, "Rejected forged/unverified GROUP avatar descriptor from $senderAccountId")
            return@withContext false
        }

        if (descriptor.removed || descriptor.blobId.isNullOrBlank() || descriptor.rootKey.isEmpty()) {
            wipeAvatarCacheEntry(appCtx, group?.groupAvatarUri, "group_${descriptor.targetId}")
            groupDao.updateGroupAvatarState(
                groupId = descriptor.targetId,
                avatarUri = null,
                blobId = null,
                version = descriptor.version,
                rootKey = null,
                shredToken = null,
                sha256 = null,
                rotateDays = group?.groupAvatarRotateDays ?: 0,
                nextRotationAt = 0L
            )
            convDao.updatePeerAvatarState(
                peerAccountId = descriptor.targetId,
                blobId = null,
                version = descriptor.version,
                rootKey = null,
                localPath = null,
                sha256 = null
            )
            return@withContext true
        }

        val reuseCached = group?.groupAvatarBlobId == descriptor.blobId &&
            group.groupAvatarSha256.equals(descriptor.ciphertextSha256, ignoreCase = true) &&
            ChatFileHelper.isHealthyCachedAvatarFile(appCtx, group.groupAvatarUri)
        val initialUri = if (reuseCached) group?.groupAvatarUri else null
        groupDao.updateGroupAvatarState(
            groupId = descriptor.targetId,
            avatarUri = initialUri,
            blobId = descriptor.blobId,
            version = descriptor.version,
            rootKey = descriptor.rootKey,
            shredToken = group?.groupAvatarShredToken,
            sha256 = descriptor.ciphertextSha256,
            rotateDays = group?.groupAvatarRotateDays ?: 0,
            nextRotationAt = group?.groupAvatarNextRotationAt ?: 0L
        )
        convDao.updatePeerAvatarState(
            peerAccountId = descriptor.targetId,
            blobId = descriptor.blobId,
            version = descriptor.version,
            rootKey = descriptor.rootKey,
            localPath = initialUri,
            sha256 = descriptor.ciphertextSha256
        )

        if (!reuseCached) {
            fetchAndCacheAvatarOverOnionTunnel(appCtx, descriptor)
        }
        true
    }

    /**
     * Fetches encrypted 524,304 B avatar over fail-closed Sphinx onion tunnel (with jitter),
     * verifies GCM + SHA-256 + magic bytes + 512x512 bounds, caches locally, and updates SQLCipher path.
     */
    suspend fun fetchAndCacheAvatarOverOnionTunnel(
        context: Context,
        descriptor: SovereignAvatarCrypto.AvatarDescriptor
    ): File? = withContext(Dispatchers.IO) {
        val blobId = descriptor.blobId ?: return@withContext null
        if (descriptor.rootKey.size != SovereignAvatarCrypto.ROOT_KEY_BYTES) return@withContext null
        val appCtx = context.applicationContext ?: context
        val dedupeKey = "${descriptor.scope.name}:${descriptor.targetId}:$blobId"

        val deferred = inFlightFetches.computeIfAbsent(dedupeKey) {
            scope.async {
                var cipherBytes: ByteArray? = null
                var plainBytes: ByteArray? = null
                var derived: SovereignAvatarCrypto.DerivedAvatarKeys? = null
                try {
                    val blobUuid = UUID.fromString(blobId)
                    derived = SovereignAvatarCrypto.deriveKeys(descriptor.rootKey, blobUuid)
                    cipherBytes = SphinxFileTunnelClient.downloadAvatarOverOnionTunnel(
                        context = appCtx,
                        blobId = blobId,
                        vaultReadToken = derived.vaultReadToken,
                        applyJitter = true
                    )
                    plainBytes = SovereignAvatarCrypto.decryptAndUnpadAvatar(
                        rootKey32 = descriptor.rootKey,
                        blobUuid = blobUuid,
                        scope = descriptor.scope,
                        targetId = descriptor.targetId,
                        version = descriptor.version,
                        cipherBytes = cipherBytes,
                        expectedCiphertextSha256 = descriptor.ciphertextSha256,
                        expectedPlaintextSha256 = descriptor.plaintextSha256
                    )
                    val cacheKey = if (descriptor.scope == SovereignAvatarCrypto.AvatarScope.USER) {
                        "user_${descriptor.targetId}"
                    } else {
                        "group_${descriptor.targetId}"
                    }
                    val cachedFile = ChatFileHelper.persistVerifiedAvatarToCache(
                        context = appCtx,
                        cacheKey = cacheKey,
                        rawPlaintextBytes = plainBytes
                    )
                    if (cachedFile != null) {
                        val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
                        if (descriptor.scope == SovereignAvatarCrypto.AvatarScope.USER) {
                            ConversationDao(db).updatePeerAvatarLocalPath(descriptor.targetId, cachedFile.absolutePath)
                        } else {
                            GroupDao(db).updateGroupAvatarLocalPath(descriptor.targetId, cachedFile.absolutePath)
                            ConversationDao(db).updatePeerAvatarLocalPath(descriptor.targetId, cachedFile.absolutePath)
                        }
                    }
                    cachedFile
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w(TAG, "Onion avatar fetch failed for ${descriptor.scope}/${descriptor.targetId}: ${e.message}")
                    null
                } finally {
                    cipherBytes?.let { SecureZeroizer.wipe(it) }
                    plainBytes?.let { SecureZeroizer.wipe(it) }
                    derived?.wipeSensitive()
                    inFlightFetches.remove(dedupeKey)
                }
            }
        }
        deferred.await()
    }

    suspend fun ensureCachedAvatarFresh(
        context: Context,
        scope: SovereignAvatarCrypto.AvatarScope,
        targetId: String
    ): File? = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        if (FileTransferRateLimiter.remainingCooldownSeconds("avatar_fetch") > 0) return@withContext null
        val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)

        val blobId: String?
        val version: Long
        val rootKey: ByteArray?
        val localPath: String?
        val expectedSha: String?
        val signerId: String
        if (scope == SovereignAvatarCrypto.AvatarScope.USER) {
            val conv = ConversationDao(db).getConversation(targetId) ?: return@withContext null
            blobId = conv.peerAvatarBlobId
            version = conv.peerAvatarVersion
            rootKey = conv.peerAvatarRootKey
            localPath = conv.peerAvatarLocalPath
            expectedSha = conv.peerAvatarSha256
            signerId = targetId
        } else {
            val group = GroupDao(db).getGroup(targetId) ?: return@withContext null
            blobId = group.groupAvatarBlobId
            version = group.groupAvatarVersion
            rootKey = group.groupAvatarRootKey
            localPath = group.groupAvatarUri
            expectedSha = group.groupAvatarSha256
            signerId = group.creatorAccountId
        }

        if (blobId.isNullOrBlank() || rootKey == null || rootKey.size != SovereignAvatarCrypto.ROOT_KEY_BYTES) {
            return@withContext null
        }

        val fileHealthy = !localPath.isNullOrBlank() &&
            !expectedSha.isNullOrBlank() &&
            ChatFileHelper.isHealthyCachedAvatarFile(appCtx, localPath)
        if (fileHealthy) {
            return@withContext File(localPath!!)
        }

        val descriptor = SovereignAvatarCrypto.AvatarDescriptor(
            scope = scope,
            targetId = targetId,
            signerAccountId = signerId,
            version = version,
            blobId = blobId,
            rootKey = rootKey.copyOf(),
            ciphertextSha256 = expectedSha.orEmpty()
        )
        try {
            fetchAndCacheAvatarOverOnionTunnel(appCtx, descriptor)
        } finally {
            SecureZeroizer.wipe(descriptor.rootKey)
        }
    }

    /**
     * Checks :8081 contact-gated metadata pointer so a contact revoking visibility to NOBODY
     * or clearing their avatar is honored even if an E2EE frame was missed.
     * Note: CONTACTS_ONLY always returns avatarBlobId = NULL on :8081 (pointer stays E2EE-only).
     */
    suspend fun refreshPeerAvatarPointerIfPermitted(
        context: Context,
        peerAccountId: String
    ) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        if (!NetworkModule.isOnline(appCtx)) return@withContext
        val result = AccountRepository().lookupContactAvatar(appCtx, peerAccountId)
        if (result is NetworkResult.Success) {
            val remote = result.data
            val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            val convDao = ConversationDao(db)
            val existing = convDao.getConversation(peerAccountId)
            val explicitlyRemovedOrHidden = remote.avatarVisibility.equals("NOBODY", ignoreCase = true) ||
                remote.avatarVersion == 0L ||
                (remote.avatarVisibility.equals("EVERYONE", ignoreCase = true) && remote.avatarBlobId.isNullOrBlank())
            if (explicitlyRemovedOrHidden &&
                existing != null &&
                !existing.peerAvatarBlobId.isNullOrBlank() &&
                remote.avatarVersion >= existing.peerAvatarVersion
            ) {
                wipeAvatarCacheEntry(appCtx, existing.peerAvatarLocalPath, "user_$peerAccountId")
                convDao.updatePeerAvatarState(
                    peerAccountId = peerAccountId,
                    blobId = null,
                    version = remote.avatarVersion,
                    rootKey = null,
                    localPath = null,
                    sha256 = null
                )
            }
        }
    }

    suspend fun rotateDueAvatarsIfNeeded(context: Context) = rotationMutex.withLock {
        val appCtx = context.applicationContext ?: context
        if (!NetworkModule.isOnline(appCtx)) return@withLock
        val cfg = CensorshipResilientTransportManager.getConfig(appCtx)
        if (!cfg.sphinxOnionRoutingEnabled) return@withLock

        val now = System.currentTimeMillis()
        val db = LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
        val account = AccountDao(db).getAccount()
        if (account != null &&
            !account.isPanicLocked &&
            account.avatarRotateDays > 0 &&
            account.avatarNextRotationAt in 1L..now &&
            !account.avatarLocalPath.isNullOrBlank()
        ) {
            val localBytes = readVerifiedAvatarFileBytes(appCtx, account.avatarLocalPath)
            if (localBytes != null) {
                try {
                    uploadAndPublishUserAvatar(
                        context = appCtx,
                        cleanImageBytes = localBytes,
                        visibility = account.avatarVisibility,
                        rotateDays = account.avatarRotateDays
                    )
                } finally {
                    SecureZeroizer.wipe(localBytes)
                }
            }
        }

        val myAccountId = account?.accountId ?: SessionManager.getInstance(appCtx).getAccountId()
        if (!myAccountId.isNullOrBlank()) {
            val groups = GroupDao(db).getAllActiveGroups()
            for (group in groups) {
                if (group.creatorAccountId == myAccountId &&
                    group.groupAvatarRotateDays > 0 &&
                    group.groupAvatarNextRotationAt in 1L..now &&
                    !group.groupAvatarUri.isNullOrBlank()
                ) {
                    val groupBytes = readVerifiedAvatarFileBytes(appCtx, group.groupAvatarUri)
                    if (groupBytes != null) {
                        try {
                            uploadAndBroadcastGroupAvatar(
                                context = appCtx,
                                groupId = group.groupId,
                                cleanImageBytes = groupBytes,
                                rotateDays = group.groupAvatarRotateDays
                            )
                        } finally {
                            SecureZeroizer.wipe(groupBytes)
                        }
                    }
                }
            }
        }
    }

    private suspend fun maybeDispatchDecoyChaff(context: Context) {
        val now = System.currentTimeMillis()
        if (nextChaffAtMs == 0L) {
            val jitterSpan = (CHAFF_MAX_INTERVAL_MS - CHAFF_MIN_INTERVAL_MS).toInt()
            nextChaffAtMs = now + CHAFF_MIN_INTERVAL_MS + secureRandom.nextInt(jitterSpan)
            return
        }
        if (now < nextChaffAtMs) return
        val cfg = CensorshipResilientTransportManager.getConfig(context)
        if (!cfg.sphinxOnionRoutingEnabled || !NetworkModule.isOnline(context)) return

        val jitterSpan = (CHAFF_MAX_INTERVAL_MS - CHAFF_MIN_INTERVAL_MS).toInt()
        nextChaffAtMs = now + CHAFF_MIN_INTERVAL_MS + secureRandom.nextInt(jitterSpan)
        SphinxFileTunnelClient.dispatchAvatarDecoyChaffOverOnionTunnel(context)
    }

    private fun throwIfAvatarRateLimited(result: NetworkResult<*>) {
        when (result) {
            is NetworkResult.Failure.RateLimited -> {
                throw FileTransferException(
                    reason = FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED,
                    message = result.message,
                    httpStatus = 429,
                    retryAfterSeconds = (result.retryAfterSeconds ?: 60L).toInt().coerceAtLeast(1)
                )
            }
            is NetworkResult.Failure.HttpError -> {
                if (result.code == 429) {
                    val parsed = SphinxFileTunnelClient.parseRetryAfterSeconds(
                        null,
                        result.rawError?.toByteArray(java.nio.charset.StandardCharsets.UTF_8)
                    )
                    throw FileTransferException(
                        reason = FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED,
                        message = result.message,
                        httpStatus = 429,
                        retryAfterSeconds = parsed ?: 60
                    )
                }
            }
            else -> {}
        }
    }

    private suspend fun resolvePinnedPeerTrust(context: Context, peerAccountId: String): PeerIdentityTrustRecord? {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val dao = PeerIdentityTrustDao(db)
        val existing = dao.getPeerTrust(peerAccountId)
        val hasPqc = existing?.pqcIdentityKeyPublic?.isNotEmpty() == true ||
            existing?.masterRecoveryPublicKey?.isNotEmpty() == true
        if (hasPqc) return existing
        MessageRepository().refreshPeerTrustState(context, peerAccountId)
        return dao.getPeerTrust(peerAccountId) ?: existing
    }

    private fun readVerifiedAvatarFileBytes(context: Context, localPath: String?): ByteArray? {
        if (localPath.isNullOrBlank()) return null
        return try {
            val bytes = ChatFileHelper.readVerifiedAvatarCacheBytes(context, localPath) ?: return null
            val bmp = ChatFileHelper.decodeVerifiedAvatarBytes(bytes)
            if (bmp == null) {
                SecureZeroizer.wipe(bytes)
                null
            } else {
                bmp.recycle()
                bytes
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun purgePeerAvatarLocalCache(context: Context, peerIdentifier: String) {
        val clean = peerIdentifier.trim()
        if (clean.isBlank()) return
        val appCtx = context.applicationContext ?: context
        val noAt = clean.removePrefix("@")
        val candidates = linkedSetOf(clean, noAt, "user_$clean", "user_$noAt")
        for (key in candidates) {
            wipeAvatarCacheEntry(appCtx, localPath = null, cacheKey = key)
        }
    }

    private fun wipeAvatarCacheEntry(context: Context, localPath: String?, cacheKey: String) {
        if (!localPath.isNullOrBlank()) {
            overwriteAndDelete(File(localPath))
        }
        val safe = cacheKey.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        for (dir in listOf(
            File(context.noBackupFilesDir, "avatar_cache"),
            File(context.filesDir, "avatar_cache"),
            File(context.cacheDir, "avatar_cache")
        )) {
            if (dir.exists()) {
                overwriteAndDelete(File(dir, "$safe.lqa"))
                overwriteAndDelete(File(dir, "$safe.jpg"))
                overwriteAndDelete(File(dir, "$safe.png"))
            }
        }
    }

    private fun overwriteAndDelete(file: File) {
        if (!file.exists() || !file.isFile) return
        try {
            val len = file.length()
            if (len > 0L) {
                RandomAccessFile(file, "rw").use { raf ->
                    raf.seek(0L)
                    raf.write(ByteArray(minOf(len.toInt(), 65_536)))
                    raf.fd.sync()
                }
            }
        } catch (_: Throwable) {}
        runCatching { file.delete() }
    }
}
