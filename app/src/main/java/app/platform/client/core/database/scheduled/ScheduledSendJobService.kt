package app.platform.client.core.database.scheduled

import android.app.job.JobParameters
import android.app.job.JobService
import app.platform.client.repository.ScheduledMessageRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Persisted background [JobService] executing due scheduled messages via
 * [ScheduledMessageRepository.processDueSchedules] (supports both live unlocked DB sends
 * and Option A pre-sealed E2EE sends when SQLCipher is biometric-locked).
 */
class ScheduledSendJobService : JobService() {

    private val jobRoot = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.IO + jobRoot)
    private var activeWork: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        val appContext = applicationContext
        activeWork?.cancel()
        activeWork = serviceScope.launch {
            try {
                ScheduledMessageRepository.getInstance().processDueSchedules(appContext)
            } catch (_: Throwable) {
                // Keep background scheduler resilient; next trigger/retry is managed by repository
            } finally {
                runCatching { jobFinished(params, false) }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        activeWork?.cancel()
        return true
    }

    override fun onDestroy() {
        jobRoot.cancel()
        super.onDestroy()
    }
}
