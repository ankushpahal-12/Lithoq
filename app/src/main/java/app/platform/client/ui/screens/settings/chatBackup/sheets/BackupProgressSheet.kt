package app.platform.client.ui.screens.settings.chatBackup.sheets

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.crypto.vault.BackupStorageTarget
import app.platform.client.ui.screens.settings.SettingsUiState
import app.platform.client.ui.screens.settings.chatBackup.BackupTransferDirection
import app.platform.client.ui.screens.settings.chatBackup.ChatBackupFormatters
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet

/**
 * Bottom-to-top transfer progress modal shown for both encrypted Upload and Restore.
 */
@Composable
fun BackupProgressSheet(
    isOpen: Boolean,
    uiState: SettingsUiState,
    onCancel: () -> Unit
) {
    val chatBackup = uiState.chatBackup
    val direction = if (uiState.isDownloadingChatBackup) {
        BackupTransferDirection.RESTORE
    } else if (uiState.isUploadingChatBackup) {
        BackupTransferDirection.UPLOAD
    } else {
        chatBackup.transferDirection
    }
    val isUpload = direction == BackupTransferDirection.UPLOAD
    val primaryTeal = Color(0xFF1E758C)
    val tileSurface = Color(0xFFF6F8FA)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val crimson = Color(0xFFDC2626)
    val crimsonBg = Color(0xFFFEF2F2)

    val destLabel = when (uiState.selectedBackupStorageTarget) {
        BackupStorageTarget.GOOGLE_DRIVE_APPDATA -> "Google Drive (Hidden App Folder)"
        BackupStorageTarget.LOCAL_FILE -> "Local .lqb3 File"
        BackupStorageTarget.BYO_WEBDAV -> "WebDAV Server"
        BackupStorageTarget.POSTGRES_INLINE -> "Encrypted Cloud Storage"
    }

    val pct = chatBackup.transferPercent.coerceIn(0, 100)
    val hasDeterminatePercent = pct > 0
    val countsText = if (isUpload) {
        "${chatBackup.localChatsCount} chats • ${chatBackup.localMessagesCount} msgs"
    } else {
        val status = uiState.chatBackupStatus
        if (status != null) "${status.conversationCount} chats • ${status.messageCount} msgs" else "Encrypted snapshot"
    }

    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = {},
        title = if (isUpload) "Uploading encrypted backup" else "Restoring encrypted chats",
        subtitle = destLabel,
        icon = if (isUpload) Icons.Default.CloudUpload else Icons.Default.CloudDownload,
        isDismissBlocked = true
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(tileSurface)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = chatBackup.transferStageLabel,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = textPrimary,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (hasDeterminatePercent) "$pct%" else "Working...",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = primaryTeal
                )
            }

            if (hasDeterminatePercent) {
                LinearProgressIndicator(
                    progress = { pct / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(99.dp)),
                    color = primaryTeal,
                    trackColor = Color(0xFFE2E8F0),
                    strokeCap = StrokeCap.Round
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(99.dp)),
                    color = primaryTeal,
                    trackColor = Color(0xFFE2E8F0),
                    strokeCap = StrokeCap.Round
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val byteLabel = if (chatBackup.transferBytesTotal > 0L) {
                    "${ChatBackupFormatters.formatBytes(chatBackup.transferBytesCurrent)} / ${ChatBackupFormatters.formatBytes(chatBackup.transferBytesTotal)}"
                } else if (isUpload && chatBackup.estimatedPayloadBytes > 0L) {
                    "~${ChatBackupFormatters.formatBytes(chatBackup.estimatedPayloadBytes)}"
                } else {
                    "Preparing archive..."
                }
                Text(
                    text = byteLabel,
                    fontSize = 11.5.sp,
                    color = textSecondary
                )
                Text(
                    text = countsText,
                    fontSize = 11.5.sp,
                    color = textSecondary
                )
            }
        }

        Text(
            text = "Keep Lithoq open until completion. Previous backups stay untouched if cancelled.",
            fontSize = 12.sp,
            color = textSecondary,
            lineHeight = 16.5.sp
        )

        Button(
            onClick = onCancel,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 42.dp),
            shape = RoundedCornerShape(11.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = crimsonBg,
                contentColor = crimson
            ),
            elevation = null
        ) {
            Text("Cancel", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
