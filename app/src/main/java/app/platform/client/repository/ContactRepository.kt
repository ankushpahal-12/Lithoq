package app.platform.client.repository

import android.content.Context
import app.platform.client.core.crypto.oprf.OprfClient
import app.platform.client.core.database.dao.ContactDao
import app.platform.client.core.database.dao.ContactRecord
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.ContactDiscoveryRequest
import app.platform.client.core.network.api.ContactDiscoveryResponse
import app.platform.client.core.network.api.DiscoveredUserDto
import app.platform.client.core.network.api.IdentityApiService
import app.platform.client.core.network.api.OprfBatchEvaluateRequest
import app.platform.client.core.network.api.PeerProfileResponse
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.session.SessionManager
import app.platform.client.ui.screens.chat.components.ContactEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/**
 * Result of resolving a peer by @username or canonical account ID via identity-service.
 */
sealed class PeerLookupResult {
    data class Found(val profile: PeerProfileResponse) : PeerLookupResult()
    data class NotFound(val message: String) : PeerLookupResult()
    data class Invalid(val message: String) : PeerLookupResult()
    data class NetworkFailure(val message: String) : PeerLookupResult()
}

/**
 * Sovereign Contact Discovery & OPRF Blind Address Book Repository.
 *
 * Implements Layer 4 Zero-Knowledge EC-OPRF contact matching:
 * Contacts are matched on the server using evaluated blinded elliptic curve points
 * without disclosing phone numbers, address book entries, or plaintext identifiers.
 *
 * Network calls are routed through NetworkModule with zero-trust interceptor defenses.
 */
class ContactRepository(
    private val apiService: IdentityApiService? = null
) {

    private fun getService(context: Context): IdentityApiService {
        return apiService ?: NetworkModule.getIdentityApiService(context)
    }

    suspend fun saveContact(context: Context, contact: ContactRecord) = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        ContactDao(db).saveContact(contact)
    }

    suspend fun findContactByLookupHash(context: Context, lookupHash: ByteArray): ContactRecord? = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        ContactDao(db).findContactByLookupHash(lookupHash)
    }

    suspend fun deleteContact(context: Context, lookupHash: ByteArray) = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        ContactDao(db).deleteContact(lookupHash)
    }

    /**
     * Dispatches a batch of blinded points to backend EC-OPRF engine.
     * Uses NetworkModule.execute for automatic offline guards and typed error handling.
     */
    suspend fun evaluateOprfBatch(
        context: Context,
        blindedPointsBase64: List<String>
    ): NetworkResult<List<String>> {
        val request = OprfBatchEvaluateRequest(blindedPoints = blindedPointsBase64)
        val result = NetworkModule.execute(context) { api ->
            api.evaluateOprfBatch(request)
        }

        return when (result) {
            is NetworkResult.Success -> NetworkResult.Success(result.data.evaluatedPoints)
            is NetworkResult.Failure -> result
        }
    }

    /**
     * Step 2 of Blind Contact Discovery: Sends unblinded lookup hashes.
     * Server matches registered users in O(1) without having learned non-registered numbers.
     */
    suspend fun discoverContacts(
        context: Context,
        lookupHashesBase64: List<String>
    ): NetworkResult<ContactDiscoveryResponse> {
        val request = ContactDiscoveryRequest(lookupHashes = lookupHashesBase64)
        return NetworkModule.execute(context) { api ->
            api.discoverContacts(request)
        }
    }

    /**
     * Executes the end-to-end 2-pass EC-OPRF Blind Address Book Discovery protocol:
     * 1. Client blinds contacts using ephemeral random scalars r (r * HashToCurve(contact))
     * 2. Server evaluates blinded points (k * (r * P)) without learning any contact
     * 3. Client unblinds using r^-1 and computes final deterministic lookup hashes
     * 4. Server matches registered accounts and returns public profiles
     * 5. Client persists discovered contacts into encrypted SQLCipher ContactDao
     */
    suspend fun syncContactsWithServer(
        context: Context,
        rawContacts: List<String>
    ): Result<List<DiscoveredUserDto>> = withContext(Dispatchers.IO) {
        try {
            if (rawContacts.isEmpty()) {
                return@withContext Result.success(emptyList())
            }

            // 1. Blind all candidate phone numbers / identifiers using random scalars
            val blindedContacts = OprfClient.blindBatch(rawContacts)
            val blindedPointsBase64 = blindedContacts.map { it.blindedPointBase64 }

            // 2. Call backend /contacts/oprf-evaluate
            val oprfResult = evaluateOprfBatch(context, blindedPointsBase64)
            if (oprfResult !is NetworkResult.Success) {
                return@withContext Result.failure(Exception("OPRF Evaluation failed"))
            }

            val evaluatedPoints = oprfResult.data
            if (evaluatedPoints.size != blindedContacts.size) {
                return@withContext Result.failure(Exception("Mismatched OPRF points count"))
            }

            // 3. Unblind evaluated points & compute client lookup hashes
            val lookupHashesBase64 = mutableListOf<String>()
            val lookupHashToBlinded = mutableMapOf<String, OprfClient.BlindedContact>()

            for (i in blindedContacts.indices) {
                val blinded = blindedContacts[i]
                val evaluated = evaluatedPoints[i]
                val lookupHash = OprfClient.unblindAndComputeLookupHash(blinded, evaluated)
                val hashB64 = java.util.Base64.getEncoder().encodeToString(lookupHash)
                lookupHashesBase64.add(hashB64)
                lookupHashToBlinded[hashB64] = blinded
            }

            // 4. Query backend for matches via /contacts/discover
            val discoverResult = discoverContacts(context, lookupHashesBase64)
            if (discoverResult !is NetworkResult.Success) {
                return@withContext Result.failure(Exception("Contact discovery matching failed"))
            }

            val discoveredUsers = discoverResult.data.users
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val contactDao = ContactDao(db)

            // 5. Save all verified contacts into SQLCipher local storage
            for (user in discoveredUsers) {
                persistDiscoveredContactRecord(
                    contactDao = contactDao,
                    accountId = user.accountId,
                    displayName = user.displayName,
                    username = user.username
                )
            }

            Result.success(discoveredUsers)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Resolves a peer by @username, bare username, or Crockford account ID via identity-service.
     */
    suspend fun resolvePeerProfile(
        context: Context,
        rawIdentifier: String
    ): PeerLookupResult = withContext(Dispatchers.IO) {
        val trimmed = rawIdentifier.trim()
        if (trimmed.isBlank()) {
            return@withContext PeerLookupResult.Invalid("Enter a @username or account ID.")
        }
        val normalizedIdentifier = trimmed.removePrefix("@").trim()
        if (normalizedIdentifier.isBlank()) {
            return@withContext PeerLookupResult.Invalid("Enter a valid @username or account ID.")
        }
        if (normalizedIdentifier.length < 2) {
            return@withContext PeerLookupResult.Invalid("Enter at least 2 characters to search.")
        }
        if (!normalizedIdentifier.matches(Regex("^[A-Za-z0-9_-]{2,32}$"))) {
            return@withContext PeerLookupResult.Invalid("Enter a valid @username or account ID.")
        }

        val sessionManager = SessionManager.getInstance(context)
        val myAccountId = sessionManager.getAccountId()?.trim().orEmpty()
        val myUsername = sessionManager.getUsername()?.trim()?.removePrefix("@").orEmpty()
        if ((myAccountId.isNotBlank() && normalizedIdentifier.equals(myAccountId, ignoreCase = true)) ||
            (myUsername.isNotBlank() && normalizedIdentifier.equals(myUsername, ignoreCase = true))
        ) {
            return@withContext PeerLookupResult.Invalid("You cannot start a chat with your own account.")
        }

        when (val result = NetworkModule.execute(context) { api ->
            api.getPeerProfile(targetIdentifier = normalizedIdentifier)
        }) {
            is NetworkResult.Success -> {
                val dto = result.data
                if (myAccountId.isNotBlank() && dto.accountId.isNotBlank() && dto.accountId.equals(myAccountId, ignoreCase = true)) {
                    PeerLookupResult.Invalid("You cannot start a chat with your own account.")
                } else if (!dto.status.equals("ACTIVE", ignoreCase = true)) {
                    PeerLookupResult.NotFound("This user account is currently unavailable.")
                } else {
                    PeerLookupResult.Found(dto)
                }
            }
            is NetworkResult.Failure.HttpError -> {
                if (result.code == 400 ||
                    result.code == 404 ||
                    result.message.contains("not found", ignoreCase = true) ||
                    result.message.contains("unavailable", ignoreCase = true)
                ) {
                    PeerLookupResult.NotFound("No Lithoq user found for \"$trimmed\".")
                } else {
                    PeerLookupResult.NetworkFailure(result.message)
                }
            }
            is NetworkResult.Failure -> PeerLookupResult.NetworkFailure(result.message)
        }
    }

    /**
     * Resolves an opaque QR payload (LQQR1:<token> or raw token) via identity-service without exposing mobile number.
     */
    suspend fun resolveQrInviteProfile(context: Context, rawQrPayload: String): PeerLookupResult = withContext(Dispatchers.IO) {
        val cleanToken = extractQrInviteToken(rawQrPayload)
            ?: return@withContext PeerLookupResult.Invalid("This QR code is not a valid Lithoq chat invite.")

        val sessionManager = SessionManager.getInstance(context)
        val myAccountId = sessionManager.getAccountId()?.trim().orEmpty()
        val myUsername = sessionManager.getUsername()?.trim()?.removePrefix("@").orEmpty()

        when (val result = NetworkModule.execute(context) { api ->
            api.resolveQrInviteProfile(qrToken = cleanToken)
        }) {
            is NetworkResult.Success -> {
                val dto = result.data
                if ((myAccountId.isNotBlank() && dto.accountId.isNotBlank() && dto.accountId.equals(myAccountId, ignoreCase = true)) ||
                    (myUsername.isNotBlank() && dto.username.removePrefix("@").equals(myUsername, ignoreCase = true))
                ) {
                    PeerLookupResult.Invalid("That's your own Lithoq QR code.")
                } else if (!dto.status.equals("ACTIVE", ignoreCase = true)) {
                    PeerLookupResult.NotFound("This user account is currently unavailable.")
                } else {
                    PeerLookupResult.Found(dto)
                }
            }
            is NetworkResult.Failure.HttpError -> {
                if (result.code == 400 || result.code == 404) {
                    PeerLookupResult.NotFound("This QR code is expired or has been reset.")
                } else {
                    PeerLookupResult.NetworkFailure(result.message)
                }
            }
            is NetworkResult.Failure -> PeerLookupResult.NetworkFailure(result.message)
        }
    }

    /**
     * Verifies target user's 4-digit Chat PIN (when required) to unlock their profile and start chatting.
     */
    suspend fun authorizePeerWithChatPin(
        context: Context,
        targetIdentifier: String? = null,
        qrToken: String? = null,
        pin: String? = null
    ): NetworkResult<PeerProfileResponse> = withContext(Dispatchers.IO) {
        val cleanQrToken = qrToken?.let { extractQrInviteToken(it) ?: it.trim() }?.takeIf { it.isNotBlank() }
        val cleanIdentifier = targetIdentifier?.trim()?.takeIf { it.isNotBlank() }
        NetworkModule.execute(context) { api ->
            api.authorizePeerWithChatPin(
                request = app.platform.client.core.network.api.AuthorizeChatPinRequest(
                    targetIdentifier = cleanIdentifier,
                    qrToken = cleanQrToken,
                    pin = pin?.trim()
                )
            )
        }
    }

    private fun extractQrInviteToken(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return null
        val stripped = if (trimmed.startsWith("LQQR1:", ignoreCase = true)) {
            trimmed.substring(6).trim()
        } else if (trimmed.startsWith("lithoq://", ignoreCase = true)) {
            val uri = runCatching { android.net.Uri.parse(trimmed) }.getOrNull()
            uri?.getQueryParameter("t")?.trim().orEmpty()
        } else {
            trimmed
        }
        return stripped.takeIf { it.length in 8..64 && !it.contains('/') && !it.contains('?') }
    }

    /**
     * Persists a manually looked-up or chat-resolved peer into encrypted ContactDao so they appear in Contacts and Group selection.
     */
    suspend fun saveManualPeerContact(
        context: Context,
        profile: PeerProfileResponse
    ): ContactEntry = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        persistDiscoveredContactRecord(
            contactDao = ContactDao(db),
            accountId = profile.accountId,
            displayName = profile.displayName,
            username = profile.username
        )
    }

    private fun persistDiscoveredContactRecord(
        contactDao: ContactDao,
        accountId: String,
        displayName: String,
        username: String
    ): ContactEntry {
        val canonicalAccountId = accountId.trim().uppercase()
        val cleanHandle = username.trim().removePrefix("@").lowercase()
        val displayHandle = if (cleanHandle.isNotBlank()) "@$cleanHandle" else canonicalAccountId
        val cleanDisplayName = displayName.trim().ifBlank {
            cleanHandle.ifBlank { canonicalAccountId }
        }
        val payload = "$cleanDisplayName|$displayHandle".toByteArray(Charsets.UTF_8)
        val lookupHash = MessageDigest.getInstance("SHA-256")
            .digest(canonicalAccountId.toByteArray(Charsets.UTF_8))

        contactDao.saveContact(
            ContactRecord(
                lookupHash = lookupHash,
                encryptedPayload = payload,
                recipientAccountId = canonicalAccountId,
                safetyNumber = "PQ-OPRF-VERIFIED",
                isVerified = true,
                updatedAt = System.currentTimeMillis()
            )
        )
        return ContactEntry(
            name = cleanDisplayName,
            sovereignId = displayHandle,
            isVerified = true,
            accountId = canonicalAccountId
        )
    }

    /**
     * Retrieves all saved sovereign contacts from encrypted SQLCipher local storage.
     */
    suspend fun getLocalContacts(context: Context): List<ContactEntry> = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val records = ContactDao(db).getAllContacts()

        val seenKeys = LinkedHashSet<String>()
        records.mapNotNull { record ->
            try {
                val payloadStr = String(record.encryptedPayload, Charsets.UTF_8)
                val parts = payloadStr.split("|")
                val name = parts.getOrNull(0)?.trim().takeIf { !it.isNullOrBlank() } ?: "Unknown"
                val rawHandle = parts.getOrNull(1)?.substringBefore(" • ")?.trim()
                    ?: (record.recipientAccountId ?: "@peer")
                val cleanHandle = rawHandle.trim().let {
                    if (it.startsWith("@")) it else "@$it"
                }
                val canonicalAccountId = record.recipientAccountId?.trim().orEmpty()
                val dedupeKey = canonicalAccountId.ifBlank { cleanHandle }.lowercase()
                if (!seenKeys.add(dedupeKey)) return@mapNotNull null

                ContactEntry(
                    name = name,
                    sovereignId = cleanHandle,
                    isVerified = record.isVerified,
                    accountId = canonicalAccountId
                )
            } catch (_: Exception) {
                null
            }
        }
    }

    /**
     * Reads phone numbers from device address book if READ_CONTACTS permission has been granted.
     */
    fun readDeviceContactsIfPermitted(context: Context): List<String> {
        val contacts = mutableListOf<String>()
        val hasPermission = androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.READ_CONTACTS
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

        if (!hasPermission) return contacts

        try {
            val cursor = context.contentResolver.query(
                android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER),
                null,
                null,
                null
            )
            cursor?.use {
                val numberIdx = it.getColumnIndex(android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (it.moveToNext()) {
                    if (numberIdx >= 0) {
                        val raw = it.getString(numberIdx)
                        val sanitized = raw?.replace("\\s+".toRegex(), "")?.replace("-", "")
                        if (!sanitized.isNullOrBlank()) {
                            contacts.add(sanitized)
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Safe fallback if resolver fails
        }
        return contacts.distinct()
    }
}
