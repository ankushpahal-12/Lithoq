package app.platform.client.ui.screens.chat.remainders

import android.app.AlarmManager
import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.platform.client.core.database.dao.MessageReminderRecord
import app.platform.client.core.database.remainders.ReminderAlarmScheduler
import app.platform.client.core.database.remainders.ReminderRepeatType
import app.platform.client.core.database.remainders.ReminderRuleCalculator
import app.platform.client.core.database.remainders.ReminderScheduleSpec
import app.platform.client.core.database.remainders.ReminderValidationResult
import app.platform.client.core.notifications.NotificationPreferencesManager
import app.platform.client.core.notifications.SovereignNotificationChannels
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

data class SetReminderSheetTarget(
    val messageId: String,
    val conversationId: String,
    val senderLabel: String,
    val messageSnippet: String,
    val expiresAtMs: Long = 0L,
    val isConfidential: Boolean = false,
    val existingReminder: MessageReminderRecord? = null,
    val suggestedSpec: ReminderScheduleSpec? = null,
    val suggestedLabel: String? = null
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetReminderBottomSheet(
    target: SetReminderSheetTarget?,
    onDismiss: () -> Unit,
    onSaveReminder: (SetReminderSheetTarget, ReminderScheduleSpec) -> Unit,
    onDeleteReminder: ((SetReminderSheetTarget) -> Unit)? = null,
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
        val nowMsSnapshot = remember(activeTarget.messageId, activeTarget.existingReminder?.reminderId) {
            System.currentTimeMillis()
        }
        val zoneId = remember { ZoneId.systemDefault() }
        val todayDate = remember(nowMsSnapshot) {
            Instant.ofEpochMilli(nowMsSnapshot).atZone(zoneId).toLocalDate()
        }

        val initialState = remember(activeTarget) {
            val existing = activeTarget.existingReminder
            val suggested = activeTarget.suggestedSpec
            when {
                existing != null -> {
                    val rType = ReminderRepeatType.fromWire(existing.repeatType)
                    val targetZdt = Instant.ofEpochMilli(existing.nextTriggerAtMs).atZone(zoneId)
                    val offsetDays = (targetZdt.toLocalDate().toEpochDay() - todayDate.toEpochDay())
                        .toInt()
                        .coerceIn(0, 3650)
                    val h = if (rType == ReminderRepeatType.ONCE) targetZdt.hour else existing.triggerHour
                    val m = if (rType == ReminderRepeatType.ONCE) targetZdt.minute else existing.triggerMinute
                    Triple(rType, offsetDays, Triple(h, m, existing.intervalHours to existing.weekdaysMask))
                }
                suggested != null -> {
                    Triple(
                        suggested.repeatType,
                        suggested.onceDayOffset.coerceIn(0, 3650),
                        Triple(
                            suggested.hour.coerceIn(0, 23),
                            suggested.minute.coerceIn(0, 59),
                            suggested.intervalHours.coerceIn(1, 72) to suggested.weekdaysMask
                        )
                    )
                }
                else -> {
                    val plus1h = Instant.ofEpochMilli(nowMsSnapshot + 3_600_000L).atZone(zoneId)
                    val offsetDays = (plus1h.toLocalDate().toEpochDay() - todayDate.toEpochDay()).toInt().coerceAtLeast(0)
                    Triple(
                        ReminderRepeatType.ONCE,
                        offsetDays,
                        Triple(plus1h.hour, plus1h.minute, 1 to ReminderRuleCalculator.dayBit(todayDate.dayOfWeek))
                    )
                }
            }
        }

        var repeatType by remember(activeTarget) { mutableStateOf(initialState.first) }
        var onceDayOffset by remember(activeTarget) { mutableIntStateOf(initialState.second) }
        var selectedHour by remember(activeTarget) { mutableIntStateOf(initialState.third.first) }
        var selectedMinute by remember(activeTarget) { mutableIntStateOf(initialState.third.second) }
        var intervalHours by remember(activeTarget) { mutableIntStateOf(initialState.third.third.first) }
        var intervalHoursInput by remember(activeTarget) { mutableStateOf(initialState.third.third.first.toString()) }
        var weekdaysMask by remember(activeTarget) {
            mutableIntStateOf(
                initialState.third.third.second.takeIf { it != 0 }
                    ?: ReminderRuleCalculator.dayBit(todayDate.dayOfWeek)
            )
        }
        var explicitOnceEpochMs by remember(activeTarget) {
            mutableStateOf(activeTarget.suggestedSpec?.explicitEpochMs)
        }
        var showDatePicker by remember { mutableStateOf(false) }

        BackHandler(enabled = target != null) {
            if (showDatePicker) {
                showDatePicker = false
            } else {
                onDismiss()
            }
        }

        val currentSpec = remember(
            repeatType,
            onceDayOffset,
            selectedHour,
            selectedMinute,
            intervalHours,
            weekdaysMask,
            explicitOnceEpochMs,
            activeTarget.expiresAtMs
        ) {
            ReminderScheduleSpec(
                repeatType = repeatType,
                onceDayOffset = onceDayOffset,
                explicitEpochMs = if (repeatType == ReminderRepeatType.ONCE) explicitOnceEpochMs else null,
                hour = selectedHour,
                minute = selectedMinute,
                intervalHours = intervalHours,
                weekdaysMask = weekdaysMask,
                expiresAtMs = activeTarget.expiresAtMs
            )
        }

        val liveNowMs = System.currentTimeMillis()
        val validationResult = remember(currentSpec, liveNowMs) {
            ReminderRuleCalculator.computeInitialTriggerMs(currentSpec, liveNowMs, zoneId)
        }

        val currentNotifPrefs = remember(activeTarget.messageId) {
            NotificationPreferencesManager.getPreferences(context)
        }
        val notificationsNeedAutoEnable = remember(currentNotifPrefs) {
            !currentNotifPrefs.canDeliverReminder()
        }
        var canExactAlarm by remember(activeTarget.messageId) {
            mutableStateOf(ReminderAlarmScheduler.canScheduleExactAlarms(context))
        }
        var canPostOsNotifications by remember(activeTarget.messageId) {
            mutableStateOf(SovereignNotificationChannels.canPostReminderNotifications(context))
        }
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner, context) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    canExactAlarm = ReminderAlarmScheduler.canScheduleExactAlarms(context)
                    canPostOsNotifications = SovereignNotificationChannels.canPostReminderNotifications(context)
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        val previewNextText = remember(validationResult, repeatType, intervalHours, weekdaysMask, selectedHour, selectedMinute) {
            when (validationResult) {
                is ReminderValidationResult.Valid -> {
                    val zdt = Instant.ofEpochMilli(validationResult.nextTriggerAtMs).atZone(zoneId)
                    val datePart = when (zdt.toLocalDate()) {
                        todayDate -> "Today"
                        todayDate.plusDays(1) -> "Tomorrow"
                        else -> zdt.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault()))
                    }
                    val timePart = ReminderRuleCalculator.format12h(zdt.hour, zdt.minute)
                    "Next alert: $datePart \u00B7 $timePart"
                }
                else -> null
            }
        }

        fun openTimePicker() {
            val is24h = DateFormat.is24HourFormat(context)
            TimePickerDialog(
                context,
                { _, h, m ->
                    explicitOnceEpochMs = null
                    selectedHour = h
                    selectedMinute = m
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
                                    imageVector = Icons.Default.Alarm,
                                    contentDescription = null,
                                    tint = primaryTeal,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Column {
                                Text(
                                    text = if (activeTarget.existingReminder != null) "Edit Reminder" else "Set Reminder",
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (!activeTarget.suggestedLabel.isNullOrBlank()) {
                                    Text(
                                        text = activeTarget.suggestedLabel,
                                        fontSize = 12.sp,
                                        color = primaryTeal,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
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
                            .padding(horizontal = metrics.screenPaddingH, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {

                // Quoted Message Card
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFFF8FAFC),
                    border = BorderStroke(0.6.dp, Color(0xFFE2E8F0))
                ) {
                    Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                        Box(
                            modifier = Modifier
                                .width(4.dp)
                                .fillMaxHeight()
                                .background(primaryTeal)
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = activeTarget.senderLabel.ifBlank { "Chat" },
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = primaryTeal
                                )
                                if (activeTarget.isConfidential) {
                                    Icon(
                                        imageVector = Icons.Default.Lock,
                                        contentDescription = "Confidential",
                                        tint = primaryTeal,
                                        modifier = Modifier.size(12.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = activeTarget.messageSnippet.ifBlank { "Message" },
                                fontSize = 13.sp,
                                color = textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Segmented Mode Tabs: Once / Every X hrs / Daily / Weekly
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFFF1F5F9),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ReminderRepeatType.entries.forEach { mode ->
                            val selected = mode == repeatType
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(9.dp))
                                    .clickable {
                                        explicitOnceEpochMs = null
                                        repeatType = mode
                                    },
                                shape = RoundedCornerShape(9.dp),
                                color = if (selected) cardWhite else Color.Transparent,
                                shadowElevation = if (selected) 1.dp else 0.dp
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = mode.label,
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
                }

                // Mode-specific controls
                when (repeatType) {
                    ReminderRepeatType.ONCE -> {
                        val presets = remember(nowMsSnapshot, todayDate, zoneId) {
                            listOf(
                                "In 15 min" to (nowMsSnapshot + 15 * 60_000L),
                                "In 1 hour" to (nowMsSnapshot + 3_600_000L),
                                "Tomorrow 9 AM" to ZonedDateTime.of(
                                    todayDate.plusDays(1),
                                    java.time.LocalTime.of(9, 0),
                                    zoneId
                                ).toInstant().toEpochMilli(),
                                "In 3 days" to ZonedDateTime.of(
                                    todayDate.plusDays(3),
                                    java.time.LocalTime.of(10, 0),
                                    zoneId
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
                                        val zdt = Instant.ofEpochMilli(epochMs).atZone(zoneId)
                                        onceDayOffset = (zdt.toLocalDate().toEpochDay() - todayDate.toEpochDay())
                                            .toInt()
                                            .coerceIn(0, 3650)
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

                        val targetDate = todayDate.plusDays(onceDayOffset.toLong())
                        val dateText = when (onceDayOffset) {
                            0 -> "Today (${targetDate.format(DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()))})"
                            1 -> "Tomorrow (${targetDate.format(DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()))})"
                            else -> targetDate.format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.getDefault()))
                        }
                        val timeText = ReminderRuleCalculator.format12h(selectedHour, selectedMinute)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            PickerFieldTile(
                                icon = Icons.Default.CalendarToday,
                                label = "Date",
                                value = dateText,
                                modifier = Modifier.weight(1.25f),
                                primaryTeal = primaryTeal,
                                textPrimary = textPrimary,
                                textSecondary = textSecondary,
                                onClick = { showDatePicker = true }
                            )
                            PickerFieldTile(
                                icon = Icons.Default.Schedule,
                                label = "Time",
                                value = timeText,
                                modifier = Modifier.weight(1f),
                                primaryTeal = primaryTeal,
                                textPrimary = textPrimary,
                                textSecondary = textSecondary,
                                onClick = { openTimePicker() }
                            )
                        }
                    }

                    ReminderRepeatType.HOURLY -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = Color(0xFFF8FAFC),
                            border = BorderStroke(0.8.dp, Color(0xFFE2E8F0))
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Repeat every $intervalHours hour${if (intervalHours == 1) "" else "s"}",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = textPrimary
                                        )
                                        Text(
                                            text = "Enter 1 to 72 hours",
                                            fontSize = 11.5.sp,
                                            color = textSecondary
                                        )
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        FilledTonalIconButton(
                                            onClick = {
                                                val next = (intervalHours - 1).coerceIn(1, 72)
                                                intervalHours = next
                                                intervalHoursInput = next.toString()
                                            },
                                            modifier = Modifier.size(34.dp)
                                        ) {
                                            Text("-", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                        }
                                        Text(
                                            text = "${intervalHours}h",
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = primaryTeal
                                        )
                                        FilledTonalIconButton(
                                            onClick = {
                                                val next = (intervalHours + 1).coerceIn(1, 72)
                                                intervalHours = next
                                                intervalHoursInput = next.toString()
                                            },
                                            modifier = Modifier.size(34.dp)
                                        ) {
                                            Text("+", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }

                                val hourlyInputInvalid = intervalHoursInput.toIntOrNull() !in 1..72
                                OutlinedTextField(
                                    value = intervalHoursInput,
                                    onValueChange = { raw ->
                                        val digits = raw.filter { it.isDigit() }.take(2)
                                        intervalHoursInput = digits
                                        val parsed = digits.toIntOrNull()
                                        if (parsed != null) {
                                            intervalHours = parsed.coerceIn(1, 72)
                                        }
                                    },
                                    label = { Text("Custom hours (1–72)") },
                                    isError = hourlyInputInvalid,
                                    supportingText = if (hourlyInputInvalid) {
                                        { Text("Enter between 1 and 72 hours") }
                                    } else {
                                        null
                                    },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp)
                                )

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    listOf(1, 2, 4, 6, 12, 24).forEach { hrs ->
                                        FilterChip(
                                            selected = intervalHours == hrs,
                                            onClick = {
                                                intervalHours = hrs
                                                intervalHoursInput = hrs.toString()
                                            },
                                            label = { Text("${hrs}h", fontSize = 12.sp) },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = Color(0xFFE6F4F8),
                                                selectedLabelColor = primaryTeal
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    }

                    ReminderRepeatType.DAILY -> {
                        PickerFieldTile(
                            icon = Icons.Default.Schedule,
                            label = "Daily reminder time",
                            value = ReminderRuleCalculator.format12h(selectedHour, selectedMinute),
                            modifier = Modifier.fillMaxWidth(),
                            primaryTeal = primaryTeal,
                            textPrimary = textPrimary,
                            textSecondary = textSecondary,
                            onClick = { openTimePicker() }
                        )
                    }

                    ReminderRepeatType.WEEKLY -> {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = "Repeat on days",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = textSecondary
                            )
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
                                    Surface(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(CircleShape)
                                            .clickable {
                                                weekdaysMask = weekdaysMask xor bit
                                            },
                                        shape = CircleShape,
                                        color = if (isSelected) primaryTeal else Color(0xFFF1F5F9),
                                        border = if (isSelected) null else BorderStroke(0.6.dp, Color(0xFFCBD5E1))
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(
                                                text = shortLabel,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (isSelected) Color.White else textSecondary
                                            )
                                        }
                                    }
                                }
                            }
                            PickerFieldTile(
                                icon = Icons.Default.Schedule,
                                label = "Weekly trigger time",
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

                // Validation / Next Trigger Preview Banner
                when (validationResult) {
                    is ReminderValidationResult.Valid -> {
                        if (previewNextText != null) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFFECFDF5),
                                border = BorderStroke(0.6.dp, Color(0xFFA7F3D0))
                            ) {
                                Text(
                                    text = previewNextText,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF065F46),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                                )
                            }
                        }
                    }

                    is ReminderValidationResult.BlockedByExpiry -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFFFEF2F2),
                            border = BorderStroke(0.6.dp, Color(0xFFFECACA))
                        ) {
                            Text(
                                text = validationResult.message,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color(0xFF991B1B),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                            )
                        }
                    }

                    is ReminderValidationResult.InvalidRule -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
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

                // Auto-enable notice when Notifications are OFF or Quiet hours is active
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
                                text = "Notifications or Quiet hours are paused — saving this reminder will turn notifications back on so it alerts on time.",
                                fontSize = 11.5.sp,
                                color = Color(0xFF145363),
                                lineHeight = 16.sp
                            )
                        }
                    }
                }

                // Optional Android OS notifications / channel permission banner
                if (!canPostOsNotifications) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                        }
                                    )
                                }
                            },
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFFFEF2F2),
                        border = BorderStroke(0.6.dp, Color(0xFFFECACA))
                    ) {
                        Text(
                            text = "Android notifications are blocked for Lithoq — tap to allow reminder alerts.",
                            fontSize = 11.5.sp,
                            color = Color(0xFF991B1B),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }

                // Optional Android 12+ Exact Alarm permission prompt (non-blocking)
                if (!canExactAlarm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                            data = Uri.parse("package:${context.packageName}")
                                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                        }
                                    )
                                }
                            },
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFFFFFBEB),
                        border = BorderStroke(0.6.dp, Color(0xFFFDE68A))
                    ) {
                        Text(
                            text = "Alarms & reminders permission is off — tap to allow exact on-time delivery.",
                            fontSize = 11.5.sp,
                            color = Color(0xFF92400E),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }

                }
            }

        // Pinned Footer Action Bar
        val isValid = validationResult is ReminderValidationResult.Valid &&
            (repeatType != ReminderRepeatType.HOURLY || (intervalHoursInput.toIntOrNull() in 1..72))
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
                if (activeTarget.existingReminder != null && onDeleteReminder != null) {
                    OutlinedButton(
                        onClick = { onDeleteReminder(activeTarget) },
                        modifier = Modifier
                            .weight(0.75f)
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, Color(0xFFFECACA)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFDC2626))
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = "Remove",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Remove", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                    }
                }

                Button(
                    onClick = { onSaveReminder(activeTarget, currentSpec) },
                    enabled = isValid,
                    modifier = Modifier
                        .weight(1.3f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = primaryTeal,
                        disabledContainerColor = Color(0xFFCBD5E1)
                    )
                ) {
                    Text(
                        text = if (activeTarget.existingReminder != null) "Update Reminder" else "Save Reminder",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.5.sp
                    )
                }
            }
        }
            }
        }

    if (showDatePicker) {
        val currentTargetEpochMs = remember(onceDayOffset) {
            todayDate.plusDays(onceDayOffset.toLong())
                .atStartOfDay(ZoneId.of("UTC"))
                .toInstant()
                .toEpochMilli()
        }
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = currentTargetEpochMs,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                    val picked = Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneId.of("UTC")).toLocalDate()
                    if (picked.isBefore(todayDate)) return false
                    if (activeTarget.expiresAtMs > 0L) {
                        val expiryDate = Instant.ofEpochMilli(activeTarget.expiresAtMs).atZone(zoneId).toLocalDate()
                        if (picked.isAfter(expiryDate)) return false
                    }
                    return true
                }
            }
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { utcMs ->
                            val pickedDate = Instant.ofEpochMilli(utcMs).atZone(ZoneId.of("UTC")).toLocalDate()
                            val diff = (pickedDate.toEpochDay() - todayDate.toEpochDay()).toInt().coerceIn(0, 3650)
                            explicitOnceEpochMs = null
                            onceDayOffset = diff
                        }
                        showDatePicker = false
                    }
                ) {
                    Text("OK", color = primaryTeal, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text("Cancel", color = textSecondary)
                }
            }
        ) {
            app.platform.client.ui.screens.settings.components.SecureModalWindowEffect()
            DatePicker(state = datePickerState)
        }
    }
}
}

@Composable
private fun PickerFieldTile(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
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
