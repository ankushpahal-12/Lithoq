package app.platform.client.ui.screens.settings

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import app.platform.client.ui.theme.LithoqMotion
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Block
import app.platform.client.ui.screens.settings.components.BlockUserContactScreen
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import app.platform.client.core.diagnostics.GlobalFaultHandler
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.notifications.SovereignNotificationChannels
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.ui.screens.components.DebugServerEndpointDialog
import app.platform.client.ui.screens.components.EmergencyPanicLockDialog
import app.platform.client.ui.screens.settings.components.*
import app.platform.client.ui.screens.settings.notifications.NotificationSettingsDialog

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
    viewModel: SettingsViewModel = viewModel()
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()
    val recordedFaults by GlobalFaultHandler.faults.collectAsState()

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
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshNotificationState(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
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
            uiState.showBackupVaultDialog -> if (!isVaultBusy) viewModel.setBackupVaultDialogVisible(context, false)
            uiState.showChatBackupDialog -> if (!isChatBackupBusy) viewModel.setChatBackupDialogVisible(context, false)
            uiState.showDuressDialog -> if (!uiState.isSavingDuressSettings) viewModel.setDuressDialogVisible(false)
            uiState.showWatchdogDialog -> if (!uiState.isSavingWatchdog) viewModel.setWatchdogDialogVisible(false)
            uiState.showDevServerDialog -> viewModel.setDevServerDialogVisible(false)
            uiState.showEnvironmentDialog -> viewModel.setEnvironmentDialogVisible(false)
            uiState.showSimBindingDialog -> if (!uiState.isUpdatingSimBinding && !uiState.isLoadingSimBinding) {
                viewModel.setSimBindingDialogVisible(context, false)
            }
            uiState.showFaultDiagnosticsSheet -> viewModel.setFaultDiagnosticsSheetVisible(false)
            uiState.showScreenCaptureSheet -> viewModel.setScreenCaptureSheetVisible(false)
            uiState.showLogoutConfirmDialog -> viewModel.setLogoutConfirmDialogVisible(false)
            uiState.showDeactivateDialog -> if (!uiState.isDeactivating) viewModel.setDeactivateDialogVisible(false)
            uiState.showPanicLockDialog -> viewModel.setPanicLockDialogVisible(false)
            uiState.showDirectP2PConfirmSheet -> viewModel.setDirectP2PConfirmSheetVisible(false)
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
                    onOpenCallPrivacy = {
                        viewModel.refreshCallPrivacyState(context)
                        viewModel.navigateTo(SettingsDestination.CALL_PRIVACY)
                    },
                    onOpenBlockedContacts = { viewModel.navigateTo(SettingsDestination.BLOCKED_CONTACTS) },
                    onOpenTransportAudit = { viewModel.setEnvironmentDialogVisible(true, context) },
                    onOpenSimBinding = { viewModel.setSimBindingDialogVisible(context, true) },
                    onOpenNotifications = { viewModel.setNotificationDialogVisible(context, true) },
                    onUnmuteNotifications = { viewModel.unmuteNotifications(context) },
                    onOpenWatchdog = { viewModel.setWatchdogDialogVisible(true) },
                    onOpenScreenCapture = { viewModel.setScreenCaptureSheetVisible(true) },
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
                    onOpenChatBackup = { viewModel.setChatBackupDialogVisible(context, true) },
                    onOpenDuressPin = { viewModel.setDuressDialogVisible(true) }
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
        }
    }

    // =========================================================================
    // Unified Bottom-to-Up Modal Sheets (Zero Centered AlertDialogs)
    // =========================================================================

    if (uiState.notifications.showDialog) {
        NotificationSettingsDialog(
            state = uiState.notifications,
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

    ChatBackupBottomSheet(
        context = context,
        uiState = uiState,
        viewModel = viewModel
    )

    DuressPinBottomSheet(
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

    TransportAuditBottomSheet(
        uiState = uiState,
        onOpenDevServerUrls = { viewModel.setDevServerDialogVisible(true, context) },
        onDismiss = { viewModel.setEnvironmentDialogVisible(false) }
    )

    SimBindingBottomSheet(
        context = context,
        uiState = uiState,
        viewModel = viewModel,
        onRequestPhonePermissions = {
            simPermissionLauncher.launch(SimBindingManager.getRequiredRuntimePermissions())
        }
    )

    if (NetworkEnvironmentConfig.isDebugBuild && uiState.showDevServerDialog) {
        DebugServerEndpointDialog(
            isOpen = true,
            initialIdentityUrl = uiState.identityBaseUrl,
            initialMessagingUrl = uiState.messagingBaseUrl,
            initialFileUrl = uiState.fileBaseUrl,
            onDismiss = { viewModel.setDevServerDialogVisible(false) },
            onSave = { newId, newMsg, newFile ->
                viewModel.saveDevServerUrls(context, newId, newMsg, newFile)
            },
            onReset = {
                viewModel.resetDevServerUrls(context)
            }
        )
    }

    ScreenCaptureShieldBottomSheet(
        isOpen = uiState.showScreenCaptureSheet,
        onDismiss = { viewModel.setScreenCaptureSheetVisible(false) }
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
        onDismiss = { viewModel.setDeactivateDialogVisible(false) },
        onConfirmDeactivate = { viewModel.deactivateAccount(context, onLogoutComplete) }
    )

    DirectP2PConfirmBottomSheet(
        isOpen = uiState.showDirectP2PConfirmSheet,
        onDismiss = { viewModel.setDirectP2PConfirmSheetVisible(false) },
        onConfirmAllowDirectP2P = { viewModel.setRelayOnlyIpPrivacy(context, false) }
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
    onOpenCallPrivacy: () -> Unit,
    onOpenTransportAudit: () -> Unit,
    onOpenSimBinding: () -> Unit,
    onOpenNotifications: () -> Unit,
    onUnmuteNotifications: () -> Unit,
    onOpenWatchdog: () -> Unit,
    onOpenScreenCapture: () -> Unit,
    faultCount: Int,
    onOpenFaultDiagnostics: () -> Unit,
    onOpenBlockedContacts: () -> Unit,
    onOpenPanicLock: () -> Unit,
    onOpenLogoutConfirm: () -> Unit,
    onOpenDeactivate: () -> Unit
) {
    val vaultArmed = uiState.backupVaultStatus?.let { it.configured && !it.shredded } == true
    val chatArmed = uiState.isCustodySplitArmedLocally || (uiState.chatBackupStatus?.let { it.configured && !it.shredded } == true)
    val anyKeyShredded = uiState.backupVaultStatus?.shredded == true || uiState.chatBackupStatus?.shredded == true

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
                    subtitle = "Desktop and web sessions",
                    onClick = onOpenLinkedDevices
                )
                SettingsRowItem(
                    icon = Icons.Default.Shield,
                    title = "Encryption",
                    subtitle = "Recovery backup, chat backup, and app lock",
                    badgeText = when {
                        anyKeyShredded -> "Alert"
                        vaultArmed && chatArmed -> "Protected"
                        vaultArmed || chatArmed -> "Partial"
                        else -> "Setup"
                    },
                    badgeContainerColor = when {
                        anyKeyShredded -> crimsonBg
                        vaultArmed || chatArmed -> emeraldBg
                        else -> tealSoft
                    },
                    badgeTextColor = when {
                        anyKeyShredded -> crimsonRed
                        vaultArmed || chatArmed -> emeraldActive
                        else -> primaryTeal
                    },
                    iconTint = when {
                        anyKeyShredded -> crimsonRed
                        vaultArmed || chatArmed -> emeraldActive
                        else -> primaryTeal
                    },
                    iconBgColor = when {
                        anyKeyShredded -> crimsonBg
                        vaultArmed || chatArmed -> emeraldBg
                        else -> tealSoft
                    },
                    onClick = onOpenEncryptionKeys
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
            SettingsCategoryCard(title = "NOTIFICATIONS & REAL-TIME", borderColor = borderLight) {
                SettingsRowItem(
                    icon = notifIcon,
                    title = "Notifications & Alert Controls",
                    subtitle = notifState.settingsSummarySubtitle(),
                    badgeText = notifState.settingsBadgeLabel(),
                    badgeContainerColor = notifAccentBg,
                    badgeTextColor = notifAccent,
                    iconTint = notifAccent,
                    iconBgColor = notifAccentBg,
                    onClick = onOpenNotifications
                )
                SettingsRowItem(
                    icon = if (notifState.isMuted) Icons.Default.VolumeUp else Icons.Default.Schedule,
                    title = if (notifState.isMuted) "Unmute Notifications" else "Mute Schedule & Quiet Hours",
                    subtitle = if (notifState.isMuted) {
                        "${notifState.remainingMuteText} • Tap to unmute now"
                    } else {
                        "Choose 1h, 4h, 8h, 12h, 24h, custom hours, or indefinite mute"
                    },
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
            }

            // 3. TRANSPORT & PRIVACY
            SettingsCategoryCard(title = "TRANSPORT & PRIVACY", borderColor = borderLight) {
                val relayOnly = uiState.callPrivacy.relayOnlyIpPrivacy
                val blindCallEnabled = uiState.callPrivacy.preferBlindCallTokens
                SettingsRowItem(
                    icon = Icons.Default.Call,
                    title = "Call Privacy & Blind Calls",
                    subtitle = buildString {
                        append(if (relayOnly) "Relay-Only IP Privacy" else "Direct P2P (Verified Only)")
                        append(" • ")
                        append(
                            when {
                                blindCallEnabled && uiState.callPrivacy.requireBlindCallTokensStrictly -> "Strict wk_..."
                                blindCallEnabled -> "Blind wk_... (${uiState.syncedCallTokenPeersCount} synced)"
                                else -> "Standard Wakeup"
                            }
                        )
                    },
                    badgeText = if (relayOnly && blindCallEnabled) "Private" else "Custom",
                    badgeContainerColor = if (relayOnly && blindCallEnabled) emeraldBg else amberBg,
                    badgeTextColor = if (relayOnly && blindCallEnabled) emeraldActive else amberWarning,
                    iconTint = if (relayOnly) emeraldActive else amberWarning,
                    iconBgColor = if (relayOnly) emeraldBg else amberBg,
                    onClick = onOpenCallPrivacy
                )
                SettingsRowItem(
                    icon = Icons.Default.VerifiedUser,
                    title = "Transport & Fail-Closed Audit",
                    subtitle = uiState.activeTransportRoute,
                    badgeText = if (uiState.isEnvironmentClean) "Clean" else "${uiState.environmentWarnings.size} Alert",
                    badgeContainerColor = if (uiState.isEnvironmentClean) emeraldBg else amberBg,
                    badgeTextColor = if (uiState.isEnvironmentClean) emeraldActive else amberWarning,
                    iconTint = if (uiState.isEnvironmentClean) emeraldActive else amberWarning,
                    iconBgColor = if (uiState.isEnvironmentClean) emeraldBg else amberBg,
                    onClick = onOpenTransportAudit
                )
                val simStatus = uiState.simBindingStatus
                val simSwapAlert = simStatus?.status == "SWAP_DETECTED"
                val simAbsentAlert = simStatus?.status == "SIM_REMOVED"
                val simBound = simStatus?.isBound == true && !simSwapAlert && !simAbsentAlert
                val simSubtitle = when {
                    simSwapAlert -> "SIM swap detected • PIN verification required"
                    simAbsentAlert -> "Bound SIM absent • Check SIM tray"
                    simBound -> "Bound to ${simStatus?.carrierName ?: simStatus?.carrierMccMnc ?: "active SIM"}"
                    !uiState.hasPhoneStatePermission -> "Grant phone permission to enable SIM-swap armor"
                    else -> "Pin hardware/carrier SIM against SIM-swap attacks"
                }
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
                    title = "SIM & Carrier Shield",
                    subtitle = simSubtitle,
                    badgeText = simBadge,
                    badgeContainerColor = simBg,
                    badgeTextColor = simAccent,
                    iconTint = simAccent,
                    iconBgColor = simBg,
                    onClick = onOpenSimBinding
                )
                SettingsRowItem(
                    icon = Icons.Default.Timer,
                    title = "Inactivity Watchdog",
                    subtitle = "Auto-freeze keys after prolonged inactivity",
                    badgeText = "${uiState.deadManInactivityHours}h (${uiState.deadManInactivityHours / 24}d)",
                    badgeContainerColor = tealSoft,
                    badgeTextColor = primaryTeal,
                    onClick = onOpenWatchdog
                )
                SettingsRowItem(
                    icon = Icons.Default.VisibilityOff,
                    title = "Capture & Recording Shield",
                    subtitle = "Screen (FLAG_SECURE) & audio capture protection",
                    badgeText = "Active",
                    badgeContainerColor = emeraldBg,
                    badgeTextColor = emeraldActive,
                    iconTint = emeraldActive,
                    iconBgColor = emeraldBg,
                    onClick = onOpenScreenCapture
                )
                SettingsRowItem(
                    icon = Icons.Default.Block,
                    title = "Blocked Contacts",
                    subtitle = if (uiState.blockedUsersCount == 0) {
                        "Manage blocked people across encrypted chats"
                    } else {
                        "${uiState.blockedUsersCount} blocked contact${if (uiState.blockedUsersCount == 1) "" else "s"}"
                    },
                    badgeText = if (uiState.blockedUsersCount > 0) "${uiState.blockedUsersCount}" else null,
                    badgeContainerColor = Color(0xFFFEF2F2),
                    badgeTextColor = Color(0xFFDC2626),
                    iconTint = if (uiState.blockedUsersCount > 0) Color(0xFFDC2626) else primaryTeal,
                    iconBgColor = if (uiState.blockedUsersCount > 0) Color(0xFFFEF2F2) else tealSoft,
                    onClick = onOpenBlockedContacts
                )
                SettingsRowItem(
                    icon = Icons.Default.ErrorOutline,
                    title = "Fault & Diagnostics Log",
                    subtitle = if (faultCount == 0) {
                        "No correlated faults recorded"
                    } else {
                        "Inspect $faultCount correlated fault trace(s)"
                    },
                    badgeText = if (faultCount == 0) "Healthy" else "$faultCount Fault",
                    badgeContainerColor = if (faultCount == 0) emeraldBg else amberBg,
                    badgeTextColor = if (faultCount == 0) emeraldActive else amberWarning,
                    iconTint = if (faultCount == 0) emeraldActive else amberWarning,
                    iconBgColor = if (faultCount == 0) emeraldBg else amberBg,
                    onClick = onOpenFaultDiagnostics
                )
            }

            // 4. EMERGENCY & SESSION
            SettingsCategoryCard(title = "EMERGENCY & SESSION", borderColor = borderLight) {
                SettingsRowItem(
                    icon = Icons.Default.Warning,
                    title = "Emergency Panic Lockdown",
                    subtitle = "Immediately freeze logins & terminate all sessions",
                    iconTint = crimsonRed,
                    iconBgColor = crimsonBg,
                    titleColor = crimsonRed,
                    onClick = onOpenPanicLock
                )
                SettingsRowItem(
                    icon = Icons.AutoMirrored.Filled.Logout,
                    title = "Log Out",
                    subtitle = "Sign out and clear local session keys on this phone",
                    iconTint = textPrimary,
                    iconBgColor = Color(0xFFF1F5F9),
                    onClick = onOpenLogoutConfirm
                )
                SettingsRowItem(
                    icon = Icons.Default.DeleteOutline,
                    title = "Deactivate Account",
                    subtitle = "30-day deactivation grace window before purge",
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
