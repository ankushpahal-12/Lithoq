package app.platform.client.ui.screens.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.platform.client.core.call.service.BlindCallTokenManager
import app.platform.client.core.call.service.CallPrivacyPreferencesManager
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.BackupVaultStatusResponse
import app.platform.client.core.network.api.ChatBackupStatusResponse
import app.platform.client.core.network.interceptor.SovereignCertificatePinner
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.network.security.BuildFailClosedGuard
import app.platform.client.core.network.transport.CensorshipResilientTransportManager
import app.platform.client.core.notifications.NotificationPreferencesManager
import app.platform.client.core.notifications.PushNotificationCoordinator
import app.platform.client.core.notifications.SovereignNotificationChannels
import app.platform.client.core.notifications.SseNotificationStreamClient
import app.platform.client.core.security.privacy.DeviceEnvironmentGuard
import app.platform.client.core.security.privacy.DisplayPrivacyShield
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.core.session.SessionManager
import app.platform.client.repository.AccountRepository
import app.platform.client.repository.CallHistoryRepository
import app.platform.client.repository.ChatBackupRepository
import app.platform.client.repository.MessageRepository
import app.platform.client.ui.screens.settings.notifications.NotificationSettingsUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ViewModel managing dedicated Sovereign Settings, Linked Devices routing,
 * Encryption Vaults & Custody, Watchdog timeout, and Emergency Controls.
 */
class SettingsViewModel(
    private val accountRepository: AccountRepository = AccountRepository(),
    private val chatBackupRepository: ChatBackupRepository = ChatBackupRepository(),
    private val messageRepository: MessageRepository = MessageRepository()
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private var isObservingNotifications = false
    private var isObservingTransport = false
    private var isObservingCallPrivacy = false
    private var loadedForAccountId: String? = null

    fun resetNavigation() {
        _uiState.update { it.copy(currentDestination = SettingsDestination.HOME) }
    }

    fun loadSettings(context: Context) {
        startObservingNotificationState(context)
        startObservingTransportState()
        startObservingCallPrivacyState(context)
        refreshBlockedUsersCount(context)
        val sessionManager = SessionManager.getInstance(context)
        val accountId = sessionManager.getAccountId().orEmpty()
        if (loadedForAccountId != null && loadedForAccountId != accountId) {
            _uiState.value = SettingsUiState()
        }
        loadedForAccountId = accountId
        val rawUsername = sessionManager.getUsername().orEmpty()
        val username = if (rawUsername.isNotBlank() && !rawUsername.startsWith("@")) "@$rawUsername" else rawUsername
        val isDemo = NetworkEnvironmentConfig.isDebugBuild &&
            (accountId == "TEST-8842-DEM9" || sessionManager.getAccessToken()?.startsWith("test_") == true)

        val transportCfg = CensorshipResilientTransportManager.getConfig(context)
        CensorshipResilientTransportManager.triggerSilentBridgeSync(context, force = false)
        val audit = evaluateTransportAndEnvironmentAudit(context, transportCfg)

        _uiState.update {
            it.copy(
                accountId = accountId,
                username = username,
                deadManInactivityHours = sessionManager.getWatchdogHours(168),
                transportPrivacyLevel = audit.transportLevel,
                activeTransportRoute = audit.activeSummary,
                isEnvironmentClean = audit.warnings.isEmpty(),
                environmentWarnings = audit.warnings,
                externalDisplayActive = audit.externalDisplay,
                isDemoMode = isDemo,
                transportConfig = transportCfg,
                buildIntegrityReport = audit.buildReport,
                identityBaseUrl = NetworkModule.baseUrl,
                messagingBaseUrl = NetworkModule.messagingBaseUrl,
                fileBaseUrl = NetworkModule.fileBaseUrl,
                isCustodySplitArmedLocally = chatBackupRepository.isZeroFrictionCustodyArmed(context),
                isAppLockEnabled = DuressSecurityManager.isAppLockEnabled(context),
                isDuressPinConfigured = DuressSecurityManager.hasDuressPinConfiguredLocally(context)
            )
        }

        if (isDemo) {
            _uiState.update { state ->
                state.copy(
                    backupVaultStatus = state.backupVaultStatus ?: BackupVaultStatusResponse(
                        configured = false,
                        failedAttempts = 0,
                        remainingAttempts = 10,
                        maxAttempts = 10,
                        shredded = false
                    ),
                    chatBackupStatus = state.chatBackupStatus ?: ChatBackupStatusResponse(configured = false)
                )
            }
        } else {
            viewModelScope.launch {
                val result = accountRepository.syncProfileWithServer(context)
                if (result is NetworkResult.Success) {
                    val fresh = result.data
                    val cleanHandle = if (fresh.username.isNotBlank() && !fresh.username.startsWith("@")) {
                        "@${fresh.username}"
                    } else {
                        fresh.username
                    }
                    _uiState.update {
                        it.copy(
                            accountId = fresh.accountId,
                            username = cleanHandle,
                            deadManInactivityHours = fresh.deadManInactivityHours ?: it.deadManInactivityHours
                        )
                    }
                }
            }
            refreshBackupVaultStatus(context)
            refreshChatBackupStatus(context)
        }
        refreshSimBindingStatus(context)
    }

    fun navigateTo(destination: SettingsDestination) {
        _uiState.update { it.copy(currentDestination = destination) }
    }

    fun updateBlockedUsersCount(count: Int) {
        _uiState.update { it.copy(blockedUsersCount = count.coerceAtLeast(0)) }
    }

    fun refreshBlockedUsersCount(context: Context) {
        val appContext = context.applicationContext
        viewModelScope.launch {
            runCatching {
                val list = messageRepository.getBlockedUsers(appContext, syncFromServer = false)
                _uiState.update { it.copy(blockedUsersCount = list.size) }
            }
        }
    }

    fun setWatchdogDialogVisible(show: Boolean) {
        _uiState.update { it.copy(showWatchdogDialog = show) }
    }

    private data class AuditSnapshot(
        val buildReport: app.platform.client.core.network.security.FailClosedBuildReport,
        val transportLevel: String,
        val activeSummary: String,
        val warnings: List<String>,
        val externalDisplay: Boolean
    )

    private fun evaluateTransportAndEnvironmentAudit(
        context: Context,
        transportCfg: app.platform.client.core.network.transport.CensorshipTransportConfig
    ): AuditSnapshot {
        val buildReport = BuildFailClosedGuard.evaluate(
            context = context,
            identityBaseUrl = NetworkModule.baseUrl,
            messagingBaseUrl = NetworkModule.messagingBaseUrl,
            fileBaseUrl = NetworkModule.fileBaseUrl
        )
        val baseTransportLevel = try {
            SovereignCertificatePinner.getTransportPrivacyLevel()
        } catch (_: Throwable) {
            "TLS 1.3 Standard"
        }
        val activeSummary = CensorshipResilientTransportManager.activeRouteSummary.value
        val transportLevel = "$baseTransportLevel • ${transportCfg.mode.label}"

        val warnings = mutableListOf<String>()
        try {
            val report = DeviceEnvironmentGuard.evaluateEnvironment(context)
            if (report.isDeveloperOptionsEnabled) warnings.add("Developer options enabled")
            if (report.isAdbEnabled) warnings.add("USB debugging (ADB) enabled")
            if (report.isDebuggerAttached) warnings.add("Debugger or tracer detected")
            if (report.isUsbTetheringActive) warnings.add("USB tethering bridge active")
        } catch (_: Throwable) {}
        if (buildReport.violations.isNotEmpty()) {
            warnings.addAll(buildReport.violations)
        }

        val externalDisplay = try {
            DisplayPrivacyShield.isExternalOrVirtualDisplayActive(context)
        } catch (_: Throwable) {
            false
        }
        if (externalDisplay) {
            warnings.add("External or virtual display detected")
        }
        return AuditSnapshot(
            buildReport = buildReport,
            transportLevel = transportLevel,
            activeSummary = activeSummary,
            warnings = warnings,
            externalDisplay = externalDisplay
        )
    }

    fun setEnvironmentDialogVisible(show: Boolean, context: Context? = null) {
        if (show && context != null) {
            val transportCfg = CensorshipResilientTransportManager.getConfig(context)
            val audit = evaluateTransportAndEnvironmentAudit(context, transportCfg)
            _uiState.update {
                it.copy(
                    showEnvironmentDialog = true,
                    transportConfig = transportCfg,
                    buildIntegrityReport = audit.buildReport,
                    identityBaseUrl = NetworkModule.baseUrl,
                    messagingBaseUrl = NetworkModule.messagingBaseUrl,
                    fileBaseUrl = NetworkModule.fileBaseUrl,
                    activeTransportRoute = audit.activeSummary,
                    transportPrivacyLevel = audit.transportLevel,
                    environmentWarnings = audit.warnings,
                    isEnvironmentClean = audit.warnings.isEmpty(),
                    externalDisplayActive = audit.externalDisplay
                )
            }
        } else {
            _uiState.update { it.copy(showEnvironmentDialog = show) }
        }
    }

    fun setDevServerDialogVisible(show: Boolean, context: Context? = null) {
        if (show && !NetworkEnvironmentConfig.isDebugBuild) return
        if (show && context != null) {
            _uiState.update {
                it.copy(
                    showEnvironmentDialog = false,
                    showDevServerDialog = true,
                    identityBaseUrl = NetworkModule.baseUrl,
                    messagingBaseUrl = NetworkModule.messagingBaseUrl,
                    fileBaseUrl = NetworkModule.fileBaseUrl
                )
            }
        } else {
            _uiState.update { it.copy(showDevServerDialog = show) }
        }
    }

    fun saveDevServerUrls(
        context: Context,
        identityUrl: String,
        messagingUrl: String,
        fileUrl: String
    ) {
        if (!NetworkEnvironmentConfig.isDebugBuild) return
        NetworkModule.setServerUrls(context, identityUrl, messagingUrl, fileUrl)
        refreshAfterEndpointChange(context, "Servers set (:8081 / :8082 / :8083)")
    }

    fun resetDevServerUrls(context: Context) {
        if (!NetworkEnvironmentConfig.isDebugBuild) return
        NetworkModule.resetServerUrlsToDefault(context)
        refreshAfterEndpointChange(context, "Server URLs reset to ${NetworkModule.baseUrl}")
    }

    private fun refreshAfterEndpointChange(context: Context, feedback: String) {
        val transportCfg = CensorshipResilientTransportManager.getConfig(context)
        val audit = evaluateTransportAndEnvironmentAudit(context, transportCfg)
        _uiState.update {
            it.copy(
                showDevServerDialog = false,
                transportConfig = transportCfg,
                buildIntegrityReport = audit.buildReport,
                identityBaseUrl = NetworkModule.baseUrl,
                messagingBaseUrl = NetworkModule.messagingBaseUrl,
                fileBaseUrl = NetworkModule.fileBaseUrl,
                activeTransportRoute = audit.activeSummary,
                transportPrivacyLevel = audit.transportLevel,
                environmentWarnings = audit.warnings,
                isEnvironmentClean = audit.warnings.isEmpty(),
                externalDisplayActive = audit.externalDisplay,
                feedbackMessage = feedback
            )
        }
    }

    fun setPanicLockDialogVisible(show: Boolean) {
        _uiState.update { it.copy(showPanicLockDialog = show) }
    }

    fun setDeactivateDialogVisible(show: Boolean) {
        _uiState.update { it.copy(showDeactivateDialog = show) }
    }

    fun setLogoutConfirmDialogVisible(show: Boolean) {
        _uiState.update { it.copy(showLogoutConfirmDialog = show) }
    }

    fun setScreenCaptureSheetVisible(show: Boolean) {
        _uiState.update { it.copy(showScreenCaptureSheet = show) }
    }

    fun setFaultDiagnosticsSheetVisible(show: Boolean) {
        _uiState.update { it.copy(showFaultDiagnosticsSheet = show) }
    }

    fun setBackupVaultDialogVisible(context: Context, show: Boolean) {
        if (show) {
            _uiState.update {
                it.copy(
                    showBackupVaultDialog = true,
                    backupVaultError = null,
                    showShredConfirmation = false
                )
            }
            if (!_uiState.value.isDemoMode) {
                refreshBackupVaultStatus(context)
            }
        } else {
            _uiState.update {
                it.copy(
                    showBackupVaultDialog = false,
                    vaultMnemonicInput = "",
                    vaultPinInput = "",
                    confirmVaultPinInput = "",
                    shredReasonInput = "",
                    showShredConfirmation = false,
                    backupVaultError = null,
                    isVaultPinVisible = false
                )
            }
        }
    }

    fun onVaultMnemonicChanged(input: String) {
        _uiState.update { it.copy(vaultMnemonicInput = input, backupVaultError = null) }
    }

    fun onVaultPinChanged(input: String) {
        val clean = input.filter { it.isDigit() }.take(6)
        _uiState.update { it.copy(vaultPinInput = clean, backupVaultError = null) }
    }

    fun onConfirmVaultPinChanged(input: String) {
        val clean = input.filter { it.isDigit() }.take(6)
        _uiState.update { it.copy(confirmVaultPinInput = clean, backupVaultError = null) }
    }

    fun toggleVaultPinVisible() {
        _uiState.update { it.copy(isVaultPinVisible = !it.isVaultPinVisible) }
    }

    fun onShredReasonChanged(reason: String) {
        _uiState.update { it.copy(shredReasonInput = reason, backupVaultError = null) }
    }

    fun setShredConfirmationVisible(show: Boolean) {
        _uiState.update { it.copy(showShredConfirmation = show, backupVaultError = null) }
    }

    fun refreshBackupVaultStatus(context: Context) {
        if (_uiState.value.isDemoMode) return
        _uiState.update { it.copy(isLoadingBackupVault = true) }
        viewModelScope.launch {
            val result = accountRepository.getBackupVaultStatus(context)
            _uiState.update { state ->
                when (result) {
                    is NetworkResult.Success -> state.copy(
                        backupVaultStatus = result.data,
                        isLoadingBackupVault = false
                    )
                    is NetworkResult.Failure -> state.copy(
                        isLoadingBackupVault = false
                    )
                }
            }
        }
    }

    fun registerBackupVault(context: Context) {
        val state = _uiState.value
        if (state.isSavingBackupVault || state.isShreddingBackupVault) return

        val words = state.vaultMnemonicInput
            .trim()
            .split(Regex("[\\s,]+"))
            .map { it.trim().lowercase() }
            .filter { it.isNotBlank() }

        if (words.size != 24) {
            _uiState.update {
                it.copy(backupVaultError = "Please enter all 24 recovery words (${words.size}/24 entered).")
            }
            return
        }
        val pin = state.vaultPinInput.trim()
        val confirmPin = state.confirmVaultPinInput.trim()
        if (!pin.matches(Regex("^[0-9]{6}$"))) {
            _uiState.update {
                it.copy(backupVaultError = "Backup Vault PIN must be exactly 6 numeric digits.")
            }
            return
        }
        if (pin != confirmPin) {
            _uiState.update {
                it.copy(backupVaultError = "Both 6-digit PIN entries must match.")
            }
            return
        }

        if (state.isDemoMode) {
            _uiState.update {
                it.copy(
                    backupVaultStatus = BackupVaultStatusResponse(
                        configured = true,
                        failedAttempts = 0,
                        remainingAttempts = 10,
                        maxAttempts = 10,
                        shredded = false
                    ),
                    showBackupVaultDialog = false,
                    vaultMnemonicInput = "",
                    vaultPinInput = "",
                    confirmVaultPinInput = "",
                    backupVaultError = null,
                    feedbackMessage = "6-digit Backup Key Vault armed (demo mode)."
                )
            }
            return
        }

        _uiState.update { it.copy(isSavingBackupVault = true, backupVaultError = null) }
        viewModelScope.launch {
            val result = accountRepository.registerBackupVault(context, words, pin)
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isSavingBackupVault = false,
                            backupVaultStatus = result.data,
                            vaultMnemonicInput = "",
                            vaultPinInput = "",
                            confirmVaultPinInput = "",
                            isVaultPinVisible = false,
                            showShredConfirmation = false,
                            backupVaultError = null,
                            feedbackMessage = "6-digit Backup Key Vault armed."
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isSavingBackupVault = false,
                            backupVaultError = result.message
                        )
                    }
                }
            }
        }
    }

    fun shredBackupVault(context: Context) {
        val state = _uiState.value
        if (state.isShreddingBackupVault || state.isSavingBackupVault) return

        val reason = state.shredReasonInput.trim()
            .ifBlank { "User requested manual vault shredding" }

        if (state.isDemoMode) {
            _uiState.update {
                it.copy(
                    backupVaultStatus = BackupVaultStatusResponse(
                        configured = true,
                        failedAttempts = 0,
                        remainingAttempts = 0,
                        maxAttempts = 10,
                        shredded = true,
                        shredReason = reason
                    ),
                    showShredConfirmation = false,
                    shredReasonInput = "",
                    backupVaultError = null,
                    feedbackMessage = "Backup vault permanently shredded (demo mode)."
                )
            }
            return
        }

        _uiState.update { it.copy(isShreddingBackupVault = true, backupVaultError = null) }
        viewModelScope.launch {
            val result = accountRepository.shredBackupVault(context, reason)
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.update { current ->
                        current.copy(
                            isShreddingBackupVault = false,
                            showShredConfirmation = false,
                            shredReasonInput = "",
                            backupVaultStatus = BackupVaultStatusResponse(
                                configured = current.backupVaultStatus?.configured ?: true,
                                failedAttempts = current.backupVaultStatus?.failedAttempts ?: 0,
                                remainingAttempts = 0,
                                maxAttempts = current.backupVaultStatus?.maxAttempts ?: 10,
                                shredded = true,
                                shredReason = reason
                            ),
                            backupVaultError = null,
                            feedbackMessage = result.data.message ?: "Backup vault permanently shredded."
                        )
                    }
                    refreshBackupVaultStatus(context)
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isShreddingBackupVault = false,
                            backupVaultError = result.message
                        )
                    }
                }
            }
        }
    }

    fun clearFeedback() {
        _uiState.update { it.copy(feedbackMessage = null) }
    }

    fun updateWatchdogHours(context: Context, hours: Int) {
        if (_uiState.value.isSavingWatchdog) return

        if (_uiState.value.isDemoMode) {
            SessionManager.getInstance(context).saveWatchdogHours(hours)
            _uiState.update {
                it.copy(
                    deadManInactivityHours = hours,
                    showWatchdogDialog = false,
                    feedbackMessage = "Watchdog timeout set to ${hours}h"
                )
            }
            return
        }

        _uiState.update { it.copy(isSavingWatchdog = true) }
        viewModelScope.launch {
            val result = accountRepository.updateWatchdogPolicy(context, hours)
            _uiState.update { it.copy(isSavingWatchdog = false) }
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            deadManInactivityHours = hours,
                            showWatchdogDialog = false,
                            feedbackMessage = "Inactivity watchdog updated to ${hours}h"
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(feedbackMessage = result.message ?: "Failed to update watchdog policy.")
                    }
                }
            }
        }
    }

    fun logout(context: Context, onComplete: () -> Unit) {
        _uiState.value = SettingsUiState()
        loadedForAccountId = null
        viewModelScope.launch {
            accountRepository.logout(context)
            onComplete()
        }
    }

    fun deactivateAccount(context: Context, onDeactivated: () -> Unit) {
        if (_uiState.value.isDeactivating) return

        if (_uiState.value.isDemoMode) {
            viewModelScope.launch {
                accountRepository.logout(context)
                _uiState.value = SettingsUiState()
                loadedForAccountId = null
                onDeactivated()
            }
            return
        }

        _uiState.update { it.copy(isDeactivating = true) }
        viewModelScope.launch {
            val result = accountRepository.deactivateAccount(context)
            _uiState.update { it.copy(isDeactivating = false) }
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.value = SettingsUiState()
                    loadedForAccountId = null
                    onDeactivated()
                }
                    is NetworkResult.Failure -> {
                        _uiState.update {
                            it.copy(
                                showDeactivateDialog = false,
                                feedbackMessage = result.message ?: "Failed to deactivate account."
                            )
                        }
                    }
                }
            }
        }

    // =========================================================================
    // Encrypted Chat Backup (6-Digit PIN + Hardware Enclave Split-Shares)
    // =========================================================================

    fun setChatBackupDialogVisible(context: Context, show: Boolean) {
        if (show) {
            _uiState.update {
                it.copy(
                    showChatBackupDialog = true,
                    chatBackupError = null,
                    isCustodySplitArmedLocally = chatBackupRepository.isZeroFrictionCustodyArmed(context)
                )
            }
            if (!_uiState.value.isDemoMode) {
                refreshChatBackupStatus(context)
            }
        } else {
            _uiState.update {
                it.copy(
                    showChatBackupDialog = false,
                    chatBackupPinInput = "",
                    confirmChatBackupPinInput = "",
                    chatRestorePinInput = "",
                    chatBackupError = null,
                    isChatPinVisible = false
                )
            }
        }
    }

    fun onChatBackupPinChanged(v: String) {
        _uiState.update { it.copy(chatBackupPinInput = v.filter(Char::isDigit).take(6), chatBackupError = null) }
    }

    fun onConfirmChatBackupPinChanged(v: String) {
        _uiState.update { it.copy(confirmChatBackupPinInput = v.filter(Char::isDigit).take(6), chatBackupError = null) }
    }

    fun onChatRestorePinChanged(v: String) {
        _uiState.update { it.copy(chatRestorePinInput = v.filter(Char::isDigit).take(6), chatBackupError = null) }
    }

    fun toggleChatPinVisible() {
        _uiState.update { it.copy(isChatPinVisible = !it.isChatPinVisible) }
    }

    fun refreshChatBackupStatus(context: Context) {
        if (_uiState.value.isDemoMode) return
        viewModelScope.launch {
            val res = chatBackupRepository.getChatBackupStatus(context)
            if (res is NetworkResult.Success) {
                _uiState.update {
                    it.copy(
                        chatBackupStatus = res.data,
                        isCustodySplitArmedLocally = chatBackupRepository.isZeroFrictionCustodyArmed(context),
                        isDuressPinConfigured = res.data.duressConfigured || DuressSecurityManager.hasDuressPinConfiguredLocally(context)
                    )
                }
            }
        }
    }

    fun uploadEncryptedChats(context: Context, useZeroFrictionSplitShare: Boolean) {
        val state = _uiState.value
        if (state.isUploadingChatBackup || state.isDownloadingChatBackup) return

        val pinToUse: String? = if (useZeroFrictionSplitShare && state.isCustodySplitArmedLocally) {
            null
        } else {
            val p = state.chatBackupPinInput.trim()
            val c = state.confirmChatBackupPinInput.trim()
            if (!p.matches(Regex("^[0-9]{6}$"))) {
                _uiState.update { it.copy(chatBackupError = "Enter a valid 6-digit Backup PIN.") }
                return
            }
            if (p != c) {
                _uiState.update { it.copy(chatBackupError = "Both 6-digit PIN fields must match.") }
                return
            }
            p
        }

        if (state.isDemoMode) {
            _uiState.update {
                it.copy(
                    isCustodySplitArmedLocally = true,
                    chatBackupStatus = ChatBackupStatusResponse(configured = true, conversationCount = 2, messageCount = 12, sizeBytes = 2048),
                    chatBackupPinInput = "",
                    confirmChatBackupPinInput = "",
                    feedbackMessage = "Encrypted chats backed up via Split-Share Custody (demo)."
                )
            }
            return
        }

        _uiState.update { it.copy(isUploadingChatBackup = true, chatBackupError = null) }
        viewModelScope.launch {
            when (val res = chatBackupRepository.armCustodyAndUploadEncryptedChats(context, pinToUse)) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isUploadingChatBackup = false,
                            chatBackupStatus = res.data,
                            isCustodySplitArmedLocally = chatBackupRepository.isZeroFrictionCustodyArmed(context),
                            chatBackupPinInput = "",
                            confirmChatBackupPinInput = "",
                            chatBackupError = null,
                            feedbackMessage = "Encrypted backup uploaded (${res.data.conversationCount} chats, ${res.data.messageCount} msgs)."
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isUploadingChatBackup = false,
                            chatBackupError = res.message
                        )
                    }
                }
            }
        }
    }

    fun downloadAndDecryptChats(context: Context) {
        val state = _uiState.value
        if (state.isDownloadingChatBackup || state.isUploadingChatBackup) return

        val pin = state.chatRestorePinInput.trim()
        if (!pin.matches(Regex("^[0-9]{6}$"))) {
            _uiState.update { it.copy(chatBackupError = "Enter all 6 digits of your Backup PIN to download & decrypt chats.") }
            return
        }

        if (state.isDemoMode) {
            _uiState.update {
                it.copy(
                    chatRestorePinInput = "",
                    showChatBackupDialog = false,
                    feedbackMessage = "Decrypted demo chats restored."
                )
            }
            return
        }

        _uiState.update { it.copy(isDownloadingChatBackup = true, chatBackupError = null) }
        viewModelScope.launch {
            val result = chatBackupRepository.downloadAndDecryptChatsWithPin(context, pin)
            result.onSuccess { outcome ->
                _uiState.update {
                    it.copy(
                        isDownloadingChatBackup = false,
                        chatRestorePinInput = "",
                        showChatBackupDialog = false,
                        isCustodySplitArmedLocally = chatBackupRepository.isZeroFrictionCustodyArmed(context),
                        feedbackMessage = outcome.message
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isDownloadingChatBackup = false,
                        chatBackupError = err.message ?: "Failed to decrypt chats with that 6-digit PIN."
                    )
                }
            }
        }
    }

    fun shredCloudChatBackup(context: Context) {
        if (_uiState.value.isShreddingChatBackup) return
        _uiState.update { it.copy(isShreddingChatBackup = true, chatBackupError = null) }
        viewModelScope.launch {
            when (val res = chatBackupRepository.shredCloudChatBackup(context)) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isShreddingChatBackup = false,
                            isCustodySplitArmedLocally = false,
                            chatBackupStatus = it.chatBackupStatus?.copy(configured = false, shredded = true),
                            feedbackMessage = res.data.message ?: "Cloud chat backup shredded."
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isShreddingChatBackup = false,
                            chatBackupError = res.message
                        )
                    }
                }
            }
        }
    }

    // =========================================================================
    // App Lock & Duress PIN Controls
    // =========================================================================

    fun setDuressDialogVisible(show: Boolean) {
        if (show) {
            _uiState.update { it.copy(showDuressDialog = true, duressError = null) }
        } else {
            _uiState.update {
                it.copy(
                    showDuressDialog = false,
                    appLockPinInput = "",
                    duressPinInput = "",
                    confirmDuressPinInput = "",
                    duressError = null
                )
            }
        }
    }

    fun onAppLockPinChanged(v: String) {
        _uiState.update { it.copy(appLockPinInput = v.filter(Char::isDigit).take(8), duressError = null) }
    }

    fun onDuressPinChanged(v: String) {
        _uiState.update { it.copy(duressPinInput = v.filter(Char::isDigit).take(8), duressError = null) }
    }

    fun onConfirmDuressPinChanged(v: String) {
        _uiState.update { it.copy(confirmDuressPinInput = v.filter(Char::isDigit).take(8), duressError = null) }
    }

    fun saveAppLockAndDuressSettings(context: Context) {
        val state = _uiState.value
        val appLock = state.appLockPinInput.trim().takeIf { it.isNotEmpty() }
        val duress = state.duressPinInput.trim().takeIf { it.isNotEmpty() }
        val confirmDuress = state.confirmDuressPinInput.trim()

        if (appLock == null && duress == null) {
            _uiState.update { it.copy(duressError = "Enter a 6–8 digit App Unlock PIN and/or Duress PIN.") }
            return
        }
        if (duress != null && duress != confirmDuress) {
            _uiState.update { it.copy(duressError = "Duress PIN confirmation does not match.") }
            return
        }

        _uiState.update { it.copy(isSavingDuressSettings = true, duressError = null) }
        viewModelScope.launch {
            val res = chatBackupRepository.configureAppLockAndDuressPin(context, appLock, duress)
            when (res) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isSavingDuressSettings = false,
                            showDuressDialog = false,
                            appLockPinInput = "",
                            duressPinInput = "",
                            confirmDuressPinInput = "",
                            isAppLockEnabled = DuressSecurityManager.isAppLockEnabled(context),
                            isDuressPinConfigured = DuressSecurityManager.hasDuressPinConfiguredLocally(context),
                            feedbackMessage = "Custody App Lock & Duress PIN protection saved."
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isSavingDuressSettings = false,
                            duressError = res.message
                        )
                    }
                }
            }
        }
    }

    fun clearAppLockAndDuress(context: Context) {
        _uiState.update { it.copy(isSavingDuressSettings = true, duressError = null) }
        viewModelScope.launch {
            val res = chatBackupRepository.clearDuressAndAppLock(context, clearAppLock = true, clearDuress = true)
            _uiState.update {
                it.copy(
                    isSavingDuressSettings = false,
                    isAppLockEnabled = false,
                    isDuressPinConfigured = false,
                    showDuressDialog = false,
                    feedbackMessage = if (res is NetworkResult.Success) "App Lock & Duress PIN cleared." else (res as NetworkResult.Failure).message
                )
            }
        }
    }

    // =========================================================================
    // Sovereign Notifications & Real-Time Wakeup Control Center
    // =========================================================================

    private fun startObservingTransportState() {
        if (isObservingTransport) return
        isObservingTransport = true
        viewModelScope.launch {
            CensorshipResilientTransportManager.activeRouteSummary.collect { summary ->
                val cfg = CensorshipResilientTransportManager.getConfig()
                val baseLevel = try {
                    SovereignCertificatePinner.getTransportPrivacyLevel()
                } catch (_: Throwable) {
                    "TLS 1.3 Standard"
                }
                _uiState.update {
                    it.copy(
                        transportConfig = cfg,
                        activeTransportRoute = summary,
                        transportPrivacyLevel = "$baseLevel • ${cfg.mode.label}"
                    )
                }
            }
        }
    }

    private fun startObservingNotificationState(context: Context) {
        val appContext = context.applicationContext
        val snapshotPrefs = NotificationPreferencesManager.getPreferences(appContext)
        _uiState.update { state ->
            state.copy(
                notifications = NotificationSettingsUiState.fromCore(
                    prefs = snapshotPrefs,
                    osPermissionGranted = SovereignNotificationChannels.hasPostNotificationsPermission(appContext),
                    fullScreenCallIntentGranted = SovereignNotificationChannels.canUseFullScreenIntent(appContext),
                    sseStatus = SseNotificationStreamClient.status.value,
                    sseLastError = SseNotificationStreamClient.lastError.value,
                    recentFeed = SseNotificationStreamClient.recentFeed.value,
                    currentDialogState = state.notifications
                )
            )
        }
        if (isObservingNotifications) return
        isObservingNotifications = true

        viewModelScope.launch {
            combine(
                NotificationPreferencesManager.observePreferences(appContext),
                SseNotificationStreamClient.status,
                SseNotificationStreamClient.lastError,
                SseNotificationStreamClient.recentFeed
            ) { prefs, sseStatus, sseError, feed ->
                NotificationSettingsUiState.fromCore(
                    prefs = prefs,
                    osPermissionGranted = SovereignNotificationChannels.hasPostNotificationsPermission(appContext),
                    fullScreenCallIntentGranted = SovereignNotificationChannels.canUseFullScreenIntent(appContext),
                    sseStatus = sseStatus,
                    sseLastError = sseError,
                    recentFeed = feed,
                    currentDialogState = _uiState.value.notifications
                )
            }.collect { updatedNotifications ->
                _uiState.update { it.copy(notifications = updatedNotifications) }
            }
        }
    }

    fun setNotificationDialogVisible(context: Context, show: Boolean) {
        if (show) {
            refreshNotificationState(context)
        }
        _uiState.update { state ->
            state.copy(
                notifications = state.notifications.copy(
                    showDialog = show,
                    dialogStatusNotice = null
                )
            )
        }
    }

    fun refreshNotificationState(context: Context) {
        val appContext = context.applicationContext
        val prefs = NotificationPreferencesManager.getPreferences(appContext)
        _uiState.update { state ->
            state.copy(
                notifications = NotificationSettingsUiState.fromCore(
                    prefs = prefs,
                    osPermissionGranted = SovereignNotificationChannels.hasPostNotificationsPermission(appContext),
                    fullScreenCallIntentGranted = SovereignNotificationChannels.canUseFullScreenIntent(appContext),
                    sseStatus = SseNotificationStreamClient.status.value,
                    sseLastError = SseNotificationStreamClient.lastError.value,
                    recentFeed = SseNotificationStreamClient.recentFeed.value,
                    currentDialogState = state.notifications
                )
            )
        }
        refreshCallPrivacyState(appContext)
    }

    fun toggleNotificationsEnabled(context: Context, enabled: Boolean) {
        PushNotificationCoordinator.setNotificationsEnabled(context, enabled)
        _uiState.update { state ->
            state.copy(
                notifications = state.notifications.copy(
                    dialogStatusNotice = if (enabled) {
                        "Notifications enabled — registering device push channel."
                    } else {
                        "Notifications disabled — device push channel paused."
                    }
                )
            )
        }
    }

    fun selectMutePresetHours(hours: Int) {
        _uiState.update { state ->
            state.copy(
                notifications = state.notifications.copy(
                    selectedMuteHours = hours,
                    customMuteHoursInput = "",
                    dialogStatusNotice = null
                )
            )
        }
    }

    fun onCustomMuteHoursChanged(input: String) {
        val digitsOnly = input.filter { it.isDigit() }.take(3)
        _uiState.update { state ->
            state.copy(
                notifications = state.notifications.copy(
                    customMuteHoursInput = digitsOnly,
                    dialogStatusNotice = null
                )
            )
        }
    }

    fun applyMuteSchedule(context: Context) {
        val notif = _uiState.value.notifications
        val customHours = notif.customMuteHoursInput.trim().toIntOrNull()
        val targetHours = customHours ?: notif.selectedMuteHours
        if (customHours != null && (customHours < 1 || customHours > 720)) {
            _uiState.update { state ->
                state.copy(
                    notifications = state.notifications.copy(
                        dialogStatusNotice = "Enter between 1 and 720 hours, or choose Forever."
                    )
                )
            }
            return
        }
        PushNotificationCoordinator.muteForHours(context, targetHours)
        _uiState.update { state ->
            state.copy(
                notifications = state.notifications.copy(
                    customMuteHoursInput = "",
                    dialogStatusNotice = if (targetHours <= 0) {
                        "Notifications muted until manually unmuted."
                    } else {
                        "Notifications muted for ${targetHours}h."
                    }
                )
            )
        }
    }

    fun unmuteNotifications(context: Context) {
        PushNotificationCoordinator.unmute(context)
        _uiState.update { state ->
            state.copy(
                notifications = state.notifications.copy(
                    dialogStatusNotice = "Notifications unmuted."
                ),
                feedbackMessage = "Notifications unmuted"
            )
        }
    }

    fun toggleBlindWakeupPreview(context: Context, enabled: Boolean) {
        PushNotificationCoordinator.updatePreferences(context) {
            it.copy(blindWakeupPreviewOnly = enabled)
        }
    }

    fun toggleChatNotifications(context: Context, enabled: Boolean) {
        PushNotificationCoordinator.updatePreferences(context) {
            it.copy(chatNotificationsEnabled = enabled)
        }
    }

    fun toggleHideMessageContent(context: Context, enabled: Boolean) {
        PushNotificationCoordinator.updatePreferences(context) {
            if (enabled) {
                it.copy(
                    hideMessageContent = true,
                    blindWakeupPreviewOnly = false
                )
            } else {
                it.copy(hideMessageContent = false)
            }
        }
    }

    fun toggleSoundAndVibration(context: Context, enabled: Boolean) {
        PushNotificationCoordinator.updatePreferences(context) {
            it.copy(soundAndVibrationEnabled = enabled)
        }
    }

    fun toggleMessageWakeups(context: Context, enabled: Boolean) {
        PushNotificationCoordinator.updatePreferences(context) {
            it.copy(messageWakeupsEnabled = enabled)
        }
    }

    fun toggleSecurityAlerts(context: Context, enabled: Boolean) {
        PushNotificationCoordinator.updatePreferences(context) {
            it.copy(securityAlertsEnabled = enabled)
        }
    }

    fun toggleRealtimeSseStream(context: Context, enabled: Boolean) {
        PushNotificationCoordinator.updatePreferences(context) {
            it.copy(realtimeSseEnabled = enabled)
        }
        _uiState.update { state ->
            state.copy(
                notifications = state.notifications.copy(
                    dialogStatusNotice = if (enabled) {
                        "Connecting real-time SSE wakeup stream..."
                    } else {
                        "Real-time SSE stream paused."
                    }
                )
            )
        }
    }

    fun sendTestNotification(context: Context) {
        val statusMsg = PushNotificationCoordinator.triggerTestNotification(context)
        refreshNotificationState(context)
        _uiState.update { state ->
            state.copy(
                notifications = state.notifications.copy(dialogStatusNotice = statusMsg)
            )
        }
    }

    fun reconnectNotificationStream(context: Context) {
        PushNotificationCoordinator.reconnectRealtimeStream(context)
        _uiState.update { state ->
            state.copy(
                notifications = state.notifications.copy(
                    dialogStatusNotice = "Syncing push token & reconnecting SSE stream..."
                )
            )
        }
    }

    // =========================================================================
    // Hardware & Carrier SIM Binding / Anti-SIM-Swap Shield
    // =========================================================================

    fun setSimBindingDialogVisible(context: Context, show: Boolean) {
        _uiState.update {
            it.copy(
                showSimBindingDialog = show,
                simBindingError = if (show) null else null,
                simRebindPinInput = if (show) it.simRebindPinInput else ""
            )
        }
        if (show) {
            refreshSimBindingStatus(context)
        }
    }

    fun refreshSimBindingStatus(context: Context) {
        val appCtx = context.applicationContext
        val liveSnap = SimBindingManager.getSnapshot(appCtx, forceRefresh = true)
        val hasPerm = SimBindingManager.hasPhoneStatePermission(appCtx)
        val isDemo = _uiState.value.isDemoMode
        _uiState.update {
            it.copy(
                liveSimSnapshot = liveSnap,
                hasPhoneStatePermission = hasPerm,
                isLoadingSimBinding = !isDemo,
                simBindingError = null
            )
        }
        if (isDemo) {
            _uiState.update {
                it.copy(
                    simBindingStatus = app.platform.client.core.network.api.SimBindingStatusResponse(
                        status = if (liveSnap.simPresent) "BOUND" else "UNBOUND",
                        isBound = liveSnap.simPresent,
                        strictSwapLock = true,
                        boundDeviceId = SessionManager.getInstance(appCtx).getDeviceId(),
                        boundHashPrefix = liveSnap.fingerprintPrefix(),
                        carrierMccMnc = liveSnap.carrierMccMnc,
                        carrierName = liveSnap.carrierName,
                        countryIso = liveSnap.countryIso,
                        slotCount = liveSnap.slotCount,
                        isEsim = liveSnap.isEsim
                    ),
                    isLoadingSimBinding = false
                )
            }
            return
        }

        viewModelScope.launch {
            when (val res = accountRepository.getSimBindingStatus(appCtx)) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            simBindingStatus = res.data,
                            liveSimSnapshot = SimBindingManager.getSnapshot(appCtx, forceRefresh = false),
                            hasPhoneStatePermission = SimBindingManager.hasPhoneStatePermission(appCtx),
                            isLoadingSimBinding = false
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isLoadingSimBinding = false,
                            simBindingError = res.message
                        )
                    }
                }
            }
        }
    }

    fun verifyOrBindCurrentSim(context: Context) {
        val appCtx = context.applicationContext
        if (_uiState.value.isDemoMode) {
            refreshSimBindingStatus(appCtx)
            _uiState.update { it.copy(feedbackMessage = "SIM Shield verified (demo mode)") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isUpdatingSimBinding = true, simBindingError = null) }
            when (val res = accountRepository.verifySimBindingWithServer(appCtx)) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            simBindingStatus = res.data,
                            liveSimSnapshot = SimBindingManager.getSnapshot(appCtx, forceRefresh = false),
                            hasPhoneStatePermission = SimBindingManager.hasPhoneStatePermission(appCtx),
                            isUpdatingSimBinding = false,
                            feedbackMessage = if (res.data.isBound) "SIM binding verified" else "No active SIM detected to bind"
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isUpdatingSimBinding = false,
                            simBindingError = res.message
                        )
                    }
                    refreshSimBindingStatus(appCtx)
                }
            }
        }
    }

    fun onSimRebindPinChanged(input: String) {
        val digits = input.filter { it.isDigit() }.take(12)
        _uiState.update { it.copy(simRebindPinInput = digits, simBindingError = null) }
    }

    fun toggleSimRebindPinVisibility() {
        _uiState.update { it.copy(isSimRebindPinVisible = !it.isSimRebindPinVisible) }
    }

    fun rebindSimWithPin(context: Context) {
        val appCtx = context.applicationContext
        val pin = _uiState.value.simRebindPinInput.trim()
        if (pin.length < 6) {
            _uiState.update { it.copy(simBindingError = "Enter your 8-digit Sovereign PIN.") }
            return
        }
        if (_uiState.value.isDemoMode) {
            _uiState.update {
                it.copy(
                    simRebindPinInput = "",
                    feedbackMessage = "New SIM authorized (demo mode)"
                )
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isUpdatingSimBinding = true, simBindingError = null) }
            when (val res = accountRepository.rebindSimWithPin(appCtx, pin)) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            simBindingStatus = res.data,
                            liveSimSnapshot = SimBindingManager.getSnapshot(appCtx, forceRefresh = false),
                            isUpdatingSimBinding = false,
                            simRebindPinInput = "",
                            feedbackMessage = "New SIM authorized & bound"
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isUpdatingSimBinding = false,
                            simBindingError = res.message
                        )
                    }
                }
            }
        }
    }

    fun toggleSimSwapStrictLock(context: Context, strictLock: Boolean) {
        val appCtx = context.applicationContext
        if (_uiState.value.isDemoMode) {
            _uiState.update { state ->
                state.copy(
                    simBindingStatus = state.simBindingStatus?.copy(strictSwapLock = strictLock)
                )
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isUpdatingSimBinding = true, simBindingError = null) }
            when (val res = accountRepository.updateSimSwapStrictLock(appCtx, strictLock)) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            simBindingStatus = res.data,
                            isUpdatingSimBinding = false,
                            feedbackMessage = if (strictLock) "Strict SIM-swap lock enabled" else "Strict SIM-swap lock disabled"
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isUpdatingSimBinding = false,
                            simBindingError = res.message
                        )
                    }
                }
            }
        }
    }

    // =========================================================================
    // Call Privacy & Option A Blind Call Tokens (wk_...)
    // =========================================================================

    private fun startObservingCallPrivacyState(context: Context) {
        val appCtx = context.applicationContext
        refreshCallPrivacyState(appCtx)
        if (isObservingCallPrivacy) return
        isObservingCallPrivacy = true

        viewModelScope.launch {
            CallPrivacyPreferencesManager.observePreferences(appCtx).collect { callPrivacy ->
                _uiState.update { it.copy(callPrivacy = callPrivacy) }
            }
        }
        viewModelScope.launch {
            CallHistoryRepository.getInstance(appCtx).localHistoryEnabled.collect { enabled ->
                _uiState.update { it.copy(saveLocalCallHistory = enabled) }
            }
        }
    }

    fun refreshCallPrivacyState(context: Context) {
        val appCtx = context.applicationContext
        val snapshot = CallPrivacyPreferencesManager.getPreferences(appCtx)
        _uiState.update { it.copy(callPrivacy = snapshot) }
        viewModelScope.launch(Dispatchers.IO) {
            val historyEnabled = CallHistoryRepository.getInstance(appCtx).syncPreferenceState()
            val syncedCount = BlindCallTokenManager.getSyncedPeersCount(appCtx)
            _uiState.update {
                it.copy(
                    syncedCallTokenPeersCount = syncedCount,
                    saveLocalCallHistory = historyEnabled
                )
            }
        }
    }

    fun togglePreferBlindCallTokens(context: Context, enabled: Boolean) {
        val appCtx = context.applicationContext
        val updated = CallPrivacyPreferencesManager.setPreferBlindCallTokens(appCtx, enabled)
        _uiState.update { it.copy(callPrivacy = updated) }
        if (enabled) {
            viewModelScope.launch(Dispatchers.IO) {
                BlindCallTokenManager.broadcastOwnCallWakeupTokenIfNeeded(appCtx, force = false)
                val syncedCount = BlindCallTokenManager.getSyncedPeersCount(appCtx)
                _uiState.update { it.copy(syncedCallTokenPeersCount = syncedCount) }
            }
        }
    }

    fun toggleRequireBlindCallTokensStrictly(context: Context, strict: Boolean) {
        val updated = CallPrivacyPreferencesManager.setRequireBlindCallTokensStrictly(context.applicationContext, strict)
        _uiState.update { it.copy(callPrivacy = updated) }
    }

    fun setDirectP2PConfirmSheetVisible(show: Boolean) {
        _uiState.update { it.copy(showDirectP2PConfirmSheet = show) }
    }

    fun setRelayOnlyIpPrivacy(context: Context, relayOnly: Boolean) {
        val updated = CallPrivacyPreferencesManager.setRelayOnlyIpPrivacy(context.applicationContext, relayOnly)
        _uiState.update {
            it.copy(
                callPrivacy = updated,
                showDirectP2PConfirmSheet = false,
                feedbackMessage = if (relayOnly) {
                    "Relay-Only IP Privacy enabled (TURN forced)."
                } else {
                    "Direct P2P enabled for verified contacts."
                }
            )
        }
    }

    fun toggleUseCbrOpus(context: Context, enabled: Boolean) {
        val updated = CallPrivacyPreferencesManager.setUseCbrOpus(context.applicationContext, enabled)
        _uiState.update { it.copy(callPrivacy = updated) }
    }

    fun toggleSaveLocalCallHistory(context: Context, enabled: Boolean) {
        val appCtx = context.applicationContext
        _uiState.update { it.copy(saveLocalCallHistory = enabled) }
        viewModelScope.launch {
            CallHistoryRepository.getInstance(appCtx).setLocalHistoryEnabled(enabled)
        }
    }

    fun syncBlindCallTokensNow(context: Context) {
        val appCtx = context.applicationContext
        if (_uiState.value.isSyncingCallTokens || _uiState.value.isRotatingCallToken) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncingCallTokens = true) }
            val result = withContext(Dispatchers.IO) {
                if (CallPrivacyPreferencesManager.getPreferences(appCtx).ownCallWakeupToken.isNullOrBlank()) {
                    PushNotificationCoordinator.syncPushTokenWithBackend(appCtx, rotateWakeupToken = false)
                }
                val sent = BlindCallTokenManager.broadcastOwnCallWakeupTokenIfNeeded(appCtx, force = true)
                val syncedCount = BlindCallTokenManager.getSyncedPeersCount(appCtx)
                val hasOwnToken = !CallPrivacyPreferencesManager.getPreferences(appCtx).ownCallWakeupToken.isNullOrBlank()
                Triple(hasOwnToken, sent, syncedCount)
            }
            val (hasOwnToken, sent, syncedCount) = result
            _uiState.update {
                it.copy(
                    isSyncingCallTokens = false,
                    syncedCallTokenPeersCount = syncedCount,
                    feedbackMessage = when {
                        !hasOwnToken -> "Push channel not registered yet. Enable Notifications first."
                        sent > 0 -> "Synced blind call token to $sent active contact(s)."
                        else -> "Call token synced ($syncedCount peer token(s) cached)."
                    }
                )
            }
        }
    }

    fun rotateBlindCallTokenNow(context: Context) {
        val appCtx = context.applicationContext
        if (_uiState.value.isSyncingCallTokens || _uiState.value.isRotatingCallToken) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRotatingCallToken = true) }
            val rotateResult = withContext(Dispatchers.IO) {
                BlindCallTokenManager.rotateOwnCallWakeupToken(appCtx)
            }
            val syncedCount = withContext(Dispatchers.IO) {
                BlindCallTokenManager.getSyncedPeersCount(appCtx)
            }
            _uiState.update { state ->
                val message = rotateResult.fold(
                    onSuccess = { (_, sentPeers) ->
                        if (sentPeers > 0) {
                            "Rotated blind call token and notified $sentPeers contact(s)."
                        } else {
                            "Rotated blind call token on server."
                        }
                    },
                    onFailure = { err ->
                        err.message ?: "Failed to rotate blind call token."
                    }
                )
                state.copy(
                    isRotatingCallToken = false,
                    syncedCallTokenPeersCount = syncedCount,
                    feedbackMessage = message
                )
            }
        }
    }
}
