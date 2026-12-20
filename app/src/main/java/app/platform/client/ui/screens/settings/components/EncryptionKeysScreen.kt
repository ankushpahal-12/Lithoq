package app.platform.client.ui.screens.settings.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.EnhancedEncryption
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.VerifiedUser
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
import app.platform.client.core.crypto.vault.BackupStoragePreferences
import app.platform.client.ui.screens.settings.SettingsUiState

@Composable
fun EncryptionKeysScreen(
    uiState: SettingsUiState,
    onBackClick: () -> Unit,
    onOpenBackupVault: () -> Unit,
    onOpenRecoveryPhraseExport: () -> Unit,
    onOpenChatBackup: () -> Unit,
    onOpenDuressPin: () -> Unit
) {
    val bgScreen = Color.White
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
    val attention = uiState.backupAttention
    val amberWarning = Color(0xFFD97706)
    val amberBg = Color(0xFFFFFBEB)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bgScreen)
    ) {
        SettingsStickyTopBar(
            title = "Encryption",
            subtitle = "Backups, recovery, and app lock",
            onBackClick = onBackClick
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(emeraldBg)
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.White),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.VerifiedUser,
                        contentDescription = null,
                        tint = emeraldActive,
                        modifier = Modifier.size(21.dp)
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "End-to-end encryption active",
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF065F46)
                    )
                    Text(
                        text = "Your messages, calls, and backups stay protected on this device.",
                        fontSize = 12.sp,
                        color = Color(0xFF047857),
                        lineHeight = 16.5.sp
                    )
                }
            }

            SettingsCategoryCard(title = "BACKUPS & ACCESS", borderColor = borderLight) {
                SettingsRowItem(
                    icon = Icons.Default.Lock,
                    title = "Recovery key backup",
                    subtitle = when {
                        isVaultShredded -> vaultStatus?.shredReason?.takeIf { it.isNotBlank() }
                            ?: "Backup cleared — re-link with your 6-digit Backup PIN"
                        isVaultArmed -> "Linked with your 6-digit Backup PIN (${vaultStatus?.remainingAttempts ?: 10}/${vaultStatus?.maxAttempts ?: 10} tries left)"
                        else -> "Link 24 recovery words with your 6-digit Backup PIN"
                    },
                    badgeText = when {
                        uiState.isLoadingBackupVault && vaultStatus == null -> "Checking"
                        isVaultShredded -> "Cleared"
                        isVaultArmed -> "Active"
                        else -> "Off"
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

                SettingsRowItem(
                    icon = Icons.Default.Key,
                    title = "24-word recovery phrase",
                    subtitle = if (uiState.hasLocalRecoveryPhraseSealed) {
                        "Hardware-sealed on device — view or export with Biometric + PIN"
                    } else {
                        "Export your 24 recovery words with Biometric + PIN"
                    },
                    badgeText = if (uiState.hasLocalRecoveryPhraseSealed) "Sealed" else "Export",
                    badgeContainerColor = if (uiState.hasLocalRecoveryPhraseSealed) emeraldBg else tealSoft,
                    badgeTextColor = if (uiState.hasLocalRecoveryPhraseSealed) emeraldActive else primaryTeal,
                    iconTint = if (uiState.hasLocalRecoveryPhraseSealed) emeraldActive else primaryTeal,
                    iconBgColor = if (uiState.hasLocalRecoveryPhraseSealed) emeraldBg else tealSoft,
                    onClick = onOpenRecoveryPhraseExport
                )

                SettingsRowItem(
                    icon = Icons.Default.CloudUpload,
                    title = "Encrypted chat backup",
                    subtitle = when {
                        isChatShredded -> "Backup cleared — set up a 6-digit PIN"
                        attention != null -> attention.message
                        uiState.isCustodySplitArmedLocally && isChatBackedUp ->
                            "Protected • ${chatStatus?.conversationCount ?: 0} chats (${chatStatus?.messageCount ?: 0} msgs)"
                        isChatBackedUp ->
                            "${chatStatus?.conversationCount ?: 0} chats backed up (enter PIN to restore)"
                        else -> "Manage cloud backup, schedule & unified Backup PIN"
                    },
                    badgeText = when {
                        isChatShredded -> "Cleared"
                        attention != null -> if (attention.code == BackupStoragePreferences.CODE_DRIVE_QUOTA_EXCEEDED) "Drive Full" else "Needs Action"
                        uiState.isCustodySplitArmedLocally -> "Protected"
                        isChatBackedUp -> "Saved"
                        else -> "Set up"
                    },
                    badgeContainerColor = when {
                        isChatShredded -> crimsonBg
                        attention != null -> amberBg
                        uiState.isCustodySplitArmedLocally || isChatBackedUp -> emeraldBg
                        else -> tealSoft
                    },
                    badgeTextColor = when {
                        isChatShredded -> crimsonRed
                        attention != null -> amberWarning
                        uiState.isCustodySplitArmedLocally || isChatBackedUp -> emeraldActive
                        else -> primaryTeal
                    },
                    iconTint = when {
                        isChatShredded -> crimsonRed
                        attention != null -> amberWarning
                        uiState.isCustodySplitArmedLocally || isChatBackedUp -> emeraldActive
                        else -> primaryTeal
                    },
                    iconBgColor = when {
                        isChatShredded -> crimsonBg
                        attention != null -> amberBg
                        uiState.isCustodySplitArmedLocally || isChatBackedUp -> emeraldBg
                        else -> tealSoft
                    },
                    onClick = onOpenChatBackup
                )

                val lockActive = uiState.isAppLockEnabled
                val duressDormant = uiState.isDuressPinConfigured && !lockActive
                SettingsRowItem(
                    icon = Icons.Default.EnhancedEncryption,
                    title = "App lock & emergency PIN",
                    subtitle = when {
                        uiState.isDuressPinConfigured && lockActive ->
                            "App lock (${uiState.appLockTimeout.label}) and emergency PIN active"
                        duressDormant ->
                            "App lock off • emergency PIN is dormant"
                        lockActive ->
                            "PIN lock enabled • ${uiState.appLockTimeout.label}"
                        else -> "Set up an app unlock or emergency PIN"
                    },
                    badgeText = when {
                        uiState.isDuressPinConfigured && lockActive -> "Emergency"
                        duressDormant -> "Dormant"
                        lockActive -> "On"
                        else -> "Off"
                    },
                    badgeContainerColor = when {
                        duressDormant -> amberBg
                        lockActive -> emeraldBg
                        else -> tealSoft
                    },
                    badgeTextColor = when {
                        duressDormant -> amberWarning
                        lockActive -> emeraldActive
                        else -> primaryTeal
                    },
                    iconTint = when {
                        duressDormant -> amberWarning
                        lockActive -> emeraldActive
                        else -> primaryTeal
                    },
                    iconBgColor = when {
                        duressDormant -> amberBg
                        lockActive -> emeraldBg
                        else -> tealSoft
                    },
                    onClick = onOpenDuressPin
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
