package app.platform.client.core.crypto.prekey

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import app.platform.client.core.call.service.BlindCallTokenManager
import app.platform.client.core.crypto.vault.BackupStoragePreferences
import app.platform.client.core.crypto.vault.BackupStorageTarget
import app.platform.client.core.crypto.vault.HardwareSplitShareCustodyManager
import app.platform.client.core.diagnostics.GlobalFaultHandler
import app.platform.client.core.notifications.PushNotificationCoordinator
import app.platform.client.core.session.SessionManager
import app.platform.client.repository.ChatBackupRepository
import app.platform.client.repository.PrekeySyncOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * OS-scheduled background maintenance JobService running every 6 hours even if the UI process
 * is killed or cleared from recents, ensuring 7-day Signed Prekey rotation and 14-day cleanup.
 */
class PrekeyMaintenanceJobService : JobService() {

    private val jobScope = CoroutineScope(
        Dispatchers.IO + SupervisorJob() + GlobalFaultHandler.coroutineExceptionHandler
    )
    private var activeWorkJob: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        val jobParams = params ?: return false
        val appContext = applicationContext
        val sessionManager = SessionManager.getInstance(appContext)
        if (!sessionManager.isLoggedIn()) {
            jobFinished(jobParams, false)
            return false
        }

        activeWorkJob?.cancel()
        activeWorkJob = jobScope.launch {
            var reschedule = false
            try {
                val outcome = PrekeyReplenishmentManager.runScheduledMaintenance(appContext)
                PushNotificationCoordinator.syncMailboxWakeups(appContext)
                runCatching { BlindCallTokenManager.broadcastOwnCallWakeupTokenIfNeeded(appContext) }
                reschedule = outcome == PrekeySyncOutcome.DEFERRED_OFFLINE_OR_ERROR
            } finally {
                jobFinished(jobParams, reschedule)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        activeWorkJob?.cancel()
        activeWorkJob = null
        return true
    }

    override fun onDestroy() {
        super.onDestroy()
        jobScope.cancel()
    }
}

/**
 * Dedicated persisted JobScheduler service for zero-friction encrypted chat auto-backups.
 * Enforces unmetered Wi-Fi when `wifiOnly = true`, `setRequiresBatteryNotLow(true)`, reboot
 * persistence (`setPersisted(true)`), and true DAILY / WEEKLY / CUSTOM cadence.
 */
class ChatBackupAutoSyncJobService : JobService() {

    private val jobScope = CoroutineScope(
        Dispatchers.IO + SupervisorJob() + GlobalFaultHandler.coroutineExceptionHandler
    )
    private var activeBackupJob: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        val jobParams = params ?: return false
        val appContext = applicationContext
        val sessionManager = SessionManager.getInstance(appContext)
        if (!sessionManager.isLoggedIn()) {
            scheduleOrCancel(appContext)
            jobFinished(jobParams, false)
            return false
        }

        activeBackupJob?.cancel()
        activeBackupJob = jobScope.launch {
            try {
                runCatching { ChatBackupRepository().silentZeroFrictionBackupSync(appContext) }
            } finally {
                jobFinished(jobParams, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        activeBackupJob?.cancel()
        activeBackupJob = null
        return true
    }

    override fun onDestroy() {
        super.onDestroy()
        jobScope.cancel()
    }

    data class AutoBackupJobSpec(
        val shouldSchedule: Boolean,
        val requiredNetworkType: Int,
        val requiresBatteryNotLow: Boolean,
        val persisted: Boolean,
        val intervalMillis: Long
    )

    companion object {
        const val CHAT_BACKUP_JOB_ID = 41008
        private const val MIN_PERIODIC_INTERVAL_MS = 15L * 60L * 1000L

        fun buildJobSpec(
            config: BackupStoragePreferences.BackupScheduleConfig,
            isLoggedIn: Boolean,
            isCustodyArmed: Boolean,
            target: BackupStorageTarget
        ): AutoBackupJobSpec {
            val automaticTarget = target == BackupStorageTarget.GOOGLE_DRIVE_APPDATA ||
                target == BackupStorageTarget.BYO_WEBDAV
            val automaticSchedule = !config.scheduleOption.equals("MANUAL", ignoreCase = true)
            val shouldSchedule = isLoggedIn && isCustodyArmed && automaticTarget && automaticSchedule
            val requiredNetworkType = if (config.wifiOnly) {
                JobInfo.NETWORK_TYPE_UNMETERED
            } else {
                JobInfo.NETWORK_TYPE_ANY
            }
            val intervalMs = maxOf(
                MIN_PERIODIC_INTERVAL_MS,
                BackupStoragePreferences.scheduleAutoBackupIntervalMillis(config)
            )
            return AutoBackupJobSpec(
                shouldSchedule = shouldSchedule,
                requiredNetworkType = requiredNetworkType,
                requiresBatteryNotLow = true,
                persisted = true,
                intervalMillis = intervalMs
            )
        }

        @Suppress("DEPRECATION")
        fun scheduleOrCancel(context: Context, forceReschedule: Boolean = false) {
            try {
                val appContext = context.applicationContext
                val scheduler = appContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
                    ?: return
                val sessionManager = SessionManager.getInstance(appContext)
                val isLoggedIn = sessionManager.isLoggedIn()
                val accountId = sessionManager.getAccountId()?.takeIf { it.isNotBlank() }
                val isArmed = accountId != null &&
                    HardwareSplitShareCustodyManager.isCustodyArmedLocally(appContext, accountId)
                val target = BackupStoragePreferences.getSelectedTarget(appContext, accountId)
                val config = BackupStoragePreferences.getScheduleConfig(appContext, accountId)

                val spec = buildJobSpec(
                    config = config,
                    isLoggedIn = isLoggedIn,
                    isCustodyArmed = isArmed,
                    target = target
                )
                if (!spec.shouldSchedule) {
                    scheduler.cancel(CHAT_BACKUP_JOB_ID)
                    return
                }

                val existing = scheduler.getPendingJob(CHAT_BACKUP_JOB_ID)
                if (!forceReschedule && existing != null &&
                    existing.networkType == spec.requiredNetworkType &&
                    existing.intervalMillis == spec.intervalMillis &&
                    existing.isRequireBatteryNotLow == spec.requiresBatteryNotLow &&
                    existing.isPersisted == spec.persisted
                ) {
                    return
                }

                val jobInfo = JobInfo.Builder(
                    CHAT_BACKUP_JOB_ID,
                    ComponentName(appContext, ChatBackupAutoSyncJobService::class.java)
                )
                    .setRequiredNetworkType(spec.requiredNetworkType)
                    .setRequiresBatteryNotLow(spec.requiresBatteryNotLow)
                    .setPersisted(spec.persisted)
                    .setPeriodic(spec.intervalMillis)
                    .build()
                scheduler.schedule(jobInfo)
            } catch (_: Exception) {
            }
        }
    }
}
