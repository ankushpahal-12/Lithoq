package app.platform.client.ui.screens.settings.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.ui.screens.settings.SettingsUiState
import app.platform.client.ui.theme.LithoqMetrics

/**
 * Dedicated Call Privacy & Option A Blind Call Tokens (`wk_...`) screen.
 * Strictly cardless, pure #FFFFFF canvas, edge-to-edge flat rows, zero borders below text.
 */
@Composable
fun CallPrivacyScreen(
    uiState: SettingsUiState,
    onBackClick: () -> Unit,
    onTogglePreferBlindTokens: (Boolean) -> Unit,
    onToggleStrictBlindOnly: (Boolean) -> Unit,
    onSyncCallTokens: () -> Unit,
    onRotateCallToken: () -> Unit,
    onEnableRelayOnly: () -> Unit,
    onRequestEnableDirectP2P: () -> Unit,
    onToggleUseCbrOpus: (Boolean) -> Unit,
    onOpenFullScreenIntentSettings: () -> Unit,
    onToggleSaveLocalHistory: (Boolean) -> Unit
) {
    val primaryTeal = Color(0xFF1E758C)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val emeraldActive = Color(0xFF059669)
    val amberWarning = Color(0xFFD97706)
    val borderLight = Color(0xFFE2E8F0)

    val callPrivacy = uiState.callPrivacy
    val ownTokenPreview = maskWakeupToken(callPrivacy.ownCallWakeupToken)
    val fullScreenAllowed = uiState.notifications.fullScreenCallIntentGranted
    val syncedPeers = uiState.syncedCallTokenPeersCount

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
    ) {
        SettingsStickyTopBar(
            title = "Call Privacy",
            subtitle = "IP protection, blind routing & media security",
            onBackClick = onBackClick
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // Section 1: Option A Blind Call Tokens (wk_...)
            SettingsCategoryCard(title = "BLIND CALL TOKENS (OPTION A)", borderColor = borderLight) {
                CallPrivacySwitchRow(
                    icon = Icons.Default.Lock,
                    title = "Blind Call Routing (wk_...)",
                    subtitle = "Route call push wakeups using anonymous wk_... aliases and encrypted LQCI invites.",
                    checked = callPrivacy.preferBlindCallTokens,
                    accentColor = primaryTeal,
                    onCheckedChange = onTogglePreferBlindTokens
                )

                CallPrivacySwitchRow(
                    icon = Icons.Default.Security,
                    title = "Strict Blind-Only Mode",
                    subtitle = "Fail closed instead of using account-keyed wakeups if a peer has not synced a wk_... token.",
                    checked = callPrivacy.requireBlindCallTokensStrictly,
                    enabled = callPrivacy.preferBlindCallTokens,
                    accentColor = primaryTeal,
                    onCheckedChange = onToggleStrictBlindOnly
                )

                CallPrivacyActionRow(
                    icon = Icons.Default.Sync,
                    title = "Sync Call Tokens With Contacts",
                    subtitle = buildString {
                        append("$syncedPeers contact${if (syncedPeers == 1) "" else "s"} synced")
                        if (ownTokenPreview != null) {
                            append(" • Active $ownTokenPreview")
                        } else {
                            append(" • Waiting for push channel")
                        }
                    },
                    actionLabel = "Sync Now",
                    actionColor = primaryTeal,
                    isLoading = uiState.isSyncingCallTokens,
                    enabled = !uiState.isSyncingCallTokens && !uiState.isRotatingCallToken,
                    onClick = onSyncCallTokens
                )

                CallPrivacyActionRow(
                    icon = Icons.Default.Refresh,
                    title = "Rotate My Blind Call Token",
                    subtitle = "Generates a fresh wk_... server alias and redistributes it E2EE to active contacts.",
                    actionLabel = "Rotate",
                    actionColor = primaryTeal,
                    isLoading = uiState.isRotatingCallToken,
                    enabled = !uiState.isSyncingCallTokens && !uiState.isRotatingCallToken,
                    onClick = onRotateCallToken
                )
            }

            // Section 2: IP Privacy & Media Hardening
            SettingsCategoryCard(title = "IP PRIVACY & MEDIA HARDENING", borderColor = borderLight) {
                CallPrivacySwitchRow(
                    icon = Icons.Default.Shield,
                    title = "Relay-Only IP Privacy",
                    subtitle = "Force WebRTC media through TURN relay servers so your network IP stays hidden.",
                    checked = callPrivacy.relayOnlyIpPrivacy,
                    accentColor = emeraldActive,
                    onCheckedChange = { enabled ->
                        if (enabled) onEnableRelayOnly() else onRequestEnableDirectP2P()
                    }
                )

                CallPrivacySwitchRow(
                    icon = Icons.Default.VerifiedUser,
                    title = "Direct P2P for Verified Contacts",
                    subtitle = "Use lower-latency direct ICE for verified keys only (discloses your IP address to them).",
                    checked = callPrivacy.allowDirectP2PForVerifiedContact,
                    accentColor = amberWarning,
                    onCheckedChange = { allowDirect ->
                        if (allowDirect) onRequestEnableDirectP2P() else onEnableRelayOnly()
                    }
                )

                CallPrivacySwitchRow(
                    icon = Icons.Default.VolumeUp,
                    title = "Constant-Bitrate Audio (CBR)",
                    subtitle = "Locks Opus audio frame sizing to resist variable-bitrate speech traffic analysis.",
                    checked = callPrivacy.useCbrOpus,
                    accentColor = primaryTeal,
                    onCheckedChange = onToggleUseCbrOpus
                )
            }

            // Section 3: Alerts & Local History
            SettingsCategoryCard(title = "ALERTS & CALL LOGS", borderColor = borderLight) {
                CallPrivacyActionRow(
                    icon = Icons.Default.NotificationsActive,
                    title = "Lockscreen Full-Screen Call Alerts",
                    subtitle = "Android USE_FULL_SCREEN_INTENT permission for ringing calls on a locked screen.",
                    actionLabel = if (fullScreenAllowed) "Allowed" else "Restricted",
                    actionColor = if (fullScreenAllowed) emeraldActive else amberWarning,
                    onClick = onOpenFullScreenIntentSettings
                )

                CallPrivacySwitchRow(
                    icon = Icons.Default.Call,
                    title = "Save Local Call History",
                    subtitle = "Store call history locally inside encrypted SQLCipher storage (zero server call logs).",
                    checked = uiState.saveLocalCallHistory,
                    accentColor = primaryTeal,
                    onCheckedChange = onToggleSaveLocalHistory
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun CallPrivacySwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    accentColor: Color,
    onCheckedChange: (Boolean) -> Unit
) {
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.55f)
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accentColor,
            modifier = Modifier.size(20.dp)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                color = textPrimary,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = textSecondary,
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = accentColor,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = Color(0xFFCBD5E1)
            )
        )
    }
}

@Composable
private fun CallPrivacyActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    actionLabel: String,
    actionColor: Color,
    isLoading: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val textMuted = Color(0xFF94A3B8)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.55f)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = actionColor,
            modifier = Modifier.size(20.dp)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                color = textPrimary,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = textSecondary,
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
        }
        if (isLoading) {
            CircularProgressIndicator(
                color = actionColor,
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp
            )
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = actionLabel,
                    color = actionColor,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = textMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
fun DirectP2PConfirmBottomSheet(
    isOpen: Boolean,
    onDismiss: () -> Unit,
    onConfirmAllowDirectP2P: () -> Unit
) {
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val amberWarning = Color(0xFFD97706)
    val amberBg = Color(0xFFFFFBEB)

    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = onDismiss,
        title = "Allow Direct P2P for Verified Contacts?",
        subtitle = "IP address disclosure confirmation",
        icon = Icons.Default.Warning,
        iconTint = amberWarning,
        iconBgColor = amberBg
    ) {
        Text(
            text = "Enabling direct peer-to-peer ICE candidates for verified contacts lets encrypted audio and video travel directly between your devices without TURN relay latency, which discloses your IP address to verified contacts during calls. Unverified contacts remain forced through TURN relay.",
            fontSize = 13.sp,
            color = textSecondary,
            lineHeight = 18.5.sp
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
                Text("Keep Relay-Only", color = textPrimary, fontWeight = FontWeight.SemiBold)
            }
            Button(
                onClick = onConfirmAllowDirectP2P,
                modifier = Modifier.weight(1f).heightIn(min = LithoqMetrics.smallButtonMinHeight),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = amberWarning)
            ) {
                Text("Allow Direct P2P", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
    }
}

private fun maskWakeupToken(token: String?): String? {
    val clean = token?.trim()?.takeIf { it.isNotBlank() } ?: return null
    return if (clean.length > 10) {
        "${clean.take(7)}...${clean.takeLast(4)}"
    } else {
        clean
    }
}
