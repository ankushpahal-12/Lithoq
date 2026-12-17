package app.platform.client.core.database.scheduled

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context

/**
 * Schedules persisted `JobScheduler` wakeups for upcoming encrypted scheduled messages.
 * Uses Android [JobScheduler] directly (no `AlarmManager` or `SCHEDULE_EXACT_ALARM` permission)
 * and persists across reboots via `setPersisted(true)`.
 */
object ScheduledSendScheduler {

    const val SCHEDULED_SEND_JOB_ID: Int = 41009
    private const val OVERRIDE_DEADLINE_SLACK_MS: Long = 120_000L
    private const val IMMEDIATE_CATCHUP_DEADLINE_MS: Long = 30_000L
    private const val MAX_SCHEDULE_DELAY_MS: Long = 365L * 24L * 3_600_000L

    fun scheduleNextAt(
        context: Context,
        triggerAtMs: Long?,
        nowMs: Long = System.currentTimeMillis(),
        forceReschedule: Boolean = false
    ): Boolean {
        val appCtx = context.applicationContext
        val scheduler = appCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            ?: return false

        if (triggerAtMs == null || triggerAtMs <= 0L) {
            scheduler.cancel(SCHEDULED_SEND_JOB_ID)
            runCatching { ScheduledEnvelopeVault.setScheduledTriggerHintMs(appCtx, 0L) }
            return true
        }

        val previousHint = runCatching { ScheduledEnvelopeVault.getScheduledTriggerHintMs(appCtx) }
            .getOrDefault(0L)
        val existingJob = scheduler.getPendingJob(SCHEDULED_SEND_JOB_ID)
        if (!forceReschedule &&
            existingJob != null &&
            triggerAtMs > nowMs &&
            previousHint > 0L &&
            kotlin.math.abs(previousHint - triggerAtMs) < 1_000L
        ) {
            return true
        }

        val delayMs = (triggerAtMs - nowMs).coerceIn(0L, MAX_SCHEDULE_DELAY_MS)
        val deadlineMs = if (delayMs == 0L) {
            IMMEDIATE_CATCHUP_DEADLINE_MS
        } else {
            delayMs + OVERRIDE_DEADLINE_SLACK_MS
        }

        return try {
            val jobInfo = JobInfo.Builder(
                SCHEDULED_SEND_JOB_ID,
                ComponentName(appCtx, ScheduledSendJobService::class.java)
            )
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(delayMs)
                .setOverrideDeadline(deadlineMs)
                .setPersisted(true)
                .build()

            val result = scheduler.schedule(jobInfo) == JobScheduler.RESULT_SUCCESS
            if (result) {
                runCatching { ScheduledEnvelopeVault.setScheduledTriggerHintMs(appCtx, triggerAtMs) }
            }
            result
        } catch (_: Throwable) {
            false
        }
    }

    fun scheduleEarliestFromVaultOrDb(
        context: Context,
        earliestDbTriggerMs: Long? = null,
        nowMs: Long = System.currentTimeMillis(),
        forceReschedule: Boolean = false
    ): Boolean {
        val appCtx = context.applicationContext
        val vaultEarliest = runCatching { ScheduledEnvelopeVault.earliestPendingOccurrenceMs(appCtx) }
            .getOrNull()
        val target = listOfNotNull(
            earliestDbTriggerMs?.takeIf { it > 0L },
            vaultEarliest?.takeIf { it > 0L }
        ).minOrNull()
        return scheduleNextAt(
            context = appCtx,
            triggerAtMs = target,
            nowMs = nowMs,
            forceReschedule = forceReschedule
        )
    }

    /**
     * Schedules a network-gated catch-up retry while inside the 1-hour grace window so an
     * offline device transmits as soon as connectivity returns, and still wakes cleanly near
     * the end of the grace window to skip without bursting if connectivity stays down.
     */
    fun scheduleWaitForNetworkRetry(
        context: Context,
        remainingGraceMs: Long,
        minDelayMs: Long = 30_000L
    ): Boolean {
        val appCtx = context.applicationContext
        val scheduler = appCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            ?: return false
        val latency = minDelayMs.coerceIn(10_000L, ScheduledRuleCalculator.GRACE_WINDOW_MS)
        val deadline = remainingGraceMs.coerceIn(latency + 15_000L, ScheduledRuleCalculator.GRACE_WINDOW_MS + 15_000L)
        return try {
            val jobInfo = JobInfo.Builder(
                SCHEDULED_SEND_JOB_ID,
                ComponentName(appCtx, ScheduledSendJobService::class.java)
            )
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(latency)
                .setOverrideDeadline(deadline)
                .setPersisted(true)
                .build()
            val ok = scheduler.schedule(jobInfo) == JobScheduler.RESULT_SUCCESS
            if (ok) {
                runCatching {
                    ScheduledEnvelopeVault.setScheduledTriggerHintMs(
                        appCtx,
                        System.currentTimeMillis() + latency
                    )
                }
            }
            ok
        } catch (_: Throwable) {
            false
        }
    }

    fun cancelAll(context: Context) {
        val appCtx = context.applicationContext
        try {
            val scheduler = appCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            scheduler?.cancel(SCHEDULED_SEND_JOB_ID)
        } catch (_: Throwable) {
        }
        runCatching { ScheduledEnvelopeVault.setScheduledTriggerHintMs(appCtx, 0L) }
    }

    /**
     * Cancels pending scheduled jobs, physically wipes Option A off-DB ciphertexts/receipts,
     * and dismisses active scheduled notifications on logout, duress, or emergency wipe.
     */
    fun cancelAndWipeAll(context: Context) {
        val appCtx = context.applicationContext
        cancelAll(appCtx)
        runCatching { ScheduledEnvelopeVault.wipeAll(appCtx) }
        runCatching {
            app.platform.client.core.notifications.SovereignNotificationChannels
                .cancelAllScheduledNotifications(appCtx)
        }
    }
}
