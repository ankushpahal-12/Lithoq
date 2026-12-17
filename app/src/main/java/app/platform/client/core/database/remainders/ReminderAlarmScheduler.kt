package app.platform.client.core.database.remainders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import app.platform.client.core.notifications.SovereignNotificationChannels
import app.platform.client.core.security.storage.FailClosedEncryptedPrefs
import java.util.zip.CRC32

enum class AlarmSchedulePrecision {
    EXACT,
    INEXACT_FALLBACK,
    FAILED
}

/**
 * Schedules and cancels OS-level exact/inexact alarms for local SQLCipher message reminders.
 *
 * Security design:
 * - PendingIntents carry ONLY opaque `reminder_id` (zero plaintext text in Android system alarm dumps).
 * - Uses unique `lithoq-reminder://alarm/<id>` data URIs so Intent.filterEquals never collides.
 * - Tracks scheduled reminder IDs so Duress/Logout/SuicideWiper can cancel OS alarms even after DB shred.
 */
object ReminderAlarmScheduler {

    private const val PREFS_FILE = "lithoq_scheduled_reminder_ids"
    private const val KEY_TRACKED_IDS = "tracked_ids"
    private val trackingLock = Any()

    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val alarmManager = context.applicationContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return false
        return try {
            alarmManager.canScheduleExactAlarms()
        } catch (_: Throwable) {
            false
        }
    }

    fun requestCodeFor(reminderId: String): Int {
        val crc = CRC32()
        crc.update(reminderId.toByteArray(Charsets.UTF_8))
        return 0x10000000 or (crc.value.toInt() and 0x0FFFFFFF)
    }

    fun scheduleReminder(
        context: Context,
        reminderId: String,
        triggerAtMs: Long
    ): AlarmSchedulePrecision {
        val appCtx = context.applicationContext
        val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return AlarmSchedulePrecision.FAILED
        val pendingIntent = buildAlarmPendingIntent(
            appCtx = appCtx,
            reminderId = reminderId,
            createIfMissing = true
        ) ?: return AlarmSchedulePrecision.FAILED

        trackScheduledId(appCtx, reminderId)

        if (canScheduleExactAlarms(appCtx)) {
            try {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
                return AlarmSchedulePrecision.EXACT
            } catch (_: SecurityException) {
                // Fall through cleanly if OS revoked exact-alarm privilege concurrently
            } catch (_: Throwable) {
                return AlarmSchedulePrecision.FAILED
            }
        }

        return try {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
            AlarmSchedulePrecision.INEXACT_FALLBACK
        } catch (_: Throwable) {
            AlarmSchedulePrecision.FAILED
        }
    }

    fun cancelReminder(context: Context, reminderId: String) {
        val appCtx = context.applicationContext
        cancelReminderKeepNotification(appCtx, reminderId)
        runCatching {
            SovereignNotificationChannels.cancelReminderNotification(appCtx, reminderId)
        }
    }

    fun cancelReminderKeepNotification(context: Context, reminderId: String) {
        val appCtx = context.applicationContext
        try {
            val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            val pendingIntent = buildAlarmPendingIntent(
                appCtx = appCtx,
                reminderId = reminderId,
                createIfMissing = false
            )
            if (alarmManager != null && pendingIntent != null) {
                alarmManager.cancel(pendingIntent)
                pendingIntent.cancel()
            }
        } catch (_: Throwable) {}

        untrackScheduledId(appCtx, reminderId)
    }

    fun cancelAllAlarms(context: Context) {
        val appCtx = context.applicationContext
        val tracked = synchronized(trackingLock) { readTrackedIds(appCtx).toList() }
        for (id in tracked) {
            cancelReminder(appCtx, id)
        }
        runCatching {
            SovereignNotificationChannels.cancelAllReminderNotifications(appCtx)
        }
        synchronized(trackingLock) {
            runCatching {
                openTrackedPrefs(appCtx)?.edit()?.clear()?.apply()
            }
            runCatching {
                FailClosedEncryptedPrefs.open(appCtx, "lithoq_reminder_pending_done").edit().clear().apply()
            }
        }
    }

    private fun buildAlarmPendingIntent(
        appCtx: Context,
        reminderId: String,
        createIfMissing: Boolean
    ): PendingIntent? {
        val intent = Intent(appCtx, ReminderAlarmReceiver::class.java).apply {
            action = ReminderAlarmReceiver.ACTION_FIRE_REMINDER
            data = Uri.parse("lithoq-reminder://alarm/$reminderId")
            putExtra(ReminderAlarmReceiver.EXTRA_REMINDER_ID, reminderId)
        }
        val flags = if (createIfMissing) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        }
        return PendingIntent.getBroadcast(
            appCtx,
            requestCodeFor(reminderId),
            intent,
            flags
        )
    }

    private fun openTrackedPrefs(appCtx: Context): SharedPreferences? {
        return runCatching { FailClosedEncryptedPrefs.open(appCtx, PREFS_FILE) }.getOrNull()
    }

    private fun readTrackedIds(appCtx: Context): MutableSet<String> {
        val raw = runCatching { openTrackedPrefs(appCtx)?.getStringSet(KEY_TRACKED_IDS, emptySet()) }
            .getOrNull()
            ?: emptySet()
        return HashSet(raw)
    }

    private fun trackScheduledId(appCtx: Context, reminderId: String) {
        synchronized(trackingLock) {
            runCatching {
                val prefs = openTrackedPrefs(appCtx) ?: return
                val updated = readTrackedIds(appCtx)
                if (updated.add(reminderId)) {
                    prefs.edit().putStringSet(KEY_TRACKED_IDS, updated).apply()
                }
            }
        }
    }

    private fun untrackScheduledId(appCtx: Context, reminderId: String) {
        synchronized(trackingLock) {
            runCatching {
                val prefs = openTrackedPrefs(appCtx) ?: return
                val updated = readTrackedIds(appCtx)
                if (updated.remove(reminderId)) {
                    prefs.edit().putStringSet(KEY_TRACKED_IDS, updated).apply()
                }
            }
        }
    }
}
