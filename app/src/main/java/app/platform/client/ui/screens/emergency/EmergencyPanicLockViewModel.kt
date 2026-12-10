package app.platform.client.ui.screens.emergency

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.platform.client.repository.AccountRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * ViewModel for Unauthenticated Emergency Lockout & Optional Remote Data Wipe.
 */
class EmergencyPanicLockViewModel(
    private val accountRepository: AccountRepository = AccountRepository()
) : ViewModel() {

    private val _uiState = MutableStateFlow(EmergencyPanicLockUiState())
    val uiState: StateFlow<EmergencyPanicLockUiState> = _uiState.asStateFlow()

    // 14-char Crockford Base32 pattern: AC-XXXX-XXXX-XXXX or XXXX-XXXX-XXXX
    private val crockfordRegex =
        Regex("^(AC-)?[0-9A-HJ-NP-Za-hj-np-z]{4}-[0-9A-HJ-NP-Za-hj-np-z]{4}-[0-9A-HJ-NP-Za-hj-np-z]{4,5}$")

    fun toggleIdentifierMode() {
        if (!_uiState.value.isLoading) {
            _uiState.update {
                it.copy(
                    isAccountIdMode = !it.isAccountIdMode,
                    identifier = "",
                    activeBottomDialog = null
                )
            }
        }
    }

    fun onIdentifierChange(value: String) {
        _uiState.update { state ->
            val updated = if (state.isAccountIdMode) value.trim().uppercase() else value
            state.copy(identifier = updated)
        }
    }

    fun onPinChange(value: String) {
        if (value.length <= 8 && value.all { it.isDigit() }) {
            _uiState.update { it.copy(pin = value) }
        }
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

    fun validateAndShowConfirmation() {
        val state = _uiState.value
        val trimmedId = state.identifier.trim()
        val pin = state.pin.trim()

        if (trimmedId.isEmpty()) {
            _uiState.update {
                it.copy(
                    activeBottomDialog = BottomDialogType.Error(
                        title = if (state.isAccountIdMode) "Account ID required" else "Phone number required",
                        message = if (state.isAccountIdMode) {
                            "Enter your 14-character Account ID (AC-XXXX-XXXX-XXXX) to lock your account."
                        } else {
                            "Enter your registered phone number with country code to lock your account."
                        }
                    )
                )
            }
            return
        }

        if (state.isAccountIdMode) {
            if (!crockfordRegex.matches(trimmedId)) {
                _uiState.update {
                    it.copy(
                        activeBottomDialog = BottomDialogType.Error(
                            title = "Invalid Account ID",
                            message = "Expected a 14-character Account ID such as AC-XXXX-XXXX-XXXX."
                        )
                    )
                }
                return
            }
        } else {
            val digits = trimmedId.filter { it.isDigit() }
            if (digits.length !in 10..15) {
                _uiState.update {
                    it.copy(
                        activeBottomDialog = BottomDialogType.Error(
                            title = "Invalid phone number",
                            message = "Enter your full 10–15 digit phone number including country code (e.g. +91 98765 43210)."
                        )
                    )
                }
                return
            }
        }

        if (pin.length != 8) {
            _uiState.update {
                it.copy(
                    activeBottomDialog = BottomDialogType.Error(
                        title = "Invalid 8-digit Vault PIN",
                        message = "Enter your full 8-digit Vault PIN (${pin.length}/8 digits entered)."
                    )
                )
            }
            return
        }

        val title = if (state.wipeAllDevices) "Lock & erase all devices?" else "Lock this account?"
        val message = if (state.wipeAllDevices) {
            "Sign-ins for $trimmedId will be frozen immediately, all active sessions ended, and local data erased on signed-in devices when online. This cannot be undone."
        } else {
            "Sign-ins for $trimmedId will be frozen immediately and all active sessions signed out. Your local chats remain safe."
        }

        _uiState.update {
            it.copy(activeBottomDialog = BottomDialogType.Warning(title, message))
        }
    }

    fun confirmLockout(context: Context) {
        val state = _uiState.value
        if (state.isLoading) return

        _uiState.update { it.copy(isLoading = true) }

        viewModelScope.launch {
            val result = accountRepository.emergencyLockoutAccount(
                context = context,
                identifier = state.identifier.trim(),
                pin = state.pin,
                wipeAllDevices = state.wipeAllDevices
            )

            result.onSuccess { response ->
                val displayTarget = response.username?.takeIf { it.isNotBlank() }?.let { "@$it" }
                    ?: response.accountId
                    ?: state.identifier.trim()
                val successMsg = if (state.wipeAllDevices) {
                    "$displayTarget is now locked. All signed-in devices have been signed out and queued to erase local messages."
                } else {
                    "$displayTarget is now locked and all active sessions have been signed out. You can restore access anytime using your 24-word recovery phrase and 8-digit Vault PIN."
                }

                _uiState.update {
                    it.copy(
                        isLoading = false,
                        pin = "",
                        isLockdownSuccess = true,
                        activeBottomDialog = BottomDialogType.Success(
                            title = if (state.wipeAllDevices) "Account locked & wipe scheduled" else "Account locked",
                            message = successMsg
                        )
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        activeBottomDialog = BottomDialogType.Error(
                            title = "Could not lock account",
                            message = err.message?.takeIf { m -> m.isNotBlank() }
                                ?: "Verify your mobile number or Account ID and 8-digit Vault PIN, then try again."
                        )
                    )
                }
            }
        }
    }

    fun resetState() {
        _uiState.value = EmergencyPanicLockUiState()
    }
}
