package app.platform.client.ui.screens.settings.chatBackup

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import app.platform.client.ui.screens.settings.SettingsUiState
import app.platform.client.ui.screens.settings.chatBackup.sheets.BackupNotConnectedSheet
import app.platform.client.ui.screens.settings.chatBackup.sheets.BackupProgressSheet
import app.platform.client.ui.screens.settings.chatBackup.sheets.ChangeBackupPinSheet
import app.platform.client.ui.screens.settings.chatBackup.sheets.DeleteCloudBackupSheet
import app.platform.client.ui.screens.settings.chatBackup.sheets.NarrowHistoryConfirmSheet
import app.platform.client.ui.screens.settings.chatBackup.sheets.RestoreBackupPinSheet
import app.platform.client.ui.screens.settings.chatBackup.sheets.SetUnifiedBackupPinSheet
import app.platform.client.ui.screens.settings.chatBackup.sheets.StorageConnectPickerSheet
import app.platform.client.ui.screens.settings.chatBackup.sheets.VerifyExistingBackupPinSheet
import app.platform.client.ui.screens.settings.components.SettingsStickyTopBar
import app.platform.client.ui.theme.LithoqMotion

/**
 * Full dedicated Chat Backup screen with 2-level navigation:
 * - HUB: Flat Backup Status overview + 4 clean action tiles
 * - SETTINGS: Flat Backup Settings (destination, schedule, date range, unified PIN & delete)
 */
@Composable
fun ChatBackupScreen(
    uiState: SettingsUiState,
    callbacks: ChatBackupCallbacks,
    onBackToEncryption: () -> Unit
) {
    val chatBackup = uiState.chatBackup
    val isBusy = uiState.isUploadingChatBackup || uiState.isDownloadingChatBackup || uiState.isShreddingChatBackup

    val handleBack = {
        when {
            chatBackup.activeSheet == ChatBackupSheet.TRANSFER_PROGRESS || isBusy -> Unit
            chatBackup.activeSheet != ChatBackupSheet.NONE -> callbacks.onDismissSheet()
            chatBackup.viewMode == ChatBackupViewMode.SETTINGS -> callbacks.onBackToHub()
            else -> onBackToEncryption()
        }
    }

    BackHandler(onBack = handleBack)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
    ) {
        SettingsStickyTopBar(
            title = if (chatBackup.viewMode == ChatBackupViewMode.SETTINGS) "Backup settings" else "Chat backup",
            subtitle = if (chatBackup.viewMode == ChatBackupViewMode.SETTINGS) {
                "Schedule, storage & PIN"
            } else {
                "End-to-end encrypted backups"
            },
            onBackClick = handleBack
        )

        AnimatedContent(
            targetState = chatBackup.viewMode,
            transitionSpec = {
                LithoqMotion.sharedAxisX(isForward = targetState == ChatBackupViewMode.SETTINGS)
            },
            label = "ChatBackupSubView"
        ) { mode ->
            when (mode) {
                ChatBackupViewMode.HUB -> ChatBackupHubContent(
                    uiState = uiState,
                    callbacks = callbacks
                )
                ChatBackupViewMode.SETTINGS -> ChatBackupSettingsContent(
                    uiState = uiState,
                    callbacks = callbacks
                )
            }
        }
    }

    // Focused Bottom-to-Up Modal Sheets
    BackupNotConnectedSheet(
        isOpen = chatBackup.activeSheet == ChatBackupSheet.NOT_CONNECTED_ERROR,
        blockedAction = chatBackup.pendingBlockedAction,
        selectedTarget = uiState.selectedBackupStorageTarget,
        onConnectGoogleDrive = { callbacks.onConnectGoogleDrive(false) },
        onUseLocalFile = callbacks.onSelectLocalTargetDirect,
        onOpenSettings = {
            callbacks.onDismissSheet()
            callbacks.onOpenSettings()
        },
        onDismiss = callbacks.onDismissSheet
    )

    StorageConnectPickerSheet(
        isOpen = chatBackup.activeSheet == ChatBackupSheet.STORAGE_PICKER,
        uiState = uiState,
        callbacks = callbacks
    )

    BackupProgressSheet(
        isOpen = chatBackup.activeSheet == ChatBackupSheet.TRANSFER_PROGRESS ||
            uiState.isUploadingChatBackup ||
            uiState.isDownloadingChatBackup,
        uiState = uiState,
        onCancel = callbacks.onCancelTransfer
    )

    SetUnifiedBackupPinSheet(
        isOpen = chatBackup.activeSheet == ChatBackupSheet.SET_UNIFIED_PIN,
        uiState = uiState,
        callbacks = callbacks
    )

    VerifyExistingBackupPinSheet(
        isOpen = chatBackup.activeSheet == ChatBackupSheet.VERIFY_EXISTING_PIN,
        uiState = uiState,
        callbacks = callbacks
    )

    RestoreBackupPinSheet(
        isOpen = chatBackup.activeSheet == ChatBackupSheet.RESTORE_PIN,
        uiState = uiState,
        callbacks = callbacks
    )

    ChangeBackupPinSheet(
        isOpen = chatBackup.activeSheet == ChatBackupSheet.CHANGE_PIN,
        uiState = uiState,
        callbacks = callbacks
    )

    NarrowHistoryConfirmSheet(
        isOpen = chatBackup.activeSheet == ChatBackupSheet.NARROW_HISTORY_CONFIRM,
        warningMessage = chatBackup.pendingNarrowWarningMessage
            ?: "This will replace a larger cloud history backup with a narrower snapshot on next upload.",
        onConfirmNarrow = callbacks.onConfirmNarrowDateRange,
        onKeepCurrent = callbacks.onCancelNarrowDateRange
    )

    DeleteCloudBackupSheet(
        isOpen = chatBackup.activeSheet == ChatBackupSheet.DELETE_CONFIRM,
        isShredding = uiState.isShreddingChatBackup,
        error = uiState.chatBackupError,
        onConfirmDelete = callbacks.onConfirmDeleteCloudBackup,
        onDismiss = callbacks.onDismissSheet
    )
}
