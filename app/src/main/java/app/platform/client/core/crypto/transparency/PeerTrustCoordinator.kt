package app.platform.client.core.crypto.transparency

import app.platform.client.core.database.dao.ConversationDao
import app.platform.client.core.database.dao.IdentityKeyRecord
import app.platform.client.core.database.dao.PeerIdentityTrustDao
import app.platform.client.core.database.dao.PeerIdentityTrustRecord
import app.platform.client.core.network.api.RecipientPrekeyBundlesResponse
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.util.Base64

data class PeerTrustEvaluation(
    val peerAccountId: String,
    val primaryDeviceId: String?,
    val peerEd25519Pub: ByteArray,
    val peerKyberPub: ByteArray,
    val identityChanged: Boolean,
    val continuityVerified: Boolean,
    val keyChangedUnverified: Boolean,
    val safetyNumber: String?,
    val isConversationVerified: Boolean,
    val noticeMessage: String?
)

sealed interface InboundHandshakeIdentityState {
    data object NeedsBundleFetch : InboundHandshakeIdentityState
    data class Trusted(val isConversationVerified: Boolean) : InboundHandshakeIdentityState
    data class KeyChangedNeedsBundleCheck(val priorMasterKey: ByteArray?) : InboundHandshakeIdentityState
}

/**
 * Coordinates Trust-On-First-Use (TOFU) pinning, ML-DSA-44 master-key continuity
 * verification across device reinstalls/rotations, and unverified key-reset blocking/warning.
 */
object PeerTrustCoordinator {

    fun checkInboundHandshakeIdentity(
        db: SQLiteDatabase,
        senderAccountId: String,
        aliceIdentityKeyPublic: ByteArray
    ): InboundHandshakeIdentityState {
        val trustDao = PeerIdentityTrustDao(db)
        val pinned = trustDao.getPeerTrust(senderAccountId) ?: return InboundHandshakeIdentityState.NeedsBundleFetch
        return if (pinned.identityKeyPublic.contentEquals(aliceIdentityKeyPublic)) {
            InboundHandshakeIdentityState.Trusted(isConversationVerified = !pinned.keyChangedUnverified)
        } else {
            InboundHandshakeIdentityState.KeyChangedNeedsBundleCheck(priorMasterKey = pinned.masterRecoveryPublicKey)
        }
    }

    /**
     * Marks a peer unverified when a key change is observed while offline or without valid bundle proof.
     */
    fun flagUnverifiedOfflineKeyChange(
        db: SQLiteDatabase,
        myAccountId: String,
        myKeys: IdentityKeyRecord?,
        peerAccountId: String,
        peerDeviceId: String?,
        newEd25519Pub: ByteArray
    ): String {
        val trustDao = PeerIdentityTrustDao(db)
        val convDao = ConversationDao(db)
        val pinned = trustDao.getPeerTrust(peerAccountId)
        val warning = "Security Alert: $peerAccountId initiated a new key without an offline-verifiable continuity proof. Verify Safety Number."

        val kyberBytes = pinned?.kyberIdentityKeyPublic ?: ByteArray(0)
        trustDao.savePeerTrust(
            PeerIdentityTrustRecord(
                peerAccountId = peerAccountId,
                peerDeviceId = peerDeviceId ?: pinned?.peerDeviceId,
                identityKeyPublic = newEd25519Pub,
                kyberIdentityKeyPublic = kyberBytes,
                masterRecoveryPublicKey = pinned?.masterRecoveryPublicKey,
                continuityVerified = false,
                keyChangedUnverified = true,
                continuityNotice = warning,
                updatedAt = System.currentTimeMillis()
            )
        )

        val existingConv = convDao.getConversation(peerAccountId)
        val updatedSafety = if (myKeys != null && kyberBytes.isNotEmpty()) {
            ContinuityAndGossipCodec.computeCanonicalSafetyNumber(
                myEd25519Pub = myKeys.ed25519PublicKey,
                myKyberPub = myKeys.kyberPublicKey,
                peerEd25519Pub = newEd25519Pub,
                peerKyberPub = kyberBytes
            )
        } else {
            existingConv?.safetyNumber ?: ""
        }
        if (existingConv != null) {
            convDao.updateSafetyNumberAndVerification(
                conversationId = existingConv.conversationId,
                safetyNumber = updatedSafety,
                isVerified = false
            )
        }
        return warning
    }

    /**
     * Evaluates a fetched RecipientPrekeyBundlesResponse against pinned peer identity & ML-DSA-44 master key.
     * - Unchanged keys: keeps current verification state.
     * - Changed keys WITH valid ML-DSA-44 continuity signature against pinned master key:
     *   auto-migrates keys cleanly and preserves trust ("Verified Re-Key Continuity").
     * - Changed keys WITHOUT valid continuity signature:
     *   resets conversation is_verified = 0 and flags keyChangedUnverified = true.
     */
    fun evaluateAndUpdatePeerBundles(
        db: SQLiteDatabase,
        myAccountId: String,
        myKeys: IdentityKeyRecord?,
        response: RecipientPrekeyBundlesResponse,
        preferredDeviceId: String? = null,
        expectedEd25519Pub: ByteArray? = null
    ): PeerTrustEvaluation? {
        val bundles = response.deviceBundles
        if (bundles.isEmpty()) return null

        val decoder = Base64.getDecoder()
        val bundle = when {
            expectedEd25519Pub != null -> bundles.firstOrNull { candidate ->
                try {
                    decoder.decode(candidate.identityKeyPublicBase64.trim()).contentEquals(expectedEd25519Pub)
                } catch (_: Exception) {
                    false
                }
            } ?: bundles.first()
            !preferredDeviceId.isNullOrBlank() -> bundles.firstOrNull { it.deviceId == preferredDeviceId } ?: bundles.first()
            else -> bundles.first()
        }

        val peerAccountId = response.recipientAccountId
        val newIk = try { decoder.decode(bundle.identityKeyPublicBase64.trim()) } catch (_: Exception) { return null }
        val newKyberIk = try { decoder.decode(bundle.kyberIdentityKeyPublicBase64.trim()) } catch (_: Exception) { return null }

        // If inbound handshake gave us a specific initiator key and the directory doesn't match it, treat as unverified mismatch
        if (expectedEd25519Pub != null && !newIk.contentEquals(expectedEd25519Pub)) {
            val warning = flagUnverifiedOfflineKeyChange(db, myAccountId, myKeys, peerAccountId, preferredDeviceId, expectedEd25519Pub)
            return PeerTrustEvaluation(
                peerAccountId = peerAccountId,
                primaryDeviceId = preferredDeviceId,
                peerEd25519Pub = expectedEd25519Pub,
                peerKyberPub = newKyberIk,
                identityChanged = true,
                continuityVerified = false,
                keyChangedUnverified = true,
                safetyNumber = null,
                isConversationVerified = false,
                noticeMessage = warning
            )
        }

        val incomingMasterPub = response.masterRecoveryPublicKeyBase64?.takeIf { it.isNotBlank() }?.let {
            try { decoder.decode(it.trim()) } catch (_: Exception) { null }
        }

        val trustDao = PeerIdentityTrustDao(db)
        val convDao = ConversationDao(db)
        val existingTrust = trustDao.getPeerTrust(peerAccountId)
        val existingConv = convDao.getConversation(peerAccountId)

        // Never allow a directory response to silently swap an already-pinned master recovery key
        val verificationMasterKey = existingTrust?.masterRecoveryPublicKey?.takeIf { it.isNotEmpty() } ?: incomingMasterPub
        val newPqcIk = bundle.pqcIdentityKeyPublicBase64?.takeIf { it.isNotBlank() }?.let {
            try { decoder.decode(it.trim()) } catch (_: Exception) { null }
        }

        val continuitySignatureValid = ContinuityAndGossipCodec.verifyDeviceContinuity(
            accountId = peerAccountId,
            deviceId = bundle.deviceId,
            identityKeyPublic = newIk,
            kyberIdentityKeyPublic = newKyberIk,
            continuitySignatureBase64 = bundle.continuitySignatureBase64,
            masterRecoveryPublicKey = verificationMasterKey,
            pqcIdentityKeyPublic = newPqcIk
        )

        val computedSafety = if (myKeys != null && myAccountId.isNotBlank()) {
            ContinuityAndGossipCodec.computeCanonicalSafetyNumber(
                myEd25519Pub = myKeys.ed25519PublicKey,
                myKyberPub = myKeys.kyberPublicKey,
                peerEd25519Pub = newIk,
                peerKyberPub = newKyberIk
            )
        } else {
            existingConv?.safetyNumber
        }

        if (existingTrust == null) {
            val notice = if (continuitySignatureValid) {
                "Verified: $peerAccountId device key is signed by their ML-DSA-44 master key."
            } else {
                null
            }
            trustDao.savePeerTrust(
                PeerIdentityTrustRecord(
                    peerAccountId = peerAccountId,
                    peerDeviceId = bundle.deviceId,
                    identityKeyPublic = newIk,
                    kyberIdentityKeyPublic = newKyberIk,
                    masterRecoveryPublicKey = verificationMasterKey,
                    continuityVerified = continuitySignatureValid,
                    keyChangedUnverified = false,
                    continuityNotice = notice,
                    updatedAt = System.currentTimeMillis(),
                    pqcIdentityKeyPublic = newPqcIk
                )
            )
            val finalVerified = existingConv?.isVerified ?: true
            if (existingConv != null && !computedSafety.isNullOrBlank()) {
                convDao.updateSafetyNumberAndVerification(existingConv.conversationId, computedSafety, finalVerified)
            }
            return PeerTrustEvaluation(
                peerAccountId = peerAccountId,
                primaryDeviceId = bundle.deviceId,
                peerEd25519Pub = newIk,
                peerKyberPub = newKyberIk,
                identityChanged = false,
                continuityVerified = continuitySignatureValid,
                keyChangedUnverified = false,
                safetyNumber = computedSafety,
                isConversationVerified = finalVerified,
                noticeMessage = notice
            )
        }

        val keysUnchanged = existingTrust.identityKeyPublic.contentEquals(newIk) &&
            (existingTrust.kyberIdentityKeyPublic.isEmpty() || existingTrust.kyberIdentityKeyPublic.contentEquals(newKyberIk))

        if (keysUnchanged) {
            val upgradedVerified = existingTrust.continuityVerified || continuitySignatureValid
            val resolvedMaster = verificationMasterKey ?: existingTrust.masterRecoveryPublicKey
            trustDao.savePeerTrust(
                existingTrust.copy(
                    peerDeviceId = bundle.deviceId,
                    kyberIdentityKeyPublic = newKyberIk,
                    masterRecoveryPublicKey = resolvedMaster,
                    continuityVerified = upgradedVerified,
                    updatedAt = System.currentTimeMillis(),
                    pqcIdentityKeyPublic = newPqcIk ?: existingTrust.pqcIdentityKeyPublic
                )
            )
            val convVerified = if (existingTrust.keyChangedUnverified) false else (existingConv?.isVerified ?: true)
            if (existingConv != null && !computedSafety.isNullOrBlank()) {
                convDao.updateSafetyNumberAndVerification(existingConv.conversationId, computedSafety, convVerified)
            }
            return PeerTrustEvaluation(
                peerAccountId = peerAccountId,
                primaryDeviceId = bundle.deviceId,
                peerEd25519Pub = newIk,
                peerKyberPub = newKyberIk,
                identityChanged = false,
                continuityVerified = upgradedVerified,
                keyChangedUnverified = existingTrust.keyChangedUnverified,
                safetyNumber = computedSafety,
                isConversationVerified = convVerified,
                noticeMessage = existingTrust.continuityNotice
            )
        }

        // Device keys CHANGED compared to pinned peer identity!
        return if (continuitySignatureValid) {
            val notice = "Device key rotated with verified ML-DSA-44 master continuity proof — trust preserved."
            trustDao.savePeerTrust(
                PeerIdentityTrustRecord(
                    peerAccountId = peerAccountId,
                    peerDeviceId = bundle.deviceId,
                    identityKeyPublic = newIk,
                    kyberIdentityKeyPublic = newKyberIk,
                    masterRecoveryPublicKey = verificationMasterKey,
                    continuityVerified = true,
                    keyChangedUnverified = false,
                    continuityNotice = notice,
                    updatedAt = System.currentTimeMillis(),
                    pqcIdentityKeyPublic = newPqcIk
                )
            )
            val preservedVerified = existingConv?.isVerified ?: true
            if (existingConv != null && !computedSafety.isNullOrBlank()) {
                convDao.updateSafetyNumberAndVerification(existingConv.conversationId, computedSafety, preservedVerified)
            }
            PeerTrustEvaluation(
                peerAccountId = peerAccountId,
                primaryDeviceId = bundle.deviceId,
                peerEd25519Pub = newIk,
                peerKyberPub = newKyberIk,
                identityChanged = true,
                continuityVerified = true,
                keyChangedUnverified = false,
                safetyNumber = computedSafety,
                isConversationVerified = preservedVerified,
                noticeMessage = notice
            )
        } else {
            val warning = "Security Alert: $peerAccountId's device key changed without a valid ML-DSA-44 continuity proof. Safety Number reset to unverified."
            trustDao.savePeerTrust(
                PeerIdentityTrustRecord(
                    peerAccountId = peerAccountId,
                    peerDeviceId = bundle.deviceId,
                    identityKeyPublic = newIk,
                    kyberIdentityKeyPublic = newKyberIk,
                    masterRecoveryPublicKey = existingTrust.masterRecoveryPublicKey ?: incomingMasterPub,
                    continuityVerified = false,
                    keyChangedUnverified = true,
                    continuityNotice = warning,
                    updatedAt = System.currentTimeMillis()
                )
            )
            if (existingConv != null && !computedSafety.isNullOrBlank()) {
                convDao.updateSafetyNumberAndVerification(existingConv.conversationId, computedSafety, isVerified = false)
            }
            PeerTrustEvaluation(
                peerAccountId = peerAccountId,
                primaryDeviceId = bundle.deviceId,
                peerEd25519Pub = newIk,
                peerKyberPub = newKyberIk,
                identityChanged = true,
                continuityVerified = false,
                keyChangedUnverified = true,
                safetyNumber = computedSafety,
                isConversationVerified = false,
                noticeMessage = warning
            )
        }
    }
}
