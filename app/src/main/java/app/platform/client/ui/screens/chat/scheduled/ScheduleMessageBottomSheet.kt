package app.platform.client.ui.screens.chat.scheduled

import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ScheduleSend
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.EventRepeat
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.database.remainders.ReminderRuleCalculator
import app.platform.client.core.database.scheduled.ScheduledEndRule
import app.platform.client.core.database.scheduled.ScheduledRepeatType
import app.platform.client.core.database.scheduled.ScheduledRuleCalculator
import app.platform.client.core.database.scheduled.ScheduledRuleSpec
import app.platform.client.core.database.scheduled.ScheduledValidationResult
import app.platform.client.core.notifications.NotificationPreferencesManager
import app.platform.client.repository.SavedScheduledUiItem
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth
import kotlinx.coroutines.delay
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

@Immutable
data class ScheduleMessageSheetTarget(
    val conversationId: String,
    val peerAccountId: String,
    val peerName: String,
    val isGroup: Boolean = false,
    val isConfidential: Boolean = false,
    val initialDraftText: String = "",
    val existingSchedule: SavedScheduledUiItem? = null
)

/**
 * Polished bottom-to-up sheet for creating or editing Option A pre-sealed recurring scheduled messages.
 * Supports Once / Daily / Weekly / Monthly rules, End rules, live Next-3 send preview, and UTF-8 byte guards.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleMessageBottomSheet(
    target: ScheduleMessageSheetTarget?,
    onDismiss: () -> Unit,
    onSaveSchedule: (ScheduleMessageSheetTarget, ScheduledRuleSpec) -> Unit,
    onDeleteSchedule: ((ScheduleMessageSheetTarget) -> Unit)? = null,
    primaryTeal: Color = Color(0xFF1E758C),
    cardWhite: Color = Color(0xFFFFFFFF),
    textPrimary: Color = Color(0xFF0F172A),
    textSecondary: Color = Color(0xFF64748B)
) {
    var lastRenderedTarget by remember { mutableStateOf(target) }
    if (target != null) {
        lastRenderedTarget = target
    }

    AnimatedVisibility(
        visible = target != null,
        enter = LithoqMotion.overlayPushEnter(),
        exit = LithoqMotion.overlayPopExit()
    ) {
        val activeTarget = target ?: lastRenderedTarget ?: return@AnimatedVisibility

        val context = LocalContext.current
        val haptics = LocalHapticFeedback.current
        val deviceZoneId = remember { ZoneId.systemDefault() }
        val todayDate = remember(deviceZoneId) { LocalDate.now(deviceZoneId) }

        val existing = activeTarget.existingSchedule
        val initialZoneId = remember(activeTarget, deviceZoneId) {
            if (existing != null) ScheduledRuleCalculator.safeZoneId(existing.zoneId) else deviceZoneId
        }
        var selectedZoneId by remember(activeTarget) { mutableStateOf(initialZoneId) }

        var nowClockTickMs by remember(activeTarget) { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(activeTarget) {
            while (true) {
                delay(30_000L)
                nowClockTickMs = System.currentTimeMillis()
            }
        }

        val initialDefaults = remember(activeTarget, selectedZoneId) {
            val nowZdt = Instant.ofEpochMilli(System.currentTimeMillis()).atZone(selectedZoneId)
            val defaultFutureZdt = nowZdt.plusHours(1).withMinute(0).withSecond(0).withNano(0)
            if (existing != null) {
                val existingZdt = if (existing.nextTriggerAtMs > 0L) {
                    Instant.ofEpochMilli(existing.nextTriggerAtMs).atZone(selectedZoneId)
                } else {
                    defaultFutureZdt
                }
                Triple(
                    existing.repeatType,
                    existingZdt.toLocalDate(),
                    Triple(existing.triggerHour, existing.triggerMinute, existing.rawEditableContent)
                )
            } else {
                Triple(
                    ScheduledRepeatType.ONCE,
                    defaultFutureZdt.toLocalDate(),
                    Triple(defaultFutureZdt.hour, defaultFutureZdt.minute, activeTarget.initialDraftText)
                )
            }
        }

        var repeatType by remember(activeTarget) { mutableStateOf(initialDefaults.first) }
        var onceDate by remember(activeTarget) { mutableStateOf(initialDefaults.second) }
        var selectedHour by remember(activeTarget) { mutableIntStateOf(initialDefaults.third.first) }
        var selectedMinute by remember(activeTarget) { mutableIntStateOf(initialDefaults.third.second) }
        var draftText by remember(activeTarget) { mutableStateOf(initialDefaults.third.third) }
        var weekdaysMask by remember(activeTarget) {
            mutableIntStateOf(
                existing?.weekdaysMask?.takeIf { it != 0 }
                    ?: ReminderRuleCalculator.dayBit(todayDate.dayOfWeek)
            )
        }
        var dayOfMonth by remember(activeTarget) {
            mutableIntStateOf(existing?.dayOfMonth?.coerceIn(1, 31) ?: todayDate.dayOfMonth)
        }
        var endRule by remember(activeTarget) {
            mutableStateOf(existing?.endRule ?: ScheduledEndRule.NEVER)
        }
        var endDateLocal by remember(activeTarget) {
            mutableStateOf(
                existing?.endDateMs?.takeIf { it > 0L }?.let { ms ->
                    Instant.ofEpochMilli(ms).atZone(selectedZoneId).toLocalDate()
                } ?: todayDate.plusMonths(1)
            )
        }
        var maxCount by remember(activeTarget) {
            val minAllowed = ((existing?.sentCount ?: 0) + 1).coerceAtLeast(5)
            mutableIntStateOf(
                existing?.maxCount?.takeIf { it > 0 } ?: minAllowed
            )
        }
        var explicitOnceEpochMs by remember(activeTarget) {
            mutableStateOf<Long?>(null)
        }
        var showOnceDatePicker by remember { mutableStateOf(false) }
        var showEndDatePicker by remember { mutableStateOf(false) }

        BackHandler(enabled = target != null) {
            when {
                showOnceDatePicker -> showOnceDatePicker = false
                showEndDatePicker -> showEndDatePicker = false
                else -> onDismiss()
            }
        }

        val maxContentBytes = if (activeTarget.isGroup) {
            ScheduledRuleCalculator.MAX_CONTENT_BYTES_GROUP
        } else {
            ScheduledRuleCalculator.MAX_CONTENT_BYTES_DIRECT
        }
        val draftTrimmed = remember(draftText) { draftText.trim() }
        val draftBytes = remember(draftTrimmed) { draftTrimmed.toByteArray(Charsets.UTF_8).size }
        val isOverByteLimit = draftBytes > maxContentBytes

        val currentSpec = remember(
            draftText,
            repeatType,
            onceDate,
            explicitOnceEpochMs,
            weekdaysMask,
            dayOfMonth,
            selectedHour,
            selectedMinute,
            selectedZoneId,
            endRule,
            endDateLocal,
            maxCount,
            activeTarget.isGroup
        ) {
            ScheduledRuleSpec(
                content = draftText,
                repeatType = repeatType,
                onceDate = onceDate,
                explicitOnceEpochMs = if (repeatType == ScheduledRepeatType.ONCE) explicitOnceEpochMs else null,
                weekdaysMask = weekdaysMask,
                dayOfMonth = dayOfMonth,
                hour = selectedHour,
                minute = selectedMinute,
                zoneId = selectedZoneId,
                endRule = if (repeatType == ScheduledRepeatType.ONCE) ScheduledEndRule.NEVER else endRule,
                endDateLocal = endDateLocal,
                maxCount = maxCount,
                isGroup = activeTarget.isGroup
            )
        }

        val liveNowMs = remember(currentSpec, nowClockTickMs) {
            maxOf(nowClockTickMs, System.currentTimeMillis())
        }
        val validationResult = remember(currentSpec, liveNowMs) {
            val base = ScheduledRuleCalculator.validateAndComputeInitialTrigger(currentSpec, liveNowMs)
            if (base is ScheduledValidationResult.Valid &&
                existing != null &&
                currentSpec.repeatType != ScheduledRepeatType.ONCE &&
                currentSpec.endRule == ScheduledEndRule.COUNT &&
                currentSpec.maxCount <= existing.sentCount
            ) {
                ScheduledValidationResult.InvalidRule(
                    "Max sends (${currentSpec.maxCount}) must be greater than ${existing.sentCount} already sent."
                )
            } else {
                base
            }
        }

        val previewDates = remember(currentSpec, validationResult, liveNowMs) {
            if (validationResult is ScheduledValidationResult.Valid) {
                ScheduledRuleCalculator.computeNextOccurrencesPreview(
                    spec = currentSpec,
                    count = if (currentSpec.repeatType == ScheduledRepeatType.ONCE) 1 else 3,
                    nowMs = liveNowMs
                )
            } else {
                emptyList()
            }
        }

        val notificationsNeedAutoEnable = remember(activeTarget.conversationId, existing?.scheduleId) {
            !NotificationPreferencesManager.getPreferences(context).canDeliverReminder()
        }

        fun openTimePicker() {
            val is24h = DateFormat.is24HourFormat(context)
            TimePickerDialog(
                context,
                { _, hourOfDay, minute ->
                    explicitOnceEpochMs = null
                    selectedHour = hourOfDay
                    selectedMinute = minute
                },
                selectedHour,
                selectedMinute,
                is24h
            ).also {
                it.show()
                app.platform.client.core.security.privacy.DisplayPrivacyShield.secureDialog(it)
            }
        }

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = cardWhite
        ) {
            val metrics = LithoqMetrics
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                TopAppBar(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFFE6F4F8)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ScheduleSend,
                                    contentDescription = null,
                                    tint = primaryTeal,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Column {
                                Text(
                                    text = if (existing != null) "Edit scheduled message" else "Schedule message",
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "To ${activeTarget.peerName.ifBlank { "Chat" }}",
                                    fontSize = 12.sp,
                                    color = textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = textPrimary
                            )
                        }
                    },
                    actions = {
                        val tzShort = remember(selectedZoneId) {
                            selectedZoneId.getDisplayName(TextStyle.SHORT, Locale.getDefault())
                        }
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = Color(0xFFF1F5F9),
                            border = BorderStroke(0.5.dp, Color(0xFFE2E8F0)),
                            modifier = Modifier
                                .padding(end = 12.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .clickable(enabled = selectedZoneId != deviceZoneId) {
                                    selectedZoneId = deviceZoneId
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Public,
                                    contentDescription = null,
                                    tint = primaryTeal,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = if (selectedZoneId != deviceZoneId) "$tzShort · Reset" else tzShort,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (selectedZoneId != deviceZoneId) primaryTeal else textSecondary
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = cardWhite)
                )

                HorizontalDivider(thickness = 0.6.dp, color = Color(0xFFE2E8F0))

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Column(
                        modifier = Modifier
                            .responsiveMaxWidth(metrics.maxFormWidth)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = metrics.screenPaddingH, vertical = 16.dp)
                            .animateContentSize(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {

                // Confidential badge (matches user's privacy model without verbose internal plumbing copy)
                AnimatedVisibility(visible = activeTarget.isConfidential) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFFE6F4F8),
                        border = BorderStroke(0.6.dp, Color(0xFFBAE0EA))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = primaryTeal,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Confidential chat · Message text stays hidden on lockscreen and global lists.",
                                fontSize = 11.5.sp,
                                color = Color(0xFF145363),
                                lineHeight = 15.sp
                            )
                        }
                    }
                }

                // Editable Message Input inside Sheet + Live UTF-8 Byte Counter
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedTextField(
                        value = draftText,
                        onValueChange = { draftText = it },
                        label = { Text("Message to send") },
                        placeholder = { Text("Type your scheduled message...") },
                        isError = isOverByteLimit,
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = primaryTeal,
                            focusedLabelColor = primaryTeal,
                            unfocusedBorderColor = Color(0xFFCBD5E1),
                            cursorColor = primaryTeal
                        )
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (activeTarget.isGroup) "End-to-end group message" else "End-to-end direct message",
                            fontSize = 11.sp,
                            color = textSecondary
                        )
                        Text(
                            text = "$draftBytes / $maxContentBytes bytes",
                            fontSize = 11.sp,
                            fontWeight = if (isOverByteLimit) FontWeight.Bold else FontWeight.Medium,
                            color = if (isOverByteLimit) Color(0xFFDC2626) else textSecondary
                        )
                    }
                }

                // Segmented Repeat Tabs: Once / Daily / Weekly / Monthly
                Surface(
                    shape = RoundedCornerShape(13.dp),
                    color = Color(0xFFF1F5F9),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ScheduledRepeatType.entries.forEach { mode ->
                            val selected = mode == repeatType
                            val containerBg by animateColorAsState(
                                targetValue = if (selected) cardWhite else Color.Transparent,
                                animationSpec = tween(180),
                                label = "repeatTabBg"
                            )
                            val labelColor by animateColorAsState(
                                targetValue = if (selected) primaryTeal else textSecondary,
                                animationSpec = tween(180),
                                label = "repeatTabText"
                            )
                            val elevation by animateDpAsState(
                                targetValue = if (selected) 1.5.dp else 0.dp,
                                animationSpec = tween(180),
                                label = "repeatTabElev"
                            )
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(9.dp))
                                    .clickable {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        explicitOnceEpochMs = null
                                        repeatType = mode
                                    },
                                shape = RoundedCornerShape(9.dp),
                                color = containerBg,
                                shadowElevation = elevation
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = mode.label,
                                        fontSize = 12.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = labelColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                // Mode-specific Scheduling Controls with Smooth AnimatedContent
                AnimatedContent(
                    targetState = repeatType,
                    transitionSpec = {
                        (fadeIn(tween(180)) + expandVertically(tween(200))) togetherWith
                            (fadeOut(tween(120)) + shrinkVertically(tween(150)))
                    },
                    label = "ScheduleModePanel"
                ) { activeMode ->
                    when (activeMode) {
                        ScheduledRepeatType.ONCE -> {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                val presets = remember(nowClockTickMs, todayDate, selectedZoneId) {
                                    val nowZdt = Instant.ofEpochMilli(nowClockTickMs).atZone(selectedZoneId)
                                    val nextMonday = todayDate.plusDays(
                                        ((DayOfWeek.MONDAY.value - todayDate.dayOfWeek.value + 7) % 7)
                                            .let { if (it == 0) 7 else it }
                                            .toLong()
                                    )
                                    listOf(
                                        "In 15 min" to (nowClockTickMs + 15 * 60_000L),
                                        "In 1 hour" to (nowClockTickMs + 3_600_000L),
                                        "Tonight 8 PM" to ZonedDateTime.of(
                                            if (nowZdt.hour >= 20) todayDate.plusDays(1) else todayDate,
                                            LocalTime.of(20, 0),
                                            selectedZoneId
                                        ).toInstant().toEpochMilli(),
                                        "Tomorrow 9 AM" to ZonedDateTime.of(
                                            todayDate.plusDays(1),
                                            LocalTime.of(9, 0),
                                            selectedZoneId
                                        ).toInstant().toEpochMilli(),
                                        "Mon 9 AM" to ZonedDateTime.of(
                                            nextMonday,
                                            LocalTime.of(9, 0),
                                            selectedZoneId
                                        ).toInstant().toEpochMilli()
                                    )
                                }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    presets.forEach { (label, epochMs) ->
                                        val isChosen = explicitOnceEpochMs != null &&
                                            kotlin.math.abs((explicitOnceEpochMs ?: 0L) - epochMs) < 30_000L
                                        FilterChip(
                                            selected = isChosen,
                                            onClick = {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                val zdt = Instant.ofEpochMilli(epochMs).atZone(selectedZoneId)
                                                onceDate = zdt.toLocalDate()
                                                selectedHour = zdt.hour
                                                selectedMinute = zdt.minute
                                                explicitOnceEpochMs = epochMs
                                            },
                                            label = {
                                                Text(
                                                    text = label,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Medium
                                                )
                                            },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = Color(0xFFE6F4F8),
                                                selectedLabelColor = primaryTeal
                                            )
                                        )
                                    }
                                }

                                val dateText = when (onceDate) {
                                    todayDate -> "Today (${onceDate.format(DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()))})"
                                    todayDate.plusDays(1) -> "Tomorrow (${onceDate.format(DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()))})"
                                    else -> onceDate.format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.getDefault()))
                                }
                                val timeText = ReminderRuleCalculator.format12h(selectedHour, selectedMinute)

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    ScheduledPickerFieldTile(
                                        icon = Icons.Default.CalendarToday,
                                        label = "Send date",
                                        value = dateText,
                                        modifier = Modifier.weight(1.25f),
                                        primaryTeal = primaryTeal,
                                        textPrimary = textPrimary,
                                        textSecondary = textSecondary,
                                        onClick = { showOnceDatePicker = true }
                                    )
                                    ScheduledPickerFieldTile(
                                        icon = Icons.Default.Schedule,
                                        label = "Send time",
                                        value = timeText,
                                        modifier = Modifier.weight(1f),
                                        primaryTeal = primaryTeal,
                                        textPrimary = textPrimary,
                                        textSecondary = textSecondary,
                                        onClick = { openTimePicker() }
                                    )
                                }
                            }
                        }

                        ScheduledRepeatType.DAILY -> {
                            ScheduledPickerFieldTile(
                                icon = Icons.Default.Schedule,
                                label = "Daily send time",
                                value = ReminderRuleCalculator.format12h(selectedHour, selectedMinute),
                                modifier = Modifier.fillMaxWidth(),
                                primaryTeal = primaryTeal,
                                textPrimary = textPrimary,
                                textSecondary = textSecondary,
                                onClick = { openTimePicker() }
                            )
                        }

                        ScheduledRepeatType.WEEKLY -> {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Repeat on weekdays",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = textSecondary
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        val monToFriMask = listOf(
                                            DayOfWeek.MONDAY,
                                            DayOfWeek.TUESDAY,
                                            DayOfWeek.WEDNESDAY,
                                            DayOfWeek.THURSDAY,
                                            DayOfWeek.FRIDAY
                                        ).fold(0) { acc, d -> acc or ReminderRuleCalculator.dayBit(d) }
                                        val satSunMask = ReminderRuleCalculator.dayBit(DayOfWeek.SATURDAY) or
                                            ReminderRuleCalculator.dayBit(DayOfWeek.SUNDAY)
                                        QuickMaskTextPill(
                                            label = "Mon–Fri",
                                            selected = weekdaysMask == monToFriMask,
                                            primaryTeal = primaryTeal,
                                            textSecondary = textSecondary
                                        ) {
                                            weekdaysMask = monToFriMask
                                        }
                                        QuickMaskTextPill(
                                            label = "Weekends",
                                            selected = weekdaysMask == satSunMask,
                                            primaryTeal = primaryTeal,
                                            textSecondary = textSecondary
                                        ) {
                                            weekdaysMask = satSunMask
                                        }
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    val dayLabels = listOf(
                                        DayOfWeek.MONDAY to "M",
                                        DayOfWeek.TUESDAY to "T",
                                        DayOfWeek.WEDNESDAY to "W",
                                        DayOfWeek.THURSDAY to "T",
                                        DayOfWeek.FRIDAY to "F",
                                        DayOfWeek.SATURDAY to "S",
                                        DayOfWeek.SUNDAY to "S"
                                    )
                                    dayLabels.forEach { (dow, shortLabel) ->
                                        val bit = ReminderRuleCalculator.dayBit(dow)
                                        val isSelected = (weekdaysMask and bit) != 0
                                        val pillBg by animateColorAsState(
                                            targetValue = if (isSelected) primaryTeal else Color(0xFFF1F5F9),
                                            animationSpec = tween(160),
                                            label = "weekdayBg"
                                        )
                                        val pillText by animateColorAsState(
                                            targetValue = if (isSelected) Color.White else textSecondary,
                                            animationSpec = tween(160),
                                            label = "weekdayText"
                                        )
                                        Surface(
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(CircleShape)
                                                .clickable {
                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    weekdaysMask = weekdaysMask xor bit
                                                },
                                            shape = CircleShape,
                                            color = pillBg,
                                            border = if (isSelected) null else BorderStroke(0.6.dp, Color(0xFFCBD5E1))
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = shortLabel,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = pillText
                                                )
                                            }
                                        }
                                    }
                                }
                                ScheduledPickerFieldTile(
                                    icon = Icons.Default.Schedule,
                                    label = "Weekly send time",
                                    value = ReminderRuleCalculator.format12h(selectedHour, selectedMinute),
                                    modifier = Modifier.fillMaxWidth(),
                                    primaryTeal = primaryTeal,
                                    textPrimary = textPrimary,
                                    textSecondary = textSecondary,
                                    onClick = { openTimePicker() }
                                )
                            }
                        }

                        ScheduledRepeatType.MONTHLY -> {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Day of month",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = textSecondary
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        QuickMaskTextPill(
                                            label = "1st",
                                            selected = dayOfMonth == 1,
                                            primaryTeal = primaryTeal,
                                            textSecondary = textSecondary
                                        ) { dayOfMonth = 1 }
                                        QuickMaskTextPill(
                                            label = "15th",
                                            selected = dayOfMonth == 15,
                                            primaryTeal = primaryTeal,
                                            textSecondary = textSecondary
                                        ) { dayOfMonth = 15 }
                                        QuickMaskTextPill(
                                            label = "Last day",
                                            selected = dayOfMonth == 31,
                                            primaryTeal = primaryTeal,
                                            textSecondary = textSecondary
                                        ) { dayOfMonth = 31 }
                                    }
                                }

                                // 1..31 horizontal quick-day wheel / scroller (auto-scrolls to selected day)
                                val monthlyRowState = rememberLazyListState()
                                LaunchedEffect(activeMode, dayOfMonth) {
                                    if (activeMode == ScheduledRepeatType.MONTHLY && dayOfMonth > 6) {
                                        monthlyRowState.animateScrollToItem((dayOfMonth - 3).coerceIn(0, 30))
                                    }
                                }
                                LazyRow(
                                    state = monthlyRowState,
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    items((1..31).toList(), key = { it }) { dom ->
                                        val isChosen = dom == dayOfMonth
                                        val bg by animateColorAsState(
                                            targetValue = if (isChosen) primaryTeal else Color(0xFFF8FAFC),
                                            animationSpec = tween(140),
                                            label = "domBg"
                                        )
                                        val fg by animateColorAsState(
                                            targetValue = if (isChosen) Color.White else textPrimary,
                                            animationSpec = tween(140),
                                            label = "domFg"
                                        )
                                        Surface(
                                            modifier = Modifier
                                                .size(width = 38.dp, height = 36.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .clickable {
                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    dayOfMonth = dom
                                                },
                                            shape = RoundedCornerShape(10.dp),
                                            color = bg,
                                            border = if (isChosen) null else BorderStroke(0.6.dp, Color(0xFFE2E8F0))
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = dom.toString(),
                                                    fontSize = 13.sp,
                                                    fontWeight = if (isChosen) FontWeight.Bold else FontWeight.Medium,
                                                    color = fg
                                                )
                                            }
                                        }
                                    }
                                }

                                AnimatedVisibility(visible = dayOfMonth in 29..31) {
                                    Text(
                                        text = "Shorter months (such as February 28/29) automatically send on the last day of that month.",
                                        fontSize = 11.5.sp,
                                        color = primaryTeal,
                                        lineHeight = 15.5.sp
                                    )
                                }

                                ScheduledPickerFieldTile(
                                    icon = Icons.Default.Schedule,
                                    label = "Monthly send time",
                                    value = ReminderRuleCalculator.format12h(selectedHour, selectedMinute),
                                    modifier = Modifier.fillMaxWidth(),
                                    primaryTeal = primaryTeal,
                                    textPrimary = textPrimary,
                                    textSecondary = textSecondary,
                                    onClick = { openTimePicker() }
                                )
                            }
                        }
                    }
                }

                // End Rule Section (only for recurring schedules)
                AnimatedVisibility(
                    visible = repeatType != ScheduledRepeatType.ONCE,
                    enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                    exit = fadeOut(tween(120)) + shrinkVertically(tween(150))
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0xFFF8FAFC),
                        border = BorderStroke(0.7.dp, Color(0xFFE2E8F0))
                    ) {
                        Column(
                            modifier = Modifier
                                .padding(12.dp)
                                .animateContentSize(),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.EventRepeat,
                                    contentDescription = null,
                                    tint = primaryTeal,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Stops repeating",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = textPrimary
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                ScheduledEndRule.entries.forEach { rule ->
                                    val selected = rule == endRule
                                    val chipBg by animateColorAsState(
                                        targetValue = if (selected) Color(0xFFE6F4F8) else cardWhite,
                                        animationSpec = tween(150),
                                        label = "endRuleBg"
                                    )
                                    Surface(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable {
                                                endRule = rule
                                                if (rule == ScheduledEndRule.COUNT && existing != null && maxCount <= existing.sentCount) {
                                                    maxCount = (existing.sentCount + 1).coerceIn(1, ScheduledRuleCalculator.MAX_COUNT_LIMIT)
                                                }
                                            },
                                        shape = RoundedCornerShape(10.dp),
                                        color = chipBg,
                                        border = BorderStroke(
                                            0.8.dp,
                                            if (selected) primaryTeal else Color(0xFFE2E8F0)
                                        )
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = rule.label,
                                                fontSize = 12.sp,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (selected) primaryTeal else textSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }

                            when (endRule) {
                                ScheduledEndRule.NEVER -> Unit
                                ScheduledEndRule.DATE -> {
                                    ScheduledPickerFieldTile(
                                        icon = Icons.Default.CalendarToday,
                                        label = "Stop sending after date",
                                        value = endDateLocal.format(
                                            DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.getDefault())
                                        ),
                                        modifier = Modifier.fillMaxWidth(),
                                        primaryTeal = primaryTeal,
                                        textPrimary = textPrimary,
                                        textSecondary = textSecondary,
                                        onClick = { showEndDatePicker = true }
                                    )
                                }
                                ScheduledEndRule.COUNT -> {
                                    val minAllowed = ((existing?.sentCount ?: 0) + 1).coerceAtLeast(1)
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column {
                                                Text(
                                                    text = "Total sends allowed",
                                                    fontSize = 12.5.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = textPrimary
                                                )
                                                if (existing != null && existing.sentCount > 0) {
                                                    Text(
                                                        text = "Already sent ${existing.sentCount}×",
                                                        fontSize = 11.sp,
                                                        color = textSecondary
                                                    )
                                                }
                                            }
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                FilledTonalIconButton(
                                                    onClick = {
                                                        if (maxCount > minAllowed) maxCount -= 1
                                                    },
                                                    enabled = maxCount > minAllowed,
                                                    modifier = Modifier.size(34.dp),
                                                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                                                        containerColor = cardWhite,
                                                        contentColor = primaryTeal
                                                    )
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Remove,
                                                        contentDescription = "Decrease",
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                                Text(
                                                    text = "$maxCount",
                                                    fontSize = 16.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = textPrimary
                                                )
                                                FilledTonalIconButton(
                                                    onClick = {
                                                        if (maxCount < ScheduledRuleCalculator.MAX_COUNT_LIMIT) maxCount += 1
                                                    },
                                                    enabled = maxCount < ScheduledRuleCalculator.MAX_COUNT_LIMIT,
                                                    modifier = Modifier.size(34.dp),
                                                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                                                        containerColor = cardWhite,
                                                        contentColor = primaryTeal
                                                    )
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Add,
                                                        contentDescription = "Increase",
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            listOf(3, 5, 10, 20, 30)
                                                .filter { it >= minAllowed }
                                                .forEach { presetCount ->
                                                    QuickMaskTextPill(
                                                        label = "${presetCount}×",
                                                        selected = maxCount == presetCount,
                                                        primaryTeal = primaryTeal,
                                                        textSecondary = textSecondary
                                                    ) {
                                                        maxCount = presetCount
                                                    }
                                                }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Live Next-3 Occurrences Preview Box / Validation Banner
                when (validationResult) {
                    is ScheduledValidationResult.Valid -> {
                        if (previewDates.isNotEmpty()) {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .animateContentSize(),
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xFFECFDF5),
                                border = BorderStroke(0.6.dp, Color(0xFFA7F3D0))
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = if (repeatType == ScheduledRepeatType.ONCE) {
                                            "Scheduled delivery"
                                        } else {
                                            "Next ${previewDates.size} scheduled send${if (previewDates.size == 1) "" else "s"}"
                                        },
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF047857)
                                    )
                                    previewDates.forEachIndexed { idx, epochMs ->
                                        val formatted = ScheduledRuleCalculator.formatNextSendLabel(
                                            epochMs = epochMs,
                                            zoneId = selectedZoneId,
                                            nowMs = liveNowMs
                                        )
                                        Text(
                                            text = if (previewDates.size == 1) formatted else "${idx + 1}. $formatted",
                                            fontSize = 12.5.sp,
                                            fontWeight = if (idx == 0) FontWeight.SemiBold else FontWeight.Medium,
                                            color = Color(0xFF065F46)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    is ScheduledValidationResult.InvalidRule -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFFFFFBEB),
                            border = BorderStroke(0.6.dp, Color(0xFFFDE68A))
                        ) {
                            Text(
                                text = validationResult.message,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color(0xFF92400E),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                            )
                        }
                    }
                }

                // Auto-enable notifications notice when paused / quiet hours
                if (notificationsNeedAutoEnable) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFFE6F4F8),
                        border = BorderStroke(0.6.dp, Color(0xFFBAE0EA))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.NotificationsActive,
                                contentDescription = null,
                                tint = primaryTeal,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Notifications or Quiet hours are paused — saving this schedule will re-enable delivery alerts.",
                                fontSize = 11.5.sp,
                                color = Color(0xFF145363),
                                lineHeight = 15.5.sp
                            )
                        }
                    }
                }

                }
            }

        // Pinned Footer Action Bar
        val isValid = validationResult is ScheduledValidationResult.Valid && !isOverByteLimit
        HorizontalDivider(thickness = 0.6.dp, color = Color(0xFFE2E8F0))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(cardWhite),
            contentAlignment = Alignment.Center
        ) {
            Row(
                modifier = Modifier
                    .responsiveMaxWidth(metrics.maxFormWidth)
                    .padding(horizontal = metrics.screenPaddingH, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (existing != null && onDeleteSchedule != null) {
                    OutlinedButton(
                        onClick = { onDeleteSchedule(activeTarget) },
                        modifier = Modifier
                            .weight(0.75f)
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, Color(0xFFFECACA)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFDC2626))
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = "Delete",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Delete", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                    }
                }

                Button(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onSaveSchedule(activeTarget, currentSpec)
                    },
                    enabled = isValid,
                    modifier = Modifier
                        .weight(1.35f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = primaryTeal,
                        disabledContainerColor = Color(0xFFCBD5E1)
                    )
                ) {
                    Text(
                        text = if (existing != null) "Update Schedule" else "Schedule Send",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.5.sp
                    )
                }
            }
        }
            }
        }

    if (showOnceDatePicker) {
        val initialUtcMs = remember(onceDate) {
            onceDate.atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli()
        }
        val state = rememberDatePickerState(
            initialSelectedDateMillis = initialUtcMs,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                    val picked = Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneId.of("UTC")).toLocalDate()
                    return !picked.isBefore(todayDate)
                }
            }
        )
        DatePickerDialog(
            onDismissRequest = { showOnceDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        state.selectedDateMillis?.let { utcMs ->
                            explicitOnceEpochMs = null
                            onceDate = Instant.ofEpochMilli(utcMs).atZone(ZoneId.of("UTC")).toLocalDate()
                        }
                        showOnceDatePicker = false
                    }
                ) {
                    Text("OK", color = primaryTeal, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showOnceDatePicker = false }) {
                    Text("Cancel", color = textSecondary)
                }
            }
        ) {
            app.platform.client.ui.screens.settings.components.SecureModalWindowEffect()
            DatePicker(state = state)
        }
    }

    if (showEndDatePicker) {
        val initialEndUtcMs = remember(endDateLocal) {
            endDateLocal.atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli()
        }
        val state = rememberDatePickerState(
            initialSelectedDateMillis = initialEndUtcMs,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                    val picked = Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneId.of("UTC")).toLocalDate()
                    return !picked.isBefore(todayDate)
                }
            }
        )
        DatePickerDialog(
            onDismissRequest = { showEndDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        state.selectedDateMillis?.let { utcMs ->
                            endDateLocal = Instant.ofEpochMilli(utcMs).atZone(ZoneId.of("UTC")).toLocalDate()
                        }
                        showEndDatePicker = false
                    }
                ) {
                    Text("OK", color = primaryTeal, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showEndDatePicker = false }) {
                    Text("Cancel", color = textSecondary)
                }
            }
        ) {
            app.platform.client.ui.screens.settings.components.SecureModalWindowEffect()
            DatePicker(state = state)
        }
    }
}
}

@Composable
private fun QuickMaskTextPill(
    label: String,
    selected: Boolean,
    primaryTeal: Color,
    textSecondary: Color,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(
        targetValue = if (selected) Color(0xFFE6F4F8) else Color(0xFFF1F5F9),
        animationSpec = tween(150),
        label = "quickMaskBg"
    )
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = bg,
        border = BorderStroke(0.6.dp, if (selected) primaryTeal else Color(0xFFE2E8F0))
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (selected) primaryTeal else textSecondary,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun ScheduledPickerFieldTile(
    icon: ImageVector,
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFFF8FAFC),
        border = BorderStroke(0.8.dp, Color(0xFFE2E8F0))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = primaryTeal,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    fontSize = 11.sp,
                    color = textSecondary,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = value,
                    fontSize = 13.5.sp,
                    color = textPrimary,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
