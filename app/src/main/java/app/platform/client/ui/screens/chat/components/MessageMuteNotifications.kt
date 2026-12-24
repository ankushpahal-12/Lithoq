package app.platform.client.ui.screens.chat.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AlternateEmail
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.notifications.ChatNotificationSettingsManager
import app.platform.client.core.notifications.NotificationPreferencesManager
import app.platform.client.ui.screens.settings.components.SettingsStickyTopBar
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth
import kotlinx.coroutines.delay

private data class ChatMuteOption(
    val hours: Int,
    val title: String,
    val subtitle: String
)

private val CHAT_MUTE_OPTIONS = listOf(
    ChatMuteOption(8, "8 hours", "Resume chat alerts automatically after 8 hours"),
    ChatMuteOption(24, "24 hours", "Silence notifications for 1 full day"),
    ChatMuteOption(168, "1 week", "Silence notifications for 7 days"),
    ChatMuteOption(-1, "Always", "Mute until you manually turn alerts back on")
)

/**
 * Dedicated Right-to-Left Chat Notifications Screen.
 *
 * Scoped strictly to notification preferences for a single conversation:
 * - Mute notifications toggle & duration selector (8h, 24h, 1 week, Always)
 * - Snapchat-style Hide Message Content toggle (notifies without displaying message text)
 * - Per-chat Sound & Vibration toggle
 */
@Composable
fun MessageMuteNotificationsScreen(
    isOpen: Boolean,
    conversationId: String,
    chatName: String,
    chatSubtitle: String = "",
    isGroup: Boolean = conversationId.startsWith("group_") ||
        conversationId.startsWith("demo_group_") ||
        conversationId.startsWith("demo_grp"),
    onClose: () -> Unit,
    onMuteStateChanged: (Boolean) -> Unit = {}
) {
    BackHandler(enabled = isOpen) {
        onClose()
    }

    AnimatedVisibility(
        visible = isOpen && conversationId.isNotBlank(),
        enter = LithoqMotion.overlayPushEnter(),
        exit = LithoqMotion.overlayPopExit()
    ) {
        val context = LocalContext.current
        val bgScreen = Color(0xFFF8FAFC)
        val cardWhite = Color(0xFFFFFFFF)
        val primaryTeal = Color(0xFF1E758C)
        val tealSoft = Color(0xFFE6F4F8)
        val textPrimary = Color(0xFF0F172A)
        val textSecondary = Color(0xFF64748B)
        val borderLight = Color(0xFFE2E8F0)
        val amberWarning = Color(0xFFD97706)
        val amberBg = Color(0xFFFFFBEB)
        val emeraldActive = Color(0xFF059669)
        val emeraldBg = Color(0xFFECFDF5)

        var config by remember(conversationId) {
            mutableStateOf(ChatNotificationSettingsManager.getConfig(context, conversationId))
        }
        var selectedMuteHours by remember(conversationId) { mutableIntStateOf(8) }
        val globalPrefs by NotificationPreferencesManager.observePreferences(context).collectAsState()

        LaunchedEffect(isOpen, conversationId) {
            if (isOpen && conversationId.isNotBlank()) {
                config = ChatNotificationSettingsManager.getConfig(context, conversationId)
                selectedMuteHours = when {
                    !config.isEffectivelyMuted() -> 8
                    config.mutedUntilEpochMs == Long.MAX_VALUE -> -1
                    else -> {
                        val remHours = ((config.mutedUntilEpochMs - System.currentTimeMillis()) / 3_600_000L).toInt()
                        when {
                            remHours > 36 -> 168
                            remHours > 12 -> 24
                            else -> 8
                        }
                    }
                }
            }
        }

        LaunchedEffect(isOpen, config.isMuted, config.mutedUntilEpochMs) {
            if (!isOpen || !config.isEffectivelyMuted()) return@LaunchedEffect
            while (true) {
                delay(30_000L)
                config = ChatNotificationSettingsManager.getConfig(context, conversationId)
            }
        }

        val isMuted = config.isEffectivelyMuted()
        val metrics = LithoqMetrics

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(bgScreen)
        ) {
            SettingsStickyTopBar(
                title = "Chat Notifications",
                subtitle = chatName.ifBlank { chatSubtitle },
                onBackClick = onClose
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Column(
                    modifier = Modifier
                        .responsiveMaxWidth(metrics.maxFormWidth)
                        .padding(horizontal = metrics.screenPaddingH, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    if (!globalPrefs.notificationsEnabled || !globalPrefs.chatNotificationsEnabled || globalPrefs.isMutedNow()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = amberBg,
                            border = BorderStroke(1.dp, amberWarning.copy(alpha = 0.35f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.NotificationsOff,
                                    contentDescription = null,
                                    tint = amberWarning,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = when {
                                        !globalPrefs.notificationsEnabled -> "Global notifications are turned off in main Settings."
                                        !globalPrefs.chatNotificationsEnabled -> "Chat Notifications are paused in main Settings."
                                        else -> "Global mute active (${globalPrefs.formatRemainingMute()})."
                                    },
                                    fontSize = 12.sp,
                                    color = textPrimary,
                                    lineHeight = 16.sp
                                )
                            }
                        }
                    }

                    // 1. Mute Notifications Card
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = cardWhite,
                        border = BorderStroke(1.dp, borderLight)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (isMuted) amberBg else emeraldBg),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (isMuted) Icons.Default.NotificationsOff else Icons.Default.NotificationsActive,
                                        contentDescription = null,
                                        tint = if (isMuted) amberWarning else emeraldActive,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Mute notifications",
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = textPrimary
                                    )
                                    Text(
                                        text = config.formatMuteStatus(),
                                        fontSize = 12.sp,
                                        color = if (isMuted) amberWarning else textSecondary
                                    )
                                }
                                Switch(
                                    checked = isMuted,
                                    onCheckedChange = { shouldMute ->
                                        config = if (shouldMute) {
                                            ChatNotificationSettingsManager.setMutedForHours(
                                                context,
                                                conversationId,
                                                selectedMuteHours
                                            )
                                        } else {
                                            ChatNotificationSettingsManager.unmuteChat(context, conversationId)
                                        }
                                        onMuteStateChanged(config.isEffectivelyMuted())
                                    },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Color.White,
                                        checkedTrackColor = primaryTeal
                                    )
                                )
                            }

                            HorizontalDivider(color = borderLight.copy(alpha = 0.7f))

                            Text(
                                text = "MUTE DURATION",
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.7.sp,
                                color = textSecondary
                            )

                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                CHAT_MUTE_OPTIONS.forEach { option ->
                                    val isOptionSelected = isMuted && selectedMuteHours == option.hours
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable {
                                                selectedMuteHours = option.hours
                                                config = ChatNotificationSettingsManager.setMutedForHours(
                                                    context,
                                                    conversationId,
                                                    option.hours
                                                )
                                                onMuteStateChanged(config.isEffectivelyMuted())
                                            },
                                        shape = RoundedCornerShape(12.dp),
                                        color = if (isOptionSelected) tealSoft else Color(0xFFF8FAFC),
                                        border = BorderStroke(
                                            1.dp,
                                            if (isOptionSelected) primaryTeal else borderLight
                                        )
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Schedule,
                                                contentDescription = null,
                                                tint = if (isOptionSelected) primaryTeal else textSecondary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = option.title,
                                                    fontSize = 13.5.sp,
                                                    fontWeight = if (isOptionSelected) FontWeight.Bold else FontWeight.Medium,
                                                    color = textPrimary
                                                )
                                                Text(
                                                    text = option.subtitle,
                                                    fontSize = 11.5.sp,
                                                    color = textSecondary
                                                )
                                            }
                                            if (isOptionSelected) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(22.dp)
                                                        .clip(CircleShape)
                                                        .background(primaryTeal),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Check,
                                                        contentDescription = null,
                                                        tint = Color.White,
                                                        modifier = Modifier.size(14.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (isGroup) {
                                HorizontalDivider(color = borderLight.copy(alpha = 0.7f))

                                ChatNotificationToggleRow(
                                    icon = Icons.Default.AlternateEmail,
                                    title = "Notify on @mentions",
                                    subtitle = if (config.notifyOnMentions) {
                                        "Alert even while muted when @you, @admins, @owner, or @everyone is mentioned"
                                    } else {
                                        "Silence @mention alerts too while this group is muted"
                                    },
                                    checked = config.notifyOnMentions,
                                    accentColor = primaryTeal,
                                    textPrimary = textPrimary,
                                    textSecondary = textSecondary,
                                    onCheckedChange = { allow ->
                                        config = ChatNotificationSettingsManager.setNotifyOnMentions(
                                            context,
                                            conversationId,
                                            allow
                                        )
                                    }
                                )
                            }
                        }
                    }

                    // 2. Chat Notification Privacy & Sound Controls
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .alpha(if (isMuted) 0.65f else 1f),
                        shape = RoundedCornerShape(16.dp),
                        color = cardWhite,
                        border = BorderStroke(1.dp, borderLight)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "CHAT NOTIFICATION DISPLAY",
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.7.sp,
                                color = textSecondary,
                                modifier = Modifier.padding(vertical = 4.dp)
                            )

                            ChatNotificationToggleRow(
                                icon = Icons.Default.VisibilityOff,
                                title = "Hide message content",
                                subtitle = "Show chat notification when a message arrives without revealing message text",
                                checked = config.hideMessageContent,
                                accentColor = primaryTeal,
                                textPrimary = textPrimary,
                                textSecondary = textSecondary,
                                onCheckedChange = { hide ->
                                    config = ChatNotificationSettingsManager.setHideMessageContent(
                                        context,
                                        conversationId,
                                        hide
                                    )
                                }
                            )

                            HorizontalDivider(color = borderLight.copy(alpha = 0.7f))

                            ChatNotificationToggleRow(
                                icon = if (config.soundEnabled) Icons.Default.VolumeUp else Icons.Default.VolumeOff,
                                title = "Sound & vibration",
                                subtitle = "Play notification tone and vibrate when unmuted",
                                checked = config.soundEnabled,
                                accentColor = primaryTeal,
                                textPrimary = textPrimary,
                                textSecondary = textSecondary,
                                onCheckedChange = { sound ->
                                    config = ChatNotificationSettingsManager.setSoundEnabled(
                                        context,
                                        conversationId,
                                        sound
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatNotificationToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    accentColor: Color,
    textPrimary: Color,
    textSecondary: Color,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accentColor,
            modifier = Modifier.size(20.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = textPrimary
            )
            Text(
                text = subtitle,
                fontSize = 11.5.sp,
                color = textSecondary,
                lineHeight = 15.sp
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = accentColor
            )
        )
    }
}
