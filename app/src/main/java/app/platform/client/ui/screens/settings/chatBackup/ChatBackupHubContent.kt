package app.platform.client.ui.screens.settings.chatBackup

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.crypto.vault.BackupStorageTarget
import app.platform.client.ui.screens.settings.SettingsUiState
import app.platform.client.ui.screens.settings.components.SettingsCalloutBanner
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.responsiveMaxWidth

/**
 * View 1: Flat, borderless Backup Status overview + 4 clean action tiles (zero corner tags/badges).
 */
@Composable
fun ChatBackupHubContent(
    uiState: SettingsUiState,
    callbacks: ChatBackupCallbacks
) {
    val metrics = LithoqMetrics
    val chatBackup = uiState.chatBackup
    val status = uiState.chatBackupStatus
    val target = uiState.selectedBackupStorageTarget
    val hasBackup = ChatBackupFormatters.hasActiveCloudBackup(status)
    val storageReady = ChatBackupFormatters.isStorageConfiguredForAction(
        target = target,
        isDriveConnected = uiState.isDriveConnected,
        webDavUrl = uiState.webDavUrlInput,
        webDavUser = uiState.webDavUsernameInput,
        webDavPass = uiState.webDavPasswordInput
    )
    val quotaExceeded = ChatBackupFormatters.isQuotaExceeded(uiState.backupAttention)
    val isPinActive = uiState.isCustodySplitArmedLocally || hasBackup || chatBackup.unifiedPinSavedLocally

    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val tealTile = Color(0xFFF1F8FA)
    val tileSurface = Color(0xFFF6F8FA)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val textMuted = Color(0xFF94A3B8)
    val dividerColor = Color(0xFFF1F5F9)
    val emerald = Color(0xFF059669)
    val emeraldBg = Color(0xFFECFDF5)
    val amberText = Color(0xFFB45309)
    val amberBg = Color(0xFFFFFBEB)
    val crimson = Color(0xFFDC2626)
    val crimsonBg = Color(0xFFFEF2F2)

    val (iconTint, iconBg, chipText, chipColor, chipBg, headline, subline) = when {
        quotaExceeded -> HubStatusPresentation(
            crimson, crimsonBg, "Storage full", crimson, crimsonBg,
            "Storage Full", "Automatic uploads paused until space is freed"
        )
        !storageReady -> HubStatusPresentation(
            amberText, amberBg, "Not connected", amberText, amberBg,
            "Backup Status",
            if (hasBackup) "Remote backup exists — storage not linked" else "No storage linked yet"
        )
        hasBackup && uiState.isCustodySplitArmedLocally -> HubStatusPresentation(
            emerald, emeraldBg, "Backed up", Color(0xFF065F46), emeraldBg,
            "Backup Active", "Protected in ${ChatBackupFormatters.targetShortLabel(target)}"
        )
        hasBackup && !uiState.isCustodySplitArmedLocally -> HubStatusPresentation(
            primaryTeal, tealSoft, "Restore ready", primaryTeal, tealSoft,
            "Backup Available", "Ready to restore on this phone"
        )
        else -> HubStatusPresentation(
            primaryTeal, tealSoft, "Connected", primaryTeal, tealSoft,
            "${ChatBackupFormatters.targetShortLabel(target)} Linked",
            if (isPinActive) "Ready to upload your encrypted backup" else "Tap Backup upload to start"
        )
    }

    val lastBackupText = when {
        status?.shredded == true -> "Cleared"
        hasBackup -> ChatBackupFormatters.formatTimestamp(status?.updatedAt)
        else -> "Never"
    }
    val displayBytes = if (hasBackup) (status?.sizeBytes ?: 0L) else chatBackup.estimatedPayloadBytes
    val backupSizeText = if (hasBackup) {
        ChatBackupFormatters.formatBytes(displayBytes)
    } else if (displayBytes > 0L) {
        "~${ChatBackupFormatters.formatBytes(displayBytes)} ready"
    } else {
        "0 B"
    }
    val spaceConsumedText = when {
        quotaExceeded -> "Storage quota full"
        hasBackup -> "${ChatBackupFormatters.formatBytes(status?.sizeBytes ?: 0L)} in ${ChatBackupFormatters.targetShortLabel(target)}"
        else -> "0 B consumed"
    }
    val countsChats = if (hasBackup) (status?.conversationCount ?: 0) else chatBackup.localChatsCount
    val countsMsgs = if (hasBackup) (status?.messageCount ?: 0) else chatBackup.localMessagesCount
    val countsText = "$countsChats chats • $countsMsgs msgs"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = metrics.screenPaddingH, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier.responsiveMaxWidth(metrics.maxFormWidth),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            uiState.backupAttention?.let { attn ->
                SettingsCalloutBanner(
                    message = attn.message,
                    containerColor = amberBg,
                    borderColor = Color(0xFFFDE68A),
                    textColor = amberText
                )
            }

            uiState.chatBackupError?.let { err ->
                SettingsCalloutBanner(
                    message = err,
                    containerColor = crimsonBg,
                    borderColor = Color(0xFFFECACA),
                    textColor = crimson
                )
            }

            // Flat Borderless Backup Status Section
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(iconBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = null,
                                tint = iconTint,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = headline,
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = textPrimary
                            )
                            Text(
                                text = subline,
                                fontSize = 12.sp,
                                color = textSecondary
                            )
                        }
                    }

                    Surface(
                        color = chipBg,
                        shape = RoundedCornerShape(99.dp)
                    ) {
                        Text(
                            text = chipText,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = chipColor,
                            maxLines = 1
                        )
                    }
                }

                // 2x2 Flat Metric Row Grid (zero boxed squares)
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        FlatStatusMetric(
                            modifier = Modifier.weight(1f),
                            label = "LAST BACKUP",
                            value = lastBackupText,
                            labelColor = textMuted,
                            valueColor = textPrimary
                        )
                        FlatStatusMetric(
                            modifier = Modifier.weight(1f),
                            label = "BACKUP SIZE",
                            value = backupSizeText,
                            labelColor = textMuted,
                            valueColor = textPrimary
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        FlatStatusMetric(
                            modifier = Modifier.weight(1f),
                            label = "SPACE CONSUMED",
                            value = spaceConsumedText,
                            labelColor = textMuted,
                            valueColor = if (quotaExceeded) crimson else textPrimary
                        )
                        FlatStatusMetric(
                            modifier = Modifier.weight(1f),
                            label = "CHATS & MESSAGES",
                            value = countsText,
                            labelColor = textMuted,
                            valueColor = textPrimary
                        )
                    }
                }

                HorizontalDivider(thickness = 1.dp, color = dividerColor)

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val destColor = when {
                        target == BackupStorageTarget.GOOGLE_DRIVE_APPDATA && !uiState.isDriveConnected -> amberText
                        target == BackupStorageTarget.BYO_WEBDAV && !storageReady -> amberText
                        target == BackupStorageTarget.LOCAL_FILE -> primaryTeal
                        else -> emerald
                    }
                    FlatStatusDetailLine(
                        label = "Destination",
                        value = ChatBackupFormatters.destinationDetailText(
                            target = target,
                            isDriveConnected = uiState.isDriveConnected,
                            webDavUrl = uiState.webDavUrlInput,
                            webDavUser = uiState.webDavUsernameInput,
                            webDavPass = uiState.webDavPasswordInput,
                            maskedDriveEmail = uiState.driveMaskedEmailHint ?: status?.maskedDriveEmail
                        ),
                        labelColor = textSecondary,
                        valueColor = destColor
                    )
                    FlatStatusDetailLine(
                        label = "Auto-backup",
                        value = chatBackup.scheduleSummary(target),
                        labelColor = textSecondary,
                        valueColor = textPrimary
                    )
                    FlatStatusDetailLine(
                        label = "History range",
                        value = chatBackup.historySummary(target),
                        labelColor = textSecondary,
                        valueColor = textPrimary
                    )
                    FlatStatusDetailLine(
                        label = "Backup PIN",
                        value = if (isPinActive) "Active (Unified 6-digit PIN)" else "Set on first backup",
                        labelColor = textSecondary,
                        valueColor = textPrimary
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = dividerColor)

            // Clean 4-Button Hub Grid (Zero Corner Tags/Badges, Zero Footer Below)
            val connectTitle = when (target) {
                BackupStorageTarget.GOOGLE_DRIVE_APPDATA -> if (uiState.isDriveConnected) "Google Drive" else "Connect Drive"
                BackupStorageTarget.LOCAL_FILE -> "Local .lqb3"
                BackupStorageTarget.BYO_WEBDAV -> "WebDAV"
                BackupStorageTarget.POSTGRES_INLINE -> "Connect Drive"
            }
            val maskedEmail = (uiState.driveMaskedEmailHint ?: status?.maskedDriveEmail)
                ?.trim()?.takeIf { it.isNotEmpty() }
            val connectSub = when (target) {
                BackupStorageTarget.GOOGLE_DRIVE_APPDATA -> if (uiState.isDriveConnected) {
                    if (maskedEmail != null) "$maskedEmail • Switch" else "Connected • Switch"
                } else {
                    "Pick Google account"
                }
                BackupStorageTarget.LOCAL_FILE -> "Save on phone"
                BackupStorageTarget.BYO_WEBDAV -> if (storageReady) "Server connected" else "Configure WebDAV"
                BackupStorageTarget.POSTGRES_INLINE -> "Pick storage"
            }
            val connectIcon = if (target == BackupStorageTarget.GOOGLE_DRIVE_APPDATA && uiState.isDriveConnected) {
                Icons.Default.CloudDone
            } else {
                Icons.Default.CloudQueue
            }
            val (connectTint, connectBg) = when {
                storageReady -> emerald to emeraldBg
                else -> amberText to amberBg
            }

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    HubActionTile(
                        modifier = Modifier.weight(1f),
                        title = "Backup upload",
                        subtitle = "Encrypt & save chats",
                        icon = Icons.Default.CloudUpload,
                        iconTint = primaryTeal,
                        iconBg = tealSoft,
                        containerColor = tealTile,
                        onClick = callbacks.onTapUpload
                    )
                    HubActionTile(
                        modifier = Modifier.weight(1f),
                        title = "Backup restore",
                        subtitle = "Download & decrypt",
                        icon = Icons.Default.CloudDownload,
                        iconTint = Color(0xFF4338CA),
                        iconBg = Color(0xFFEEF2FF),
                        containerColor = tileSurface,
                        onClick = callbacks.onTapRestore
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    HubActionTile(
                        modifier = Modifier.weight(1f),
                        title = connectTitle,
                        subtitle = connectSub,
                        icon = connectIcon,
                        iconTint = connectTint,
                        iconBg = connectBg,
                        containerColor = tileSurface,
                        onClick = callbacks.onOpenStoragePicker
                    )
                    HubActionTile(
                        modifier = Modifier.weight(1f),
                        title = "Backup settings",
                        subtitle = "Schedule, range & PIN",
                        icon = Icons.Default.Settings,
                        iconTint = textPrimary,
                        iconBg = Color.White,
                        containerColor = tileSurface,
                        onClick = callbacks.onOpenSettings
                    )
                }
            }
        }
    }
}

private data class HubStatusPresentation(
    val iconTint: Color,
    val iconBg: Color,
    val chipText: String,
    val chipTextColor: Color,
    val chipBg: Color,
    val headline: String,
    val subline: String
)

@Composable
private fun FlatStatusMetric(
    modifier: Modifier = Modifier,
    label: String,
    value: String,
    labelColor: Color,
    valueColor: Color
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = labelColor,
            letterSpacing = 0.4.sp
        )
        Text(
            text = value,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun FlatStatusDetailLine(
    label: String,
    value: String,
    labelColor: Color,
    valueColor: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 12.5.sp,
            color = labelColor
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = value,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = valueColor,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun HubActionTile(
    modifier: Modifier = Modifier,
    title: String,
    subtitle: String,
    icon: ImageVector,
    iconTint: Color,
    iconBg: Color,
    containerColor: Color,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .heightIn(min = 122.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(containerColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 15.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.Start
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(iconBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(21.dp)
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF0F172A),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                fontSize = 11.8.sp,
                color = Color(0xFF64748B),
                lineHeight = 15.5.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
