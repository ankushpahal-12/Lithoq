package app.platform.client.ui.screens.settings.chatBackup.sheets

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.crypto.vault.BackupStorageTarget
import app.platform.client.ui.screens.settings.chatBackup.PendingBackupAction
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.theme.LithoqMetrics

/**
 * Dedicated bottom-to-top error modal shown when Upload or Restore is tapped before connecting storage.
 */
@Composable
fun BackupNotConnectedSheet(
    isOpen: Boolean,
    blockedAction: PendingBackupAction,
    selectedTarget: BackupStorageTarget,
    onConnectGoogleDrive: () -> Unit,
    onUseLocalFile: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val primaryTeal = Color(0xFF1E758C)
    val tileSurface = Color(0xFFF6F8FA)
    val textSecondary = Color(0xFF64748B)
    val crimson = Color(0xFFDC2626)
    val crimsonBg = Color(0xFFFEF2F2)
    val isWebDavTarget = selectedTarget == BackupStorageTarget.BYO_WEBDAV

    val title = if (blockedAction == PendingBackupAction.UPLOAD) {
        "Cannot upload backup yet"
    } else {
        "Cannot restore backup yet"
    }
    val message = when {
        isWebDavTarget && blockedAction == PendingBackupAction.UPLOAD ->
            "WebDAV server details are missing or not HTTPS. Open Backup Settings to save your WebDAV URL & credentials, or connect Google Drive / Local .lqb3."
        isWebDavTarget ->
            "Configure your WebDAV server URL & credentials in Backup Settings to download your backup, or connect Google Drive / Local .lqb3."
        blockedAction == PendingBackupAction.UPLOAD ->
            "Google Drive is not connected. Connect your Google account first (or switch to Local .lqb3 / WebDAV) before uploading encrypted chats."
        else ->
            "Connect the Google Drive account where your backup is stored first, or choose a Local .lqb3 backup file on your phone."
    }

    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = onDismiss,
        title = title,
        subtitle = "Storage connection required",
        icon = Icons.Default.ErrorOutline,
        iconTint = crimson,
        iconBgColor = crimsonBg
    ) {
        Text(
            text = message,
            fontSize = 13.sp,
            color = textSecondary,
            lineHeight = 18.5.sp
        )

        Button(
            onClick = {
                if (isWebDavTarget) {
                    onOpenSettings()
                } else {
                    onConnectGoogleDrive()
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.buttonMinHeight),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
        ) {
            Text(
                text = if (isWebDavTarget) "Configure WebDAV Settings" else "Connect Google Drive",
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onUseLocalFile,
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
                onClick = if (isWebDavTarget) onConnectGoogleDrive else onOpenSettings,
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
                Text(
                    text = if (isWebDavTarget) "Google Drive" else "Backup Settings",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        Button(
            onClick = onDismiss,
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
            Text("Dismiss", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
