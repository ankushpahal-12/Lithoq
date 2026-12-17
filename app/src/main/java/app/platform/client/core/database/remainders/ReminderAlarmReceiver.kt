package app.platform.client.core.database.remainders

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.platform.client.repository.ReminderRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles OS AlarmManager wakeups, Boot/Time-Change rescheduling, and Reminder Notification actions
 * (`Snooze 10m`, `Snooze 1h`, `Mark done`).
 */
class ReminderAlarmReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_FIRE_REMINDER = "app.platform.client.ACTION_FIRE_MESSAGE_REMINDER"
        const val ACTION_SNOOZE_10M = "app.platform.client.ACTION_SNOOZE_REMINDER_10M"
        const val ACTION_SNOOZE_1H = "app.platform.client.ACTION_SNOOZE_REMINDER_1H"
        const val ACTION_MARK_DONE = "app.platform.client.ACTION_MARK_DONE_REMINDER"
        const val EXTRA_REMINDER_ID = "extra_reminder_id"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        val action = intent.action ?: return
        val reminderId = intent.getStringExtra(EXTRA_REMINDER_ID)?.trim().orEmpty()

        val pendingResult = runCatching { goAsync() }.getOrNull()
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            try {
                val repo = ReminderRepository.getInstance()
                when (action) {
                    ACTION_FIRE_REMINDER -> {
                        if (reminderId.isNotEmpty()) {
                            repo.handleAlarmFired(appContext, reminderId)
                        }
                    }

                    ACTION_SNOOZE_10M -> {
                        if (reminderId.isNotEmpty()) {
                            repo.snoozeReminder(appContext, reminderId, minutes = 10)
                        }
                    }

                    ACTION_SNOOZE_1H -> {
                        if (reminderId.isNotEmpty()) {
                            repo.snoozeReminder(appContext, reminderId, minutes = 60)
                        }
                    }

                    ACTION_MARK_DONE -> {
                        if (reminderId.isNotEmpty()) {
                            repo.markReminderDone(appContext, reminderId)
                        }
                    }

                    Intent.ACTION_BOOT_COMPLETED,
                    Intent.ACTION_MY_PACKAGE_REPLACED,
                    Intent.ACTION_TIME_CHANGED,
                    Intent.ACTION_TIMEZONE_CHANGED,
                    AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> {
                        repo.rescheduleAllActiveReminders(appContext)
                    }
                }
            } catch (_: Throwable) {
                // Fail safely without crashing background broadcast receiver
            } finally {
                runCatching { pendingResult?.finish() }
            }
        }
    }
}
