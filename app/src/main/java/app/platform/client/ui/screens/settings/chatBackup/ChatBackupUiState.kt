package app.platform.client.ui.screens.settings.chatBackup

import app.platform.client.core.crypto.vault.BackupStoragePreferences
import app.platform.client.core.crypto.vault.BackupStorageTarget
import app.platform.client.core.network.api.ChatBackupStatusResponse
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class ChatBackupViewMode {
    HUB,
    SETTINGS
}

enum class BackupScheduleOption(val wireValue: String, val label: String) {
    MANUAL("MANUAL", "Manual"),
    DAILY("DAILY", "Daily"),
    WEEKLY("WEEKLY", "Weekly"),
    CUSTOM("CUSTOM", "Custom");

    companion object {
        fun fromWire(value: String?): BackupScheduleOption {
            val clean = value?.trim()?.uppercase(Locale.ROOT)
            return entries.firstOrNull { it.wireValue == clean } ?: DAILY
        }
    }
}

enum class CustomScheduleUnit(val wireValue: String, val label: String, val shortSuffix: String) {
    HOURS("HOURS", "Hours", "h"),
    DAYS("DAYS", "Days", "d");

    companion object {
        fun fromWire(value: String?): CustomScheduleUnit {
            val clean = value?.trim()?.uppercase(Locale.ROOT)
            return entries.firstOrNull { it.wireValue == clean } ?: HOURS
        }
    }
}

enum class BackupDateRangeOption(
    val wireValue: String,
    val cloudLabel: String,
    val localLabel: String
) {
    ALL("ALL", "All", "All"),
    DAYS_30("DAYS_30", "30 days", "30 days"),
    DAYS_90("DAYS_90", "90 days", "90 days"),
    SINCE("SINCE", "Since...", "Custom");

    companion object {
        fun fromWire(value: String?): BackupDateRangeOption {
            val clean = value?.trim()?.uppercase(Locale.ROOT)
            return entries.firstOrNull { it.wireValue == clean } ?: ALL
        }
    }
}

enum class ChatBackupSheet {
    NONE,
    NOT_CONNECTED_ERROR,
    STORAGE_PICKER,
    TRANSFER_PROGRESS,
    SET_UNIFIED_PIN,
    VERIFY_EXISTING_PIN,
    RESTORE_PIN,
    CHANGE_PIN,
    NARROW_HISTORY_CONFIRM,
    DELETE_CONFIRM
}

enum class PendingBackupAction {
    UPLOAD,
    RESTORE
}

enum class BackupTransferDirection {
    UPLOAD,
    RESTORE
}

/**
 * UI state driving the flat 2-level ChatBackupScreen (Hub <-> Settings) and its bottom-to-top sheets.
 */
data class ChatBackupUiState(
    val viewMode: ChatBackupViewMode = ChatBackupViewMode.HUB,
    val activeSheet: ChatBackupSheet = ChatBackupSheet.NONE,
    val pendingBlockedAction: PendingBackupAction = PendingBackupAction.UPLOAD,
    val pinOpenedFromSettings: Boolean = false,
    val unifiedPinSavedLocally: Boolean = false,
    val scheduleOption: BackupScheduleOption = BackupScheduleOption.DAILY,
    val customIntervalInput: String = "12",
    val customIntervalUnit: CustomScheduleUnit = CustomScheduleUnit.HOURS,
    val wifiOnly: Boolean = true,
    val dateRangeOption: BackupDateRangeOption = BackupDateRangeOption.ALL,
    val sinceDateText: String = "2026-09-01",
    val localFromDateText: String = "2026-10-01",
    val localToDateText: String = "",
    val dateRangeError: String? = null,
    val pendingNarrowRangeOption: BackupDateRangeOption? = null,
    val pendingNarrowSinceDate: String? = null,
    val pendingNarrowWarningMessage: String? = null,
    val isProbingWebDav: Boolean = false,
    val syncMaskedDriveEmailHint: Boolean = false,
    val localChatsCount: Int = 0,
    val localMessagesCount: Int = 0,
    val estimatedPayloadBytes: Long = 0L,
    val transferDirection: BackupTransferDirection = BackupTransferDirection.UPLOAD,
    val transferPercent: Int = 0,
    val transferStageLabel: String = "Preparing encrypted archive...",
    val transferBytesCurrent: Long = 0L,
    val transferBytesTotal: Long = 0L,
    val currentPinInput: String = "",
    val newPinInput: String = "",
    val confirmNewPinInput: String = ""
) {
    fun scheduleSummary(target: BackupStorageTarget): String {
        if (target == BackupStorageTarget.LOCAL_FILE) return "Manual export only"
        if (scheduleOption == BackupScheduleOption.MANUAL) return "Manual"
        val wifiSuffix = if (wifiOnly) " • Wi-Fi only" else ""
        return when (scheduleOption) {
            BackupScheduleOption.DAILY -> "Daily$wifiSuffix"
            BackupScheduleOption.WEEKLY -> "Weekly$wifiSuffix"
            BackupScheduleOption.CUSTOM -> {
                val interval = customIntervalInput.toIntOrNull()?.coerceAtLeast(1) ?: 12
                "Every $interval${customIntervalUnit.shortSuffix}$wifiSuffix"
            }
            BackupScheduleOption.MANUAL -> "Manual"
        }
    }

    fun historySummary(target: BackupStorageTarget): String {
        val isLocal = target == BackupStorageTarget.LOCAL_FILE
        return when (dateRangeOption) {
            BackupDateRangeOption.ALL -> "All messages"
            BackupDateRangeOption.DAYS_30 -> "Last 30 days"
            BackupDateRangeOption.DAYS_90 -> "Last 90 days"
            BackupDateRangeOption.SINCE -> if (isLocal) {
                val from = localFromDateText.ifBlank { "Start" }
                val to = localToDateText.ifBlank { "Today" }
                "$from -> $to"
            } else {
                "Since ${sinceDateText.ifBlank { "selected date" }}"
            }
        }
    }
}

data class ChatBackupCallbacks(
    val onOpenSettings: () -> Unit,
    val onBackToHub: () -> Unit,
    val onTapUpload: () -> Unit,
    val onTapRestore: () -> Unit,
    val onOpenStoragePicker: () -> Unit,
    val onDismissSheet: () -> Unit,
    val onSelectTarget: (BackupStorageTarget) -> Unit,
    val onConnectGoogleDrive: (Boolean) -> Unit,
    val onDisconnectGoogleDrive: () -> Unit,
    val onWebDavUrlChanged: (String) -> Unit,
    val onWebDavUsernameChanged: (String) -> Unit,
    val onWebDavPasswordChanged: (String) -> Unit,
    val onSaveWebDavConfig: () -> Unit,
    val onSelectLocalTargetDirect: () -> Unit,
    val onSelectSchedule: (BackupScheduleOption) -> Unit,
    val onCustomIntervalChanged: (String) -> Unit,
    val onCustomUnitChanged: (CustomScheduleUnit) -> Unit,
    val onToggleWifiOnly: (Boolean) -> Unit,
    val onSelectDateRange: (BackupDateRangeOption) -> Unit,
    val onSinceDateChanged: (String) -> Unit,
    val onLocalFromDateChanged: (String) -> Unit,
    val onLocalToDateChanged: (String) -> Unit,
    val onTapUnifiedPinRow: () -> Unit,
    val onOpenDeleteConfirm: () -> Unit,
    val onPinInputChanged: (String) -> Unit,
    val onConfirmPinInputChanged: (String) -> Unit,
    val onRestorePinInputChanged: (String) -> Unit,
    val onCurrentPinInputChanged: (String) -> Unit,
    val onNewPinInputChanged: (String) -> Unit,
    val onConfirmNewPinInputChanged: (String) -> Unit,
    val onTogglePinVisibility: () -> Unit,
    val onSubmitSetUnifiedPin: () -> Unit,
    val onSubmitVerifyExistingPin: () -> Unit,
    val onSubmitRestorePin: () -> Unit,
    val onSubmitChangePin: () -> Unit,
    val onCancelTransfer: () -> Unit,
    val onConfirmDeleteCloudBackup: () -> Unit,
    val onConfirmNarrowDateRange: () -> Unit = {},
    val onCancelNarrowDateRange: () -> Unit = {},
    val onToggleSyncMaskedDriveEmail: (Boolean) -> Unit = {}
)

internal object ChatBackupFormatters {
    private val displayTimeFormatter = DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.getDefault())

    fun targetShortLabel(target: BackupStorageTarget): String = when (target) {
        BackupStorageTarget.GOOGLE_DRIVE_APPDATA -> "Google Drive"
        BackupStorageTarget.LOCAL_FILE -> "Local .lqb3"
        BackupStorageTarget.BYO_WEBDAV -> "WebDAV"
        BackupStorageTarget.POSTGRES_INLINE -> "Cloud Storage"
    }

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe == 0L -> "0 B"
            safe < 1024L -> "$safe B"
            safe < 1024L * 1024L -> String.format(Locale.US, "%.0f KB", safe / 1024.0)
            else -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
        }
    }

    fun formatTimestamp(isoTimestamp: String?): String {
        val clean = isoTimestamp?.trim()?.takeIf { it.isNotEmpty() } ?: return "Just now"
        return runCatching {
            Instant.parse(clean)
                .atZone(ZoneId.systemDefault())
                .format(displayTimeFormatter)
        }.getOrElse { clean }
    }

    fun isQuotaExceeded(attention: BackupStoragePreferences.BackupAttentionState?): Boolean =
        attention?.code == BackupStoragePreferences.CODE_DRIVE_QUOTA_EXCEEDED ||
            attention?.code == BackupStoragePreferences.CODE_WEBDAV_QUOTA_EXCEEDED

    fun isStorageConfiguredForAction(
        target: BackupStorageTarget,
        isDriveConnected: Boolean,
        webDavUrl: String,
        webDavUser: String,
        webDavPass: String
    ): Boolean = when (target) {
        BackupStorageTarget.GOOGLE_DRIVE_APPDATA -> isDriveConnected
        BackupStorageTarget.BYO_WEBDAV ->
            webDavUrl.trim().startsWith("https://", ignoreCase = true) &&
                webDavUser.isNotBlank() &&
                webDavPass.isNotBlank()
        BackupStorageTarget.LOCAL_FILE,
        BackupStorageTarget.POSTGRES_INLINE -> true
    }

    fun destinationDetailText(
        target: BackupStorageTarget,
        isDriveConnected: Boolean,
        webDavUrl: String,
        webDavUser: String,
        webDavPass: String,
        maskedDriveEmail: String? = null
    ): String = when (target) {
        BackupStorageTarget.GOOGLE_DRIVE_APPDATA -> if (isDriveConnected) {
            val cleanHint = maskedDriveEmail?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanHint != null) "Google Drive ($cleanHint)" else "Google Drive (Hidden App Folder)"
        } else {
            "Google Drive (Not connected)"
        }
        BackupStorageTarget.LOCAL_FILE -> "Local .lqb3 file on phone"
        BackupStorageTarget.BYO_WEBDAV -> {
            val configured = isStorageConfiguredForAction(target, isDriveConnected, webDavUrl, webDavUser, webDavPass)
            if (configured) "WebDAV Server (Connected)" else "WebDAV (Setup needed)"
        }
        BackupStorageTarget.POSTGRES_INLINE -> "Encrypted Cloud Storage"
    }

    fun hasActiveCloudBackup(status: ChatBackupStatusResponse?): Boolean =
        status?.configured == true && !status.shredded

    fun resolveRestoreTarget(
        selectedTarget: BackupStorageTarget,
        status: ChatBackupStatusResponse?
    ): BackupStorageTarget = if (hasActiveCloudBackup(status)) {
        BackupStorageTarget.fromWire(status?.storageProvider)
    } else {
        selectedTarget
    }
}
