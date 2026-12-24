package app.platform.client

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.fragment.app.FragmentActivity
import app.platform.client.core.database.security.HardwareBiometricUnlocker
import app.platform.client.core.database.security.UnifiedDatabaseKeyManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SimCardAlert
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.platform.client.core.crypto.AvatarSyncManager
import app.platform.client.core.crypto.prekey.PrekeyReplenishmentManager
import app.platform.client.core.diagnostics.GlobalFaultHandler
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.interceptor.SessionRefreshCoordinator
import app.platform.client.core.session.ClientSessionState
import app.platform.client.core.session.HardRevokeCause
import app.platform.client.core.session.SessionExpiredSignal
import app.platform.client.core.session.SessionManager
import app.platform.client.core.session.SoftLockReason
import app.platform.client.core.network.interceptor.SovereignCertificatePinner
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.network.monitor.NetworkStatus
import app.platform.client.core.network.monitor.isOffline
import app.platform.client.core.network.security.BuildFailClosedGuard
import app.platform.client.core.network.security.DeepLinkAction
import app.platform.client.core.network.security.DeepLinkSecurityValidator
import app.platform.client.core.network.transport.CensorshipResilientTransportManager
import app.platform.client.core.network.websocket.MessageWebSocketClient
import app.platform.client.core.notifications.NotificationPreferencesManager
import app.platform.client.core.notifications.PushNotificationCoordinator
import app.platform.client.core.notifications.SovereignNotificationChannels
import app.platform.client.core.notifications.SseNotificationStreamClient
import app.platform.client.core.security.database.EncryptedDatabaseManager
import app.platform.client.core.security.privacy.DisplayPrivacyShield
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.core.security.suicide.BannedDeviceManager
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.core.security.suicide.SuicideWiper
import app.platform.client.repository.AccountRepository
import app.platform.client.ui.screens.chat.components.ChatFileHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.platform.client.ui.screens.components.BanDeviceModal
import app.platform.client.ui.screens.components.PinUnlockOverlay
import app.platform.client.ui.screens.components.SimLockScreen
import app.platform.client.ui.screens.chat.components.NetworkLostBottomSheet
import app.platform.client.ui.screens.login.LoginScreen
import app.platform.client.ui.screens.registeration.CreateAccountScreen
import app.platform.client.ui.screens.MainScreen
import app.platform.client.core.call.service.CallCoordinator
import app.platform.client.ui.screens.call.ActiveCallOverlayHost
import app.platform.client.ui.screens.WelcomeScreen
import app.platform.client.ui.screens.restore.RestoreScreen
import app.platform.client.ui.screens.settings.components.CorrelatedFaultBottomSheet
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.LithoqTheme

enum class AppDestination {
    WELCOME,
    LOGIN,
    CREATE_ACCOUNT,
    RESTORE_ACCOUNT,
    MAIN
}

class MainActivity : FragmentActivity() {

    private var pendingDeepLinkUri by mutableStateOf<android.net.Uri?>(null)
    private var pendingNotificationChatId by mutableStateOf<String?>(null)
    private var pendingFocusMessageId by mutableStateOf<String?>(null)
    private var activityHasWindowFocus by mutableStateOf(true)
    private var activityInMultiWindowMode by mutableStateOf(false)
    private var activityInPictureInPictureMode by mutableStateOf(false)

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        activityHasWindowFocus = hasFocus
        app.platform.client.core.security.privacy.WindowFocusPrivacyGuard.onWindowFocusChanged(window, hasFocus)
        if (hasFocus) {
            app.platform.client.core.security.privacy.SovereignClipboardManager
                .flushExpiredClipboardIfFocused(applicationContext)
        }
    }

    override fun onMultiWindowModeChanged(
        isInMultiWindowMode: Boolean,
        newConfig: android.content.res.Configuration
    ) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        activityInMultiWindowMode = isInMultiWindowMode
        activityInPictureInPictureMode = this.isInPictureInPictureMode
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: android.content.res.Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        activityInPictureInPictureMode = isInPictureInPictureMode
        activityInMultiWindowMode = this.isInMultiWindowMode
    }

    override fun onDestroy() {
        app.platform.client.core.security.privacy.DisplayPrivacyShield.setPrivacyCurtainEngaged(false)
        app.platform.client.core.security.privacy.UsbSecurityMonitor.stopMonitoring(applicationContext, hostToken = this)
        SimBindingManager.stopMonitoring(applicationContext)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.data?.let { pendingDeepLinkUri = it }
        val nextConvId = intent.getStringExtra(SovereignNotificationChannels.EXTRA_OPEN_CONVERSATION_ID)
            ?.takeIf { it.isNotBlank() }
        val nextFocusMsgId = intent.getStringExtra(SovereignNotificationChannels.EXTRA_FOCUS_MESSAGE_ID)
            ?.takeIf { it.isNotBlank() }
        if (nextConvId != null) {
            pendingNotificationChatId = nextConvId
            pendingFocusMessageId = nextFocusMsgId
        } else if (nextFocusMsgId != null) {
            pendingFocusMessageId = nextFocusMsgId
        }
        if (intent.getBooleanExtra(SovereignNotificationChannels.EXTRA_OPEN_ACTIVE_CALL, false)) {
            CallCoordinator.getInstance(applicationContext).restoreFromMinimized()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            pendingDeepLinkUri = intent?.data
            pendingNotificationChatId = intent
                ?.getStringExtra(SovereignNotificationChannels.EXTRA_OPEN_CONVERSATION_ID)
                ?.takeIf { it.isNotBlank() }
            pendingFocusMessageId = intent
                ?.getStringExtra(SovereignNotificationChannels.EXTRA_FOCUS_MESSAGE_ID)
                ?.takeIf { it.isNotBlank() }
            if (intent?.getBooleanExtra(SovereignNotificationChannels.EXTRA_OPEN_ACTIVE_CALL, false) == true) {
                CallCoordinator.getInstance(applicationContext).restoreFromMinimized()
            }
        }

        // Install process-wide uncaught exception handler & replay any prior fatal crash safely
        GlobalFaultHandler.install(application)

        // Enforce fail-closed debug bypass lockouts in Release builds before opening storage/network
        BuildFailClosedGuard.lockDebugBypassesInRelease()

        // Initialize Silicon Display, Network & Memory Defenses
        DisplayPrivacyShield.initialize(application)
        DisplayPrivacyShield.secureWindow(this)
        activityInMultiWindowMode = this.isInMultiWindowMode
        activityInPictureInPictureMode = this.isInPictureInPictureMode
        NetworkModule.initialize(application)
        SimBindingManager.startMonitoring(applicationContext)
        app.platform.client.core.security.privacy.UsbSecurityMonitor.startMonitoring(
            context = applicationContext,
            hostToken = this
        )
        try {
            EncryptedDatabaseManager.initialize(application)
        } catch (_: Exception) {}

        setContent {
            LithoqTheme {
                val isBanned by BannedDeviceManager.isBanned.collectAsState()

                if (isBanned) {
                    BanDeviceModal(
                        onExitApp = {
                            SuicideWiper.terminateProcess()
                        }
                    )
                } else {
                    val networkMonitor = remember { NetworkModule.getNetworkMonitor(this@MainActivity) }
                    val networkStatus by networkMonitor.status.collectAsState()

                    val isOffline = networkStatus.isOffline
                    val currentIsOffline by rememberUpdatedState(isOffline)

                    val initialSessionManager = remember { SessionManager.getInstance(this@MainActivity) }
                    var currentDestination by rememberSaveable {
                        mutableStateOf(
                            if (initialSessionManager.isLoggedIn()) {
                                AppDestination.MAIN
                            } else {
                                AppDestination.WELCOME
                            }
                        )
                    }
                    var isAppUnlocked by rememberSaveable {
                        mutableStateOf(!DuressSecurityManager.isAppLockEnabled(this@MainActivity))
                    }
                    val hardwareAuthRequired by UnifiedDatabaseKeyManager.authenticationRequired.collectAsState()
                    val awaitingBootSimSettle by SimBindingManager.awaitingBootSimSettle.collectAsState()
                    val numberChangeGateActive by SimBindingManager.numberChangeGateActive.collectAsState()
                    val appLockEnabledNow = DuressSecurityManager.isAppLockEnabled(this@MainActivity)
                    val softLockReason = if (currentDestination == AppDestination.MAIN) {
                        SessionManager.resolveSoftLockReason(
                            isSimSettling = awaitingBootSimSettle || numberChangeGateActive,
                            isAppLockLocked = appLockEnabledNow && !isAppUnlocked,
                            isStrongBoxLocked = hardwareAuthRequired
                        )
                    } else {
                        null
                    }
                    val clientSessionState = SessionManager.resolveClientSessionState(
                        isLoggedIn = initialSessionManager.isLoggedIn(),
                        isSoftLocked = softLockReason != null,
                        isHardRevoked = currentDestination == AppDestination.WELCOME && !initialSessionManager.isLoggedIn()
                    )
                    SideEffect {
                        SessionManager.setAppLockLocked(
                            currentDestination == AppDestination.MAIN && appLockEnabledNow && !isAppUnlocked
                        )
                    }
                    var decoyReloadNonce by remember { mutableIntStateOf(0) }
                    var magicVerifyToken by rememberSaveable { mutableStateOf<String?>(null) }
                    var magicLoginToken by rememberSaveable { mutableStateOf<String?>(null) }
                    var prefillLoginIdentifier by rememberSaveable { mutableStateOf<String?>(null) }
                    var emergencyDialogTitle by remember { mutableStateOf<String?>(null) }
                    var emergencyDialogMessage by remember { mutableStateOf<String?>(null) }
                    var pendingSensitiveDeepLink by remember { mutableStateOf<Pair<DeepLinkAction, String>?>(null) }
                    var isExecutingSensitiveDeepLink by remember { mutableStateOf(false) }
                    var showFullScreenCallPrompt by remember { mutableStateOf(false) }
                    val accountRepository = remember { AccountRepository() }
                    val coroutineScope = rememberCoroutineScope()
                    var notificationPermissionPrompted by rememberSaveable { mutableStateOf(false) }
                    val simPermissionLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestMultiplePermissions()
                    ) { _ ->
                        SimBindingManager.recheckNow(this@MainActivity)
                    }
                    val notificationPermissionLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestPermission()
                    ) { _ ->
                        PushNotificationCoordinator.initializeAndSync(this@MainActivity)
                        val sm = SessionManager.getInstance(this@MainActivity)
                        val isDemo = NetworkEnvironmentConfig.isDebugBuild &&
                            (sm.getAccountId() == "TEST-8842-DEM9" || sm.getAccessToken()?.startsWith("test_") == true)
                        val unlockedNow = !DuressSecurityManager.isAppLockEnabled(this@MainActivity) ||
                            !SessionManager.isAppLockLocked()
                        if (!isDemo &&
                            unlockedNow &&
                            !SimBindingManager.hasPhoneStatePermission(this@MainActivity) &&
                            !SimBindingManager.hasPromptedStartupPermission(this@MainActivity)
                        ) {
                            SimBindingManager.markStartupPermissionPrompted(this@MainActivity)
                            simPermissionLauncher.launch(SimBindingManager.getRequiredRuntimePermissions())
                        }
                    }

                    LaunchedEffect(isOffline, currentDestination, softLockReason) {
                        if (!isOffline) {
                            accountRepository.flushPendingServerRevokeIfAny(this@MainActivity)
                            val sm = SessionManager.getInstance(this@MainActivity)
                            if (currentDestination == AppDestination.MAIN &&
                                softLockReason == null &&
                                sm.isLoggedIn() &&
                                !sm.isDemoSession()
                            ) {
                                withContext(Dispatchers.IO) {
                                    if (SessionRefreshCoordinator.isAccessTokenExpiringSoon(
                                            accessToken = sm.getAccessToken(),
                                            fallbackExpiresAtIso = sm.getExpiresAt()
                                        )
                                    ) {
                                        SessionRefreshCoordinator.ensureFreshAccessTokenBlocking(
                                            sessionManager = sm,
                                            tokenApiProvider = { NetworkModule.getIdentityApiService(this@MainActivity) },
                                            integrityProvider = NetworkModule.createRefreshIntegrityProvider(this@MainActivity)
                                        )
                                    }
                                    if (sm.currentClientState(this@MainActivity) == ClientSessionState.ACTIVE) {
                                        runCatching { MessageWebSocketClient.getInstance(this@MainActivity).connect() }
                                        runCatching { PushNotificationCoordinator.initializeAndSync(this@MainActivity) }
                                        runCatching { PrekeyReplenishmentManager.triggerPassiveSync(this@MainActivity) }
                                        runCatching { app.platform.client.repository.MessageRepository().flushQueuedOfflineMessages(this@MainActivity) }
                                    }
                                }
                            }
                        }
                    }

                    LaunchedEffect(currentDestination, softLockReason) {
                        if (currentDestination == AppDestination.MAIN && softLockReason == null) {
                            app.platform.client.repository.ReminderRepository.getInstance()
                                .rescheduleAllActiveReminders(this@MainActivity)
                            app.platform.client.repository.ScheduledMessageRepository.getInstance()
                                .reconcileAndRescheduleOnUnlock(this@MainActivity)
                        }
                    }

                    LaunchedEffect(currentDestination) {
                        if (currentDestination != AppDestination.MAIN) {
                            val pendingNotice = SessionManager.getInstance(this@MainActivity).consumeSimLogoutNotice()
                            if (pendingNotice != null) {
                                emergencyDialogTitle = pendingNotice.first
                                emergencyDialogMessage = pendingNotice.second
                            }
                        }
                        if (currentDestination == AppDestination.MAIN) {
                            val sm = SessionManager.getInstance(this@MainActivity)
                            val isDemo = NetworkEnvironmentConfig.isDebugBuild &&
                                (sm.getAccountId() == "TEST-8842-DEM9" || sm.getAccessToken()?.startsWith("test_") == true)
                            if (!isDemo &&
                                sm.isLoggedIn() &&
                                !SimBindingManager.isNumberChangeWindowActive() &&
                                SimBindingManager.isSimMissingOrMismatched(this@MainActivity)
                            ) {
                                val snap = SimBindingManager.getSnapshot(this@MainActivity, forceRefresh = true)
                                val title = if (!snap.permissionGranted) "Phone Permission Required" else "SIM Missing — Signed Out"
                                val msg = if (!snap.permissionGranted) {
                                    "Grant Phone permission and keep your registered SIM inserted to use Lithoq."
                                } else {
                                    "Signed out automatically because your registered SIM card is missing or changed."
                                }
                                accountRepository.logoutOnSimViolation(this@MainActivity, title, msg)
                                return@LaunchedEffect
                            }
                            if (softLockReason == null) {
                                CensorshipResilientTransportManager.triggerSilentBridgeSync(this@MainActivity)
                                if (!isOffline) {
                                    PushNotificationCoordinator.initializeAndSync(this@MainActivity)
                                }
                            }
                            SimBindingManager.recheckNow(this@MainActivity)
                        }
                    }

                    LaunchedEffect(currentDestination, softLockReason) {
                        if (currentDestination == AppDestination.MAIN && softLockReason == null) {
                            val sm = SessionManager.getInstance(this@MainActivity)
                            val isDemo = NetworkEnvironmentConfig.isDebugBuild &&
                                (sm.getAccountId() == "TEST-8842-DEM9" || sm.getAccessToken()?.startsWith("test_") == true)
                            if (!notificationPermissionPrompted &&
                                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                !SovereignNotificationChannels.hasPostNotificationsPermission(this@MainActivity)
                            ) {
                                notificationPermissionPrompted = true
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else if (!isDemo &&
                                !SimBindingManager.hasPhoneStatePermission(this@MainActivity) &&
                                !SimBindingManager.hasPromptedStartupPermission(this@MainActivity)
                            ) {
                                SimBindingManager.markStartupPermissionPrompted(this@MainActivity)
                                simPermissionLauncher.launch(SimBindingManager.getRequiredRuntimePermissions())
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                                !SovereignNotificationChannels.canUseFullScreenIntent(this@MainActivity) &&
                                !NotificationPreferencesManager.hasPromptedFullScreenIntent(this@MainActivity)
                            ) {
                                NotificationPreferencesManager.markFullScreenIntentPrompted(this@MainActivity)
                                showFullScreenCallPrompt = true
                            }
                        }
                    }

                    LaunchedEffect(Unit) {
                        SimBindingManager.logoutSignals.collect { signal ->
                            val sm = SessionManager.getInstance(this@MainActivity)
                            if (!SimBindingManager.isNumberChangeWindowActive() &&
                                (sm.isLoggedIn() || currentDestination == AppDestination.MAIN)
                            ) {
                                if (sm.isLoggedIn()) {
                                    accountRepository.logoutOnSimViolation(
                                        context = this@MainActivity,
                                        noticeTitle = signal.title,
                                        noticeMessage = signal.message
                                    )
                                } else {
                                    sm.consumeSimLogoutNotice()
                                    isAppUnlocked = true
                                    currentDestination = AppDestination.WELCOME
                                    emergencyDialogTitle = signal.title
                                    emergencyDialogMessage = signal.message
                                }
                            }
                        }
                    }

                    LaunchedEffect(Unit) {
                        val sm = SessionManager.getInstance(this@MainActivity)
                        val handleSessionExpired: (SessionExpiredSignal) -> Unit = { signal ->
                            try {
                                MessageWebSocketClient.getInstance(this@MainActivity).disconnect()
                            } catch (_: Throwable) {}
                            try {
                                SseNotificationStreamClient.stop(pausedByUser = false)
                            } catch (_: Throwable) {}
                            sm.consumeSimLogoutNotice()
                            isAppUnlocked = true
                            currentDestination = AppDestination.WELCOME
                            if (signal.showNoticeDialog) {
                                emergencyDialogTitle = signal.titleOverride ?: when (signal.cause) {
                                    HardRevokeCause.SIM_SWAP_OR_EJECTED -> "SIM Security Alert"
                                    HardRevokeCause.PANIC_LOCK -> "Panic Lock Activated"
                                    HardRevokeCause.REMOTE_REVOCATION -> "Device Session Revoked"
                                    HardRevokeCause.USER_LOGOUT -> "Signed Out"
                                    HardRevokeCause.REFRESH_REJECTED -> "Session Expired"
                                }
                                emergencyDialogMessage = signal.reason
                            } else {
                                emergencyDialogTitle = null
                                emergencyDialogMessage = null
                                android.widget.Toast.makeText(
                                    this@MainActivity,
                                    signal.reason,
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                        sm.consumePendingSessionExpiredSignal()?.let(handleSessionExpired)
                        sm.sessionExpiredEvents.collect { signal ->
                            handleSessionExpired(signal)
                        }
                    }

                    DisposableEffect(this@MainActivity) {
                        val observer = LifecycleEventObserver { _, event ->
                            when (event) {
                                Lifecycle.Event.ON_RESUME -> {
                                    activityHasWindowFocus = this@MainActivity.hasWindowFocus()
                                    activityInMultiWindowMode = this@MainActivity.isInMultiWindowMode
                                    activityInPictureInPictureMode = this@MainActivity.isInPictureInPictureMode
                                    NetworkModule.getNetworkMonitor(this@MainActivity).recheckNow()
                                    app.platform.client.core.security.privacy.UsbSecurityMonitor.refreshNow(this@MainActivity)
                                    ChatFileHelper.purgeTransientExternalExports(this@MainActivity)
                                    val appLockOn = DuressSecurityManager.isAppLockEnabled(this@MainActivity)
                                    if (currentDestination == AppDestination.MAIN && appLockOn) {
                                        if (isAppUnlocked && DuressSecurityManager.evaluateLockOnResume(this@MainActivity)) {
                                            isAppUnlocked = false
                                        }
                                        if (isAppUnlocked) {
                                            DuressSecurityManager.clearAppBackgroundedTimestamp(this@MainActivity)
                                        }
                                    } else if (!appLockOn && !isAppUnlocked) {
                                        isAppUnlocked = true
                                    }
                                    if (currentDestination == AppDestination.MAIN && isAppUnlocked) {
                                        SimBindingManager.checkAndSyncOnResume(this@MainActivity)
                                        if (!currentIsOffline) {
                                            PrekeyReplenishmentManager.triggerPassiveSync(this@MainActivity)
                                            AvatarSyncManager.triggerPassiveSync(this@MainActivity)
                                        }
                                    }
                                }
                                Lifecycle.Event.ON_STOP -> {
                                    PushNotificationCoordinator.setActiveConversation(this@MainActivity, null)
                                    if (!this@MainActivity.isChangingConfigurations &&
                                        currentDestination == AppDestination.MAIN &&
                                        DuressSecurityManager.isAppLockEnabled(this@MainActivity)
                                    ) {
                                        DuressSecurityManager.recordAppBackgrounded(this@MainActivity)
                                        if (DuressSecurityManager.getAppLockTimeout(this@MainActivity) ==
                                            DuressSecurityManager.AppLockTimeout.IMMEDIATE
                                        ) {
                                            isAppUnlocked = false
                                        }
                                    }
                                }
                                else -> {}
                            }
                        }
                        this@MainActivity.lifecycle.addObserver(observer)
                        onDispose { this@MainActivity.lifecycle.removeObserver(observer) }
                    }

                    LaunchedEffect(pendingDeepLinkUri, isAppUnlocked, hardwareAuthRequired, currentDestination) {
                        val uri = pendingDeepLinkUri ?: return@LaunchedEffect
                        val sessionMgr = SessionManager.getInstance(this@MainActivity)
                        val blockedByAppLock = !isAppUnlocked &&
                            DuressSecurityManager.isAppLockEnabled(this@MainActivity) &&
                            (currentDestination == AppDestination.MAIN || sessionMgr.isLoggedIn())
                        if (blockedByAppLock || hardwareAuthRequired) {
                            return@LaunchedEffect
                        }
                        pendingDeepLinkUri = null
                        val configuredHost = try {
                            java.net.URI(NetworkModule.baseUrl).host?.takeIf { it.isNotBlank() }
                        } catch (_: Exception) {
                            null
                        }
                        val appLinkHost = try {
                            getString(R.string.lithoq_app_link_host).trim().takeIf { it.isNotBlank() }
                        } catch (_: Throwable) {
                            null
                        }
                        val allowedHosts = listOfNotNull(appLinkHost, configuredHost)
                            .ifEmpty { listOf(SovereignCertificatePinner.DEFAULT_PRODUCTION_DOMAIN) }
                        val validated = allowedHosts.firstNotNullOfOrNull { hostCandidate ->
                            DeepLinkSecurityValidator.parseAndValidate(
                                rawUri = uri.toString(),
                                allowedProductionHost = hostCandidate,
                                isDebugBuild = NetworkEnvironmentConfig.isDebugBuild
                            )
                        } ?: return@LaunchedEffect
                        val token = validated.token
                        val activeAuthenticatedSession = currentDestination == AppDestination.MAIN || sessionMgr.isLoggedIn()

                        when (validated.action) {
                            DeepLinkAction.MAGIC_VERIFY -> {
                                if (activeAuthenticatedSession) {
                                    emergencyDialogTitle = "Sign Out Required"
                                    emergencyDialogMessage =
                                        "Account verification links cannot override an active signed-in session. Sign out first before switching accounts."
                                } else {
                                    magicVerifyToken = token
                                    currentDestination = AppDestination.CREATE_ACCOUNT
                                }
                            }
                            DeepLinkAction.MAGIC_LOGIN -> {
                                if (activeAuthenticatedSession) {
                                    emergencyDialogTitle = "Sign Out Required"
                                    emergencyDialogMessage =
                                        "Sign-in links cannot hijack an active signed-in session. Sign out first before signing into another account."
                                } else {
                                    magicLoginToken = token
                                    currentDestination = AppDestination.LOGIN
                                }
                            }
                            DeepLinkAction.EMERGENCY_REVOKE,
                            DeepLinkAction.PANIC_LOCK -> {
                                pendingSensitiveDeepLink = validated.action to token
                            }
                        }
                    }

                    AnimatedContent(
                        targetState = currentDestination,
                        transitionSpec = {
                            val isForward = targetState != AppDestination.WELCOME &&
                                (initialState == AppDestination.WELCOME || targetState.ordinal >= initialState.ordinal)
                            LithoqMotion.sharedAxisX(isForward = isForward)
                        },
                        label = "AppNavigation"
                    ) { destination ->
                    when (destination) {
                        AppDestination.WELCOME -> {
                            WelcomeScreen(
                                onLoginClick = {
                                    prefillLoginIdentifier = null
                                    currentDestination = AppDestination.LOGIN
                                },
                                onPrefilledLoginClick = { savedAccountId ->
                                    prefillLoginIdentifier = savedAccountId
                                    currentDestination = AppDestination.LOGIN
                                },
                                onRegisterClick = {
                                    prefillLoginIdentifier = null
                                    currentDestination = AppDestination.CREATE_ACCOUNT
                                },
                                onRestoreClick = {
                                    prefillLoginIdentifier = null
                                    currentDestination = AppDestination.RESTORE_ACCOUNT
                                },
                                onQuickLoginSuccess = {
                                    prefillLoginIdentifier = null
                                    isAppUnlocked = true
                                    currentDestination = AppDestination.MAIN
                                }
                            )
                        }

                        AppDestination.LOGIN -> {
                            LoginScreen(
                                initialMagicLoginToken = magicLoginToken,
                                initialIdentifier = prefillLoginIdentifier,
                                onBackClick = {
                                    magicLoginToken = null
                                    prefillLoginIdentifier = null
                                    currentDestination = AppDestination.WELCOME
                                },
                                onNavigateToRegister = {
                                    magicLoginToken = null
                                    prefillLoginIdentifier = null
                                    currentDestination = AppDestination.CREATE_ACCOUNT
                                },
                                onNavigateToRestore = {
                                    magicLoginToken = null
                                    prefillLoginIdentifier = null
                                    currentDestination = AppDestination.RESTORE_ACCOUNT
                                },
                                onLoginSuccess = {
                                    magicLoginToken = null
                                    prefillLoginIdentifier = null
                                    isAppUnlocked = true
                                    currentDestination = AppDestination.MAIN
                                }
                            )
                        }

                        AppDestination.CREATE_ACCOUNT -> {
                            CreateAccountScreen(
                                initialMagicVerifyToken = magicVerifyToken,
                                onRegistrationSuccess = {
                                    magicVerifyToken = null
                                    currentDestination = AppDestination.MAIN
                                },
                                onBackClick = {
                                    magicVerifyToken = null
                                    currentDestination = AppDestination.WELCOME
                                }
                            )
                        }

                        AppDestination.RESTORE_ACCOUNT -> {
                            RestoreScreen(
                                onRestoreSuccess = { currentDestination = AppDestination.MAIN },
                                onBackClick = { currentDestination = AppDestination.WELCOME },
                                onNavigateToRegister = { currentDestination = AppDestination.CREATE_ACCOUNT }
                            )
                        }

                        AppDestination.MAIN -> {
                            when (softLockReason) {
                                SoftLockReason.APP_LOCK -> {
                                    PinUnlockOverlay(
                                        onUnlocked = { duressTriggered ->
                                            app.platform.client.core.security.privacy.UsbSecurityMonitor.dismissUsbLockBanner()
                                            DuressSecurityManager.clearAppBackgroundedTimestamp(this@MainActivity)
                                            isAppUnlocked = true
                                            if (duressTriggered) {
                                                decoyReloadNonce++
                                            }
                                        },
                                        onForgotPinSignOutComplete = {
                                            app.platform.client.core.security.privacy.UsbSecurityMonitor.dismissUsbLockBanner()
                                            pendingNotificationChatId = null
                                            pendingFocusMessageId = null
                                            pendingDeepLinkUri = null
                                            showFullScreenCallPrompt = false
                                            isAppUnlocked = true
                                            currentDestination = AppDestination.WELCOME
                                        }
                                    )
                                }

                                SoftLockReason.SIM_SETTLING -> {
                                    SimSettlingGateOverlay(
                                        onRecheckClick = {
                                            SimBindingManager.recheckNow(this@MainActivity)
                                        }
                                    )
                                }

                                SoftLockReason.STRONGBOX_AUTH_REQUIRED -> {
                                    // Keep MainScreen unmounted while the biometric custody gate handles unlock below.
                                    Surface(
                                        modifier = Modifier.fillMaxSize(),
                                        color = Color(0xFFF8FAFC)
                                    ) {}
                                }

                                null -> {
                                    key(decoyReloadNonce) {
                                        androidx.compose.foundation.layout.Box(modifier = Modifier.fillMaxSize()) {
                                            MainScreen(
                                                isOffline = isOffline,
                                                pendingOpenConversationId = if (clientSessionState == ClientSessionState.ACTIVE) {
                                                    pendingNotificationChatId
                                                } else {
                                                    null
                                                },
                                                onConsumePendingConversationId = { pendingNotificationChatId = null },
                                                pendingFocusMessageId = if (clientSessionState == ClientSessionState.ACTIVE) {
                                                    pendingFocusMessageId
                                                } else {
                                                    null
                                                },
                                                onConsumePendingFocusMessageId = { pendingFocusMessageId = null },
                                                onLogoutClick = {
                                                    isAppUnlocked = true
                                                    currentDestination = AppDestination.WELCOME
                                                }
                                            )

                                            ActiveCallOverlayHost(
                                                coordinator = CallCoordinator.getInstance(this@MainActivity)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                    SettingsBottomSheet(
                        isOpen = showFullScreenCallPrompt && softLockReason == null,
                        onDismiss = { showFullScreenCallPrompt = false },
                        title = "Allow Lockscreen Call Alerts",
                        subtitle = "Android 14+ Full-Screen Incoming Call Permission",
                        icon = Icons.Default.Security,
                        iconTint = Color(0xFF1E758C),
                        iconBgColor = Color(0xFFE6F4F8)
                    ) {
                        Text(
                            text = "Android 14+ requires Full-Screen Intent permission so incoming encrypted voice and video calls wake your lockscreen immediately.",
                            color = Color(0xFF475569),
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                        androidx.compose.foundation.layout.Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            androidx.compose.material3.OutlinedButton(
                                onClick = { showFullScreenCallPrompt = false },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = LithoqMetrics.smallButtonMinHeight),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("Not Now", color = Color(0xFF64748B), fontWeight = FontWeight.SemiBold)
                            }
                            Button(
                                onClick = {
                                    showFullScreenCallPrompt = false
                                    SovereignNotificationChannels.launchFullScreenIntentSettings(this@MainActivity)
                                },
                                modifier = Modifier
                                    .weight(1.3f)
                                    .heightIn(min = LithoqMetrics.smallButtonMinHeight),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E758C))
                            ) {
                                Text("Allow", color = Color.White, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    val activeSensitiveLink = pendingSensitiveDeepLink
                    SettingsBottomSheet(
                        isOpen = activeSensitiveLink != null,
                        onDismiss = {
                            if (!isExecutingSensitiveDeepLink) {
                                pendingSensitiveDeepLink = null
                            }
                        },
                        title = when (activeSensitiveLink?.first) {
                            DeepLinkAction.PANIC_LOCK -> "Confirm Emergency Panic Lock?"
                            DeepLinkAction.EMERGENCY_REVOKE -> "Confirm Emergency Session Revoke?"
                            else -> ""
                        },
                        icon = Icons.Default.Security,
                        iconTint = Color(0xFFDC2626),
                        iconBgColor = Color(0xFFFEF2F2)
                    ) {
                        val action = activeSensitiveLink?.first
                        val token = activeSensitiveLink?.second.orEmpty()
                        Text(
                            text = when (action) {
                                DeepLinkAction.PANIC_LOCK ->
                                    "This emergency link will immediately freeze your entire account across all devices until Sovereign Recovery is completed. Only proceed if you intentionally triggered this alert."
                                DeepLinkAction.EMERGENCY_REVOKE ->
                                    "This security link will terminate the unrecognized device session referenced by the alert token."
                                else -> ""
                            },
                            color = Color(0xFF475569),
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = { pendingSensitiveDeepLink = null },
                                enabled = !isExecutingSensitiveDeepLink,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = LithoqMetrics.smallButtonMinHeight),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("Cancel", fontWeight = FontWeight.SemiBold)
                            }
                            Button(
                                onClick = {
                                    if (isExecutingSensitiveDeepLink || token.isBlank() || action == null) return@Button
                                    isExecutingSensitiveDeepLink = true
                                    coroutineScope.launch {
                                        try {
                                            when (action) {
                                                DeepLinkAction.EMERGENCY_REVOKE -> {
                                                    when (val res = accountRepository.executeEmergencyRevokeToken(this@MainActivity, token)) {
                                                        is NetworkResult.Success -> {
                                                            emergencyDialogTitle = "Device Session Revoked"
                                                            emergencyDialogMessage = res.data.message.ifBlank {
                                                                "The unrecognized device session was immediately terminated."
                                                            }
                                                        }
                                                        is NetworkResult.Failure -> {
                                                            emergencyDialogTitle = "Emergency Revoke Failed"
                                                            emergencyDialogMessage = res.message
                                                        }
                                                    }
                                                }
                                                DeepLinkAction.PANIC_LOCK -> {
                                                    when (val res = accountRepository.executeEmergencyPanicLockToken(this@MainActivity, token)) {
                                                        is NetworkResult.Success -> {
                                                            currentDestination = AppDestination.WELCOME
                                                            emergencyDialogTitle = "Emergency Panic Lock Activated"
                                                            emergencyDialogMessage = listOfNotNull(
                                                                res.data.message.takeIf { it.isNotBlank() },
                                                                res.data.unlockInstructions?.takeIf { it.isNotBlank() }
                                                            ).joinToString("\n\n")
                                                        }
                                                        is NetworkResult.Failure -> {
                                                            emergencyDialogTitle = "Panic Lock Failed"
                                                            emergencyDialogMessage = res.message
                                                        }
                                                    }
                                                }
                                                else -> Unit
                                            }
                                        } finally {
                                            isExecutingSensitiveDeepLink = false
                                            pendingSensitiveDeepLink = null
                                        }
                                    }
                                },
                                enabled = !isExecutingSensitiveDeepLink,
                                modifier = Modifier
                                    .weight(1.3f)
                                    .heightIn(min = LithoqMetrics.smallButtonMinHeight),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                            ) {
                                Text(
                                    text = if (action == DeepLinkAction.PANIC_LOCK) "Lock Account" else "Revoke Session",
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    SettingsBottomSheet(
                        isOpen = emergencyDialogTitle != null && emergencyDialogMessage != null,
                        onDismiss = {
                            emergencyDialogTitle = null
                            emergencyDialogMessage = null
                        },
                        title = emergencyDialogTitle.orEmpty(),
                        icon = Icons.Default.Security,
                        iconTint = Color(0xFFDC2626),
                        iconBgColor = Color(0xFFFEF2F2)
                    ) {
                        Text(
                            text = emergencyDialogMessage.orEmpty(),
                            color = Color(0xFF475569),
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                        Button(
                            onClick = {
                                emergencyDialogTitle = null
                                emergencyDialogMessage = null
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = LithoqMetrics.buttonMinHeight),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E758C))
                        ) {
                            Text("OK", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }

                    // Block ONLY unauthenticated network-bound onboarding/recovery flows when offline;
                    // ACTIVE logged-in sessions open local SQLCipher chats immediately in airplane mode.
                    NetworkLostBottomSheet(
                        isOpen = isOffline &&
                            (currentDestination == AppDestination.LOGIN ||
                                currentDestination == AppDestination.CREATE_ACCOUNT ||
                                currentDestination == AppDestination.RESTORE_ACCOUNT)
                    )

                    // Global Correlated Fault Bottom-to-Up Overlay (crashes, background faults & HTTP 5xx)
                    val activeCorrelatedFault by GlobalFaultHandler.activeAlertFault.collectAsState()
                    CorrelatedFaultBottomSheet(
                        fault = activeCorrelatedFault,
                        onDismiss = { GlobalFaultHandler.dismissActiveAlert() }
                    )

                    // Full-Screen SIM Safety Gate (when active outside logout transition; zero PIN-rebind)
                    val simHardLock by SimBindingManager.hardLockState.collectAsState()
                    var isCheckingSim by remember { mutableStateOf(false) }
                    var simLockError by remember { mutableStateOf<String?>(null) }
                    val activeSimLock = simHardLock
                    if (activeSimLock != null && currentDestination == AppDestination.MAIN && !SimBindingManager.isNumberChangeWindowActive()) {
                        SimLockScreen(
                            lockState = activeSimLock,
                            isBusy = isCheckingSim,
                            errorMessage = simLockError,
                            onRecheckSimClick = {
                                isCheckingSim = true
                                simLockError = null
                                coroutineScope.launch {
                                    val stillLocked = SimBindingManager.recheckNow(this@MainActivity)
                                    val serverRes = accountRepository.verifySimBindingWithServer(this@MainActivity)
                                    isCheckingSim = false
                                    if (stillLocked != null && serverRes is NetworkResult.Failure) {
                                        simLockError = serverRes.message
                                    } else if (SimBindingManager.hardLockState.value != null) {
                                        simLockError = "Bound SIM is still absent or mismatched."
                                    }
                                }
                            },
                            onGrantPermissionClick = {
                                simPermissionLauncher.launch(SimBindingManager.getRequiredRuntimePermissions())
                            },
                            onLockAndLogoutClick = {
                                if (!isCheckingSim) {
                                    isCheckingSim = true
                                    coroutineScope.launch {
                                        accountRepository.logoutOnSimViolation(
                                            context = this@MainActivity,
                                            noticeTitle = activeSimLock.title,
                                            noticeMessage = activeSimLock.message
                                        )
                                        isCheckingSim = false
                                        isAppUnlocked = true
                                        currentDestination = AppDestination.WELCOME
                                    }
                                }
                            }
                        )
                    }

                    // StrongBox / TEE Hardware User-Auth Unlock Gate when 300s KeyStore window expires
                    var hwAuthError by remember { mutableStateOf<String?>(null) }
                    LaunchedEffect(hardwareAuthRequired) {
                        if (hardwareAuthRequired) {
                            hwAuthError = null
                            HardwareBiometricUnlocker.requestUnlock(
                                activity = this@MainActivity,
                                onUnlocked = {
                                    decoyReloadNonce++
                                },
                                onFailedOrCanceled = { msg ->
                                    hwAuthError = msg
                                }
                            )
                        }
                    }
                    if (hardwareAuthRequired) {
                        androidx.compose.material3.Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = Color(0xF5F8FAFC)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(32.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally
                            ) {
                                androidx.compose.material3.Icon(
                                    imageVector = Icons.Default.Security,
                                    contentDescription = "Hardware Custody Locked",
                                    tint = Color(0xFF1E758C),
                                    modifier = Modifier.size(56.dp)
                                )
                                Spacer(modifier = Modifier.height(16.dp))
                                Text(
                                    text = "Hardware Key Custody Locked",
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color(0xFF0F172A)
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = hwAuthError
                                        ?: "Verify your biometrics or device PIN to unlock encrypted storage.",
                                    fontSize = 13.sp,
                                    color = Color(0xFF475569),
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(24.dp))
                                Button(
                                    onClick = {
                                        hwAuthError = null
                                        HardwareBiometricUnlocker.requestUnlock(
                                            activity = this@MainActivity,
                                            onUnlocked = { decoyReloadNonce++ },
                                            onFailedOrCanceled = { msg -> hwAuthError = msg }
                                        )
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = LithoqMetrics.buttonMinHeight),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E758C))
                                ) {
                                    Text("Unlock Storage", color = Color.White, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }

                    // Live USB Data Bridge / Juice-Jacking Shield (ACTION_USB_STATE)
                    val liveUsbSnapshot by app.platform.client.core.security.privacy.UsbSecurityMonitor
                        .snapshot.collectAsState()
                    var previousUsbDataActive by remember {
                        mutableStateOf(liveUsbSnapshot.isActiveDataBridge)
                    }
                    var usbPlugAlertMessage by remember { mutableStateOf<String?>(null) }
                    LaunchedEffect(
                        liveUsbSnapshot,
                        currentDestination,
                        softLockReason,
                        activeSimLock,
                        appLockEnabledNow,
                        isAppUnlocked
                    ) {
                        if (currentDestination != AppDestination.MAIN) {
                            usbPlugAlertMessage = null
                            app.platform.client.core.security.privacy.UsbSecurityMonitor.dismissUsbLockBanner()
                        }
                        val action = app.platform.client.core.security.privacy.UsbBridgePolicy
                            .shouldLockOrAlertOnTransition(
                                previousActive = previousUsbDataActive,
                                currentActive = liveUsbSnapshot.isActiveDataBridge,
                                appLockEnabled = appLockEnabledNow,
                                isUnlockedMainSession = currentDestination == AppDestination.MAIN &&
                                    softLockReason == null &&
                                    activeSimLock == null &&
                                    isAppUnlocked,
                                isDebugBypassActive = app.platform.client.core.security.privacy
                                    .DeviceEnvironmentGuard.isDebugBypassEnabled
                            )
                        when (action) {
                            app.platform.client.core.security.privacy.UsbTransitionAction.AUTO_LOCK_AND_ALERT -> {
                                usbPlugAlertMessage = null
                                DuressSecurityManager.recordAppBackgrounded(this@MainActivity)
                                isAppUnlocked = false
                                app.platform.client.core.security.privacy.UsbSecurityMonitor
                                    .markUsbAutoLockTriggered(liveUsbSnapshot.activeModeLabel)
                            }
                            app.platform.client.core.security.privacy.UsbTransitionAction.ALERT_ONLY -> {
                                usbPlugAlertMessage =
                                    "Active ${liveUsbSnapshot.activeModeLabel} connection detected while unlocked. " +
                                        "Disconnect untrusted cables or enable App Lock in Settings to auto-lock immediately."
                            }
                            app.platform.client.core.security.privacy.UsbTransitionAction.NONE -> Unit
                        }
                        if (!liveUsbSnapshot.isActiveDataBridge) {
                            usbPlugAlertMessage = null
                        }
                        previousUsbDataActive = liveUsbSnapshot.isActiveDataBridge
                    }

                    SettingsBottomSheet(
                        isOpen = usbPlugAlertMessage != null && softLockReason == null && activeSimLock == null,
                        onDismiss = { usbPlugAlertMessage = null },
                        title = "USB Data Connection Detected",
                        subtitle = "Hardware Juice-Jacking Shield",
                        icon = Icons.Default.Security,
                        iconTint = Color(0xFFD97706),
                        iconBgColor = Color(0xFFFFFBEB)
                    ) {
                        Text(
                            text = usbPlugAlertMessage.orEmpty(),
                            color = Color(0xFF475569),
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                        Button(
                            onClick = { usbPlugAlertMessage = null },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = LithoqMetrics.buttonMinHeight),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E758C))
                        ) {
                            Text("Understood", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }

                    val hasAnyInternalAppFocus by app.platform.client.core.security.privacy.WindowFocusPrivacyGuard
                        .hasAnyFocusedAppWindow.collectAsState()
                    val isSensitiveUiActive = currentDestination == AppDestination.MAIN &&
                        softLockReason == null &&
                        activeSimLock == null
                    val targetCurtainReason = app.platform.client.core.security.privacy.WindowFocusPrivacyPolicy
                        .evaluateCurtainReason(
                            hasActivityWindowFocus = activityHasWindowFocus,
                            hasInternalOverlayFocus = hasAnyInternalAppFocus,
                            isInMultiWindowMode = activityInMultiWindowMode,
                            isInPictureInPictureMode = activityInPictureInPictureMode,
                            isSensitiveUiActive = isSensitiveUiActive
                        )
                    var debouncedFocusLossCurtain by remember { mutableStateOf(false) }
                    LaunchedEffect(targetCurtainReason) {
                        if (targetCurtainReason == app.platform.client.core.security.privacy.PrivacyCurtainReason.WINDOW_FOCUS_LOST) {
                            kotlinx.coroutines.delay(
                                app.platform.client.core.security.privacy.WindowFocusPrivacyPolicy.FOCUS_LOSS_DEBOUNCE_MS
                            )
                            debouncedFocusLossCurtain = true
                        } else {
                            debouncedFocusLossCurtain = false
                        }
                    }
                    val effectiveCurtainReason = app.platform.client.core.security.privacy.WindowFocusPrivacyPolicy
                        .resolveEffectiveCurtainReason(
                            targetReason = targetCurtainReason,
                            isFocusLossDebounceElapsed = debouncedFocusLossCurtain
                        )
                    LaunchedEffect(effectiveCurtainReason) {
                        DisplayPrivacyShield.setPrivacyCurtainEngaged(
                            effectiveCurtainReason != app.platform.client.core.security.privacy.PrivacyCurtainReason.NONE
                        )
                    }
                    DisposableEffect(Unit) {
                        onDispose { DisplayPrivacyShield.setPrivacyCurtainEngaged(false) }
                    }
                    app.platform.client.ui.screens.components.LithoqPrivacyCurtainOverlay(
                        reason = effectiveCurtainReason
                    )
                }
            }
        }
    }
}

@Composable
private fun SimSettlingGateOverlay(
    onRecheckClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(0xFFF8FAFC)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally
        ) {
            androidx.compose.material3.Icon(
                imageVector = Icons.Default.SimCardAlert,
                contentDescription = "Verifying Registered SIM",
                tint = Color(0xFF1E758C),
                modifier = Modifier.size(52.dp)
            )
            Spacer(modifier = Modifier.height(16.dp))
            CircularProgressIndicator(
                color = Color(0xFF1E758C),
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(28.dp)
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "Verifying Registered SIM",
                fontSize = 19.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color(0xFF0F172A)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Waiting for mobile carrier radio after reboot. Your 90-day session stays active while chats remain locked until verification completes.",
                fontSize = 13.sp,
                color = Color(0xFF475569),
                lineHeight = 19.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Spacer(modifier = Modifier.height(22.dp))
            OutlinedButton(
                onClick = onRecheckClick,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.heightIn(min = LithoqMetrics.smallButtonMinHeight)
            ) {
                Text("Recheck SIM", color = Color(0xFF1E758C), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
