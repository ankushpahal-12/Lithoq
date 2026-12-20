package app.platform.client.core.database.remainders

import app.platform.client.core.database.dao.MessageReminderRecord
import app.platform.client.core.database.polls.PollWireCodec
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class ReminderRepeatType(val wireValue: String, val label: String) {
    ONCE("ONCE", "Once"),
    HOURLY("HOURLY", "Every X hrs"),
    DAILY("DAILY", "Daily"),
    WEEKLY("WEEKLY", "Weekly");

    companion object {
        fun fromWire(raw: String?): ReminderRepeatType =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: ONCE
    }
}

data class ReminderScheduleSpec(
    val repeatType: ReminderRepeatType,
    val onceDayOffset: Int = 0,
    val explicitEpochMs: Long? = null,
    val hour: Int = 9,
    val minute: Int = 0,
    val intervalHours: Int = 1,
    val weekdaysMask: Int = 0,
    val expiresAtMs: Long = 0L
)

sealed class ReminderValidationResult {
    data class Valid(val nextTriggerAtMs: Long) : ReminderValidationResult()
    data class BlockedByExpiry(val message: String) : ReminderValidationResult()
    data class InvalidRule(val message: String) : ReminderValidationResult()
}

data class ReminderSuggestion(
    val chipLabel: String,
    val triggerAtMs: Long,
    val dayOffset: Int,
    val hour: Int,
    val minute: Int
)

/**
 * Pure Kotlin (`java.time`) local reminder scheduler & smart suggestion engine.
 * Runs 100% on-device with zero NLP libraries so E2EE message text never leaves the phone.
 */
object ReminderRuleCalculator {

    private const val ONE_MINUTE_MS = 60_000L
    private const val ONE_HOUR_MS = 3_600_000L
    private const val DATE_LABEL_THRESHOLD_DAYS = 1L

    private val ACTION_INTENT_REGEX = Regex(
        """\b(call|meet|meeting|send|submit|pay|remind|deadline|reply|ping|check|upload|join|deliver|sign|bhejna|bhej|bhejo|karna|karo|milna|baat|dena|yaad|bhulna)\b""",
        RegexOption.IGNORE_CASE
    )
    private val RELATIVE_HOURS_REGEX = Regex(
        """\bin\s+(\d{1,2})\s*(?:hours?|hrs?)\b|\b(\d{1,2})\s*(?:ghante|ghanta)\s*(?:mein|me|baad)?\b""",
        RegexOption.IGNORE_CASE
    )
    private val RELATIVE_MINS_REGEX = Regex(
        """\bin\s+(\d{1,3})\s*(?:minutes?|mins?)\b|\b(\d{1,3})\s*(?:min|minute|minutes)\s*(?:mein|me|baad)\b""",
        RegexOption.IGNORE_CASE
    )
    private val COLON_TIME_REGEX = Regex(
        """\b(\d{1,2}):(\d{2})\s*(am|pm|a\.m\.|p\.m\.)?\b""",
        RegexOption.IGNORE_CASE
    )
    private val MERIDIEM_HOUR_REGEX = Regex(
        """\b(\d{1,2})\s*(am|pm|a\.m\.|p\.m\.)\b""",
        RegexOption.IGNORE_CASE
    )
    private val BAJE_TIME_REGEX = Regex(
        """\b(\d{1,2})(?::(\d{2}))?\s*baje\b""",
        RegexOption.IGNORE_CASE
    )
    private val AT_HOUR_REGEX = Regex(
        """\bat\s+(\d{1,2})\b""",
        RegexOption.IGNORE_CASE
    )
    private val WEEKDAY_REGEX = Regex(
        """\b(monday|mon|tuesday|tues?|wednesday|wed|thursday|thurs?|friday|fri|saturday|sat|sunday|sun)\b""",
        RegexOption.IGNORE_CASE
    )

    fun dayBit(dayOfWeek: DayOfWeek): Int = 1 shl (dayOfWeek.value - 1)

    fun toWeekdaysMask(days: Set<DayOfWeek>): Int {
        var mask = 0
        for (d in days) {
            mask = mask or dayBit(d)
        }
        return mask
    }

    fun fromWeekdaysMask(mask: Int): Set<DayOfWeek> {
        val result = linkedSetOf<DayOfWeek>()
        for (d in DayOfWeek.entries) {
            if ((mask and dayBit(d)) != 0) {
                result.add(d)
            }
        }
        return result
    }

    fun formatWeekdaysShort(mask: Int): String {
        val selected = fromWeekdaysMask(mask)
        if (selected.isEmpty()) return "None"
        if (selected.size == DayOfWeek.entries.size) return "Every day"
        return selected.joinToString(", ") { day ->
            when (day) {
                DayOfWeek.MONDAY -> "Mon"
                DayOfWeek.TUESDAY -> "Tue"
                DayOfWeek.WEDNESDAY -> "Wed"
                DayOfWeek.THURSDAY -> "Thu"
                DayOfWeek.FRIDAY -> "Fri"
                DayOfWeek.SATURDAY -> "Sat"
                DayOfWeek.SUNDAY -> "Sun"
            }
        }
    }

    fun computeInitialTriggerMs(
        spec: ReminderScheduleSpec,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): ReminderValidationResult {
        if (spec.expiresAtMs in 1L..nowMs) {
            return ReminderValidationResult.BlockedByExpiry("This disappearing message has already expired.")
        }
        if (spec.hour !in 0..23 || spec.minute !in 0..59) {
            return ReminderValidationResult.InvalidRule("Enter a valid time.")
        }

        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
        val candidateMs = when (spec.repeatType) {
            ReminderRepeatType.ONCE -> {
                val explicit = spec.explicitEpochMs
                if (explicit != null) {
                    if (explicit <= nowMs) {
                        return ReminderValidationResult.InvalidRule("Choose a reminder time in the future.")
                    }
                    explicit
                } else {
                    if (spec.onceDayOffset < 0 || spec.onceDayOffset > 3650) {
                        return ReminderValidationResult.InvalidRule("Day offset must be between 0 and 3650.")
                    }
                    val targetDate = nowZdt.toLocalDate().plusDays(spec.onceDayOffset.toLong())
                    val targetZdt = ZonedDateTime.of(targetDate, LocalTime.of(spec.hour, spec.minute), zoneId)
                    val millis = targetZdt.toInstant().toEpochMilli()
                    if (millis <= nowMs) {
                        return ReminderValidationResult.InvalidRule("Selected time has already passed.")
                    }
                    millis
                }
            }

            ReminderRepeatType.HOURLY -> {
                if (spec.intervalHours !in 1..72) {
                    return ReminderValidationResult.InvalidRule("Hourly interval must be between 1 and 72 hours.")
                }
                nowMs + spec.intervalHours * ONE_HOUR_MS
            }

            ReminderRepeatType.DAILY -> {
                findNextDailyMs(
                    afterMs = nowMs,
                    targetTime = LocalTime.of(spec.hour, spec.minute),
                    zoneId = zoneId
                )
            }

            ReminderRepeatType.WEEKLY -> {
                val days = fromWeekdaysMask(spec.weekdaysMask)
                if (days.isEmpty()) {
                    return ReminderValidationResult.InvalidRule("Select at least one weekday.")
                }
                val targetTime = LocalTime.of(spec.hour, spec.minute)
                findNextMatchingWeekdayMs(
                    afterMs = nowMs,
                    allowedDays = days,
                    targetTime = targetTime,
                    zoneId = zoneId
                ) ?: return ReminderValidationResult.InvalidRule("Unable to compute next weekly occurrence.")
            }
        }

        if (spec.expiresAtMs > 0L && candidateMs >= spec.expiresAtMs) {
            return ReminderValidationResult.BlockedByExpiry(
                "Message disappears before this reminder time — choose an earlier time."
            )
        }
        return ReminderValidationResult.Valid(candidateMs)
    }

    /**
     * Computes the next future trigger timestamp when a reminder fires (or after reboot if overdue).
     * Returns null when a ONCE reminder finishes or when the next occurrence exceeds a disappearing `expiresAtMs`.
     */
    fun computeNextOccurrenceAfterFire(
        record: MessageReminderRecord,
        referenceNowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Long? {
        if (!record.isEnabled) return null
        if (record.expiresAtMs in 1L..referenceNowMs) return null

        val repeatType = ReminderRepeatType.fromWire(record.repeatType)
        val anchorMs = maxOf(record.nextTriggerAtMs, referenceNowMs)

        val nextMs: Long? = when (repeatType) {
            ReminderRepeatType.ONCE -> null

            ReminderRepeatType.HOURLY -> {
                val hours = record.intervalHours.coerceIn(1, 72)
                val stepMs = hours * ONE_HOUR_MS
                var candidate = record.nextTriggerAtMs + stepMs
                if (candidate <= referenceNowMs) {
                    val skippedIntervals = ((referenceNowMs - record.nextTriggerAtMs) / stepMs) + 1L
                    candidate = record.nextTriggerAtMs + (skippedIntervals * stepMs)
                }
                candidate
            }

            ReminderRepeatType.DAILY -> {
                val time = LocalTime.of(record.triggerHour.coerceIn(0, 23), record.triggerMinute.coerceIn(0, 59))
                findNextDailyMs(
                    afterMs = anchorMs,
                    targetTime = time,
                    zoneId = zoneId
                )
            }

            ReminderRepeatType.WEEKLY -> {
                val days = fromWeekdaysMask(record.weekdaysMask)
                if (days.isEmpty()) {
                    null
                } else {
                    val time = LocalTime.of(record.triggerHour.coerceIn(0, 23), record.triggerMinute.coerceIn(0, 59))
                    findNextMatchingWeekdayMs(
                        afterMs = anchorMs,
                        allowedDays = days,
                        targetTime = time,
                        zoneId = zoneId
                    )
                }
            }
        }

        if (nextMs == null) return null
        if (record.expiresAtMs > 0L && nextMs >= record.expiresAtMs) return null
        return nextMs
    }

    fun formatScheduleSummary(
        record: MessageReminderRecord,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val repeatType = ReminderRepeatType.fromWire(record.repeatType)
        val timeText = format12h(record.triggerHour, record.triggerMinute)
        return when (repeatType) {
            ReminderRepeatType.ONCE -> {
                val today = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId).toLocalDate()
                val targetZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(record.nextTriggerAtMs), zoneId)
                val dayLabel = when (targetZdt.toLocalDate()) {
                    today -> "Today"
                    today.plusDays(DATE_LABEL_THRESHOLD_DAYS) -> "Tomorrow"
                    else -> targetZdt.format(DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()))
                }
                val exactTime = format12h(targetZdt.hour, targetZdt.minute)
                "$dayLabel \u00B7 $exactTime"
            }

            ReminderRepeatType.HOURLY -> {
                val h = record.intervalHours.coerceIn(1, 72)
                if (h == 1) "Every 1 hr" else "Every $h hrs"
            }

            ReminderRepeatType.DAILY -> "Daily \u00B7 $timeText"

            ReminderRepeatType.WEEKLY -> {
                val daysLabel = formatWeekdaysShort(record.weekdaysMask)
                "Weekly ($daysLabel) \u00B7 $timeText"
            }
        }
    }

    fun format12h(hour24: Int, minute: Int): String {
        val safeHour = hour24.coerceIn(0, 23)
        val safeMin = minute.coerceIn(0, 59)
        val amPm = if (safeHour >= 12) "PM" else "AM"
        val displayHour = when {
            safeHour == 0 -> 12
            safeHour > 12 -> safeHour - 12
            else -> safeHour
        }
        return String.format(Locale.US, "%d:%02d %s", displayHour, safeMin, amPm)
    }

    /**
     * Lightweight rule-based on-device reminder chip extractor supporting English + Hinglish.
     * Requires BOTH an action intent word AND an explicit day or time cue.
     */
    fun suggestReminder(
        messageText: String,
        nowMs: Long = System.currentTimeMillis(),
        expiresAtMs: Long = 0L,
        isConfidential: Boolean = false,
        isViewOnce: Boolean = false,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): ReminderSuggestion? {
        if (isConfidential || isViewOnce) return null
        val trimmed = messageText.trim()
        if (trimmed.isEmpty() || trimmed.length > 500) return null
        if (trimmed.startsWith("[MEDIA:", ignoreCase = true) ||
            trimmed.startsWith("[VIEW_ONCE", ignoreCase = true) ||
            PollWireCodec.isPollMessage(trimmed) ||
            PollWireCodec.isPollControlPacket(trimmed)
        ) {
            return null
        }

        // Step 1: Cheap prefilter — stop immediately if no actionable keyword is present
        if (!ACTION_INTENT_REGEX.containsMatchIn(trimmed)) {
            return null
        }

        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
        val lower = trimmed.lowercase(Locale.ROOT)

        // Step 2: Check explicit relative durations ("in 2 hours", "in 30 mins", "2 ghante mein")
        RELATIVE_HOURS_REGEX.find(trimmed)?.let { match ->
            val rawNum = (match.groupValues[1].ifBlank { match.groupValues[2] }).toIntOrNull()
            if (rawNum != null && rawNum in 1..48) {
                val triggerMs = nowMs + rawNum * ONE_HOUR_MS
                if (expiresAtMs > 0L && triggerMs >= expiresAtMs) return null
                val targetZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(triggerMs), zoneId)
                val unit = if (rawNum == 1) "hour" else "hours"
                val diffDays = (targetZdt.toLocalDate().toEpochDay() - nowZdt.toLocalDate().toEpochDay()).toInt()
                return ReminderSuggestion(
                    chipLabel = "Remind me in $rawNum $unit?",
                    triggerAtMs = triggerMs,
                    dayOffset = diffDays.coerceAtLeast(0),
                    hour = targetZdt.hour,
                    minute = targetZdt.minute
                )
            }
        }

        RELATIVE_MINS_REGEX.find(trimmed)?.let { match ->
            val rawNum = (match.groupValues[1].ifBlank { match.groupValues[2] }).toIntOrNull()
            if (rawNum != null && rawNum in 1..240) {
                val triggerMs = nowMs + rawNum * ONE_MINUTE_MS
                if (expiresAtMs > 0L && triggerMs >= expiresAtMs) return null
                val targetZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(triggerMs), zoneId)
                val diffDays = (targetZdt.toLocalDate().toEpochDay() - nowZdt.toLocalDate().toEpochDay()).toInt()
                return ReminderSuggestion(
                    chipLabel = "Remind me in $rawNum min?",
                    triggerAtMs = triggerMs,
                    dayOffset = diffDays.coerceAtLeast(0),
                    hour = targetZdt.hour,
                    minute = targetZdt.minute
                )
            }
        }

        // Step 3: Parse Day reference
        var explicitDayOffset: Int? = null
        var targetWeekday: DayOfWeek? = null
        var dayDisplayPrefix: String? = null

        when {
            containsWholeToken(lower, "parso") || lower.contains("day after tomorrow") -> {
                explicitDayOffset = 2
                dayDisplayPrefix = nowZdt.toLocalDate().plusDays(2)
                    .format(DateTimeFormatter.ofPattern("EEE", Locale.getDefault()))
            }
            containsWholeToken(lower, "tomorrow") || containsWholeToken(lower, "kal") -> {
                explicitDayOffset = 1
                dayDisplayPrefix = if (containsWholeToken(lower, "kal")) "Kal" else "Tomorrow"
            }
            containsWholeToken(lower, "tonight") || lower.contains("aaj raat") -> {
                explicitDayOffset = 0
                dayDisplayPrefix = "Tonight"
            }
            containsWholeToken(lower, "today") || containsWholeToken(lower, "aaj") -> {
                explicitDayOffset = 0
                dayDisplayPrefix = "Today"
            }
            else -> {
                WEEKDAY_REGEX.find(lower)?.let { wdMatch ->
                    val parsedDow = parseWeekdayToken(wdMatch.groupValues[1])
                    if (parsedDow != null) {
                        targetWeekday = parsedDow
                        dayDisplayPrefix = formatWeekdaysShort(dayBit(parsedDow))
                    }
                }
            }
        }

        // Step 4: Parse Time reference
        val hasEveningHint = containsWholeToken(lower, "shaam") ||
            containsWholeToken(lower, "shyam") ||
            containsWholeToken(lower, "raat") ||
            containsWholeToken(lower, "tonight") ||
            containsWholeToken(lower, "evening") ||
            containsWholeToken(lower, "night")
        val hasMorningHint = containsWholeToken(lower, "subah") ||
            containsWholeToken(lower, "morning")

        var parsedHour24: Int? = null
        var parsedMinute = 0
        var hasAmbiguous12h = false

        val colonMatch = COLON_TIME_REGEX.find(trimmed)
        val meridiemMatch = MERIDIEM_HOUR_REGEX.find(trimmed)
        val bajeMatch = BAJE_TIME_REGEX.find(trimmed)
        val atMatch = AT_HOUR_REGEX.find(trimmed)

        when {
            colonMatch != null -> {
                val h = colonMatch.groupValues[1].toIntOrNull()
                val m = colonMatch.groupValues[2].toIntOrNull()
                val mer = colonMatch.groupValues[3].lowercase(Locale.ROOT).replace(".", "")
                if (h != null && m != null && m in 0..59) {
                    if (mer == "am" || mer == "pm") {
                        if (h in 1..12) {
                            parsedHour24 = applyMeridiem(h, mer == "pm")
                            parsedMinute = m
                        }
                    } else if (h in 0..23) {
                        if (h in 1..12 && (hasEveningHint || hasMorningHint || !mer.isNotEmpty())) {
                            parsedHour24 = h
                            parsedMinute = m
                            hasAmbiguous12h = true
                        } else {
                            parsedHour24 = h
                            parsedMinute = m
                        }
                    }
                }
            }

            meridiemMatch != null -> {
                val h = meridiemMatch.groupValues[1].toIntOrNull()
                val mer = meridiemMatch.groupValues[2].lowercase(Locale.ROOT).replace(".", "")
                if (h != null && h in 1..12) {
                    parsedHour24 = applyMeridiem(h, mer == "pm")
                    parsedMinute = 0
                }
            }

            bajeMatch != null -> {
                val h = bajeMatch.groupValues[1].toIntOrNull()
                val m = bajeMatch.groupValues[2].toIntOrNull() ?: 0
                if (h != null && h in 1..12 && m in 0..59) {
                    parsedHour24 = h
                    parsedMinute = m
                    hasAmbiguous12h = true
                }
            }

            atMatch != null -> {
                val h = atMatch.groupValues[1].toIntOrNull()
                if (h != null && h in 1..12) {
                    parsedHour24 = h
                    parsedMinute = 0
                    hasAmbiguous12h = true
                }
            }
        }

        val hasDay = explicitDayOffset != null || targetWeekday != null
        val hasTime = parsedHour24 != null

        // Require both action intent (checked above) AND a day or explicit time
        if (!hasDay && !hasTime) {
            return null
        }

        // Apply smart defaults
        var resolvedHour = parsedHour24
        val resolvedMinute = parsedMinute

        if (resolvedHour == null) {
            resolvedHour = when {
                containsWholeToken(lower, "tonight") || containsWholeToken(lower, "raat") -> 20
                hasEveningHint -> 18
                else -> 9 // e.g., "by Friday" / "kal bhejna" -> 9:00 AM
            }
            hasAmbiguous12h = false
        } else if (hasAmbiguous12h) {
            resolvedHour = when {
                hasEveningHint -> applyMeridiem(resolvedHour, isPm = true)
                hasMorningHint -> applyMeridiem(resolvedHour, isPm = false)
                else -> resolveAmbiguous12Hour(
                    rawHour1to12 = resolvedHour,
                    minute = resolvedMinute,
                    explicitDayOffset = explicitDayOffset,
                    targetWeekday = targetWeekday,
                    nowZdt = nowZdt,
                    zoneId = zoneId
                )
            }
        }

        val targetZdt = when {
            targetWeekday != null -> {
                var candidateDate = nowZdt.toLocalDate()
                for (d in 0L..14L) {
                    val tryDate = nowZdt.toLocalDate().plusDays(d)
                    if (tryDate.dayOfWeek == targetWeekday) {
                        val candidateZdt = ZonedDateTime.of(tryDate, LocalTime.of(resolvedHour, resolvedMinute), zoneId)
                        if (candidateZdt.toInstant().toEpochMilli() > nowMs) {
                            candidateDate = tryDate
                            break
                        }
                    }
                }
                ZonedDateTime.of(candidateDate, LocalTime.of(resolvedHour, resolvedMinute), zoneId)
            }

            explicitDayOffset != null -> {
                val baseDate = nowZdt.toLocalDate().plusDays(explicitDayOffset.toLong())
                var candidate = ZonedDateTime.of(baseDate, LocalTime.of(resolvedHour, resolvedMinute), zoneId)
                if (explicitDayOffset == 0 && candidate.toInstant().toEpochMilli() <= nowMs) {
                    candidate = candidate.plusDays(1)
                }
                candidate
            }

            else -> {
                var candidate = ZonedDateTime.of(nowZdt.toLocalDate(), LocalTime.of(resolvedHour, resolvedMinute), zoneId)
                if (candidate.toInstant().toEpochMilli() <= nowMs) {
                    candidate = candidate.plusDays(1)
                }
                candidate
            }
        }

        val triggerMs = targetZdt.toInstant().toEpochMilli()
        if (triggerMs <= nowMs) return null
        if (expiresAtMs > 0L && triggerMs >= expiresAtMs) return null

        val diffDays = (targetZdt.toLocalDate().toEpochDay() - nowZdt.toLocalDate().toEpochDay()).toInt().coerceAtLeast(0)
        val prettyTime = format12h(targetZdt.hour, targetZdt.minute)
        val chipLabel = when {
            targetWeekday != null && dayDisplayPrefix != null ->
                "Remind me $dayDisplayPrefix $prettyTime?"
            diffDays == 0 ->
                if (dayDisplayPrefix == "Tonight") "Remind me tonight $prettyTime?" else "Remind me at $prettyTime?"
            diffDays == 1 ->
                if (containsWholeToken(lower, "kal")) "Remind me kal $prettyTime?" else "Remind me tomorrow $prettyTime?"
            dayDisplayPrefix != null ->
                "Remind me $dayDisplayPrefix $prettyTime?"
            else -> "Remind me in $diffDays days $prettyTime?"
        }

        return ReminderSuggestion(
            chipLabel = chipLabel,
            triggerAtMs = triggerMs,
            dayOffset = diffDays,
            hour = targetZdt.hour,
            minute = targetZdt.minute
        )
    }

    private fun resolveAmbiguous12Hour(
        rawHour1to12: Int,
        minute: Int,
        explicitDayOffset: Int?,
        targetWeekday: DayOfWeek?,
        nowZdt: ZonedDateTime,
        zoneId: ZoneId
    ): Int {
        // When today or no specific day was stated (e.g. "call me at 5" / "today at 5:30"), choose next upcoming AM/PM.
        if ((explicitDayOffset == null || explicitDayOffset == 0) && targetWeekday == null) {
            val nowMs = nowZdt.toInstant().toEpochMilli()
            val todayAm = ZonedDateTime.of(nowZdt.toLocalDate(), LocalTime.of(rawHour1to12 % 12, minute), zoneId)
                .toInstant().toEpochMilli()
            val todayPm = ZonedDateTime.of(nowZdt.toLocalDate(), LocalTime.of(applyMeridiem(rawHour1to12, true), minute), zoneId)
                .toInstant().toEpochMilli()
            return when {
                todayAm > nowMs -> rawHour1to12 % 12
                todayPm > nowMs -> applyMeridiem(rawHour1to12, true)
                else -> rawHour1to12 % 12 // Next morning AM
            }
        }
        // Future specific day without am/pm (e.g. "kal 10 baje" -> 10 AM, "kal 5 baje" -> 5 PM)
        return when (rawHour1to12) {
            12 -> 12
            in 1..6 -> rawHour1to12 + 12
            else -> rawHour1to12
        }
    }

    internal fun findNextDailyMs(
        afterMs: Long,
        targetTime: LocalTime,
        zoneId: ZoneId
    ): Long {
        val afterZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(afterMs), zoneId)
        var candidateZdt = ZonedDateTime.of(afterZdt.toLocalDate(), targetTime, zoneId)
        while (candidateZdt.toInstant().toEpochMilli() <= afterMs) {
            candidateZdt = candidateZdt.plusDays(1)
        }
        return candidateZdt.toInstant().toEpochMilli()
    }

    internal fun findNextMatchingWeekdayMs(
        afterMs: Long,
        allowedDays: Set<DayOfWeek>,
        targetTime: LocalTime,
        zoneId: ZoneId
    ): Long? {
        val afterZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(afterMs), zoneId)
        val baseDate = afterZdt.toLocalDate()
        for (offset in 0L..14L) {
            val d = baseDate.plusDays(offset)
            if (d.dayOfWeek in allowedDays) {
                val candidateMs = ZonedDateTime.of(d, targetTime, zoneId).toInstant().toEpochMilli()
                if (candidateMs > afterMs) {
                    return candidateMs
                }
            }
        }
        return null
    }

    private fun applyMeridiem(hour1to12: Int, isPm: Boolean): Int {
        val clean = hour1to12.coerceIn(1, 12)
        return if (isPm) {
            if (clean == 12) 12 else clean + 12
        } else {
            if (clean == 12) 0 else clean
        }
    }

    private fun parseWeekdayToken(token: String): DayOfWeek? {
        return when (token.lowercase(Locale.ROOT)) {
            "mon", "monday" -> DayOfWeek.MONDAY
            "tue", "tues", "tuesday" -> DayOfWeek.TUESDAY
            "wed", "wednesday" -> DayOfWeek.WEDNESDAY
            "thu", "thur", "thurs", "thursday" -> DayOfWeek.THURSDAY
            "fri", "friday" -> DayOfWeek.FRIDAY
            "sat", "saturday" -> DayOfWeek.SATURDAY
            "sun", "sunday" -> DayOfWeek.SUNDAY
            else -> null
        }
    }

    private fun containsWholeToken(lowerText: String, phrase: String): Boolean {
        return Regex("""\b${Regex.escape(phrase)}\b""", RegexOption.IGNORE_CASE)
            .containsMatchIn(lowerText)
    }
}
