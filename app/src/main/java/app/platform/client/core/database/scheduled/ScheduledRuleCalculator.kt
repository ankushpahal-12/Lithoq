package app.platform.client.core.database.scheduled

import app.platform.client.core.database.dao.ScheduledMessageRecord
import app.platform.client.core.database.remainders.ReminderRuleCalculator
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

enum class ScheduledRepeatType(val wireValue: String, val label: String) {
    ONCE("ONCE", "Once"),
    DAILY("DAILY", "Daily"),
    WEEKLY("WEEKLY", "Weekly"),
    MONTHLY("MONTHLY", "Monthly");

    companion object {
        fun fromWire(raw: String?): ScheduledRepeatType =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: ONCE
    }
}

enum class ScheduledEndRule(val wireValue: String, val label: String) {
    NEVER("NEVER", "Never"),
    DATE("DATE", "On date"),
    COUNT("COUNT", "After N sends");

    companion object {
        fun fromWire(raw: String?): ScheduledEndRule =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: NEVER
    }
}

enum class DueExecutionAction {
    NOT_DUE_YET,
    SEND_NOW,
    SKIP_MISSED_OVER_GRACE
}

data class ScheduledRuleSpec(
    val content: String,
    val repeatType: ScheduledRepeatType,
    val onceDate: LocalDate? = null,
    val explicitOnceEpochMs: Long? = null,
    val weekdaysMask: Int = 0,
    val dayOfMonth: Int = 1,
    val hour: Int = 9,
    val minute: Int = 0,
    val zoneId: ZoneId = ZoneId.systemDefault(),
    val endRule: ScheduledEndRule = ScheduledEndRule.NEVER,
    val endDateLocal: LocalDate? = null,
    val explicitEndDateMs: Long = 0L,
    val maxCount: Int = 0,
    val isGroup: Boolean = false
)

sealed class ScheduledValidationResult {
    data class Valid(
        val firstTriggerAtMs: Long,
        val normalizedEndDateMs: Long
    ) : ScheduledValidationResult()

    data class InvalidRule(val message: String) : ScheduledValidationResult()
}

/**
 * Pure Kotlin (`java.time`) recurrence, DST, end-rule, grace-window, and Option A window
 * calculator for recurring scheduled messages. Reuses [ReminderRuleCalculator] weekday/daily helpers.
 */
object ScheduledRuleCalculator {

    const val GRACE_WINDOW_MS: Long = 3_600_000L
    const val MAX_ACTIVE_RULES_PER_CHAT: Int = 10
    const val MAX_PRE_SEALED_WINDOW_ONCE: Int = 1
    const val MAX_PRE_SEALED_WINDOW_RECURRING: Int = 6
    const val MAX_CONTENT_LENGTH_CHARS: Int = 3400
    const val MAX_CONTENT_BYTES_DIRECT: Int = 3400
    const val MAX_CONTENT_BYTES_GROUP: Int = 1200
    const val MAX_COUNT_LIMIT: Int = 365

    fun computeProgressiveNetworkRetryDelayMs(elapsedGraceMs: Long): Long {
        return when {
            elapsedGraceMs < 2L * 60_000L -> 60_000L
            elapsedGraceMs < 10L * 60_000L -> 180_000L
            else -> 300_000L
        }
    }

    fun safeZoneId(rawZoneId: String?): ZoneId {
        val clean = rawZoneId?.trim().orEmpty()
        if (clean.isEmpty()) return ZoneId.systemDefault()
        return runCatching { ZoneId.of(clean) }.getOrElse { ZoneId.systemDefault() }
    }

    fun endDateMsForLocalDate(endDate: LocalDate, zoneId: ZoneId): Long {
        return ZonedDateTime.of(endDate, LocalTime.of(23, 59, 59, 999_000_000), zoneId)
            .toInstant()
            .toEpochMilli()
    }

    fun dedupeKey(scheduleId: String, occurrenceMs: Long): String {
        return "${scheduleId.trim()}:$occurrenceMs"
    }

    fun classifyDueExecution(
        scheduledAtMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): DueExecutionAction {
        if (scheduledAtMs <= 0L || nowMs < scheduledAtMs) {
            return DueExecutionAction.NOT_DUE_YET
        }
        val lagMs = nowMs - scheduledAtMs
        return if (lagMs <= GRACE_WINDOW_MS) {
            DueExecutionAction.SEND_NOW
        } else {
            DueExecutionAction.SKIP_MISSED_OVER_GRACE
        }
    }

    fun validateAndComputeInitialTrigger(
        spec: ScheduledRuleSpec,
        nowMs: Long = System.currentTimeMillis()
    ): ScheduledValidationResult {
        val trimmedContent = spec.content.trim()
        if (trimmedContent.isEmpty()) {
            return ScheduledValidationResult.InvalidRule("Enter a message to schedule.")
        }
        val maxBytes = if (spec.isGroup) MAX_CONTENT_BYTES_GROUP else MAX_CONTENT_BYTES_DIRECT
        val utf8Bytes = trimmedContent.toByteArray(Charsets.UTF_8).size
        if (utf8Bytes > maxBytes) {
            return ScheduledValidationResult.InvalidRule(
                if (spec.isGroup) {
                    "Group scheduled messages must fit within $MAX_CONTENT_BYTES_GROUP UTF-8 bytes to keep PQC authentication intact."
                } else {
                    "Scheduled message must be under $MAX_CONTENT_BYTES_DIRECT UTF-8 bytes."
                }
            )
        }
        return validateTimingAndComputeFirst(spec, nowMs)
    }

    private fun validateTimingAndComputeFirst(
        spec: ScheduledRuleSpec,
        nowMs: Long
    ): ScheduledValidationResult {
        if (spec.hour !in 0..23 || spec.minute !in 0..59) {
            return ScheduledValidationResult.InvalidRule("Enter a valid time.")
        }

        val zone = spec.zoneId
        val targetTime = LocalTime.of(spec.hour, spec.minute)
        val firstMs = when (spec.repeatType) {
            ScheduledRepeatType.ONCE -> {
                val explicit = spec.explicitOnceEpochMs
                val candidate = if (explicit != null) {
                    explicit
                } else {
                    val d = spec.onceDate
                        ?: return ScheduledValidationResult.InvalidRule("Choose a send date.")
                    ZonedDateTime.of(d, targetTime, zone).toInstant().toEpochMilli()
                }
                if (candidate <= nowMs) {
                    return ScheduledValidationResult.InvalidRule("Choose a send date and time in the future.")
                }
                candidate
            }

            ScheduledRepeatType.DAILY -> {
                ReminderRuleCalculator.findNextDailyMs(
                    afterMs = nowMs,
                    targetTime = targetTime,
                    zoneId = zone
                )
            }

            ScheduledRepeatType.WEEKLY -> {
                val days = ReminderRuleCalculator.fromWeekdaysMask(spec.weekdaysMask)
                if (days.isEmpty()) {
                    return ScheduledValidationResult.InvalidRule("Select at least one weekday.")
                }
                ReminderRuleCalculator.findNextMatchingWeekdayMs(
                    afterMs = nowMs,
                    allowedDays = days,
                    targetTime = targetTime,
                    zoneId = zone
                ) ?: return ScheduledValidationResult.InvalidRule("Unable to calculate next weekly send.")
            }

            ScheduledRepeatType.MONTHLY -> {
                if (spec.dayOfMonth !in 1..31) {
                    return ScheduledValidationResult.InvalidRule("Choose a day of month between 1 and 31.")
                }
                findNextMonthlyMs(
                    afterMs = nowMs,
                    dayOfMonth = spec.dayOfMonth,
                    targetTime = targetTime,
                    zoneId = zone
                )
            }
        }

        val normalizedEndMs = when (spec.endRule) {
            ScheduledEndRule.NEVER -> 0L
            ScheduledEndRule.DATE -> {
                if (spec.repeatType == ScheduledRepeatType.ONCE) {
                    0L
                } else {
                    val resolved = when {
                        spec.explicitEndDateMs > 0L -> spec.explicitEndDateMs
                        spec.endDateLocal != null -> endDateMsForLocalDate(spec.endDateLocal, zone)
                        else -> return ScheduledValidationResult.InvalidRule("Choose an end date.")
                    }
                    if (resolved < firstMs) {
                        return ScheduledValidationResult.InvalidRule(
                            "End date must be on or after the first scheduled send."
                        )
                    }
                    resolved
                }
            }
            ScheduledEndRule.COUNT -> {
                if (spec.repeatType == ScheduledRepeatType.ONCE) {
                    0L
                } else {
                    if (spec.maxCount !in 1..MAX_COUNT_LIMIT) {
                        return ScheduledValidationResult.InvalidRule(
                            "Max send count must be between 1 and $MAX_COUNT_LIMIT."
                        )
                    }
                    0L
                }
            }
        }

        return ScheduledValidationResult.Valid(
            firstTriggerAtMs = firstMs,
            normalizedEndDateMs = normalizedEndMs
        )
    }

    /**
     * Computes the next strictly future occurrence after [anchorMs], returning `null`
     * when a `ONCE` schedule finishes or when `endRule` (`DATE` or `COUNT`) has been reached.
     */
    fun computeNextOccurrenceAfter(
        repeatType: ScheduledRepeatType,
        weekdaysMask: Int,
        dayOfMonth: Int,
        hour: Int,
        minute: Int,
        zoneId: ZoneId,
        endRule: ScheduledEndRule,
        endDateMs: Long,
        maxCount: Int,
        newSentCountAfterOccurrence: Int,
        anchorMs: Long
    ): Long? {
        if (repeatType == ScheduledRepeatType.ONCE) return null
        if (endRule == ScheduledEndRule.COUNT && maxCount > 0 && newSentCountAfterOccurrence >= maxCount) {
            return null
        }

        val targetTime = LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
        val candidateMs: Long? = when (repeatType) {
            ScheduledRepeatType.ONCE -> null
            ScheduledRepeatType.DAILY -> ReminderRuleCalculator.findNextDailyMs(
                afterMs = anchorMs,
                targetTime = targetTime,
                zoneId = zoneId
            )
            ScheduledRepeatType.WEEKLY -> {
                val days = ReminderRuleCalculator.fromWeekdaysMask(weekdaysMask)
                if (days.isEmpty()) null else {
                    ReminderRuleCalculator.findNextMatchingWeekdayMs(
                        afterMs = anchorMs,
                        allowedDays = days,
                        targetTime = targetTime,
                        zoneId = zoneId
                    )
                }
            }
            ScheduledRepeatType.MONTHLY -> findNextMonthlyMs(
                afterMs = anchorMs,
                dayOfMonth = dayOfMonth.coerceIn(1, 31),
                targetTime = targetTime,
                zoneId = zoneId
            )
        }

        if (candidateMs == null) return null
        if (endRule == ScheduledEndRule.DATE && endDateMs > 0L && candidateMs > endDateMs) {
            return null
        }
        return candidateMs
    }

    fun computeNextOccurrenceAfterSend(
        record: ScheduledMessageRecord,
        sentOccurrenceMs: Long,
        newSentCount: Int,
        referenceNowMs: Long = System.currentTimeMillis()
    ): Long? {
        val zone = safeZoneId(record.zoneId)
        val repeatType = ScheduledRepeatType.fromWire(record.repeatType)
        val endRule = ScheduledEndRule.fromWire(record.endRule)
        val anchorMs = maxOf(sentOccurrenceMs, referenceNowMs)
        return computeNextOccurrenceAfter(
            repeatType = repeatType,
            weekdaysMask = record.weekdaysMask,
            dayOfMonth = record.dayOfMonth,
            hour = record.triggerHour,
            minute = record.triggerMinute,
            zoneId = zone,
            endRule = endRule,
            endDateMs = record.endDateMs,
            maxCount = record.maxCount,
            newSentCountAfterOccurrence = newSentCount,
            anchorMs = anchorMs
        )
    }

    /**
     * Skips [record.nextTriggerAtMs] without incrementing [ScheduledMessageRecord.sentCount].
     */
    fun computeNextOccurrenceAfterSkip(
        record: ScheduledMessageRecord,
        nowMs: Long = System.currentTimeMillis()
    ): Long? {
        val zone = safeZoneId(record.zoneId)
        val repeatType = ScheduledRepeatType.fromWire(record.repeatType)
        val endRule = ScheduledEndRule.fromWire(record.endRule)
        val anchorMs = maxOf(record.nextTriggerAtMs, nowMs)
        return computeNextOccurrenceAfter(
            repeatType = repeatType,
            weekdaysMask = record.weekdaysMask,
            dayOfMonth = record.dayOfMonth,
            hour = record.triggerHour,
            minute = record.triggerMinute,
            zoneId = zone,
            endRule = endRule,
            endDateMs = record.endDateMs,
            maxCount = record.maxCount,
            newSentCountAfterOccurrence = record.sentCount,
            anchorMs = anchorMs
        )
    }

    /**
     * Returns up to [maxCountPreview] upcoming occurrence epoch timestamps for UI previews or
     * Option A pre-sealing windows.
     */
    fun computeUpcomingOccurrences(
        record: ScheduledMessageRecord,
        maxOccurrences: Int,
        nowMs: Long = System.currentTimeMillis()
    ): List<Long> {
        if (maxOccurrences <= 0) return emptyList()
        if (record.status != ScheduledMessageRecord.STATUS_ACTIVE) return emptyList()

        val zone = safeZoneId(record.zoneId)
        val repeatType = ScheduledRepeatType.fromWire(record.repeatType)
        val endRule = ScheduledEndRule.fromWire(record.endRule)
        val limit = if (repeatType == ScheduledRepeatType.ONCE) 1 else maxOccurrences

        val results = mutableListOf<Long>()
        var simulatedSent = record.sentCount
        var cursorMs = record.nextTriggerAtMs

        if (cursorMs <= 0L) {
            return emptyList()
        }
        // If current nextTriggerAtMs is already older than the 1h grace window, advance cleanly to future
        if (classifyDueExecution(cursorMs, nowMs) == DueExecutionAction.SKIP_MISSED_OVER_GRACE) {
            cursorMs = computeNextOccurrenceAfter(
                repeatType = repeatType,
                weekdaysMask = record.weekdaysMask,
                dayOfMonth = record.dayOfMonth,
                hour = record.triggerHour,
                minute = record.triggerMinute,
                zoneId = zone,
                endRule = endRule,
                endDateMs = record.endDateMs,
                maxCount = record.maxCount,
                newSentCountAfterOccurrence = simulatedSent,
                anchorMs = nowMs
            ) ?: return emptyList()
        }

        if (endRule == ScheduledEndRule.DATE && record.endDateMs > 0L && cursorMs > record.endDateMs) {
            return emptyList()
        }
        if (endRule == ScheduledEndRule.COUNT && record.maxCount > 0 && simulatedSent >= record.maxCount) {
            return emptyList()
        }

        results.add(cursorMs)
        simulatedSent += 1

        while (results.size < limit) {
            val nextMs = computeNextOccurrenceAfter(
                repeatType = repeatType,
                weekdaysMask = record.weekdaysMask,
                dayOfMonth = record.dayOfMonth,
                hour = record.triggerHour,
                minute = record.triggerMinute,
                zoneId = zone,
                endRule = endRule,
                endDateMs = record.endDateMs,
                maxCount = record.maxCount,
                newSentCountAfterOccurrence = simulatedSent,
                anchorMs = cursorMs
            ) ?: break
            results.add(nextMs)
            cursorMs = nextMs
            simulatedSent += 1
        }
        return results
    }

    fun computeNextOccurrencesPreview(
        spec: ScheduledRuleSpec,
        count: Int = 3,
        nowMs: Long = System.currentTimeMillis()
    ): List<Long> {
        val valid = validateTimingAndComputeFirst(spec, nowMs)
        if (valid !is ScheduledValidationResult.Valid) return emptyList()
        val synthetic = ScheduledMessageRecord(
            scheduleId = "preview",
            conversationId = "preview",
            peerAccountId = "preview",
            content = spec.content,
            repeatType = spec.repeatType.wireValue,
            weekdaysMask = spec.weekdaysMask,
            dayOfMonth = spec.dayOfMonth,
            triggerHour = spec.hour,
            triggerMinute = spec.minute,
            zoneId = spec.zoneId.id,
            endRule = spec.endRule.wireValue,
            endDateMs = valid.normalizedEndDateMs,
            maxCount = spec.maxCount,
            sentCount = 0,
            nextTriggerAtMs = valid.firstTriggerAtMs,
            status = ScheduledMessageRecord.STATUS_ACTIVE
        )
        return computeUpcomingOccurrences(synthetic, maxOccurrences = count, nowMs = nowMs)
    }

    fun findNextMonthlyMs(
        afterMs: Long,
        dayOfMonth: Int,
        targetTime: LocalTime,
        zoneId: ZoneId
    ): Long {
        val clampedDom = dayOfMonth.coerceIn(1, 31)
        val afterZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(afterMs), zoneId)
        var ym = YearMonth.from(afterZdt)
        while (true) {
            val actualDay = minOf(clampedDom, ym.lengthOfMonth())
            val candidateZdt = ZonedDateTime.of(ym.atDay(actualDay), targetTime, zoneId)
            val candidateMs = candidateZdt.toInstant().toEpochMilli()
            if (candidateMs > afterMs) {
                return candidateMs
            }
            ym = ym.plusMonths(1)
        }
    }

    fun formatNextSendLabel(
        epochMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        nowMs: Long = System.currentTimeMillis()
    ): String {
        if (epochMs <= 0L) return "Ended"
        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
        val targetZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMs), zoneId)
        val today = nowZdt.toLocalDate()
        val timeText = ReminderRuleCalculator.format12h(targetZdt.hour, targetZdt.minute)
        val dateText = when (targetZdt.toLocalDate()) {
            today -> "Today"
            today.plusDays(1) -> "Tomorrow"
            else -> targetZdt.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault()))
        }
        return "$dateText \u00B7 $timeText"
    }

    fun formatRepeatBadge(
        record: ScheduledMessageRecord,
        deviceZoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val timeText = ReminderRuleCalculator.format12h(record.triggerHour, record.triggerMinute)
        val ruleZone = safeZoneId(record.zoneId)
        val zoneTag = if (ruleZone != deviceZoneId) {
            " (${ruleZone.getDisplayName(TextStyle.SHORT, Locale.getDefault())})"
        } else {
            ""
        }
        return when (ScheduledRepeatType.fromWire(record.repeatType)) {
            ScheduledRepeatType.ONCE -> "Once$zoneTag"
            ScheduledRepeatType.DAILY -> "Daily \u00B7 $timeText$zoneTag"
            ScheduledRepeatType.WEEKLY -> {
                val days = ReminderRuleCalculator.formatWeekdaysShort(record.weekdaysMask)
                "Weekly ($days) \u00B7 $timeText$zoneTag"
            }
            ScheduledRepeatType.MONTHLY -> "Monthly (${ordinalDay(record.dayOfMonth)}) \u00B7 $timeText$zoneTag"
        }
    }

    private fun ordinalDay(day: Int): String {
        val d = day.coerceIn(1, 31)
        val suffix = if (d in 11..13) {
            "th"
        } else {
            when (d % 10) {
                1 -> "st"
                2 -> "nd"
                3 -> "rd"
                else -> "th"
            }
        }
        return "$d$suffix"
    }
}
