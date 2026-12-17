package app.platform.client.core.database.scheduled

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.platform.client.repository.ScheduledMessageRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Re-evaluates due grace windows and re-arms persisted [ScheduledSendScheduler] jobs across
 * device reboot, package replacement, wall-clock adjustments, and timezone changes.
 */
class ScheduledBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val appCtx = context?.applicationContext ?: return
        val action = intent?.action ?: return
        when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> Unit
            else -> return
        }

        val pendingResult = runCatching { goAsync() }.getOrNull()
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            try {
                ScheduledMessageRepository.getInstance().onSystemClockOrBootEvent(appCtx)
            } catch (_: Throwable) {
            } finally {
                runCatching { pendingResult?.finish() }
            }
        }
    }
}
