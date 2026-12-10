package app.platform.client.core.call.service

import android.content.Context
import app.platform.client.core.database.dao.ConversationDao
import app.platform.client.core.database.dao.MessageDao
import app.platform.client.core.database.dao.PeerIdentityTrustDao
import app.platform.client.core.database.dao.TransparencyAuditDao
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.database.security.DatabaseAuthRequiredException
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.core.session.SessionManager

/**
 * Local Zero-Trust Gate evaluated prior to ringing, answering, or initiating calls.
 *
 * Enforces:
 * 1. Session & SIM-binding integrity (`SimBindingManager.isSessionHardLocked`)
 * 2. Local encrypted blocklist suppression (`MessageDao.isUserBlocked`)
 * 3. Key Transparency split-view / equivocation lockout (`TransparencyAuditDao.getLatestEquivocationAlert`)
 * 4. Unverified peer identity key-rotation hold (`PeerIdentityTrustDao.keyChangedUnverified`)
 */
sealed class IncomingCallSecurityVerdict {
    data class Allowed(
        val resolvedDisplayName: String?,
        val deferredUntilUnlock: Boolean = false
    ) : IncomingCallSecurityVerdict()

    data class BlockedCaller(
        val accountId: String?
    ) : IncomingCallSecurityVerdict()

    data class KtEquivocationBlocked(
        val alertMessage: String
    ) : IncomingCallSecurityVerdict()

    data class UnverifiedKeyChangeBlocked(
        val peerName: String,
        val notice: String
    ) : IncomingCallSecurityVerdict()

    object HardLockedOrSessionMissing : IncomingCallSecurityVerdict()
}

object IncomingCallSecurityGuard {

    fun evaluateCallSecurity(
        context: Context,
        peerAccountId: String?,
        candidateDisplayName: String? = null
    ): IncomingCallSecurityVerdict {
        val appContext = context.applicationContext
        val sessionManager = SessionManager.getInstance(appContext)
        if (!sessionManager.isLoggedIn() ||
            SimBindingManager.isSessionHardLocked(appContext) ||
            SimBindingManager.isSimMissingOrMismatched(appContext)
        ) {
            return IncomingCallSecurityVerdict.HardLockedOrSessionMissing
        }

        val cleanPeerId = peerAccountId?.trim()?.takeIf { it.isNotBlank() }

        return try {
            val db = LithoqDatabase.getInstance(appContext).openWritableDatabase(appContext)

            val conversation = if (cleanPeerId != null) {
                runCatching {
                    ConversationDao(db).getAllConversations()
                        .firstOrNull { it.peerAccountId.equals(cleanPeerId, ignoreCase = true) }
                }.getOrNull()
            } else {
                null
            }

            val peerUsername = conversation?.peerUsername?.takeIf { it.isNotBlank() }
                ?: candidateDisplayName?.trim()?.takeIf { it.startsWith("@") }
            val resolvedName = candidateDisplayName?.trim()?.takeIf { it.isNotBlank() }
                ?: conversation?.peerDisplayName?.takeIf { it.isNotBlank() }

            // 1. Blocked-User Check (Account ID or @username)
            if (cleanPeerId != null || peerUsername != null) {
                val isBlocked = MessageDao(db).isUserBlocked(
                    accountId = cleanPeerId.orEmpty(),
                    username = peerUsername
                )
                if (isBlocked) {
                    return IncomingCallSecurityVerdict.BlockedCaller(cleanPeerId ?: peerUsername)
                }
            }

            // 2. Global Key Transparency Split-View / Equivocation Check
            val equivocationAlert = TransparencyAuditDao(db).getLatestEquivocationAlert()
                ?.takeIf { it.isNotBlank() }
            if (equivocationAlert != null) {
                return IncomingCallSecurityVerdict.KtEquivocationBlocked(equivocationAlert)
            }

            // 3. Per-Peer Unverified Key Rotation Check
            if (cleanPeerId != null) {
                val trust = PeerIdentityTrustDao(db).getPeerTrust(cleanPeerId)
                if (trust?.keyChangedUnverified == true) {
                    val notice = trust.continuityNotice?.takeIf { it.isNotBlank() }
                        ?: "Peer identity keys changed and have not been verified."
                    return IncomingCallSecurityVerdict.UnverifiedKeyChangeBlocked(
                        peerName = resolvedName ?: cleanPeerId,
                        notice = notice
                    )
                }
            }

            IncomingCallSecurityVerdict.Allowed(
                resolvedDisplayName = resolvedName,
                deferredUntilUnlock = false
            )
        } catch (_: DatabaseAuthRequiredException) {
            // Device biometrics/PIN window expired in Doze: hide caller metadata and re-check on Answer/unlock.
            IncomingCallSecurityVerdict.Allowed(
                resolvedDisplayName = null,
                deferredUntilUnlock = true
            )
        } catch (_: Exception) {
            IncomingCallSecurityVerdict.Allowed(
                resolvedDisplayName = candidateDisplayName?.trim()?.takeIf { it.isNotBlank() },
                deferredUntilUnlock = false
            )
        }
    }
}
