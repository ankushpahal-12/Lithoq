package app.platform.client.repository

import android.content.Context
import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.crypto.pqc.MlKemEngine
import app.platform.client.core.crypto.prekey.PrekeyBundleGenerator
import app.platform.client.core.crypto.ratchet.SealedSenderCertificateManager
import app.platform.client.core.database.dao.IdentityKeyDao
import app.platform.client.core.database.dao.PrekeyDao
import app.platform.client.core.database.dao.PrekeyRecord
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.diagnostics.FaultSeverity
import app.platform.client.core.diagnostics.FaultSource
import app.platform.client.core.diagnostics.GlobalFaultHandler
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.IdentityApiService
import app.platform.client.core.network.api.OneTimePrekeyEntry
import app.platform.client.core.network.api.PrekeyReplenishRequest
import app.platform.client.core.network.api.SignedPrekeyRotationRequest
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.session.SessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.SecureRandom
import java.util.Base64

/**
 * Outcome of a background prekey maintenance pass so callers distinguish skipped pre-auth
 * or offline states from real completed syncs.
 */
enum class PrekeySyncOutcome {
    SKIPPED_UNAUTHENTICATED,
    COMPLETED_NO_CHANGES,
    COMPLETED_CHANGES,
    DEFERRED_OFFLINE_OR_ERROR
}

/**
 * Sovereign Pre-Key Pool Repository.
 *
 * Interfaces with SQLCipher encrypted 'prekeys' table and the backend
 * Pre-Key Directory to ensure an uninterrupted supply of quantum-safe OTPKs.
 */
class PrekeyRepository(
    private val apiService: IdentityApiService? = null
) {

    companion object {
        private const val WATERMARK_PREFS = "lithoq_prekey_watermarks"
        private const val KEY_LAST_SPK_ID = "last_attempted_spk_id"
        private const val KEY_LAST_OTPK_MAX_ID = "last_attempted_otpk_max_id"
        private const val MAX_CONFLICT_RETRIES = 3

        fun clearWatermarks(context: Context) {
            try {
                context.applicationContext
                    .getSharedPreferences(WATERMARK_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit()
            } catch (_: Exception) {}
        }

        private fun getWatermark(context: Context, key: String): Int {
            return try {
                context.applicationContext
                    .getSharedPreferences(WATERMARK_PREFS, Context.MODE_PRIVATE)
                    .getInt(key, 0)
            } catch (_: Exception) {
                0
            }
        }

        private fun advanceWatermark(context: Context, key: String, candidateValue: Int) {
            try {
                val prefs = context.applicationContext
                    .getSharedPreferences(WATERMARK_PREFS, Context.MODE_PRIVATE)
                val current = prefs.getInt(key, 0)
                if (candidateValue > current) {
                    prefs.edit().putInt(key, candidateValue).commit()
                }
            } catch (_: Exception) {}
        }

        private fun isKeyIdConflictFailure(failure: NetworkResult.Failure): Boolean {
            if (failure !is NetworkResult.Failure.HttpError) return false
            if (failure.code != 400 && failure.code != 409) return false
            val text = ((failure.rawError ?: "") + " " + failure.message).lowercase()
            return text.contains("already exists") ||
                text.contains("increment keyid") ||
                text.contains("duplicate key") ||
                text.contains("constraint")
        }
    }

    private fun getService(context: Context): IdentityApiService {
        return apiService ?: NetworkModule.getIdentityApiService(context)
    }

    suspend fun getAvailableOtpkCount(context: Context): Long = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        PrekeyDao(db).getAvailableOtpkCount()
    }

    suspend fun getActiveSignedPrekey(context: Context): PrekeyRecord? = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        PrekeyDao(db).getActiveSignedPrekey()
    }

    /**
     * Explicit on-demand upload of One-Time Prekeys via POST /api/v1/keys/replenish.
     */
    suspend fun forceReplenishOneTimePrekeys(
        context: Context,
        batchSize: Int = 50
    ): NetworkResult<Int> = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        generateAndUploadOtpks(context, PrekeyDao(db), batchSize)
    }

    /**
     * Explicit on-demand Signed Prekey rotation via PUT /api/v1/keys/signed-prekey.
     */
    suspend fun forceRotateSignedPrekey(context: Context): NetworkResult<Int> {
        return rotateSignedPrekey(context)
    }

    /**
     * Queries server pool status via GET /api/v1/keys/status.
     */
    suspend fun fetchPrekeyPoolStatus(context: Context) = withContext(Dispatchers.IO) {
        val deviceId = SessionManager.getInstance(context).getDeviceId()
        NetworkModule.execute(context) { api ->
            api.getPrekeyPoolStatus(deviceId)
        }
    }

    /**
     * Checks if local OTPK pool is below safe replenishment threshold (default: 25)
     * and automatically generates and uploads a fresh batch of 50 OTPKs.
     */
    suspend fun replenishIfNeeded(
        context: Context,
        threshold: Long = 25L,
        batchSize: Int = 50
    ): NetworkResult<Int> = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val prekeyDao = PrekeyDao(db)
        if (prekeyDao.getAvailableOtpkCount() >= threshold) {
            return@withContext NetworkResult.Success(0)
        }
        generateAndUploadOtpks(context, prekeyDao, batchSize)
    }

    private suspend fun generateAndUploadOtpks(
        context: Context,
        prekeyDao: PrekeyDao,
        batchSize: Int
    ): NetworkResult<Int> {
        val localMaxId = prekeyDao.getMaxOtpkKeyId()
        val watermarkMaxId = getWatermark(context, KEY_LAST_OTPK_MAX_ID)
        val effectiveMax = maxOf(localMaxId, watermarkMaxId)
        var startId = if (effectiveMax > 0) {
            effectiveMax + 1
        } else {
            ((System.currentTimeMillis() / 1000L) % 1_000_000_000L).toInt() + 101
        }

        val b64 = Base64.getEncoder()
        val deviceId = SessionManager.getInstance(context).getDeviceId()
        var lastFailure: NetworkResult.Failure = NetworkResult.Failure.NoConnection

        for (attempt in 0 until MAX_CONFLICT_RETRIES) {
            // Persist monotonic upper watermark BEFORE network upload to prevent split-brain collisions after crash.
            advanceWatermark(context, KEY_LAST_OTPK_MAX_ID, startId + batchSize - 1)
            val newOtpks = PrekeyBundleGenerator.generateReplenishmentPool(startId, batchSize)
            val networkEntries = newOtpks.map { otpk ->
                OneTimePrekeyEntry(
                    keyId = otpk.id,
                    oneTimePrekeyPublicBase64 = b64.encodeToString(otpk.curve25519KeyPair.publicKey),
                    kyberOneTimePrekeyPublicBase64 = b64.encodeToString(otpk.kyberKeyPair.publicKey)
                )
            }

            val request = PrekeyReplenishRequest(oneTimePrekeys = networkEntries)
            val result = NetworkModule.execute(context) { api ->
                api.replenishOneTimePrekeys(deviceId = deviceId, request = request)
            }

            if (result is NetworkResult.Success) {
                val now = System.currentTimeMillis()
                val localRecords = newOtpks.map { otpk ->
                    PrekeyRecord(
                        keyId = otpk.id,
                        keyType = "OTPK",
                        curve25519PublicKey = otpk.curve25519KeyPair.publicKey,
                        curve25519PrivateKey = otpk.curve25519KeyPair.privateKey,
                        kyberPublicKey = otpk.kyberKeyPair.publicKey,
                        kyberPrivateKey = otpk.kyberKeyPair.privateKey,
                        signature = null,
                        isConsumed = false,
                        createdAt = now
                    )
                }
                prekeyDao.savePrekeys(localRecords)
                return NetworkResult.Success(newOtpks.size)
            }

            lastFailure = result as NetworkResult.Failure
            if (!isKeyIdConflictFailure(lastFailure)) {
                return lastFailure
            }
            startId += batchSize
        }
        return lastFailure
    }

    /**
     * Rotates Signed Prekey (Classical X25519 + Post-Quantum ML-KEM-1024)
     * signs both with the device's long-term Ed25519 identity key, registers them with the server,
     * and persists the updated records into SQLCipher.
     */
    suspend fun rotateSignedPrekey(context: Context): NetworkResult<Int> = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val identityKeyDao = IdentityKeyDao(db)
        val prekeyDao = PrekeyDao(db)

        val ik = identityKeyDao.getIdentityKeys() ?: return@withContext NetworkResult.Failure.NetworkError(
            Exception("Identity keys not initialized on this device.")
        )
        val hasPqcSigningKey = ik.mldsaPublicKey != null && ik.mldsaPublicKey.isNotEmpty() &&
            ik.mldsaPrivateKey != null && ik.mldsaPrivateKey.isNotEmpty()
        if (!hasPqcSigningKey && !NetworkEnvironmentConfig.isDebugBuild) {
            return@withContext NetworkResult.Failure.SecurityViolation(
                "Per-device ML-DSA-44 prekey signing identity key is missing; re-enroll keys to rotate dual-signed prekeys."
            )
        }

        val currentSpk = prekeyDao.getActiveSignedPrekey()
        var candidateKeyId = maxOf(currentSpk?.keyId ?: 0, getWatermark(context, KEY_LAST_SPK_ID)) + 1

        val random = SecureRandom()
        val b64 = Base64.getEncoder()
        val deviceId = SessionManager.getInstance(context).getDeviceId()
        var lastFailure: NetworkResult.Failure = NetworkResult.Failure.NoConnection

        for (attempt in 0 until MAX_CONFLICT_RETRIES) {
            // Persist monotonic SPK watermark BEFORE upload so crash-recovery never gets stuck on old keyId.
            advanceWatermark(context, KEY_LAST_SPK_ID, candidateKeyId)

            val spkPair = Curve25519Engine.generateX25519KeyPair(random)
            val spkSig = Curve25519Engine.signEd25519(spkPair.publicKey, ik.ed25519PrivateKey)
            val kyberSpkPair = MlKemEngine.generateKeyPair(random)
            val kyberSpkSig = Curve25519Engine.signEd25519(kyberSpkPair.publicKey, ik.ed25519PrivateKey)

            val spkPqcSig = if (hasPqcSigningKey) {
                MlDsaEngine.sign(
                    message = PrekeyBundleGenerator.buildSpkX25519PqcSigningPayload(
                        candidateKeyId,
                        spkPair.publicKey
                    ),
                    privateKeyBytes = ik.mldsaPrivateKey!!,
                    publicKeyBytes = ik.mldsaPublicKey
                )
            } else {
                null
            }
            val kyberSpkPqcSig = if (hasPqcSigningKey) {
                MlDsaEngine.sign(
                    message = PrekeyBundleGenerator.buildSpkKyberPqcSigningPayload(
                        candidateKeyId,
                        kyberSpkPair.publicKey
                    ),
                    privateKeyBytes = ik.mldsaPrivateKey!!,
                    publicKeyBytes = ik.mldsaPublicKey
                )
            } else {
                null
            }

            val spkPublicBase64 = b64.encodeToString(spkPair.publicKey)
            val attestationBundle = try {
                app.platform.client.core.crypto.attestation.StrongBoxAttestor.collectPostSignupAttestation(
                    context = context,
                    bindingMaterial = spkPublicBase64,
                    fallbackIntegrityMaterial = "prekey:$deviceId:$candidateKeyId",
                    nonceFetcher = {
                        when (val chalRes = NetworkModule.execute(context) { api -> api.getAttestationChallenge() }) {
                            is NetworkResult.Success -> chalRes.data.attestationNonce
                            else -> null
                        }
                    }
                )
            } catch (sec: SecurityException) {
                return@withContext NetworkResult.Failure.SecurityViolation(
                    sec.message ?: "Hardware attestation or Play Integrity verification failed during prekey rotation."
                )
            }

            val request = SignedPrekeyRotationRequest(
                signedPrekeyId = candidateKeyId,
                signedPrekeyPublicBase64 = spkPublicBase64,
                signatureBase64 = b64.encodeToString(spkSig),
                kyberSignedPrekeyPublicBase64 = b64.encodeToString(kyberSpkPair.publicKey),
                kyberSignatureBase64 = b64.encodeToString(kyberSpkSig),
                signedPrekeyPqcSignatureBase64 = spkPqcSig?.let { b64.encodeToString(it) },
                kyberSignedPrekeyPqcSignatureBase64 = kyberSpkPqcSig?.let { b64.encodeToString(it) },
                attestationCertificateChain = attestationBundle.certificateChainBase64.takeIf { it.isNotEmpty() },
                attestationNonce = attestationBundle.attestationNonce,
                playIntegrityToken = attestationBundle.playIntegrityToken
            )

            val result = NetworkModule.execute(context) { api ->
                api.rotateSignedPrekey(deviceId = deviceId, request = request)
            }

            if (result is NetworkResult.Success) {
                val now = System.currentTimeMillis()
                val records = listOf(
                    PrekeyRecord(
                        keyId = candidateKeyId,
                        keyType = "SIGNED_PREKEY",
                        curve25519PublicKey = spkPair.publicKey,
                        curve25519PrivateKey = spkPair.privateKey,
                        kyberPublicKey = ByteArray(0),
                        kyberPrivateKey = ByteArray(0),
                        signature = spkSig,
                        isConsumed = false,
                        createdAt = now,
                        pqcSignature = spkPqcSig
                    ),
                    PrekeyRecord(
                        keyId = candidateKeyId,
                        keyType = "KYBER_SIGNED_PREKEY",
                        curve25519PublicKey = ByteArray(0),
                        curve25519PrivateKey = ByteArray(0),
                        kyberPublicKey = kyberSpkPair.publicKey,
                        kyberPrivateKey = kyberSpkPair.privateKey,
                        signature = kyberSpkSig,
                        isConsumed = false,
                        createdAt = now,
                        pqcSignature = kyberSpkPqcSig
                    )
                )
                prekeyDao.savePrekeys(records)
                try {
                    val ktRepo = KeyTransparencyRepository()
                    ktRepo.publishPendingEpoch(context)
                    ktRepo.runSilentBackgroundAudits(context, force = true)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                }
                return@withContext NetworkResult.Success(candidateKeyId)
            }

            lastFailure = result as NetworkResult.Failure
            if (!isKeyIdConflictFailure(lastFailure)) {
                return@withContext lastFailure
            }
            candidateKeyId += 1
        }
        lastFailure
    }

    /**
     * Auto-Replenish Guard returning detailed sync outcome:
     * 1. Checks GET /api/v1/keys/status. If unconsumed OTPKs < 25 or replenishmentRequired, replenishes pool.
     * 2. Checks active Signed Prekey age. If >= 7 days old, rotates signed prekey via PUT /api/v1/keys/signed-prekey.
     * 3. Purges expired historical SPKs/consumed OTPKs beyond 14 days while keeping safety minimum.
     */
    suspend fun checkAndAutoReplenish(context: Context): Boolean {
        return checkAndAutoReplenishWithOutcome(context) == PrekeySyncOutcome.COMPLETED_CHANGES
    }

    suspend fun checkAndAutoReplenishWithOutcome(context: Context): PrekeySyncOutcome = withContext(Dispatchers.IO) {
        try {
            val sessionManager = SessionManager.getInstance(context)
            val accessToken = sessionManager.getAccessToken()
            if (!sessionManager.isLoggedIn() || accessToken.isNullOrBlank() || accessToken.startsWith("test_")) {
                return@withContext PrekeySyncOutcome.SKIPPED_UNAUTHENTICATED
            }

            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            if (IdentityKeyDao(db).getIdentityKeys() == null) {
                return@withContext PrekeySyncOutcome.SKIPPED_UNAUTHENTICATED
            }

            val prekeyDao = PrekeyDao(db)
            val deviceId = sessionManager.getDeviceId()
            runCatching { SealedSenderCertificateManager.refreshCachedJwksIfNeeded(context) }
            var actionTaken = false
            var encounteredDeferredError = false
            val lowWaterThreshold = 25L

            // 1. Check Prekey pool status from identity-service (server is source of truth for peer consumption)
            val statusResult = NetworkModule.execute(context) { api ->
                api.getPrekeyPoolStatus(deviceId)
            }

            if (statusResult is NetworkResult.Success) {
                val status = statusResult.data
                val localCount = prekeyDao.getAvailableOtpkCount()
                if (status.replenishmentRequired || status.unconsumedOneTimePrekeys < lowWaterThreshold || localCount < lowWaterThreshold) {
                    val repResult = generateAndUploadOtpks(context, prekeyDao, batchSize = 50)
                    when (repResult) {
                        is NetworkResult.Success -> if (repResult.data > 0) actionTaken = true
                        is NetworkResult.Failure -> {
                            encounteredDeferredError = true
                            reportBackgroundPrekeyFailure(
                                operation = "POST /api/v1/keys/replenish",
                                title = "OTPK Replenishment Failed",
                                failure = repResult
                            )
                        }
                    }
                }
            } else {
                encounteredDeferredError = true
                if (statusResult is NetworkResult.Failure) {
                    reportBackgroundPrekeyFailure(
                        operation = "GET /api/v1/keys/status",
                        title = "Prekey Status Sync Failed",
                        failure = statusResult
                    )
                }
                if (prekeyDao.getAvailableOtpkCount() < lowWaterThreshold) {
                    val repResult = generateAndUploadOtpks(context, prekeyDao, batchSize = 50)
                    when (repResult) {
                        is NetworkResult.Success -> if (repResult.data > 0) actionTaken = true
                        is NetworkResult.Failure -> reportBackgroundPrekeyFailure(
                            operation = "POST /api/v1/keys/replenish",
                            title = "OTPK Replenishment Failed",
                            failure = repResult
                        )
                    }
                }
            }

            // 2. Check active Signed Prekey age (silent automatic rotation at >= 7 days)
            val activeSpk = prekeyDao.getActiveSignedPrekey()
            val activeKyberSpk = prekeyDao.getActiveKyberSignedPrekey()
            val now = System.currentTimeMillis()
            val sevenDaysMs = 7L * 24 * 60 * 60 * 1000L
            val fourteenDaysMs = 14L * 24 * 60 * 60 * 1000L

            if (activeSpk == null || activeKyberSpk == null || (now - activeSpk.createdAt) >= sevenDaysMs) {
                when (val rotResult = rotateSignedPrekey(context)) {
                    is NetworkResult.Success -> actionTaken = true
                    is NetworkResult.Failure -> {
                        encounteredDeferredError = true
                        reportBackgroundPrekeyFailure(
                            operation = "PUT /api/v1/keys/signed-prekey",
                            title = "7-Day Signed Prekey Rotation Failed",
                            failure = rotResult
                        )
                    }
                }
            }

            // 3. Enforce 14-day grace retention & purge stale historical prekey private material silently
            prekeyDao.purgeExpiredHistoricalPrekeys(now - fourteenDaysMs)

            when {
                actionTaken -> PrekeySyncOutcome.COMPLETED_CHANGES
                encounteredDeferredError -> PrekeySyncOutcome.DEFERRED_OFFLINE_OR_ERROR
                else -> PrekeySyncOutcome.COMPLETED_NO_CHANGES
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            GlobalFaultHandler.recordFault(
                source = FaultSource.BACKGROUND_PREKEY,
                title = "Prekey Engine Unexpected Exception",
                message = e.message ?: e.javaClass.simpleName,
                severity = FaultSeverity.ERROR,
                endpointOrComponent = "PrekeyRepository.checkAndAutoReplenish",
                throwable = e,
                surfaceAlert = true
            )
            PrekeySyncOutcome.DEFERRED_OFFLINE_OR_ERROR
        }
    }

    private fun reportBackgroundPrekeyFailure(
        operation: String,
        title: String,
        failure: NetworkResult.Failure
    ) {
        // Suppress routine offline connectivity drops so normal airplane-mode usage remains silent.
        if (failure is NetworkResult.Failure.NoConnection ||
            failure is NetworkResult.Failure.NetworkError ||
            failure is NetworkResult.Failure.SessionExpired
        ) {
            return
        }
        val httpCode = (failure as? NetworkResult.Failure.HttpError)?.code
        GlobalFaultHandler.recordFault(
            source = FaultSource.BACKGROUND_PREKEY,
            title = title,
            message = failure.message,
            correlationId = failure.correlationId,
            severity = if (failure is NetworkResult.Failure.SecurityViolation || (httpCode != null && httpCode >= 500)) {
                FaultSeverity.ERROR
            } else {
                FaultSeverity.WARNING
            },
            endpointOrComponent = operation,
            httpStatus = httpCode,
            surfaceAlert = true
        )
    }

    /**
     * Starts a background recurring daemon that checks and replenishes the prekey pool
     * and rotates signed prekeys every 6 hours.
     */
    fun startPeriodicReplenishmentDaemon(context: Context, scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                try {
                    checkAndAutoReplenish(context)
                } catch (_: Exception) {}
                // Wait 6 hours before next check
                delay(6L * 60 * 60 * 1000L)
            }
        }
    }
}
