package app.platform.client.ui.screens.emergency

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.repository.AccountRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * ViewModel for Unauthenticated Emergency Panic Lockout & Optional All-Device Wipe.
 * Manages form state, credential validations, and bottom-to-up dialog activations.
 */
class EmergencyPanicLockViewModel(
    private val accountRepository: AccountRepository = AccountRepository()
) : ViewModel() {

    private val _uiState = MutableStateFlow(EmergencyPanicLockUiState())
    val uiState: StateFlow<EmergencyPanicLockUiState> = _uiState.asStateFlow()

    // 14-char Crockford Base32 pattern: AC-XXXX-XXXX-XXXX or XXXX-XXXX-XXXX
    private val crockfordRegex = Regex("^(AC-)?[0-9A-HJ-NP-Za-hj-np-z]{4}-[0-9A-HJ-NP-Za-hj-np-z]{4}-[0-9A-HJ-NP-Za-hj-np-z]{4,5}$")

    fun onAccountIdChange(value: String) {
        _uiState.update { it.copy(accountId = value.trim().uppercase()) }
    }

    fun onUsernameChange(value: String) {
        _uiState.update { it.copy(username = value.trim()) }
    }

    fun onPinChange(value: String) {
        if (value.length <= 8 && value.all { it.isDigit() }) {
            _uiState.update { it.copy(pin = value) }
        }
    }

    fun onSecurityLinkChange(value: String) {
        _uiState.update { it.copy(securityLinkInput = value) }
    }

    fun togglePinVisibility() {
        _uiState.update { it.copy(isPinVisible = !it.isPinVisible) }
    }

    fun toggleWipeAllDevices() {
        if (!_uiState.value.isLoading) {
            _uiState.update { it.copy(wipeAllDevices = !it.wipeAllDevices) }
        }
    }

    fun dismissBottomDialog() {
        if (!_uiState.value.isLoading) {
            _uiState.update { it.copy(activeBottomDialog = null) }
        }
    }

    /**
     * Validates all required credentials and raises the Bottom to Up Dialog Box
     * for any validation error or the final confirmation warning.
     */
    fun validateAndShowConfirmation() {
        val state = _uiState.value
        val accountId = state.accountId.trim()
        val username = state.username.trim()
        val pin = state.pin.trim()

        // 1. Empty Account ID
        if (accountId.isEmpty()) {
            _uiState.update {
                it.copy(
                    activeBottomDialog = BottomDialogType.Error(
                        title = "Missing Account ID",
                        message = "Please enter your Sovereign Account ID before activating emergency lockout."
                    )
                )
            }
            return
        }

        // 2. Empty Username
        if (username.isEmpty()) {
            _uiState.update {
                it.copy(
                    activeBottomDialog = BottomDialogType.Error(
                        title = "Missing Username",
                        message = "Please enter your registered username (e.g. @username)."
                    )
                )
            }
            return
        }

        // 3. Empty Sovereign PIN
        if (pin.isEmpty()) {
            _uiState.update {
                it.copy(
                    activeBottomDialog = BottomDialogType.Error(
                        title = "Missing Sovereign PIN",
                        message = "Please enter your 8-digit Sovereign PIN to authorize this lockdown."
                    )
                )
            }
            return
        }

        // 4. Validate Account ID Crockford Pattern
        if (!crockfordRegex.matches(accountId)) {
            _uiState.update {
                it.copy(
                    activeBottomDialog = BottomDialogType.Error(
                        title = "Invalid Account ID Pattern",
                        message = "The Account ID '$accountId' is invalid.\n\nExpected format: AC-XXXX-XXXX-XXXX (14-character Crockford Base32 identifier)."
                    )
                )
            }
            return
        }

        // 5. Validate PIN Length (Exactly 8 digits)
        if (pin.length != 8) {
            _uiState.update {
                it.copy(
                    activeBottomDialog = BottomDialogType.Error(
                        title = "Invalid PIN Length",
                        message = "Your Sovereign PIN must be exactly 8 numeric digits (current: ${pin.length} digits)."
                    )
                )
            }
            return
        }

        // 6. Raise Warning Confirmation Bottom Dialog
        val title = if (state.wipeAllDevices) "Lock & Wipe All Devices?" else "Lock Account?"
        val message = if (state.wipeAllDevices) {
            "You are about to freeze account $username ($accountId) and queue hardware zeroization for all registered devices. This cannot be undone."
        } else {
            "You are about to freeze account $username ($accountId). All active sessions across companion devices will be terminated immediately."
        }

        _uiState.update {
            it.copy(activeBottomDialog = BottomDialogType.Warning(title, message))
        }
    }

    /**
     * Executes unauthenticated SOS Account Lockout via Spring Boot identity-service.
     */
    fun confirmLockout(context: Context) {
        val state = _uiState.value
        if (state.isLoading) return

        _uiState.update { it.copy(isLoading = true) }

        viewModelScope.launch {
            val result = accountRepository.emergencyLockoutAccount(
                context = context,
                accountId = state.accountId,
                username = state.username,
                pin = state.pin,
                wipeAllDevices = state.wipeAllDevices
            )

            result.onSuccess {
                val successMsg = if (state.wipeAllDevices) {
                    "Account ${state.username} (${state.accountId}) is now locked.\n\nHardware suicide tombstones have been armed across all registered companion devices. They will zeroize upon connection."
                } else {
                    "Account ${state.username} (${state.accountId}) is now frozen.\n\nAll active tokens have been revoked in Redis. To regain access, restore using your 24-word Master Seed on a trusted device."
                }

                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isLockdownSuccess = true,
                        activeBottomDialog = BottomDialogType.Success(
                            title = if (state.wipeAllDevices) "Account Locked & Wipe Armed" else "Account Locked Successfully",
                            message = successMsg
                        )
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        activeBottomDialog = BottomDialogType.Error(
                            title = "Account Lockout Failed",
                            message = err.message ?: "Authentication mismatch or network failure. Please verify your credentials and try again."
                        )
                    )
                }
            }
        }
    }

    fun executeEmergencyTokenLink(context: Context, isPanicLock: Boolean? = null) {
        val raw = _uiState.value.securityLinkInput.trim()
        if (raw.isBlank() || _uiState.value.isLoading) {
            _uiState.update {
                it.copy(
                    activeBottomDialog = BottomDialogType.Error(
                        title = "Missing Security Token",
                        message = "Paste the email link or token from an emergency-revoke or panic-lock alert."
                    )
                )
            }
            return
        }

        val usePanicLock = isPanicLock ?: when {
            raw.contains("emergency-revoke", ignoreCase = true) -> false
            raw.contains("panic-lock", ignoreCase = true) -> true
            else -> true
        }

        _uiState.update { it.copy(isLoading = true) }
        viewModelScope.launch {
            val result = if (usePanicLock) {
                accountRepository.executeEmergencyPanicLockToken(context, raw)
            } else {
                accountRepository.executeEmergencyRevokeToken(context, raw)
            }

            when (result) {
                is NetworkResult.Success -> {
                    val title = if (usePanicLock) "Emergency Panic Lock Activated" else "Device Session Revoked"
                    val msg = listOfNotNull(
                        result.data.message.takeIf { it.isNotBlank() },
                        result.data.unlockInstructions?.takeIf { it.isNotBlank() }
                    ).joinToString("\n\n").ifBlank { "Security action completed." }
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            securityLinkInput = "",
                            isLockdownSuccess = usePanicLock,
                            activeBottomDialog = BottomDialogType.Success(title, msg)
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            activeBottomDialog = BottomDialogType.Error(
                                title = if (usePanicLock) "Panic Lock Failed" else "Session Revoke Failed",
                                message = result.message
                            )
                        )
                    }
                }
            }
        }
    }

    fun resetState() {
        _uiState.value = EmergencyPanicLockUiState()
    }
}
