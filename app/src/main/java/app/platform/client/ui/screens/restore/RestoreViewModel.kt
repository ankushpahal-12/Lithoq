package app.platform.client.ui.screens.restore

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.platform.client.core.crypto.mnemonic.Bip39EnglishWordList
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.repository.AccountRepository
import app.platform.client.repository.OtpRateLimitException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class RestoreViewModel(
    private val accountRepository: AccountRepository = AccountRepository()
) : ViewModel() {

    companion object {
        private val CROCKFORD_FORMATTED_REGEX =
            Regex("^[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}$")
        private val CROCKFORD_RAW_REGEX = Regex("^[A-HJ-NP-Z2-9]{12}$")
        private val EMAIL_REGEX = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")
        private val ATTEMPTS_REMAINING_REGEX = Regex("(\\d+)\\s+attempt", RegexOption.IGNORE_CASE)

        internal fun formatDurationMmSs(totalSeconds: Int): String {
            val clamped = totalSeconds.coerceAtLeast(0)
            val minutes = clamped / 60
            val seconds = clamped % 60
            return String.format("%02d:%02d", minutes, seconds)
        }
    }

    private val _uiState = MutableStateFlow(RestoreUiState())
    val uiState: StateFlow<RestoreUiState> = _uiState.asStateFlow()

    private var resendCooldownJob: Job? = null
    private var rateLimitLockJob: Job? = null

    override fun onCleared() {
        stopCountdownTimers()
        super.onCleared()
    }

    private fun startResendCooldown(seconds: Int) {
        resendCooldownJob?.cancel()
        val initial = seconds.coerceAtLeast(0)
        _uiState.update { it.copy(resendCooldownSeconds = initial) }
        if (initial <= 0) return

        resendCooldownJob = viewModelScope.launch {
            var remaining = initial
            while (remaining > 0) {
                delay(1000L)
                remaining -= 1
                _uiState.update { it.copy(resendCooldownSeconds = remaining) }
            }
        }
    }

    private fun startRateLimitLockout(seconds: Int) {
        resendCooldownJob?.cancel()
        rateLimitLockJob?.cancel()
        val initial = seconds.coerceAtLeast(1)
        _uiState.update {
            it.copy(
                resendCooldownSeconds = 0,
                rateLimitLockSeconds = initial
            )
        }

        rateLimitLockJob = viewModelScope.launch {
            var remaining = initial
            while (remaining > 0) {
                delay(1000L)
                remaining -= 1
                _uiState.update { it.copy(rateLimitLockSeconds = remaining) }
            }
            _uiState.update {
                it.copy(
                    rateLimitLockSeconds = 0,
                    resendsRemaining = 5,
                    attemptsRemaining = 7
                )
            }
        }
    }

    private fun stopCountdownTimers() {
        resendCooldownJob?.cancel()
        resendCooldownJob = null
        rateLimitLockJob?.cancel()
        rateLimitLockJob = null
    }

    private fun handleRateLimitFailure(error: OtpRateLimitException, isOnOtpStep: Boolean) {
        val lockSecs = error.retryAfterSeconds.coerceAtLeast(1L).toInt()
        val msg = error.message?.takeIf { it.isNotBlank() }
            ?: "Too many recovery attempts. Try again in ${formatDurationMmSs(lockSecs)}."
        _uiState.update { state ->
            state.copy(
                isLoading = false,
                loadingTitle = null,
                loadingSubtitle = null,
                resendsRemaining = error.resendsRemaining ?: state.resendsRemaining,
                attemptsRemaining = error.attemptsRemaining ?: state.attemptsRemaining,
                identifierError = if (!isOnOtpStep) msg else state.identifierError,
                otpError = if (isOnOtpStep) msg else state.otpError,
                errorMessage = msg
            )
        }
        startRateLimitLockout(lockSecs)
    }

    fun dismissError() {
        _uiState.update {
            it.copy(
                identifierError = null,
                wordsError = null,
                otpError = null,
                pinError = null,
                errorMessage = null,
                isLoading = false,
                loadingTitle = null,
                loadingSubtitle = null
            )
        }
    }

    fun reportSimPermissionRequired() {
        val msg = "Phone State and Phone Numbers permissions are required to verify your active SIM card."
        _uiState.update { it.copy(identifierError = msg, errorMessage = msg) }
    }

    private fun validateActiveSimPresent(context: Context): String? {
        if (!SimBindingManager.hasAllRequiredSimPermissions(context)) {
            return "Grant Phone State & Phone Numbers permissions so Lithoq can bind your recovered account to an active SIM card."
        }
        SimBindingManager.invalidateCache()
        val snap = SimBindingManager.getSnapshot(context, forceRefresh = true)
        if (!snap.permissionGranted || !snap.simPresent || snap.simState == "ABSENT") {
            return "No active SIM card detected. Insert your SIM card into this phone to recover your account."
        }
        return null
    }

    // -------------------------------------------------------------------------
    // STEP 1: ACCOUNT LOOKUP (PHONE NUMBER OR ACCOUNT ID)
    // -------------------------------------------------------------------------

    fun toggleIdentifierMode() {
        if (!_uiState.value.isLoading) {
            _uiState.update {
                it.copy(
                    isAccountIdMode = !it.isAccountIdMode,
                    identifier = "",
                    identifierError = null,
                    errorMessage = null
                )
            }
        }
    }

    fun onIdentifierChange(value: String) {
        _uiState.update { state ->
            val next = if (state.isAccountIdMode) value.trim().uppercase() else value
            state.copy(
                identifier = next,
                identifierError = null,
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

    private fun validateLookupIdentifier(): String? {
        val state = _uiState.value
        val raw = state.identifier.trim()
        if (raw.isBlank()) {
            val msg = if (state.isAccountIdMode) {
                "Enter your 14-character Account ID (e.g. AC-XXXX-XXXX-XXXX)."
            } else {
                "Enter your registered phone number with country code."
            }
            _uiState.update { it.copy(identifierError = msg, errorMessage = msg) }
            return null
        }

        val normalizedId = normalizeAccountIdOrNull(raw)
        if (normalizedId != null) {
            return normalizedId
        }

        if (state.isAccountIdMode) {
            val msg = "Invalid Account ID format. Expected 12 characters such as AC-XXXX-XXXX-XXXX."
            _uiState.update { it.copy(identifierError = msg, errorMessage = msg) }
            return null
        }

        if (raw.contains("@")) {
            val email = raw.lowercase()
            if (!EMAIL_REGEX.matches(email)) {
                val msg = "Enter a valid phone number with country code or recovery email."
                _uiState.update { it.copy(identifierError = msg, errorMessage = msg) }
                return null
            }
            return email
        }

        val digitsOnly = raw.filter { it.isDigit() }
        if (digitsOnly.length !in 10..15) {
            val msg = "Enter a valid 10–15 digit phone number including country code (e.g. +91 98765 43210)."
            _uiState.update { it.copy(identifierError = msg, errorMessage = msg) }
            return null
        }
        return raw
    }

    fun proceedToWordsFromLookup(context: Context): Boolean {
        val validatedId = validateLookupIdentifier() ?: return false
        val simError = validateActiveSimPresent(context)
        if (simError != null) {
            _uiState.update { it.copy(identifierError = simError, errorMessage = simError) }
            return false
        }

        _uiState.update {
            it.copy(
                identifier = validatedId,
                identifierError = null,
                wordsError = null,
                errorMessage = null,
                recoveryPath = RecoveryPath.SOVEREIGN_WORDS,
                expectedPinLength = 8,
                currentStep = RestoreStep.WORDS_24
            )
        }
        return true
    }

    // -------------------------------------------------------------------------
    // PATH B: OTP RECOVERY + OPTIONAL BACKUP VAULT
    // -------------------------------------------------------------------------

    fun initiateOtpRecovery(context: Context, isResend: Boolean = false): Boolean {
        val state = _uiState.value
        if (state.rateLimitLockSeconds > 0) {
            val msg = "Too many recovery attempts. Try again in ${formatDurationMmSs(state.rateLimitLockSeconds)}."
            _uiState.update {
                it.copy(
                    identifierError = if (!isResend) msg else it.identifierError,
                    otpError = if (isResend) msg else it.otpError,
                    errorMessage = msg
                )
            }
            return false
        }

        if (isResend && (state.resendCooldownSeconds > 0 || state.resendsRemaining <= 0)) {
            return false
        }

        val validatedId = validateLookupIdentifier() ?: return false
        val simError = validateActiveSimPresent(context)
        if (simError != null) {
            _uiState.update {
                it.copy(
                    identifierError = if (!isResend) simError else it.identifierError,
                    otpError = if (isResend) simError else it.otpError,
                    errorMessage = simError
                )
            }
            return false
        }

        val normalizedAccountId = normalizeAccountIdOrNull(validatedId)

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    loadingTitle = if (isResend) "Resending code" else "Sending verification code",
                    loadingSubtitle = "Sending a 6-digit recovery code to your registered contact...",
                    otpError = null,
                    identifierError = null,
                    errorMessage = null
                )
            }

            val result = accountRepository.initiateOtpRecovery(
                context = context,
                contactOrIdentifier = if (normalizedAccountId == null) validatedId else "",
                accountId = normalizedAccountId
            )

            result.onSuccess { res ->
                val target = res.maskedTarget
                    ?: res.maskedRecoveryEmail
                    ?: validatedId
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        loadingTitle = null,
                        loadingSubtitle = null,
                        identifier = validatedId,
                        recoveryChallengeId = res.challengeId,
                        recoveryMaskedTarget = target,
                        recoveryDeliveryChannel = res.deliveryChannel ?: "PHONE",
                        recoveryPath = RecoveryPath.CLOUD_VAULT_FALLBACK,
                        expectedPinLength = 6,
                        otpCode = if (isResend) "" else it.otpCode,
                        resendsRemaining = res.resendsRemaining,
                        attemptsRemaining = res.attemptsRemaining,
                        rateLimitLockSeconds = 0,
                        otpError = null,
                        errorMessage = null,
                        currentStep = RestoreStep.FALLBACK_OTP
                    )
                }
                startResendCooldown(res.cooldownSeconds)
            }.onFailure { err ->
                if (err is OtpRateLimitException) {
                    handleRateLimitFailure(err, isOnOtpStep = isResend || _uiState.value.currentStep == RestoreStep.FALLBACK_OTP)
                } else {
                    val msg = err.message?.takeIf { m -> m.isNotBlank() }
                        ?: "Unable to start code recovery. Try restoring with your 24-word phrase instead."
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            identifierError = if (!isResend) msg else it.identifierError,
                            otpError = if (isResend) msg else it.otpError,
                            errorMessage = msg
                        )
                    }
                }
            }
        }
        return true
    }

    fun onOtpChange(otp: String) {
        val sanitized = otp.filter { it.isDigit() }.take(6)
        _uiState.update {
            it.copy(
                otpCode = sanitized,
                otpError = null,
                errorMessage = null
            )
        }
    }

    fun verifyFallbackOtp(context: Context, onSuccess: () -> Unit): Boolean {
        val state = _uiState.value
        if (state.rateLimitLockSeconds > 0) {
            val msg = "Too many failed attempts. Try again in ${formatDurationMmSs(state.rateLimitLockSeconds)}."
            _uiState.update { it.copy(otpError = msg, errorMessage = msg) }
            return false
        }

        val otp = state.otpCode.trim()
        if (otp.length != 6) {
            val msg = "Enter all 6 digits of the verification code (${otp.length}/6 entered)."
            _uiState.update { it.copy(otpError = msg, errorMessage = msg) }
            return false
        }

        if (state.recoveryChallengeId.isBlank()) {
            val msg = "Verification session expired. Request a new code to continue."
            _uiState.update { it.copy(otpError = msg, errorMessage = msg) }
            return false
        }

        val simError = validateActiveSimPresent(context)
        if (simError != null) {
            _uiState.update { it.copy(otpError = simError, errorMessage = simError) }
            return false
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    loadingTitle = "Verifying code",
                    loadingSubtitle = "Checking your recovery code and securing this device...",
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
                stopCountdownTimers()
                if (outcome.hasBackupVault) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            hasBackupVault = true,
                            expectedPinLength = 6,
                            pinCode = "",
                            otpCode = "",
                            otpError = null,
                            pinError = null,
                            currentStep = RestoreStep.PIN_CODE
                        )
                    }
                } else {
                    clearSensitiveInputs()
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
                if (err is OtpRateLimitException) {
                    _uiState.update { it.copy(attemptsRemaining = err.attemptsRemaining ?: 0) }
                    handleRateLimitFailure(err, isOnOtpStep = true)
                } else {
                    val msg = err.message?.takeIf { m -> m.isNotBlank() }
                        ?: "Incorrect or expired verification code."
                    val parsedAttempts = ATTEMPTS_REMAINING_REGEX.find(msg)
                        ?.groupValues
                        ?.getOrNull(1)
                        ?.toIntOrNull()
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            attemptsRemaining = parsedAttempts ?: it.attemptsRemaining,
                            otpError = msg,
                            errorMessage = msg
                        )
                    }
                }
            }
        }
        return true
    }

    // -------------------------------------------------------------------------
    // PATH A: 24 RECOVERY WORDS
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

    fun parsePastedWords(rawText: String): Int {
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
        return tokens.size.coerceAtMost(24)
    }

    fun proceedToPinFromWords(): Boolean {
        val state = _uiState.value
        val missing = state.missingWordIndices
        if (missing.isNotEmpty()) {
            val message = if (missing.size == 24) {
                "Enter all 24 recovery words in order to restore your account."
            } else {
                "Missing word${if (missing.size > 1) "s" else ""} at position${if (missing.size > 1) "s" else ""}: #${missing.take(5).joinToString(", #")}${if (missing.size > 5) "..." else ""}"
            }
            _uiState.update { it.copy(wordsError = message, errorMessage = message) }
            return false
        }

        val invalidWordIndex = state.words.indexOfFirst { word ->
            word.trim().lowercase() !in Bip39EnglishWordList.WORDS
        }
        if (invalidWordIndex >= 0) {
            val msg = "Word #${invalidWordIndex + 1} ('${state.words[invalidWordIndex]}') is not a recognized recovery word."
            _uiState.update { it.copy(wordsError = msg, errorMessage = msg) }
            return false
        }

        if (validateLookupIdentifier() == null) {
            return false
        }

        _uiState.update {
            it.copy(
                wordsError = null,
                pinError = null,
                pinCode = "",
                isPinVisible = false,
                errorMessage = null,
                recoveryPath = RecoveryPath.SOVEREIGN_WORDS,
                expectedPinLength = 8,
                currentStep = RestoreStep.PIN_CODE
            )
        }
        return true
    }

    // -------------------------------------------------------------------------
    // STEP 3: PIN UNLOCK & RECOVERY EXECUTION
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

    fun togglePinVisibility() {
        _uiState.update { it.copy(isPinVisible = !it.isPinVisible) }
    }

    fun executeRestore(context: Context, onSuccess: () -> Unit): Boolean {
        val state = _uiState.value
        val pin = state.pinCode.trim()
        val requiredLen = state.expectedPinLength

        if (pin.length != requiredLen) {
            val msg = "Enter all $requiredLen digits of your PIN (${pin.length}/$requiredLen entered)."
            _uiState.update { it.copy(pinError = msg, errorMessage = msg) }
            return false
        }

        val simError = validateActiveSimPresent(context)
        if (simError != null) {
            _uiState.update { it.copy(pinError = simError, errorMessage = simError) }
            return false
        }

        viewModelScope.launch {
            val isVaultPath = state.recoveryPath == RecoveryPath.CLOUD_VAULT_FALLBACK
            _uiState.update {
                it.copy(
                    isLoading = true,
                    loadingTitle = if (isVaultPath) "Unlocking backup" else "Restoring your account",
                    loadingSubtitle = if (isVaultPath) {
                        "Restoring your encrypted keys onto this device..."
                    } else {
                        "Verifying your 24 words, PIN, and active SIM card..."
                    },
                    pinError = null,
                    errorMessage = null
                )
            }

            if (isVaultPath) {
                accountRepository.unlockBackupVaultAfterRecovery(context, pin)
                    .onSuccess {
                        clearSensitiveInputs()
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
                        val msg = err.message?.takeIf { m -> m.isNotBlank() }
                            ?: "Incorrect 6-digit backup PIN. Check and try again."
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                loadingTitle = null,
                                loadingSubtitle = null,
                                pinError = msg,
                                errorMessage = msg
                            )
                        }
                    }
            } else {
                accountRepository.recoverWithSovereignTripleLock(
                    context = context,
                    accountIdInput = state.identifier,
                    mnemonicWords = state.words,
                    sovereignPin = pin
                ).onSuccess {
                    clearSensitiveInputs()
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
                    val msg = err.message?.takeIf { m -> m.isNotBlank() }
                        ?: "Account recovery verification failed. Check your details and try again."
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            pinError = msg,
                            errorMessage = msg
                        )
                    }
                }
            }
        }
        return true
    }

    private fun clearSensitiveInputs() {
        _uiState.update {
            it.copy(
                words = List(24) { "" },
                pinCode = "",
                otpCode = "",
                isPinVisible = false
            )
        }
    }

    // -------------------------------------------------------------------------
    // NAVIGATION
    // -------------------------------------------------------------------------

    fun handleBackNavigation(onExitToWelcome: () -> Unit) {
        when (_uiState.value.currentStep) {
            RestoreStep.ACCOUNT_LOOKUP -> {
                stopCountdownTimers()
                onExitToWelcome()
            }
            RestoreStep.WORDS_24 -> _uiState.update {
                it.copy(currentStep = RestoreStep.ACCOUNT_LOOKUP, wordsError = null, errorMessage = null)
            }
            RestoreStep.FALLBACK_OTP -> _uiState.update {
                it.copy(
                    currentStep = RestoreStep.ACCOUNT_LOOKUP,
                    recoveryPath = RecoveryPath.SOVEREIGN_WORDS,
                    expectedPinLength = 8,
                    otpError = null,
                    errorMessage = null
                )
            }
            RestoreStep.PIN_CODE -> {
                if (_uiState.value.recoveryPath == RecoveryPath.CLOUD_VAULT_FALLBACK) {
                    _uiState.update {
                        it.copy(
                            currentStep = RestoreStep.FALLBACK_OTP,
                            pinCode = "",
                            pinError = null,
                            errorMessage = null
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            currentStep = RestoreStep.WORDS_24,
                            pinCode = "",
                            pinError = null,
                            errorMessage = null
                        )
                    }
                }
            }
            RestoreStep.RESTORING -> {}
        }
    }
}
