package app.platform.client.ui.screens.settings.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.EnhancedEncryption
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.ui.screens.settings.SettingsUiState

/**
 * Dedicated Settings sub-screen for Encryption Keys, 6-Digit Backup Key Vault,
 * Encrypted Chat Custody, and App Lock / Duress PINs.
 *
 * Prekey rotation, Key Transparency verification, and continuity audits run silently in the background.
 */
@Composable
fun EncryptionKeysScreen(
    uiState: SettingsUiState,
    onBackClick: () -> Unit,
    onOpenBackupVault: () -> Unit,
    onOpenChatBackup: () -> Unit,
    onOpenDuressPin: () -> Unit
) {
    val bgScreen = Color(0xFFF8FAFC)
    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val borderLight = Color(0xFFE2E8F0)
    val emeraldActive = Color(0xFF059669)
    val emeraldBg = Color(0xFFECFDF5)
    val crimsonRed = Color(0xFFDC2626)
    val crimsonBg = Color(0xFFFEF2F2)

    val vaultStatus = uiState.backupVaultStatus
    val isVaultShredded = vaultStatus?.shredded == true
    val isVaultArmed = vaultStatus?.configured == true && !isVaultShredded

    val chatStatus = uiState.chatBackupStatus
    val isChatShredded = chatStatus?.shredded == true
    val isChatBackedUp = chatStatus?.configured == true && !isChatShredded

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bgScreen)
    ) {
        SettingsStickyTopBar(
            title = "Encryption Keys",
            subtitle = "Verification, backup vault & custody",
            onBackClick = onBackClick
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Sovereign Custody Summary Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = Color.White,
                border = BorderStroke(1.dp, borderLight)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(emeraldBg),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.VerifiedUser,
                            contentDescription = null,
                            tint = emeraldActive,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "End-to-End Hardware Protection",
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = textPrimary
                        )
                        Text(
                            text = "All session encryption, Key Transparency audits, and prekey rotation run silently on-device. Manage recovery PIN vaults and custody below.",
                            fontSize = 12.sp,
                            color = textSecondary,
                            lineHeight = 16.5.sp
                        )
                    }
                }
            }

            // Recovery & Custody Vaults
            SettingsCategoryCard(title = "RECOVERY & SPLIT-SHARE CUSTODY", borderColor = borderLight) {
                SettingsRowItem(
                    icon = Icons.Default.Lock,
                    title = "Backup Key Vault",
                    subtitle = when {
                        isVaultShredded -> vaultStatus?.shredReason?.takeIf { it.isNotBlank() }
                            ?: "Backup vault has been permanently shredded"
                        isVaultArmed -> "6-digit PIN active (${vaultStatus?.remainingAttempts ?: 10}/${vaultStatus?.maxAttempts ?: 10} attempts left)"
                        else -> "Wrap your 24 recovery words with a 6-digit PIN"
                    },
                    badgeText = when {
                        uiState.isLoadingBackupVault && vaultStatus == null -> "Checking"
                        isVaultShredded -> "Shredded"
                        isVaultArmed -> "Armed"
                        else -> "Not Set"
                    },
                    badgeContainerColor = when {
                        isVaultShredded -> crimsonBg
                        isVaultArmed -> emeraldBg
                        else -> tealSoft
                    },
                    badgeTextColor = when {
                        isVaultShredded -> crimsonRed
                        isVaultArmed -> emeraldActive
                        else -> primaryTeal
                    },
                    iconTint = when {
                        isVaultShredded -> crimsonRed
                        isVaultArmed -> emeraldActive
                        else -> primaryTeal
                    },
                    iconBgColor = when {
                        isVaultShredded -> crimsonBg
                        isVaultArmed -> emeraldBg
                        else -> tealSoft
                    },
                    onClick = onOpenBackupVault
                )

                HorizontalDivider(color = borderLight.copy(alpha = 0.7f), thickness = 0.8.dp)

                SettingsRowItem(
                    icon = Icons.Default.CloudUpload,
                    title = "Encrypted Chats & Split-Share Custody",
                    subtitle = when {
                        isChatShredded -> "Cloud chat archive shredded — re-arm with 6-digit PIN"
                        uiState.isCustodySplitArmedLocally && isChatBackedUp ->
                            "Enclave Split-Share armed • ${chatStatus?.conversationCount ?: 0} chats (${chatStatus?.messageCount ?: 0} msgs)"
                        isChatBackedUp ->
                            "${chatStatus?.conversationCount ?: 0} encrypted chats archived (enter 6-digit PIN to decrypt)"
                        else -> "6-digit PIN encrypted chat upload & StrongBox split-shares"
                    },
                    badgeText = when {
                        isChatShredded -> "Shredded"
                        uiState.isCustodySplitArmedLocally -> "Enclave"
                        isChatBackedUp -> "Cloud"
                        else -> "Setup"
                    },
                    badgeContainerColor = when {
                        isChatShredded -> crimsonBg
                        uiState.isCustodySplitArmedLocally || isChatBackedUp -> emeraldBg
                        else -> tealSoft
                    },
                    badgeTextColor = when {
                        isChatShredded -> crimsonRed
                        uiState.isCustodySplitArmedLocally || isChatBackedUp -> emeraldActive
                        else -> primaryTeal
                    },
                    iconTint = when {
                        isChatShredded -> crimsonRed
                        uiState.isCustodySplitArmedLocally || isChatBackedUp -> emeraldActive
                        else -> primaryTeal
                    },
                    iconBgColor = when {
                        isChatShredded -> crimsonBg
                        uiState.isCustodySplitArmedLocally || isChatBackedUp -> emeraldBg
                        else -> tealSoft
                    },
                    onClick = onOpenChatBackup
                )

                HorizontalDivider(color = borderLight.copy(alpha = 0.7f), thickness = 0.8.dp)

                SettingsRowItem(
                    icon = Icons.Default.EnhancedEncryption,
                    title = "App Lock & Duress PIN",
                    subtitle = when {
                        uiState.isDuressPinConfigured && uiState.isAppLockEnabled ->
                            "App Unlock & Silent Duress Decoy Wipe armed"
                        uiState.isDuressPinConfigured ->
                            "Duress PIN armed for backup & login coercion"
                        uiState.isAppLockEnabled ->
                            "6–8 digit App Unlock PIN enabled"
                        else -> "Configure App Unlock PIN & Duress Decoy PIN"
                    },
                    badgeText = when {
                        uiState.isDuressPinConfigured -> "Duress PIN"
                        uiState.isAppLockEnabled -> "Locked"
                        else -> "Off"
                    },
                    badgeContainerColor = if (uiState.isDuressPinConfigured || uiState.isAppLockEnabled) emeraldBg else tealSoft,
                    badgeTextColor = if (uiState.isDuressPinConfigured || uiState.isAppLockEnabled) emeraldActive else primaryTeal,
                    iconTint = if (uiState.isDuressPinConfigured || uiState.isAppLockEnabled) emeraldActive else primaryTeal,
                    iconBgColor = if (uiState.isDuressPinConfigured || uiState.isAppLockEnabled) emeraldBg else tealSoft,
                    onClick = onOpenDuressPin
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
