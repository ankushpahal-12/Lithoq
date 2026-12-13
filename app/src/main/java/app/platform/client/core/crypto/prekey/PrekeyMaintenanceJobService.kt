package app.platform.client.core.crypto.prekey

import android.app.job.JobParameters
import android.app.job.JobService
import app.platform.client.core.call.service.BlindCallTokenManager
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
                runCatching { ChatBackupRepository().silentZeroFrictionBackupSync(appContext) }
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
