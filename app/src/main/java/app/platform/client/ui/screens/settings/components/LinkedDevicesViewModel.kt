package app.platform.client.ui.screens.components

import android.content.Context
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.platform.client.core.network.api.ActiveSessionResponse
import app.platform.client.core.session.SessionManager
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
    val isDemoMode: Boolean = false,
    val errorMessage: String? = null,
    val selectedSession: ActiveSessionResponse? = null,
    val sheetStep: DeviceSheetStep = DeviceSheetStep.DETAILS,
    val wipePinInput: String = "",
    val isWipePinVisible: Boolean = false,
    val wipeError: String? = null,
    val isSubmittingAction: Boolean = false,
    val feedbackMessage: String? = null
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
        val isDemo = isTestSession(sessionManager)

        _uiState.update {
            it.copy(
                isLoading = true,
                errorMessage = null,
                isDemoMode = isDemo
            )
        }

        if (isDemo) {
            // Preserve locally modified demo list after initial seed
            val existingDemo = _uiState.value.sessions
            val demoSessions = if (existingDemo.isNotEmpty() && _uiState.value.isDemoMode) {
                existingDemo
            } else {
                buildDemoSessions(sessionManager, currentDeviceId)
            }
            _uiState.update {
                it.copy(
                    sessions = demoSessions,
                    isLoading = false,
                    errorMessage = null,
                    isDemoMode = true
                )
            }
            return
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
                        errorMessage = err.message ?: "Unable to fetch linked companion sessions."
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

        if (_uiState.value.isDemoMode) {
            _uiState.update { state ->
                state.copy(
                    sessions = state.sessions.filterNot { it.sessionId == target.sessionId },
                    selectedSession = null,
                    sheetStep = DeviceSheetStep.DETAILS,
                    feedbackMessage = "Companion session '${target.deviceName ?: "Device"}' revoked."
                )
            }
            return
        }

        _uiState.update { it.copy(isSubmittingAction = true) }
        viewModelScope.launch {
            val result = accountRepository.revokeLinkedDevice(context, target.sessionId)
            result.onSuccess {
                _uiState.update {
                    it.copy(
                        isSubmittingAction = false,
                        selectedSession = null,
                        sheetStep = DeviceSheetStep.DETAILS,
                        feedbackMessage = "Companion session revoked."
                    )
                }
                loadSessions(context)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isSubmittingAction = false,
                        feedbackMessage = err.message ?: "Failed to revoke companion session."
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
            _uiState.update { it.copy(wipeError = "Enter your full 8-digit Sovereign PIN.") }
            return
        }

        if (_uiState.value.isDemoMode) {
            if (pin != "88219034") {
                _uiState.update { it.copy(wipeError = "Test PIN is 88219034 in UI test mode.") }
                return
            }
            _uiState.update { state ->
                state.copy(
                    sessions = state.sessions.filterNot { it.sessionId == target.sessionId },
                    selectedSession = null,
                    sheetStep = DeviceSheetStep.DETAILS,
                    wipePinInput = "",
                    wipeError = null,
                    feedbackMessage = "Remote wipe armed for '${target.deviceName ?: "Device"}'."
                )
            }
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
                        feedbackMessage = "Remote hardware wipe armed for target device."
                    )
                }
                loadSessions(context)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isSubmittingAction = false,
                        wipeError = err.message ?: "Failed to arm remote wipe."
                    )
                }
            }
        }
    }

    private fun isTestSession(sessionManager: SessionManager): Boolean {
        if (!app.platform.client.core.network.NetworkEnvironmentConfig.isDebugBuild) {
            return false
        }
        val accountId = sessionManager.getAccountId()
        val token = sessionManager.getAccessToken()
        return accountId == "TEST-8842-DEM9" || (token != null && token.startsWith("test_"))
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

    private fun buildDemoSessions(
        sessionManager: SessionManager,
        currentDeviceId: String
    ): List<ActiveSessionResponse> {
        val primary = buildCurrentDeviceFallback(sessionManager, currentDeviceId)
        val companionWeb = ActiveSessionResponse(
            sessionId = "9f12c480-3e8a-4f10-9c2b-77e81a02c411",
            deviceId = "web-chrome-8f2a9910c4d2",
            deviceName = "Chrome on Windows 11",
            deviceType = "WEB",
            platform = "WEB",
            ipAddress = "10.0.2.15",
            lastActiveAt = "Active 12m ago",
            createdAt = "Today, 09:15 AM",
            dpopBound = true,
            hardwareBound = false,
            isCurrent = false
        )
        val companionLaptop = ActiveSessionResponse(
            sessionId = "4b78a120-7d31-42c0-8812-2a60b109d302",
            deviceId = "mac-desktop-5c11e39a8120",
            deviceName = "Lithoq Desktop (macOS)",
            deviceType = "DESKTOP",
            platform = "MACOS",
            ipAddress = "192.168.1.24",
            lastActiveAt = "Yesterday",
            createdAt = "Nov 22, 06:40 PM",
            dpopBound = true,
            hardwareBound = true,
            isCurrent = false
        )
        return listOf(primary, companionWeb, companionLaptop)
    }
}
