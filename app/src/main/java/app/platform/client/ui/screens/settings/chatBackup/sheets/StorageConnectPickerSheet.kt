package app.platform.client.ui.screens.settings.chatBackup.sheets

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.crypto.vault.BackupStorageTarget
import app.platform.client.ui.screens.settings.SettingsUiState
import app.platform.client.ui.screens.settings.chatBackup.ChatBackupCallbacks
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.screens.settings.components.SettingsCalloutBanner

/**
 * Google Drive account chooser (Play Services drive.appdata) + alternate Local .lqb3 / WebDAV options.
 */
@Composable
fun StorageConnectPickerSheet(
    isOpen: Boolean,
    uiState: SettingsUiState,
    callbacks: ChatBackupCallbacks
) {
    val primaryTeal = Color(0xFF1E758C)
    val tileSurface = Color(0xFFF6F8FA)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val emerald = Color(0xFF059669)
    val emeraldBg = Color(0xFFECFDF5)
    val isConnecting = uiState.isConnectingGoogleDrive

    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = callbacks.onDismissSheet,
        title = if (uiState.isDriveConnected) "Manage backup storage" else "Choose Google account",
        subtitle = "Encrypted backups stay inside your own storage",
        icon = if (uiState.isDriveConnected) Icons.Default.CloudDone else Icons.Default.CloudQueue,
        iconTint = if (uiState.isDriveConnected) emerald else primaryTeal,
        iconBgColor = if (uiState.isDriveConnected) emeraldBg else Color(0xFFE6F4F8),
        isDismissBlocked = isConnecting
    ) {
        Text(
            text = "Backups are saved inside Google Drive's hidden App Folder using Android's Play Services picker—your Gmail address stays private from Lithoq servers.",
            fontSize = 12.5.sp,
            color = textSecondary,
            lineHeight = 18.sp
        )

        uiState.chatBackupError?.let { err ->
            SettingsCalloutBanner(
                message = err,
                containerColor = Color(0xFFFEF2F2),
                borderColor = Color(0xFFFECACA),
                textColor = Color(0xFFDC2626)
            )
        }

        // Primary Drive Account Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(tileSurface)
                .clickable(enabled = !isConnecting) {
                    callbacks.onConnectGoogleDrive(uiState.isDriveConnected)
                }
                .padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(if (uiState.isDriveConnected) emerald else primaryTeal),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "G",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = when {
                        isConnecting -> "Opening Google picker..."
                        uiState.isDriveConnected -> "Google Drive Connected"
                        else -> "Connect Google Account"
                    },
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = textPrimary
                )
                val maskedHint = (uiState.driveMaskedEmailHint ?: uiState.chatBackupStatus?.maskedDriveEmail)
                    ?.trim()?.takeIf { it.isNotEmpty() }
                Text(
                    text = if (uiState.isDriveConnected) {
                        if (maskedHint != null) "$maskedHint • Tap to switch account" else "Tap to switch Google account"
                    } else {
                        "Hidden App Folder • Recommended"
                    },
                    fontSize = 12.sp,
                    color = textSecondary
                )
            }
            Text(
                text = if (uiState.isDriveConnected) "Switch" else "Select",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = primaryTeal
            )
        }

        if (uiState.isDriveConnected) {
            Button(
                onClick = {
                    callbacks.onDisconnectGoogleDrive()
                    callbacks.onDismissSheet()
                },
                enabled = !isConnecting,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 42.dp),
                shape = RoundedCornerShape(11.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = tileSurface,
                    contentColor = Color(0xFFDC2626)
                ),
                elevation = null
            ) {
                Text("Disconnect Google Drive", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    callbacks.onSelectLocalTargetDirect()
                    callbacks.onDismissSheet()
                },
                enabled = !isConnecting,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp),
                shape = RoundedCornerShape(11.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = tileSurface,
                    contentColor = primaryTeal
                ),
                elevation = null
            ) {
                Text("Use Local .lqb3", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            }
            Button(
                onClick = {
                    callbacks.onSelectTarget(BackupStorageTarget.BYO_WEBDAV)
                    callbacks.onDismissSheet()
                    callbacks.onOpenSettings()
                },
                enabled = !isConnecting,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp),
                shape = RoundedCornerShape(11.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = tileSurface,
                    contentColor = primaryTeal
                ),
                elevation = null
            ) {
                Text("Use WebDAV", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        Button(
            onClick = callbacks.onDismissSheet,
            enabled = !isConnecting,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 42.dp),
            shape = RoundedCornerShape(11.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = tileSurface,
                contentColor = textSecondary
            ),
            elevation = null
        ) {
            Text("Cancel", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
