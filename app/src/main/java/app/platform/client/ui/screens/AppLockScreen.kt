package app.platform.client.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EnhancedEncryption
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.ui.screens.settings.SettingsUiState
import app.platform.client.ui.screens.settings.components.SettingsStickyTopBar
import app.platform.client.ui.theme.LithoqMetrics

/**
 * Dedicated App Lock & Emergency Duress PIN screen.
 * Pure #FFFFFF cardless layout matching Lithoq's modern Settings sub-screens.
 */
@Composable
fun AppLockScreen(
    uiState: SettingsUiState,
    onBackClick: () -> Unit,
    onToggleMasterAppLock: (wantEnabled: Boolean) -> Unit,
    onSelectTimeout: (DuressSecurityManager.AppLockTimeout) -> Unit,
    onOpenChangeAppLockPin: () -> Unit,
    onToggleBiometricUnlock: (Boolean) -> Unit,
    onOpenConfigureDuressPin: () -> Unit,
    onOpenRemoveDuressPinOnly: () -> Unit
) {
    val primaryTeal = Color(0xFF1E758C)
    val primaryTealDark = Color(0xFF145363)
    val tealSoft = Color(0xFFE6F4F8)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val textMuted = Color(0xFF94A3B8)
    val borderLight = Color(0xFFE2E8F0)
    val dividerColor = Color(0xFFF1F5F9)
    val surfaceTile = Color(0xFFF8FAFC)
    val emeraldActive = Color(0xFF059669)
    val emeraldBg = Color(0xFFECFDF5)
    val amberWarning = Color(0xFFD97706)
    val amberText = Color(0xFF92400E)
    val amberBg = Color(0xFFFFFBEB)
    val amberBorder = Color(0xFFFDE68A)
    val crimsonRed = Color(0xFFDC2626)

    val appLockOn = uiState.isAppLockEnabled
    val duressOn = uiState.isDuressPinConfigured
    val bioOn = uiState.isBiometricUnlockEnabled && appLockOn
    val isBusy = uiState.isSavingDuressSettings

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
    ) {
        SettingsStickyTopBar(
            title = "App lock",
            subtitle = "Local unlock PIN, biometrics & duress wipe",
            onBackClick = onBackClick
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp)
        ) {
            // Flat Hero Status Strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (appLockOn) emeraldBg else tealSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (appLockOn) Icons.Default.Lock else Icons.Default.LockOpen,
                        contentDescription = null,
                        tint = if (appLockOn) emeraldActive else primaryTeal,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = if (appLockOn) {
                            "App Lock Active • ${uiState.appLockTimeout.label}"
                        } else {
                            "App Lock Off"
                        },
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = textPrimary
                    )
                    Text(
                        text = if (appLockOn) {
                            "Lock-screen message & caller previews stay hidden automatically."
                        } else {
                            "Lock Lithoq with a 6-digit PIN and auto-hide lock-screen notifications."
                        },
                        fontSize = 12.sp,
                        color = textSecondary,
                        lineHeight = 16.5.sp
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = dividerColor)

            // Section 1: APP LOCK
            SectionHeader(title = "APP LOCK", color = textSecondary)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !isBusy) { onToggleMasterAppLock(!appLockOn) }
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Require PIN to open Lithoq",
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = textPrimary
                    )
                    Text(
                        text = if (appLockOn) {
                            if (uiState.hasLegacyExtendedAppLockPin) {
                                "Enabled (older 6–8 digit PIN active)"
                            } else {
                                "Enabled (6-digit local PIN)"
                            }
                        } else {
                            "Set a 6-digit PIN with confirmation"
                        },
                        fontSize = 12.sp,
                        color = textSecondary
                    )
                }
                Switch(
                    checked = appLockOn,
                    onCheckedChange = { if (!isBusy) onToggleMasterAppLock(it) },
                    enabled = !isBusy,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = primaryTeal,
                        uncheckedThumbColor = Color.White,
                        uncheckedTrackColor = Color(0xFFCBD5E1),
                        uncheckedBorderColor = Color.Transparent
                    )
                )
            }

            if (appLockOn && uiState.hasLegacyExtendedAppLockPin) {
                AppLockCallout(
                    icon = Icons.Default.Warning,
                    text = "You're using an older 6–8 digit PIN. Update your PIN below to switch to fast 6-dot auto-unlock.",
                    containerColor = amberBg,
                    borderColor = amberBorder,
                    contentColor = amberText,
                    iconTint = amberWarning
                )
            }

            // Auto-lock delay pills
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Auto-lock after",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = textPrimary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    DuressSecurityManager.AppLockTimeout.entries.forEach { option ->
                        val selected = uiState.appLockTimeout == option
                        val shortLabel = when (option) {
                            DuressSecurityManager.AppLockTimeout.IMMEDIATE -> "Now"
                            DuressSecurityManager.AppLockTimeout.ONE_MINUTE -> "1 min"
                            DuressSecurityManager.AppLockTimeout.FIVE_MINUTES -> "5 min"
                            DuressSecurityManager.AppLockTimeout.FIFTEEN_MINUTES -> "15 min"
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (selected) tealSoft else surfaceTile)
                                .border(
                                    width = 1.dp,
                                    color = if (selected) primaryTeal else borderLight,
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .clickable(enabled = !isBusy) { onSelectTimeout(option) }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = shortLabel,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (selected) primaryTeal else textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Text(
                    text = if (appLockOn) {
                        "Lengthening auto-lock delay requires Current PIN + Biometric verification."
                    } else {
                        "Default delay applied once you enable App Lock."
                    },
                    fontSize = 11.5.sp,
                    color = textSecondary,
                    lineHeight = 16.sp
                )
            }

            // Change 6-digit PIN row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (appLockOn) 1f else 0.45f)
                    .clickable(enabled = appLockOn && !isBusy) { onOpenChangeAppLockPin() }
                    .padding(horizontal = 20.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(tealSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = null,
                        tint = primaryTeal,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Change 6-digit App Lock PIN",
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = textPrimary
                    )
                    Text(
                        text = "Verify current PIN before choosing a new 6-digit PIN",
                        fontSize = 12.sp,
                        color = textSecondary
                    )
                }
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = textMuted,
                    modifier = Modifier.size(20.dp)
                )
            }

            HorizontalDivider(
                thickness = 1.dp,
                color = dividerColor,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
            )

            // Section 2: UNLOCK SECURITY
            SectionHeader(title = "UNLOCK SECURITY", color = textSecondary)

            val bioSwitchEnabled = appLockOn && uiState.isAppLockDeviceAuthAvailable && !isBusy
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (appLockOn && uiState.isAppLockDeviceAuthAvailable) 1f else 0.5f)
                    .clickable(enabled = bioSwitchEnabled) { onToggleBiometricUnlock(!bioOn) }
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Fingerprint,
                    contentDescription = null,
                    tint = if (bioOn) primaryTeal else textSecondary,
                    modifier = Modifier.size(22.dp)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Unlock with biometrics",
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = textPrimary
                    )
                    Text(
                        text = when {
                            !uiState.isAppLockDeviceAuthAvailable ->
                                "Enroll a fingerprint or screen lock in Android Settings to use biometrics"
                            bioOn ->
                                "Fingerprint / device lock shown on the unlock keypad"
                            else ->
                                "PIN-only unlock (biometric prompt hidden)"
                        },
                        fontSize = 12.sp,
                        color = textSecondary,
                        lineHeight = 16.sp
                    )
                }
                Switch(
                    checked = bioOn,
                    onCheckedChange = { if (bioSwitchEnabled) onToggleBiometricUnlock(it) },
                    enabled = bioSwitchEnabled,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = primaryTeal,
                        uncheckedThumbColor = Color.White,
                        uncheckedTrackColor = Color(0xFFCBD5E1),
                        uncheckedBorderColor = Color.Transparent
                    )
                )
            }

            if (appLockOn && duressOn && bioOn) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(amberBg)
                        .border(1.dp, amberBorder, RoundedCornerShape(12.dp))
                        .padding(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = amberWarning,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Coercion warning",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = amberText
                            )
                        }
                        Text(
                            text = "Biometric unlock bypasses the PIN pad. Anyone forcing your fingerprint can unlock Lithoq without reaching your Duress PIN.",
                            fontSize = 12.sp,
                            color = amberText,
                            lineHeight = 17.sp
                        )
                        TextButton(
                            onClick = { onToggleBiometricUnlock(false) },
                            enabled = !isBusy
                        ) {
                            Text(
                                text = "Turn Off Biometrics Now",
                                color = amberText,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.5.sp
                            )
                        }
                    }
                }
            }

            AppLockCallout(
                icon = Icons.Default.NotificationsOff,
                text = if (appLockOn) {
                    "Lock-screen privacy active: sender names, message previews, and incoming caller identity remain redacted on your lock screen."
                } else {
                    "Lock-screen privacy: turning on App Lock automatically redacts message and call previews on your lock screen."
                },
                containerColor = tealSoft,
                borderColor = Color(0xFFBAE0EA),
                contentColor = primaryTealDark,
                iconTint = primaryTeal
            )

            HorizontalDivider(
                thickness = 1.dp,
                color = dividerColor,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
            )

            // Section 3: EMERGENCY / DURESS PIN
            SectionHeader(title = "EMERGENCY / DURESS PIN", color = textSecondary)

            if (!appLockOn) {
                AppLockCallout(
                    icon = Icons.Default.Shield,
                    text = if (duressOn) {
                        "Your Emergency Duress PIN is currently dormant because App Lock is off. Re-enable App Lock above so the unlock keypad appears on launch."
                    } else {
                        "Enable App Lock above first so the PIN keypad appears on launch before configuring an Emergency Duress PIN."
                    },
                    containerColor = surfaceTile,
                    borderColor = borderLight,
                    contentColor = textSecondary,
                    iconTint = textSecondary
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (appLockOn) 1f else 0.45f)
                    .clickable(enabled = appLockOn && !isBusy) { onOpenConfigureDuressPin() }
                    .padding(horizontal = 20.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (duressOn) amberBg else dividerColor),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.EnhancedEncryption,
                        contentDescription = null,
                        tint = if (duressOn) amberWarning else textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = if (duressOn) "Change Emergency Duress PIN" else "Set 6-digit Duress PIN",
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = textPrimary
                    )
                    Text(
                        text = if (duressOn) {
                            "Armed • Silent decoy wipe if entered under coercion"
                        } else {
                            "Optional second 6-digit PIN that wipes keys & loads decoy chats"
                        },
                        fontSize = 12.sp,
                        color = textSecondary,
                        lineHeight = 16.sp
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (duressOn) amberBg else dividerColor)
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (duressOn) "Armed" else "Off",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (duressOn) amberText else textSecondary
                    )
                }
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = textMuted,
                    modifier = Modifier.size(20.dp)
                )
            }

            if (duressOn) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp)
                ) {
                    OutlinedButton(
                        onClick = onOpenRemoveDuressPinOnly,
                        enabled = !isBusy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = LithoqMetrics.smallButtonMinHeight),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, crimsonRed.copy(alpha = 0.45f))
                    ) {
                        Text(
                            text = "Remove Duress PIN Only",
                            color = crimsonRed,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(
    title: String,
    color: Color
) {
    Text(
        text = title,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.7.sp,
        color = color,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 6.dp)
    )
}

@Composable
private fun AppLockCallout(
    icon: ImageVector,
    text: String,
    containerColor: Color,
    borderColor: Color,
    contentColor: Color,
    iconTint: Color
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(containerColor)
            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
            .padding(horizontal = 13.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(16.dp)
        )
        Text(
            text = text,
            fontSize = 12.sp,
            color = contentColor,
            lineHeight = 17.sp,
            modifier = Modifier.weight(1f)
        )
    }
}
