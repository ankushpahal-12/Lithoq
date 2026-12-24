package app.platform.client.ui.screens.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.platform.client.core.call.service.BlindCallTokenManager
import app.platform.client.core.call.service.CallPrivacyPreferencesManager
import app.platform.client.core.crypto.prekey.PrekeyReplenishmentManager
import app.platform.client.core.crypto.vault.BackupStoragePreferences
import app.platform.client.core.crypto.vault.BackupStorageTarget
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.database.security.HardwareBiometricUnlocker
import app.platform.client.core.database.dao.ConversationDao
import app.platform.client.core.database.dao.MessageDao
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
import app.platform.client.core.security.privacy.AccessibilitySpywareGuard
import app.platform.client.core.security.privacy.DeviceEnvironmentGuard
import app.platform.client.core.security.privacy.DisplayPrivacyShield
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.core.session.SessionManager
import app.platform.client.repository.AccountRepository
import app.platform.client.repository.CallHistoryRepository
import app.platform.client.repository.ChatBackupConsentRequiredException
import app.platform.client.repository.ChatBackupDriveAccountMismatchException
import app.platform.client.repository.ChatBackupLocalFileRequiredException
import app.platform.client.repository.ChatBackupRepository
import app.platform.client.repository.ChatBackupUploadOutcome
import app.platform.client.repository.ChatBackupWebDavCredentialsRequiredException
import app.platform.client.repository.MessageRepository
import app.platform.client.repository.backup.GoogleDriveAuthManager
import app.platform.client.ui.screens.settings.chatBackup.*
import app.platform.client.ui.screens.settings.notifications.NotificationSettingsUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    private var isObservingPrivacy = false
    private var loadedForAccountId: String? = null
    private var pendingUploadPin: String? = null
    private var pendingUploadZeroFriction: Boolean = false
    private var pendingActionAfterStorageConnect: PendingBackupAction? = null
    private var pendingPinChangeCurrentPin: String? = null
    private var pendingPinChangeNewPin: String? = null
    private var pendingPinChangeInProgress: Boolean = false
    private var pendingNarrowTriggerUpload: Boolean = false
    private var activeTransferJob: Job? = null

    override fun onCleared() {
        super.onCleared()
        pendingUploadPin = null
        pendingActionAfterStorageConnect = null
        pendingPinChangeCurrentPin = null
        pendingPinChangeNewPin = null
        pendingPinChangeInProgress = false
        pendingNarrowTriggerUpload = false
        activeTransferJob?.cancel()
    }

    fun resetNavigation() {
        _uiState.update {
            it.copy(
                currentDestination = SettingsDestination.HOME,
                appLockSheetMode = AppLockSheetMode.NONE
            )
        }
    }

    fun loadSettings(context: Context) {
        startObservingNotificationState(context)
        startObservingTransportState()
        startObservingCallPrivacyState(context)
        startObservingPrivacyState(context)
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
                selectedBackupStorageTarget = chatBackupRepository.getSelectedStorageTarget(context),
                isDriveConnected = chatBackupRepository.isDriveConnected(context),
                driveMaskedEmailHint = chatBackupRepository.getDriveMaskedEmailHint(context)
                    ?: it.chatBackupStatus?.maskedDriveEmail,
                backupAttention = chatBackupRepository.getBackupAttention(context),
                webDavUrlInput = it.webDavUrlInput.ifBlank { chatBackupRepository.getSavedWebDavConfig(context)?.serverUrl.orEmpty() },
                webDavUsernameInput = it.webDavUsernameInput.ifBlank { chatBackupRepository.getSavedWebDavConfig(context)?.username.orEmpty() },
                webDavPasswordInput = it.webDavPasswordInput.ifBlank { chatBackupRepository.getSavedWebDavConfig(context)?.appPassword.orEmpty() },
                hasLocalRecoveryPhraseSealed = accountRepository.hasLocalSealedRecoveryPhrase(context)
            ).withAppLockSnapshot(context)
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
        try {
            val accReport = AccessibilitySpywareGuard.evaluate(context)
            accReport.warningSummary?.let { warnings.add(it) }
        } catch (_: Throwable) {}
        try {
            val provenanceReport = app.platform.client.core.security.tamper.InstallSourceProvenanceGuard
                .evaluate(context)
            if (!provenanceReport.isNativeLibsPageMapped ||
                provenanceReport.status == app.platform.client.core.security.tamper.ProvenanceStatus.SPOOFED_INSTALLER ||
                (!NetworkEnvironmentConfig.isDebugBuild && !provenanceReport.isTrustedStoreInstall)
            ) {
                provenanceReport.warningSummary?.let { warnings.add(it) }
            }
        } catch (_: Throwable) {}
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
        _uiState.update {
            it.copy(
                showDeactivateDialog = show,
                deactivatePinInput = "",
                isDeactivatePinVisible = false,
                deactivateError = null
            )
        }
    }

    fun onDeactivatePinChanged(v: String) {
        _uiState.update {
            it.copy(
                deactivatePinInput = v.filter(Char::isDigit).take(8),
                deactivateError = null
            )
        }
    }

    fun toggleDeactivatePinVisibility() {
        _uiState.update { it.copy(isDeactivatePinVisible = !it.isDeactivatePinVisible) }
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
            val openVault = {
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
            }
            if (_uiState.value.isDemoMode) {
                openVault()
            } else {
                HardwareBiometricUnlocker.verifySensitiveAction(
                    context = context,
                    title = "Access Recovery Key Backup",
                    subtitle = "Verify your biometric or device screen lock to manage your 6-digit Recovery Key Vault",
                    onVerified = openVault,
                    onDenied = { reason ->
                        _uiState.update { it.copy(feedbackMessage = reason) }
                    }
                )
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
                            hasLocalRecoveryPhraseSealed = accountRepository.hasLocalSealedRecoveryPhrase(context),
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

        HardwareBiometricUnlocker.verifySensitiveAction(
            context = context,
            title = "Confirm Recovery Vault Shred",
            subtitle = "Verify your biometric or device screen lock to permanently shred your Recovery Key Vault",
            onVerified = { executeShredBackupVault(context, reason) },
            onDenied = { msg ->
                _uiState.update { it.copy(backupVaultError = msg) }
            }
        )
    }

    private fun executeShredBackupVault(context: Context, reason: String) {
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

    fun openRecoveryPhraseExportSheet(context: Context) {
        val openSheet = {
            _uiState.update {
                it.copy(
                    hasLocalRecoveryPhraseSealed = accountRepository.hasLocalSealedRecoveryPhrase(context),
                    showRecoveryPhraseSheet = true,
                    recoveryPhrasePinInput = "",
                    isRecoveryPhrasePinVisible = false,
                    isVerifyingRecoveryPhrase = false,
                    recoveryPhraseError = null,
                    exportedRecoveryWords = emptyList()
                )
            }
        }
        if (_uiState.value.isDemoMode) {
            openSheet()
            return
        }
        HardwareBiometricUnlocker.verifySensitiveAction(
            context = context,
            title = "24-Word Recovery Phrase",
            subtitle = "Confirm your biometric or device screen lock to prepare phrase export",
            onVerified = openSheet,
            onDenied = { reason ->
                _uiState.update { it.copy(feedbackMessage = reason) }
            }
        )
    }

    fun dismissRecoveryPhraseExportSheet() {
        _uiState.update {
            it.copy(
                showRecoveryPhraseSheet = false,
                recoveryPhrasePinInput = "",
                isRecoveryPhrasePinVisible = false,
                isVerifyingRecoveryPhrase = false,
                recoveryPhraseError = null,
                exportedRecoveryWords = emptyList()
            )
        }
    }

    fun clearSensitiveTransientSecrets() {
        _uiState.update {
            it.copy(
                exportedRecoveryWords = emptyList(),
                recoveryPhrasePinInput = "",
                isRecoveryPhrasePinVisible = false,
                deactivatePinInput = "",
                isDeactivatePinVisible = false,
                simBindingPinInput = "",
                isSimBindingPinVisible = false,
                currentAppLockPinInput = "",
                appLockPinInput = "",
                confirmAppLockPinInput = "",
                duressPinInput = "",
                confirmDuressPinInput = ""
            )
        }
    }

    fun onRecoveryPhrasePinChanged(v: String) {
        _uiState.update {
            it.copy(
                recoveryPhrasePinInput = v.filter(Char::isDigit).take(8),
                recoveryPhraseError = null
            )
        }
    }

    fun toggleRecoveryPhrasePinVisibility() {
        _uiState.update { it.copy(isRecoveryPhrasePinVisible = !it.isRecoveryPhrasePinVisible) }
    }

    fun revealRecoveryPhraseWords(context: Context) {
        val state = _uiState.value
        if (state.isVerifyingRecoveryPhrase) return
        val enteredPin = state.recoveryPhrasePinInput.trim()

        if (state.isDemoMode) {
            _uiState.update {
                it.copy(
                    recoveryPhraseError = "Demo accounts use ephemeral keys. Sign in with or create a real Sovereign account to export your 24 recovery words."
                )
            }
            return
        }

        accountRepository.verifyBiometricAndSovereignPin(
            context = context,
            scope = viewModelScope,
            title = "Export 24-Word Recovery Phrase",
            subtitle = "Confirm your biometric and Sovereign PIN to decrypt your 24 recovery words",
            enteredPin = enteredPin,
            onVerified = {
                _uiState.update {
                    it.copy(
                        isVerifyingRecoveryPhrase = true,
                        recoveryPhrasePinInput = "",
                        isRecoveryPhrasePinVisible = false,
                        recoveryPhraseError = null
                    )
                }
                viewModelScope.launch {
                    accountRepository.unsealRecoveryPhraseWords(context).fold(
                        onSuccess = { words ->
                            _uiState.update {
                                it.copy(
                                    isVerifyingRecoveryPhrase = false,
                                    hasLocalRecoveryPhraseSealed = true,
                                    exportedRecoveryWords = words,
                                    recoveryPhraseError = null
                                )
                            }
                        },
                        onFailure = { err ->
                            _uiState.update {
                                it.copy(
                                    isVerifyingRecoveryPhrase = false,
                                    recoveryPhraseError = err.message
                                        ?: "Unable to decrypt 24-word recovery phrase on this device."
                                )
                            }
                        }
                    )
                }
            },
            onError = { reason ->
                _uiState.update { it.copy(recoveryPhraseError = reason) }
            }
        )
    }

    fun deactivateAccount(context: Context, onDeactivated: () -> Unit) {
        val state = _uiState.value
        if (state.isDeactivating) return
        val enteredPin = state.deactivatePinInput.trim()

        accountRepository.verifyBiometricAndSovereignPin(
            context = context,
            scope = viewModelScope,
            title = "Confirm Account Deactivation",
            subtitle = "Confirm your biometric and Sovereign PIN to deactivate your Sovereign account",
            enteredPin = enteredPin,
            bypassBiometricIfDemo = state.isDemoMode,
            onVerified = {
                _uiState.update {
                    it.copy(
                        deactivatePinInput = "",
                        isDeactivatePinVisible = false,
                        deactivateError = null
                    )
                }
                if (state.isDemoMode) {
                    viewModelScope.launch {
                        accountRepository.logout(context)
                        _uiState.value = SettingsUiState()
                        loadedForAccountId = null
                        onDeactivated()
                    }
                } else {
                    executeDeactivateAccount(context, onDeactivated)
                }
            },
            onError = { reason ->
                _uiState.update {
                    it.copy(
                        deactivateError = reason,
                        feedbackMessage = reason
                    )
                }
            }
        )
    }

    private fun executeDeactivateAccount(context: Context, onDeactivated: () -> Unit) {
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
    // Dedicated Chat Backup Screen & Unified Single 6-Digit PIN Controls
    // =========================================================================

    fun openChatBackupScreen(
        context: Context,
        returnDestination: SettingsDestination = SettingsDestination.HOME
    ) {
        val accountId = SessionManager.getInstance(context).getAccountId().orEmpty()
        val savedDav = chatBackupRepository.getSavedWebDavConfig(context)
        val armed = chatBackupRepository.isZeroFrictionCustodyArmed(context)
        val scheduleCfg = BackupStoragePreferences.getScheduleConfig(context, accountId)
        val dateCfg = BackupStoragePreferences.getDateRangeConfig(context, accountId)
        _uiState.update {
            it.copy(
                currentDestination = SettingsDestination.CHAT_BACKUP,
                chatBackupReturnDestination = returnDestination,
                chatBackupError = null,
                showDriveAccountMismatchSwitch = false,
                showWebDavRestoreInputs = false,
                isCustodySplitArmedLocally = armed,
                selectedBackupStorageTarget = chatBackupRepository.getSelectedStorageTarget(context),
                isDriveConnected = chatBackupRepository.isDriveConnected(context),
                driveMaskedEmailHint = chatBackupRepository.getDriveMaskedEmailHint(context)
                    ?: it.chatBackupStatus?.maskedDriveEmail,
                backupAttention = chatBackupRepository.getBackupAttention(context),
                webDavUrlInput = savedDav?.serverUrl ?: it.webDavUrlInput,
                webDavUsernameInput = savedDav?.username ?: it.webDavUsernameInput,
                webDavPasswordInput = savedDav?.appPassword ?: it.webDavPasswordInput,
                chatBackup = it.chatBackup.copy(
                    viewMode = ChatBackupViewMode.HUB,
                    activeSheet = ChatBackupSheet.NONE,
                    scheduleOption = BackupScheduleOption.fromWire(scheduleCfg.scheduleOption),
                    customIntervalInput = scheduleCfg.customIntervalValue.toString(),
                    customIntervalUnit = CustomScheduleUnit.fromWire(scheduleCfg.customIntervalUnit),
                    wifiOnly = scheduleCfg.wifiOnly,
                    syncMaskedDriveEmailHint = BackupStoragePreferences.isSyncMaskedDriveEmailEnabled(
                        context,
                        accountId
                    ),
                    dateRangeOption = BackupDateRangeOption.fromWire(dateCfg.rangeOption),
                    sinceDateText = dateCfg.sinceDate,
                    localFromDateText = dateCfg.localFromDate,
                    localToDateText = dateCfg.localToDate,
                    currentPinInput = "",
                    newPinInput = "",
                    confirmNewPinInput = ""
                )
            )
        }
        refreshLocalBackupEstimate(context)
        if (!_uiState.value.isDemoMode) {
            refreshChatBackupStatus(context)
        }
    }

    private fun buildDateRangeConfigFromState(
        cb: ChatBackupUiState,
        rangeOptionOverride: BackupDateRangeOption = cb.dateRangeOption,
        sinceDateOverride: String = cb.sinceDateText
    ): BackupStoragePreferences.BackupDateRangeConfig = BackupStoragePreferences.BackupDateRangeConfig(
        rangeOption = rangeOptionOverride.wireValue,
        sinceDate = sinceDateOverride,
        localFromDate = cb.localFromDateText,
        localToDate = cb.localToDateText
    )

    private fun refreshLocalBackupEstimate(context: Context) {
        val appContext = context.applicationContext
        val currentState = _uiState.value
        val cb = currentState.chatBackup
        if (currentState.isDemoMode) {
            _uiState.update {
                it.copy(
                    chatBackup = it.chatBackup.copy(
                        dateRangeError = null,
                        localChatsCount = 4,
                        localMessagesCount = 42,
                        estimatedPayloadBytes = 48_000L
                    )
                )
            }
            return
        }
        val dateCfg = buildDateRangeConfigFromState(cb)
        val validation = BackupStoragePreferences.validateDateRange(
            rangeConfig = dateCfg,
            target = currentState.selectedBackupStorageTarget
        )
        if (!validation.isValid) {
            _uiState.update {
                it.copy(
                    chatBackup = it.chatBackup.copy(
                        dateRangeError = validation.errorMessage,
                        localChatsCount = 0,
                        localMessagesCount = 0,
                        estimatedPayloadBytes = 0L
                    )
                )
            }
            return
        }
        val (minTs, maxTs) = validation.minTimestampMs to validation.maxTimestampMs
        viewModelScope.launch {
            val stats = withContext(Dispatchers.IO) {
                runCatching {
                    val db = LithoqDatabase.getInstance(appContext).openWritableDatabase(appContext)
                    MessageDao(db).estimateBackupStatsInRange(minTs, maxTs)
                }.getOrElse { app.platform.client.core.database.dao.BackupMessageStats(0, 0, 0L) }
            }
            _uiState.update {
                it.copy(
                    chatBackup = it.chatBackup.copy(
                        dateRangeError = null,
                        localChatsCount = stats.chatCount,
                        localMessagesCount = stats.messageCount,
                        estimatedPayloadBytes = stats.estimatedPayloadBytes
                    )
                )
            }
        }
    }

    fun setChatBackupViewMode(mode: ChatBackupViewMode) {
        pendingActionAfterStorageConnect = null
        _uiState.update {
            it.copy(
                chatBackupError = null,
                chatBackup = it.chatBackup.copy(viewMode = mode)
            )
        }
    }

    fun dismissChatBackupSheet() {
        pendingActionAfterStorageConnect = null
        pendingNarrowTriggerUpload = false
        _uiState.update {
            it.copy(
                chatBackupPinInput = "",
                confirmChatBackupPinInput = "",
                chatRestorePinInput = "",
                chatBackupError = null,
                showDriveAccountMismatchSwitch = false,
                isChatPinVisible = false,
                chatBackup = it.chatBackup.copy(
                    activeSheet = ChatBackupSheet.NONE,
                    currentPinInput = "",
                    newPinInput = "",
                    confirmNewPinInput = "",
                    pendingNarrowRangeOption = null,
                    pendingNarrowSinceDate = null,
                    pendingNarrowWarningMessage = null
                )
            )
        }
    }

    fun openStoragePickerSheet() {
        pendingActionAfterStorageConnect = null
        _uiState.update {
            it.copy(
                chatBackupError = null,
                chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.STORAGE_PICKER)
            )
        }
    }

    fun selectLocalBackupTargetDirect(context: Context) {
        val resumeAction = pendingActionAfterStorageConnect
        pendingActionAfterStorageConnect = null
        selectBackupStorageTarget(context, BackupStorageTarget.LOCAL_FILE)
        _uiState.update {
            it.copy(
                feedbackMessage = "Storage set to Local .lqb3 file on this phone.",
                chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.NONE)
            )
        }
        when (resumeAction) {
            PendingBackupAction.UPLOAD -> onChatBackupUploadTapped(context)
            PendingBackupAction.RESTORE -> onChatBackupRestoreTapped()
            null -> Unit
        }
    }

    fun onChatBackupUploadTapped(context: Context) {
        val state = _uiState.value
        val storageReady = ChatBackupFormatters.isStorageConfiguredForAction(
            target = state.selectedBackupStorageTarget,
            isDriveConnected = state.isDriveConnected,
            webDavUrl = state.webDavUrlInput,
            webDavUser = state.webDavUsernameInput,
            webDavPass = state.webDavPasswordInput
        )
        if (!storageReady) {
            pendingActionAfterStorageConnect = PendingBackupAction.UPLOAD
            _uiState.update {
                it.copy(
                    chatBackupError = null,
                    chatBackup = it.chatBackup.copy(
                        activeSheet = ChatBackupSheet.NOT_CONNECTED_ERROR,
                        pendingBlockedAction = PendingBackupAction.UPLOAD
                    )
                )
            }
            return
        }
        pendingActionAfterStorageConnect = null

        val dateCfg = buildDateRangeConfigFromState(state.chatBackup)
        val dateValidation = BackupStoragePreferences.validateDateRange(
            rangeConfig = dateCfg,
            target = state.selectedBackupStorageTarget
        )
        if (!dateValidation.isValid) {
            val msg = dateValidation.errorMessage ?: "Select a valid backup date range before uploading."
            _uiState.update {
                it.copy(
                    chatBackupError = msg,
                    feedbackMessage = msg,
                    chatBackup = it.chatBackup.copy(
                        viewMode = ChatBackupViewMode.SETTINGS,
                        dateRangeError = msg
                    )
                )
            }
            return
        }

        val accountId = SessionManager.getInstance(context).getAccountId().orEmpty()
        val hasCloudBackup = ChatBackupFormatters.hasActiveCloudBackup(state.chatBackupStatus)
        val narrowing = BackupStoragePreferences.assessCloudHistoryNarrowing(
            target = state.selectedBackupStorageTarget,
            hasActiveRemoteBackup = hasCloudBackup,
            remoteMessageCount = state.chatBackupStatus?.messageCount ?: 0,
            previousCloudRangeOption = BackupStoragePreferences.getLastCloudRangeOption(context, accountId),
            previousCloudSinceDate = BackupStoragePreferences.getLastCloudSinceDate(context, accountId),
            candidateConfig = dateCfg,
            estimatedFilteredMessageCount = state.chatBackup.localMessagesCount
        )
        if (narrowing.isNarrowing &&
            accountId.isNotBlank() &&
            !BackupStoragePreferences.isCloudNarrowingConfirmed(context, accountId, dateCfg)
        ) {
            pendingNarrowTriggerUpload = true
            _uiState.update {
                it.copy(
                    chatBackupError = null,
                    chatBackup = it.chatBackup.copy(
                        activeSheet = ChatBackupSheet.NARROW_HISTORY_CONFIRM,
                        pendingNarrowRangeOption = state.chatBackup.dateRangeOption,
                        pendingNarrowSinceDate = state.chatBackup.sinceDateText,
                        pendingNarrowWarningMessage = narrowing.warningMessage
                    )
                )
            }
            return
        }

        val armed = state.isCustodySplitArmedLocally
        val isLocalExport = state.selectedBackupStorageTarget == BackupStorageTarget.LOCAL_FILE
        val startUploadFlow = {
            if (isLocalExport) {
                pendingUploadPin = null
            }
            when {
                !isLocalExport && armed -> uploadEncryptedChats(context, useZeroFrictionSplitShare = true)
                hasCloudBackup -> _uiState.update {
                    it.copy(
                        chatBackupPinInput = "",
                        chatBackupError = null,
                        chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.VERIFY_EXISTING_PIN)
                    )
                }
                else -> {
                    val stagedPin = if (isLocalExport) null else pendingUploadPin?.takeIf { it.matches(Regex("^[0-9]{6}$")) }
                    if (stagedPin != null) {
                        uploadEncryptedChatsInternal(
                            context = context,
                            useZeroFrictionSplitShare = false,
                            explicitPin = stagedPin,
                            driveAccessToken = null,
                            localExportUri = null
                        )
                    } else {
                        _uiState.update {
                            it.copy(
                                chatBackupPinInput = "",
                                confirmChatBackupPinInput = "",
                                chatBackupError = null,
                                chatBackup = it.chatBackup.copy(
                                    pinOpenedFromSettings = false,
                                    activeSheet = ChatBackupSheet.SET_UNIFIED_PIN
                                )
                            )
                        }
                    }
                }
            }
        }
        if (isLocalExport && !state.isDemoMode && HardwareBiometricUnlocker.isDeviceAuthAvailable(context)) {
            HardwareBiometricUnlocker.verifySensitiveAction(
                context = context,
                title = "Authorize Local .lqb3 Export",
                subtitle = "Verify your biometric or device screen lock before confirming your 6-digit Backup PIN",
                onVerified = startUploadFlow,
                onDenied = { reason ->
                    _uiState.update {
                        it.copy(
                            chatBackupError = reason,
                            feedbackMessage = reason
                        )
                    }
                }
            )
            return
        }
        startUploadFlow()
    }

    fun onChatBackupRestoreTapped() {
        val state = _uiState.value
        val alignedTarget = ChatBackupFormatters.resolveRestoreTarget(
            selectedTarget = state.selectedBackupStorageTarget,
            status = state.chatBackupStatus
        )
        val alignedDriveHint = state.driveMaskedEmailHint ?: state.chatBackupStatus?.maskedDriveEmail
        val storageReady = ChatBackupFormatters.isStorageConfiguredForAction(
            target = alignedTarget,
            isDriveConnected = state.isDriveConnected,
            webDavUrl = state.webDavUrlInput,
            webDavUser = state.webDavUsernameInput,
            webDavPass = state.webDavPasswordInput
        )
        if (!storageReady) {
            pendingActionAfterStorageConnect = PendingBackupAction.RESTORE
            _uiState.update {
                it.copy(
                    selectedBackupStorageTarget = alignedTarget,
                    driveMaskedEmailHint = alignedDriveHint,
                    chatBackupError = null,
                    chatBackup = it.chatBackup.copy(
                        activeSheet = ChatBackupSheet.NOT_CONNECTED_ERROR,
                        pendingBlockedAction = PendingBackupAction.RESTORE
                    )
                )
            }
            return
        }
        pendingActionAfterStorageConnect = null
        _uiState.update {
            it.copy(
                selectedBackupStorageTarget = alignedTarget,
                driveMaskedEmailHint = alignedDriveHint,
                chatRestorePinInput = "",
                chatBackupError = null,
                showDriveAccountMismatchSwitch = false,
                chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.RESTORE_PIN)
            )
        }
    }

    fun onTapUnifiedPinRow() {
        val state = _uiState.value
        val hasVault = state.backupVaultStatus?.let { it.configured && !it.shredded } == true
        val isPinActive = state.isCustodySplitArmedLocally ||
            ChatBackupFormatters.hasActiveCloudBackup(state.chatBackupStatus) ||
            hasVault ||
            state.chatBackup.unifiedPinSavedLocally
        if (isPinActive) {
            _uiState.update {
                it.copy(
                    chatBackupError = null,
                    chatBackup = it.chatBackup.copy(
                        activeSheet = ChatBackupSheet.CHANGE_PIN,
                        currentPinInput = "",
                        newPinInput = "",
                        confirmNewPinInput = ""
                    )
                )
            }
        } else {
            _uiState.update {
                it.copy(
                    chatBackupPinInput = "",
                    confirmChatBackupPinInput = "",
                    chatBackupError = null,
                    chatBackup = it.chatBackup.copy(
                        pinOpenedFromSettings = true,
                        activeSheet = ChatBackupSheet.SET_UNIFIED_PIN
                    )
                )
            }
        }
    }

    fun openDeleteBackupConfirm() {
        _uiState.update {
            it.copy(
                chatBackupError = null,
                chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.DELETE_CONFIRM)
            )
        }
    }

    fun saveWebDavConfigFromSettings(context: Context) {
        val state = _uiState.value
        if (state.chatBackup.isProbingWebDav) return
        val cfg = buildWebDavConfigOrNull(state)
        if (cfg == null || !cfg.serverUrl.startsWith("https://", ignoreCase = true)) {
            val msg = "Enter a valid HTTPS WebDAV URL, username, and app password."
            _uiState.update {
                it.copy(
                    chatBackupError = msg,
                    feedbackMessage = msg
                )
            }
            return
        }
        val appContext = context.applicationContext
        _uiState.update {
            it.copy(
                chatBackupError = null,
                chatBackup = it.chatBackup.copy(isProbingWebDav = true)
            )
        }
        viewModelScope.launch {
            val probeOutcome = chatBackupRepository.probeWebDavServer(cfg)
            probeOutcome.onSuccess { probe ->
                val normalizedCfg = cfg.copy(serverUrl = probe.normalizedUrl)
                val accountId = SessionManager.getInstance(appContext).getAccountId().orEmpty()
                if (accountId.isNotBlank()) {
                    BackupStoragePreferences.saveWebDavConfig(appContext, accountId, normalizedCfg)
                    BackupStoragePreferences.saveSelectedTarget(appContext, accountId, BackupStorageTarget.BYO_WEBDAV)
                    BackupStoragePreferences.clearBackupAttention(appContext)
                    PrekeyReplenishmentManager.rescheduleBackgroundJobs(appContext)
                }
                _uiState.update {
                    it.copy(
                        selectedBackupStorageTarget = BackupStorageTarget.BYO_WEBDAV,
                        webDavUrlInput = probe.normalizedUrl,
                        backupAttention = null,
                        chatBackupError = null,
                        feedbackMessage = "WebDAV connection verified (OPTIONS/PROPFIND) and saved.",
                        chatBackup = it.chatBackup.copy(isProbingWebDav = false)
                    )
                }
                refreshLocalBackupEstimate(appContext)
            }.onFailure { err ->
                val msg = err.message ?: "Unable to connect or authenticate to WebDAV server."
                _uiState.update {
                    it.copy(
                        chatBackupError = msg,
                        feedbackMessage = msg,
                        chatBackup = it.chatBackup.copy(isProbingWebDav = false)
                    )
                }
            }
        }
    }

    fun selectBackupSchedule(context: Context, option: BackupScheduleOption) {
        _uiState.update {
            it.copy(chatBackup = it.chatBackup.copy(scheduleOption = option))
        }
        persistSchedulePreferences(context)
    }

    fun onCustomIntervalChanged(context: Context, v: String) {
        _uiState.update {
            it.copy(chatBackup = it.chatBackup.copy(customIntervalInput = v.filter(Char::isDigit).take(3)))
        }
        persistSchedulePreferences(context)
    }

    fun onCustomUnitChanged(context: Context, unit: CustomScheduleUnit) {
        _uiState.update {
            it.copy(chatBackup = it.chatBackup.copy(customIntervalUnit = unit))
        }
        persistSchedulePreferences(context)
    }

    fun toggleBackupWifiOnly(context: Context, enabled: Boolean) {
        _uiState.update {
            it.copy(chatBackup = it.chatBackup.copy(wifiOnly = enabled))
        }
        persistSchedulePreferences(context)
    }

    fun toggleSyncMaskedDriveEmail(context: Context, enabled: Boolean) {
        val accountId = SessionManager.getInstance(context).getAccountId().orEmpty()
        if (accountId.isNotBlank()) {
            BackupStoragePreferences.setSyncMaskedDriveEmailEnabled(context, accountId, enabled)
        }
        _uiState.update {
            it.copy(
                feedbackMessage = if (enabled) {
                    "Masked Gmail hint will sync on your next upload."
                } else {
                    "Gmail address kept strictly on this phone."
                },
                chatBackup = it.chatBackup.copy(syncMaskedDriveEmailHint = enabled)
            )
        }
    }

    private fun persistSchedulePreferences(context: Context) {
        val accountId = SessionManager.getInstance(context).getAccountId().orEmpty()
        val cb = _uiState.value.chatBackup
        if (accountId.isNotBlank()) {
            BackupStoragePreferences.saveScheduleConfig(
                context = context,
                accountId = accountId,
                scheduleOption = cb.scheduleOption.wireValue,
                customIntervalValue = cb.customIntervalInput.toIntOrNull()?.coerceIn(1, 365) ?: 12,
                customIntervalUnit = cb.customIntervalUnit.wireValue,
                wifiOnly = cb.wifiOnly
            )
            PrekeyReplenishmentManager.rescheduleBackgroundJobs(context)
        }
    }

    fun selectBackupDateRange(context: Context, option: BackupDateRangeOption) {
        tryApplyCloudDateRangeChange(
            context = context,
            candidateOption = option,
            candidateSinceDate = _uiState.value.chatBackup.sinceDateText
        )
    }

    fun onSinceDateChanged(context: Context, v: String) {
        tryApplyCloudDateRangeChange(
            context = context,
            candidateOption = _uiState.value.chatBackup.dateRangeOption,
            candidateSinceDate = v
        )
    }

    private fun tryApplyCloudDateRangeChange(
        context: Context,
        candidateOption: BackupDateRangeOption,
        candidateSinceDate: String
    ) {
        val state = _uiState.value
        val cb = state.chatBackup
        val target = state.selectedBackupStorageTarget
        val candidateCfg = buildDateRangeConfigFromState(
            cb = cb,
            rangeOptionOverride = candidateOption,
            sinceDateOverride = candidateSinceDate
        )
        if (candidateOption == BackupDateRangeOption.ALL) {
            pendingNarrowTriggerUpload = false
            BackupStoragePreferences.clearCloudNarrowingConfirmation(context)
            _uiState.update {
                it.copy(
                    chatBackup = it.chatBackup.copy(
                        dateRangeOption = candidateOption,
                        sinceDateText = candidateSinceDate,
                        dateRangeError = null,
                        pendingNarrowRangeOption = null,
                        pendingNarrowSinceDate = null,
                        pendingNarrowWarningMessage = null
                    )
                )
            }
            persistDateRangeAndRefreshStats(context)
            return
        }

        val hasCloudBackup = ChatBackupFormatters.hasActiveCloudBackup(state.chatBackupStatus)
        val isCloudTarget = target == BackupStorageTarget.GOOGLE_DRIVE_APPDATA || target == BackupStorageTarget.BYO_WEBDAV
        val validation = BackupStoragePreferences.validateDateRange(candidateCfg, target)
        val accountId = SessionManager.getInstance(context).getAccountId().orEmpty()
        if (!hasCloudBackup || !isCloudTarget || state.isDemoMode || !validation.isValid) {
            _uiState.update {
                it.copy(
                    chatBackup = it.chatBackup.copy(
                        dateRangeOption = candidateOption,
                        sinceDateText = candidateSinceDate
                    )
                )
            }
            persistDateRangeAndRefreshStats(context)
            return
        }

        val appContext = context.applicationContext
        viewModelScope.launch {
            val filteredCount = withContext(Dispatchers.IO) {
                runCatching {
                    val db = LithoqDatabase.getInstance(appContext).openWritableDatabase(appContext)
                    MessageDao(db).estimateBackupStatsInRange(
                        validation.minTimestampMs,
                        validation.maxTimestampMs
                    ).messageCount
                }.getOrNull()
            }
            val assessment = BackupStoragePreferences.assessCloudHistoryNarrowing(
                target = target,
                hasActiveRemoteBackup = true,
                remoteMessageCount = state.chatBackupStatus?.messageCount ?: 0,
                previousCloudRangeOption = BackupStoragePreferences.getLastCloudRangeOption(appContext, accountId),
                previousCloudSinceDate = BackupStoragePreferences.getLastCloudSinceDate(appContext, accountId),
                candidateConfig = candidateCfg,
                estimatedFilteredMessageCount = filteredCount
            )
            if (assessment.isNarrowing &&
                accountId.isNotBlank() &&
                !BackupStoragePreferences.isCloudNarrowingConfirmed(appContext, accountId, candidateCfg)
            ) {
                pendingNarrowTriggerUpload = false
                _uiState.update {
                    it.copy(
                        chatBackupError = null,
                        chatBackup = it.chatBackup.copy(
                            activeSheet = ChatBackupSheet.NARROW_HISTORY_CONFIRM,
                            pendingNarrowRangeOption = candidateOption,
                            pendingNarrowSinceDate = candidateSinceDate,
                            pendingNarrowWarningMessage = assessment.warningMessage
                        )
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        chatBackup = it.chatBackup.copy(
                            dateRangeOption = candidateOption,
                            sinceDateText = candidateSinceDate
                        )
                    )
                }
                persistDateRangeAndRefreshStats(appContext)
            }
        }
    }

    fun confirmPendingNarrowDateRange(context: Context) {
        val cb = _uiState.value.chatBackup
        val confirmedOption = cb.pendingNarrowRangeOption ?: cb.dateRangeOption
        val confirmedSince = cb.pendingNarrowSinceDate ?: cb.sinceDateText
        val triggerUpload = pendingNarrowTriggerUpload
        pendingNarrowTriggerUpload = false

        val accountId = SessionManager.getInstance(context).getAccountId().orEmpty()
        val confirmedCfg = buildDateRangeConfigFromState(
            cb = cb,
            rangeOptionOverride = confirmedOption,
            sinceDateOverride = confirmedSince
        )
        if (accountId.isNotBlank()) {
            BackupStoragePreferences.confirmCloudNarrowingScope(context, accountId, confirmedCfg)
        }
        _uiState.update {
            it.copy(
                chatBackupError = null,
                chatBackup = it.chatBackup.copy(
                    activeSheet = ChatBackupSheet.NONE,
                    dateRangeOption = confirmedOption,
                    sinceDateText = confirmedSince,
                    pendingNarrowRangeOption = null,
                    pendingNarrowSinceDate = null,
                    pendingNarrowWarningMessage = null
                )
            )
        }
        persistDateRangeAndRefreshStats(context)
        if (triggerUpload) {
            onChatBackupUploadTapped(context)
        }
    }

    fun dismissPendingNarrowDateRange() {
        pendingNarrowTriggerUpload = false
        _uiState.update {
            it.copy(
                chatBackup = it.chatBackup.copy(
                    activeSheet = if (it.chatBackup.activeSheet == ChatBackupSheet.NARROW_HISTORY_CONFIRM) {
                        ChatBackupSheet.NONE
                    } else {
                        it.chatBackup.activeSheet
                    },
                    pendingNarrowRangeOption = null,
                    pendingNarrowSinceDate = null,
                    pendingNarrowWarningMessage = null
                )
            )
        }
    }

    fun onLocalFromDateChanged(context: Context, v: String) {
        _uiState.update { it.copy(chatBackup = it.chatBackup.copy(localFromDateText = v)) }
        persistDateRangeAndRefreshStats(context)
    }

    fun onLocalToDateChanged(context: Context, v: String) {
        _uiState.update { it.copy(chatBackup = it.chatBackup.copy(localToDateText = v)) }
        persistDateRangeAndRefreshStats(context)
    }

    private fun persistDateRangeAndRefreshStats(context: Context) {
        val accountId = SessionManager.getInstance(context).getAccountId().orEmpty()
        val cb = _uiState.value.chatBackup
        if (accountId.isNotBlank()) {
            BackupStoragePreferences.saveDateRangeConfig(
                context = context,
                accountId = accountId,
                rangeOption = cb.dateRangeOption.wireValue,
                sinceDate = cb.sinceDateText,
                localFromDate = cb.localFromDateText,
                localToDate = cb.localToDateText
            )
        }
        refreshLocalBackupEstimate(context)
    }

    fun onCurrentPinInputChanged(v: String) {
        _uiState.update {
            it.copy(
                chatBackupError = null,
                chatBackup = it.chatBackup.copy(currentPinInput = v.filter(Char::isDigit).take(6))
            )
        }
    }

    fun onNewPinInputChanged(v: String) {
        _uiState.update {
            it.copy(
                chatBackupError = null,
                chatBackup = it.chatBackup.copy(newPinInput = v.filter(Char::isDigit).take(6))
            )
        }
    }

    fun onConfirmNewPinInputChanged(v: String) {
        _uiState.update {
            it.copy(
                chatBackupError = null,
                chatBackup = it.chatBackup.copy(confirmNewPinInput = v.filter(Char::isDigit).take(6))
            )
        }
    }

    fun submitSetUnifiedPin(context: Context) {
        val state = _uiState.value
        val pin = state.chatBackupPinInput.trim()
        val confirm = state.confirmChatBackupPinInput.trim()
        if (!pin.matches(Regex("^[0-9]{6}$"))) {
            _uiState.update { it.copy(chatBackupError = "Enter a valid 6-digit Backup PIN.") }
            return
        }
        if (pin != confirm) {
            _uiState.update { it.copy(chatBackupError = "Both 6-digit PIN fields must match.") }
            return
        }
        if (state.chatBackup.pinOpenedFromSettings) {
            pendingUploadPin = pin
            _uiState.update {
                it.copy(
                    chatBackupPinInput = "",
                    confirmChatBackupPinInput = "",
                    chatBackupError = null,
                    feedbackMessage = "Unified 6-digit PIN ready — will arm on your first backup upload.",
                    chatBackup = it.chatBackup.copy(
                        unifiedPinSavedLocally = true,
                        activeSheet = ChatBackupSheet.NONE
                    )
                )
            }
        } else {
            uploadEncryptedChats(context, useZeroFrictionSplitShare = false)
        }
    }

    fun submitVerifyExistingPin(context: Context) {
        val pin = _uiState.value.chatBackupPinInput.trim()
        if (!pin.matches(Regex("^[0-9]{6}$"))) {
            _uiState.update { it.copy(chatBackupError = "Enter your existing 6-digit Backup PIN.") }
            return
        }
        if (_uiState.value.isDemoMode) {
            _uiState.update {
                it.copy(
                    isCustodySplitArmedLocally = true,
                    chatBackupPinInput = "",
                    chatBackupError = null,
                    chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.NONE)
                )
            }
            uploadEncryptedChats(context, useZeroFrictionSplitShare = true)
            return
        }

        _uiState.update {
            it.copy(
                isUploadingChatBackup = true,
                chatBackupError = null,
                chatBackup = it.chatBackup.copy(
                    activeSheet = ChatBackupSheet.TRANSFER_PROGRESS,
                    transferDirection = BackupTransferDirection.UPLOAD,
                    transferPercent = 8,
                    transferStageLabel = "Verifying existing 6-digit PIN...",
                    transferBytesCurrent = 0L,
                    transferBytesTotal = 0L
                )
            )
        }
        activeTransferJob?.cancel()
        activeTransferJob = viewModelScope.launch {
            val verifyRes = chatBackupRepository.verifyExistingPinAndArmCustodyOnly(context, pin)
            verifyRes.onSuccess { isDuress ->
                if (isDuress) {
                    _uiState.update {
                        it.copy(
                            isUploadingChatBackup = false,
                            isCustodySplitArmedLocally = false,
                            chatBackupPinInput = "",
                            feedbackMessage = "Decoy chats active.",
                            chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.NONE)
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isUploadingChatBackup = false,
                            isCustodySplitArmedLocally = true,
                            chatBackupPinInput = "",
                            chatBackupError = null,
                            chatBackup = it.chatBackup.copy(
                                activeSheet = ChatBackupSheet.NONE,
                                unifiedPinSavedLocally = true
                            )
                        )
                    }
                    uploadEncryptedChats(context, useZeroFrictionSplitShare = true)
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isUploadingChatBackup = false,
                        chatBackupError = err.message ?: "Incorrect 6-digit Backup PIN.",
                        chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.VERIFY_EXISTING_PIN)
                    )
                }
            }
        }
    }

    fun submitChangeUnifiedPin(
        context: Context,
        driveAccessToken: String? = null,
        localExportUri: Uri? = null
    ) {
        val state = _uiState.value
        val cb = state.chatBackup
        val cur = (pendingPinChangeCurrentPin ?: cb.currentPinInput).trim()
        val next = (pendingPinChangeNewPin ?: cb.newPinInput).trim()
        val conf = if (pendingPinChangeInProgress) next else cb.confirmNewPinInput.trim()
        if (!cur.matches(Regex("^[0-9]{6}$")) || !next.matches(Regex("^[0-9]{6}$"))) {
            _uiState.update { it.copy(chatBackupError = "Enter valid 6-digit current and new PINs.") }
            return
        }
        if (next != conf) {
            _uiState.update { it.copy(chatBackupError = "New PIN confirmation does not match.") }
            return
        }
        if (cur == next) {
            _uiState.update { it.copy(chatBackupError = "Choose a new 6-digit PIN different from your current PIN.") }
            return
        }

        val hasCloudBackup = ChatBackupFormatters.hasActiveCloudBackup(state.chatBackupStatus)
        val hasRecoveryVault = state.backupVaultStatus?.let { it.configured && !it.shredded } == true
        if ((!hasCloudBackup && !hasRecoveryVault) || state.isDemoMode) {
            val staged = pendingUploadPin
            if (staged != null && cur != staged) {
                _uiState.update { it.copy(chatBackupError = "Current 6-digit PIN does not match.") }
                return
            }
            pendingUploadPin = next
            pendingPinChangeCurrentPin = null
            pendingPinChangeNewPin = null
            pendingPinChangeInProgress = false
            _uiState.update {
                it.copy(
                    chatBackupError = null,
                    feedbackMessage = "Unified 6-digit Backup PIN updated.",
                    chatBackup = cb.copy(
                        activeSheet = ChatBackupSheet.NONE,
                        unifiedPinSavedLocally = true,
                        currentPinInput = "",
                        newPinInput = "",
                        confirmNewPinInput = ""
                    )
                )
            }
            return
        }

        if (!hasCloudBackup) {
            val staged = pendingUploadPin
            if (staged != null && cur != staged) {
                _uiState.update { it.copy(chatBackupError = "Current 6-digit PIN does not match.") }
                return
            }
            pendingPinChangeCurrentPin = cur
            pendingPinChangeNewPin = next
            pendingPinChangeInProgress = true
            _uiState.update {
                it.copy(
                    isUploadingChatBackup = true,
                    chatBackupError = null,
                    chatBackup = cb.copy(
                        activeSheet = ChatBackupSheet.TRANSFER_PROGRESS,
                        transferDirection = BackupTransferDirection.UPLOAD,
                        transferPercent = 25,
                        transferStageLabel = "Rotating Recovery Vault PIN...",
                        transferBytesCurrent = 0L,
                        transferBytesTotal = 1L
                    )
                )
            }
            activeTransferJob?.cancel()
            activeTransferJob = viewModelScope.launch {
                val vaultSync = accountRepository.rotateBackupVaultPinIfConfigured(context, cur, next)
                pendingPinChangeCurrentPin = null
                pendingPinChangeNewPin = null
                pendingPinChangeInProgress = false
                when (vaultSync) {
                    is AccountRepository.VaultPinSyncResult.Synced -> {
                        pendingUploadPin = next
                        _uiState.update {
                            it.copy(
                                isUploadingChatBackup = false,
                                backupVaultStatus = vaultSync.status,
                                chatBackupError = null,
                                feedbackMessage = "Unified 6-digit PIN updated on Recovery Vault.",
                                chatBackup = it.chatBackup.copy(
                                    activeSheet = ChatBackupSheet.NONE,
                                    unifiedPinSavedLocally = true,
                                    currentPinInput = "",
                                    newPinInput = "",
                                    confirmNewPinInput = ""
                                )
                            )
                        }
                    }
                    is AccountRepository.VaultPinSyncResult.DuressTriggered -> {
                        refreshBackupVaultStatus(context)
                        refreshChatBackupStatus(context)
                        _uiState.update {
                            it.copy(
                                isUploadingChatBackup = false,
                                feedbackMessage = "Decoy state active.",
                                chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.NONE)
                            )
                        }
                    }
                    is AccountRepository.VaultPinSyncResult.NotConfigured,
                    is AccountRepository.VaultPinSyncResult.Shredded -> {
                        pendingUploadPin = next
                        _uiState.update {
                            it.copy(
                                isUploadingChatBackup = false,
                                chatBackupError = null,
                                feedbackMessage = "Unified 6-digit Backup PIN updated.",
                                chatBackup = it.chatBackup.copy(
                                    activeSheet = ChatBackupSheet.NONE,
                                    unifiedPinSavedLocally = true,
                                    currentPinInput = "",
                                    newPinInput = "",
                                    confirmNewPinInput = ""
                                )
                            )
                        }
                    }
                    is AccountRepository.VaultPinSyncResult.MismatchedOrFailed -> {
                        refreshBackupVaultStatus(context)
                        refreshChatBackupStatus(context)
                        _uiState.update {
                            it.copy(
                                isUploadingChatBackup = false,
                                chatBackupError = vaultSync.message,
                                chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.CHANGE_PIN)
                            )
                        }
                    }
                }
            }
            return
        }

        val webDavCfg = if (state.selectedBackupStorageTarget == BackupStorageTarget.BYO_WEBDAV) {
            buildWebDavConfigOrNull(state)
        } else {
            null
        }
        pendingPinChangeCurrentPin = cur
        pendingPinChangeNewPin = next
        pendingPinChangeInProgress = true

        _uiState.update {
            it.copy(
                isUploadingChatBackup = true,
                chatBackupError = null,
                chatBackup = cb.copy(
                    activeSheet = ChatBackupSheet.TRANSFER_PROGRESS,
                    transferDirection = BackupTransferDirection.UPLOAD,
                    transferPercent = 4,
                    transferStageLabel = "Verifying current PIN...",
                    transferBytesCurrent = 0L,
                    transferBytesTotal = 1L
                )
            )
        }
        activeTransferJob?.cancel()
        activeTransferJob = viewModelScope.launch {
            val outcome = chatBackupRepository.changeBackupPinWithVerification(
                context = context,
                currentPin6 = cur,
                newPin6 = next,
                hasCloudBackup = true,
                targetProvider = state.selectedBackupStorageTarget,
                driveAccessToken = driveAccessToken,
                localExportUri = localExportUri,
                webDavOverride = webDavCfg,
                onProgress = { stage, curBytes, totBytes, pct ->
                    _uiState.update {
                        it.copy(
                            chatBackup = it.chatBackup.copy(
                                transferStageLabel = stage,
                                transferBytesCurrent = curBytes,
                                transferBytesTotal = totBytes,
                                transferPercent = pct
                            )
                        )
                    }
                }
            )
            when (outcome) {
                is ChatBackupUploadOutcome.Success -> {
                    val vaultSync = if (hasRecoveryVault) {
                        accountRepository.rotateBackupVaultPinIfConfigured(context, cur, next)
                    } else {
                        AccountRepository.VaultPinSyncResult.NotConfigured
                    }
                    val (updatedVaultStatus, summaryMsg) = when (vaultSync) {
                        is AccountRepository.VaultPinSyncResult.Synced ->
                            vaultSync.status to "Unified 6-digit PIN updated across Chat Backup & Recovery Vault."
                        is AccountRepository.VaultPinSyncResult.NotConfigured,
                        is AccountRepository.VaultPinSyncResult.Shredded ->
                            _uiState.value.backupVaultStatus to "Chat Backup 6-digit PIN updated without re-uploading backup."
                        is AccountRepository.VaultPinSyncResult.DuressTriggered -> {
                            refreshBackupVaultStatus(context)
                            refreshChatBackupStatus(context)
                            _uiState.value.backupVaultStatus to "Chat Backup PIN updated; decoy state triggered on Vault."
                        }
                        is AccountRepository.VaultPinSyncResult.MismatchedOrFailed -> {
                            refreshBackupVaultStatus(context)
                            refreshChatBackupStatus(context)
                            _uiState.value.backupVaultStatus to
                                "Chat Backup PIN updated cleanly, but Recovery Vault kept its existing PIN (${vaultSync.message})."
                        }
                    }
                    pendingPinChangeCurrentPin = null
                    pendingPinChangeNewPin = null
                    pendingPinChangeInProgress = false
                    pendingUploadPin = next
                    _uiState.update {
                        it.copy(
                            isUploadingChatBackup = false,
                            chatBackupStatus = outcome.status,
                            backupVaultStatus = updatedVaultStatus,
                            isCustodySplitArmedLocally = chatBackupRepository.isZeroFrictionCustodyArmed(context),
                            isDriveConnected = chatBackupRepository.isDriveConnected(context),
                            driveMaskedEmailHint = chatBackupRepository.getDriveMaskedEmailHint(context)
                                ?: outcome.status.maskedDriveEmail,
                            backupAttention = chatBackupRepository.getBackupAttention(context),
                            chatBackupError = null,
                            feedbackMessage = summaryMsg,
                            chatBackup = it.chatBackup.copy(
                                activeSheet = ChatBackupSheet.NONE,
                                unifiedPinSavedLocally = true,
                                currentPinInput = "",
                                newPinInput = "",
                                confirmNewPinInput = ""
                            )
                        )
                    }
                }
                is ChatBackupUploadOutcome.DriveConsentRequired -> {
                    _uiState.update {
                        it.copy(
                            isUploadingChatBackup = false,
                            pendingDriveUploadAfterConsent = true,
                            pendingDriveConsentIntent = outcome.pendingIntent,
                            chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.NONE)
                        )
                    }
                }
                is ChatBackupUploadOutcome.LocalFileDestinationRequired -> {
                    _uiState.update {
                        it.copy(
                            isUploadingChatBackup = false,
                            pendingLocalExportFilename = outcome.suggestedFilename,
                            chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.NONE)
                        )
                    }
                }
                is ChatBackupUploadOutcome.WebDavConfigRequired -> {
                    pendingPinChangeCurrentPin = null
                    pendingPinChangeNewPin = null
                    pendingPinChangeInProgress = false
                    val msg = outcome.reason ?: "Enter HTTPS WebDAV credentials first."
                    _uiState.update {
                        it.copy(
                            isUploadingChatBackup = false,
                            chatBackupError = msg,
                            feedbackMessage = msg,
                            chatBackup = it.chatBackup.copy(
                                activeSheet = ChatBackupSheet.NONE,
                                viewMode = ChatBackupViewMode.SETTINGS
                            )
                        )
                    }
                }
                is ChatBackupUploadOutcome.Failure -> {
                    pendingPinChangeCurrentPin = null
                    pendingPinChangeNewPin = null
                    pendingPinChangeInProgress = false
                    _uiState.update {
                        it.copy(
                            isUploadingChatBackup = false,
                            chatBackupError = outcome.message,
                            chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.CHANGE_PIN)
                        )
                    }
                }
            }
        }
    }

    fun cancelActiveBackupTransfer() {
        activeTransferJob?.cancel()
        activeTransferJob = null
        pendingUploadPin = null
        pendingActionAfterStorageConnect = null
        pendingPinChangeCurrentPin = null
        pendingPinChangeNewPin = null
        pendingPinChangeInProgress = false
        _uiState.update {
            it.copy(
                isUploadingChatBackup = false,
                isDownloadingChatBackup = false,
                pendingDriveUploadAfterConsent = false,
                pendingDriveRestoreAfterConsent = false,
                feedbackMessage = "Backup transfer cancelled.",
                chatBackup = it.chatBackup.copy(
                    activeSheet = ChatBackupSheet.NONE,
                    transferPercent = 0,
                    transferBytesCurrent = 0L,
                    transferBytesTotal = 0L
                )
            )
        }
    }

    fun setChatBackupDialogVisible(context: Context, show: Boolean) {
        if (show) {
            openChatBackupScreen(context)
        } else {
            dismissChatBackupSheet()
            _uiState.update { it.copy(showChatBackupDialog = false) }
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
                val accountId = SessionManager.getInstance(context).getAccountId()
                val localHint = chatBackupRepository.getDriveMaskedEmailHint(context)
                val alignRemoteTarget = ChatBackupFormatters.hasActiveCloudBackup(res.data) &&
                    !BackupStoragePreferences.hasExplicitTargetSelection(context, accountId)
                _uiState.update {
                    val effectiveTarget = if (alignRemoteTarget) {
                        BackupStorageTarget.fromWire(res.data.storageProvider)
                    } else {
                        it.selectedBackupStorageTarget
                    }
                    it.copy(
                        chatBackupStatus = res.data,
                        selectedBackupStorageTarget = effectiveTarget,
                        driveMaskedEmailHint = localHint ?: res.data.maskedDriveEmail ?: it.driveMaskedEmailHint,
                        isCustodySplitArmedLocally = chatBackupRepository.isZeroFrictionCustodyArmed(context),
                        isDuressPinConfigured = res.data.duressConfigured || DuressSecurityManager.hasDuressPinConfiguredLocally(context)
                    )
                }
            }
        }
    }

    fun selectBackupStorageTarget(context: Context, target: BackupStorageTarget) {
        val accountId = SessionManager.getInstance(context).getAccountId().orEmpty()
        if (accountId.isNotBlank()) {
            BackupStoragePreferences.saveSelectedTarget(context, accountId, target)
            PrekeyReplenishmentManager.rescheduleBackgroundJobs(context)
        }
        _uiState.update {
            it.copy(
                selectedBackupStorageTarget = target,
                chatBackupError = null
            )
        }
        refreshLocalBackupEstimate(context)
    }

    fun onWebDavUrlChanged(v: String) {
        _uiState.update { it.copy(webDavUrlInput = v, chatBackupError = null) }
    }

    fun onWebDavUsernameChanged(v: String) {
        _uiState.update { it.copy(webDavUsernameInput = v, chatBackupError = null) }
    }

    fun onWebDavPasswordChanged(v: String) {
        _uiState.update { it.copy(webDavPasswordInput = v, chatBackupError = null) }
    }

    private fun buildWebDavConfigOrNull(state: SettingsUiState): BackupStoragePreferences.WebDavConfig? {
        val url = state.webDavUrlInput.trim()
        val user = state.webDavUsernameInput.trim()
        val pass = state.webDavPasswordInput
        if (url.isEmpty() || user.isEmpty() || pass.isEmpty()) return null
        return BackupStoragePreferences.WebDavConfig(serverUrl = url, username = user, appPassword = pass)
    }

    fun connectGoogleDrive(context: Context, switchAccount: Boolean = false) {
        val state = _uiState.value
        if (state.isConnectingGoogleDrive || state.isDemoMode) return
        val resumeRestore = switchAccount && state.chatRestorePinInput.length == 6
        val resumeAction = if (!switchAccount && !resumeRestore) pendingActionAfterStorageConnect else null
        _uiState.update {
            it.copy(
                isConnectingGoogleDrive = true,
                chatBackupError = null,
                chatBackup = if (it.chatBackup.activeSheet == ChatBackupSheet.NOT_CONNECTED_ERROR) {
                    it.chatBackup.copy(activeSheet = ChatBackupSheet.NONE)
                } else {
                    it.chatBackup
                }
            )
        }
        viewModelScope.launch {
            when (val auth = GoogleDriveAuthManager.authorizeDriveAppData(context, forceAccountPicker = switchAccount)) {
                is GoogleDriveAuthManager.DriveAuthOutcome.Authorized -> {
                    pendingActionAfterStorageConnect = null
                    val accountId = SessionManager.getInstance(context).getAccountId().orEmpty()
                    if (accountId.isNotBlank()) {
                        BackupStoragePreferences.markDriveConnected(context, accountId, true)
                        BackupStoragePreferences.saveSelectedTarget(context, accountId, BackupStorageTarget.GOOGLE_DRIVE_APPDATA)
                        BackupStoragePreferences.clearBackupAttention(context)
                        PrekeyReplenishmentManager.rescheduleBackgroundJobs(context)
                    }
                    val maskedHint = chatBackupRepository.refreshDriveMaskedEmailHint(context, auth.accessToken)
                    _uiState.update {
                        it.copy(
                            isConnectingGoogleDrive = false,
                            isDriveConnected = true,
                            driveMaskedEmailHint = maskedHint ?: it.driveMaskedEmailHint,
                            backupAttention = null,
                            showDriveAccountMismatchSwitch = false,
                            selectedBackupStorageTarget = BackupStorageTarget.GOOGLE_DRIVE_APPDATA,
                            feedbackMessage = "Google Drive App Folder connected.",
                            chatBackup = if (it.chatBackup.activeSheet == ChatBackupSheet.STORAGE_PICKER) {
                                it.chatBackup.copy(activeSheet = ChatBackupSheet.NONE)
                            } else {
                                it.chatBackup
                            }
                        )
                    }
                    when {
                        resumeRestore -> downloadAndDecryptChats(context, driveAccessToken = auth.accessToken)
                        resumeAction == PendingBackupAction.UPLOAD -> onChatBackupUploadTapped(context)
                        resumeAction == PendingBackupAction.RESTORE -> onChatBackupRestoreTapped()
                    }
                }
                is GoogleDriveAuthManager.DriveAuthOutcome.ResolutionRequired -> {
                    _uiState.update {
                        it.copy(
                            isConnectingGoogleDrive = false,
                            pendingDriveRestoreAfterConsent = resumeRestore || it.pendingDriveRestoreAfterConsent,
                            pendingDriveConsentIntent = auth.pendingIntent
                        )
                    }
                }
                is GoogleDriveAuthManager.DriveAuthOutcome.Unavailable -> {
                    pendingActionAfterStorageConnect = null
                    _uiState.update {
                        it.copy(
                            isConnectingGoogleDrive = false,
                            chatBackupError = auth.reason
                        )
                    }
                }
            }
        }
    }

    fun disconnectGoogleDrive(context: Context) {
        if (_uiState.value.isDemoMode) return
        viewModelScope.launch {
            chatBackupRepository.disconnectGoogleDrive(context)
            _uiState.update {
                it.copy(
                    isDriveConnected = false,
                    driveMaskedEmailHint = null,
                    backupAttention = chatBackupRepository.getBackupAttention(context),
                    feedbackMessage = "Google Drive disconnected from this phone."
                )
            }
        }
    }

    fun consumePendingDriveConsent() {
        _uiState.update { it.copy(pendingDriveConsentIntent = null) }
    }

    fun consumePendingLocalExport() {
        _uiState.update { it.copy(pendingLocalExportFilename = null) }
    }

    fun consumePendingLocalRestorePicker() {
        _uiState.update { it.copy(pendingLocalRestorePicker = false) }
    }

    fun onGoogleDriveConsentActivityResult(context: Context, resultCode: Int, data: Intent?) {
        val resumeUpload = _uiState.value.pendingDriveUploadAfterConsent
        val resumeRestore = _uiState.value.pendingDriveRestoreAfterConsent
        val resumeBlockedAction = pendingActionAfterStorageConnect
        pendingActionAfterStorageConnect = null
        _uiState.update {
            it.copy(
                pendingDriveConsentIntent = null,
                pendingDriveUploadAfterConsent = false,
                pendingDriveRestoreAfterConsent = false
            )
        }
        if (resultCode != Activity.RESULT_OK || data == null) {
            pendingUploadPin = null
            _uiState.update {
                it.copy(
                    isUploadingChatBackup = false,
                    isDownloadingChatBackup = false,
                    chatBackupError = "Google Drive authorization cancelled."
                )
            }
            return
        }
        viewModelScope.launch {
            GoogleDriveAuthManager.parseResolutionResult(context, data).fold(
                onSuccess = { token ->
                    val accountId = SessionManager.getInstance(context).getAccountId().orEmpty()
                    if (accountId.isNotBlank()) {
                        BackupStoragePreferences.markDriveConnected(context, accountId, true)
                        BackupStoragePreferences.saveSelectedTarget(context, accountId, BackupStorageTarget.GOOGLE_DRIVE_APPDATA)
                        BackupStoragePreferences.clearBackupAttention(context)
                        PrekeyReplenishmentManager.rescheduleBackgroundJobs(context)
                    }
                    val maskedHint = chatBackupRepository.refreshDriveMaskedEmailHint(context, token)
                    _uiState.update {
                        it.copy(
                            isDriveConnected = true,
                            driveMaskedEmailHint = maskedHint ?: it.driveMaskedEmailHint,
                            backupAttention = null,
                            showDriveAccountMismatchSwitch = false,
                            selectedBackupStorageTarget = BackupStorageTarget.GOOGLE_DRIVE_APPDATA
                        )
                    }
                    when {
                        resumeUpload && pendingPinChangeInProgress -> submitChangeUnifiedPin(context, driveAccessToken = token)
                        resumeUpload -> uploadEncryptedChatsInternal(
                            context = context,
                            useZeroFrictionSplitShare = pendingUploadZeroFriction,
                            explicitPin = pendingUploadPin,
                            driveAccessToken = token,
                            localExportUri = null
                        )
                        resumeRestore -> downloadAndDecryptChats(context, driveAccessToken = token)
                        else -> {
                            _uiState.update {
                                it.copy(
                                    feedbackMessage = "Google Drive App Folder connected.",
                                    chatBackup = if (it.chatBackup.activeSheet == ChatBackupSheet.STORAGE_PICKER) {
                                        it.chatBackup.copy(activeSheet = ChatBackupSheet.NONE)
                                    } else {
                                        it.chatBackup
                                    }
                                )
                            }
                            when (resumeBlockedAction) {
                                PendingBackupAction.UPLOAD -> onChatBackupUploadTapped(context)
                                PendingBackupAction.RESTORE -> onChatBackupRestoreTapped()
                                null -> Unit
                            }
                        }
                    }
                },
                onFailure = { err ->
                    pendingUploadPin = null
                    _uiState.update {
                        it.copy(
                            isUploadingChatBackup = false,
                            isDownloadingChatBackup = false,
                            chatBackupError = err.message ?: "Google Drive authorization failed."
                        )
                    }
                }
            )
        }
    }

    fun onLocalExportUriSelected(context: Context, uri: Uri?) {
        _uiState.update { it.copy(pendingLocalExportFilename = null) }
        if (uri == null) {
            pendingUploadPin = null
            pendingPinChangeCurrentPin = null
            pendingPinChangeNewPin = null
            pendingPinChangeInProgress = false
            _uiState.update { it.copy(isUploadingChatBackup = false) }
            return
        }
        if (pendingPinChangeInProgress) {
            submitChangeUnifiedPin(context, localExportUri = uri)
            return
        }
        uploadEncryptedChatsInternal(
            context = context,
            useZeroFrictionSplitShare = pendingUploadZeroFriction,
            explicitPin = pendingUploadPin,
            driveAccessToken = null,
            localExportUri = uri
        )
    }

    fun onLocalRestoreUriSelected(context: Context, uri: Uri?) {
        _uiState.update { it.copy(pendingLocalRestorePicker = false) }
        if (uri == null) {
            _uiState.update {
                it.copy(
                    isDownloadingChatBackup = false,
                    chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.NONE)
                )
            }
            return
        }
        downloadAndDecryptChats(context, localFileUri = uri)
    }

    fun uploadEncryptedChats(context: Context, useZeroFrictionSplitShare: Boolean) {
        uploadEncryptedChatsInternal(
            context = context,
            useZeroFrictionSplitShare = useZeroFrictionSplitShare,
            explicitPin = null,
            driveAccessToken = null,
            localExportUri = null
        )
    }

    private fun uploadEncryptedChatsInternal(
        context: Context,
        useZeroFrictionSplitShare: Boolean,
        explicitPin: String?,
        driveAccessToken: String?,
        localExportUri: Uri?
    ) {
        val state = _uiState.value
        if (state.isUploadingChatBackup || state.isDownloadingChatBackup) return

        val pinToUse: String? = if (useZeroFrictionSplitShare && state.isCustodySplitArmedLocally) {
            null
        } else if (explicitPin != null) {
            explicitPin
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
                    feedbackMessage = "Encrypted chats backed up via Split-Share Custody (demo).",
                    chatBackup = it.chatBackup.copy(
                        activeSheet = ChatBackupSheet.NONE,
                        viewMode = ChatBackupViewMode.HUB,
                        unifiedPinSavedLocally = true
                    )
                )
            }
            return
        }

        pendingUploadPin = pinToUse
        pendingUploadZeroFriction = useZeroFrictionSplitShare
        val webDavCfg = if (state.selectedBackupStorageTarget == BackupStorageTarget.BYO_WEBDAV) {
            buildWebDavConfigOrNull(state)
        } else {
            null
        }
        _uiState.update {
            it.copy(
                isUploadingChatBackup = true,
                chatBackupError = null,
                chatBackup = it.chatBackup.copy(
                    activeSheet = ChatBackupSheet.TRANSFER_PROGRESS,
                    transferDirection = BackupTransferDirection.UPLOAD,
                    transferPercent = 0,
                    transferStageLabel = "Encrypting & uploading chats...",
                    transferBytesCurrent = 0L,
                    transferBytesTotal = it.chatBackup.estimatedPayloadBytes
                )
            )
        }
        activeTransferJob?.cancel()
        activeTransferJob = viewModelScope.launch {
            when (
                val outcome = chatBackupRepository.armCustodyAndUploadEncryptedChatsWithTarget(
                    context = context,
                    pin6 = pinToUse,
                    targetProvider = state.selectedBackupStorageTarget,
                    driveAccessToken = driveAccessToken,
                    localExportUri = localExportUri,
                    webDavOverride = webDavCfg,
                    onProgress = { stage, curBytes, totBytes, pct ->
                        _uiState.update {
                            it.copy(
                                chatBackup = it.chatBackup.copy(
                                    transferStageLabel = stage,
                                    transferBytesCurrent = curBytes,
                                    transferBytesTotal = totBytes,
                                    transferPercent = pct
                                )
                            )
                        }
                    }
                )
            ) {
                is ChatBackupUploadOutcome.Success -> {
                    pendingUploadPin = null
                    _uiState.update {
                        it.copy(
                            isUploadingChatBackup = false,
                            chatBackupStatus = outcome.status,
                            isCustodySplitArmedLocally = chatBackupRepository.isZeroFrictionCustodyArmed(context),
                            isDriveConnected = chatBackupRepository.isDriveConnected(context),
                            driveMaskedEmailHint = chatBackupRepository.getDriveMaskedEmailHint(context)
                                ?: outcome.status.maskedDriveEmail,
                            backupAttention = chatBackupRepository.getBackupAttention(context),
                            chatBackupPinInput = "",
                            confirmChatBackupPinInput = "",
                            chatBackupError = null,
                            feedbackMessage = "Encrypted backup saved (${outcome.status.conversationCount} chats, ${outcome.status.messageCount} msgs).",
                            chatBackup = it.chatBackup.copy(
                                activeSheet = ChatBackupSheet.NONE,
                                viewMode = ChatBackupViewMode.HUB,
                                unifiedPinSavedLocally = true
                            )
                        )
                    }
                }
                is ChatBackupUploadOutcome.DriveConsentRequired -> {
                    _uiState.update {
                        it.copy(
                            isUploadingChatBackup = false,
                            pendingDriveUploadAfterConsent = true,
                            pendingDriveConsentIntent = outcome.pendingIntent,
                            chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.NONE)
                        )
                    }
                }
                is ChatBackupUploadOutcome.LocalFileDestinationRequired -> {
                    _uiState.update {
                        it.copy(
                            isUploadingChatBackup = false,
                            pendingLocalExportFilename = outcome.suggestedFilename,
                            chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.NONE)
                        )
                    }
                }
                is ChatBackupUploadOutcome.WebDavConfigRequired -> {
                    pendingUploadPin = null
                    val msg = outcome.reason ?: "Enter HTTPS WebDAV URL, username, and app password in Backup Settings."
                    _uiState.update {
                        it.copy(
                            isUploadingChatBackup = false,
                            backupAttention = chatBackupRepository.getBackupAttention(context),
                            chatBackupError = msg,
                            feedbackMessage = msg,
                            chatBackup = it.chatBackup.copy(
                                activeSheet = ChatBackupSheet.NONE,
                                viewMode = ChatBackupViewMode.SETTINGS
                            )
                        )
                    }
                }
                is ChatBackupUploadOutcome.Failure -> {
                    pendingUploadPin = null
                    _uiState.update {
                        it.copy(
                            isUploadingChatBackup = false,
                            backupAttention = chatBackupRepository.getBackupAttention(context),
                            chatBackupError = outcome.message,
                            feedbackMessage = outcome.message,
                            chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.NONE)
                        )
                    }
                }
            }
        }
    }

    fun downloadAndDecryptChats(
        context: Context,
        driveAccessToken: String? = null,
        localFileUri: Uri? = null
    ) {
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
                    feedbackMessage = "Decrypted demo chats restored.",
                    chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.NONE)
                )
            }
            return
        }

        val webDavCfg = buildWebDavConfigOrNull(state)
        _uiState.update {
            it.copy(
                isDownloadingChatBackup = true,
                chatBackupError = null,
                showDriveAccountMismatchSwitch = false,
                chatBackup = it.chatBackup.copy(
                    activeSheet = ChatBackupSheet.TRANSFER_PROGRESS,
                    transferDirection = BackupTransferDirection.RESTORE,
                    transferPercent = 0,
                    transferStageLabel = "Downloading & verifying backup...",
                    transferBytesCurrent = 0L,
                    transferBytesTotal = it.chatBackupStatus?.sizeBytes ?: 0L
                )
            )
        }
        activeTransferJob?.cancel()
        activeTransferJob = viewModelScope.launch {
            val result = chatBackupRepository.downloadAndDecryptChatsWithPin(
                context = context,
                pin6 = pin,
                driveAccessToken = driveAccessToken,
                localFileUri = localFileUri,
                webDavOverride = webDavCfg,
                onProgress = { stage, curBytes, totBytes, pct ->
                    _uiState.update {
                        it.copy(
                            chatBackup = it.chatBackup.copy(
                                transferStageLabel = stage,
                                transferBytesCurrent = curBytes,
                                transferBytesTotal = totBytes,
                                transferPercent = pct
                            )
                        )
                    }
                }
            )
            result.onSuccess { outcome ->
                _uiState.update {
                    it.copy(
                        isDownloadingChatBackup = false,
                        chatRestorePinInput = "",
                        showChatBackupDialog = false,
                        showDriveAccountMismatchSwitch = false,
                        showWebDavRestoreInputs = false,
                        isCustodySplitArmedLocally = chatBackupRepository.isZeroFrictionCustodyArmed(context),
                        isDriveConnected = chatBackupRepository.isDriveConnected(context),
                        driveMaskedEmailHint = chatBackupRepository.getDriveMaskedEmailHint(context)
                            ?: it.chatBackupStatus?.maskedDriveEmail,
                        backupAttention = chatBackupRepository.getBackupAttention(context),
                        feedbackMessage = outcome.message,
                        chatBackup = it.chatBackup.copy(
                            activeSheet = ChatBackupSheet.NONE,
                            viewMode = ChatBackupViewMode.HUB,
                            unifiedPinSavedLocally = true
                        )
                    )
                }
                refreshLocalBackupEstimate(context)
                refreshChatBackupStatus(context)
            }.onFailure { err ->
                when (err) {
                    is ChatBackupConsentRequiredException -> {
                        _uiState.update {
                            it.copy(
                                isDownloadingChatBackup = false,
                                pendingDriveRestoreAfterConsent = true,
                                pendingDriveConsentIntent = err.pendingIntent,
                                chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.NONE)
                            )
                        }
                    }
                    is ChatBackupDriveAccountMismatchException -> {
                        _uiState.update {
                            it.copy(
                                isDownloadingChatBackup = false,
                                showDriveAccountMismatchSwitch = true,
                                chatBackupError = err.message,
                                chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.RESTORE_PIN)
                            )
                        }
                    }
                    is ChatBackupLocalFileRequiredException -> {
                        _uiState.update {
                            it.copy(
                                isDownloadingChatBackup = false,
                                pendingLocalRestorePicker = true,
                                chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.NONE)
                            )
                        }
                    }
                    is ChatBackupWebDavCredentialsRequiredException -> {
                        _uiState.update {
                            it.copy(
                                isDownloadingChatBackup = false,
                                showWebDavRestoreInputs = true,
                                selectedBackupStorageTarget = BackupStorageTarget.BYO_WEBDAV,
                                chatBackupError = err.message,
                                feedbackMessage = err.message,
                                chatBackup = it.chatBackup.copy(
                                    activeSheet = ChatBackupSheet.NONE,
                                    viewMode = ChatBackupViewMode.SETTINGS
                                )
                            )
                        }
                    }
                    else -> {
                        val msg = err.message ?: "Failed to decrypt chats with that 6-digit PIN."
                        _uiState.update {
                            it.copy(
                                isDownloadingChatBackup = false,
                                chatBackupError = msg,
                                chatBackup = it.chatBackup.copy(activeSheet = ChatBackupSheet.RESTORE_PIN)
                            )
                        }
                    }
                }
            }
        }
    }

    fun shredCloudChatBackup(context: Context) {
        if (_uiState.value.isShreddingChatBackup) return
        if (_uiState.value.isDemoMode) {
            executeShredCloudChatBackup(context)
            return
        }
        HardwareBiometricUnlocker.verifySensitiveAction(
            context = context,
            title = "Shred Cloud Chat Backup",
            subtitle = "Confirm your biometric or device screen lock to erase backed-up chats",
            onVerified = { executeShredCloudChatBackup(context) },
            onDenied = { reason ->
                _uiState.update {
                    it.copy(
                        chatBackupError = reason,
                        feedbackMessage = reason
                    )
                }
            }
        )
    }

    private fun executeShredCloudChatBackup(context: Context) {
        val fallbackExternalRef = _uiState.value.chatBackupStatus?.externalFileRef
        _uiState.update { it.copy(isShreddingChatBackup = true, chatBackupError = null) }
        viewModelScope.launch {
            when (
                val res = chatBackupRepository.shredCloudChatBackup(
                    context = context,
                    fallbackExternalFileRef = fallbackExternalRef
                )
            ) {
                is NetworkResult.Success -> {
                    PrekeyReplenishmentManager.rescheduleBackgroundJobs(context)
                    _uiState.update {
                        it.copy(
                            isShreddingChatBackup = false,
                            isCustodySplitArmedLocally = false,
                            chatBackupStatus = it.chatBackupStatus?.copy(configured = false, shredded = true),
                            feedbackMessage = res.data.message ?: "Cloud chat backup shredded.",
                            chatBackup = it.chatBackup.copy(
                                activeSheet = ChatBackupSheet.NONE,
                                viewMode = ChatBackupViewMode.HUB,
                                unifiedPinSavedLocally = false
                            )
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
    // Dedicated App Lock Screen & Decoupled Duress Controls
    // =========================================================================

    private fun SettingsUiState.withAppLockSnapshot(context: Context): SettingsUiState {
        val appCtx = context.applicationContext
        return copy(
            isAppLockEnabled = DuressSecurityManager.isAppLockEnabled(appCtx),
            isDuressPinConfigured = DuressSecurityManager.hasDuressPinConfiguredLocally(appCtx),
            isBiometricUnlockEnabled = DuressSecurityManager.isBiometricUnlockEnabled(appCtx),
            isAppLockDeviceAuthAvailable = HardwareBiometricUnlocker.isDeviceAuthAvailable(appCtx),
            hasLegacyExtendedAppLockPin = DuressSecurityManager.hasLegacyExtendedPinLength(appCtx),
            appLockTimeout = DuressSecurityManager.getAppLockTimeout(appCtx)
        )
    }

    fun refreshAppLockState(context: Context) {
        _uiState.update { it.withAppLockSnapshot(context) }
    }

    fun openAppLockScreen(
        context: Context,
        returnDestination: SettingsDestination = SettingsDestination.HOME
    ) {
        _uiState.update {
            it.withAppLockSnapshot(context).copy(
                currentDestination = SettingsDestination.APP_LOCK,
                appLockReturnDestination = returnDestination,
                showDuressDialog = false,
                appLockSheetMode = AppLockSheetMode.NONE,
                pendingAppLockTimeout = null,
                currentAppLockPinInput = "",
                appLockPinInput = "",
                confirmAppLockPinInput = "",
                duressPinInput = "",
                confirmDuressPinInput = "",
                duressError = null
            )
        }
    }

    fun navigateBackFromAppLock() {
        _uiState.update {
            it.copy(
                currentDestination = it.appLockReturnDestination,
                showDuressDialog = false,
                appLockSheetMode = AppLockSheetMode.NONE,
                pendingAppLockTimeout = null,
                currentAppLockPinInput = "",
                appLockPinInput = "",
                confirmAppLockPinInput = "",
                duressPinInput = "",
                confirmDuressPinInput = "",
                duressError = null
            )
        }
    }

    fun openAppLockModal(
        mode: AppLockSheetMode,
        pendingTimeout: DuressSecurityManager.AppLockTimeout? = null
    ) {
        _uiState.update {
            it.copy(
                showDuressDialog = true,
                appLockSheetMode = mode,
                pendingAppLockTimeout = pendingTimeout,
                currentAppLockPinInput = "",
                appLockPinInput = "",
                confirmAppLockPinInput = "",
                duressPinInput = "",
                confirmDuressPinInput = "",
                duressError = null
            )
        }
    }

    fun onAppLockMasterToggle(wantEnabled: Boolean) {
        if (wantEnabled) {
            openAppLockModal(AppLockSheetMode.SET_PIN)
        } else {
            openAppLockModal(AppLockSheetMode.DISABLE_LOCK)
        }
    }

    fun toggleBiometricUnlock(context: Context, enabled: Boolean) {
        val state = _uiState.value
        if (!state.isAppLockEnabled || state.isSavingDuressSettings) return
        val appCtx = context.applicationContext
        if (!enabled) {
            DuressSecurityManager.setBiometricUnlockEnabled(appCtx, false)
            _uiState.update {
                it.copy(
                    isBiometricUnlockEnabled = false,
                    duressError = null,
                    feedbackMessage = "Biometric unlock disabled (PIN-only)."
                )
            }
            return
        }
        if (!HardwareBiometricUnlocker.isDeviceAuthAvailable(appCtx)) {
            _uiState.update {
                it.copy(
                    isAppLockDeviceAuthAvailable = false,
                    feedbackMessage = "Enroll a fingerprint or screen lock in Android Settings first."
                )
            }
            return
        }
        if (state.isDemoMode) {
            DuressSecurityManager.setBiometricUnlockEnabled(appCtx, true)
            _uiState.update {
                it.copy(
                    isBiometricUnlockEnabled = true,
                    isAppLockDeviceAuthAvailable = true,
                    duressError = null,
                    feedbackMessage = "Biometric unlock enabled."
                )
            }
            return
        }
        HardwareBiometricUnlocker.verifySensitiveAction(
            context = context,
            title = "Enable Biometric Unlock",
            subtitle = "Confirm your biometric or device screen lock to unlock Lithoq with biometrics",
            onVerified = {
                DuressSecurityManager.setBiometricUnlockEnabled(appCtx, true)
                _uiState.update {
                    it.copy(
                        isBiometricUnlockEnabled = true,
                        isAppLockDeviceAuthAvailable = true,
                        duressError = null,
                        feedbackMessage = "Biometric unlock enabled."
                    )
                }
            },
            onDenied = { reason ->
                _uiState.update { it.copy(feedbackMessage = reason) }
            }
        )
    }

    fun setDuressDialogVisible(show: Boolean) {
        if (show) {
            _uiState.update {
                it.copy(
                    showDuressDialog = true,
                    currentAppLockPinInput = "",
                    duressError = null
                )
            }
        } else {
            _uiState.update {
                it.copy(
                    showDuressDialog = false,
                    appLockSheetMode = AppLockSheetMode.NONE,
                    pendingAppLockTimeout = null,
                    currentAppLockPinInput = "",
                    appLockPinInput = "",
                    confirmAppLockPinInput = "",
                    duressPinInput = "",
                    confirmDuressPinInput = "",
                    duressError = null
                )
            }
        }
    }

    fun onCurrentAppLockPinChanged(v: String) {
        _uiState.update { it.copy(currentAppLockPinInput = v.filter(Char::isDigit).take(8), duressError = null) }
    }

    fun onConfirmAppLockPinChanged(v: String) {
        _uiState.update { it.copy(confirmAppLockPinInput = v.filter(Char::isDigit).take(6), duressError = null) }
    }

    fun selectAppLockTimeout(context: Context, timeout: DuressSecurityManager.AppLockTimeout) {
        val state = _uiState.value
        if (state.appLockTimeout == timeout || state.isSavingDuressSettings) return
        val looseningTimeout = state.isAppLockEnabled && timeout.durationMs > state.appLockTimeout.durationMs
        if (looseningTimeout) {
            if (!state.showDuressDialog && state.currentAppLockPinInput.isBlank()) {
                openAppLockModal(AppLockSheetMode.EXTEND_TIMEOUT, pendingTimeout = timeout)
                return
            }
            val currentPinValid = DuressSecurityManager.verifyCurrentAppLockPin(
                context,
                state.currentAppLockPinInput
            )
            val precheckError = DuressSecurityManager.validateSecurityMutationPrecheck(
                appLockCurrentlyEnabled = true,
                currentPinValid = currentPinValid,
                remainingLockoutMs = DuressSecurityManager.getRemainingLockoutMs(context)
            )
            if (precheckError != null) {
                _uiState.update { it.copy(duressError = precheckError) }
                return
            }
            if (!state.isDemoMode && HardwareBiometricUnlocker.isDeviceAuthAvailable(context)) {
                HardwareBiometricUnlocker.verifySensitiveAction(
                    context = context,
                    title = "Change Auto-Lock Timeout",
                    subtitle = "Confirm your biometric or device screen lock to extend auto-lock delay",
                    onVerified = {
                        DuressSecurityManager.setAppLockTimeout(context, timeout)
                        _uiState.update {
                            it.copy(
                                appLockTimeout = timeout,
                                pendingAppLockTimeout = null,
                                duressError = null
                            )
                        }
                    },
                    onDenied = { reason ->
                        _uiState.update { it.copy(duressError = reason) }
                    }
                )
                return
            }
        }
        DuressSecurityManager.setAppLockTimeout(context, timeout)
        _uiState.update {
            it.copy(
                appLockTimeout = timeout,
                pendingAppLockTimeout = null,
                duressError = null
            )
        }
    }

    fun onAppLockPinChanged(v: String) {
        _uiState.update { it.copy(appLockPinInput = v.filter(Char::isDigit).take(6), duressError = null) }
    }

    fun onDuressPinChanged(v: String) {
        _uiState.update { it.copy(duressPinInput = v.filter(Char::isDigit).take(6), duressError = null) }
    }

    fun onConfirmDuressPinChanged(v: String) {
        _uiState.update { it.copy(confirmDuressPinInput = v.filter(Char::isDigit).take(6), duressError = null) }
    }

    fun clearAppLockErrorOnCooldownExpired() {
        _uiState.update { state ->
            if (state.duressError?.startsWith("Too many wrong PIN") == true) {
                state.copy(duressError = null)
            } else {
                state
            }
        }
    }

    fun submitEnableAppLockPin(context: Context) {
        val state = _uiState.value
        if (state.isSavingDuressSettings) return
        val pin1 = state.appLockPinInput.trim()
        val pin2 = state.confirmAppLockPinInput.trim()
        if (!DuressSecurityManager.isValidNewPin(pin1)) {
            _uiState.update { it.copy(duressError = "Enter a 6-digit App Lock PIN.") }
            return
        }
        if (pin1 != pin2) {
            _uiState.update { it.copy(duressError = "App Lock PIN confirmation does not match.") }
            return
        }
        executeConfigureLockOrDuress(
            context = context,
            appLock = pin1,
            duress = null,
            successMessage = "6-digit App Lock enabled."
        )
    }

    fun submitChangeAppLockPin(context: Context) {
        val state = _uiState.value
        if (state.isSavingDuressSettings) return
        val nextPin = state.appLockPinInput.trim()
        val confirmPin = state.confirmAppLockPinInput.trim()
        if (!DuressSecurityManager.isValidNewPin(nextPin)) {
            _uiState.update { it.copy(duressError = "New App Lock PIN must be strictly 6 digits.") }
            return
        }
        if (nextPin != confirmPin) {
            _uiState.update { it.copy(duressError = "New PIN confirmation does not match.") }
            return
        }
        if (state.isAppLockEnabled && nextPin == state.currentAppLockPinInput.trim()) {
            _uiState.update { it.copy(duressError = "Choose a new 6-digit PIN different from your current PIN.") }
            return
        }
        verifyCurrentPinAndOptionallyBiometric(
            context = context,
            requireCurrentPin = state.isAppLockEnabled,
            biometricTitle = "Change App Lock PIN",
            biometricSubtitle = "Confirm your biometric or device screen lock to update your PIN"
        ) {
            executeConfigureLockOrDuress(
                context = context,
                appLock = nextPin,
                duress = null,
                successMessage = "6-digit App Lock PIN updated."
            )
        }
    }

    fun submitExtendAppLockTimeout(context: Context) {
        val state = _uiState.value
        if (state.isSavingDuressSettings) return
        val targetTimeout = state.pendingAppLockTimeout ?: run {
            setDuressDialogVisible(false)
            return
        }
        verifyCurrentPinAndOptionallyBiometric(
            context = context,
            requireCurrentPin = state.isAppLockEnabled,
            biometricTitle = "Change Auto-Lock Timeout",
            biometricSubtitle = "Confirm your biometric or device screen lock to extend auto-lock delay"
        ) {
            DuressSecurityManager.setAppLockTimeout(context, targetTimeout)
            _uiState.update {
                it.withAppLockSnapshot(context).copy(
                    showDuressDialog = false,
                    appLockSheetMode = AppLockSheetMode.NONE,
                    pendingAppLockTimeout = null,
                    currentAppLockPinInput = "",
                    appLockPinInput = "",
                    confirmAppLockPinInput = "",
                    duressPinInput = "",
                    confirmDuressPinInput = "",
                    duressError = null,
                    feedbackMessage = "Auto-lock delay updated to ${targetTimeout.label}."
                )
            }
        }
    }

    fun submitDisableAppLockOnly(context: Context) {
        val state = _uiState.value
        if (state.isSavingDuressSettings) return
        verifyCurrentPinAndOptionallyBiometric(
            context = context,
            requireCurrentPin = state.isAppLockEnabled,
            biometricTitle = "Turn Off App Lock",
            biometricSubtitle = "Confirm your biometric or device screen lock to disable App Lock"
        ) {
            executeClearLockOrDuress(
                context = context,
                clearAppLock = true,
                clearDuress = false,
                successMessage = if (DuressSecurityManager.hasDuressPinConfiguredLocally(context)) {
                    "App Lock disabled (Emergency Duress PIN kept dormant)."
                } else {
                    "App Lock disabled."
                }
            )
        }
    }

    fun submitSetOrChangeDuressPin(context: Context) {
        val state = _uiState.value
        if (state.isSavingDuressSettings) return
        if (!state.isAppLockEnabled) {
            _uiState.update { it.copy(duressError = "Enable App Lock first before setting an Emergency Duress PIN.") }
            return
        }
        val duress1 = state.duressPinInput.trim()
        val duress2 = state.confirmDuressPinInput.trim()
        if (!DuressSecurityManager.isValidNewPin(duress1)) {
            _uiState.update { it.copy(duressError = "Duress PIN must be strictly 6 digits.") }
            return
        }
        if (duress1 != duress2) {
            _uiState.update { it.copy(duressError = "Duress PIN confirmation does not match.") }
            return
        }
        val isUpdatingExisting = state.isDuressPinConfigured
        verifyCurrentPinAndOptionallyBiometric(
            context = context,
            requireCurrentPin = true,
            biometricTitle = if (isUpdatingExisting) "Update Emergency Duress PIN" else "Set Emergency Duress PIN",
            biometricSubtitle = "Confirm your biometric or device screen lock to configure Duress PIN"
        ) {
            executeConfigureLockOrDuress(
                context = context,
                appLock = null,
                duress = duress1,
                successMessage = "6-digit Duress PIN armed; biometric unlock turned off for coercion protection."
            )
        }
    }

    fun submitRemoveDuressPinOnly(context: Context) {
        val state = _uiState.value
        if (state.isSavingDuressSettings) return
        verifyCurrentPinAndOptionallyBiometric(
            context = context,
            requireCurrentPin = state.isAppLockEnabled,
            biometricTitle = "Remove Emergency Duress PIN",
            biometricSubtitle = "Confirm your biometric or device screen lock to clear only your Duress PIN"
        ) {
            executeClearLockOrDuress(
                context = context,
                clearAppLock = false,
                clearDuress = true,
                successMessage = "Emergency Duress PIN removed; App Lock remains active."
            )
        }
    }

    private fun verifyCurrentPinAndOptionallyBiometric(
        context: Context,
        requireCurrentPin: Boolean,
        biometricTitle: String,
        biometricSubtitle: String,
        onVerified: () -> Unit
    ) {
        val state = _uiState.value
        val currentPinValid = if (requireCurrentPin) {
            DuressSecurityManager.verifyCurrentAppLockPin(context, state.currentAppLockPinInput)
        } else {
            true
        }
        val precheckError = DuressSecurityManager.validateSecurityMutationPrecheck(
            appLockCurrentlyEnabled = requireCurrentPin,
            currentPinValid = currentPinValid,
            remainingLockoutMs = DuressSecurityManager.getRemainingLockoutMs(context)
        )
        if (precheckError != null) {
            _uiState.update { it.copy(duressError = precheckError) }
            return
        }
        if (!state.isDemoMode && HardwareBiometricUnlocker.isDeviceAuthAvailable(context)) {
            HardwareBiometricUnlocker.verifySensitiveAction(
                context = context,
                title = biometricTitle,
                subtitle = biometricSubtitle,
                onVerified = onVerified,
                onDenied = { reason ->
                    _uiState.update { it.copy(duressError = reason) }
                }
            )
        } else {
            onVerified()
        }
    }

    private fun executeConfigureLockOrDuress(
        context: Context,
        appLock: String?,
        duress: String?,
        successMessage: String
    ) {
        _uiState.update { it.copy(isSavingDuressSettings = true, duressError = null) }
        viewModelScope.launch {
            val res = chatBackupRepository.configureAppLockAndDuressPin(context, appLock, duress)
            when (res) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.withAppLockSnapshot(context).copy(
                            isSavingDuressSettings = false,
                            showDuressDialog = false,
                            appLockSheetMode = AppLockSheetMode.NONE,
                            pendingAppLockTimeout = null,
                            currentAppLockPinInput = "",
                            appLockPinInput = "",
                            confirmAppLockPinInput = "",
                            duressPinInput = "",
                            confirmDuressPinInput = "",
                            feedbackMessage = successMessage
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

    private fun executeClearLockOrDuress(
        context: Context,
        clearAppLock: Boolean,
        clearDuress: Boolean,
        successMessage: String
    ) {
        _uiState.update { it.copy(isSavingDuressSettings = true, duressError = null) }
        viewModelScope.launch {
            val res = chatBackupRepository.clearDuressAndAppLock(
                context = context,
                clearAppLock = clearAppLock,
                clearDuress = clearDuress
            )
            when (res) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.withAppLockSnapshot(context).copy(
                            isSavingDuressSettings = false,
                            showDuressDialog = false,
                            appLockSheetMode = AppLockSheetMode.NONE,
                            pendingAppLockTimeout = null,
                            currentAppLockPinInput = "",
                            appLockPinInput = "",
                            confirmAppLockPinInput = "",
                            duressPinInput = "",
                            confirmDuressPinInput = "",
                            feedbackMessage = successMessage
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.withAppLockSnapshot(context).copy(
                            isSavingDuressSettings = false,
                            duressError = res.message
                        )
                    }
                }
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
                simBindingPinInput = "",
                isSimBindingPinVisible = false,
                simBindingError = null
            )
        }
        if (show) {
            refreshSimBindingStatus(context)
        }
    }

    fun onSimBindingPinChanged(v: String) {
        _uiState.update {
            it.copy(
                simBindingPinInput = v.filter(Char::isDigit).take(8),
                simBindingError = null
            )
        }
    }

    fun toggleSimBindingPinVisibility() {
        _uiState.update { it.copy(isSimBindingPinVisible = !it.isSimBindingPinVisible) }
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
        val state = _uiState.value
        if (state.isUpdatingSimBinding) return
        val appCtx = context.applicationContext
        val enteredPin = state.simBindingPinInput.trim()

        accountRepository.verifyBiometricAndSovereignPin(
            context = context,
            scope = viewModelScope,
            title = "Verify or Rebind SIM",
            subtitle = "Confirm your biometric and Sovereign PIN to update hardware SIM binding",
            enteredPin = enteredPin,
            bypassBiometricIfDemo = state.isDemoMode,
            onVerified = {
                _uiState.update {
                    it.copy(
                        simBindingPinInput = "",
                        isSimBindingPinVisible = false,
                        simBindingError = null
                    )
                }
                if (state.isDemoMode) {
                    refreshSimBindingStatus(appCtx)
                    _uiState.update { it.copy(feedbackMessage = "SIM Shield verified (demo mode)") }
                } else {
                    executeVerifyOrBindCurrentSim(appCtx)
                }
            },
            onError = { reason ->
                _uiState.update { it.copy(simBindingError = reason) }
            }
        )
    }

    private fun executeVerifyOrBindCurrentSim(appCtx: Context) {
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

    private fun startObservingPrivacyState(context: Context) {
        if (isObservingPrivacy) return
        isObservingPrivacy = true
        val appCtx = context.applicationContext
        viewModelScope.launch {
            SessionManager.getInstance(appCtx).privacyDiscoveryFlow.collect { snap ->
                _uiState.update {
                    it.copy(
                        phoneDiscoveryEnabled = snap.phoneDiscoveryEnabled,
                        chatPinSet = snap.chatPinSet,
                        chatPinRequired = snap.chatPinRequired
                    )
                }
            }
        }
    }

    fun setPrivacyDiscoverySheetVisible(show: Boolean) {
        _uiState.update { it.copy(showPrivacyDiscoverySheet = show) }
    }

    fun setChatPinSetupSheetVisible(show: Boolean) {
        _uiState.update { it.copy(showChatPinSetupSheet = show, chatPinError = null) }
    }

    fun togglePhoneDiscovery(context: Context, enabled: Boolean) {
        updateDiscoveryPrivacy(context, phoneDiscoveryEnabled = enabled, chatPinRequired = null)
    }

    fun toggleChatPinRequired(context: Context, required: Boolean) {
        updateDiscoveryPrivacy(context, phoneDiscoveryEnabled = null, chatPinRequired = required)
    }

    private fun updateDiscoveryPrivacy(
        context: Context,
        phoneDiscoveryEnabled: Boolean?,
        chatPinRequired: Boolean?
    ) {
        val state = _uiState.value
        if (state.isSavingPrivacyDiscovery) return

        if (state.isDemoMode) {
            val snap = SessionManager.getInstance(context).getPrivacyDiscoverySnapshot()
            SessionManager.getInstance(context).savePrivacyDiscovery(
                phoneDiscoveryEnabled = phoneDiscoveryEnabled ?: snap.phoneDiscoveryEnabled,
                chatPinSet = snap.chatPinSet,
                chatPinRequired = chatPinRequired ?: snap.chatPinRequired,
                qrInviteToken = snap.qrInviteToken,
                qrAutoExpireHours = snap.qrAutoExpireHours,
                qrExpiresAt = snap.qrExpiresAt
            )
            return
        }

        _uiState.update { it.copy(isSavingPrivacyDiscovery = true) }
        viewModelScope.launch {
            when (
                val res = accountRepository.updatePrivacyDiscovery(
                    context = context,
                    phoneDiscoveryEnabled = phoneDiscoveryEnabled,
                    chatPinRequired = chatPinRequired
                )
            ) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isSavingPrivacyDiscovery = false,
                            feedbackMessage = "Privacy setting updated"
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isSavingPrivacyDiscovery = false,
                            feedbackMessage = res.message
                        )
                    }
                }
            }
        }
    }

    fun submitChatPin(context: Context, oldPin: String?, newPin: String) {
        val state = _uiState.value
        if (state.isSavingChatPin) return
        val cleanNew = newPin.trim()

        if (state.isDemoMode) {
            val snap = SessionManager.getInstance(context).getPrivacyDiscoverySnapshot()
            SessionManager.getInstance(context).savePrivacyDiscovery(
                phoneDiscoveryEnabled = snap.phoneDiscoveryEnabled,
                chatPinSet = true,
                chatPinRequired = snap.chatPinRequired,
                qrInviteToken = snap.qrInviteToken ?: "DEMO-QR-INVITE",
                qrAutoExpireHours = snap.qrAutoExpireHours,
                qrExpiresAt = snap.qrExpiresAt,
                localChatPinPreview = cleanNew
            )
            _uiState.update {
                it.copy(
                    showChatPinSetupSheet = false,
                    chatPinError = null,
                    feedbackMessage = if (snap.chatPinSet) "Chat PIN updated" else "Chat PIN saved"
                )
            }
            return
        }

        _uiState.update { it.copy(isSavingChatPin = true, chatPinError = null) }
        viewModelScope.launch {
            val wasSet = state.chatPinSet
            when (val res = accountRepository.setOrChangeChatPin(context, oldPin, cleanNew)) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isSavingChatPin = false,
                            showChatPinSetupSheet = false,
                            chatPinError = null,
                            feedbackMessage = if (wasSet) "Chat PIN updated" else "Chat PIN saved"
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    val wrongOldPin = res.message.contains("Current Chat PIN", ignoreCase = true) ||
                        res.message.contains("incorrect", ignoreCase = true) ||
                        res is NetworkResult.Failure.RateLimited
                    _uiState.update {
                        it.copy(
                            isSavingChatPin = false,
                            chatPinError = res.message,
                            chatPinResetToStep1Signal = if (wrongOldPin) {
                                it.chatPinResetToStep1Signal + 1
                            } else {
                                it.chatPinResetToStep1Signal
                            }
                        )
                    }
                }
            }
        }
    }
}
