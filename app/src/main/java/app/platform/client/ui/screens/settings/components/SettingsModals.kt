package app.platform.client.ui.screens.settings.components

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.ui.screens.settings.AppLockSheetMode
import app.platform.client.ui.screens.settings.SettingsUiState
import app.platform.client.ui.screens.settings.SettingsViewModel
import app.platform.client.ui.theme.LithoqMetrics

/**
 * Collection of bottom-to-up ModalBottomSheets for all Settings, Key Custody,
 * Transport Integrity, Watchdog, and Session actions. Zero center AlertDialogs.
 */
@Composable
fun WatchdogBottomSheet(
    isOpen: Boolean,
    selectedHours: Int,
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onSelectHours: (Int) -> Unit
) {
    val primaryTeal = Color(0xFF1E758C)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val watchdogOptions = listOf(24, 48, 72, 168)

    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = onDismiss,
        title = "Dead-Man's Watchdog",
        subtitle = "Auto-freeze account keys after prolonged inactivity",
        icon = Icons.Default.Timer,
        isDismissBlocked = isSaving
    ) {
        Text(
            text = "If no authenticated heartbeat is received within your chosen window, account keys are automatically frozen.",
            fontSize = 12.5.sp,
            color = textSecondary,
            lineHeight = 17.sp
        )

        watchdogOptions.forEach { hours ->
            val isSelected = selectedHours == hours
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !isSaving) { onSelectHours(hours) }
                    .padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$hours hours (${hours / 24} days)",
                    fontSize = 14.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    color = if (isSelected) primaryTeal else textPrimary
                )
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = primaryTeal,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun TransportAuditBottomSheet(
    uiState: SettingsUiState,
    onOpenDevServerUrls: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val borderLight = Color(0xFFE2E8F0)
    val emeraldActive = Color(0xFF059669)
    val emeraldBg = Color(0xFFECFDF5)
    val amberWarning = Color(0xFFD97706)
    val amberBg = Color(0xFFFFFBEB)
    val crimsonRed = Color(0xFFDC2626)
    val crimsonBg = Color(0xFFFEF2F2)

    val buildReport = uiState.buildIntegrityReport
    val hasReleaseViolation = buildReport?.violations?.isNotEmpty() == true

    SettingsBottomSheet(
        isOpen = uiState.showEnvironmentDialog,
        onDismiss = onDismiss,
        title = "Transport & Fail-Closed Audit",
        subtitle = uiState.transportPrivacyLevel,
        icon = Icons.Default.VerifiedUser,
        iconTint = when {
            hasReleaseViolation -> crimsonRed
            uiState.isEnvironmentClean -> emeraldActive
            else -> amberWarning
        },
        iconBgColor = when {
            hasReleaseViolation -> crimsonBg
            uiState.isEnvironmentClean -> emeraldBg
            else -> amberBg
        }
    ) {
        if (buildReport != null) {
            val isStrictClean = buildReport.isFailClosedEnforced && buildReport.violations.isEmpty()
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = if (buildReport.isFailClosedEnforced)
                        "BUILD POLICY: FAIL-CLOSED RELEASE"
                    else
                        "BUILD POLICY: DEBUG SANDBOX",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.6.sp,
                    color = when {
                        buildReport.violations.isNotEmpty() -> crimsonRed
                        isStrictClean -> emeraldActive
                        else -> primaryTeal
                    }
                )
                Text(
                    text = "HTTPS Only: ${if (buildReport.httpsOnlySatisfied) "Yes" else "Dev HTTP"} • " +
                        "SPKI Pinning: ${if (buildReport.certificatePinningActive) "Armed" else "Off"} • " +
                        "Anti-Tamper: ${if (buildReport.antiTamperActive) "Active" else "Alert"} • " +
                        "Play Integrity: ${if (buildReport.playIntegrityConfigured) "Armed" else "Not Linked"}",
                    fontSize = 12.sp,
                    color = textSecondary,
                    lineHeight = 16.sp
                )
            }
        }

        val transportCfg = uiState.transportConfig
        val dnsPolicyLabel = if (buildReport?.isFailClosedEnforced == true) "Strict DoH (No UDP/53)" else "Encrypted DoH"
        val fallbackCount = transportCfg.bridgeUrls.size
        val frontingStatus = if (transportCfg.frontingHost.isNotBlank()) "Armed" else "Auto-Sync Pending"

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = "AUTOMATED TRANSPORT PIPELINE",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = primaryTeal,
                letterSpacing = 0.6.sp
            )
            Text(
                text = "Active Route: ${uiState.activeTransportRoute}",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = textPrimary,
                lineHeight = 17.sp
            )
            Text(
                text = "DNS: $dnsPolicyLabel • Auto-Failover: On (5m cooldown recovery) • " +
                    "Sphinx File Onion: Active • Orbot SOCKS5: Auto on 127.0.0.1:9050 when running • " +
                    "CDN Fronting: $frontingStatus • Verified Bridges: $fallbackCount",
                fontSize = 12.sp,
                color = textSecondary,
                lineHeight = 16.sp
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = "DEVICE ENVIRONMENT CHECKS",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = textSecondary,
                letterSpacing = 0.6.sp
            )
            if (uiState.environmentWarnings.isEmpty()) {
                Text(
                    text = "No USB debugging, active tracers, or external display mirroring detected.",
                    fontSize = 12.5.sp,
                    color = textPrimary,
                    lineHeight = 17.sp
                )
            } else {
                uiState.environmentWarnings.forEach { warning ->
                    Text(
                        text = "• $warning",
                        fontSize = 12.sp,
                        color = amberWarning,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "CONFIGURED SERVICE ENDPOINTS",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = primaryTeal,
                letterSpacing = 0.6.sp
            )
            Text(
                text = "Identity (:8081): ${uiState.identityBaseUrl.ifBlank { "default" }}",
                fontSize = 11.5.sp,
                fontFamily = FontFamily.Monospace,
                color = textPrimary
            )
            Text(
                text = "Messaging (:8082): ${uiState.messagingBaseUrl.ifBlank { "default" }}",
                fontSize = 11.5.sp,
                fontFamily = FontFamily.Monospace,
                color = textPrimary
            )
            Text(
                text = "File Vault (:8083): ${uiState.fileBaseUrl.ifBlank { "default" }}",
                fontSize = 11.5.sp,
                fontFamily = FontFamily.Monospace,
                color = textPrimary
            )
            if (NetworkEnvironmentConfig.isDebugBuild) {
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedButton(
                    onClick = onOpenDevServerUrls,
                    modifier = Modifier.fillMaxWidth().heightIn(min = LithoqMetrics.smallButtonMinHeight),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, primaryTeal)
                ) {
                    Icon(
                        imageVector = Icons.Default.Dns,
                        contentDescription = null,
                        tint = primaryTeal,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Configure Dev Server URLs", color = primaryTeal, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp)
                }
            }
        }

        Button(
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth().heightIn(min = LithoqMetrics.smallButtonMinHeight),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
        ) {
            Text("Done", color = Color.White, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun BackupVaultBottomSheet(
    context: Context,
    uiState: SettingsUiState,
    viewModel: SettingsViewModel
) {
    val primaryTeal = Color(0xFF1E758C)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val borderLight = Color(0xFFE2E8F0)
    val emeraldActive = Color(0xFF059669)
    val emeraldBg = Color(0xFFECFDF5)
    val crimsonRed = Color(0xFFDC2626)
    val crimsonBg = Color(0xFFFEF2F2)

    val clipboardManager = LocalClipboardManager.current
    val vaultStatus = uiState.backupVaultStatus
    val isShredded = vaultStatus?.shredded == true
    val isArmed = vaultStatus?.configured == true && !isShredded
    val isBusy = uiState.isSavingBackupVault || uiState.isShreddingBackupVault
    val enteredWordsCount = uiState.vaultMnemonicInput
        .trim()
        .split(Regex("[\\s,]+"))
        .count { it.isNotBlank() }

    SettingsBottomSheet(
        isOpen = uiState.showBackupVaultDialog,
        onDismiss = { viewModel.setBackupVaultDialogVisible(context, false) },
        title = "Recovery Key Backup",
        subtitle = "Link your 24 recovery words using your unified 6-digit Backup PIN",
        icon = Icons.Default.Lock,
        iconTint = when {
            isShredded -> crimsonRed
            isArmed -> emeraldActive
            else -> primaryTeal
        },
        iconBgColor = when {
            isShredded -> crimsonBg
            isArmed -> emeraldBg
            else -> Color(0xFFE6F4F8)
        },
        isDismissBlocked = isBusy
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = when {
                    isShredded -> "STATUS: PERMANENTLY SHREDDED"
                    isArmed -> "STATUS: ARMED (${vaultStatus?.remainingAttempts ?: 10}/${vaultStatus?.maxAttempts ?: 10} ATTEMPTS LEFT)"
                    else -> "STATUS: NOT CONFIGURED"
                },
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = when {
                    isShredded -> crimsonRed
                    isArmed -> emeraldActive
                    else -> textSecondary
                }
            )
            Text(
                text = when {
                    isShredded -> vaultStatus?.shredReason?.takeIf { it.isNotBlank() }
                        ?: "Your escrowed master seed was destroyed. Re-arm below using your 24 recovery words."
                    isArmed -> "Your encrypted 64-byte master seed is backed up under a 6-digit PIN. 10 wrong PIN guesses trigger auto-shred."
                    else -> "Protect your 64-byte master seed client-side with AES-256-GCM + Argon2id and a 6-digit PIN before resetting devices."
                },
                fontSize = 12.sp,
                color = textSecondary,
                lineHeight = 16.sp
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "24 RECOVERY WORDS ($enteredWordsCount/24)",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = textSecondary
            )
            TextButton(
                onClick = {
                    clipboardManager.getText()?.text?.let { raw ->
                        viewModel.onVaultMnemonicChanged(raw)
                    }
                },
                enabled = !isBusy,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.ContentPaste,
                    contentDescription = "Paste",
                    tint = primaryTeal,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("Paste", color = primaryTeal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        OutlinedTextField(
            value = uiState.vaultMnemonicInput,
            onValueChange = { viewModel.onVaultMnemonicChanged(it) },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Enter or paste your 24 recovery words", fontSize = 12.5.sp) },
            minLines = 3,
            maxLines = 4,
            enabled = !isBusy,
            shape = RoundedCornerShape(12.dp)
        )

        OutlinedTextField(
            value = uiState.vaultPinInput,
            onValueChange = { viewModel.onVaultPinChanged(it) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("New 6-Digit Backup PIN") },
            placeholder = { Text("000000") },
            singleLine = true,
            enabled = !isBusy,
            textStyle = LocalTextStyle.current.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                letterSpacing = 3.sp
            ),
            visualTransformation = if (uiState.isVaultPinVisible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            trailingIcon = {
                IconButton(onClick = { viewModel.toggleVaultPinVisible() }) {
                    Icon(
                        imageVector = if (uiState.isVaultPinVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = "Toggle PIN visibility"
                    )
                }
            },
            shape = RoundedCornerShape(12.dp)
        )

        OutlinedTextField(
            value = uiState.confirmVaultPinInput,
            onValueChange = { viewModel.onConfirmVaultPinChanged(it) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Confirm 6-Digit PIN") },
            placeholder = { Text("000000") },
            singleLine = true,
            enabled = !isBusy,
            textStyle = LocalTextStyle.current.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                letterSpacing = 3.sp
            ),
            visualTransformation = if (uiState.isVaultPinVisible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            shape = RoundedCornerShape(12.dp)
        )

        uiState.backupVaultError?.let { err ->
            SettingsCalloutBanner(
                message = err,
                containerColor = crimsonBg,
                borderColor = crimsonRed.copy(alpha = 0.3f),
                textColor = crimsonRed
            )
        }

        Button(
            onClick = { viewModel.registerBackupVault(context) },
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth().heightIn(min = LithoqMetrics.buttonMinHeight),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
        ) {
            Text(
                text = when {
                    uiState.isSavingBackupVault -> "Encrypting & Arming Vault..."
                    isArmed -> "Update 6-Digit Backup Vault"
                    else -> "Register 6-Digit Backup Vault"
                },
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
        }

        if (isArmed) {
            if (!uiState.showShredConfirmation) {
                OutlinedButton(
                    onClick = { viewModel.setShredConfirmationVisible(true) },
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, crimsonRed.copy(alpha = 0.5f))
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = null,
                        tint = crimsonRed,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Shred Backup Vault Permanently",
                        color = crimsonRed,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                }
            } else {
                OutlinedTextField(
                    value = uiState.shredReasonInput,
                    onValueChange = { viewModel.onShredReasonChanged(it) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Shred Reason (Optional)") },
                    placeholder = { Text("User requested manual vault shredding") },
                    singleLine = true,
                    enabled = !isBusy,
                    shape = RoundedCornerShape(12.dp)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { viewModel.setShredConfirmationVisible(false) },
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Cancel", color = textPrimary)
                    }
                    Button(
                        onClick = { viewModel.shredBackupVault(context) },
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = crimsonRed)
                    ) {
                        Text(
                            text = if (uiState.isShreddingBackupVault) "Shredding..." else "Confirm Shred",
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun AppLockBottomSheets(
    context: Context,
    uiState: SettingsUiState,
    viewModel: SettingsViewModel
) {
    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val tealBorder = Color(0xFFBAE0EA)
    val textPrimary = Color(0xFF0F172A)
    val borderLight = Color(0xFFE2E8F0)
    val amberWarning = Color(0xFFD97706)
    val amberText = Color(0xFF92400E)
    val amberBg = Color(0xFFFFFBEB)
    val crimsonRed = Color(0xFFDC2626)
    val crimsonBg = Color(0xFFFEF2F2)
    val isBusy = uiState.isSavingDuressSettings

    val resolvedMode = when {
        uiState.appLockSheetMode != AppLockSheetMode.NONE -> uiState.appLockSheetMode
        !uiState.isAppLockEnabled -> AppLockSheetMode.SET_PIN
        else -> AppLockSheetMode.CHANGE_PIN
    }
    val needsCurrentPin = when (resolvedMode) {
        AppLockSheetMode.SET_PIN, AppLockSheetMode.NONE -> false
        AppLockSheetMode.CHANGE_PIN,
        AppLockSheetMode.DISABLE_LOCK,
        AppLockSheetMode.EXTEND_TIMEOUT,
        AppLockSheetMode.SET_DURESS,
        AppLockSheetMode.REMOVE_DURESS -> uiState.isAppLockEnabled
    }

    var cooldownRemainingMs by remember {
        mutableLongStateOf(if (uiState.showDuressDialog) DuressSecurityManager.getRemainingLockoutMs(context) else 0L)
    }
    LaunchedEffect(uiState.showDuressDialog, uiState.duressError, cooldownRemainingMs) {
        if (!uiState.showDuressDialog) {
            cooldownRemainingMs = 0L
            return@LaunchedEffect
        }
        val previous = cooldownRemainingMs
        val live = DuressSecurityManager.getRemainingLockoutMs(context)
        if (live != cooldownRemainingMs) {
            cooldownRemainingMs = live
        }
        if (live == 0L && previous > 0L) {
            viewModel.clearAppLockErrorOnCooldownExpired()
        }
        if (live > 0L) {
            delay(1000L)
            val next = DuressSecurityManager.getRemainingLockoutMs(context)
            cooldownRemainingMs = next
            if (next == 0L) {
                viewModel.clearAppLockErrorOnCooldownExpired()
            }
        }
    }
    val isLockedOut = needsCurrentPin && cooldownRemainingMs > 0L
    val cooldownSecs = ((cooldownRemainingMs + 999L) / 1000L).coerceAtLeast(0L)

    val title = when (resolvedMode) {
        AppLockSheetMode.SET_PIN -> "Set 6-Digit App Lock PIN"
        AppLockSheetMode.CHANGE_PIN -> "Change 6-Digit App Lock PIN"
        AppLockSheetMode.DISABLE_LOCK -> "Turn Off App Lock"
        AppLockSheetMode.EXTEND_TIMEOUT -> "Extend Auto-Lock Delay"
        AppLockSheetMode.SET_DURESS ->
            if (uiState.isDuressPinConfigured) "Update 6-Digit Duress PIN" else "Set 6-Digit Duress PIN"
        AppLockSheetMode.REMOVE_DURESS -> "Remove Emergency Duress PIN"
        AppLockSheetMode.NONE -> "App Lock"
    }
    val subtitle = when (resolvedMode) {
        AppLockSheetMode.SET_PIN -> "Confirm your PIN twice so a typo never locks you out"
        AppLockSheetMode.CHANGE_PIN -> "Verify your current PIN before choosing a new 6-digit PIN"
        AppLockSheetMode.DISABLE_LOCK -> "Requires your current PIN and device lock confirmation"
        AppLockSheetMode.EXTEND_TIMEOUT ->
            "Confirm to extend auto-lock to ${uiState.pendingAppLockTimeout?.label ?: "new delay"}"
        AppLockSheetMode.SET_DURESS -> "Silent decoy wipe when entered under coercion"
        AppLockSheetMode.REMOVE_DURESS -> "Your normal App Lock PIN remains active"
        AppLockSheetMode.NONE -> null
    }
    val isDestructiveSheet =
        resolvedMode == AppLockSheetMode.DISABLE_LOCK || resolvedMode == AppLockSheetMode.REMOVE_DURESS
    val sheetIcon = when (resolvedMode) {
        AppLockSheetMode.DISABLE_LOCK -> Icons.Default.LockOpen
        AppLockSheetMode.EXTEND_TIMEOUT -> Icons.Default.Timer
        AppLockSheetMode.SET_DURESS -> Icons.Default.EnhancedEncryption
        AppLockSheetMode.REMOVE_DURESS -> Icons.Default.DeleteOutline
        AppLockSheetMode.CHANGE_PIN -> Icons.Default.Edit
        else -> Icons.Default.Lock
    }
    val iconTint = when {
        isDestructiveSheet -> crimsonRed
        resolvedMode == AppLockSheetMode.SET_DURESS || resolvedMode == AppLockSheetMode.EXTEND_TIMEOUT -> amberWarning
        else -> primaryTeal
    }
    val iconBg = when {
        isDestructiveSheet -> crimsonBg
        resolvedMode == AppLockSheetMode.SET_DURESS || resolvedMode == AppLockSheetMode.EXTEND_TIMEOUT -> amberBg
        else -> tealSoft
    }

    SettingsBottomSheet(
        isOpen = uiState.showDuressDialog,
        onDismiss = { viewModel.setDuressDialogVisible(false) },
        title = title,
        subtitle = subtitle,
        icon = sheetIcon,
        iconTint = iconTint,
        iconBgColor = iconBg,
        isDismissBlocked = isBusy
    ) {
        when (resolvedMode) {
            AppLockSheetMode.SET_PIN -> {
                if (uiState.isAppLockDeviceAuthAvailable && !uiState.isDuressPinConfigured) {
                    SettingsCalloutBanner(
                        message = "Unlock with biometrics defaults ON so fingerprint or device lock stays ready alongside your 6-digit PIN.",
                        containerColor = tealSoft,
                        borderColor = tealBorder,
                        textColor = Color(0xFF145363)
                    )
                }
                AppLockPinField(
                    value = uiState.appLockPinInput,
                    maxDigits = 6,
                    label = "New 6-digit PIN",
                    enabled = !isBusy,
                    onValueChange = { viewModel.onAppLockPinChanged(it) }
                )
                AppLockPinField(
                    value = uiState.confirmAppLockPinInput,
                    maxDigits = 6,
                    label = "Confirm 6-digit PIN",
                    enabled = !isBusy,
                    onValueChange = { viewModel.onConfirmAppLockPinChanged(it) }
                )
            }

            AppLockSheetMode.CHANGE_PIN -> {
                AppLockPinField(
                    value = uiState.currentAppLockPinInput,
                    maxDigits = if (uiState.hasLegacyExtendedAppLockPin) 8 else 6,
                    label = if (uiState.hasLegacyExtendedAppLockPin) {
                        "Current App Lock PIN (6–8 digits)"
                    } else {
                        "Current 6-digit App Lock PIN"
                    },
                    enabled = !isBusy && !isLockedOut,
                    onValueChange = { viewModel.onCurrentAppLockPinChanged(it) }
                )
                AppLockPinField(
                    value = uiState.appLockPinInput,
                    maxDigits = 6,
                    label = "New 6-digit PIN",
                    enabled = !isBusy && !isLockedOut,
                    onValueChange = { viewModel.onAppLockPinChanged(it) }
                )
                AppLockPinField(
                    value = uiState.confirmAppLockPinInput,
                    maxDigits = 6,
                    label = "Confirm new 6-digit PIN",
                    enabled = !isBusy && !isLockedOut,
                    onValueChange = { viewModel.onConfirmAppLockPinChanged(it) }
                )
            }

            AppLockSheetMode.DISABLE_LOCK -> {
                if (uiState.isDuressPinConfigured) {
                    SettingsCalloutBanner(
                        message = "Your Emergency Duress PIN stays dormant while App Lock is off and reactivates if you turn App Lock back on.",
                        containerColor = amberBg,
                        borderColor = amberWarning.copy(alpha = 0.35f),
                        textColor = amberText
                    )
                }
                if (uiState.isAppLockEnabled) {
                    AppLockPinField(
                        value = uiState.currentAppLockPinInput,
                        maxDigits = if (uiState.hasLegacyExtendedAppLockPin) 8 else 6,
                        label = "Current App Lock PIN",
                        enabled = !isBusy && !isLockedOut,
                        onValueChange = { viewModel.onCurrentAppLockPinChanged(it) }
                    )
                }
            }

            AppLockSheetMode.EXTEND_TIMEOUT -> {
                if (uiState.isAppLockEnabled) {
                    AppLockPinField(
                        value = uiState.currentAppLockPinInput,
                        maxDigits = if (uiState.hasLegacyExtendedAppLockPin) 8 else 6,
                        label = "Current App Lock PIN",
                        enabled = !isBusy && !isLockedOut,
                        onValueChange = { viewModel.onCurrentAppLockPinChanged(it) }
                    )
                }
            }

            AppLockSheetMode.SET_DURESS -> {
                SettingsCalloutBanner(
                    message = "Arming a Duress PIN turns Biometric Unlock off automatically so forced biometrics cannot bypass the PIN keypad.",
                    containerColor = amberBg,
                    borderColor = amberWarning.copy(alpha = 0.35f),
                    textColor = amberText
                )
                AppLockPinField(
                    value = uiState.currentAppLockPinInput,
                    maxDigits = if (uiState.hasLegacyExtendedAppLockPin) 8 else 6,
                    label = "Current App Lock PIN",
                    enabled = !isBusy && !isLockedOut,
                    onValueChange = { viewModel.onCurrentAppLockPinChanged(it) }
                )
                AppLockPinField(
                    value = uiState.duressPinInput,
                    maxDigits = 6,
                    label = "New 6-digit Duress PIN (distinct)",
                    enabled = !isBusy && !isLockedOut,
                    onValueChange = { viewModel.onDuressPinChanged(it) }
                )
                AppLockPinField(
                    value = uiState.confirmDuressPinInput,
                    maxDigits = 6,
                    label = "Confirm 6-digit Duress PIN",
                    enabled = !isBusy && !isLockedOut,
                    onValueChange = { viewModel.onConfirmDuressPinChanged(it) }
                )
            }

            AppLockSheetMode.REMOVE_DURESS -> {
                if (uiState.isAppLockEnabled) {
                    AppLockPinField(
                        value = uiState.currentAppLockPinInput,
                        maxDigits = if (uiState.hasLegacyExtendedAppLockPin) 8 else 6,
                        label = "Current App Lock PIN",
                        enabled = !isBusy && !isLockedOut,
                        onValueChange = { viewModel.onCurrentAppLockPinChanged(it) }
                    )
                }
            }

            AppLockSheetMode.NONE -> Unit
        }

        if (isLockedOut) {
            SettingsCalloutBanner(
                message = "Too many wrong PIN attempts. Try again in ${cooldownSecs}s.",
                containerColor = crimsonBg,
                borderColor = crimsonRed.copy(alpha = 0.3f),
                textColor = crimsonRed
            )
        } else {
            uiState.duressError?.let { err ->
                SettingsCalloutBanner(
                    message = err,
                    containerColor = crimsonBg,
                    borderColor = crimsonRed.copy(alpha = 0.3f),
                    textColor = crimsonRed
                )
            }
        }

        val actionLabel = when (resolvedMode) {
            AppLockSheetMode.SET_PIN -> if (isBusy) "Enabling..." else "Enable App Lock"
            AppLockSheetMode.CHANGE_PIN -> if (isBusy) "Updating..." else "Update PIN"
            AppLockSheetMode.DISABLE_LOCK -> if (isBusy) "Turning Off..." else "Confirm & Turn Off App Lock"
            AppLockSheetMode.EXTEND_TIMEOUT -> "Verify & Extend Delay"
            AppLockSheetMode.SET_DURESS -> if (isBusy) "Saving..." else {
                if (uiState.isDuressPinConfigured) "Update Duress PIN" else "Save Duress PIN"
            }
            AppLockSheetMode.REMOVE_DURESS -> if (isBusy) "Removing..." else "Remove Duress PIN Only"
            AppLockSheetMode.NONE -> "Save"
        }

        Button(
            onClick = {
                when (resolvedMode) {
                    AppLockSheetMode.SET_PIN -> viewModel.submitEnableAppLockPin(context)
                    AppLockSheetMode.CHANGE_PIN -> viewModel.submitChangeAppLockPin(context)
                    AppLockSheetMode.DISABLE_LOCK -> viewModel.submitDisableAppLockOnly(context)
                    AppLockSheetMode.EXTEND_TIMEOUT -> viewModel.submitExtendAppLockTimeout(context)
                    AppLockSheetMode.SET_DURESS -> viewModel.submitSetOrChangeDuressPin(context)
                    AppLockSheetMode.REMOVE_DURESS -> viewModel.submitRemoveDuressPinOnly(context)
                    AppLockSheetMode.NONE -> viewModel.setDuressDialogVisible(false)
                }
            },
            enabled = !isBusy && !isLockedOut,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.buttonMinHeight),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isDestructiveSheet) crimsonRed else primaryTeal
            )
        ) {
            Text(
                text = actionLabel,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
        }

        OutlinedButton(
            onClick = { viewModel.setDuressDialogVisible(false) },
            enabled = !isBusy,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.smallButtonMinHeight),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, borderLight)
        ) {
            Text(
                text = if (resolvedMode == AppLockSheetMode.DISABLE_LOCK) "Keep Protected" else "Cancel",
                color = textPrimary,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun AppLockPinField(
    value: String,
    maxDigits: Int,
    label: String,
    enabled: Boolean,
    onValueChange: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF334155)
            )
            Text(
                text = "${value.length}/$maxDigits",
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = Color(0xFF64748B)
            )
        }
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("••••••", color = Color(0xFF94A3B8)) },
            singleLine = true,
            enabled = enabled,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            shape = RoundedCornerShape(12.dp)
        )
    }
}

@Composable
fun ScreenCaptureShieldBottomSheet(
    isOpen: Boolean,
    onDismiss: () -> Unit
) {
    val emeraldActive = Color(0xFF059669)
    val emeraldBg = Color(0xFFECFDF5)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)

    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = onDismiss,
        title = "Capture & Recording Shield",
        subtitle = "Window screenshot & internal audio capture protection",
        icon = Icons.Default.VisibilityOff,
        iconTint = emeraldActive,
        iconBgColor = emeraldBg
    ) {
        Text(
            text = "FLAG_SECURE and ALLOW_CAPTURE_BY_NONE are permanently active across Lithoq. System screenshots, screen recordings, app-switcher thumbnails, and internal playback audio capture by other apps remain blocked automatically.",
            fontSize = 12.5.sp,
            color = textPrimary,
            lineHeight = 18.sp
        )

        Button(
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth().heightIn(min = LithoqMetrics.smallButtonMinHeight),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E758C))
        ) {
            Text("Got it", color = Color.White, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun LogoutConfirmBottomSheet(
    isOpen: Boolean,
    onDismiss: () -> Unit,
    onConfirmLogout: () -> Unit
) {
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val crimsonRed = Color(0xFFDC2626)

    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = onDismiss,
        title = "Log Out of This Device?",
        subtitle = "Clears active local keys & session tokens",
        icon = Icons.AutoMirrored.Filled.Logout,
        iconTint = textPrimary,
        iconBgColor = Color(0xFFF1F5F9)
    ) {
        Text(
            text = "You will be signed out of Lithoq on this device and local session credentials will be cleared. Make sure you have saved your 24 recovery words or configured your Backup Vault.",
            fontSize = 13.sp,
            color = textSecondary,
            lineHeight = 18.sp
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.weight(1f).heightIn(min = LithoqMetrics.smallButtonMinHeight),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Cancel", color = textPrimary, fontWeight = FontWeight.SemiBold)
            }
            Button(
                onClick = onConfirmLogout,
                modifier = Modifier.weight(1f).heightIn(min = LithoqMetrics.smallButtonMinHeight),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = crimsonRed)
            ) {
                Text("Log Out", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun SovereignPinConfirmationField(
    pin: String,
    isPinVisible: Boolean,
    enabled: Boolean = true,
    label: String = "8-Digit Sovereign PIN",
    placeholder: String = "Enter 8-digit Sovereign PIN (or App Lock PIN)",
    onPinChange: (String) -> Unit,
    onToggleVisibility: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = pin,
        onValueChange = { raw -> onPinChange(raw.filter(Char::isDigit).take(8)) },
        modifier = modifier.fillMaxWidth(),
        label = { Text(label) },
        placeholder = { Text(placeholder, fontSize = 12.5.sp) },
        singleLine = true,
        enabled = enabled,
        textStyle = LocalTextStyle.current.copy(
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.5.sp
        ),
        visualTransformation = if (isPinVisible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        trailingIcon = {
            IconButton(onClick = onToggleVisibility, enabled = enabled) {
                Icon(
                    imageVector = if (isPinVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = if (isPinVisible) "Hide PIN" else "Show PIN"
                )
            }
        },
        shape = RoundedCornerShape(12.dp)
    )
}

@Composable
fun RecoveryPhraseExportBottomSheet(
    context: Context,
    uiState: SettingsUiState,
    viewModel: SettingsViewModel
) {
    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val emeraldActive = Color(0xFF059669)
    val emeraldBg = Color(0xFFECFDF5)
    val amberWarning = Color(0xFFD97706)
    val amberBg = Color(0xFFFFFBEB)
    val crimsonRed = Color(0xFFDC2626)
    val crimsonBg = Color(0xFFFEF2F2)
    val surfaceMuted = Color(0xFFF4F6F8)
    val scope = rememberCoroutineScope()

    val isRevealed = uiState.exportedRecoveryWords.size == 24
    val isBusy = uiState.isVerifyingRecoveryPhrase

    SettingsBottomSheet(
        isOpen = uiState.showRecoveryPhraseSheet,
        onDismiss = { if (!isBusy) viewModel.dismissRecoveryPhraseExportSheet() },
        title = "24-Word Recovery Phrase",
        subtitle = if (isRevealed) {
            "Screenshots and screen capture are blocked"
        } else {
            "Fresh Biometric + PIN confirmation required"
        },
        icon = Icons.Default.Key,
        iconTint = if (isRevealed) emeraldActive else primaryTeal,
        iconBgColor = if (isRevealed) emeraldBg else tealSoft,
        isDismissBlocked = isBusy
    ) {
        if (!isRevealed) {
            SettingsCalloutBanner(
                message = "Your 24 recovery words give full access to restore your identity keys and messages. Confirm with both your device Biometric and 8-digit Sovereign PIN to decrypt them from hardware KeyStore.",
                containerColor = amberBg,
                borderColor = amberWarning.copy(alpha = 0.35f),
                textColor = Color(0xFF92400E)
            )

            if (!uiState.hasLocalRecoveryPhraseSealed && !uiState.isDemoMode) {
                SettingsCalloutBanner(
                    message = "This installation does not yet hold hardware-sealed phrase entropy. Open Recovery key backup first to verify & seal your 24 words.",
                    containerColor = surfaceMuted,
                    borderColor = Color(0xFFE2E8F0),
                    textColor = textPrimary
                )
            }

            SovereignPinConfirmationField(
                pin = uiState.recoveryPhrasePinInput,
                isPinVisible = uiState.isRecoveryPhrasePinVisible,
                enabled = !isBusy,
                onPinChange = { viewModel.onRecoveryPhrasePinChanged(it) },
                onToggleVisibility = { viewModel.toggleRecoveryPhrasePinVisibility() }
            )

            uiState.recoveryPhraseError?.let { err ->
                SettingsCalloutBanner(
                    message = err,
                    containerColor = crimsonBg,
                    borderColor = crimsonRed.copy(alpha = 0.3f),
                    textColor = crimsonRed
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { viewModel.dismissRecoveryPhraseExportSheet() },
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f).heightIn(min = LithoqMetrics.smallButtonMinHeight),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Cancel", color = textPrimary, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = { viewModel.revealRecoveryPhraseWords(context) },
                    enabled = !isBusy && (uiState.recoveryPhrasePinInput.length >= 6 || uiState.isDemoMode),
                    modifier = Modifier.weight(1.4f).heightIn(min = LithoqMetrics.smallButtonMinHeight),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                ) {
                    Text(
                        text = if (isBusy) "Verifying..." else "Reveal 24 Words",
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        } else {
            SettingsCalloutBanner(
                message = "Write these 24 words down in exact order offline. Never store them in plaintext cloud notes.",
                containerColor = emeraldBg,
                borderColor = emeraldActive.copy(alpha = 0.3f),
                textColor = Color(0xFF065F46)
            )

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val words = uiState.exportedRecoveryWords
                for (row in 0 until 12) {
                    val leftIdx = row
                    val rightIdx = row + 12
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(surfaceMuted)
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = "${leftIdx + 1}. ${words.getOrElse(leftIdx) { "" }}",
                                fontSize = 12.5.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                color = textPrimary
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(surfaceMuted)
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = "${rightIdx + 1}. ${words.getOrElse(rightIdx) { "" }}",
                                fontSize = 12.5.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                color = textPrimary
                            )
                        }
                    }
                }
            }

            OutlinedButton(
                onClick = {
                    val joined = uiState.exportedRecoveryWords.joinToString(" ")
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    if (cm != null) {
                        val clip = ClipData.newPlainText("Lithoq Recovery Phrase", joined)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            clip.description.extras = PersistableBundle().apply {
                                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                            }
                        }
                        cm.setPrimaryClip(clip)
                        android.widget.Toast.makeText(
                            context,
                            "24 words copied privately (auto-clears in 30s).",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                        scope.launch {
                            delay(30_000L)
                            runCatching {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                    cm.clearPrimaryClip()
                                } else {
                                    cm.setPrimaryClip(ClipData.newPlainText("", ""))
                                }
                            }
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = LithoqMetrics.smallButtonMinHeight),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, primaryTeal)
            ) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = null,
                    tint = primaryTeal,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Copy 24 Words (Auto-Clear 30s)",
                    color = primaryTeal,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp
                )
            }

            Button(
                onClick = { viewModel.dismissRecoveryPhraseExportSheet() },
                modifier = Modifier.fillMaxWidth().heightIn(min = LithoqMetrics.smallButtonMinHeight),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
            ) {
                Text("Hide & Close", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun DeactivateAccountBottomSheet(
    isOpen: Boolean,
    isDeactivating: Boolean,
    pin: String,
    isPinVisible: Boolean,
    errorMessage: String?,
    onPinChange: (String) -> Unit,
    onTogglePinVisibility: () -> Unit,
    onDismiss: () -> Unit,
    onConfirmDeactivate: () -> Unit
) {
    val textPrimary = Color(0xFF0F172A)
    val crimsonRed = Color(0xFFDC2626)
    val crimsonBg = Color(0xFFFEF2F2)

    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = onDismiss,
        title = "Deactivate Sovereign Account?",
        subtitle = "30-day deactivation grace window",
        icon = Icons.Default.DeleteOutline,
        iconTint = crimsonRed,
        iconBgColor = crimsonBg,
        isDismissBlocked = isDeactivating
    ) {
        SettingsCalloutBanner(
            message = "Your account will be immediately deactivated and all active sessions will be terminated. You can log back in within 30 days to reactivate before permanent deletion. Confirm with your Biometric + Sovereign PIN.",
            containerColor = crimsonBg,
            borderColor = crimsonRed.copy(alpha = 0.3f),
            textColor = textPrimary
        )

        SovereignPinConfirmationField(
            pin = pin,
            isPinVisible = isPinVisible,
            enabled = !isDeactivating,
            onPinChange = onPinChange,
            onToggleVisibility = onTogglePinVisibility
        )

        if (!errorMessage.isNullOrBlank()) {
            SettingsCalloutBanner(
                message = errorMessage,
                containerColor = crimsonBg,
                borderColor = crimsonRed.copy(alpha = 0.3f),
                textColor = crimsonRed
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onDismiss,
                enabled = !isDeactivating,
                modifier = Modifier.weight(1f).heightIn(min = LithoqMetrics.smallButtonMinHeight),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Cancel", color = textPrimary, fontWeight = FontWeight.SemiBold)
            }
            Button(
                onClick = onConfirmDeactivate,
                enabled = !isDeactivating && pin.length >= 6,
                modifier = Modifier.weight(1f).heightIn(min = LithoqMetrics.smallButtonMinHeight),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = crimsonRed)
            ) {
                Text(
                    text = if (isDeactivating) "Deactivating..." else "Deactivate",
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
        }
    }
}
