package app.platform.client.ui.screens.settings.notifications

import app.platform.client.core.notifications.NotificationFeedEntry
import app.platform.client.core.notifications.NotificationPreferences
import app.platform.client.core.notifications.SseConnectionStatus

/**
 * UI State driving the dedicated Notification Control Center inside Settings.
 */
data class NotificationSettingsUiState(
    val showDialog: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val mutedUntilEpochMs: Long = 0L,
    val isMuted: Boolean = false,
    val isMutedIndefinitely: Boolean = false,
    val remainingMuteText: String = "Not muted",
    val selectedMuteHours: Int = 8,
    val customMuteHoursInput: String = "",
    val blindWakeupPreviewOnly: Boolean = true,
    val messageWakeupsEnabled: Boolean = true,
    val chatNotificationsEnabled: Boolean = true,
    val hideMessageContent: Boolean = false,
    val securityAlertsEnabled: Boolean = true,
    val realtimeSseEnabled: Boolean = true,
    val soundAndVibrationEnabled: Boolean = true,
    val osPermissionGranted: Boolean = true,
    val fullScreenCallIntentGranted: Boolean = true,
    val sseStatus: SseConnectionStatus = SseConnectionStatus.IDLE,
    val sseLastError: String? = null,
    val registeredPushTokenPreview: String? = null,
    val lastPushSyncEpochMs: Long = 0L,
    val recentFeed: List<NotificationFeedEntry> = emptyList(),
    val dialogStatusNotice: String? = null
) {
    fun settingsSummarySubtitle(): String = when {
        !notificationsEnabled -> "All notifications turned off"
        !osPermissionGranted -> "OS permission required — tap to enable notifications"
        !fullScreenCallIntentGranted -> "Enable lockscreen full-screen incoming call alerts"
        isMuted -> remainingMuteText
        else -> {
            val privacyMode = if (blindWakeupPreviewOnly) "Zero-knowledge tray" else "Detailed alerts"
            "$privacyMode • ${sseStatus.label}"
        }
    }

    fun settingsBadgeLabel(): String = when {
        !notificationsEnabled -> "Off"
        !osPermissionGranted -> "Grant"
        !fullScreenCallIntentGranted -> "Calls"
        isMutedIndefinitely -> "Muted"
        isMuted -> "Muted ${selectedMuteHours.coerceAtLeast(1)}h"
        else -> "Active"
    }

    companion object {
        fun fromCore(
            prefs: NotificationPreferences,
            osPermissionGranted: Boolean,
            fullScreenCallIntentGranted: Boolean = true,
            sseStatus: SseConnectionStatus,
            sseLastError: String?,
            recentFeed: List<NotificationFeedEntry>,
            currentDialogState: NotificationSettingsUiState = NotificationSettingsUiState()
        ): NotificationSettingsUiState {
            val mutedNow = prefs.isMutedNow()
            val tokenPreview = prefs.registeredPushToken?.let { token ->
                if (token.length <= 22) token else "${token.take(14)}…${token.takeLast(6)}"
            }
            return currentDialogState.copy(
                notificationsEnabled = prefs.notificationsEnabled,
                mutedUntilEpochMs = prefs.mutedUntilEpochMs,
                isMuted = mutedNow,
                isMutedIndefinitely = prefs.isMutedIndefinitely(),
                remainingMuteText = prefs.formatRemainingMute(),
                selectedMuteHours = prefs.lastMuteHours,
                blindWakeupPreviewOnly = prefs.blindWakeupPreviewOnly,
                messageWakeupsEnabled = prefs.messageWakeupsEnabled,
                chatNotificationsEnabled = prefs.chatNotificationsEnabled,
                hideMessageContent = prefs.hideMessageContent,
                securityAlertsEnabled = prefs.securityAlertsEnabled,
                realtimeSseEnabled = prefs.realtimeSseEnabled,
                soundAndVibrationEnabled = prefs.soundAndVibrationEnabled,
                osPermissionGranted = osPermissionGranted,
                fullScreenCallIntentGranted = fullScreenCallIntentGranted,
                sseStatus = sseStatus,
                sseLastError = sseLastError,
                registeredPushTokenPreview = tokenPreview,
                lastPushSyncEpochMs = prefs.lastPushSyncEpochMs,
                recentFeed = recentFeed
            )
        }
    }
}
