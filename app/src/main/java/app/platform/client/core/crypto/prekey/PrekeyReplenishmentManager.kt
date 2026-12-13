package app.platform.client.core.crypto.prekey

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import app.platform.client.core.database.security.DatabaseAuthRequiredException
import app.platform.client.core.crypto.vault.BackupStoragePreferences
import app.platform.client.core.diagnostics.FaultSeverity
import app.platform.client.core.diagnostics.FaultSource
import app.platform.client.core.diagnostics.GlobalFaultHandler
import app.platform.client.core.network.transport.CensorshipResilientTransportManager
import app.platform.client.core.session.SessionManager
import app.platform.client.repository.KeyTransparencyRepository
import app.platform.client.repository.PrekeyRepository
import app.platform.client.repository.PrekeySyncOutcome
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Background OTPK Low-Water-Mark Replenishment & 7-Day Prekey Rotation Engine.
 *
 * Continuously and silently maintains the sovereign prekey lifecycle:
 * 1. Proactive Low-Water Threshold Check (< 25 OTPKs triggers automatic generation & upload of 50 new pairs).
 * 2. Connectivity-Aware Auto-Sync: Automatically checks once network connectivity returns (flap-debounced).
 * 3. Reactive Alert Replenishment: Immediate response on 'LOW_PREKEYS' push or local consumption < 25.
 * 4. Automatic >= 7-day Signed Prekey (Classical Curve25519 + Kyber-1024) rotation & 14-day pruning.
 */
object PrekeyReplenishmentManager {

    private const val TAG = "PrekeyReplenishMgr"
    private const val PREKEY_JOB_ID = 41007
    const val LOW_WATER_THRESHOLD = 25L
    const val REPLENISH_BATCH_SIZE = 50
    private const val PERIODIC_CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000L // 6 hours
    private const val PASSIVE_SYNC_COOLDOWN_NANOS = 5L * 60L * 1000L * 1_000_000L // 5 minutes
    private const val NETWORK_FLAP_DEBOUNCE_NANOS = 15L * 1000L * 1_000_000L // 15 seconds

    private val daemonScope = CoroutineScope(
        Dispatchers.IO + SupervisorJob() + GlobalFaultHandler.coroutineExceptionHandler
    )
    private val isSyncInFlight = AtomicBoolean(false)
    private val pendingForcedRecheck = AtomicBoolean(false)
    private val isNetworkCallbackRegistered = AtomicBoolean(false)
    private val lastPassiveSyncNanos = java.util.concurrent.atomic.AtomicLong(Long.MIN_VALUE)
    private val lastNetworkCallbackNanos = java.util.concurrent.atomic.AtomicLong(Long.MIN_VALUE)

    @Volatile
    private var watcherJob: Job? = null
    private val repository = PrekeyRepository()

    /**
     * Ensures the process-scoped background watcher and connectivity listener are active,
     * self-healing if the periodic loop was previously stopped, and dispatches an initial sync.
     */
    fun initialize(context: Context) {
        val appContext = context.applicationContext
        ensureDaemonStarted(appContext)
        daemonScope.launch {
            checkAndReplenish(appContext, force = false)
        }
    }

    /**
     * Silently nudges the background engine on app foreground or session resume, debounced to avoid
     * redundant network checks across rapid navigation or screen switches.
     */
    fun triggerPassiveSync(context: Context) {
        val appContext = context.applicationContext
        ensureDaemonStarted(appContext)
        daemonScope.launch {
            checkAndReplenish(appContext, force = false)
        }
    }

    /**
     * Checks pool status against backend and local SQLCipher DB, rotating/replenishing silently.
     * When [force] is false, skips if a recent authenticated sync completed within 5 minutes.
     */
    suspend fun checkAndReplenish(context: Context, force: Boolean = true): Boolean {
        return runReplenishmentCycle(context, force) == PrekeySyncOutcome.COMPLETED_CHANGES
    }

    /**
     * Executed by PrekeyMaintenanceJobService for OS-scheduled periodic background execution
     * even across app process termination.
     */
    suspend fun runScheduledMaintenance(context: Context): PrekeySyncOutcome {
        return runReplenishmentCycle(context, force = true)
    }

    /**
     * Clears in-memory cooldowns and cancels OS-scheduled background prekey maintenance
     * when logging out or switching accounts so a subsequent session starts cleanly.
     */
    fun onSessionCleared(context: Context) {
        val appContext = context.applicationContext
        lastPassiveSyncNanos.set(Long.MIN_VALUE)
        lastNetworkCallbackNanos.set(Long.MIN_VALUE)
        pendingForcedRecheck.set(false)
        KeyTransparencyRepository.resetBackgroundCooldown()
        try {
            val scheduler = appContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            scheduler?.cancel(PREKEY_JOB_ID)
        } catch (_: Exception) {}
    }

    private suspend fun runReplenishmentCycle(context: Context, force: Boolean): PrekeySyncOutcome {
        val appContext = context.applicationContext
        if (!force && isWithinPassiveCooldown()) {
            return PrekeySyncOutcome.COMPLETED_NO_CHANGES
        }
        if (!isSyncInFlight.compareAndSet(false, true)) {
            if (force) {
                pendingForcedRecheck.set(true)
            }
            return PrekeySyncOutcome.COMPLETED_NO_CHANGES
        }

        var latestOutcome = PrekeySyncOutcome.SKIPPED_UNAUTHENTICATED
        var anyChangesMade = false
        try {
            var isFirstPass = true
            do {
                val forcedPass = pendingForcedRecheck.getAndSet(false) || (isFirstPass && force)
                isFirstPass = false
                if (!forcedPass && isWithinPassiveCooldown()) {
                    continue
                }
                val outcome = repository.checkAndAutoReplenishWithOutcome(appContext)
                latestOutcome = outcome
                if (outcome == PrekeySyncOutcome.COMPLETED_CHANGES) {
                    anyChangesMade = true
                    Log.i(TAG, "Pre-key replenishment cycle completed successfully.")
                }
                // Only advance cooldown after a real authenticated sync succeeded cleanly; never
                // poison cooldown when skipped pre-login, offline, or deferred due to errors.
                if (outcome == PrekeySyncOutcome.COMPLETED_CHANGES ||
                    outcome == PrekeySyncOutcome.COMPLETED_NO_CHANGES
                ) {
                    lastPassiveSyncNanos.set(System.nanoTime())
                    KeyTransparencyRepository().runSilentBackgroundAudits(appContext, force = forcedPass)
                    CensorshipResilientTransportManager.triggerSilentBridgeSync(appContext, force = forcedPass)
                }
            } while (pendingForcedRecheck.get())

            return if (anyChangesMade) PrekeySyncOutcome.COMPLETED_CHANGES else latestOutcome
        } catch (e: DatabaseAuthRequiredException) {
            Log.i(TAG, "Prekey maintenance deferred: hardware key custody awaiting user unlock.")
            return if (anyChangesMade) PrekeySyncOutcome.COMPLETED_CHANGES else PrekeySyncOutcome.DEFERRED_OFFLINE_OR_ERROR
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "Silent prekey replenishment check encountered error: ${e.message}")
            GlobalFaultHandler.recordFault(
                source = FaultSource.BACKGROUND_PREKEY,
                title = "Background Prekey Sync Exception",
                message = e.message ?: e.javaClass.simpleName,
                severity = FaultSeverity.ERROR,
                endpointOrComponent = "PrekeyReplenishmentManager",
                throwable = e,
                surfaceAlert = isDeviceOnlineSafe(appContext)
            )
            return if (anyChangesMade) PrekeySyncOutcome.COMPLETED_CHANGES else PrekeySyncOutcome.DEFERRED_OFFLINE_OR_ERROR
        } finally {
            isSyncInFlight.set(false)
        }
    }

    /**
     * Handles immediate replenishment when a 'LOW_PREKEYS' push notification is received or when
     * local OTPK consumption falls below the low-water mark.
     */
    fun onLowPrekeysAlertReceived(context: Context) {
        val appContext = context.applicationContext
        ensureDaemonStarted(appContext)
        daemonScope.launch {
            Log.i(TAG, "Reactive low-prekey trigger received; dispatching silent replenishment.")
            checkAndReplenish(appContext, force = true)
        }
    }

    private fun ensureDaemonStarted(appContext: Context) {
        synchronized(this) {
            if (watcherJob?.isActive != true) {
                watcherJob = daemonScope.launch {
                    while (isActive) {
                        delay(PERIODIC_CHECK_INTERVAL_MS)
                        try {
                            checkAndReplenish(appContext, force = true)
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            Log.w(TAG, "Periodic replenishment check encountered error: ${e.message}")
                        }
                    }
                }
            }
        }
        registerNetworkCallbackOnce(appContext)
        ensurePeriodicJobScheduled(appContext)
    }

    fun rescheduleBackgroundJobs(appContext: Context) {
        ensurePeriodicJobScheduled(appContext.applicationContext, forceReschedule = true)
    }

    private fun ensurePeriodicJobScheduled(appContext: Context, forceReschedule: Boolean = false) {
        try {
            if (!SessionManager.getInstance(appContext).isLoggedIn()) return
            val scheduler = appContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            if (!forceReschedule && scheduler.getPendingJob(PREKEY_JOB_ID) != null) return

            val accountId = SessionManager.getInstance(appContext).getAccountId()
            val backupCfg = BackupStoragePreferences.getScheduleConfig(appContext, accountId)
            val effectiveIntervalMs = if (!backupCfg.scheduleOption.equals("MANUAL", ignoreCase = true)) {
                minOf(
                    PERIODIC_CHECK_INTERVAL_MS,
                    maxOf(15L * 60L * 1000L, BackupStoragePreferences.scheduleIntervalMillis(backupCfg))
                )
            } else {
                PERIODIC_CHECK_INTERVAL_MS
            }

            val jobInfo = JobInfo.Builder(
                PREKEY_JOB_ID,
                ComponentName(appContext, PrekeyMaintenanceJobService::class.java)
            )
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(effectiveIntervalMs)
                .setPersisted(false)
                .build()
            scheduler.schedule(jobInfo)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to schedule periodic prekey maintenance job: ${e.message}")
        }
    }

    private fun registerNetworkCallbackOnce(appContext: Context) {
        if (!isNetworkCallbackRegistered.compareAndSet(false, true)) {
            return
        }
        val connectivityManager =
            appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (connectivityManager == null) {
            isNetworkCallbackRegistered.set(false)
            return
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        try {
            connectivityManager.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val nowNanos = System.nanoTime()
                    val previousNanos = lastNetworkCallbackNanos.get()
                    if (previousNanos != Long.MIN_VALUE && (nowNanos - previousNanos) < NETWORK_FLAP_DEBOUNCE_NANOS) {
                        return
                    }
                    lastNetworkCallbackNanos.set(nowNanos)
                    daemonScope.launch {
                        try {
                            checkAndReplenish(appContext, force = false)
                            app.platform.client.repository.ChatBackupRepository().silentZeroFrictionBackupSync(appContext)
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                        }
                    }
                }
            })
        } catch (e: Exception) {
            isNetworkCallbackRegistered.set(false)
            Log.w(TAG, "Unable to register prekey connectivity watcher: ${e.message}")
        }
    }

    private fun isWithinPassiveCooldown(): Boolean {
        val prevNanos = lastPassiveSyncNanos.get()
        return prevNanos != Long.MIN_VALUE && (System.nanoTime() - prevNanos) < PASSIVE_SYNC_COOLDOWN_NANOS
    }

    private fun isDeviceOnlineSafe(context: Context): Boolean {
        return try {
            app.platform.client.core.network.NetworkModule.isOnline(context)
        } catch (_: Exception) {
            false
        }
    }
}
