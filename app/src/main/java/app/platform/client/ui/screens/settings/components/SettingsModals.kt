package app.platform.client.ui.screens.settings.components

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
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
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.security.suicide.DuressSecurityManager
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
fun DuressPinBottomSheet(
    context: Context,
    uiState: SettingsUiState,
    viewModel: SettingsViewModel
) {
    val primaryTeal = Color(0xFF1E758C)
    val amberWarning = Color(0xFFD97706)
    val amberBg = Color(0xFFFFFBEB)
    val crimsonRed = Color(0xFFDC2626)
    val crimsonBg = Color(0xFFFEF2F2)
    val isBusy = uiState.isSavingDuressSettings

    SettingsBottomSheet(
        isOpen = uiState.showDuressDialog,
        onDismiss = { viewModel.setDuressDialogVisible(false) },
        title = "App Lock & Duress PIN",
        subtitle = "Plausible-deniability protection on unlock, login & restore",
        icon = Icons.Default.EnhancedEncryption,
        iconTint = primaryTeal,
        iconBgColor = Color(0xFFE6F4F8),
        isDismissBlocked = isBusy
    ) {
        SettingsCalloutBanner(
            message = "Entering your Duress PIN at app unlock, login, or encrypted chat download silently destroys local StrongBox split-shares, real E2EE keys, and cloud backups while displaying harmless decoy chats.",
            containerColor = amberBg,
            borderColor = amberWarning.copy(alpha = 0.35f),
            textColor = Color(0xFF92400E)
        )

        if (uiState.isAppLockEnabled) {
            OutlinedTextField(
                value = uiState.currentAppLockPinInput,
                onValueChange = { viewModel.onCurrentAppLockPinChanged(it) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Current App Unlock PIN (required to edit or disable)") },
                singleLine = true,
                enabled = !isBusy,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                shape = RoundedCornerShape(12.dp)
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Auto-Lock Timeout",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF334155)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DuressSecurityManager.AppLockTimeout.entries.forEach { option ->
                    val selected = uiState.appLockTimeout == option
                    val shortLabel = when (option) {
                        DuressSecurityManager.AppLockTimeout.IMMEDIATE -> "Now"
                        DuressSecurityManager.AppLockTimeout.ONE_MINUTE -> "1 min"
                        DuressSecurityManager.AppLockTimeout.FIVE_MINUTES -> "5 min"
                        DuressSecurityManager.AppLockTimeout.FIFTEEN_MINUTES -> "15 min"
                    }
                    FilterChip(
                        selected = selected,
                        onClick = { viewModel.selectAppLockTimeout(context, option) },
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f),
                        label = {
                            Text(
                                text = shortLabel,
                                fontSize = 11.5.sp,
                                maxLines = 1
                            )
                        }
                    )
                }
            }
        }

        OutlinedTextField(
            value = uiState.appLockPinInput,
            onValueChange = { viewModel.onAppLockPinChanged(it) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("App Unlock PIN (6–8 digits, optional)") },
            singleLine = true,
            enabled = !isBusy,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            shape = RoundedCornerShape(12.dp)
        )

        OutlinedTextField(
            value = uiState.duressPinInput,
            onValueChange = { viewModel.onDuressPinChanged(it) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Duress PIN (6–8 digits, distinct)") },
            singleLine = true,
            enabled = !isBusy,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            shape = RoundedCornerShape(12.dp)
        )

        OutlinedTextField(
            value = uiState.confirmDuressPinInput,
            onValueChange = { viewModel.onConfirmDuressPinChanged(it) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Confirm Duress PIN") },
            singleLine = true,
            enabled = !isBusy,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            shape = RoundedCornerShape(12.dp)
        )

        uiState.duressError?.let { err ->
            SettingsCalloutBanner(
                message = err,
                containerColor = crimsonBg,
                borderColor = crimsonRed.copy(alpha = 0.3f),
                textColor = crimsonRed
            )
        }

        Button(
            onClick = { viewModel.saveAppLockAndDuressSettings(context) },
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth().heightIn(min = LithoqMetrics.buttonMinHeight),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
        ) {
            Text(
                text = if (isBusy) "Saving..." else "Save Lock & Duress PIN",
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
        }

        if (uiState.isAppLockEnabled || uiState.isDuressPinConfigured) {
            OutlinedButton(
                onClick = { viewModel.clearAppLockAndDuress(context) },
                enabled = !isBusy,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, crimsonRed.copy(alpha = 0.5f))
            ) {
                Text("Disable App Lock & Clear Duress PIN", color = crimsonRed, fontSize = 12.5.sp)
            }
        }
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
fun DeactivateAccountBottomSheet(
    isOpen: Boolean,
    isDeactivating: Boolean,
    onDismiss: () -> Unit,
    onConfirmDeactivate: () -> Unit
) {
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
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
            message = "Your account will be immediately deactivated and all active sessions will be terminated. You can log back in within 30 days to reactivate before permanent deletion.",
            containerColor = crimsonBg,
            borderColor = crimsonRed.copy(alpha = 0.3f),
            textColor = textPrimary
        )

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
                enabled = !isDeactivating,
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
