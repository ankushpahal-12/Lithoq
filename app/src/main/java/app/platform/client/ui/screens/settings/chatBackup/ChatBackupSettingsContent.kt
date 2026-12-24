package app.platform.client.ui.screens.settings.chatBackup

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.crypto.vault.BackupStoragePreferences
import app.platform.client.core.crypto.vault.BackupStorageTarget
import app.platform.client.ui.screens.settings.SettingsUiState
import app.platform.client.ui.screens.settings.components.SettingsCalloutBanner
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.responsiveMaxWidth

/**
 * View 2: Flat, borderless Backup Settings sub-screen separated by subtle hairline dividers.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatBackupSettingsContent(
    uiState: SettingsUiState,
    callbacks: ChatBackupCallbacks
) {
    val metrics = LithoqMetrics
    val chatBackup = uiState.chatBackup
    val target = uiState.selectedBackupStorageTarget
    val hasBackup = ChatBackupFormatters.hasActiveCloudBackup(uiState.chatBackupStatus)
    val isPinActive = uiState.isCustodySplitArmedLocally || hasBackup || chatBackup.unifiedPinSavedLocally

    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val tileSurface = Color(0xFFF6F8FA)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val dividerColor = Color(0xFFF1F5F9)
    val emerald = Color(0xFF059669)
    val emeraldBg = Color(0xFFECFDF5)
    val amberText = Color(0xFFB45309)
    val amberBg = Color(0xFFFFFBEB)
    val crimson = Color(0xFFDC2626)
    val crimsonBg = Color(0xFFFEF2F2)

    val isBusy = uiState.isUploadingChatBackup || uiState.isDownloadingChatBackup || uiState.isShreddingChatBackup
    var activeDatePickerField by remember { mutableStateOf<BackupDatePickerField?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = metrics.screenPaddingH, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(modifier = Modifier.responsiveMaxWidth(metrics.maxFormWidth)) {
            uiState.chatBackupError?.let { err ->
                Spacer(modifier = Modifier.height(6.dp))
                SettingsCalloutBanner(
                    message = err,
                    containerColor = crimsonBg,
                    borderColor = Color(0xFFFECACA),
                    textColor = crimson
                )
            }

            // 1. Storage Destination (Flat)
            FlatSettingsSection(label = "STORAGE DESTINATION") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        BackupStorageTarget.GOOGLE_DRIVE_APPDATA to "Google Drive",
                        BackupStorageTarget.LOCAL_FILE to "Local .lqb3",
                        BackupStorageTarget.BYO_WEBDAV to "WebDAV"
                    ).forEach { (option, label) ->
                        FlatChoiceChip(
                            modifier = Modifier.weight(1f),
                            label = label,
                            selected = target == option,
                            enabled = !isBusy,
                            onClick = { callbacks.onSelectTarget(option) }
                        )
                    }
                }

                when (target) {
                    BackupStorageTarget.GOOGLE_DRIVE_APPDATA,
                    BackupStorageTarget.POSTGRES_INLINE -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(if (uiState.isDriveConnected) emeraldBg else amberBg),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (uiState.isDriveConnected) Icons.Default.CloudDone else Icons.Default.CloudQueue,
                                    contentDescription = null,
                                    tint = if (uiState.isDriveConnected) emerald else amberText,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (uiState.isDriveConnected) "Google Drive: Connected" else "Google Drive: Not connected",
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = textPrimary
                                )
                                Text(
                                    text = if (uiState.isDriveConnected) {
                                        val masked = uiState.driveMaskedEmailHint
                                            ?: uiState.chatBackupStatus?.maskedDriveEmail
                                        if (!masked.isNullOrBlank()) {
                                            "App Folder ($masked) • Full email stays private"
                                        } else {
                                            "Hidden App Folder • Gmail stays private"
                                        }
                                    } else {
                                        "Choose a Google account for hidden App Folder storage"
                                    },
                                    fontSize = 12.sp,
                                    color = textSecondary
                                )
                            }
                        }

                        if (uiState.isDriveConnected) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = { callbacks.onConnectGoogleDrive(true) },
                                    enabled = !isBusy && !uiState.isConnectingGoogleDrive,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 40.dp),
                                    shape = RoundedCornerShape(11.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = tileSurface,
                                        contentColor = primaryTeal
                                    ),
                                    elevation = null
                                ) {
                                    Text(
                                        text = if (uiState.isConnectingGoogleDrive) "Authorizing..." else "Switch account",
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                Button(
                                    onClick = callbacks.onDisconnectGoogleDrive,
                                    enabled = !isBusy,
                                    modifier = Modifier.heightIn(min = 40.dp),
                                    shape = RoundedCornerShape(11.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = tileSurface,
                                        contentColor = textSecondary
                                    ),
                                    elevation = null
                                ) {
                                    Text("Disconnect", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        } else {
                            Button(
                                onClick = { callbacks.onConnectGoogleDrive(false) },
                                enabled = !isBusy && !uiState.isConnectingGoogleDrive,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 44.dp),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                            ) {
                                Text(
                                    text = if (uiState.isConnectingGoogleDrive) "Connecting..." else "Connect Google Drive",
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "Sync masked Gmail hint",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = textPrimary
                                )
                                Text(
                                    text = "Off by default. Shares only a masked hint (an***@gmail.com) with the server to spot wrong-account restores.",
                                    fontSize = 11.5.sp,
                                    color = textSecondary,
                                    lineHeight = 15.sp
                                )
                            }
                            Switch(
                                checked = chatBackup.syncMaskedDriveEmailHint,
                                onCheckedChange = callbacks.onToggleSyncMaskedDriveEmail,
                                enabled = !isBusy,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = primaryTeal
                                )
                            )
                        }
                    }

                    BackupStorageTarget.LOCAL_FILE -> {
                        Column(
                            modifier = Modifier.padding(top = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = "Save encrypted .lqb3 file to phone",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = textPrimary
                            )
                            Text(
                                text = "Export manually to Downloads, SD card, or USB drive using Android's file picker.",
                                fontSize = 12.sp,
                                color = textSecondary
                            )
                        }
                    }

                    BackupStorageTarget.BYO_WEBDAV -> {
                        Column(
                            modifier = Modifier.padding(top = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = uiState.webDavUrlInput,
                                onValueChange = callbacks.onWebDavUrlChanged,
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("HTTPS WebDAV / Nextcloud URL") },
                                placeholder = { Text("https://cloud.example.com/remote.php/dav/files/you/Lithoq") },
                                singleLine = true,
                                enabled = !isBusy,
                                shape = RoundedCornerShape(10.dp)
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = uiState.webDavUsernameInput,
                                    onValueChange = callbacks.onWebDavUsernameChanged,
                                    modifier = Modifier.weight(1f),
                                    label = { Text("Username") },
                                    singleLine = true,
                                    enabled = !isBusy,
                                    shape = RoundedCornerShape(10.dp)
                                )
                                OutlinedTextField(
                                    value = uiState.webDavPasswordInput,
                                    onValueChange = callbacks.onWebDavPasswordChanged,
                                    modifier = Modifier.weight(1f),
                                    label = { Text("App Password") },
                                    singleLine = true,
                                    enabled = !isBusy,
                                    visualTransformation = PasswordVisualTransformation(),
                                    keyboardOptions = KeyboardOptions(
                                        autoCorrectEnabled = false,
                                        keyboardType = KeyboardType.Password
                                    ),
                                    shape = RoundedCornerShape(10.dp)
                                )
                            }
                            Button(
                                onClick = callbacks.onSaveWebDavConfig,
                                enabled = !isBusy && !chatBackup.isProbingWebDav,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 42.dp),
                                shape = RoundedCornerShape(11.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = tileSurface,
                                    contentColor = primaryTeal
                                ),
                                elevation = null
                            ) {
                                Text(
                                    text = if (chatBackup.isProbingWebDav) {
                                        "Verifying Server..."
                                    } else {
                                        "Save Server Settings"
                                    },
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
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
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = dividerColor)

            // 2. Auto-Backup Schedule (Flat)
            if (target == BackupStorageTarget.LOCAL_FILE) {
                Column(modifier = Modifier.padding(vertical = 14.dp)) {
                    Text(
                        text = "Automatic background schedules run with Google Drive or WebDAV. Local .lqb3 exports manually whenever you tap Backup upload.",
                        fontSize = 12.5.sp,
                        color = primaryTeal,
                        lineHeight = 17.sp
                    )
                }
            } else {
                FlatSettingsSection(label = "AUTO-BACKUP SCHEDULE") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        BackupScheduleOption.entries.forEach { option ->
                            FlatChoiceChip(
                                modifier = Modifier.weight(1f),
                                label = option.label,
                                selected = chatBackup.scheduleOption == option,
                                enabled = !isBusy,
                                onClick = { callbacks.onSelectSchedule(option) }
                            )
                        }
                    }

                    if (chatBackup.scheduleOption == BackupScheduleOption.CUSTOM) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Repeat every",
                                fontSize = 12.5.sp,
                                color = textSecondary
                            )
                            OutlinedTextField(
                                value = chatBackup.customIntervalInput,
                                onValueChange = callbacks.onCustomIntervalChanged,
                                modifier = Modifier.width(78.dp),
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                shape = RoundedCornerShape(10.dp)
                            )
                            CustomScheduleUnit.entries.forEach { unit ->
                                FlatChoiceChip(
                                    modifier = Modifier.weight(1f),
                                    label = unit.label,
                                    selected = chatBackup.customIntervalUnit == unit,
                                    enabled = !isBusy,
                                    onClick = { callbacks.onCustomUnitChanged(unit) }
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Back up over Wi-Fi only",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = textPrimary
                        )
                        Switch(
                            checked = chatBackup.wifiOnly,
                            onCheckedChange = callbacks.onToggleWifiOnly,
                            enabled = !isBusy,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = primaryTeal
                            )
                        )
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = dividerColor)

            // 3. Chat History Included / Date Range (Flat)
            val isLocal = target == BackupStorageTarget.LOCAL_FILE
            FlatSettingsSection(label = if (isLocal) "EXPORT DATE RANGE (LOCAL .LQB3)" else "CHAT HISTORY INCLUDED") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    BackupDateRangeOption.entries.forEach { option ->
                        FlatChoiceChip(
                            modifier = Modifier.weight(1f),
                            label = if (isLocal) option.localLabel else option.cloudLabel,
                            selected = chatBackup.dateRangeOption == option,
                            enabled = !isBusy,
                            onClick = { callbacks.onSelectDateRange(option) }
                        )
                    }
                }

                if (chatBackup.dateRangeOption == BackupDateRangeOption.SINCE) {
                    if (isLocal) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            DatePickerFieldTile(
                                modifier = Modifier.weight(1f),
                                label = "From",
                                value = chatBackup.localFromDateText.ifBlank { "Pick start date" },
                                enabled = !isBusy,
                                hasError = chatBackup.dateRangeError != null,
                                onClick = { activeDatePickerField = BackupDatePickerField.LOCAL_FROM }
                            )
                            DatePickerFieldTile(
                                modifier = Modifier.weight(1f),
                                label = "To",
                                value = chatBackup.localToDateText.ifBlank { "Today" },
                                enabled = !isBusy,
                                hasError = chatBackup.dateRangeError != null,
                                showClear = chatBackup.localToDateText.isNotBlank(),
                                onClear = { callbacks.onLocalToDateChanged("") },
                                onClick = { activeDatePickerField = BackupDatePickerField.LOCAL_TO }
                            )
                        }
                    } else {
                        DatePickerFieldTile(
                            modifier = Modifier.fillMaxWidth(),
                            label = "Include messages since",
                            value = chatBackup.sinceDateText.ifBlank { "Pick start date" },
                            enabled = !isBusy,
                            hasError = chatBackup.dateRangeError != null,
                            onClick = { activeDatePickerField = BackupDatePickerField.SINCE_CLOUD }
                        )
                    }
                }

                chatBackup.dateRangeError?.let { err ->
                    SettingsCalloutBanner(
                        message = err,
                        containerColor = crimsonBg,
                        borderColor = Color(0xFFFECACA),
                        textColor = crimson
                    )
                }

                Text(
                    text = "Includes ${chatBackup.localMessagesCount} local messages (~${ChatBackupFormatters.formatBytes(chatBackup.estimatedPayloadBytes)})",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = textPrimary
                )

                if (chatBackup.dateRangeOption != BackupDateRangeOption.ALL && !isLocal) {
                    SettingsCalloutBanner(
                        message = "Messages older than your selected date will be excluded from new cloud backup snapshots.",
                        containerColor = amberBg,
                        borderColor = Color(0xFFFDE68A),
                        textColor = amberText
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = dividerColor)

            // 4. Unified Backup PIN & Data (Flat)
            FlatSettingsSection(label = "UNIFIED BACKUP PIN & DATA") {
                FlatIconActionRow(
                    title = if (isPinActive) "Change 6-digit Backup PIN" else "Set 6-digit Backup PIN",
                    subtitle = if (isPinActive) {
                        "Updates your single PIN for Chat Backup & Recovery Vault"
                    } else {
                        "One shared 6-digit PIN for Chat Backup & Recovery Vault"
                    },
                    icon = Icons.Default.Lock,
                    iconTint = primaryTeal,
                    iconBg = tealSoft,
                    titleColor = textPrimary,
                    onClick = callbacks.onTapUnifiedPinRow
                )

                if (hasBackup) {
                    FlatIconActionRow(
                        title = "Delete cloud backup",
                        subtitle = "Permanently erase remote archive & recovery keys",
                        icon = Icons.Default.DeleteOutline,
                        iconTint = crimson,
                        iconBg = crimsonBg,
                        titleColor = crimson,
                        onClick = callbacks.onOpenDeleteConfirm
                    )
                }
            }
        }
    }

    activeDatePickerField?.let { pickerField ->
        val currentRawDate = when (pickerField) {
            BackupDatePickerField.SINCE_CLOUD -> chatBackup.sinceDateText
            BackupDatePickerField.LOCAL_FROM -> chatBackup.localFromDateText
            BackupDatePickerField.LOCAL_TO -> chatBackup.localToDateText
        }
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = BackupStoragePreferences.isoDateToUtcPickerMillis(currentRawDate)
        )
        DatePickerDialog(
            onDismissRequest = { activeDatePickerField = null },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { pickedMs ->
                            val pickedIso = BackupStoragePreferences.utcPickerMillisToIsoDate(pickedMs)
                            when (pickerField) {
                                BackupDatePickerField.SINCE_CLOUD -> callbacks.onSinceDateChanged(pickedIso)
                                BackupDatePickerField.LOCAL_FROM -> callbacks.onLocalFromDateChanged(pickedIso)
                                BackupDatePickerField.LOCAL_TO -> callbacks.onLocalToDateChanged(pickedIso)
                            }
                        }
                        activeDatePickerField = null
                    }
                ) {
                    Text("Select", fontWeight = FontWeight.Bold, color = primaryTeal)
                }
            },
            dismissButton = {
                TextButton(onClick = { activeDatePickerField = null }) {
                    Text("Cancel", color = textSecondary)
                }
            }
        ) {
            app.platform.client.ui.screens.settings.components.SecureModalWindowEffect()
            DatePicker(state = datePickerState)
        }
    }
}

private enum class BackupDatePickerField {
    SINCE_CLOUD,
    LOCAL_FROM,
    LOCAL_TO
}

@Composable
private fun DatePickerFieldTile(
    modifier: Modifier = Modifier,
    label: String,
    value: String,
    enabled: Boolean,
    hasError: Boolean = false,
    showClear: Boolean = false,
    onClear: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    val primaryTeal = Color(0xFF1E758C)
    val crimson = Color(0xFFDC2626)
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = Color(0xFFF6F8FA),
        border = BorderStroke(
            width = 1.dp,
            color = if (hasError) crimson.copy(alpha = 0.7f) else Color(0xFFE2E8F0)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.CalendarToday,
                contentDescription = null,
                tint = if (hasError) crimson else primaryTeal,
                modifier = Modifier.size(16.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    fontSize = 11.sp,
                    color = Color(0xFF64748B)
                )
                Text(
                    text = value,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF0F172A),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (showClear && onClear != null) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Clear date",
                    tint = Color(0xFF64748B),
                    modifier = Modifier
                        .size(16.dp)
                        .clickable(enabled = enabled, onClick = onClear)
                )
            }
        }
    }
}

@Composable
private fun FlatSettingsSection(
    label: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 15.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.55.sp,
            color = Color(0xFF1E758C)
        )
        content()
    }
}

@Composable
private fun FlatChoiceChip(
    modifier: Modifier = Modifier,
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val bgColor = if (selected) Color(0xFFE6F4F8) else Color(0xFFF6F8FA)
    val labelColor = if (selected) Color(0xFF1E758C) else Color(0xFF64748B)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            color = labelColor,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun FlatIconActionRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    iconTint: Color,
    iconBg: Color,
    titleColor: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(iconBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = titleColor
            )
            Text(
                text = subtitle,
                fontSize = 12.sp,
                color = Color(0xFF64748B),
                lineHeight = 16.sp
            )
        }
    }
}
