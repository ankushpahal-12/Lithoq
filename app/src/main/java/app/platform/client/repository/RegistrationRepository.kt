package app.platform.client.repository

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import app.platform.client.core.crypto.attestation.StrongBoxAttestor
import app.platform.client.core.crypto.mnemonic.Bip39Mnemonic
import app.platform.client.core.crypto.mnemonic.SovereignKeyDeriver
import app.platform.client.core.crypto.pow.HashcashSolver
import app.platform.client.core.crypto.pqc.MlKemEngine
import app.platform.client.core.crypto.prekey.PrekeyBundleGenerator
import app.platform.client.core.crypto.transparency.ContinuityAndGossipCodec
import app.platform.client.core.crypto.vault.HardwareSplitShareCustodyManager
import app.platform.client.core.database.dao.AccountDao
import app.platform.client.core.database.dao.AccountRecord
import app.platform.client.core.database.dao.IdentityKeyDao
import app.platform.client.core.database.dao.IdentityKeyRecord
import app.platform.client.core.database.dao.PrekeyDao
import app.platform.client.core.database.dao.PrekeyRecord
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.*
import app.platform.client.core.network.dpop.DPoPProofSigner
import app.platform.client.core.network.model.extractTokenFromUrlOrRaw
import app.platform.client.core.notifications.PushNotificationCoordinator
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.core.session.SessionManager
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import retrofit2.Response
import java.security.MessageDigest
import java.util.Base64

class OtpRateLimitException(
    message: String,
    val retryAfterSeconds: Long,
    val attemptsRemaining: Int? = null,
    val resendsRemaining: Int? = null
) : Exception(message)

internal fun extractRepositoryErrorException(response: Response<*>, fallback: String): Exception {
    val rawBody = try {
        response.errorBody()?.string()?.trim()
    } catch (_: Exception) {
        null
    }
    val parsed = if (!rawBody.isNullOrBlank()) {
        try { Json.parseToJsonElement(rawBody).jsonObject } catch (_: Exception) { null }
    } else null

    val message = parsed?.get("message")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        ?: rawBody?.takeIf { it.isNotBlank() }
        ?: "$fallback (${response.code()})"

    if (response.code() == 429) {
        val headerRetry = response.headers()["Retry-After"]?.toLongOrNull()
        val jsonRetry = parsed?.get("retryAfterSeconds")?.jsonPrimitive?.contentOrNull?.toLongOrNull()
        val retryAfter = (jsonRetry ?: headerRetry ?: 60L).coerceAtLeast(1L)
        val attemptsLeft = parsed?.get("attemptsRemaining")?.jsonPrimitive?.contentOrNull?.toIntOrNull()
        val resendsLeft = parsed?.get("resendsRemaining")?.jsonPrimitive?.contentOrNull?.toIntOrNull()
        return OtpRateLimitException(message, retryAfter, attemptsLeft, resendsLeft)
    }
    return Exception(message)
}

/**
 * Sovereign Account Registration Repository.
 *
 * Coordinates the full zero-trust onboarding lifecycle:
 * 1. Step 1: Contact Challenge Dispatch (Phone/Email OTP or SNA)
 * 2. Step 2: OTP / SNA Proof Verification -> Registration Credential Token
 * 3. Step 3: Real-time Username Availability & Reservation
 * 4. Step 4: High-Entropy BIP-39 24-Word Generation & Sovereign Key Derivation
 * 5. Step 5: Hardware Attestation, Hybrid Pre-Keys, Hashcash PoW & Final Creation
 * 6. Local Persistence: SQLCipher Encrypted Database + Secure Session Storage
 */
class RegistrationRepository(
    private val apiService: IdentityApiService? = null
) {

    private fun getService(context: Context): IdentityApiService {
        return apiService ?: NetworkModule.getIdentityApiService(context)
    }

    private fun extractErrorException(response: Response<*>, fallback: String): Exception =
        extractRepositoryErrorException(response, fallback)

    private fun extractErrorMessage(response: Response<*>, fallback: String): String {
        return extractErrorException(response, fallback).message ?: fallback
    }

    private suspend fun solvePreemptivePow(service: IdentityApiService): Pair<String?, String?> =
        solveRegistrationPowWithFallback(service)

    internal suspend fun solveRegistrationPowWithFallback(
        service: IdentityApiService,
        difficulty: Int = 4
    ): Pair<String?, String?> {
        return try {
            val regPowRes = try {
                service.requestRegistrationPowChallenge(difficulty = difficulty)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                null
            }
            val pow = if (regPowRes != null && regPowRes.isSuccessful && regPowRes.body() != null) {
                regPowRes.body()
            } else {
                val authPowRes = service.requestPowChallenge(difficulty = difficulty)
                if (authPowRes.isSuccessful) authPowRes.body() else null
            }
            if (pow != null) {
                val solution = HashcashSolver.solve(
                    challengeId = pow.challengeId,
                    challenge = pow.challenge,
                    requiredPrefix = pow.prefix
                )
                solution.challengeId to solution.nonce
            } else {
                null to null
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            runCatching {
                Log.w("RegistrationRepository", "Preemptive PoW fetch/solve failed; relying on 428 retry: ${e.message}")
            }
            null to null
        }
    }

    /**
     * Generates a pristine 24-word Sovereign mnemonic phrase from 256 bits of CSPRNG entropy.
     */
    fun generateMnemonic(): List<String> {
        return Bip39Mnemonic.generateMnemonic()
    }

    /**
     * Step 1: Dispatches an OTP verification challenge to the user's phone or email.
     */
    suspend fun sendVerificationCode(
        context: Context,
        contact: String,
        numberChangePermit: String? = null
    ): Result<SendOtpResponse> = withContext(Dispatchers.IO) {
        try {
            val service = getService(context)

            // Preemptively fetch and solve Hashcash mPoW challenge to pass backend PowVerificationFilter
            val (powChallengeId, powNonce) = solvePreemptivePow(service)

            val response = service.sendOtp(
                powChallengeId = powChallengeId,
                powNonce = powNonce,
                request = SendOtpRequest(contact = contact.trim()),
                numberChangePermit = numberChangePermit
            )
            if (response.isSuccessful && response.body() != null) {
                Result.success(response.body()!!)
            } else {
                Result.failure(extractErrorException(response, "Failed to send verification code"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Step 2: Verifies the 6-digit OTP code and receives the registration token.
     */
    suspend fun verifyOtp(
        context: Context,
        challengeId: String?,
        otp: String,
        contact: String? = null
    ): Result<VerifyOtpResponse> = withContext(Dispatchers.IO) {
        try {
            val service = getService(context)
            val response = service.verifyOtp(
                VerifyOtpRequest(
                    challengeId = challengeId,
                    otp = otp.trim(),
                    contact = contact?.trim()
                )
            )
            if (response.isSuccessful && response.body() != null) {
                Result.success(response.body()!!)
            } else {
                Result.failure(extractErrorException(response, "Invalid verification code"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Step 1 & 2 (Alternative): Silent Network Authentication (SNA / GSMA CAMARA).
     * Initiates a session, dispatches the carrier callback (over cellular radio when
     * available, falling back to the active server base URL), and exchanges for a
     * registrationToken + attestationNonce without an SMS code.
     */
    suspend fun verifyPhoneViaSna(
        context: Context,
        phone: String,
        numberChangePermit: String? = null,
        allowDebugNonCellularFallback: Boolean = true
    ): Result<VerifyOtpResponse> = withContext(Dispatchers.IO) {
        try {
            val service = getService(context)
            val (powChallengeId, powNonce) = solvePreemptivePow(service)

            val initRes = service.initiateSna(
                request = InitiateSnaRequest(contact = phone.trim()),
                powChallengeId = powChallengeId,
                powNonce = powNonce,
                numberChangePermit = numberChangePermit
            )
            if (!initRes.isSuccessful || initRes.body() == null) {
                return@withContext Result.failure(
                    extractErrorException(initRes, "Unable to initiate Silent Network Authentication")
                )
            }

            val snaSession = initRes.body()!!
            val resolvedCallbackUrl = resolveSnaCheckUrl(snaSession.checkUrl, snaSession.snaSessionId)
            val cellularMatched = triggerCallbackOverCellular(context, resolvedCallbackUrl)

            if (!cellularMatched) {
                if (!allowDebugNonCellularFallback || !app.platform.client.core.network.NetworkEnvironmentConfig.isDebugBuild) {
                    return@withContext Result.failure(
                        Exception("Cellular carrier verification unavailable.")
                    )
                }
                val callbackSig = try {
                    android.net.Uri.parse(resolvedCallbackUrl).getQueryParameter("sig")
                } catch (_: Exception) {
                    null
                }
                val callbackRes = service.snaCallback(snaSession.snaSessionId, callbackSig)
                if (!callbackRes.isSuccessful) {
                    return@withContext Result.failure(
                        extractErrorException(callbackRes, "Cellular callback verification failed")
                    )
                }
            }

            val verifyRes = service.verifySna(
                request = VerifySnaRequest(snaSessionId = snaSession.snaSessionId),
                numberChangePermit = numberChangePermit
            )
            if (verifyRes.isSuccessful && verifyRes.body() != null) {
                Result.success(verifyRes.body()!!)
            } else {
                Result.failure(
                    extractErrorException(verifyRes, "Cellular identity verification incomplete")
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        internal fun resolveSnaCheckUrl(checkUrl: String, sessionId: String): String {
            val base = NetworkModule.baseUrl.removeSuffix("/")
            val trimmed = checkUrl.trim()
            if (trimmed.startsWith("/")) return "$base$trimmed"
            if (trimmed.isBlank()) return "$base/api/v1/accounts/sna/callback?session=$sessionId"
            val parsed = try { java.net.URI(trimmed) } catch (_: Exception) { null }
            if (parsed != null && (parsed.host.equals("localhost", ignoreCase = true) || parsed.host == "127.0.0.1")) {
                val path = parsed.rawPath?.takeIf { it.isNotBlank() } ?: "/api/v1/accounts/sna/callback"
                val query = parsed.rawQuery?.takeIf { it.isNotBlank() }?.let { "?$it" } ?: "?session=$sessionId"
                return "$base$path$query"
            }
            return trimmed
        }

        internal suspend fun triggerCallbackOverCellular(context: Context, callbackUrl: String): Boolean {
            return try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return false
                val request = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .build()

                val network: Network = withTimeoutOrNull(3500L) {
                    suspendCancellableCoroutine<Network?> { cont ->
                        val callback = object : ConnectivityManager.NetworkCallback() {
                            override fun onAvailable(net: Network) {
                                try { cm.unregisterNetworkCallback(this) } catch (_: Exception) {}
                                if (cont.isActive) cont.resume(net)
                            }
                            override fun onUnavailable() {
                                try { cm.unregisterNetworkCallback(this) } catch (_: Exception) {}
                                if (cont.isActive) cont.resume(null)
                            }
                        }
                        try {
                            cm.requestNetwork(request, callback)
                            cont.invokeOnCancellation {
                                try { cm.unregisterNetworkCallback(callback) } catch (_: Exception) {}
                            }
                        } catch (_: Exception) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                } ?: return false

                val conn = (network.openConnection(java.net.URL(callbackUrl)) as? java.net.HttpURLConnection)
                    ?: return false
                try {
                    conn.connectTimeout = 3000
                    conn.readTimeout = 3000
                    conn.requestMethod = "GET"
                    val code = conn.responseCode
                    code in 200..299
                } finally {
                    conn.disconnect()
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    /**
     * Step 2 (Alternative): Verifies an email magic link or token via
     * GET /api/v1/accounts/magic-verify?token=<magicToken>.
     */
    suspend fun verifyMagicLinkToken(
        context: Context,
        rawTokenOrUrl: String
    ): Result<VerifyOtpResponse> = withContext(Dispatchers.IO) {
        try {
            val token = extractTokenFromUrlOrRaw(rawTokenOrUrl)
            if (token.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Magic verification token is required."))
            }
            val service = getService(context)
            val response = service.magicVerify(token)
            if (response.isSuccessful && response.body() != null) {
                Result.success(response.body()!!)
            } else {
                Result.failure(Exception(extractErrorMessage(response, "Invalid or expired magic verification link")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Step 3A: Checks whether the chosen username is available on the backend.
     */
    suspend fun checkUsernameAvailability(
        context: Context,
        username: String
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val service = getService(context)
            val response = service.checkUsernameAvailability(username.trim().lowercase())
            if (response.isSuccessful && response.body() != null) {
                Result.success(response.body()!!.available)
            } else {
                Result.failure(Exception(extractErrorMessage(response, "Unable to verify username availability")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Step 3B: Temporarily reserves the chosen username for 10 minutes.
     */
    suspend fun reserveUsername(
        context: Context,
        username: String,
        registrationToken: String
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val service = getService(context)
            val authHeader = "Bearer ${registrationToken.trim()}"
            val response = service.reserveUsername(authHeader, username.trim().lowercase())
            Result.success(response.isSuccessful)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Step 4 & 5: Complete Atomic Account Registration.
     *
     * Derives all sovereign cryptographic keys, performs hardware attestation,
     * solves micro-PoW puzzle, commits to backend, and stores keys in encrypted SQLCipher DB.
     */
    suspend fun registerAccount(
        context: Context,
        username: String,
        displayName: String,
        registrationToken: String,
        mnemonicWords: List<String>,
        recoveryEmail: String? = null,
        attestationNonce: String? = null
    ): Result<AuthSessionResponse> = withContext(Dispatchers.Default) {
        var seed: ByteArray? = null
        var ikCurvePriv: ByteArray? = null
        var ikKyberPriv: ByteArray? = null
        var ikMldsaPriv: ByteArray? = null
        var mlDsaPriv: ByteArray? = null
        var pqBackupPriv: ByteArray? = null

        try {
            val sessionManager = SessionManager.getInstance(context)
            val deviceId = sessionManager.getDeviceId()
            val b64 = Base64.getEncoder()

            // 1. Derive 64-byte master seed via PBKDF2-HMAC-SHA512 (2048 rounds)
            seed = Bip39Mnemonic.toSeed(mnemonicWords)

            // 2. Sovereign Key Derivation: ML-DSA Master Key + Curve25519 Identity Key + Argon2 Salt
            val sovereignKeys = SovereignKeyDeriver.deriveAll(seed)
            mlDsaPriv = sovereignKeys.mlDsaMasterKeyPair.privateKey
            ikCurvePriv = sovereignKeys.curve25519IdentityKeyPair.privateKey
            pqBackupPriv = sovereignKeys.backupMlKemKeyPair?.privateKey

            // 3. Post-Quantum ML-KEM-1024 Identity Key Generation
            val kyberIdentityKeyPair = MlKemEngine.generateKeyPair()
            ikKyberPriv = kyberIdentityKeyPair.privateKey

            // 4. Generate Initial Hybrid Pre-Key Bundle (Curve25519 + Kyber-1024 + ML-DSA-44 dual sigs + 100 OTPKs)
            val prekeyBundle = PrekeyBundleGenerator.generateInitialBundle(
                identityKeyPair = sovereignKeys.curve25519IdentityKeyPair,
                kyberIdentityKeyPair = kyberIdentityKeyPair,
                signedPrekeyId = 1,
                otpkCount = 100
            )
            ikMldsaPriv = prekeyBundle.pqcIdentityKeyPair.privateKey
            val b64Bundle = PrekeyBundleGenerator.toBase64Bundle(prekeyBundle)
            val networkPrekeys = PrekeyBundleGenerator.toNetworkPrekeys(prekeyBundle)

            // 5. Derive Hardware DPoP Thumbprint & Ephemeral Composite Attestation Challenge
            val targetUri = "${NetworkModule.baseUrl.removeSuffix("/")}/api/v1/accounts"
            val dpopJkt = try {
                DPoPProofSigner.getJwkThumbprint()
            } catch (_: Exception) {
                null
            }

            // Anti-Replay: Retrieve or pre-flight fetch ephemeral server attestation nonce
            val service = getService(context)
            val serverNonce = attestationNonce ?: try {
                val chalRes = service.getAttestationChallenge(authHeader = "Bearer ${registrationToken.trim()}")
                if (chalRes.isSuccessful && chalRes.body() != null) {
                    chalRes.body()!!.attestationNonce
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            }

            val isDebug = app.platform.client.core.network.NetworkEnvironmentConfig.isDebugBuild
            if (!isDebug && serverNonce.isNullOrBlank()) {
                return@withContext Result.failure(
                    SecurityException("FAIL-CLOSED RELEASE POLICY: Ephemeral server attestation nonce is required.")
                )
            }

            // Cryptographic Attestation-to-Identity Binding:
            // challenge = SHA-256(serverNonce || dpopJkt || identityKeyPublic)
            // Because Google Keymaster Root CA signs this challenge inside the leaf certificate,
            // verifying that certificate mathematically proves that the exact DPoP key and
            // Signal Identity Key were authorized inside that device's StrongBox chip.
            val dynamicChallengeNonce = if (serverNonce != null && dpopJkt != null) {
                val composite = "$serverNonce:$dpopJkt:${b64Bundle.identityKeyPublic.trim()}"
                MessageDigest.getInstance("SHA-256").digest(composite.toByteArray(Charsets.UTF_8))
            } else if (dpopJkt != null) {
                val composite = "${registrationToken.trim()}:$deviceId:$dpopJkt:${b64Bundle.identityKeyPublic.trim()}"
                MessageDigest.getInstance("SHA-256").digest(composite.toByteArray(Charsets.UTF_8))
            } else {
                deviceId.toByteArray(Charsets.UTF_8)
            }

            // 6. Silicon Hardware Attestation (StrongBox / TEE) + Biometric/Screen-Lock Enforcement
            val deviceSecurity = StrongBoxAttestor.checkDeviceSecurity(context)
            if (!deviceSecurity.isDeviceSecure) {
                android.util.Log.w(
                    "RegistrationRepository",
                    "StrongBox Security Alert: ${deviceSecurity.securityMessage}"
                )
            }

            val certChainBase64 = try {
                val attestationResult = StrongBoxAttestor().generateAttestation(
                    challengeNonce = dynamicChallengeNonce,
                    context = context
                )
                attestationResult.certificateChainBase64
            } catch (e: Exception) {
                Log.w("RegistrationRepository", "Hardware attestation unavailable on this device: ${e.message}")
                if (!isDebug) {
                    return@withContext Result.failure(
                        SecurityException("FAIL-CLOSED RELEASE POLICY: Hardware KeyStore attestation is required (${e.message}).")
                    )
                }
                emptyList()
            }

            if (!isDebug && certChainBase64.isEmpty()) {
                return@withContext Result.failure(
                    SecurityException("FAIL-CLOSED RELEASE POLICY: StrongBox/TEE certificate chain cannot be empty.")
                )
            }

            // 6B. Google Play Integrity Client Verdict (bound to server ephemeral nonce)
            val playIntegrityResult = app.platform.client.core.crypto.attestation.PlayIntegrityAttestor
                .requestIntegrityVerdict(
                    context = context,
                    serverNonce = serverNonce,
                    fallbackMaterial = "${registrationToken.trim()}:$deviceId"
                )
            if (!isDebug && playIntegrityResult.token.isNullOrBlank()) {
                return@withContext Result.failure(
                    SecurityException(
                        playIntegrityResult.failureReason
                            ?: "FAIL-CLOSED RELEASE POLICY: Valid Google Play Integrity token is required."
                    )
                )
            }

            // 7. Micro Proof-of-Work (mPoW) Anti-Spam Challenge
            val (powChallengeId, powNonce) = solvePreemptivePow(service)
            SimBindingManager.invalidateCache()
            val simSnapshot = SimBindingManager.getSnapshot(context, forceRefresh = true)
            if (!simSnapshot.permissionGranted || !simSnapshot.simPresent || simSnapshot.simState == "ABSENT") {
                return@withContext Result.failure(
                    IllegalStateException("An active SIM card matching your mobile number is required to register.")
                )
            }

            // 8. Dispatch CreateAccountRequest to backend
            val createRequest = CreateAccountRequest(
                username = username.trim().lowercase(),
                displayName = displayName.trim(),
                registrationToken = registrationToken.trim(),
                deviceName = "${Build.MANUFACTURER} ${Build.MODEL}",
                deviceFingerprint = deviceId,
                recoveryEmail = recoveryEmail?.trim(),
                masterRecoveryPublicKey = b64.encodeToString(sovereignKeys.mlDsaMasterKeyPair.publicKey),
                identityKeyPublic = b64Bundle.identityKeyPublic,
                kyberIdentityKeyPublic = b64Bundle.kyberIdentityKeyPublic,
                signedPrekeyId = prekeyBundle.signedPrekeyId,
                signedPrekeyPublic = b64Bundle.signedPrekeyPublic,
                signedPrekeySignature = b64Bundle.signedPrekeySignature,
                kyberSignedPrekeyPublic = b64Bundle.kyberSignedPrekeyPublic,
                kyberSignedPrekeySignature = b64Bundle.kyberSignedPrekeySignature,
                oneTimePrekeys = networkPrekeys,
                attestationCertificateChain = certChainBase64.ifEmpty { null },
                attestationNonce = serverNonce,
                playIntegrityToken = playIntegrityResult.token,
                pqcIdentityKeyPublic = b64Bundle.pqcIdentityKeyPublic,
                signedPrekeyPqcSignature = b64Bundle.signedPrekeyPqcSignature,
                kyberSignedPrekeyPqcSignature = b64Bundle.kyberSignedPrekeyPqcSignature,
                simBinding = simSnapshot.toApiPayload()
            )

            val authHeader = "Bearer ${registrationToken.trim()}"

            // Generate RFC 9449 Hardware-backed DPoP Proof for createAccount endpoint
            val dpopProof = try {
                DPoPProofSigner.generateDPoPProof("POST", targetUri)
            } catch (e: Exception) {
                Log.w("RegistrationRepository", "Hardware DPoP proof generation unavailable: ${e.message}")
                null
            }

            val response = service.createAccount(
                authHeader = authHeader,
                dpopHeader = dpopProof,
                attestationNonceHeader = serverNonce,
                playIntegrityHeader = playIntegrityResult.token,
                powChallengeId = powChallengeId,
                powNonce = powNonce,
                request = createRequest
            )

            if (!response.isSuccessful || response.body() == null) {
                return@withContext Result.failure(Exception(extractErrorMessage(response, "Registration failed")))
            }

            val session = response.body()!!

            // 8. Purge prior user's preserved SQLCipher DB if switching accounts, then save new account & keys
            AccountRepository.purgeLocalDataIfAccountChanged(context, session.accountId)
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)

            // Save Account Record
            val accountDao = AccountDao(db)
            accountDao.saveAccount(
                AccountRecord(
                    accountId = session.accountId,
                    username = session.username,
                    displayName = displayName.trim(),
                    recoveryEmail = recoveryEmail?.trim(),
                    masterRecoveryPublicKey = sovereignKeys.mlDsaMasterKeyPair.publicKey,
                    argon2PinSalt = sovereignKeys.argon2Salt,
                    createdAt = System.currentTimeMillis(),
                    isPanicLocked = false
                )
            )
            sovereignKeys.backupMlKemKeyPair?.let { kp ->
                try {
                    HardwareSplitShareCustodyManager.sealPqBackupIdentity(context, session.accountId, kp)
                } catch (e: Exception) {
                    Log.w("RegistrationRepository", "Deferred PQ backup key enclave seal: ${e.message}")
                }
            }
            runCatching {
                HardwareSplitShareCustodyManager.sealRecoveryEntropyFromMnemonic(
                    context = context,
                    accountId = session.accountId,
                    mnemonicWords = mnemonicWords
                )
            }

            // Save Long-term Identity Keys
            val identityDao = IdentityKeyDao(db)
            identityDao.saveIdentityKeys(
                IdentityKeyRecord(
                    ed25519PublicKey = sovereignKeys.curve25519IdentityKeyPair.publicKey,
                    ed25519PrivateKey = sovereignKeys.curve25519IdentityKeyPair.privateKey,
                    kyberPublicKey = kyberIdentityKeyPair.publicKey,
                    kyberPrivateKey = kyberIdentityKeyPair.privateKey,
                    createdAt = System.currentTimeMillis(),
                    mldsaPublicKey = prekeyBundle.pqcIdentityKeyPair.publicKey,
                    mldsaPrivateKey = prekeyBundle.pqcIdentityKeyPair.privateKey
                )
            )

            // Save Active Signed Pre-Keys and 100 One-Time Prekeys
            val prekeyDao = PrekeyDao(db)
            val prekeyRecords = mutableListOf<PrekeyRecord>()

            // Classical Signed Prekey
            prekeyRecords.add(
                PrekeyRecord(
                    keyId = prekeyBundle.signedPrekeyId,
                    keyType = "SIGNED_PREKEY",
                    curve25519PublicKey = prekeyBundle.signedPrekeyPair.publicKey,
                    curve25519PrivateKey = prekeyBundle.signedPrekeyPair.privateKey,
                    kyberPublicKey = ByteArray(0),
                    kyberPrivateKey = ByteArray(0),
                    signature = prekeyBundle.signedPrekeySignature,
                    isConsumed = false,
                    createdAt = System.currentTimeMillis(),
                    pqcSignature = prekeyBundle.signedPrekeyPqcSignature
                )
            )

            // Post-Quantum Kyber Signed Prekey
            prekeyRecords.add(
                PrekeyRecord(
                    keyId = prekeyBundle.signedPrekeyId,
                    keyType = "KYBER_SIGNED_PREKEY",
                    curve25519PublicKey = ByteArray(0),
                    curve25519PrivateKey = ByteArray(0),
                    kyberPublicKey = prekeyBundle.kyberSignedPrekeyPair.publicKey,
                    kyberPrivateKey = prekeyBundle.kyberSignedPrekeyPair.privateKey,
                    signature = prekeyBundle.kyberSignedPrekeySignature,
                    isConsumed = false,
                    createdAt = System.currentTimeMillis(),
                    pqcSignature = prekeyBundle.kyberSignedPrekeyPqcSignature
                )
            )

            // 100 OTPKs
            prekeyBundle.oneTimePrekeys.forEach { otpk ->
                prekeyRecords.add(
                    PrekeyRecord(
                        keyId = otpk.id,
                        keyType = "OTPK",
                        curve25519PublicKey = otpk.curve25519KeyPair.publicKey,
                        curve25519PrivateKey = otpk.curve25519KeyPair.privateKey,
                        kyberPublicKey = otpk.kyberKeyPair.publicKey,
                        kyberPrivateKey = otpk.kyberKeyPair.privateKey,
                        signature = null,
                        isConsumed = false,
                        createdAt = System.currentTimeMillis()
                    )
                )
            }
            prekeyDao.savePrekeys(prekeyRecords)

            // 9. Persist Session in SessionManager
            sessionManager.saveSession(session)
            SimBindingManager.pinCurrentSimLocally(context, session.accountId, simSnapshot)
            PushNotificationCoordinator.onSessionEstablished(context)
            runCatching { AccountRepository().enrollQuickReauthIfEligible(context) }

            // 9b. Sign & publish ML-DSA-44 Device Continuity Proof (persisted locally for automatic background retry if offline)
            try {
                val continuitySigB64 = ContinuityAndGossipCodec.signDeviceContinuity(
                    accountId = session.accountId,
                    deviceId = deviceId,
                    identityKeyPublic = sovereignKeys.curve25519IdentityKeyPair.publicKey,
                    kyberIdentityKeyPublic = kyberIdentityKeyPair.publicKey,
                    mlDsaPrivateKey = mlDsaPriv,
                    mlDsaPublicKey = sovereignKeys.mlDsaMasterKeyPair.publicKey,
                    pqcIdentityKeyPublic = prekeyBundle.pqcIdentityKeyPair.publicKey
                )
                identityDao.updateContinuitySignature(java.util.Base64.getDecoder().decode(continuitySigB64))
                sessionManager.setPendingContinuityUpload(true)
                val proofRes = service.attachContinuityProof(
                    deviceId = deviceId,
                    request = ContinuityProofRequest(
                        deviceId = deviceId,
                        identityKeyPublicBase64 = b64Bundle.identityKeyPublic,
                        kyberIdentityKeyPublicBase64 = b64Bundle.kyberIdentityKeyPublic,
                        continuitySignatureBase64 = continuitySigB64,
                        pqcIdentityKeyPublicBase64 = b64Bundle.pqcIdentityKeyPublic
                    )
                )
                if (proofRes.isSuccessful) {
                    sessionManager.setPendingContinuityUpload(false)
                }
            } catch (e: Exception) {
                Log.w("RegistrationRepository", "Deferred device continuity proof upload queued for background retry: ${e.message}")
            }

            Result.success(session)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            // 10. Memory Zeroization: Overwrite sensitive private keys and seed buffers
            seed?.let { SecureZeroizer.wipe(it) }
            ikCurvePriv?.let { SecureZeroizer.wipe(it) }
            ikKyberPriv?.let { SecureZeroizer.wipe(it) }
            ikMldsaPriv?.let { SecureZeroizer.wipe(it) }
            mlDsaPriv?.let { SecureZeroizer.wipe(it) }
            pqBackupPriv?.let { SecureZeroizer.wipe(it) }
        }
    }
}
