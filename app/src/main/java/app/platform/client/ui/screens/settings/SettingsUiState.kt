package app.platform.client.ui.screens.settings

import android.app.PendingIntent
import app.platform.client.core.call.service.CallPrivacyPreferences
import app.platform.client.core.crypto.vault.BackupStoragePreferences
import app.platform.client.core.crypto.vault.BackupStorageTarget
import app.platform.client.core.network.api.BackupVaultStatusResponse
import app.platform.client.core.network.api.ChatBackupStatusResponse
import app.platform.client.core.network.api.SimBindingStatusResponse
import app.platform.client.core.network.security.FailClosedBuildReport
import app.platform.client.core.network.transport.CensorshipTransportConfig
import app.platform.client.core.security.sim.LiveSimSnapshot
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.ui.screens.settings.chatBackup.ChatBackupUiState
import app.platform.client.ui.screens.settings.notifications.NotificationSettingsUiState

enum class SettingsDestination {
    HOME,
    ENCRYPTION_KEYS,
    CHAT_BACKUP,
    CALL_PRIVACY,
    BLOCKED_CONTACTS,
    APP_LOCK
}

enum class AppLockSheetMode {
    NONE,
    SET_PIN,
    CHANGE_PIN,
    DISABLE_LOCK,
    EXTEND_TIMEOUT,
    SET_DURESS,
    REMOVE_DURESS
}

data class SettingsUiState(
    val currentDestination: SettingsDestination = SettingsDestination.HOME,
    val chatBackupReturnDestination: SettingsDestination = SettingsDestination.HOME,
    val appLockReturnDestination: SettingsDestination = SettingsDestination.HOME,
    val accountId: String = "",
    val username: String = "",
    val deadManInactivityHours: Int = 168,
    val transportPrivacyLevel: String = "TLS 1.3",
    val activeTransportRoute: String = "Direct HTTPS + Encrypted DoH",
    val isEnvironmentClean: Boolean = true,
    val environmentWarnings: List<String> = emptyList(),
    val externalDisplayActive: Boolean = false,
    val isDemoMode: Boolean = false,
    // Read-only Automated Transport & Fail-Closed Build Audit Snapshot
    val transportConfig: CensorshipTransportConfig = CensorshipTransportConfig(),
    val buildIntegrityReport: FailClosedBuildReport? = null,
    val identityBaseUrl: String = "",
    val messagingBaseUrl: String = "",
    val fileBaseUrl: String = "",
    val showDevServerDialog: Boolean = false,
    val isSavingWatchdog: Boolean = false,
    val isDeactivating: Boolean = false,
    val showWatchdogDialog: Boolean = false,
    val showEnvironmentDialog: Boolean = false,
    val showPanicLockDialog: Boolean = false,
    val showDeactivateDialog: Boolean = false,
    val deactivatePinInput: String = "",
    val isDeactivatePinVisible: Boolean = false,
    val deactivateError: String? = null,
    val showLogoutConfirmDialog: Boolean = false,
    val showScreenCaptureSheet: Boolean = false,
    val showFaultDiagnosticsSheet: Boolean = false,
    val backupVaultStatus: BackupVaultStatusResponse? = null,
    val isLoadingBackupVault: Boolean = false,
    val showBackupVaultDialog: Boolean = false,
    val vaultMnemonicInput: String = "",
    val vaultPinInput: String = "",
    val confirmVaultPinInput: String = "",
    val isVaultPinVisible: Boolean = false,
    val shredReasonInput: String = "",
    val showShredConfirmation: Boolean = false,
    val isSavingBackupVault: Boolean = false,
    val isShreddingBackupVault: Boolean = false,
    val backupVaultError: String? = null,
    // Hardware-Sealed 24-Word Recovery Phrase Export
    val hasLocalRecoveryPhraseSealed: Boolean = false,
    val showRecoveryPhraseSheet: Boolean = false,
    val recoveryPhrasePinInput: String = "",
    val isRecoveryPhrasePinVisible: Boolean = false,
    val isVerifyingRecoveryPhrase: Boolean = false,
    val recoveryPhraseError: String? = null,
    val exportedRecoveryWords: List<String> = emptyList(),
    // Encrypted Chats Backup + Hardware Enclave Split-Shares
    val chatBackupStatus: ChatBackupStatusResponse? = null,
    val isCustodySplitArmedLocally: Boolean = false,
    val showChatBackupDialog: Boolean = false,
    val chatBackupPinInput: String = "",
    val confirmChatBackupPinInput: String = "",
    val chatRestorePinInput: String = "",
    val isChatPinVisible: Boolean = false,
    val isUploadingChatBackup: Boolean = false,
    val isDownloadingChatBackup: Boolean = false,
    val isShreddingChatBackup: Boolean = false,
    val chatBackupError: String? = null,
    val selectedBackupStorageTarget: BackupStorageTarget = BackupStorageTarget.GOOGLE_DRIVE_APPDATA,
    val pendingDriveConsentIntent: PendingIntent? = null,
    val pendingDriveUploadAfterConsent: Boolean = false,
    val pendingDriveRestoreAfterConsent: Boolean = false,
    val pendingLocalExportFilename: String? = null,
    val pendingLocalRestorePicker: Boolean = false,
    val isConnectingGoogleDrive: Boolean = false,
    val isDriveConnected: Boolean = false,
    val driveMaskedEmailHint: String? = null,
    val backupAttention: BackupStoragePreferences.BackupAttentionState? = null,
    val showDriveAccountMismatchSwitch: Boolean = false,
    val showWebDavRestoreInputs: Boolean = false,
    val webDavUrlInput: String = "",
    val webDavUsernameInput: String = "",
    val webDavPasswordInput: String = "",
    val chatBackup: ChatBackupUiState = ChatBackupUiState(),
    // App Lock & Duress PINs
    val isAppLockEnabled: Boolean = false,
    val isDuressPinConfigured: Boolean = false,
    val isBiometricUnlockEnabled: Boolean = false,
    val isAppLockDeviceAuthAvailable: Boolean = false,
    val hasLegacyExtendedAppLockPin: Boolean = false,
    val appLockTimeout: DuressSecurityManager.AppLockTimeout = DuressSecurityManager.AppLockTimeout.IMMEDIATE,
    val showDuressDialog: Boolean = false,
    val appLockSheetMode: AppLockSheetMode = AppLockSheetMode.NONE,
    val pendingAppLockTimeout: DuressSecurityManager.AppLockTimeout? = null,
    val currentAppLockPinInput: String = "",
    val appLockPinInput: String = "",
    val confirmAppLockPinInput: String = "",
    val duressPinInput: String = "",
    val confirmDuressPinInput: String = "",
    val isSavingDuressSettings: Boolean = false,
    val duressError: String? = null,
    // Sovereign Notifications & Real-Time Wakeup Control Center
    val notifications: NotificationSettingsUiState = NotificationSettingsUiState(),
    // Hardware & Carrier SIM Binding / Anti-SIM-Swap Shield
    val showSimBindingDialog: Boolean = false,
    val simBindingStatus: SimBindingStatusResponse? = null,
    val liveSimSnapshot: LiveSimSnapshot? = null,
    val hasPhoneStatePermission: Boolean = false,
    val isLoadingSimBinding: Boolean = false,
    val isUpdatingSimBinding: Boolean = false,
    val simBindingPinInput: String = "",
    val isSimBindingPinVisible: Boolean = false,
    val simBindingError: String? = null,
    // Call Privacy & Option A Blind Call Tokens (wk_...)
    val callPrivacy: CallPrivacyPreferences = CallPrivacyPreferences(),
    val syncedCallTokenPeersCount: Int = 0,
    val saveLocalCallHistory: Boolean = true,
    val showDirectP2PConfirmSheet: Boolean = false,
    val isRotatingCallToken: Boolean = false,
    val isSyncingCallTokens: Boolean = false,
    val blockedUsersCount: Int = 0,
    val phoneDiscoveryEnabled: Boolean = false,
    val chatPinSet: Boolean = false,
    val chatPinRequired: Boolean = true,
    val showPrivacyDiscoverySheet: Boolean = false,
    val showChatPinSetupSheet: Boolean = false,
    val isSavingPrivacyDiscovery: Boolean = false,
    val isSavingChatPin: Boolean = false,
    val chatPinError: String? = null,
    val chatPinResetToStep1Signal: Int = 0,
    val feedbackMessage: String? = null
)
