package app.platform.client.ui.screens.components

import android.content.Context
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.platform.client.core.database.security.HardwareBiometricUnlocker
import app.platform.client.core.network.api.ActiveSessionResponse
import app.platform.client.core.session.SessionManager
import app.platform.client.core.sync.CompanionDeviceSyncManager
import app.platform.client.repository.AccountRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class DeviceSheetStep {
    DETAILS,
    CONFIRM_REVOKE,
    CONFIRM_WIPE
}

data class LinkedDevicesUiState(
    val sessions: List<ActiveSessionResponse> = emptyList(),
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
    val selectedSession: ActiveSessionResponse? = null,
    val sheetStep: DeviceSheetStep = DeviceSheetStep.DETAILS,
    val wipePinInput: String = "",
    val isWipePinVisible: Boolean = false,
    val wipeError: String? = null,
    val isSubmittingAction: Boolean = false,
    val feedbackMessage: String? = null,
    val showCompanionLinkSheet: Boolean = false,
    val companionUriInput: String = "",
    val parsedCompanionPreview: CompanionDeviceSyncManager.ParsedCompanionLinkUri? = null,
    val companionPinInput: String = "",
    val isCompanionPinVisible: Boolean = false,
    val companionLinkError: String? = null,
    val isSyncingHistory: Boolean = false,
    val lastSyncSummary: String? = null
)

/**
 * ViewModel managing active primary & companion sessions for LinkedDevicesScreen.
 */
class LinkedDevicesViewModel(
    private val accountRepository: AccountRepository = AccountRepository()
) : ViewModel() {

    private val _uiState = MutableStateFlow(LinkedDevicesUiState())
    val uiState: StateFlow<LinkedDevicesUiState> = _uiState.asStateFlow()

    fun loadSessions(context: Context) {
        val sessionManager = SessionManager.getInstance(context)
        val currentDeviceId = sessionManager.getDeviceId()

        _uiState.update {
            it.copy(
                isLoading = true,
                errorMessage = null
            )
        }

        viewModelScope.launch {
            val result = accountRepository.getActiveSessions(context)
            result.onSuccess { list ->
                _uiState.update {
                    it.copy(
                        sessions = ensureCurrentSessionPresent(list, sessionManager, currentDeviceId),
                        isLoading = false,
                        errorMessage = null
                    )
                }
            }.onFailure { err ->
                val localCurrent = buildCurrentDeviceFallback(sessionManager, currentDeviceId)
                _uiState.update {
                    it.copy(
                        sessions = listOf(localCurrent),
                        isLoading = false,
                        errorMessage = err.message ?: "Couldn't load linked devices."
                    )
                }
            }
        }
    }

    fun openSessionSheet(session: ActiveSessionResponse) {
        _uiState.update {
            it.copy(
                selectedSession = session,
                sheetStep = DeviceSheetStep.DETAILS,
                wipePinInput = "",
                isWipePinVisible = false,
                wipeError = null
            )
        }
    }

    fun navigateSheetStep(step: DeviceSheetStep) {
        if (_uiState.value.isSubmittingAction) return
        _uiState.update {
            it.copy(
                sheetStep = step,
                wipePinInput = if (step == DeviceSheetStep.CONFIRM_WIPE) "" else it.wipePinInput,
                isWipePinVisible = false,
                wipeError = null
            )
        }
    }

    fun dismissSheet() {
        if (_uiState.value.isSubmittingAction) return
        _uiState.update {
            it.copy(
                selectedSession = null,
                sheetStep = DeviceSheetStep.DETAILS,
                wipePinInput = "",
                isWipePinVisible = false,
                wipeError = null
            )
        }
    }

    fun onWipePinChanged(pin: String) {
        val digitsOnly = pin.filter { it.isDigit() }.take(8)
        _uiState.update { it.copy(wipePinInput = digitsOnly, wipeError = null) }
    }

    fun toggleWipePinVisibility() {
        _uiState.update { it.copy(isWipePinVisible = !it.isWipePinVisible) }
    }

    fun clearFeedback() {
        _uiState.update { it.copy(feedbackMessage = null) }
    }

    fun confirmRevokeSelected(context: Context) {
        val target = _uiState.value.selectedSession ?: return
        if (target.isCurrent || _uiState.value.isSubmittingAction) return

        _uiState.update { it.copy(isSubmittingAction = true) }
        viewModelScope.launch {
            val result = accountRepository.revokeLinkedDevice(context, target.sessionId)
            result.onSuccess {
                _uiState.update {
                    it.copy(
                        isSubmittingAction = false,
                        selectedSession = null,
                        sheetStep = DeviceSheetStep.DETAILS,
                        feedbackMessage = "Device logged out"
                    )
                }
                loadSessions(context)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isSubmittingAction = false,
                        feedbackMessage = err.message ?: "Couldn't log out this device."
                    )
                }
            }
        }
    }

    fun confirmRemoteWipeSelected(context: Context) {
        val target = _uiState.value.selectedSession ?: return
        val pin = _uiState.value.wipePinInput.trim()
        if (target.isCurrent || _uiState.value.isSubmittingAction) return

        if (pin.length != 8) {
            _uiState.update { it.copy(wipeError = "Enter your 8-digit PIN.") }
            return
        }

        _uiState.update { it.copy(isSubmittingAction = true, wipeError = null) }
        viewModelScope.launch {
            val result = accountRepository.executeRemoteWipe(
                context = context,
                targetDeviceId = target.sessionId,
                recoveryPin = pin,
                reason = "PHYSICAL_DEVICE_SEIZURE_EMERGENCY_WIPE"
            )
            result.onSuccess {
                _uiState.update {
                    it.copy(
                        isSubmittingAction = false,
                        selectedSession = null,
                        sheetStep = DeviceSheetStep.DETAILS,
                        wipePinInput = "",
                        wipeError = null,
                        feedbackMessage = "Remote wipe scheduled for this device."
                    )
                }
                loadSessions(context)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isSubmittingAction = false,
                        wipeError = err.message ?: "Couldn't schedule remote wipe."
                    )
                }
            }
        }
    }

    private fun ensureCurrentSessionPresent(
        remoteList: List<ActiveSessionResponse>,
        sessionManager: SessionManager,
        currentDeviceId: String
    ): List<ActiveSessionResponse> {
        if (remoteList.any { it.isCurrent }) return remoteList
        return listOf(buildCurrentDeviceFallback(sessionManager, currentDeviceId)) + remoteList
    }

    fun buildCurrentDeviceFallback(
        sessionManager: SessionManager,
        currentDeviceId: String
    ): ActiveSessionResponse {
        val deviceName = listOf(Build.MANUFACTURER, Build.MODEL)
            .filter { !it.isNullOrBlank() }
            .joinToString(" ")
            .replaceFirstChar { it.uppercase() }
            .ifBlank { "Primary Android Phone" }

        return ActiveSessionResponse(
            sessionId = sessionManager.getSessionId() ?: currentDeviceId,
            deviceId = currentDeviceId,
            deviceName = deviceName,
            deviceType = "MOBILE",
            platform = "ANDROID",
            ipAddress = null,
            lastActiveAt = "Active now",
            createdAt = null,
            expiresAt = sessionManager.getExpiresAt(),
            dpopBound = true,
            hardwareBound = false,
            isCurrent = true
        )
    }

    fun openCompanionLinkSheet(context: Context) {
        HardwareBiometricUnlocker.verifySensitiveAction(
            context = context,
            title = "Link a New Device",
            subtitle = "Confirm your biometric or device screen lock to open companion pairing",
            onVerified = {
                _uiState.update {
                    it.copy(
                        showCompanionLinkSheet = true,
                        companionUriInput = "",
                        parsedCompanionPreview = null,
                        companionPinInput = "",
                        isCompanionPinVisible = false,
                        companionLinkError = null
                    )
                }
            },
            onDenied = { reason ->
                _uiState.update { it.copy(feedbackMessage = reason) }
            }
        )
    }

    fun dismissCompanionLinkSheet() {
        if (_uiState.value.isSubmittingAction) return
        _uiState.update {
            it.copy(
                showCompanionLinkSheet = false,
                companionUriInput = "",
                parsedCompanionPreview = null,
                companionPinInput = "",
                isCompanionPinVisible = false,
                companionLinkError = null
            )
        }
    }

    fun onCompanionPinChanged(rawPin: String) {
        val digits = rawPin.filter(Char::isDigit).take(8)
        _uiState.update { it.copy(companionPinInput = digits, companionLinkError = null) }
    }

    fun toggleCompanionPinVisibility() {
        _uiState.update { it.copy(isCompanionPinVisible = !it.isCompanionPinVisible) }
    }

    fun onCompanionUriChanged(rawUri: String) {
        val parsed = if (rawUri.isBlank()) {
            null
        } else {
            runCatching { CompanionDeviceSyncManager.parseCompanionPairingUri(rawUri) }.getOrNull()
        }
        val parseErr = if (rawUri.isNotBlank() && parsed == null) {
            "Enter a valid lithoq://link pairing link."
        } else {
            null
        }
        _uiState.update {
            it.copy(
                companionUriInput = rawUri,
                parsedCompanionPreview = parsed,
                companionLinkError = parseErr
            )
        }
    }

    fun approveCompanionLink(context: Context) {
        val state = _uiState.value
        val rawUri = state.companionUriInput.trim()
        val enteredPin = state.companionPinInput.trim()
        if (rawUri.isBlank() || state.isSubmittingAction) return

        val parsed = runCatching { CompanionDeviceSyncManager.parseCompanionPairingUri(rawUri) }
            .getOrElse { err ->
                _uiState.update { it.copy(companionLinkError = err.message ?: "Invalid pairing link.") }
                return
            }

        accountRepository.verifyBiometricAndSovereignPin(
            context = context,
            scope = viewModelScope,
            title = "Approve Companion Access",
            subtitle = "Confirm your biometric and Sovereign PIN to link ${parsed.companionDeviceName}",
            enteredPin = enteredPin,
            onVerified = {
                executeApproveCompanionLink(context, rawUri, parsed.companionDeviceName)
            },
            onError = { reason ->
                _uiState.update { it.copy(companionLinkError = reason) }
            }
        )
    }

    private fun executeApproveCompanionLink(
        context: Context,
        rawUri: String,
        companionDeviceName: String
    ) {
        _uiState.update {
            it.copy(
                isSubmittingAction = true,
                companionPinInput = "",
                isCompanionPinVisible = false,
                companionLinkError = null
            )
        }
        viewModelScope.launch {
            val res = CompanionDeviceSyncManager.approveCompanionLinkFromPrimary(context, rawUri)
            res.onSuccess {
                _uiState.update {
                    it.copy(
                        isSubmittingAction = false,
                        showCompanionLinkSheet = false,
                        companionUriInput = "",
                        parsedCompanionPreview = null,
                        companionPinInput = "",
                        isCompanionPinVisible = false,
                        companionLinkError = null,
                        lastSyncSummary = "Linked $companionDeviceName • Syncing chats",
                        feedbackMessage = "Device linked. Syncing recent chats."
                    )
                }
                loadSessions(context)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isSubmittingAction = false,
                        companionLinkError = err.message ?: "Couldn't link device."
                    )
                }
            }
        }
    }

    fun syncEncryptedHistoryNow(context: Context) {
        if (_uiState.value.isSyncingHistory) return
        _uiState.update { it.copy(isSyncingHistory = true) }
        viewModelScope.launch {
            val pushRes = CompanionDeviceSyncManager.pushEncryptedHistoryAndCallSync(context)
            val pullRes = CompanionDeviceSyncManager.pullAndMergeEncryptedEnvelopes(context)

            val pushReport = pushRes.getOrNull()
            val pullReport = pullRes.getOrNull()
            val failure = pushRes.exceptionOrNull() ?: pullRes.exceptionOrNull()

            if (pushReport != null || pullReport != null) {
                val pushedMsgs = pushReport?.pushedHistoryCount ?: 0
                val pulledMsgs = pullReport?.pulledMessageCount ?: 0
                val summary = if (pushedMsgs == 0 && pulledMsgs == 0) {
                    "Up to date"
                } else {
                    "Synced • Sent $pushedMsgs, received $pulledMsgs"
                }
                _uiState.update {
                    it.copy(
                        isSyncingHistory = false,
                        lastSyncSummary = summary,
                        feedbackMessage = summary
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isSyncingHistory = false,
                        feedbackMessage = failure?.message ?: "Device sync failed."
                    )
                }
            }
        }
    }
}
