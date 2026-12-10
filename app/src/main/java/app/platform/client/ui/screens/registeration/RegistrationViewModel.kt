package app.platform.client.ui.screens.registeration

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.repository.OtpRateLimitException
import app.platform.client.repository.RegistrationRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class RegistrationViewModel @JvmOverloads constructor(
    application: Application,
    private val repository: RegistrationRepository = RegistrationRepository()
) : AndroidViewModel(application) {

    companion object {
        private val USERNAME_REGEX = Regex("^[a-z][a-z0-9_]{3,19}$")
        private val ATTEMPTS_REMAINING_REGEX = Regex("(\\d+)\\s+attempt", RegexOption.IGNORE_CASE)
        private val RESERVED_USERNAMES = setOf(
            "admin", "administrator", "root", "system", "support",
            "help", "api", "auth", "security", "null", "undefined", "identity"
        )

        internal fun sanitizeUsernameInput(raw: String): String {
            return raw.removePrefix("@")
                .lowercase()
                .filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }
                .take(20)
        }

        internal fun validateUsername(raw: String): String? {
            val user = raw.trim()
            return when {
                user.isBlank() -> "Username is required (e.g. jane_doe)."
                user.first() !in 'a'..'z' -> "Username must start with a lowercase letter (a–z)."
                user.length < 4 -> "Username must be 4–20 characters long (minimum 4 characters)."
                user.length > 20 -> "Username cannot exceed 20 characters."
                !USERNAME_REGEX.matches(user) -> "Username can only use lowercase letters (a–z), numbers (0–9), and underscores (_)."
                user in RESERVED_USERNAMES -> "Username '@$user' is reserved and cannot be registered."
                else -> null
            }
        }

        internal fun formatDurationMmSs(totalSeconds: Int): String {
            val clamped = totalSeconds.coerceAtLeast(0)
            val minutes = clamped / 60
            val seconds = clamped % 60
            return String.format("%02d:%02d", minutes, seconds)
        }
    }

    private val _uiState = MutableStateFlow(RegistrationUiState())
    val uiState: StateFlow<RegistrationUiState> = _uiState.asStateFlow()

    private var resendCooldownJob: Job? = null
    private var rateLimitLockJob: Job? = null

    override fun onCleared() {
        stopCountdownTimers()
        super.onCleared()
    }

    private fun formatErrorMessage(error: Throwable, fallback: String): String {
        return when (error) {
            is java.net.UnknownServiceException ->
                "Secure connection policy blocked this request. Check your app network configuration."
            is java.net.ConnectException ->
                "Cannot reach Lithoq servers right now. Check your internet connection and try again."
            is java.net.SocketTimeoutException ->
                "The connection timed out. Check your network and try again."
            is java.net.UnknownHostException ->
                "Cannot reach Lithoq servers. Check your internet connection."
            is java.io.IOException ->
                "Network error while contacting Lithoq. Please try again."
            else -> error.message?.takeIf { it.isNotBlank() } ?: fallback
        }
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
            // Rolling 1-hour window has elapsed cleanly; restore display budgets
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

    private fun isHardSignupStopError(error: Throwable): Boolean {
        val msg = error.message?.lowercase().orEmpty()
        return msg.contains("already registered") ||
            msg.contains("already in use") ||
            msg.contains("already exists") ||
            msg.contains("sim") ||
            msg.contains("permission") ||
            msg.contains("different mobile number") ||
            msg.contains("e.164") ||
            msg.contains("rate limit") ||
            msg.contains("too many")
    }

    private fun handleRateLimitFailure(error: OtpRateLimitException, isOnOtpStep: Boolean) {
        val lockSecs = error.retryAfterSeconds.coerceAtLeast(1L).toInt()
        val msg = error.message?.takeIf { it.isNotBlank() }
            ?: "Too many verification attempts. Try again in ${formatDurationMmSs(lockSecs)}."
        _uiState.update { state ->
            state.copy(
                isLoading = false,
                loadingTitle = null,
                loadingSubtitle = null,
                resendsRemaining = error.resendsRemaining ?: state.resendsRemaining,
                attemptsRemaining = error.attemptsRemaining ?: state.attemptsRemaining,
                contactError = if (!isOnOtpStep) msg else state.contactError,
                otpError = if (isOnOtpStep) msg else state.otpError,
                activeError = msg
            )
        }
        startRateLimitLockout(lockSecs)
    }

    fun dismissError() {
        _uiState.update {
            it.copy(
                activeError = null,
                contactError = null,
                otpError = null,
                displayNameError = null,
                usernameError = null,
                credentialsError = null,
                isLoading = false,
                loadingTitle = null,
                loadingSubtitle = null
            )
        }
    }

    // -------------------------------------------------------------------------
    // STEP 1: PHONE + SIM INPUT -> AUTO CARRIER (SNA) -> AUTOMATIC SMS FALLBACK
    // -------------------------------------------------------------------------

    fun reportSimPermissionRequired() {
        val msg = "Phone State and Phone Numbers permissions are required to verify your active SIM card."
        _uiState.update { it.copy(contactError = msg, activeError = msg) }
    }

    private fun validateActiveSimForSignup(context: Context, phone: String): String? {
        if (!SimBindingManager.hasAllRequiredSimPermissions(context)) {
            return "Grant Phone State & Phone Numbers permissions so Lithoq can verify your active SIM card."
        }
        SimBindingManager.invalidateCache()
        val snap = SimBindingManager.getSnapshot(context, forceRefresh = true)
        if (!snap.permissionGranted || !snap.simPresent || snap.simState == "ABSENT") {
            return "No active SIM card detected. Insert your SIM card into this phone to register."
        }
        val expectedHash = SimBindingManager.normalizePhoneMsisdnHash(phone)
        val anyBlankSlot = snap.slotMsisdnHashes.any { it.isBlank() }
        val hasSlotMsisdn = snap.slotMsisdnHashes.any { it.isNotBlank() } || !snap.msisdnHash.isNullOrBlank()
        val matchesMsisdn = expectedHash != null && (
            snap.msisdnHash.equals(expectedHash, ignoreCase = true) ||
                snap.slotMsisdnHashes.any { it.equals(expectedHash, ignoreCase = true) }
            )
        val ambiguousDualSim = snap.slotFingerprintHashes.size > 1 && anyBlankSlot
        if (!ambiguousDualSim && hasSlotMsisdn && expectedHash != null && !matchesMsisdn) {
            return "The SIM card in this phone belongs to a different mobile number. Only your active SIM's number can register."
        }
        return null
    }

    fun onContactChange(value: String) {
        _uiState.update {
            it.copy(
                contactValue = value,
                contactError = null,
                activeError = null
            )
        }
    }

    fun continueWithPhoneVerification(isResend: Boolean = false): Boolean {
        val state = _uiState.value
        val contact = state.contactValue.trim()

        if (state.rateLimitLockSeconds > 0) {
            val msg = "Too many verification attempts. Try again in ${formatDurationMmSs(state.rateLimitLockSeconds)}."
            _uiState.update {
                it.copy(
                    contactError = if (!isResend) msg else it.contactError,
                    otpError = if (isResend) msg else it.otpError,
                    activeError = msg
                )
            }
            return false
        }

        if (isResend && (state.resendCooldownSeconds > 0 || state.resendsRemaining <= 0)) {
            return false
        }

        if (contact.isBlank()) {
            val msg = "Enter your mobile number with country code."
            _uiState.update { it.copy(contactError = msg, activeError = msg) }
            return false
        }

        val digitsOnly = contact.filter { it.isDigit() }
        if (digitsOnly.length < 10) {
            val msg = "Enter a valid 10-digit mobile number with country code."
            _uiState.update { it.copy(contactError = msg, activeError = msg) }
            return false
        }
        if (digitsOnly.length > 15) {
            val msg = "Mobile number cannot exceed 15 digits."
            _uiState.update { it.copy(contactError = msg, activeError = msg) }
            return false
        }

        val appContext = getApplication<Application>().applicationContext
        val simError = validateActiveSimForSignup(appContext, contact)
        if (simError != null) {
            _uiState.update {
                it.copy(
                    contactError = if (!isResend) simError else it.contactError,
                    otpError = if (isResend) simError else it.otpError,
                    activeError = simError
                )
            }
            return false
        }

        viewModelScope.launch {
            if (!isResend) {
                _uiState.update {
                    it.copy(
                        isLoading = true,
                        loadingTitle = "Checking mobile number",
                        loadingSubtitle = "Verifying your SIM and carrier network...",
                        contactError = null,
                        otpError = null,
                        activeError = null
                    )
                }

                // Attempt genuine cellular SNA automatically; no Wi-Fi bypass so cellular-miss falls back to SMS OTP
                val snaResult = repository.verifyPhoneViaSna(
                    context = appContext,
                    phone = contact,
                    allowDebugNonCellularFallback = false
                )
                if (snaResult.isSuccess) {
                    val response = snaResult.getOrNull()!!
                    stopCountdownTimers()
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            verifiedViaSna = true,
                            challengeId = null,
                            otpCode = "",
                            rateLimitLockSeconds = 0,
                            resendCooldownSeconds = 0,
                            contactValue = response.verifiedContact?.takeIf { c -> c.isNotBlank() } ?: it.contactValue,
                            registrationToken = response.registrationToken,
                            attestationNonce = response.attestationNonce,
                            contactError = null,
                            otpError = null,
                            activeError = null,
                            currentStep = RegistrationStep.PROFILE_SETUP
                        )
                    }
                    return@launch
                }

                val snaError = snaResult.exceptionOrNull()
                if (snaError is OtpRateLimitException) {
                    handleRateLimitFailure(snaError, isOnOtpStep = false)
                    return@launch
                }
                if (snaError != null && isHardSignupStopError(snaError)) {
                    val msg = formatErrorMessage(snaError, "Unable to verify this mobile number.")
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            contactError = msg,
                            activeError = msg
                        )
                    }
                    return@launch
                }
            }

            _uiState.update {
                it.copy(
                    isLoading = true,
                    loadingTitle = if (isResend) "Resending code" else "Sending verification code",
                    loadingSubtitle = "Sending a 6-digit SMS to your mobile number...",
                    contactError = null,
                    otpError = null,
                    activeError = null
                )
            }
            dispatchSmsOtpInternal(appContext, contact, isResend = isResend)
        }
        return true
    }

    private suspend fun dispatchSmsOtpInternal(
        appContext: Context,
        contact: String,
        isResend: Boolean
    ) {
        val result = repository.sendVerificationCode(appContext, contact)
        result.fold(
            onSuccess = { response ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        loadingTitle = null,
                        loadingSubtitle = null,
                        challengeId = response.challengeId,
                        maskedContact = response.maskedContact,
                        verifiedViaSna = false,
                        otpCode = if (isResend) "" else it.otpCode,
                        resendsRemaining = response.resendsRemaining,
                        attemptsRemaining = response.attemptsRemaining,
                        rateLimitLockSeconds = 0,
                        contactError = null,
                        otpError = null,
                        activeError = null,
                        currentStep = RegistrationStep.OTP_VERIFICATION
                    )
                }
                startResendCooldown(response.cooldownSeconds)
            },
            onFailure = { error ->
                if (error is OtpRateLimitException) {
                    handleRateLimitFailure(
                        error = error,
                        isOnOtpStep = isResend || _uiState.value.currentStep == RegistrationStep.OTP_VERIFICATION
                    )
                } else {
                    val msg = formatErrorMessage(error, "Failed to send verification SMS.")
                    val onOtpStep = isResend || _uiState.value.currentStep == RegistrationStep.OTP_VERIFICATION
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            contactError = if (!onOtpStep) msg else it.contactError,
                            otpError = if (onOtpStep) msg else it.otpError,
                            activeError = msg
                        )
                    }
                }
            }
        )
    }

    // -------------------------------------------------------------------------
    // STEP 2: OTP VERIFICATION
    // -------------------------------------------------------------------------

    fun onOtpChange(otp: String) {
        val sanitized = otp.filter { it.isDigit() }.take(6)
        _uiState.update {
            it.copy(
                otpCode = sanitized,
                otpError = null,
                activeError = null
            )
        }
    }

    fun verifyOtp(): Boolean {
        val state = _uiState.value
        if (state.rateLimitLockSeconds > 0) {
            val msg = "Too many failed attempts. Try again in ${formatDurationMmSs(state.rateLimitLockSeconds)}."
            _uiState.update { it.copy(otpError = msg, activeError = msg) }
            return false
        }

        val otp = state.otpCode.trim()
        if (otp.isBlank()) {
            val msg = "Enter the 6-digit verification code."
            _uiState.update { it.copy(otpError = msg, activeError = msg) }
            return false
        }

        if (otp.length != 6) {
            val msg = "Enter all 6 digits (${otp.length}/6 entered)."
            _uiState.update { it.copy(otpError = msg, activeError = msg) }
            return false
        }

        val appContext = getApplication<Application>().applicationContext
        val simError = validateActiveSimForSignup(appContext, state.contactValue)
        if (simError != null) {
            _uiState.update { it.copy(otpError = simError, activeError = simError) }
            return false
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    loadingTitle = "Verifying code",
                    loadingSubtitle = "Checking your 6-digit SMS verification code...",
                    otpError = null,
                    activeError = null
                )
            }

            val challengeId = _uiState.value.challengeId
            val contact = _uiState.value.contactValue

            val result = repository.verifyOtp(appContext, challengeId, otp, contact)
            result.fold(
                onSuccess = { response ->
                    stopCountdownTimers()
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            verifiedViaSna = false,
                            registrationToken = response.registrationToken,
                            attestationNonce = response.attestationNonce,
                            rateLimitLockSeconds = 0,
                            resendCooldownSeconds = 0,
                            otpError = null,
                            activeError = null,
                            currentStep = RegistrationStep.PROFILE_SETUP
                        )
                    }
                },
                onFailure = { error ->
                    if (error is OtpRateLimitException) {
                        _uiState.update { it.copy(attemptsRemaining = error.attemptsRemaining ?: 0) }
                        handleRateLimitFailure(error, isOnOtpStep = true)
                    } else {
                        val msg = formatErrorMessage(
                            error,
                            "Incorrect verification code. Check your SMS and try again."
                        )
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
                                activeError = msg
                            )
                        }
                    }
                }
            )
        }
        return true
    }

    // -------------------------------------------------------------------------
    // STEP 3: PROFILE SETUP
    // -------------------------------------------------------------------------

    fun onDisplayNameChange(name: String) {
        _uiState.update {
            it.copy(
                displayName = name,
                displayNameError = null,
                activeError = null
            )
        }
    }

    fun onUsernameChange(user: String) {
        val sanitized = sanitizeUsernameInput(user)
        _uiState.update {
            it.copy(
                username = sanitized,
                usernameError = null,
                activeError = null
            )
        }
    }

    fun proceedToCredentials(): Boolean {
        val state = _uiState.value
        val name = state.displayName.trim()
        val user = state.username.trim()

        if (name.isBlank()) {
            val msg = "Display name is required (e.g. Jane Doe)."
            _uiState.update { it.copy(displayNameError = msg, activeError = msg) }
            return false
        }

        if (name.length < 2) {
            val msg = "Display name must be at least 2 characters."
            _uiState.update { it.copy(displayNameError = msg, activeError = msg) }
            return false
        }

        val usernameValidationError = validateUsername(user)
        if (usernameValidationError != null) {
            _uiState.update {
                it.copy(
                    usernameError = usernameValidationError,
                    activeError = usernameValidationError
                )
            }
            return false
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    loadingTitle = "Checking username",
                    loadingSubtitle = "Checking availability and creating your 24 recovery words...",
                    displayNameError = null,
                    usernameError = null,
                    activeError = null
                )
            }

            val context = getApplication<Application>().applicationContext
            val availabilityResult = repository.checkUsernameAvailability(context, user)

            availabilityResult.fold(
                onSuccess = { isAvailable ->
                    if (!isAvailable) {
                        val msg = "Username '@$user' is already taken. Choose another one."
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                loadingTitle = null,
                                loadingSubtitle = null,
                                usernameError = msg,
                                activeError = msg
                            )
                        }
                        return@fold
                    }

                    val words = repository.generateMnemonic()
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            autoGeneratedAccountId = "",
                            autoGeneratedPin = "",
                            generated24Words = words,
                            hasSavedCredentials = false,
                            hasAcknowledgedIssuedPin = false,
                            currentStep = RegistrationStep.CREDENTIALS_SETUP
                        )
                    }
                },
                onFailure = { error ->
                    val msg = formatErrorMessage(error, "Unable to check username availability.")
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            usernameError = msg,
                            activeError = msg
                        )
                    }
                }
            )
        }
        return true
    }

    // -------------------------------------------------------------------------
    // STEP 4: RECOVERY BACKUP & ACCOUNT CREATION
    // -------------------------------------------------------------------------

    fun onToggleSaveCredentials(saved: Boolean) {
        _uiState.update {
            it.copy(
                hasSavedCredentials = saved,
                credentialsError = null,
                activeError = null
            )
        }
    }

    fun executeRegistration(): Boolean {
        if (!_uiState.value.hasSavedCredentials) {
            val msg = "Confirm that you have written down your 24 recovery words before continuing."
            _uiState.update { it.copy(credentialsError = msg, activeError = msg) }
            return false
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    loadingTitle = "Creating your account",
                    loadingSubtitle = "Preparing your recovery keys...",
                    credentialsError = null,
                    activeError = null
                )
            }

            delay(250)

            _uiState.update {
                it.copy(
                    loadingTitle = "Securing your vault",
                    loadingSubtitle = "Protecting this device with hardware security..."
                )
            }

            val context = getApplication<Application>().applicationContext
            val state = _uiState.value
            val regToken = state.registrationToken?.trim()?.takeIf { it.isNotBlank() }
            if (regToken == null) {
                val msg = "Verification session expired. Go back and verify your mobile number again."
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        loadingTitle = null,
                        loadingSubtitle = null,
                        credentialsError = msg,
                        activeError = msg
                    )
                }
                return@launch
            }

            val nonceForAttempt = state.attestationNonce
            _uiState.update { it.copy(attestationNonce = null) }

            val result = repository.registerAccount(
                context = context,
                username = state.username,
                displayName = state.displayName,
                registrationToken = regToken,
                mnemonicWords = state.generated24Words,
                recoveryEmail = null,
                attestationNonce = nonceForAttempt
            )

            result.fold(
                onSuccess = { session ->
                    val returnedPin = (session.recoveryPin ?: session.sovereignPin).orEmpty().trim()
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            autoGeneratedAccountId = session.accountId,
                            autoGeneratedPin = returnedPin,
                            hasAcknowledgedIssuedPin = false,
                            currentStep = RegistrationStep.REGISTRATION_COMPLETE
                        )
                    }
                },
                onFailure = { error ->
                    val msg = formatErrorMessage(error, "Account registration failed. Please try again.")
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            credentialsError = msg,
                            activeError = msg
                        )
                    }
                }
            )
        }
        return true
    }

    fun onToggleAcknowledgeIssuedPin(acknowledged: Boolean) {
        _uiState.update {
            it.copy(
                hasAcknowledgedIssuedPin = acknowledged,
                credentialsError = null,
                activeError = null
            )
        }
    }

    fun completeOnboarding(onSuccess: () -> Unit): Boolean {
        if (!_uiState.value.hasAcknowledgedIssuedPin) {
            val msg = "Confirm you have saved your Account ID and 8-digit Vault PIN before entering Lithoq."
            _uiState.update { it.copy(credentialsError = msg, activeError = msg) }
            return false
        }
        onSuccess()
        return true
    }

    // -------------------------------------------------------------------------
    // NAVIGATION
    // -------------------------------------------------------------------------

    fun handleBackNavigation(onExitToWelcome: () -> Unit) {
        when (_uiState.value.currentStep) {
            RegistrationStep.CONTACT_INPUT -> onExitToWelcome()
            RegistrationStep.OTP_VERIFICATION -> _uiState.update {
                it.copy(
                    currentStep = RegistrationStep.CONTACT_INPUT,
                    otpError = null,
                    activeError = null
                )
            }
            RegistrationStep.PROFILE_SETUP -> _uiState.update {
                it.copy(
                    currentStep = if (it.verifiedViaSna) {
                        RegistrationStep.CONTACT_INPUT
                    } else {
                        RegistrationStep.OTP_VERIFICATION
                    },
                    displayNameError = null,
                    usernameError = null,
                    activeError = null
                )
            }
            RegistrationStep.CREDENTIALS_SETUP -> _uiState.update {
                it.copy(
                    currentStep = RegistrationStep.PROFILE_SETUP,
                    credentialsError = null,
                    activeError = null
                )
            }
            RegistrationStep.REGISTERING, RegistrationStep.REGISTRATION_COMPLETE -> {}
        }
    }
}
