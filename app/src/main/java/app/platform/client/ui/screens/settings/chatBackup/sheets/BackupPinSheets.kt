package app.platform.client.ui.screens.settings.chatBackup.sheets

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.crypto.vault.BackupStorageTarget
import app.platform.client.ui.screens.settings.SettingsUiState
import app.platform.client.ui.screens.settings.chatBackup.ChatBackupCallbacks
import app.platform.client.ui.screens.settings.chatBackup.ChatBackupFormatters
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.screens.settings.components.SettingsCalloutBanner
import app.platform.client.ui.theme.LithoqMetrics

@Composable
fun SetUnifiedBackupPinSheet(
    isOpen: Boolean,
    uiState: SettingsUiState,
    callbacks: ChatBackupCallbacks
) {
    val chatBackup = uiState.chatBackup
    val isBusy = uiState.isUploadingChatBackup || uiState.isDownloadingChatBackup
    val primaryTeal = Color(0xFF1E758C)
    val submitLabel = if (chatBackup.pinOpenedFromSettings) {
        "Save Unified Backup PIN"
    } else {
        "Set PIN & Start Backup"
    }

    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = callbacks.onDismissSheet,
        title = "Set your 6-digit Backup PIN",
        subtitle = "One unified PIN across Chat Backup & Recovery Vault",
        icon = Icons.Default.Lock,
        isDismissBlocked = isBusy
    ) {
        Text(
            text = "Set this 6-digit PIN once to encrypt your chats. Future uploads and automatic schedules run cleanly without asking again.",
            fontSize = 12.5.sp,
            color = Color(0xFF64748B),
            lineHeight = 18.sp
        )

        PinOutlinedField(
            value = uiState.chatBackupPinInput,
            onValueChange = callbacks.onPinInputChanged,
            label = "Create 6-digit Backup PIN",
            isVisible = uiState.isChatPinVisible,
            enabled = !isBusy,
            onToggleVisibility = callbacks.onTogglePinVisibility
        )

        PinOutlinedField(
            value = uiState.confirmChatBackupPinInput,
            onValueChange = callbacks.onConfirmPinInputChanged,
            label = "Confirm 6-digit Backup PIN",
            isVisible = uiState.isChatPinVisible,
            enabled = !isBusy
        )

        uiState.chatBackupError?.let { err ->
            SettingsCalloutBanner(
                message = err,
                containerColor = Color(0xFFFEF2F2),
                borderColor = Color(0xFFFECACA),
                textColor = Color(0xFFDC2626)
            )
        }

        SheetPrimaryAndCancelButtons(
            primaryLabel = submitLabel,
            primaryEnabled = !isBusy && uiState.chatBackupPinInput.length == 6 && uiState.confirmChatBackupPinInput.length == 6,
            primaryColor = primaryTeal,
            onPrimaryClick = callbacks.onSubmitSetUnifiedPin,
            onCancelClick = callbacks.onDismissSheet,
            cancelEnabled = !isBusy
        )
    }
}

@Composable
fun VerifyExistingBackupPinSheet(
    isOpen: Boolean,
    uiState: SettingsUiState,
    callbacks: ChatBackupCallbacks
) {
    val isBusy = uiState.isUploadingChatBackup || uiState.isDownloadingChatBackup
    val primaryTeal = Color(0xFF1E758C)

    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = callbacks.onDismissSheet,
        title = "Verify existing Backup PIN",
        subtitle = "Keep your existing cloud recovery key intact",
        icon = Icons.Default.Lock,
        isDismissBlocked = isBusy
    ) {
        Text(
            text = "An encrypted backup already exists for this account. Enter your existing 6-digit Backup PIN so this phone can resume uploads without overwriting your key.",
            fontSize = 12.5.sp,
            color = Color(0xFF64748B),
            lineHeight = 18.sp
        )

        PinOutlinedField(
            value = uiState.chatBackupPinInput,
            onValueChange = callbacks.onPinInputChanged,
            label = "Enter existing 6-digit PIN",
            isVisible = uiState.isChatPinVisible,
            enabled = !isBusy,
            onToggleVisibility = callbacks.onTogglePinVisibility
        )

        uiState.chatBackupError?.let { err ->
            SettingsCalloutBanner(
                message = err,
                containerColor = Color(0xFFFEF2F2),
                borderColor = Color(0xFFFECACA),
                textColor = Color(0xFFDC2626)
            )
        }

        SheetPrimaryAndCancelButtons(
            primaryLabel = "Verify & Start Backup",
            primaryEnabled = !isBusy && uiState.chatBackupPinInput.length == 6,
            primaryColor = primaryTeal,
            onPrimaryClick = callbacks.onSubmitVerifyExistingPin,
            onCancelClick = callbacks.onDismissSheet,
            cancelEnabled = !isBusy
        )
    }
}

@Composable
fun RestoreBackupPinSheet(
    isOpen: Boolean,
    uiState: SettingsUiState,
    callbacks: ChatBackupCallbacks
) {
    val isBusy = uiState.isUploadingChatBackup || uiState.isDownloadingChatBackup
    val primaryTeal = Color(0xFF1E758C)
    val status = uiState.chatBackupStatus
    val sourceLabel = ChatBackupFormatters.targetShortLabel(uiState.selectedBackupStorageTarget)
    val driveAccountHint = status?.maskedDriveEmail?.trim()?.takeIf { it.isNotEmpty() }
    val infoLine = if (status != null && status.configured && !status.shredded) {
        val accountPart = if (uiState.selectedBackupStorageTarget == BackupStorageTarget.GOOGLE_DRIVE_APPDATA && driveAccountHint != null) {
            " ($driveAccountHint)"
        } else {
            ""
        }
        "Backup found on $sourceLabel$accountPart (${ChatBackupFormatters.formatBytes(status.sizeBytes)} • ${status.messageCount} msgs)."
    } else {
        "Ready to verify backup from $sourceLabel before checking your PIN."
    }

    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = callbacks.onDismissSheet,
        title = "Restore encrypted chats",
        subtitle = sourceLabel,
        icon = Icons.Default.CloudDownload,
        isDismissBlocked = isBusy
    ) {
        SettingsCalloutBanner(
            message = infoLine,
            containerColor = Color(0xFFECFDF5),
            borderColor = Color(0xFFA7F3D0),
            textColor = Color(0xFF065F46)
        )

        Text(
            text = "Enter your 6-digit Backup PIN to download, verify, and decrypt messages onto this phone.",
            fontSize = 12.5.sp,
            color = Color(0xFF64748B),
            lineHeight = 18.sp
        )

        PinOutlinedField(
            value = uiState.chatRestorePinInput,
            onValueChange = callbacks.onRestorePinInputChanged,
            label = "Enter 6-digit Backup PIN",
            isVisible = uiState.isChatPinVisible,
            enabled = !isBusy,
            onToggleVisibility = callbacks.onTogglePinVisibility
        )

        if (uiState.showDriveAccountMismatchSwitch) {
            OutlinedButton(
                onClick = { callbacks.onConnectGoogleDrive(true) },
                enabled = !isBusy && !uiState.isConnectingGoogleDrive,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(11.dp)
            ) {
                Text("Switch Google Account", fontWeight = FontWeight.SemiBold, color = primaryTeal)
            }
        }

        uiState.chatBackupError?.let { err ->
            SettingsCalloutBanner(
                message = err,
                containerColor = Color(0xFFFEF2F2),
                borderColor = Color(0xFFFECACA),
                textColor = Color(0xFFDC2626)
            )
        }

        SheetPrimaryAndCancelButtons(
            primaryLabel = "Download & Decrypt",
            primaryEnabled = !isBusy && uiState.chatRestorePinInput.length == 6,
            primaryColor = primaryTeal,
            onPrimaryClick = callbacks.onSubmitRestorePin,
            onCancelClick = callbacks.onDismissSheet,
            cancelEnabled = !isBusy
        )
    }
}

@Composable
fun ChangeBackupPinSheet(
    isOpen: Boolean,
    uiState: SettingsUiState,
    callbacks: ChatBackupCallbacks
) {
    val chatBackup = uiState.chatBackup
    val isBusy = uiState.isUploadingChatBackup || uiState.isDownloadingChatBackup
    val primaryTeal = Color(0xFF1E758C)

    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = callbacks.onDismissSheet,
        title = "Change 6-digit Backup PIN",
        subtitle = "Updates your single unified PIN",
        icon = Icons.Default.Lock,
        isDismissBlocked = isBusy
    ) {
        Text(
            text = "Verifies your current 6-digit PIN first so a typo never locks out your encrypted backup.",
            fontSize = 12.5.sp,
            color = Color(0xFF64748B),
            lineHeight = 18.sp
        )

        PinOutlinedField(
            value = chatBackup.currentPinInput,
            onValueChange = callbacks.onCurrentPinInputChanged,
            label = "Current 6-digit PIN",
            isVisible = uiState.isChatPinVisible,
            enabled = !isBusy,
            onToggleVisibility = callbacks.onTogglePinVisibility
        )

        PinOutlinedField(
            value = chatBackup.newPinInput,
            onValueChange = callbacks.onNewPinInputChanged,
            label = "New 6-digit PIN",
            isVisible = uiState.isChatPinVisible,
            enabled = !isBusy
        )

        PinOutlinedField(
            value = chatBackup.confirmNewPinInput,
            onValueChange = callbacks.onConfirmNewPinInputChanged,
            label = "Confirm new 6-digit PIN",
            isVisible = uiState.isChatPinVisible,
            enabled = !isBusy
        )

        uiState.chatBackupError?.let { err ->
            SettingsCalloutBanner(
                message = err,
                containerColor = Color(0xFFFEF2F2),
                borderColor = Color(0xFFFECACA),
                textColor = Color(0xFFDC2626)
            )
        }

        SheetPrimaryAndCancelButtons(
            primaryLabel = "Update PIN",
            primaryEnabled = !isBusy &&
                chatBackup.currentPinInput.length == 6 &&
                chatBackup.newPinInput.length == 6 &&
                chatBackup.confirmNewPinInput.length == 6,
            primaryColor = primaryTeal,
            onPrimaryClick = callbacks.onSubmitChangePin,
            onCancelClick = callbacks.onDismissSheet,
            cancelEnabled = !isBusy
        )
    }
}

@Composable
private fun PinOutlinedField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    isVisible: Boolean,
    enabled: Boolean,
    onToggleVisibility: (() -> Unit)? = null
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        placeholder = { Text("000000") },
        singleLine = true,
        enabled = enabled,
        textStyle = LocalTextStyle.current.copy(
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            letterSpacing = 3.sp
        ),
        visualTransformation = if (isVisible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        trailingIcon = if (onToggleVisibility != null) {
            {
                IconButton(onClick = onToggleVisibility) {
                    Icon(
                        imageVector = if (isVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = "Toggle PIN visibility"
                    )
                }
            }
        } else {
            null
        },
        shape = RoundedCornerShape(12.dp)
    )
}

@Composable
private fun SheetPrimaryAndCancelButtons(
    primaryLabel: String,
    primaryEnabled: Boolean,
    primaryColor: Color,
    onPrimaryClick: () -> Unit,
    onCancelClick: () -> Unit,
    cancelEnabled: Boolean
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = onPrimaryClick,
            enabled = primaryEnabled,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.buttonMinHeight),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = primaryColor)
        ) {
            Text(primaryLabel, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White)
        }
        Button(
            onClick = onCancelClick,
            enabled = cancelEnabled,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 42.dp),
            shape = RoundedCornerShape(11.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFFF6F8FA),
                contentColor = Color(0xFF64748B)
            ),
            elevation = null
        ) {
            Text("Cancel", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
