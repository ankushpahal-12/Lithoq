package app.platform.client.ui.screens.restore

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.platform.client.core.crypto.mnemonic.Bip39EnglishWordList
import app.platform.client.repository.AccountRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class RestoreViewModel(
    private val accountRepository: AccountRepository = AccountRepository()
) : ViewModel() {

    companion object {
        private val CROCKFORD_FORMATTED_REGEX = Regex("^[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}$")
        private val CROCKFORD_RAW_REGEX = Regex("^[A-HJ-NP-Z2-9]{12}$")
        private val EMAIL_REGEX = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")
    }

    private val _uiState = MutableStateFlow(RestoreUiState())
    val uiState: StateFlow<RestoreUiState> = _uiState.asStateFlow()

    fun dismissError() {
        _uiState.update {
            it.copy(
                accountIdError = null,
                contactError = null,
                wordsError = null,
                otpError = null,
                pinError = null,
                errorMessage = null,
                isAccountIdNotFound = false,
                isLoading = false,
                loadingTitle = null,
                loadingSubtitle = null
            )
        }
    }

    // -------------------------------------------------------------------------
    // STEP 1: ACCOUNT ID
    // -------------------------------------------------------------------------

    fun onAccountIdChange(id: String) {
        _uiState.update {
            it.copy(
                accountId = id.trim(),
                accountIdError = null,
                isAccountIdNotFound = false,
                errorMessage = null
            )
        }
    }

    private fun normalizeAccountIdOrNull(raw: String): String? {
        val stripped = raw.trim().uppercase().removePrefix("AC-").removePrefix("AC ").trim()
        if (CROCKFORD_FORMATTED_REGEX.matches(stripped)) {
            return stripped
        }
        val compacted = stripped.replace("-", "").replace(" ", "")
        if (CROCKFORD_RAW_REGEX.matches(compacted)) {
            return "${compacted.substring(0, 4)}-${compacted.substring(4, 8)}-${compacted.substring(8, 12)}"
        }
        return null
    }

    fun verifyAccountId(): Boolean {
        val id = _uiState.value.accountId.trim()
        if (id.isBlank()) {
            _uiState.update {
                it.copy(
                    accountIdError = "Account ID is required to restore your account.",
                    isAccountIdNotFound = false,
                    errorMessage = null
                )
            }
            return false
        }

        val normalizedId = normalizeAccountIdOrNull(id)
        if (normalizedId == null) {
            _uiState.update {
                it.copy(
                    accountIdError = "Invalid format. Account ID must be 12 Crockford characters (e.g. KTD6-G2FG-MC34).",
                    isAccountIdNotFound = false,
                    errorMessage = null
                )
            }
            return false
        }

        _uiState.update {
            it.copy(
                accountId = normalizedId,
                isAccountIdVerified = true,
                isAccountIdNotFound = false,
                accountIdError = null,
                errorMessage = null,
                currentStep = RestoreStep.VERIFY_CONTACT
            )
        }
        return true
    }

    fun skipToContactRecovery() {
        _uiState.update {
            it.copy(
                accountIdError = null,
                contactError = null,
                errorMessage = null,
                currentStep = RestoreStep.VERIFY_CONTACT
            )
        }
    }

    // -------------------------------------------------------------------------
    // STEP 2: VERIFY CONTACT (PHONE OR EMAIL)
    // -------------------------------------------------------------------------

    fun onContactChange(contact: String) {
        _uiState.update {
            it.copy(
                contactNumber = contact,
                contactError = null,
                errorMessage = null
            )
        }
    }

    private fun validateContactOrSetError(): String? {
        val contact = _uiState.value.contactNumber.trim()
        if (contact.isBlank()) {
            _uiState.update {
                it.copy(
                    contactError = "Registered mobile number or email address is required.",
                    errorMessage = null
                )
            }
            return null
        }

        if (contact.contains("@")) {
            val email = contact.lowercase()
            if (!EMAIL_REGEX.matches(email)) {
                _uiState.update {
                    it.copy(
                        contactError = "Please enter a valid email address.",
                        errorMessage = null
                    )
                }
                return null
            }
            return email
        }

        val digitsOnly = contact.filter { it.isDigit() }
        if (digitsOnly.length < 10 || digitsOnly.length > 15) {
            _uiState.update {
                it.copy(
                    contactError = "Mobile number must contain between 10 and 15 digits (entered ${digitsOnly.length}).",
                    errorMessage = null
                )
            }
            return null
        }
        return contact
    }

    fun verifyContact(): Boolean {
        val validatedContact = validateContactOrSetError() ?: return false
        _uiState.update {
            it.copy(
                contactNumber = validatedContact,
                contactError = null,
                errorMessage = null,
                recoveryPath = RecoveryPath.SOVEREIGN_WORDS,
                expectedPinLength = 8,
                currentStep = RestoreStep.WORDS_24
            )
        }
        return true
    }

    fun initiateDirectOtpRecovery(context: Context): Boolean {
        val hasAccountId = normalizeAccountIdOrNull(_uiState.value.accountId) != null
        val contactInput = _uiState.value.contactNumber.trim()
        if (contactInput.isNotBlank()) {
            if (validateContactOrSetError() == null) return false
        } else if (!hasAccountId) {
            _uiState.update {
                it.copy(
                    contactError = "Enter your registered phone number or email address to receive a recovery code.",
                    errorMessage = null
                )
            }
            return false
        }
        switchToFallbackOtp(context)
        return true
    }

    // -------------------------------------------------------------------------
    // STEP 3: 24 SOVEREIGN WORDS
    // -------------------------------------------------------------------------

    fun onWordChange(index: Int, word: String) {
        val currentWords = _uiState.value.words.toMutableList()
        if (index in currentWords.indices) {
            currentWords[index] = word.trim().lowercase()
            _uiState.update {
                it.copy(
                    words = currentWords,
                    wordsError = null,
                    errorMessage = null
                )
            }
        }
    }

    fun parsePastedWords(rawText: String) {
        val tokens = rawText
            .replace(Regex("[0-9]+\\."), " ")
            .replace(Regex("[,;\\n\\r]"), " ")
            .split(Regex("\\s+"))
            .map { it.trim().lowercase() }
            .filter { it.isNotBlank() }

        if (tokens.isNotEmpty()) {
            val updatedWords = MutableList(24) { index ->
                if (index < tokens.size) tokens[index] else ""
            }
            _uiState.update {
                it.copy(
                    words = updatedWords,
                    wordsError = null,
                    errorMessage = null
                )
            }
        }
    }

    fun proceedToPinFromWords(): Boolean {
        val state = _uiState.value
        val missing = state.missingWordIndices
        if (missing.isNotEmpty()) {
            val message = if (missing.size == 24) {
                "All 24 recovery words are required to restore your sovereign identity."
            } else {
                "Missing word${if (missing.size > 1) "s" else ""} at position${if (missing.size > 1) "s" else ""}: #${missing.take(5).joinToString(", #")}${if (missing.size > 5) "..." else ""}"
            }
            _uiState.update {
                it.copy(wordsError = message, errorMessage = null)
            }
            return false
        }

        val invalidWordIndex = state.words.indexOfFirst { word ->
            word.trim().lowercase() !in Bip39EnglishWordList.WORDS
        }
        if (invalidWordIndex >= 0) {
            _uiState.update {
                it.copy(
                    wordsError = "Word #${invalidWordIndex + 1} ('${state.words[invalidWordIndex]}') is not a valid BIP-39 recovery word.",
                    errorMessage = null
                )
            }
            return false
        }

        if (normalizeAccountIdOrNull(state.accountId) == null) {
            _uiState.update {
                it.copy(
                    wordsError = "Your Sovereign Account ID is required to sign the cryptographic recovery challenge.",
                    errorMessage = null
                )
            }
            return false
        }

        _uiState.update {
            it.copy(
                wordsError = null,
                pinError = null,
                pinCode = "",
                errorMessage = null,
                recoveryPath = RecoveryPath.SOVEREIGN_WORDS,
                expectedPinLength = 8,
                currentStep = RestoreStep.PIN_CODE
            )
        }
        return true
    }

    // -------------------------------------------------------------------------
    // STEP 3B: PHONE / EMAIL OTP RECOVERY (POST /api/v1/auth/recovery/initiate & /verify)
    // -------------------------------------------------------------------------

    fun switchToFallbackOtp(context: Context) {
        val state = _uiState.value
        val normalizedAccountId = normalizeAccountIdOrNull(state.accountId)
        val contact = state.contactNumber.trim()
        if (contact.isBlank() && normalizedAccountId == null) {
            _uiState.update {
                it.copy(
                    errorMessage = "Enter your registered phone number, email, or Account ID first to send a recovery OTP."
                )
            }
            return
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    loadingTitle = "Initiating Recovery...",
                    loadingSubtitle = "Solving security PoW & sending verification code",
                    otpError = null,
                    errorMessage = null
                )
            }

            val result = accountRepository.initiateOtpRecovery(
                context = context,
                contactOrIdentifier = contact,
                accountId = normalizedAccountId
            )

            result.onSuccess { res ->
                val target = res.maskedTarget
                    ?: res.maskedRecoveryEmail
                    ?: contact.ifBlank { normalizedAccountId ?: "" }
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        loadingTitle = null,
                        loadingSubtitle = null,
                        recoveryChallengeId = res.challengeId,
                        recoveryMaskedTarget = target,
                        recoveryDeliveryChannel = res.deliveryChannel ?: "EMAIL",
                        recoveryPath = RecoveryPath.CLOUD_VAULT_FALLBACK,
                        expectedPinLength = 6,
                        otpCode = "",
                        otpError = null,
                        errorMessage = null,
                        currentStep = RestoreStep.FALLBACK_OTP
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        loadingTitle = null,
                        loadingSubtitle = null,
                        errorMessage = err.message ?: "Unable to initiate OTP recovery."
                    )
                }
            }
        }
    }

    fun resendFallbackOtp(context: Context) {
        switchToFallbackOtp(context)
    }

    fun onOtpChange(otp: String) {
        val sanitized = otp.filter { it.isDigit() }
        if (sanitized.length <= 6) {
            _uiState.update {
                it.copy(
                    otpCode = sanitized,
                    otpError = null,
                    errorMessage = null
                )
            }
        }
    }

    fun verifyFallbackOtp(context: Context, onSuccess: () -> Unit): Boolean {
        val state = _uiState.value
        val otp = state.otpCode.trim()
        if (otp.isBlank()) {
            _uiState.update {
                it.copy(
                    otpError = "6-digit verification code is required.",
                    errorMessage = null
                )
            }
            return false
        }

        if (otp.length != 6) {
            _uiState.update {
                it.copy(
                    otpError = "Please enter all 6 digits of the code (${otp.length}/6 entered).",
                    errorMessage = null
                )
            }
            return false
        }

        if (state.recoveryChallengeId.isBlank()) {
            _uiState.update {
                it.copy(
                    otpError = "Recovery session missing or expired. Please request a new code.",
                    errorMessage = null
                )
            }
            return false
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    loadingTitle = "Verifying Recovery Code...",
                    loadingSubtitle = "Authenticating session & provisioning device keys",
                    otpError = null,
                    errorMessage = null
                )
            }

            val result = accountRepository.verifyOtpRecovery(
                context = context,
                challengeId = state.recoveryChallengeId,
                otp = otp
            )

            result.onSuccess { outcome ->
                if (outcome.hasBackupVault) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            hasBackupVault = true,
                            expectedPinLength = 6,
                            pinCode = "",
                            otpError = null,
                            pinError = null,
                            currentStep = RestoreStep.PIN_CODE
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            hasBackupVault = false,
                            otpError = null,
                            currentStep = RestoreStep.RESTORING
                        )
                    }
                    onSuccess()
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        loadingTitle = null,
                        loadingSubtitle = null,
                        otpError = err.message ?: "Invalid or expired recovery code."
                    )
                }
            }
        }
        return true
    }

    // -------------------------------------------------------------------------
    // STEP 4: PIN UNLOCK / SOVEREIGN TRIPLE-LOCK EXECUTION
    // -------------------------------------------------------------------------

    fun onPinChange(pin: String) {
        val maxLen = _uiState.value.expectedPinLength
        val sanitized = pin.filter { it.isDigit() }
        if (sanitized.length <= maxLen) {
            _uiState.update {
                it.copy(
                    pinCode = sanitized,
                    pinError = null,
                    errorMessage = null
                )
            }
        }
    }

    fun executeRestore(context: Context, onSuccess: () -> Unit): Boolean {
        val state = _uiState.value
        val pin = state.pinCode.trim()
        val requiredLen = state.expectedPinLength
        if (pin.isBlank()) {
            _uiState.update {
                it.copy(
                    pinError = "$requiredLen-digit PIN is required to complete recovery.",
                    errorMessage = null
                )
            }
            return false
        }

        if (pin.length != requiredLen) {
            _uiState.update {
                it.copy(
                    pinError = "PIN must be exactly $requiredLen digits (${pin.length}/$requiredLen entered).",
                    errorMessage = null
                )
            }
            return false
        }

        viewModelScope.launch {
            val isVaultPath = state.recoveryPath == RecoveryPath.CLOUD_VAULT_FALLBACK
            _uiState.update {
                it.copy(
                    isLoading = true,
                    loadingTitle = if (isVaultPath) "Unlocking Backup Vault..." else "Verifying Sovereign Recovery...",
                    loadingSubtitle = if (isVaultPath) "Unwrapping keys & initializing device" else "Signing ML-DSA-44 challenge & rotating device",
                    pinError = null,
                    errorMessage = null
                )
            }

            if (isVaultPath) {
                accountRepository.unlockBackupVaultAfterRecovery(context, pin)
                    .onSuccess {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                loadingTitle = null,
                                loadingSubtitle = null,
                                currentStep = RestoreStep.RESTORING,
                                pinError = null
                            )
                        }
                        onSuccess()
                    }
                    .onFailure { err ->
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                loadingTitle = null,
                                loadingSubtitle = null,
                                pinError = err.message ?: "Incorrect 6-digit PIN. Unable to unwrap your backup vault."
                            )
                        }
                    }
            } else {
                accountRepository.recoverWithSovereignTripleLock(
                    context = context,
                    accountIdInput = state.accountId,
                    mnemonicWords = state.words,
                    sovereignPin = pin
                ).onSuccess {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            currentStep = RestoreStep.RESTORING,
                            pinError = null
                        )
                    }
                    onSuccess()
                }.onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            pinError = err.message ?: "Sovereign recovery verification failed."
                        )
                    }
                }
            }
        }
        return true
    }

    // -------------------------------------------------------------------------
    // NAVIGATION
    // -------------------------------------------------------------------------

    fun handleBackNavigation(onExitToWelcome: () -> Unit) {
        when (_uiState.value.currentStep) {
            RestoreStep.ACCOUNT_ID -> onExitToWelcome()
            RestoreStep.VERIFY_CONTACT -> _uiState.update {
                it.copy(currentStep = RestoreStep.ACCOUNT_ID, contactError = null, errorMessage = null)
            }
            RestoreStep.WORDS_24 -> _uiState.update {
                it.copy(currentStep = RestoreStep.VERIFY_CONTACT, wordsError = null, errorMessage = null)
            }
            RestoreStep.FALLBACK_OTP -> _uiState.update {
                it.copy(
                    currentStep = RestoreStep.VERIFY_CONTACT,
                    recoveryPath = RecoveryPath.SOVEREIGN_WORDS,
                    expectedPinLength = 8,
                    otpError = null,
                    errorMessage = null
                )
            }
            RestoreStep.PIN_CODE -> {
                if (_uiState.value.recoveryPath == RecoveryPath.CLOUD_VAULT_FALLBACK) {
                    _uiState.update {
                        it.copy(currentStep = RestoreStep.FALLBACK_OTP, pinError = null, errorMessage = null)
                    }
                } else {
                    _uiState.update {
                        it.copy(currentStep = RestoreStep.WORDS_24, pinError = null, errorMessage = null)
                    }
                }
            }
            RestoreStep.RESTORING -> {}
        }
    }
}
