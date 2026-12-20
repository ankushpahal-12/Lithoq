package app.platform.client.core.security.sim

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import app.platform.client.core.diagnostics.FaultSeverity
import app.platform.client.core.diagnostics.FaultSource
import app.platform.client.core.diagnostics.GlobalFaultHandler
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.SimAttestationPayload
import app.platform.client.core.network.api.SimBindingStatusResponse
import app.platform.client.core.network.websocket.MessageWebSocketClient
import app.platform.client.core.notifications.PushNotificationCoordinator
import app.platform.client.core.notifications.SseNotificationStreamClient
import app.platform.client.core.security.storage.FailClosedEncryptedPrefs
import app.platform.client.core.session.SessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

data class LiveSimSnapshot(
    val permissionGranted: Boolean,
    val phoneNumbersGranted: Boolean,
    val simPresent: Boolean,
    val simState: String,
    val simFingerprintHash: String?,
    val carrierSignatureHash: String?,
    val carrierMccMnc: String?,
    val carrierName: String?,
    val countryIso: String?,
    val slotCount: Int,
    val isEsim: Boolean,
    val capturedAtMs: Long = System.currentTimeMillis(),
    val msisdnHash: String? = null,
    val slotFingerprintHashes: List<String> = emptyList(),
    val slotMsisdnHashes: List<String> = emptyList()
) {
    fun toApiPayload(
        recoveryPin: String? = null,
        strictSwapLock: Boolean? = null
    ): SimAttestationPayload {
        return SimAttestationPayload(
            simFingerprintHash = simFingerprintHash,
            carrierSignatureHash = carrierSignatureHash,
            carrierMccMnc = carrierMccMnc,
            carrierName = carrierName,
            countryIso = countryIso,
            slotCount = slotCount,
            isEsim = isEsim,
            simState = simState,
            simPresent = simPresent,
            recoveryPin = recoveryPin,
            strictSwapLock = strictSwapLock,
            msisdnHash = msisdnHash,
            slotFingerprintHashes = slotFingerprintHashes,
            slotMsisdnHashes = slotMsisdnHashes
        )
    }

    fun fingerprintPrefix(): String? {
        return simFingerprintHash?.let { if (it.length > 12) it.substring(0, 12) else it }
    }

    fun matchesPinnedHash(pinnedHash: String?): Boolean {
        if (pinnedHash.isNullOrBlank() || !simPresent) return false
        if (pinnedHash.equals(simFingerprintHash, ignoreCase = true)) return true
        return slotFingerprintHashes.any { it.equals(pinnedHash, ignoreCase = true) }
    }
}

data class SimAutoLogoutEvent(
    val reason: SimHardLockReason,
    val title: String,
    val message: String,
    val detectedAtMs: Long = System.currentTimeMillis()
)

data class SimGuardHeaders(
    val simFingerprintHash: String?,
    val carrierSignatureHash: String?,
    val carrierMccMnc: String?,
    val carrierName: String?,
    val countryIso: String?,
    val slotCount: Int,
    val isEsim: Boolean,
    val simState: String,
    val simPresent: Boolean,
    val msisdnHash: String? = null,
    val slotFingerprintHashes: List<String> = emptyList(),
    val slotMsisdnHashes: List<String> = emptyList()
)

enum class SimHardLockReason {
    SIM_EJECTED,
    SIM_SWAP_DETECTED,
    PERMISSION_REQUIRED
}

data class SimHardLockState(
    val reason: SimHardLockReason,
    val title: String,
    val message: String,
    val expectedCarrier: String? = null,
    val observedCarrier: String? = null,
    val boundHashPrefix: String? = null,
    val observedHashPrefix: String? = null,
    val detectedAtMs: Long = System.currentTimeMillis()
)

enum class LocalSimEvaluation {
    MATCH,
    UNBOUND,
    SIM_SWAP_DETECTED,
    SIM_REMOVED,
    PERMISSION_REQUIRED
}

/**
 * Hardware & Carrier SIM Binding and Real-Time SIM-Ejection / SIM-Swap Lockout Engine.
 *
 * Enforces UPI/banking-grade SIM binding (like Google Pay / Paytm):
 * - Once a SIM is bound to the account and strict lock is enabled, ejecting the SIM card,
 *   replacing it with a different SIM/eSIM profile, or revoking READ_PHONE_STATE immediately
 *   halts active sessions/sockets and places a full-screen lock gate over the app until the
 *   bound SIM is reinserted or a new SIM is authorized with the 8-digit Sovereign PIN.
 * - Never transmits raw IMSI, ICCID, or MSISDNs; all slot identifiers are hashed with SHA-256 locally.
 */
object SimBindingManager {

    private const val PREFS_FILE = "lithoq_sim_binding_prefs"
    private const val KEY_PINNED_FP_PREFIX = "pinned_sim_fp_"
    private const val KEY_PINNED_MSISDN_PREFIX = "pinned_msisdn_"
    private const val KEY_PINNED_CARRIER_PREFIX = "pinned_carrier_"
    private const val KEY_PINNED_MCCMNC_PREFIX = "pinned_mccmnc_"
    private const val KEY_STRICT_LOCK_PREFIX = "strict_lock_"
    private const val KEY_SERVER_STATUS_PREFIX = "server_status_"
    private const val KEY_SERVER_HASH_PREFIX = "server_hash_prefix_"
    private const val KEY_STARTUP_PERMISSION_PROMPTED = "startup_sim_perm_prompted"
    private const val SNAPSHOT_CACHE_TTL_MS = 2500L
    private const val NOT_READY_GRACE_MS = 2200L
    private const val BOOT_SETTLE_GRACE_MS = 4000L
    private const val RECENT_BOOT_WINDOW_MS = 120_000L

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob() + GlobalFaultHandler.coroutineExceptionHandler)
    private val isMonitoring = AtomicBoolean(false)
    private val cacheLock = Any()

    @Volatile
    private var bootSettleCompletedAfterAbsent = false

    @Volatile
    private var cachedSnapshot: LiveSimSnapshot? = null

    @Volatile
    private var subsListener: SubscriptionManager.OnSubscriptionsChangedListener? = null

    @Volatile
    private var simStateReceiver: BroadcastReceiver? = null

    @Volatile
    private var pendingNotReadyCheckJob: Job? = null

    @Volatile
    private var numberChangeTimeoutJob: Job? = null

    @Volatile
    private var numberChangeWindowPermit: String? = null

    @Volatile
    private var numberChangeWindowAccountId: String? = null

    @Volatile
    private var numberChangeWindowExpiresAtMs: Long = 0L

    private val _liveSnapshot = MutableStateFlow<LiveSimSnapshot?>(null)
    val liveSnapshot: StateFlow<LiveSimSnapshot?> = _liveSnapshot.asStateFlow()

    private val _hardLockState = MutableStateFlow<SimHardLockState?>(null)
    val hardLockState: StateFlow<SimHardLockState?> = _hardLockState.asStateFlow()

    private val _awaitingBootSimSettle = MutableStateFlow(false)
    val awaitingBootSimSettle: StateFlow<Boolean> = _awaitingBootSimSettle.asStateFlow()

    private val _numberChangeGateActive = MutableStateFlow(false)
    val numberChangeGateActive: StateFlow<Boolean> = _numberChangeGateActive.asStateFlow()

    private val _numberChangeExpiresAtMs = MutableStateFlow(0L)
    val numberChangeExpiresAtMs: StateFlow<Long> = _numberChangeExpiresAtMs.asStateFlow()

    private val _logoutSignals = MutableSharedFlow<SimAutoLogoutEvent>(extraBufferCapacity = 4)
    val logoutSignals: SharedFlow<SimAutoLogoutEvent> = _logoutSignals.asSharedFlow()

    fun beginNumberChangeWindow(
        accountId: String,
        permitToken: String,
        expiresInSeconds: Long,
        context: Context? = null
    ) {
        val cleanId = accountId.trim()
        val cleanPermit = permitToken.trim()
        if (cleanId.isEmpty() || cleanPermit.isEmpty()) return
        val durationMs = expiresInSeconds.coerceIn(60L, 900L) * 1000L
        val expMs = System.currentTimeMillis() + durationMs
        numberChangeWindowAccountId = cleanId
        numberChangeWindowPermit = cleanPermit
        numberChangeWindowExpiresAtMs = expMs
        _numberChangeGateActive.value = true
        _numberChangeExpiresAtMs.value = expMs
        pendingNotReadyCheckJob?.cancel()
        _hardLockState.value = null

        val appCtx = context?.applicationContext
        if (appCtx != null) {
            try { MessageWebSocketClient.getInstance(appCtx).disconnect() } catch (_: Throwable) {}
            try { SseNotificationStreamClient.stop(pausedByUser = false) } catch (_: Throwable) {}
        }

        numberChangeTimeoutJob?.cancel()
        numberChangeTimeoutJob = scope.launch {
            delay(durationMs)
            if (numberChangeWindowPermit == cleanPermit) {
                endNumberChangeWindow(context = appCtx, recheckSim = false)
                _logoutSignals.tryEmit(
                    SimAutoLogoutEvent(
                        reason = SimHardLockReason.SIM_EJECTED,
                        title = "Number Change Timed Out — Signed Out",
                        message = "Mobile number verification timed out before completion — signed out automatically."
                    )
                )
            }
        }
    }

    fun getActiveNumberChangePermit(): String? {
        return if (isNumberChangeWindowActive()) numberChangeWindowPermit else null
    }

    fun isNumberChangeWindowActive(): Boolean {
        val permit = numberChangeWindowPermit
        val exp = numberChangeWindowExpiresAtMs
        if (permit.isNullOrBlank() || System.currentTimeMillis() >= exp) {
            numberChangeWindowPermit = null
            numberChangeWindowAccountId = null
            numberChangeWindowExpiresAtMs = 0L
            _numberChangeGateActive.value = false
            _numberChangeExpiresAtMs.value = 0L
            return false
        }
        return true
    }

    fun endNumberChangeWindow(context: Context? = null, recheckSim: Boolean = false) {
        numberChangeTimeoutJob?.cancel()
        numberChangeTimeoutJob = null
        numberChangeWindowPermit = null
        numberChangeWindowAccountId = null
        numberChangeWindowExpiresAtMs = 0L
        _numberChangeGateActive.value = false
        _numberChangeExpiresAtMs.value = 0L
        if (recheckSim && context != null) {
            recheckNow(context)
        }
    }

    fun cancelNumberChangeAndLogout(
        context: Context,
        title: String = "Number Change Cancelled — Signed Out",
        message: String = "Mobile number verification was cancelled before completion — signed out automatically."
    ) {
        val appCtx = context.applicationContext
        endNumberChangeWindow(context = appCtx, recheckSim = false)
        try { MessageWebSocketClient.getInstance(appCtx).disconnect() } catch (_: Throwable) {}
        try { SseNotificationStreamClient.stop(pausedByUser = false) } catch (_: Throwable) {}
        _logoutSignals.tryEmit(
            SimAutoLogoutEvent(
                reason = SimHardLockReason.SIM_EJECTED,
                title = title,
                message = message
            )
        )
    }

    fun notifyExternalSimLogout(title: String, message: String) {
        endNumberChangeWindow(context = null, recheckSim = false)
        _logoutSignals.tryEmit(
            SimAutoLogoutEvent(
                reason = SimHardLockReason.SIM_EJECTED,
                title = title,
                message = message
            )
        )
    }

    fun normalizePhoneMsisdnHash(rawPhone: String?): String? {
        if (rawPhone.isNullOrBlank() || rawPhone.contains("@")) return null
        val digits = rawPhone.filter { it.isDigit() }
        if (digits.length < 10) return null
        val canonical = if (digits.length > 10) digits.substring(digits.length - 10) else digits
        return sha256Hex("MSISDN10:$canonical")
    }

    fun hasPhoneStatePermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context.applicationContext,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasPhoneNumbersPermission(context: Context): Boolean {
        val appCtx = context.applicationContext
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ContextCompat.checkSelfPermission(
                appCtx,
                Manifest.permission.READ_PHONE_NUMBERS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            hasPhoneStatePermission(appCtx)
        }
    }

    fun hasAllRequiredSimPermissions(context: Context): Boolean {
        val appCtx = context.applicationContext
        return hasPhoneStatePermission(appCtx) && hasPhoneNumbersPermission(appCtx)
    }

    fun getRequiredRuntimePermissions(): Array<String> {
        return arrayOf(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_PHONE_NUMBERS
        )
    }

    fun hasPromptedStartupPermission(context: Context): Boolean {
        return openPrefs(context)?.getBoolean(KEY_STARTUP_PERMISSION_PROMPTED, false) ?: false
    }

    fun markStartupPermissionPrompted(context: Context) {
        openPrefs(context)?.edit()?.putBoolean(KEY_STARTUP_PERMISSION_PROMPTED, true)?.apply()
    }

    fun invalidateCache() {
        synchronized(cacheLock) {
            cachedSnapshot = null
        }
    }

    fun getOutgoingHeadersSnapshot(context: Context): SimGuardHeaders {
        val snap = getSnapshot(context, forceRefresh = false)
        return SimGuardHeaders(
            simFingerprintHash = snap.simFingerprintHash,
            carrierSignatureHash = snap.carrierSignatureHash,
            carrierMccMnc = snap.carrierMccMnc,
            carrierName = snap.carrierName,
            countryIso = snap.countryIso,
            slotCount = snap.slotCount,
            isEsim = snap.isEsim,
            simState = snap.simState,
            simPresent = snap.simPresent,
            msisdnHash = snap.msisdnHash,
            slotFingerprintHashes = snap.slotFingerprintHashes,
            slotMsisdnHashes = snap.slotMsisdnHashes
        )
    }

    fun captureAttestationPayload(
        context: Context,
        recoveryPin: String? = null,
        strictSwapLock: Boolean? = null
    ): SimAttestationPayload {
        return getSnapshot(context, forceRefresh = true).toApiPayload(recoveryPin, strictSwapLock)
    }

    @SuppressLint("MissingPermission", "HardwareIds")
    fun getSnapshot(context: Context, forceRefresh: Boolean = false): LiveSimSnapshot {
        val appCtx = context.applicationContext
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            val cached = cachedSnapshot
            if (cached != null && (now - cached.capturedAtMs) < SNAPSHOT_CACHE_TTL_MS) {
                return cached
            }
        }

        val phoneStateGranted = hasPhoneStatePermission(appCtx)
        val phoneNumbersGranted = hasPhoneNumbersPermission(appCtx)

        val tm = appCtx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val subManager = appCtx.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager

        val rawSimState = runCatching { tm?.simState ?: TelephonyManager.SIM_STATE_UNKNOWN }
            .getOrDefault(TelephonyManager.SIM_STATE_UNKNOWN)
        val isAirplaneMode = isAirplaneModeOn(appCtx)
        val slotCountHint = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) tm?.activeModemCount ?: 1
            else @Suppress("DEPRECATION") (tm?.phoneCount ?: 1)
        }.getOrDefault(1).coerceIn(1, 4)

        val anySlotAbsent = rawSimState == TelephonyManager.SIM_STATE_ABSENT || (0 until slotCountHint).all { slot ->
            runCatching { tm?.getSimState(slot) == TelephonyManager.SIM_STATE_ABSENT }.getOrDefault(false)
        }
        val anySlotNotReady = rawSimState == TelephonyManager.SIM_STATE_NOT_READY || (0 until slotCountHint).any { slot ->
            runCatching { tm?.getSimState(slot) == TelephonyManager.SIM_STATE_NOT_READY }.getOrDefault(false)
        }
        val anySlotUnknown = rawSimState == TelephonyManager.SIM_STATE_UNKNOWN || (0 until slotCountHint).any { slot ->
            runCatching { tm?.getSimState(slot) == TelephonyManager.SIM_STATE_UNKNOWN }.getOrDefault(false)
        }

        val tmOperator = runCatching { tm?.simOperator?.filter { it.isDigit() } }
            .getOrNull()?.takeIf { it.length in 4..10 }
        val tmOperatorName = runCatching { tm?.simOperatorName?.trim() }
            .getOrNull()?.takeIf { it.isNotEmpty() }?.take(64)
        val tmCountry = runCatching { tm?.simCountryIso?.trim()?.uppercase() }
            .getOrNull()?.takeIf { it.length in 2..4 }
        val tmCarrierId = runCatching { tm?.simCarrierId ?: -1 }.getOrDefault(-1)

        if (!phoneStateGranted) {
            val simInitializing = !anySlotAbsent && (anySlotNotReady || anySlotUnknown)
            val simAbsent = anySlotAbsent || (!isAirplaneMode && !simInitializing && rawSimState != TelephonyManager.SIM_STATE_READY && tmOperator.isNullOrBlank())
            val stateLabel = when {
                simAbsent -> "ABSENT"
                simInitializing -> "NOT_READY"
                else -> "PERMISSION_DENIED"
            }
            return LiveSimSnapshot(
                permissionGranted = false,
                phoneNumbersGranted = phoneNumbersGranted,
                simPresent = false,
                simState = stateLabel,
                simFingerprintHash = null,
                carrierSignatureHash = null,
                carrierMccMnc = tmOperator,
                carrierName = tmOperatorName,
                countryIso = tmCountry,
                slotCount = 0,
                isEsim = false,
                capturedAtMs = now
            ).also {
                synchronized(cacheLock) { cachedSnapshot = it }
                _liveSnapshot.value = it
            }
        }

        val activeSubs: List<SubscriptionInfo> = try {
            @Suppress("DEPRECATION")
            subManager?.activeSubscriptionInfoList
                ?.sortedWith(compareBy<SubscriptionInfo> { it.simSlotIndex }.thenBy { it.subscriptionId })
                .orEmpty()
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: Exception) {
            emptyList()
        }

        if (activeSubs.isNotEmpty()) {
            val slotFingerprintHashes = ArrayList<String>(activeSubs.size)
            val slotMsisdnHashes = ArrayList<String>(activeSubs.size)
            val carrierDescriptors = ArrayList<String>(activeSubs.size)
            var primaryMccMnc: String? = null
            var primaryCarrierName: String? = null
            var primaryCountry: String? = null
            var primaryMsisdnHash: String? = null
            var anyEsim = false

            for (info in activeSubs) {
                val subId = info.subscriptionId
                val subTm = runCatching { tm?.createForSubscriptionId(subId) }.getOrNull()

                val carrierId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    info.carrierId
                } else {
                    runCatching { subTm?.simCarrierId ?: tmCarrierId }.getOrDefault(tmCarrierId)
                }

                val mccMnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    (info.mccString.orEmpty() + info.mncString.orEmpty()).filter { it.isDigit() }
                        .ifEmpty { runCatching { subTm?.simOperator?.filter { it.isDigit() } }.getOrNull().orEmpty() }
                } else {
                    runCatching { subTm?.simOperator?.filter { it.isDigit() } }.getOrNull().orEmpty()
                        .ifEmpty { tmOperator.orEmpty() }
                }.takeIf { it.length in 4..10 }

                val carrierName = (info.carrierName?.toString()?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: runCatching { subTm?.simOperatorName?.trim() }.getOrNull()
                    ?: tmOperatorName)
                    ?.take(64)

                val countryIso = (info.countryIso?.trim()?.uppercase()?.takeIf { it.length in 2..4 }
                    ?: runCatching { subTm?.simCountryIso?.trim()?.uppercase()?.takeIf { it.length in 2..4 } }.getOrNull()
                    ?: tmCountry)

                val embedded = info.isEmbedded
                if (embedded) anyEsim = true
                if (primaryMccMnc == null && mccMnc != null) primaryMccMnc = mccMnc
                if (primaryCarrierName == null && carrierName != null) primaryCarrierName = carrierName
                if (primaryCountry == null && countryIso != null) primaryCountry = countryIso

                @Suppress("DEPRECATION")
                val iccHash = runCatching { info.iccId?.trim()?.takeIf { it.isNotEmpty() } }
                    .getOrNull()?.let { sha256Hex("ICCID:$it") }.orEmpty()

                val serialHash = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    @Suppress("DEPRECATION")
                    runCatching { subTm?.simSerialNumber?.trim()?.takeIf { it.isNotEmpty() } }
                        .getOrNull()?.let { sha256Hex("SER:$it") }.orEmpty()
                } else ""

                val imsiHash = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    @Suppress("DEPRECATION")
                    runCatching { subTm?.subscriberId?.trim()?.takeIf { it.isNotEmpty() } }
                        .getOrNull()?.let { sha256Hex("IMSI:$it") }.orEmpty()
                } else ""

                val lineHash = if (phoneNumbersGranted) {
                    val rawNumber = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        runCatching { subManager?.getPhoneNumber(subId) }.getOrNull()
                    } else {
                        @Suppress("DEPRECATION")
                        runCatching { info.number }.getOrNull()
                    }
                    normalizePhoneMsisdnHash(rawNumber).orEmpty()
                } else ""

                if (primaryMsisdnHash == null && lineHash.isNotEmpty()) {
                    primaryMsisdnHash = lineHash
                }

                // Per-subscription hardware hash (keeps Slot 1 stable when Slot 2 SIM is inserted/removed)
                val perSlotHash = sha256Hex(
                    "LITHOQ_SUB_V2:sub=$subId|cid=$carrierId|mccmnc=${mccMnc.orEmpty()}|country=${countryIso.orEmpty()}|esim=$embedded|icc=$iccHash|ser=$serialHash|imsi=$imsiHash"
                )
                slotFingerprintHashes.add(perSlotHash)
                slotMsisdnHashes.add(lineHash)
                carrierDescriptors.add(
                    "cid=$carrierId|mccmnc=${mccMnc.orEmpty()}|country=${countryIso.orEmpty()}|esim=$embedded"
                )
            }

            val simFp = slotFingerprintHashes.firstOrNull()
            val carrierFp = sha256Hex("LITHOQ_CARRIER_V1:" + carrierDescriptors.joinToString(";"))
            return LiveSimSnapshot(
                permissionGranted = true,
                phoneNumbersGranted = phoneNumbersGranted,
                simPresent = true,
                simState = "READY",
                simFingerprintHash = simFp,
                carrierSignatureHash = carrierFp,
                carrierMccMnc = primaryMccMnc ?: tmOperator,
                carrierName = primaryCarrierName ?: tmOperatorName,
                countryIso = primaryCountry ?: tmCountry,
                slotCount = activeSubs.size,
                isEsim = anyEsim,
                capturedAtMs = now,
                msisdnHash = primaryMsisdnHash,
                slotFingerprintHashes = slotFingerprintHashes,
                slotMsisdnHashes = slotMsisdnHashes
            ).also {
                synchronized(cacheLock) { cachedSnapshot = it }
                _liveSnapshot.value = it
            }
        }

        val hasCarrierFallback = rawSimState == TelephonyManager.SIM_STATE_READY && !tmOperator.isNullOrBlank()
        val fallbackSimFp = if (hasCarrierFallback) {
            sha256Hex("LITHOQ_SIM_CARRIER_FALLBACK_V1:cid=$tmCarrierId|mccmnc=${tmOperator.orEmpty()}|country=${tmCountry.orEmpty()}")
        } else null
        val fallbackCarrierFp = if (hasCarrierFallback) {
            sha256Hex("LITHOQ_CARRIER_V1:cid=$tmCarrierId|mccmnc=${tmOperator.orEmpty()}|country=${tmCountry.orEmpty()}|esim=false")
        } else null

        val stateLabel = when {
            hasCarrierFallback -> "READY"
            anySlotAbsent -> "ABSENT"
            anySlotNotReady || anySlotUnknown -> "NOT_READY"
            rawSimState == TelephonyManager.SIM_STATE_PIN_REQUIRED ||
                rawSimState == TelephonyManager.SIM_STATE_PUK_REQUIRED ||
                rawSimState == TelephonyManager.SIM_STATE_NETWORK_LOCKED -> "LOCKED"
            else -> "NOT_READY"
        }

        return LiveSimSnapshot(
            permissionGranted = true,
            phoneNumbersGranted = phoneNumbersGranted,
            simPresent = hasCarrierFallback,
            simState = stateLabel,
            simFingerprintHash = fallbackSimFp,
            carrierSignatureHash = fallbackCarrierFp,
            carrierMccMnc = tmOperator,
            carrierName = tmOperatorName,
            countryIso = tmCountry,
            slotCount = if (hasCarrierFallback) 1 else 0,
            isEsim = false,
            capturedAtMs = now
        ).also {
            synchronized(cacheLock) { cachedSnapshot = it }
            _liveSnapshot.value = it
        }
    }

    fun startMonitoring(context: Context) {
        val appCtx = context.applicationContext
        if (!isMonitoring.compareAndSet(false, true)) {
            return
        }
        onRadioOrSimEvent(appCtx, "START_MONITORING", syncWithServer = false)
        try {
            val subManager = appCtx.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
            if (subManager != null) {
                val listener = object : SubscriptionManager.OnSubscriptionsChangedListener() {
                    override fun onSubscriptionsChanged() {
                        invalidateCache()
                        onRadioOrSimEvent(appCtx, "SUBSCRIPTION_CHANGED", syncWithServer = true)
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    subManager.addOnSubscriptionsChangedListener(appCtx.mainExecutor, listener)
                } else {
                    @Suppress("DEPRECATION")
                    subManager.addOnSubscriptionsChangedListener(listener)
                }
                subsListener = listener
            }
        } catch (_: Throwable) {}

        try {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    invalidateCache()
                    onRadioOrSimEvent(appCtx, "SIM_STATE_CHANGED", syncWithServer = true)
                }
            }
            ContextCompat.registerReceiver(
                appCtx,
                receiver,
                IntentFilter("android.telephony.action.SIM_STATE_CHANGED"),
                ContextCompat.RECEIVER_EXPORTED
            )
            simStateReceiver = receiver
        } catch (_: Throwable) {}
    }

    fun stopMonitoring(context: Context) {
        if (!isMonitoring.compareAndSet(true, false)) {
            return
        }
        val appCtx = context.applicationContext
        try {
            val subManager = appCtx.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
            subsListener?.let { subManager?.removeOnSubscriptionsChangedListener(it) }
            subsListener = null
        } catch (_: Throwable) {}
        try {
            simStateReceiver?.let { appCtx.unregisterReceiver(it) }
            simStateReceiver = null
        } catch (_: Throwable) {}
    }

    fun isSessionHardLocked(context: Context): Boolean {
        val appCtx = context.applicationContext
        val sessionManager = SessionManager.getInstance(appCtx)
        val accountId = sessionManager.getAccountId()?.trim().orEmpty()
        val token = sessionManager.getAccessToken()
        if (!sessionManager.isLoggedIn() || accountId.isEmpty() || token.isNullOrBlank() || isDemoSession(accountId, token)) {
            return false
        }
        if (isNumberChangeWindowActive()) {
            return false
        }
        if (_hardLockState.value != null) {
            return true
        }
        val eval = evaluateHardLockForAccount(appCtx, accountId, getSnapshot(appCtx, forceRefresh = false))
        return eval != null
    }

    fun isSimMissingOrMismatched(context: Context): Boolean {
        val appCtx = context.applicationContext
        val sessionManager = SessionManager.getInstance(appCtx)
        val accountId = sessionManager.getAccountId()?.trim().orEmpty()
        val token = sessionManager.getAccessToken()
        if (!sessionManager.isLoggedIn() || accountId.isEmpty() || token.isNullOrBlank() || isDemoSession(accountId, token)) {
            _awaitingBootSimSettle.value = false
            return false
        }
        val snap = getSnapshot(appCtx, forceRefresh = false)
        return evaluateHardLockForAccount(appCtx, accountId, snap, scheduleSettleIfNeeded = true) != null
    }

    fun isSessionSoftLocked(context: Context): Boolean {
        return isAwaitingSimReadiness(context) || isNumberChangeWindowActive()
    }

    /**
     * Blocks outbound messaging/network traffic in SimSwapGuardInterceptor and MessageWebSocketClient
     * right after reboot while TelephonyManager is still settling from UNKNOWN / NOT_READY to READY,
     * without prematurely wiping a valid persistent login.
     */
    fun isAwaitingSimReadiness(context: Context): Boolean {
        val appCtx = context.applicationContext
        val sessionManager = SessionManager.getInstance(appCtx)
        val accountId = sessionManager.getAccountId()?.trim().orEmpty()
        val token = sessionManager.getAccessToken()
        if (!sessionManager.isLoggedIn() || accountId.isEmpty() || token.isNullOrBlank() || isDemoSession(accountId, token)) {
            return false
        }
        if (isNumberChangeWindowActive() && accountId == numberChangeWindowAccountId) {
            return false
        }
        if (_awaitingBootSimSettle.value) {
            return true
        }
        val pinned = getLocalPinnedHash(appCtx, accountId)
        val serverHashPrefix = openPrefs(appCtx)?.getString(KEY_SERVER_HASH_PREFIX + accountId, null)
            ?.takeIf { it.isNotBlank() }
        if (pinned == null && serverHashPrefix == null) {
            return false
        }
        val snap = getSnapshot(appCtx, forceRefresh = false)
        return snap.simState == "NOT_READY" || snap.simState == "UNKNOWN"
    }

    internal fun shouldDeferAbsentLogoutDuringBootSettle(
        simState: String,
        simPresent: Boolean,
        isPinnedSwapMismatch: Boolean,
        bootSettleAlreadyConfirmed: Boolean,
        elapsedSinceBootMs: Long
    ): Boolean {
        if (isPinnedSwapMismatch) return false
        if (simState == "NOT_READY" || simState == "UNKNOWN") return true
        if ((simState == "ABSENT" || !simPresent) &&
            !bootSettleAlreadyConfirmed &&
            elapsedSinceBootMs in 0L..RECENT_BOOT_WINDOW_MS
        ) {
            return true
        }
        return false
    }

    fun pinCurrentSimLocally(
        context: Context,
        accountId: String,
        snapshot: LiveSimSnapshot,
        registeredPhone: String? = null,
        explicitSlotHash: String? = null
    ) {
        val appCtx = context.applicationContext
        val cleanId = accountId.trim()
        val msisdnHash = normalizePhoneMsisdnHash(registeredPhone) ?: snapshot.msisdnHash
        val selectedSlotHash = explicitSlotHash?.takeIf { it.isNotBlank() }
            ?: run {
                if (msisdnHash != null && snapshot.slotFingerprintHashes.size == snapshot.slotMsisdnHashes.size) {
                    val idx = snapshot.slotMsisdnHashes.indexOfFirst { it.equals(msisdnHash, ignoreCase = true) }
                    if (idx >= 0) snapshot.slotFingerprintHashes[idx] else null
                } else null
            }
            ?: snapshot.simFingerprintHash
            ?: return
        if (cleanId.isEmpty() || !snapshot.simPresent) return
        val prefs = openPrefs(appCtx) ?: return
        val wasLocked = _hardLockState.value != null
        prefs.edit()
            .putString(KEY_PINNED_FP_PREFIX + cleanId, selectedSlotHash)
            .apply {
                if (msisdnHash != null) putString(KEY_PINNED_MSISDN_PREFIX + cleanId, msisdnHash)
            }
            .putString(KEY_PINNED_CARRIER_PREFIX + cleanId, snapshot.carrierName.orEmpty())
            .putString(KEY_PINNED_MCCMNC_PREFIX + cleanId, snapshot.carrierMccMnc.orEmpty())
            .putBoolean(KEY_STRICT_LOCK_PREFIX + cleanId, true)
            .putString(KEY_SERVER_STATUS_PREFIX + cleanId, "BOUND")
            .putString(KEY_SERVER_HASH_PREFIX + cleanId, selectedSlotHash.take(12))
            .apply()
        pendingNotReadyCheckJob?.cancel()
        applyHardLockTransition(appCtx, wasLocked, null, source = "LOCAL_PIN")
    }

    fun syncFromServerStatus(
        context: Context,
        accountId: String,
        status: SimBindingStatusResponse,
        localSnapshot: LiveSimSnapshot? = null
    ) {
        val appCtx = context.applicationContext
        val cleanId = accountId.trim()
        if (cleanId.isEmpty()) return
        val prefs = openPrefs(appCtx)
        prefs?.edit()
            ?.putBoolean(KEY_STRICT_LOCK_PREFIX + cleanId, true)
            ?.putString(KEY_SERVER_STATUS_PREFIX + cleanId, status.status)
            ?.putString(KEY_PINNED_CARRIER_PREFIX + cleanId, status.carrierName.orEmpty())
            ?.putString(KEY_PINNED_MCCMNC_PREFIX + cleanId, status.carrierMccMnc.orEmpty())
            ?.putString(KEY_SERVER_HASH_PREFIX + cleanId, status.boundHashPrefix.orEmpty())
            ?.apply()

        val snap = localSnapshot ?: getSnapshot(appCtx, forceRefresh = false)
        if (status.isBound && status.status == "BOUND" && snap.simPresent) {
            val matchingHash = when {
                !status.boundHashPrefix.isNullOrBlank() ->
                    snap.slotFingerprintHashes.firstOrNull { it.startsWith(status.boundHashPrefix, ignoreCase = true) }
                        ?: snap.simFingerprintHash?.takeIf { it.startsWith(status.boundHashPrefix, ignoreCase = true) }
                else -> snap.simFingerprintHash
            }
            if (matchingHash != null) {
                prefs?.edit()?.putString(KEY_PINNED_FP_PREFIX + cleanId, matchingHash)?.apply()
            }
        }

        val wasLocked = _hardLockState.value != null
        val evaluatedLock = evaluateHardLockForAccount(appCtx, cleanId, snap)
        val finalLock = evaluatedLock ?: when {
            status.status == "SWAP_DETECTED" -> SimHardLockState(
                reason = SimHardLockReason.SIM_SWAP_DETECTED,
                title = "Different SIM Detected — Signed Out",
                message = "The SIM card in this device does not match your account's registered SIM. Insert your registered SIM and sign in again.",
                expectedCarrier = formatCarrier(status.carrierName, status.carrierMccMnc),
                observedCarrier = formatCarrier(snap.carrierName, snap.carrierMccMnc),
                boundHashPrefix = status.boundHashPrefix,
                observedHashPrefix = snap.fingerprintPrefix()
            )
            status.status == "SIM_REMOVED" -> SimHardLockState(
                reason = SimHardLockReason.SIM_EJECTED,
                title = "SIM Ejected — Signed Out",
                message = "Your registered SIM card was removed from this device. Insert your registered SIM (${formatCarrier(status.carrierName, status.carrierMccMnc)}) and sign in again.",
                expectedCarrier = formatCarrier(status.carrierName, status.carrierMccMnc),
                observedCarrier = "No SIM Inserted",
                boundHashPrefix = status.boundHashPrefix
            )
            else -> null
        }

        applyHardLockTransition(appCtx, wasLocked, finalLock, source = "SERVER_SYNC")
    }

    fun getLocalPinnedHash(context: Context, accountId: String): String? {
        val cleanId = accountId.trim()
        if (cleanId.isEmpty()) return null
        return openPrefs(context)?.getString(KEY_PINNED_FP_PREFIX + cleanId, null)?.takeIf { it.isNotBlank() }
    }

    fun evaluateLocalSim(context: Context, accountId: String): LocalSimEvaluation {
        val snap = getSnapshot(context, forceRefresh = true)
        val pinned = getLocalPinnedHash(context, accountId)
        if (!snap.permissionGranted) return LocalSimEvaluation.PERMISSION_REQUIRED
        if (snap.simState == "ABSENT" || (!snap.simPresent && snap.simState != "NOT_READY")) {
            return LocalSimEvaluation.SIM_REMOVED
        }
        if (pinned == null) return LocalSimEvaluation.UNBOUND
        return if (snap.matchesPinnedHash(pinned)) {
            LocalSimEvaluation.MATCH
        } else {
            LocalSimEvaluation.SIM_SWAP_DETECTED
        }
    }

    fun onServerSimSwapDetected(
        context: Context,
        message: String?,
        expectedCarrier: String?,
        observedCarrier: String?,
        boundHashPrefix: String?,
        observedHashPrefix: String?,
        isSimEjected: Boolean = false
    ) {
        if (isNumberChangeWindowActive()) {
            return
        }
        val appCtx = context.applicationContext
        val reason = if (isSimEjected || observedCarrier.equals("SIM_ABSENT", ignoreCase = true)) {
            SimHardLockReason.SIM_EJECTED
        } else {
            SimHardLockReason.SIM_SWAP_DETECTED
        }
        val title = if (reason == SimHardLockReason.SIM_EJECTED) {
            "SIM Ejected — Signed Out"
        } else {
            "Different SIM Detected — Signed Out"
        }
        val resolvedMsg = message?.takeIf { it.isNotBlank() }
            ?: if (reason == SimHardLockReason.SIM_EJECTED) {
                "Your registered SIM card was removed from this device. Insert your bound SIM to sign in again."
            } else {
                "Your registered SIM card was replaced. Insert your registered SIM to continue."
            }
        GlobalFaultHandler.recordFault(
            source = FaultSource.SECURITY_POLICY,
            title = title,
            message = resolvedMsg,
            severity = FaultSeverity.CRITICAL,
            endpointOrComponent = "SimSwapGuardInterceptor",
            httpStatus = 403,
            surfaceAlert = false
        )
        val wasLocked = _hardLockState.value != null
        val newLock = SimHardLockState(
            reason = reason,
            title = title,
            message = resolvedMsg,
            expectedCarrier = expectedCarrier,
            observedCarrier = observedCarrier,
            boundHashPrefix = boundHashPrefix,
            observedHashPrefix = observedHashPrefix
        )
        applyHardLockTransition(appCtx, wasLocked, newLock, source = "HTTP_403")
    }

    fun clearSessionState(context: Context, accountId: String?) {
        pendingNotReadyCheckJob?.cancel()
        bootSettleCompletedAfterAbsent = false
        _awaitingBootSimSettle.value = false
        endNumberChangeWindow()
        _hardLockState.value = null
        val cleanId = accountId?.trim().orEmpty()
        if (cleanId.isNotEmpty()) {
            openPrefs(context)?.edit()
                ?.remove(KEY_PINNED_FP_PREFIX + cleanId)
                ?.remove(KEY_PINNED_MSISDN_PREFIX + cleanId)
                ?.remove(KEY_PINNED_CARRIER_PREFIX + cleanId)
                ?.remove(KEY_PINNED_MCCMNC_PREFIX + cleanId)
                ?.remove(KEY_STRICT_LOCK_PREFIX + cleanId)
                ?.remove(KEY_SERVER_STATUS_PREFIX + cleanId)
                ?.remove(KEY_SERVER_HASH_PREFIX + cleanId)
                ?.apply()
        }
    }

    fun clearSwapAlertAfterRebind() {
        _hardLockState.value = null
    }

    fun checkAndSyncOnResume(context: Context) {
        invalidateCache()
        onRadioOrSimEvent(context.applicationContext, "ON_RESUME", syncWithServer = true)
    }

    fun recheckNow(context: Context): SimHardLockState? {
        val appCtx = context.applicationContext
        invalidateCache()
        val sessionManager = SessionManager.getInstance(appCtx)
        val accountId = sessionManager.getAccountId()?.trim().orEmpty()
        val token = sessionManager.getAccessToken()
        if (!sessionManager.isLoggedIn() || accountId.isEmpty() || token.isNullOrBlank() || isDemoSession(accountId, token)) {
            _hardLockState.value = null
            return null
        }
        val snap = getSnapshot(appCtx, forceRefresh = true)
        if (snap.simState == "NOT_READY" || snap.simState == "UNKNOWN") {
            _awaitingBootSimSettle.value = true
            scheduleNotReadyStabilizationCheck(appCtx, accountId, "RECHECK_NOW", syncWithServer = true, delayMs = BOOT_SETTLE_GRACE_MS)
            return _hardLockState.value
        }
        val wasLocked = _hardLockState.value != null
        val evaluated = evaluateHardLockForAccount(appCtx, accountId, snap, scheduleSettleIfNeeded = true)
        applyHardLockTransition(appCtx, wasLocked, evaluated, source = "MANUAL_RECHECK")
        if (evaluated == null && !_awaitingBootSimSettle.value) {
            scope.launch {
                syncRuntimeWithServer(appCtx, accountId, getSnapshot(appCtx, forceRefresh = false))
            }
        }
        return _hardLockState.value
    }

    private fun onRadioOrSimEvent(context: Context, source: String, syncWithServer: Boolean) {
        val sessionManager = SessionManager.getInstance(context)
        val accountId = sessionManager.getAccountId()?.trim().orEmpty()
        val token = sessionManager.getAccessToken()
        if (!sessionManager.isLoggedIn() || accountId.isEmpty() || token.isNullOrBlank() || isDemoSession(accountId, token)) {
            getSnapshot(context, forceRefresh = true)
            _awaitingBootSimSettle.value = false
            _hardLockState.value = null
            return
        }

        scope.launch {
            val snap = getSnapshot(context, forceRefresh = true)
            if (snap.simState == "NOT_READY" || snap.simState == "UNKNOWN") {
                _awaitingBootSimSettle.value = true
                scheduleNotReadyStabilizationCheck(context, accountId, source, syncWithServer, delayMs = BOOT_SETTLE_GRACE_MS)
                return@launch
            }

            val wasAwaiting = _awaitingBootSimSettle.value
            val wasLocked = _hardLockState.value != null
            val evaluated = evaluateHardLockForAccount(context, accountId, snap, scheduleSettleIfNeeded = true)
            if (_awaitingBootSimSettle.value && evaluated == null) {
                return@launch
            }
            pendingNotReadyCheckJob?.cancel()
            _awaitingBootSimSettle.value = false
            applyHardLockTransition(context, wasLocked, evaluated, source = source)

            if (evaluated == null && wasAwaiting) {
                try {
                    MessageWebSocketClient.getInstance(context).connect()
                    PushNotificationCoordinator.initializeAndSync(context)
                } catch (_: Throwable) {}
            }

            if (syncWithServer && evaluated == null && !isNumberChangeWindowActive() && NetworkModule.isOnline(context)) {
                syncRuntimeWithServer(context, accountId, snap)
            }
        }
    }

    private fun scheduleNotReadyStabilizationCheck(
        context: Context,
        accountId: String,
        source: String,
        syncWithServer: Boolean,
        delayMs: Long = NOT_READY_GRACE_MS
    ) {
        pendingNotReadyCheckJob?.cancel()
        pendingNotReadyCheckJob = scope.launch {
            delay(delayMs)
            invalidateCache()
            bootSettleCompletedAfterAbsent = true
            val settled = getSnapshot(context, forceRefresh = true)
            val stillSettling = settled.simState == "NOT_READY" || settled.simState == "UNKNOWN"
            _awaitingBootSimSettle.value = stillSettling
            val wasLocked = _hardLockState.value != null
            val evaluated = evaluateHardLockForAccount(context, accountId, settled, scheduleSettleIfNeeded = false)
            applyHardLockTransition(context, wasLocked, evaluated, source = "${source}_SETTLED")
            if (evaluated == null && !stillSettling) {
                try {
                    MessageWebSocketClient.getInstance(context).connect()
                    PushNotificationCoordinator.initializeAndSync(context)
                } catch (_: Throwable) {}
            }
            if (syncWithServer && evaluated == null && !stillSettling && !isNumberChangeWindowActive() && NetworkModule.isOnline(context)) {
                syncRuntimeWithServer(context, accountId, settled)
            }
        }
    }

    private suspend fun syncRuntimeWithServer(context: Context, accountId: String, snap: LiveSimSnapshot) {
        try {
            val res = NetworkModule.getIdentityApiService(context)
                .verifySimBinding(snap.toApiPayload())
            if (res.isSuccessful && res.body() != null) {
                syncFromServerStatus(context, accountId, res.body()!!, snap)
            }
        } catch (_: Exception) {}
    }

    private fun evaluateHardLockForAccount(
        context: Context,
        accountId: String,
        snap: LiveSimSnapshot,
        scheduleSettleIfNeeded: Boolean = false
    ): SimHardLockState? {
        if (isNumberChangeWindowActive() && accountId == numberChangeWindowAccountId) {
            return null
        }

        val prefs = openPrefs(context) ?: return null
        val pinned = prefs.getString(KEY_PINNED_FP_PREFIX + accountId, null)?.takeIf { it.isNotBlank() }
        val pinnedMsisdn = prefs.getString(KEY_PINNED_MSISDN_PREFIX + accountId, null)?.takeIf { it.isNotBlank() }
        val serverHashPrefix = prefs.getString(KEY_SERVER_HASH_PREFIX + accountId, null)?.takeIf { it.isNotBlank() }

        val expectedCarrier = formatCarrier(
            prefs.getString(KEY_PINNED_CARRIER_PREFIX + accountId, null),
            prefs.getString(KEY_PINNED_MCCMNC_PREFIX + accountId, null)
        )
        val boundPrefix = pinned?.let { if (it.length > 12) it.substring(0, 12) else it } ?: serverHashPrefix

        if (!snap.permissionGranted) {
            if (snap.simState == "NOT_READY" || snap.simState == "UNKNOWN") {
                if (scheduleSettleIfNeeded) {
                    _awaitingBootSimSettle.value = true
                    scheduleNotReadyStabilizationCheck(context, accountId, "BOOT_PERM", syncWithServer = true, delayMs = BOOT_SETTLE_GRACE_MS)
                }
                return null
            }
            if (snap.simState == "ABSENT") {
                val elapsedBoot = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(Long.MAX_VALUE)
                if (scheduleSettleIfNeeded && shouldDeferAbsentLogoutDuringBootSettle(
                        simState = snap.simState,
                        simPresent = snap.simPresent,
                        isPinnedSwapMismatch = false,
                        bootSettleAlreadyConfirmed = bootSettleCompletedAfterAbsent,
                        elapsedSinceBootMs = elapsedBoot
                    )
                ) {
                    _awaitingBootSimSettle.value = true
                    scheduleNotReadyStabilizationCheck(context, accountId, "BOOT_ABSENT", syncWithServer = true, delayMs = BOOT_SETTLE_GRACE_MS)
                    return null
                }
                return SimHardLockState(
                    reason = SimHardLockReason.SIM_EJECTED,
                    title = "SIM Ejected — Signed Out",
                    message = "Your registered SIM card was ejected from this device. Insert your registered SIM ($expectedCarrier) to sign in again.",
                    expectedCarrier = expectedCarrier,
                    observedCarrier = "No SIM Inserted",
                    boundHashPrefix = boundPrefix
                )
            }
            return SimHardLockState(
                reason = SimHardLockReason.PERMISSION_REQUIRED,
                title = "Phone Permission Required — Signed Out",
                message = "Phone State permission is required to verify your registered SIM card ($expectedCarrier). Grant permission and sign in again.",
                expectedCarrier = expectedCarrier,
                observedCarrier = "Permission Denied",
                boundHashPrefix = boundPrefix
            )
        }

        if (snap.simState == "NOT_READY" || snap.simState == "UNKNOWN") {
            if (scheduleSettleIfNeeded) {
                _awaitingBootSimSettle.value = true
                scheduleNotReadyStabilizationCheck(context, accountId, "BOOT_RADIO", syncWithServer = true, delayMs = BOOT_SETTLE_GRACE_MS)
            }
            return null
        }

        if (snap.simState == "ABSENT" || (!snap.simPresent)) {
            val elapsedBoot = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(Long.MAX_VALUE)
            if (scheduleSettleIfNeeded && shouldDeferAbsentLogoutDuringBootSettle(
                    simState = snap.simState,
                    simPresent = snap.simPresent,
                    isPinnedSwapMismatch = false,
                    bootSettleAlreadyConfirmed = bootSettleCompletedAfterAbsent,
                    elapsedSinceBootMs = elapsedBoot
                )
            ) {
                _awaitingBootSimSettle.value = true
                scheduleNotReadyStabilizationCheck(context, accountId, "BOOT_ABSENT", syncWithServer = true, delayMs = BOOT_SETTLE_GRACE_MS)
                return null
            }
            return SimHardLockState(
                reason = SimHardLockReason.SIM_EJECTED,
                title = "SIM Ejected — Signed Out",
                message = "Signed out because your registered SIM card ($expectedCarrier) is not in this device. Insert your bound SIM to use Lithoq.",
                expectedCarrier = expectedCarrier,
                observedCarrier = "No SIM Inserted",
                boundHashPrefix = boundPrefix
            )
        }
        _awaitingBootSimSettle.value = false

        // Check registered MSISDN mismatch without false-triggering when bound Slot 1 has blank EF_MSISDN on Dual-SIM devices
        if (pinnedMsisdn != null) {
            val isMsisdnConflict = if (pinned != null && snap.slotFingerprintHashes.isNotEmpty() &&
                snap.slotFingerprintHashes.size == snap.slotMsisdnHashes.size
            ) {
                val boundIdx = snap.slotFingerprintHashes.indexOfFirst { it.equals(pinned, ignoreCase = true) }
                if (boundIdx >= 0) {
                    val boundSlotMsisdn = snap.slotMsisdnHashes[boundIdx]
                    boundSlotMsisdn.isNotBlank() && !boundSlotMsisdn.equals(pinnedMsisdn, ignoreCase = true)
                } else {
                    false
                }
            } else {
                val anyBlank = snap.slotMsisdnHashes.any { it.isBlank() }
                val anyNonBlank = snap.slotMsisdnHashes.any { it.isNotBlank() } || !snap.msisdnHash.isNullOrBlank()
                val matchesMsisdn = snap.msisdnHash.equals(pinnedMsisdn, ignoreCase = true) ||
                    snap.slotMsisdnHashes.any { it.equals(pinnedMsisdn, ignoreCase = true) }
                if (snap.slotFingerprintHashes.size > 1 && anyBlank) {
                    false
                } else {
                    anyNonBlank && !matchesMsisdn
                }
            }
            if (isMsisdnConflict) {
                val observedCarrier = formatCarrier(snap.carrierName, snap.carrierMccMnc)
                return SimHardLockState(
                    reason = SimHardLockReason.SIM_SWAP_DETECTED,
                    title = "Different SIM Number — Signed Out",
                    message = "The SIM in this device belongs to a different phone number. Only your registered SIM card can access this account.",
                    expectedCarrier = expectedCarrier,
                    observedCarrier = observedCarrier,
                    boundHashPrefix = boundPrefix,
                    observedHashPrefix = snap.fingerprintPrefix()
                )
            }
        }

        if (pinned != null && !snap.matchesPinnedHash(pinned)) {
            val observedCarrier = formatCarrier(snap.carrierName, snap.carrierMccMnc)
            return SimHardLockState(
                reason = SimHardLockReason.SIM_SWAP_DETECTED,
                title = "Different SIM Detected — Signed Out",
                message = "The SIM currently in this device ($observedCarrier) does not match your registered SIM ($expectedCarrier). Insert your original SIM to sign in.",
                expectedCarrier = expectedCarrier,
                observedCarrier = observedCarrier,
                boundHashPrefix = boundPrefix,
                observedHashPrefix = snap.fingerprintPrefix()
            )
        }

        if (pinned == null && !serverHashPrefix.isNullOrBlank()) {
            val matchesPrefix = snap.simFingerprintHash?.startsWith(serverHashPrefix, ignoreCase = true) == true ||
                snap.slotFingerprintHashes.any { it.startsWith(serverHashPrefix, ignoreCase = true) }
            if (!matchesPrefix && snap.simFingerprintHash != null) {
                val observedCarrier = formatCarrier(snap.carrierName, snap.carrierMccMnc)
                return SimHardLockState(
                    reason = SimHardLockReason.SIM_SWAP_DETECTED,
                    title = "Different SIM Detected — Signed Out",
                    message = "The SIM currently in this device ($observedCarrier) does not match your server-bound SIM ($expectedCarrier). Insert your original SIM to sign in.",
                    expectedCarrier = expectedCarrier,
                    observedCarrier = observedCarrier,
                    boundHashPrefix = boundPrefix,
                    observedHashPrefix = snap.fingerprintPrefix()
                )
            }
        }

        return null
    }

    private fun applyHardLockTransition(
        context: Context,
        wasLocked: Boolean,
        newLock: SimHardLockState?,
        source: String
    ) {
        if (newLock != null && isNumberChangeWindowActive()) {
            return
        }
        _hardLockState.value = newLock
        if (newLock != null) {
            if (!wasLocked) {
                GlobalFaultHandler.recordFault(
                    source = FaultSource.SECURITY_POLICY,
                    title = newLock.title,
                    message = newLock.message,
                    severity = FaultSeverity.CRITICAL,
                    endpointOrComponent = "SimBindingManager.$source",
                    surfaceAlert = false
                )
            }
            try {
                MessageWebSocketClient.getInstance(context).disconnect()
            } catch (_: Throwable) {}
            try {
                SseNotificationStreamClient.stop(pausedByUser = false)
            } catch (_: Throwable) {}
            scope.launch {
                runCatching {
                    app.platform.client.core.call.service.CallCoordinator.getInstance(context).endCall("SIM removed")
                }
            }

            // Immediately request auto-logout (preserving local encrypted DB)
            _logoutSignals.tryEmit(
                SimAutoLogoutEvent(
                    reason = newLock.reason,
                    title = newLock.title,
                    message = newLock.message
                )
            )
        } else if (wasLocked) {
            try {
                val sm = SessionManager.getInstance(context)
                if (sm.isLoggedIn() && NetworkModule.isOnline(context)) {
                    MessageWebSocketClient.getInstance(context).connect()
                    PushNotificationCoordinator.initializeAndSync(context)
                }
            } catch (_: Throwable) {}
        }
    }

    private fun isAirplaneModeOn(context: Context): Boolean {
        return try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        } catch (_: Throwable) {
            false
        }
    }

    private fun isDemoSession(accountId: String, token: String?): Boolean {
        return NetworkEnvironmentConfig.isDebugBuild &&
            (accountId == "TEST-8842-DEM9" || token?.startsWith("test_") == true)
    }

    private fun openPrefs(context: Context): SharedPreferences? {
        return try {
            FailClosedEncryptedPrefs.open(context.applicationContext, PREFS_FILE)
        } catch (_: Throwable) {
            null
        }
    }

    private fun formatCarrier(name: String?, mccMnc: String?): String {
        val cleanName = name?.takeIf { it.isNotBlank() }
        val cleanCode = mccMnc?.takeIf { it.isNotBlank() }
        return when {
            cleanName != null && cleanCode != null -> "$cleanName ($cleanCode)"
            cleanName != null -> cleanName
            cleanCode != null -> "MCC/MNC $cleanCode"
            else -> "Registered SIM"
        }
    }

    private fun sha256Hex(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
