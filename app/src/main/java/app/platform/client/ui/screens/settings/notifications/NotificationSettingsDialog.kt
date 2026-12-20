package app.platform.client.ui.screens.settings.notifications

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.NotificationsPaused
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.notifications.MuteDurationPreset
import app.platform.client.core.notifications.SseConnectionStatus
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dedicated Sovereign Notification Control Center Dialog.
 *
 * Houses:
 * 1. Master On/Off notification toggle + backend push token sync state
 * 2. Timed & Indefinite Mute/Unmute scheduler (1h / 4h / 8h / 12h / 24h / Forever + custom hours)
 * 3. Zero-Knowledge tray preview, Sound, Message Wakeups & Security Alerts
 * 4. Persistent Real-Time SSE stream toggle, health diagnostics, and Test Alert launcher
 */
@Composable
fun NotificationSettingsDialog(
    state: NotificationSettingsUiState,
    appLockEnabled: Boolean = false,
    onDismiss: () -> Unit,
    onToggleNotifications: (Boolean) -> Unit,
    onSelectMutePreset: (Int) -> Unit,
    onCustomMuteHoursChanged: (String) -> Unit,
    onApplyMute: () -> Unit,
    onUnmute: () -> Unit,
    onToggleBlindPreview: (Boolean) -> Unit,
    onToggleChatNotifications: (Boolean) -> Unit,
    onToggleHideMessageContent: (Boolean) -> Unit,
    onToggleSoundAndVibration: (Boolean) -> Unit,
    onToggleMessageWakeups: (Boolean) -> Unit,
    onToggleSecurityAlerts: (Boolean) -> Unit,
    onToggleRealtimeSse: (Boolean) -> Unit,
    onRequestOsPermission: () -> Unit,
    onRequestFullScreenIntentPermission: () -> Unit = {},
    onSendTestAlert: () -> Unit,
    onReconnectStream: () -> Unit,
    onRefreshCountdown: () -> Unit
) {
    val canopyBg = Color(0xFFEFF7F9)
    val cardWhite = Color(0xFFFFFFFF)
    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val borderLight = Color(0xFFE2E8F0)
    val emeraldActive = Color(0xFF059669)
    val emeraldBg = Color(0xFFECFDF5)
    val amberWarning = Color(0xFFD97706)
    val amberBg = Color(0xFFFFFBEB)
    val crimsonRed = Color(0xFFDC2626)
    val crimsonBg = Color(0xFFFEF2F2)

    LaunchedEffect(state.showDialog, state.isMuted) {
        if (!state.showDialog || !state.isMuted) return@LaunchedEffect
        while (true) {
            delay(30_000L)
            onRefreshCountdown()
        }
    }

    val headerIcon = when {
        !state.notificationsEnabled -> Icons.Default.NotificationsOff
        state.isMuted -> Icons.Default.NotificationsPaused
        else -> Icons.Default.NotificationsActive
    }
    val headerAccent = when {
        !state.notificationsEnabled -> crimsonRed
        state.isMuted -> amberWarning
        else -> emeraldActive
    }
    val headerAccentBg = when {
        !state.notificationsEnabled -> crimsonBg
        state.isMuted -> amberBg
        else -> emeraldBg
    }

    SettingsBottomSheet(
        isOpen = state.showDialog,
        onDismiss = onDismiss,
        title = "Notifications & Wakeup",
        icon = headerIcon,
        iconTint = headerAccent,
        iconBgColor = headerAccentBg,
        containerColor = cardWhite,
        headerBackgroundColor = canopyBg,
        dividerColor = borderLight,
        closeBgColor = cardWhite,
        closeTint = textSecondary,
        headerBadgeText = when {
            !state.notificationsEnabled -> "DISABLED"
            state.isMuted -> state.remainingMuteText.uppercase()
            else -> "ACTIVE • ${state.sseStatus.label.uppercase()}"
        },
        headerBadgeBg = headerAccentBg,
        headerBadgeTextColor = headerAccent,
        footerContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss) {
                    Text("Done", color = primaryTeal, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }
        }
    ) {
                    // Android 13+ OS Permission Callout (only shown if missing)
                    if (!state.osPermissionGranted) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.NotificationsOff,
                                contentDescription = null,
                                tint = crimsonRed,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Android OS Permission Required",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = crimsonRed
                                )
                                Text(
                                    text = "Grant POST_NOTIFICATIONS so Lithoq can alert you when wakeups arrive.",
                                    fontSize = 11.5.sp,
                                    color = textPrimary,
                                    lineHeight = 15.sp
                                )
                            }
                            Button(
                                onClick = onRequestOsPermission,
                                colors = ButtonDefaults.buttonColors(containerColor = crimsonRed),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                    horizontal = 10.dp,
                                    vertical = 6.dp
                                )
                            ) {
                                Text("Allow", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    // Android 14+ USE_FULL_SCREEN_INTENT Callout (required for lockscreen incoming call UI)
                    if (state.osPermissionGranted && !state.fullScreenCallIntentGranted) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.NotificationsActive,
                                contentDescription = null,
                                tint = amberWarning,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Lockscreen Call Alerts Disabled",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = amberWarning
                                )
                                Text(
                                    text = "Enable full-screen call intents so incoming encrypted calls wake your lockscreen.",
                                    fontSize = 11.5.sp,
                                    color = textPrimary,
                                    lineHeight = 15.sp
                                )
                            }
                            Button(
                                onClick = onRequestFullScreenIntentPermission,
                                colors = ButtonDefaults.buttonColors(containerColor = amberWarning),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                    horizontal = 10.dp,
                                    vertical = 6.dp
                                )
                            ) {
                                Text("Enable", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    // 1. Master On / Off Control
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Notifications",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = textPrimary
                            )
                            Text(
                                text = if (state.notificationsEnabled) {
                                    "On — device push token registered & wakeup alerts active"
                                } else {
                                    "Off — push token deactivated & tray alerts silenced"
                                },
                                fontSize = 12.sp,
                                color = textSecondary,
                                lineHeight = 16.sp
                            )
                        }
                        Switch(
                            checked = state.notificationsEnabled,
                            onCheckedChange = onToggleNotifications,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = primaryTeal,
                                uncheckedThumbColor = Color.White,
                                uncheckedTrackColor = Color(0xFFCBD5E1)
                            )
                        )
                    }

                    // 2. Mute / Unmute Schedule (Time in Hours)
                    val controlsEnabled = state.notificationsEnabled
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .alpha(if (controlsEnabled) 1f else 0.55f),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Schedule,
                                contentDescription = null,
                                tint = primaryTeal,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "MUTE / UNMUTE BY HOURS",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.7.sp,
                                color = textSecondary
                            )
                        }

                        if (state.isMuted) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.NotificationsPaused,
                                    contentDescription = null,
                                    tint = amberWarning,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = state.remainingMuteText,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF92400E)
                                    )
                                    Text(
                                        text = "Critical security & remote-wipe processing stays active silently.",
                                        fontSize = 11.sp,
                                        color = Color(0xFF92400E).copy(alpha = 0.85f)
                                    )
                                }
                                Button(
                                    onClick = onUnmute,
                                    enabled = controlsEnabled,
                                    colors = ButtonDefaults.buttonColors(containerColor = amberWarning),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                        horizontal = 12.dp,
                                        vertical = 6.dp
                                    )
                                ) {
                                    Text("Unmute", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }

                        // Two symmetric 3-preset rows (1h, 4h, 8h / 12h, 24h, Forever)
                        val presets = MuteDurationPreset.entries
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            presets.chunked(3).forEach { rowPresets ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    rowPresets.forEach { preset ->
                                        val isSelected = state.customMuteHoursInput.isBlank() &&
                                            state.selectedMuteHours == preset.hours
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (isSelected) primaryTeal else Color(0xFFF1F5F9))
                                                .clickable(enabled = controlsEnabled) {
                                                    onSelectMutePreset(preset.hours)
                                                }
                                                .padding(vertical = 9.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = preset.label,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (isSelected) Color.White else textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = state.customMuteHoursInput,
                                onValueChange = onCustomMuteHoursChanged,
                                modifier = Modifier.weight(1f),
                                enabled = controlsEnabled,
                                singleLine = true,
                                label = { Text("Custom hours (1–720)", fontSize = 11.5.sp) },
                                placeholder = { Text("e.g. 6") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                shape = RoundedCornerShape(12.dp)
                            )
                            Button(
                                onClick = onApplyMute,
                                enabled = controlsEnabled,
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = primaryTeal),
                                modifier = app.platform.client.ui.theme.lithoqMinHeight(
                                    app.platform.client.ui.theme.LithoqMetrics.buttonMinHeight
                                )
                            ) {
                                val customParsed = state.customMuteHoursInput.trim().toIntOrNull()
                                val effectiveHours = customParsed ?: state.selectedMuteHours
                                Text(
                                    text = if (effectiveHours <= 0) "Mute Forever" else "Mute ${effectiveHours}h",
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // 3. Zero-Knowledge Channels & Behavior
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .alpha(if (controlsEnabled) 1f else 0.55f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "PRIVACY & ALERT CHANNELS",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.7.sp,
                            color = textSecondary,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )

                        NotificationSwitchRow(
                            icon = Icons.AutoMirrored.Filled.Chat,
                            title = "Chat Notifications",
                            subtitle = "Show new message alerts with Reply & Mark as Read",
                            checked = state.chatNotificationsEnabled,
                            enabled = controlsEnabled,
                            accentColor = primaryTeal,
                            onCheckedChange = onToggleChatNotifications
                        )

                        NotificationSwitchRow(
                            icon = Icons.Default.VisibilityOff,
                            title = "Hide Message Content",
                            subtitle = "Notify on incoming messages without showing message text",
                            checked = state.hideMessageContent,
                            enabled = controlsEnabled && state.chatNotificationsEnabled,
                            accentColor = primaryTeal,
                            onCheckedChange = onToggleHideMessageContent
                        )

                        NotificationSwitchRow(
                            icon = Icons.Default.VisibilityOff,
                            title = "Zero-Knowledge Blind Previews",
                            subtitle = if (appLockEnabled) {
                                "Enforced by App Lock — lock-screen senders, previews & caller names remain hidden"
                            } else {
                                "Hide sender names & message previews on lock screen"
                            },
                            checked = state.blindWakeupPreviewOnly || appLockEnabled,
                            enabled = controlsEnabled && !appLockEnabled,
                            accentColor = primaryTeal,
                            onCheckedChange = onToggleBlindPreview
                        )

                        NotificationSwitchRow(
                            icon = if (state.soundAndVibrationEnabled) Icons.Default.VolumeUp else Icons.Default.VolumeOff,
                            title = "Sound & Haptic Chime",
                            subtitle = "Audible alert and vibration for unmuted notifications",
                            checked = state.soundAndVibrationEnabled,
                            enabled = controlsEnabled,
                            accentColor = primaryTeal,
                            onCheckedChange = onToggleSoundAndVibration
                        )

                        NotificationSwitchRow(
                            icon = Icons.Default.Notifications,
                            title = "Message Wakeup Alerts",
                            subtitle = "Notify on incoming encrypted dead-drop envelopes",
                            checked = state.messageWakeupsEnabled,
                            enabled = controlsEnabled,
                            accentColor = primaryTeal,
                            onCheckedChange = onToggleMessageWakeups
                        )

                        NotificationSwitchRow(
                            icon = Icons.Default.Security,
                            title = "Security & Session Alerts",
                            subtitle = "Device link approvals, revocations & panic lock notices",
                            checked = state.securityAlertsEnabled,
                            enabled = controlsEnabled,
                            accentColor = emeraldActive,
                            onCheckedChange = onToggleSecurityAlerts
                        )

                        NotificationSwitchRow(
                            icon = Icons.Default.Sync,
                            title = "Real-Time SSE Wakeup Stream",
                            subtitle = "Keep encrypted /api/v1/notifications/stream channel live",
                            checked = state.realtimeSseEnabled,
                            enabled = controlsEnabled,
                            accentColor = primaryTeal,
                            onCheckedChange = onToggleRealtimeSse
                        )
                    }

                    // 4. Live SSE Diagnostics, Token Sync & Test Actions
                    val sseBadgeColor = when (state.sseStatus) {
                        SseConnectionStatus.CONNECTED -> emeraldActive
                        SseConnectionStatus.CONNECTING -> primaryTeal
                        SseConnectionStatus.PAUSED, SseConnectionStatus.IDLE -> textSecondary
                        SseConnectionStatus.ERROR -> crimsonRed
                    }
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "REAL-TIME CHANNEL HEALTH",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.7.sp,
                                color = textSecondary
                            )
                            Text(
                                text = state.sseStatus.label.uppercase(),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = sseBadgeColor
                            )
                        }

                        Text(
                            text = buildString {
                                append("Push Token: ")
                                append(state.registeredPushTokenPreview ?: "Not registered")
                                if (state.lastPushSyncEpochMs > 0L) {
                                    append(" • Synced ${formatShortTime(state.lastPushSyncEpochMs)}")
                                }
                            },
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            color = textSecondary
                        )

                        state.sseLastError?.let { err ->
                            Text(
                                text = "Last notice: $err",
                                fontSize = 11.5.sp,
                                color = amberWarning
                            )
                        }

                        if (state.recentFeed.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                state.recentFeed.take(3).forEach { entry ->
                                    Text(
                                        text = "${formatShortTime(entry.timestampEpochMs)} • ${entry.eventType}: ${entry.summary}",
                                        fontSize = 11.sp,
                                        color = textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        state.dialogStatusNotice?.let { notice ->
                            Text(
                                text = notice,
                                fontSize = 11.5.sp,
                                color = primaryTeal,
                                fontWeight = FontWeight.Medium
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onSendTestAlert,
                                enabled = state.notificationsEnabled,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Notifications,
                                    contentDescription = null,
                                    tint = primaryTeal,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Test Alert", fontSize = 12.sp, color = primaryTeal)
                            }

                            OutlinedButton(
                                onClick = onReconnectStream,
                                enabled = state.notificationsEnabled,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Sync,
                                    contentDescription = null,
                                    tint = primaryTeal,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Sync & Stream", fontSize = 12.sp, color = primaryTeal)
                            }
                        }
                    }
                }
            }

@Composable
private fun NotificationSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    accentColor: Color,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accentColor,
            modifier = Modifier.size(18.dp)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF0F172A)
            )
            Text(
                text = subtitle,
                fontSize = 11.5.sp,
                color = Color(0xFF64748B),
                lineHeight = 15.sp
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = accentColor,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = Color(0xFFCBD5E1)
            )
        )
    }
}

private fun formatShortTime(epochMs: Long): String {
    return try {
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(epochMs))
    } catch (_: Exception) {
        "--:--"
    }
}
