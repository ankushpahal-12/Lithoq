package app.platform.client.ui.screens.settings

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import app.platform.client.ui.theme.LithoqMotion
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.ScheduleSend
import androidx.compose.material.icons.filled.Block
import app.platform.client.ui.screens.settings.components.BlockUserContactScreen
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import app.platform.client.core.crypto.vault.BackupStoragePreferences
import app.platform.client.core.database.dao.ScheduledMessageRecord
import app.platform.client.core.diagnostics.GlobalFaultHandler
import app.platform.client.repository.ScheduledMessageRepository
import app.platform.client.core.notifications.SovereignNotificationChannels
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.ui.screens.AppLockScreen
import app.platform.client.ui.screens.chat.components.ChatPinSetupBottomSheet
import app.platform.client.ui.screens.chat.components.PrivacyDiscoveryBottomSheet
import app.platform.client.ui.screens.components.EmergencyPanicLockDialog
import app.platform.client.ui.screens.settings.chatBackup.ChatBackupCallbacks
import app.platform.client.ui.screens.settings.chatBackup.ChatBackupScreen
import app.platform.client.ui.screens.settings.chatBackup.ChatBackupViewMode
import app.platform.client.ui.screens.settings.components.*
import app.platform.client.ui.screens.settings.notifications.NotificationSettingsDialog
import kotlinx.coroutines.launch

/**
 * Dedicated Sovereign Settings Screen.
 *
 * Hosts modular navigation to Linked Devices, dedicated Encryption Keys, read-only
 * Transport & Fail-Closed Audit, Notifications & Real-Time Wakeup, Watchdog, Emergency
 * Lockdown, and Session controls. Every modal/dialog across Settings opens bottom-to-up.
 */
@Composable
fun SettingsScreen(
    onBackClick: () -> Unit,
    onOpenLinkedDevices: () -> Unit,
    onLogoutComplete: () -> Unit,
    onUserBlockChanged: (peerId: String, isBlocked: Boolean) -> Unit = { _, _ -> },
    onOpenBlockedUserChat: ((peerId: String, displayName: String, username: String) -> Unit)? = null,
    onOpenSavedReminders: () -> Unit = {},
    onOpenSavedScheduledMessages: () -> Unit = {},
    viewModel: SettingsViewModel = viewModel()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiState by viewModel.uiState.collectAsState()
    val recordedFaults by GlobalFaultHandler.faults.collectAsState()
    var activeScheduledCount by remember { mutableIntStateOf(0) }

    suspend fun refreshScheduledCount() {
        val count = runCatching {
            ScheduledMessageRepository.getInstance()
                .getSavedScheduledMessages(context, conversationIdFilter = null)
                .count { it.status == ScheduledMessageRecord.STATUS_ACTIVE }
        }.getOrDefault(0)
        activeScheduledCount = count
    }

    val bgScreen = Color.White
    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val textPrimary = Color(0xFF0F172A)
    val borderLight = Color(0xFFE2E8F0)
    val emeraldActive = Color(0xFF059669)
    val emeraldBg = Color(0xFFECFDF5)
    val amberWarning = Color(0xFFD97706)
    val amberBg = Color(0xFFFFFBEB)
    val crimsonRed = Color(0xFFDC2626)
    val crimsonBg = Color(0xFFFEF2F2)

    LaunchedEffect(Unit) {
        viewModel.loadSettings(context)
        refreshScheduledCount()
    }

    LaunchedEffect(Unit) {
        ScheduledMessageRepository.scheduledUpdates.collect {
            refreshScheduledCount()
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    viewModel.refreshNotificationState(context)
                    viewModel.refreshAppLockState(context)
                    scope.launch { refreshScheduledCount() }
                }
                Lifecycle.Event.ON_STOP -> {
                    viewModel.clearSensitiveTransientSecrets()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.clearSensitiveTransientSecrets()
            viewModel.resetNavigation()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshNotificationState(context)
        Toast.makeText(
            context,
            if (granted) "Notifications permission granted." else "Notification permission denied in Android settings.",
            Toast.LENGTH_SHORT
        ).show()
    }

    val simPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        SimBindingManager.invalidateCache()
        viewModel.refreshSimBindingStatus(context)
    }

    val driveConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onGoogleDriveConsentActivityResult(context, result.resultCode, result.data)
    }

    val localExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        viewModel.onLocalExportUriSelected(context, uri)
    }

    val localRestoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        viewModel.onLocalRestoreUriSelected(context, uri)
    }

    LaunchedEffect(uiState.pendingDriveConsentIntent) {
        val pending = uiState.pendingDriveConsentIntent ?: return@LaunchedEffect
        viewModel.consumePendingDriveConsent()
        driveConsentLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
    }

    LaunchedEffect(uiState.pendingLocalExportFilename) {
        val filename = uiState.pendingLocalExportFilename ?: return@LaunchedEffect
        viewModel.consumePendingLocalExport()
        localExportLauncher.launch(filename)
    }

    LaunchedEffect(uiState.pendingLocalRestorePicker) {
        if (!uiState.pendingLocalRestorePicker) return@LaunchedEffect
        viewModel.consumePendingLocalRestorePicker()
        localRestoreLauncher.launch(arrayOf("*/*"))
    }

    LaunchedEffect(uiState.feedbackMessage) {
        uiState.feedbackMessage?.let { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            viewModel.clearFeedback()
        }
    }

    BackHandler {
        val isVaultBusy = uiState.isSavingBackupVault || uiState.isShreddingBackupVault
        val isChatBackupBusy = uiState.isUploadingChatBackup || uiState.isDownloadingChatBackup || uiState.isShreddingChatBackup
        when {
            uiState.notifications.showDialog -> viewModel.setNotificationDialogVisible(context, false)
            uiState.showRecoveryPhraseSheet -> if (!uiState.isVerifyingRecoveryPhrase) {
                viewModel.dismissRecoveryPhraseExportSheet()
            }
            uiState.showBackupVaultDialog -> if (!isVaultBusy) viewModel.setBackupVaultDialogVisible(context, false)
            uiState.showChatBackupDialog -> if (!isChatBackupBusy) viewModel.setChatBackupDialogVisible(context, false)
            uiState.showDuressDialog -> if (!uiState.isSavingDuressSettings) viewModel.setDuressDialogVisible(false)
            uiState.showWatchdogDialog -> if (!uiState.isSavingWatchdog) viewModel.setWatchdogDialogVisible(false)
            uiState.showSimBindingDialog -> if (!uiState.isUpdatingSimBinding && !uiState.isLoadingSimBinding) {
                viewModel.setSimBindingDialogVisible(context, false)
            }
            uiState.showFaultDiagnosticsSheet -> viewModel.setFaultDiagnosticsSheetVisible(false)
            uiState.showChatPinSetupSheet -> viewModel.setChatPinSetupSheetVisible(false)
            uiState.showPrivacyDiscoverySheet -> viewModel.setPrivacyDiscoverySheetVisible(false)
            uiState.showLogoutConfirmDialog -> viewModel.setLogoutConfirmDialogVisible(false)
            uiState.showDeactivateDialog -> if (!uiState.isDeactivating) viewModel.setDeactivateDialogVisible(false)
            uiState.showPanicLockDialog -> viewModel.setPanicLockDialogVisible(false)
            uiState.showDirectP2PConfirmSheet -> viewModel.setDirectP2PConfirmSheetVisible(false)
            uiState.currentDestination == SettingsDestination.CHAT_BACKUP -> {
                if (!isChatBackupBusy) viewModel.navigateTo(uiState.chatBackupReturnDestination)
            }
            uiState.currentDestination == SettingsDestination.APP_LOCK -> {
                if (!uiState.isSavingDuressSettings) viewModel.navigateBackFromAppLock()
            }
            uiState.currentDestination != SettingsDestination.HOME -> viewModel.navigateTo(SettingsDestination.HOME)
            else -> onBackClick()
        }
    }

    AnimatedContent(
        targetState = uiState.currentDestination,
        transitionSpec = {
            val isForward = targetState != SettingsDestination.HOME &&
                (initialState == SettingsDestination.HOME || targetState.ordinal >= initialState.ordinal)
            LithoqMotion.sharedAxisX(isForward = isForward)
        },
        label = "SettingsSubNavigation"
    ) { destination ->
        when (destination) {
            SettingsDestination.HOME -> {
                SettingsHomeContent(
                    uiState = uiState,
                    bgScreen = bgScreen,
                    primaryTeal = primaryTeal,
                    tealSoft = tealSoft,
                    textPrimary = textPrimary,
                    borderLight = borderLight,
                    emeraldActive = emeraldActive,
                    emeraldBg = emeraldBg,
                    amberWarning = amberWarning,
                    amberBg = amberBg,
                    crimsonRed = crimsonRed,
                    crimsonBg = crimsonBg,
                    onBackClick = onBackClick,
                    onOpenLinkedDevices = onOpenLinkedDevices,
                    onOpenEncryptionKeys = { viewModel.navigateTo(SettingsDestination.ENCRYPTION_KEYS) },
                    onOpenChatBackup = { viewModel.openChatBackupScreen(context, SettingsDestination.HOME) },
                    onOpenAppLock = { viewModel.openAppLockScreen(context, SettingsDestination.HOME) },
                    onOpenCallPrivacy = {
                        viewModel.refreshCallPrivacyState(context)
                        viewModel.navigateTo(SettingsDestination.CALL_PRIVACY)
                    },
                    onOpenBlockedContacts = { viewModel.navigateTo(SettingsDestination.BLOCKED_CONTACTS) },
                    onOpenPrivacyDiscovery = { viewModel.setPrivacyDiscoverySheetVisible(true) },
                    onOpenSimBinding = { viewModel.setSimBindingDialogVisible(context, true) },
                    onOpenNotifications = { viewModel.setNotificationDialogVisible(context, true) },
                    onUnmuteNotifications = { viewModel.unmuteNotifications(context) },
                    onOpenSavedReminders = onOpenSavedReminders,
                    activeScheduledCount = activeScheduledCount,
                    onOpenSavedScheduledMessages = onOpenSavedScheduledMessages,
                    onOpenWatchdog = { viewModel.setWatchdogDialogVisible(true) },
                    faultCount = recordedFaults.size,
                    onOpenFaultDiagnostics = { viewModel.setFaultDiagnosticsSheetVisible(true) },
                    onOpenPanicLock = { viewModel.setPanicLockDialogVisible(true) },
                    onOpenLogoutConfirm = { viewModel.setLogoutConfirmDialogVisible(true) },
                    onOpenDeactivate = { viewModel.setDeactivateDialogVisible(true) }
                )
            }

            SettingsDestination.ENCRYPTION_KEYS -> {
                EncryptionKeysScreen(
                    uiState = uiState,
                    onBackClick = { viewModel.navigateTo(SettingsDestination.HOME) },
                    onOpenBackupVault = { viewModel.setBackupVaultDialogVisible(context, true) },
                    onOpenRecoveryPhraseExport = { viewModel.openRecoveryPhraseExportSheet(context) },
                    onOpenChatBackup = { viewModel.openChatBackupScreen(context, SettingsDestination.ENCRYPTION_KEYS) },
                    onOpenDuressPin = { viewModel.openAppLockScreen(context, SettingsDestination.ENCRYPTION_KEYS) }
                )
            }

            SettingsDestination.CHAT_BACKUP -> {
                val chatBackupCallbacks = remember(viewModel, context) {
                    ChatBackupCallbacks(
                        onOpenSettings = { viewModel.setChatBackupViewMode(ChatBackupViewMode.SETTINGS) },
                        onBackToHub = { viewModel.setChatBackupViewMode(ChatBackupViewMode.HUB) },
                        onTapUpload = { viewModel.onChatBackupUploadTapped(context) },
                        onTapRestore = { viewModel.onChatBackupRestoreTapped() },
                        onOpenStoragePicker = { viewModel.openStoragePickerSheet() },
                        onDismissSheet = { viewModel.dismissChatBackupSheet() },
                        onSelectTarget = { viewModel.selectBackupStorageTarget(context, it) },
                        onConnectGoogleDrive = { switch -> viewModel.connectGoogleDrive(context, switchAccount = switch) },
                        onDisconnectGoogleDrive = { viewModel.disconnectGoogleDrive(context) },
                        onWebDavUrlChanged = { viewModel.onWebDavUrlChanged(it) },
                        onWebDavUsernameChanged = { viewModel.onWebDavUsernameChanged(it) },
                        onWebDavPasswordChanged = { viewModel.onWebDavPasswordChanged(it) },
                        onSaveWebDavConfig = { viewModel.saveWebDavConfigFromSettings(context) },
                        onSelectLocalTargetDirect = { viewModel.selectLocalBackupTargetDirect(context) },
                        onSelectSchedule = { viewModel.selectBackupSchedule(context, it) },
                        onCustomIntervalChanged = { viewModel.onCustomIntervalChanged(context, it) },
                        onCustomUnitChanged = { viewModel.onCustomUnitChanged(context, it) },
                        onToggleWifiOnly = { viewModel.toggleBackupWifiOnly(context, it) },
                        onSelectDateRange = { viewModel.selectBackupDateRange(context, it) },
                        onSinceDateChanged = { viewModel.onSinceDateChanged(context, it) },
                        onLocalFromDateChanged = { viewModel.onLocalFromDateChanged(context, it) },
                        onLocalToDateChanged = { viewModel.onLocalToDateChanged(context, it) },
                        onTapUnifiedPinRow = { viewModel.onTapUnifiedPinRow() },
                        onOpenDeleteConfirm = { viewModel.openDeleteBackupConfirm() },
                        onPinInputChanged = { viewModel.onChatBackupPinChanged(it) },
                        onConfirmPinInputChanged = { viewModel.onConfirmChatBackupPinChanged(it) },
                        onRestorePinInputChanged = { viewModel.onChatRestorePinChanged(it) },
                        onCurrentPinInputChanged = { viewModel.onCurrentPinInputChanged(it) },
                        onNewPinInputChanged = { viewModel.onNewPinInputChanged(it) },
                        onConfirmNewPinInputChanged = { viewModel.onConfirmNewPinInputChanged(it) },
                        onTogglePinVisibility = { viewModel.toggleChatPinVisible() },
                        onSubmitSetUnifiedPin = { viewModel.submitSetUnifiedPin(context) },
                        onSubmitVerifyExistingPin = { viewModel.submitVerifyExistingPin(context) },
                        onSubmitRestorePin = { viewModel.downloadAndDecryptChats(context) },
                        onSubmitChangePin = { viewModel.submitChangeUnifiedPin(context) },
                        onCancelTransfer = { viewModel.cancelActiveBackupTransfer() },
                        onConfirmDeleteCloudBackup = { viewModel.shredCloudChatBackup(context) },
                        onConfirmNarrowDateRange = { viewModel.confirmPendingNarrowDateRange(context) },
                        onCancelNarrowDateRange = { viewModel.dismissPendingNarrowDateRange() },
                        onToggleSyncMaskedDriveEmail = { viewModel.toggleSyncMaskedDriveEmail(context, it) }
                    )
                }
                ChatBackupScreen(
                    uiState = uiState,
                    callbacks = chatBackupCallbacks,
                    onBackToEncryption = { viewModel.navigateTo(uiState.chatBackupReturnDestination) }
                )
            }

            SettingsDestination.CALL_PRIVACY -> {
                CallPrivacyScreen(
                    uiState = uiState,
                    onBackClick = { viewModel.navigateTo(SettingsDestination.HOME) },
                    onTogglePreferBlindTokens = { viewModel.togglePreferBlindCallTokens(context, it) },
                    onToggleStrictBlindOnly = { viewModel.toggleRequireBlindCallTokensStrictly(context, it) },
                    onSyncCallTokens = { viewModel.syncBlindCallTokensNow(context) },
                    onRotateCallToken = { viewModel.rotateBlindCallTokenNow(context) },
                    onEnableRelayOnly = { viewModel.setRelayOnlyIpPrivacy(context, true) },
                    onRequestEnableDirectP2P = { viewModel.setDirectP2PConfirmSheetVisible(true) },
                    onToggleUseCbrOpus = { viewModel.toggleUseCbrOpus(context, it) },
                    onOpenFullScreenIntentSettings = {
                        SovereignNotificationChannels.launchFullScreenIntentSettings(context)
                    },
                    onToggleSaveLocalHistory = { viewModel.toggleSaveLocalCallHistory(context, it) }
                )
            }

            SettingsDestination.BLOCKED_CONTACTS -> {
                BlockUserContactScreen(
                    onBackClick = {
                        viewModel.refreshBlockedUsersCount(context)
                        viewModel.navigateTo(SettingsDestination.HOME)
                    },
                    onBlockedCountChanged = { count ->
                        viewModel.updateBlockedUsersCount(count)
                    },
                    onUserBlockChanged = onUserBlockChanged,
                    onOpenChatRequested = onOpenBlockedUserChat
                )
            }

            SettingsDestination.APP_LOCK -> {
                AppLockScreen(
                    uiState = uiState,
                    onBackClick = { viewModel.navigateBackFromAppLock() },
                    onToggleMasterAppLock = { wantEnabled -> viewModel.onAppLockMasterToggle(wantEnabled) },
                    onSelectTimeout = { timeout -> viewModel.selectAppLockTimeout(context, timeout) },
                    onOpenChangeAppLockPin = { viewModel.openAppLockModal(AppLockSheetMode.CHANGE_PIN) },
                    onToggleBiometricUnlock = { enabled -> viewModel.toggleBiometricUnlock(context, enabled) },
                    onOpenConfigureDuressPin = { viewModel.openAppLockModal(AppLockSheetMode.SET_DURESS) },
                    onOpenRemoveDuressPinOnly = { viewModel.openAppLockModal(AppLockSheetMode.REMOVE_DURESS) }
                )
            }
        }
    }

    // =========================================================================
    // Unified Bottom-to-Up Modal Sheets (Zero Centered AlertDialogs)
    // =========================================================================

    if (uiState.notifications.showDialog) {
        NotificationSettingsDialog(
            state = uiState.notifications,
            appLockEnabled = uiState.isAppLockEnabled,
            onDismiss = { viewModel.setNotificationDialogVisible(context, false) },
            onToggleNotifications = { viewModel.toggleNotificationsEnabled(context, it) },
            onSelectMutePreset = { viewModel.selectMutePresetHours(it) },
            onCustomMuteHoursChanged = { viewModel.onCustomMuteHoursChanged(it) },
            onApplyMute = { viewModel.applyMuteSchedule(context) },
            onUnmute = { viewModel.unmuteNotifications(context) },
            onToggleBlindPreview = { viewModel.toggleBlindWakeupPreview(context, it) },
            onToggleChatNotifications = { viewModel.toggleChatNotifications(context, it) },
            onToggleHideMessageContent = { viewModel.toggleHideMessageContent(context, it) },
            onToggleSoundAndVibration = { viewModel.toggleSoundAndVibration(context, it) },
            onToggleMessageWakeups = { viewModel.toggleMessageWakeups(context, it) },
            onToggleSecurityAlerts = { viewModel.toggleSecurityAlerts(context, it) },
            onToggleRealtimeSse = { viewModel.toggleRealtimeSseStream(context, it) },
            onRequestOsPermission = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    viewModel.refreshNotificationState(context)
                }
            },
            onRequestFullScreenIntentPermission = {
                SovereignNotificationChannels.launchFullScreenIntentSettings(context)
            },
            onSendTestAlert = { viewModel.sendTestNotification(context) },
            onReconnectStream = { viewModel.reconnectNotificationStream(context) },
            onRefreshCountdown = { viewModel.refreshNotificationState(context) }
        )
    }

    BackupVaultBottomSheet(
        context = context,
        uiState = uiState,
        viewModel = viewModel
    )

    RecoveryPhraseExportBottomSheet(
        context = context,
        uiState = uiState,
        viewModel = viewModel
    )

    AppLockBottomSheets(
        context = context,
        uiState = uiState,
        viewModel = viewModel
    )

    WatchdogBottomSheet(
        isOpen = uiState.showWatchdogDialog,
        selectedHours = uiState.deadManInactivityHours,
        isSaving = uiState.isSavingWatchdog,
        onDismiss = { viewModel.setWatchdogDialogVisible(false) },
        onSelectHours = { viewModel.updateWatchdogHours(context, it) }
    )

    SimBindingBottomSheet(
        context = context,
        uiState = uiState,
        viewModel = viewModel,
        onRequestPhonePermissions = {
            simPermissionLauncher.launch(SimBindingManager.getRequiredRuntimePermissions())
        }
    )

    FaultDiagnosticsBottomSheet(
        isOpen = uiState.showFaultDiagnosticsSheet,
        faults = recordedFaults,
        onDismiss = { viewModel.setFaultDiagnosticsSheetVisible(false) },
        onClearAll = { GlobalFaultHandler.clearAllFaults() }
    )

    EmergencyPanicLockDialog(
        isOpen = uiState.showPanicLockDialog,
        onDismiss = { viewModel.setPanicLockDialogVisible(false) },
        onLockdownActivated = {
            viewModel.setPanicLockDialogVisible(false)
            onLogoutComplete()
        }
    )

    LogoutConfirmBottomSheet(
        isOpen = uiState.showLogoutConfirmDialog,
        onDismiss = { viewModel.setLogoutConfirmDialogVisible(false) },
        onConfirmLogout = { viewModel.logout(context, onLogoutComplete) }
    )

    DeactivateAccountBottomSheet(
        isOpen = uiState.showDeactivateDialog,
        isDeactivating = uiState.isDeactivating,
        pin = uiState.deactivatePinInput,
        isPinVisible = uiState.isDeactivatePinVisible,
        errorMessage = uiState.deactivateError,
        onPinChange = { viewModel.onDeactivatePinChanged(it) },
        onTogglePinVisibility = { viewModel.toggleDeactivatePinVisibility() },
        onDismiss = { viewModel.setDeactivateDialogVisible(false) },
        onConfirmDeactivate = { viewModel.deactivateAccount(context, onLogoutComplete) }
    )

    DirectP2PConfirmBottomSheet(
        isOpen = uiState.showDirectP2PConfirmSheet,
        onDismiss = { viewModel.setDirectP2PConfirmSheetVisible(false) },
        onConfirmAllowDirectP2P = { viewModel.setRelayOnlyIpPrivacy(context, false) }
    )

    PrivacyDiscoveryBottomSheet(
        isOpen = uiState.showPrivacyDiscoverySheet,
        phoneDiscoveryEnabled = uiState.phoneDiscoveryEnabled,
        chatPinSet = uiState.chatPinSet,
        chatPinRequired = uiState.chatPinRequired,
        isUpdating = uiState.isSavingPrivacyDiscovery,
        onDismiss = { viewModel.setPrivacyDiscoverySheetVisible(false) },
        onTogglePhoneDiscovery = { viewModel.togglePhoneDiscovery(context, it) },
        onToggleChatPinRequired = { viewModel.toggleChatPinRequired(context, it) },
        onOpenSetOrChangeChatPin = {
            viewModel.setPrivacyDiscoverySheetVisible(false)
            viewModel.setChatPinSetupSheetVisible(true)
        }
    )

    ChatPinSetupBottomSheet(
        isOpen = uiState.showChatPinSetupSheet,
        isAlreadySet = uiState.chatPinSet,
        isSaving = uiState.isSavingChatPin,
        errorMessage = uiState.chatPinError,
        resetToStep1Signal = uiState.chatPinResetToStep1Signal,
        onDismiss = { viewModel.setChatPinSetupSheetVisible(false) },
        onSubmit = { oldPin, newPin -> viewModel.submitChatPin(context, oldPin, newPin) }
    )
}

@Composable
private fun SettingsHomeContent(
    uiState: SettingsUiState,
    bgScreen: Color,
    primaryTeal: Color,
    tealSoft: Color,
    textPrimary: Color,
    borderLight: Color,
    emeraldActive: Color,
    emeraldBg: Color,
    amberWarning: Color,
    amberBg: Color,
    crimsonRed: Color,
    crimsonBg: Color,
    onBackClick: () -> Unit,
    onOpenLinkedDevices: () -> Unit,
    onOpenEncryptionKeys: () -> Unit,
    onOpenChatBackup: () -> Unit,
    onOpenAppLock: () -> Unit = {},
    onOpenCallPrivacy: () -> Unit,
    onOpenSimBinding: () -> Unit,
    onOpenNotifications: () -> Unit,
    onUnmuteNotifications: () -> Unit,
    onOpenSavedReminders: () -> Unit,
    activeScheduledCount: Int = 0,
    onOpenSavedScheduledMessages: () -> Unit = {},
    onOpenWatchdog: () -> Unit,
    faultCount: Int,
    onOpenFaultDiagnostics: () -> Unit,
    onOpenBlockedContacts: () -> Unit,
    onOpenPrivacyDiscovery: () -> Unit = {},
    onOpenPanicLock: () -> Unit,
    onOpenLogoutConfirm: () -> Unit,
    onOpenDeactivate: () -> Unit
) {
    val vaultArmed = uiState.backupVaultStatus?.let { it.configured && !it.shredded } == true
    val chatArmed = uiState.isCustodySplitArmedLocally || (uiState.chatBackupStatus?.let { it.configured && !it.shredded } == true)
    val anyKeyShredded = uiState.backupVaultStatus?.shredded == true || uiState.chatBackupStatus?.shredded == true
    val hasBackupAttention = uiState.backupAttention != null

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bgScreen)
    ) {
        SettingsStickyTopBar(
            title = "Settings",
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
            // 1. DEVICES & ENCRYPTION KEYS
            SettingsCategoryCard(title = "DEVICES & SECURITY", borderColor = borderLight) {
                SettingsRowItem(
                    icon = Icons.Default.Devices,
                    title = "Linked devices",
                    onClick = onOpenLinkedDevices
                )
                val encPalette = resolveRowColors(
                    isDanger = anyKeyShredded,
                    isWarning = hasBackupAttention,
                    isActive = vaultArmed || chatArmed,
                    crimsonRed = crimsonRed,
                    crimsonBg = crimsonBg,
                    amberWarning = amberWarning,
                    amberBg = amberBg,
                    emeraldActive = emeraldActive,
                    emeraldBg = emeraldBg,
                    primaryTeal = primaryTeal,
                    tealSoft = tealSoft
                )
                SettingsRowItem(
                    icon = Icons.Default.Shield,
                    title = "Encryption",
                    badgeText = when {
                        anyKeyShredded -> "Alert"
                        hasBackupAttention -> if (uiState.backupAttention?.code == BackupStoragePreferences.CODE_DRIVE_QUOTA_EXCEEDED) "Drive Full" else "Needs Action"
                        vaultArmed && chatArmed -> "Protected"
                        vaultArmed || chatArmed -> "Partial"
                        else -> "Setup"
                    },
                    badgeContainerColor = encPalette.bg,
                    badgeTextColor = encPalette.fg,
                    iconTint = encPalette.fg,
                    iconBgColor = encPalette.bg,
                    onClick = onOpenEncryptionKeys
                )
                val chatShredded = uiState.chatBackupStatus?.shredded == true
                val chatPalette = resolveRowColors(
                    isDanger = chatShredded,
                    isWarning = hasBackupAttention,
                    isActive = chatArmed,
                    crimsonRed = crimsonRed,
                    crimsonBg = crimsonBg,
                    amberWarning = amberWarning,
                    amberBg = amberBg,
                    emeraldActive = emeraldActive,
                    emeraldBg = emeraldBg,
                    primaryTeal = primaryTeal,
                    tealSoft = tealSoft
                )
                SettingsRowItem(
                    icon = Icons.Default.CloudUpload,
                    title = "Chat backup",
                    badgeText = when {
                        chatShredded -> "Cleared"
                        hasBackupAttention -> if (uiState.backupAttention?.code == BackupStoragePreferences.CODE_DRIVE_QUOTA_EXCEEDED) "Drive Full" else "Needs Action"
                        chatArmed -> "Protected"
                        else -> "Setup"
                    },
                    badgeContainerColor = chatPalette.bg,
                    badgeTextColor = chatPalette.fg,
                    iconTint = chatPalette.fg,
                    iconBgColor = chatPalette.bg,
                    onClick = onOpenChatBackup
                )
            }

            // 2. NOTIFICATIONS & REAL-TIME WAKEUP
            val notifState = uiState.notifications
            val notifIcon = when {
                !notifState.notificationsEnabled -> Icons.Default.NotificationsOff
                notifState.isMuted -> Icons.Default.NotificationsPaused
                else -> Icons.Default.NotificationsActive
            }
            val notifAccent = when {
                !notifState.notificationsEnabled || !notifState.osPermissionGranted -> crimsonRed
                notifState.isMuted || !notifState.fullScreenCallIntentGranted -> amberWarning
                else -> emeraldActive
            }
            val notifAccentBg = when {
                !notifState.notificationsEnabled || !notifState.osPermissionGranted -> crimsonBg
                notifState.isMuted || !notifState.fullScreenCallIntentGranted -> amberBg
                else -> emeraldBg
            }
            SettingsCategoryCard(title = "NOTIFICATIONS", borderColor = borderLight) {
                SettingsRowItem(
                    icon = notifIcon,
                    title = "Notifications",
                    badgeText = notifState.settingsBadgeLabel(),
                    badgeContainerColor = notifAccentBg,
                    badgeTextColor = notifAccent,
                    iconTint = notifAccent,
                    iconBgColor = notifAccentBg,
                    onClick = onOpenNotifications
                )
                SettingsRowItem(
                    icon = if (notifState.isMuted) Icons.Default.VolumeUp else Icons.Default.Schedule,
                    title = if (notifState.isMuted) "Unmute notifications" else "Quiet hours",
                    badgeText = if (notifState.isMuted) "Unmute" else "Hours",
                    badgeContainerColor = if (notifState.isMuted) amberBg else tealSoft,
                    badgeTextColor = if (notifState.isMuted) amberWarning else primaryTeal,
                    iconTint = if (notifState.isMuted) amberWarning else primaryTeal,
                    iconBgColor = if (notifState.isMuted) amberBg else tealSoft,
                    onClick = {
                        if (notifState.isMuted && notifState.notificationsEnabled) {
                            onUnmuteNotifications()
                        } else {
                            onOpenNotifications()
                        }
                    }
                )
                SettingsRowItem(
                    icon = Icons.Default.Alarm,
                    title = "Message reminders",
                    badgeText = "Local",
                    badgeContainerColor = tealSoft,
                    badgeTextColor = primaryTeal,
                    iconTint = primaryTeal,
                    iconBgColor = tealSoft,
                    onClick = onOpenSavedReminders
                )
                SettingsRowItem(
                    icon = Icons.AutoMirrored.Filled.ScheduleSend,
                    title = "Scheduled messages",
                    badgeText = if (activeScheduledCount > 0) "$activeScheduledCount active" else "Local",
                    badgeContainerColor = tealSoft,
                    badgeTextColor = primaryTeal,
                    iconTint = primaryTeal,
                    iconBgColor = tealSoft,
                    onClick = onOpenSavedScheduledMessages
                )
            }

            // 3. TRANSPORT & PRIVACY
            SettingsCategoryCard(title = "PRIVACY & SECURITY", borderColor = borderLight) {
                val appLockPalette = resolveRowColors(
                    isDanger = false,
                    isWarning = uiState.isAppLockEnabled && uiState.isDuressPinConfigured,
                    isActive = uiState.isAppLockEnabled && !uiState.isDuressPinConfigured,
                    crimsonRed = crimsonRed,
                    crimsonBg = crimsonBg,
                    amberWarning = amberWarning,
                    amberBg = amberBg,
                    emeraldActive = emeraldActive,
                    emeraldBg = emeraldBg,
                    primaryTeal = primaryTeal,
                    tealSoft = tealSoft
                )
                val shortTimeout = when (uiState.appLockTimeout) {
                    DuressSecurityManager.AppLockTimeout.IMMEDIATE -> "Now"
                    DuressSecurityManager.AppLockTimeout.ONE_MINUTE -> "1 min"
                    DuressSecurityManager.AppLockTimeout.FIVE_MINUTES -> "5 min"
                    DuressSecurityManager.AppLockTimeout.FIFTEEN_MINUTES -> "15 min"
                }
                SettingsRowItem(
                    icon = if (uiState.isAppLockEnabled) Icons.Default.Lock else Icons.Default.LockOpen,
                    title = "App lock",
                    badgeText = when {
                        uiState.isAppLockEnabled && uiState.isDuressPinConfigured -> "Duress • $shortTimeout"
                        uiState.isAppLockEnabled -> "On • $shortTimeout"
                        else -> "Off"
                    },
                    badgeContainerColor = appLockPalette.bg,
                    badgeTextColor = appLockPalette.fg,
                    iconTint = appLockPalette.fg,
                    iconBgColor = appLockPalette.bg,
                    onClick = onOpenAppLock
                )
                val discoveryBadge = when {
                    !uiState.chatPinSet -> "Set PIN"
                    uiState.phoneDiscoveryEnabled -> "Phone On"
                    uiState.chatPinRequired -> "PIN Lock"
                    else -> "Open"
                }
                SettingsRowItem(
                    icon = Icons.Default.AlternateEmail,
                    title = "Privacy & discovery",
                    badgeText = discoveryBadge,
                    badgeContainerColor = if (!uiState.chatPinSet) amberBg else tealSoft,
                    badgeTextColor = if (!uiState.chatPinSet) amberWarning else primaryTeal,
                    iconTint = if (!uiState.chatPinSet) amberWarning else primaryTeal,
                    iconBgColor = if (!uiState.chatPinSet) amberBg else tealSoft,
                    onClick = onOpenPrivacyDiscovery
                )
                val relayOnly = uiState.callPrivacy.relayOnlyIpPrivacy
                val blindCallEnabled = uiState.callPrivacy.preferBlindCallTokens
                SettingsRowItem(
                    icon = Icons.Default.Call,
                    title = "Call privacy",
                    badgeText = if (relayOnly && blindCallEnabled) "Private" else "Custom",
                    badgeContainerColor = if (relayOnly && blindCallEnabled) emeraldBg else amberBg,
                    badgeTextColor = if (relayOnly && blindCallEnabled) emeraldActive else amberWarning,
                    iconTint = if (relayOnly) emeraldActive else amberWarning,
                    iconBgColor = if (relayOnly) emeraldBg else amberBg,
                    onClick = onOpenCallPrivacy
                )
                val simStatus = uiState.simBindingStatus
                val simSwapAlert = simStatus?.status == "SWAP_DETECTED"
                val simAbsentAlert = simStatus?.status == "SIM_REMOVED"
                val simBound = simStatus?.isBound == true && !simSwapAlert && !simAbsentAlert
                val simBadge = when {
                    simSwapAlert -> "Swap Alert"
                    simAbsentAlert -> "SIM Absent"
                    simBound -> "Bound"
                    !uiState.hasPhoneStatePermission -> "Permission"
                    else -> "Setup"
                }
                val simAccent = when {
                    simSwapAlert -> crimsonRed
                    simAbsentAlert || !uiState.hasPhoneStatePermission -> amberWarning
                    simBound -> emeraldActive
                    else -> primaryTeal
                }
                val simBg = when {
                    simSwapAlert -> crimsonBg
                    simAbsentAlert || !uiState.hasPhoneStatePermission -> amberBg
                    simBound -> emeraldBg
                    else -> tealSoft
                }
                SettingsRowItem(
                    icon = Icons.Default.SimCard,
                    title = "SIM protection",
                    badgeText = simBadge,
                    badgeContainerColor = simBg,
                    badgeTextColor = simAccent,
                    iconTint = simAccent,
                    iconBgColor = simBg,
                    onClick = onOpenSimBinding
                )
                SettingsRowItem(
                    icon = Icons.Default.Timer,
                    title = "Inactivity watchdog",
                    badgeText = "${uiState.deadManInactivityHours}h (${uiState.deadManInactivityHours / 24}d)",
                    badgeContainerColor = tealSoft,
                    badgeTextColor = primaryTeal,
                    onClick = onOpenWatchdog
                )
                SettingsRowItem(
                    icon = Icons.Default.Block,
                    title = "Blocked contacts",
                    badgeText = if (uiState.blockedUsersCount > 0) "${uiState.blockedUsersCount}" else null,
                    badgeContainerColor = Color(0xFFFEF2F2),
                    badgeTextColor = Color(0xFFDC2626),
                    iconTint = if (uiState.blockedUsersCount > 0) Color(0xFFDC2626) else primaryTeal,
                    iconBgColor = if (uiState.blockedUsersCount > 0) Color(0xFFFEF2F2) else tealSoft,
                    onClick = onOpenBlockedContacts
                )
                if (faultCount > 0) {
                    SettingsRowItem(
                        icon = Icons.Default.ErrorOutline,
                        title = "Diagnostics log",
                        badgeText = "$faultCount Fault",
                        badgeContainerColor = amberBg,
                        badgeTextColor = amberWarning,
                        iconTint = amberWarning,
                        iconBgColor = amberBg,
                        onClick = onOpenFaultDiagnostics
                    )
                }
            }

            // 4. EMERGENCY & SESSION
            SettingsCategoryCard(title = "ACCOUNT & EMERGENCY", borderColor = borderLight) {
                SettingsRowItem(
                    icon = Icons.Default.Warning,
                    title = "Emergency lockdown",
                    iconTint = crimsonRed,
                    iconBgColor = crimsonBg,
                    titleColor = crimsonRed,
                    onClick = onOpenPanicLock
                )
                SettingsRowItem(
                    icon = Icons.AutoMirrored.Filled.Logout,
                    title = "Log out",
                    iconTint = textPrimary,
                    iconBgColor = Color(0xFFF1F5F9),
                    onClick = onOpenLogoutConfirm
                )
                SettingsRowItem(
                    icon = Icons.Default.DeleteOutline,
                    title = "Deactivate account",
                    iconTint = crimsonRed,
                    iconBgColor = crimsonBg,
                    titleColor = crimsonRed,
                    onClick = onOpenDeactivate
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

private data class StatusPalette(val fg: Color, val bg: Color)

private fun resolveRowColors(
    isDanger: Boolean,
    isWarning: Boolean,
    isActive: Boolean,
    crimsonRed: Color,
    crimsonBg: Color,
    amberWarning: Color,
    amberBg: Color,
    emeraldActive: Color,
    emeraldBg: Color,
    primaryTeal: Color,
    tealSoft: Color
): StatusPalette = when {
    isDanger -> StatusPalette(crimsonRed, crimsonBg)
    isWarning -> StatusPalette(amberWarning, amberBg)
    isActive -> StatusPalette(emeraldActive, emeraldBg)
    else -> StatusPalette(primaryTeal, tealSoft)
}
