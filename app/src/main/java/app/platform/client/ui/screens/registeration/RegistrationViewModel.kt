package app.platform.client.ui.screens.registeration

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.platform.client.core.network.NetworkModule
import app.platform.client.repository.RegistrationRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

class RegistrationViewModel @JvmOverloads constructor(
    application: Application,
    private val repository: RegistrationRepository = RegistrationRepository()
) : AndroidViewModel(application) {

    companion object {
        private val EMAIL_REGEX = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")
        private val USERNAME_REGEX = Regex("^[a-z][a-z0-9_]{3,19}$")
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
    }

    private fun formatErrorMessage(error: Throwable, fallback: String): String {
        val baseUrl = NetworkModule.baseUrl
        return when (error) {
            is java.net.UnknownServiceException ->
                "Cleartext HTTP traffic is blocked for $baseUrl (${error.message ?: "network security policy"})."
            is java.net.ConnectException ->
                "Cannot reach identity-service at $baseUrl. Check that the backend is running and accessible from this device."
            is java.net.SocketTimeoutException ->
                "Connection to $baseUrl timed out. Verify your network and backend status, then try again."
            is java.net.UnknownHostException ->
                "Cannot resolve host for $baseUrl. Check the configured server address and internet connection."
            is java.io.IOException ->
                "Network error communicating with $baseUrl: ${error.message ?: fallback}"
            else ->
                error.message?.takeIf { it.isNotBlank() } ?: fallback
        }
    }

    private val _uiState = MutableStateFlow(RegistrationUiState())
    val uiState: StateFlow<RegistrationUiState> = _uiState.asStateFlow()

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
    // STEP 1: CONTACT INPUT
    // -------------------------------------------------------------------------

    fun onContactTypeToggle(isPhone: Boolean) {
        if (_uiState.value.isPhoneSelected != isPhone) {
            _uiState.update {
                it.copy(
                    isPhoneSelected = isPhone,
                    contactValue = "",
                    contactError = null,
                    activeError = null
                )
            }
        }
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

    fun sendVerificationCode(): Boolean {
        val state = _uiState.value
        val contact = state.contactValue.trim()

        if (contact.isBlank()) {
            val msg = if (state.isPhoneSelected) {
                "Mobile number is required to receive verification code."
            } else {
                "Email address is required to receive verification code."
            }
            _uiState.update { it.copy(contactError = msg, activeError = msg) }
            return false
        }

        if (state.isPhoneSelected) {
            val digitsOnly = contact.filter { it.isDigit() }
            if (digitsOnly.length < 10) {
                val msg = "Please enter a valid 10-digit mobile number with country code."
                _uiState.update { it.copy(contactError = msg, activeError = msg) }
                return false
            }
            if (digitsOnly.length > 15) {
                val msg = "Mobile number exceeds maximum length of 15 digits."
                _uiState.update { it.copy(contactError = msg, activeError = msg) }
                return false
            }
        } else {
            if (!EMAIL_REGEX.matches(contact)) {
                val msg = "Please enter a valid email address (e.g. name@example.com)."
                _uiState.update { it.copy(contactError = msg, activeError = msg) }
                return false
            }
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    loadingTitle = "Sending OTP...",
                    loadingSubtitle = "Connecting to identity-service at ${NetworkModule.baseUrl}",
                    contactError = null,
                    activeError = null
                )
            }

            val context = getApplication<Application>().applicationContext
            val result = repository.sendVerificationCode(context, contact)

            result.fold(
                onSuccess = { response ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            challengeId = response.challengeId,
                            currentStep = RegistrationStep.OTP_VERIFICATION
                        )
                    }
                },
                onFailure = { error ->
                    val msg = formatErrorMessage(error, "Failed to dispatch verification code.")
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            contactError = msg,
                            activeError = msg
                        )
                    }
                }
            )
        }
        return true
    }

    // -------------------------------------------------------------------------
    // STEP 2: OTP VERIFICATION, SNA & MAGIC LINK
    // -------------------------------------------------------------------------

    fun initiateAndVerifySna(): Boolean {
        val state = _uiState.value
        val contact = state.contactValue.trim()

        if (!state.isPhoneSelected) {
            val msg = "Silent Network Authentication requires a mobile phone number."
            _uiState.update { it.copy(contactError = msg, activeError = msg) }
            return false
        }
        val digitsOnly = contact.filter { it.isDigit() }
        if (contact.isBlank() || digitsOnly.length !in 10..15) {
            val msg = "Please enter a valid 10–15 digit mobile number for carrier verification."
            _uiState.update { it.copy(contactError = msg, activeError = msg) }
            return false
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    loadingTitle = "Verifying via Carrier Network...",
                    loadingSubtitle = "Running Silent Network Authentication (SNA) — no SMS code required",
                    contactError = null,
                    activeError = null
                )
            }

            val context = getApplication<Application>().applicationContext
            val result = repository.verifyPhoneViaSna(context, contact)
            result.fold(
                onSuccess = { response ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            contactValue = response.verifiedContact?.takeIf { c -> c.isNotBlank() } ?: it.contactValue,
                            registrationToken = response.registrationToken,
                            attestationNonce = response.attestationNonce,
                            contactError = null,
                            otpError = null,
                            activeError = null,
                            currentStep = RegistrationStep.PROFILE_SETUP
                        )
                    }
                },
                onFailure = { error ->
                    val msg = formatErrorMessage(
                        error,
                        "Cellular carrier check failed. Please use SMS OTP instead."
                    )
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            contactError = msg,
                            activeError = msg
                        )
                    }
                }
            )
        }
        return true
    }

    fun onMagicLinkInputChange(input: String) {
        _uiState.update { it.copy(magicLinkInput = input, otpError = null, activeError = null) }
    }

    fun verifyMagicLink(rawTokenOrUrl: String = _uiState.value.magicLinkInput): Boolean {
        val cleaned = rawTokenOrUrl.trim()
        if (cleaned.isBlank()) {
            val msg = "Please paste the email magic verification link or token."
            _uiState.update { it.copy(otpError = msg, activeError = msg) }
            return false
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    loadingTitle = "Verifying Magic Link...",
                    loadingSubtitle = "Validating signed email verification credential",
                    otpError = null,
                    activeError = null
                )
            }
            val context = getApplication<Application>().applicationContext
            val result = repository.verifyMagicLinkToken(context, cleaned)
            result.fold(
                onSuccess = { response ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            isPhoneSelected = false,
                            magicLinkInput = "",
                            registrationToken = response.registrationToken,
                            attestationNonce = response.attestationNonce,
                            otpError = null,
                            activeError = null,
                            currentStep = RegistrationStep.PROFILE_SETUP
                        )
                    }
                },
                onFailure = { error ->
                    val msg = formatErrorMessage(
                        error,
                        "Magic verification link is invalid or expired."
                    )
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            otpError = msg,
                            activeError = msg
                        )
                    }
                }
            )
        }
        return true
    }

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
        val otp = _uiState.value.otpCode.trim()
        if (otp.isBlank()) {
            val msg = "6-digit verification code is required."
            _uiState.update { it.copy(otpError = msg, activeError = msg) }
            return false
        }

        if (otp.length != 6) {
            val msg = "Please enter all 6 digits of the code (${otp.length}/6 entered)."
            _uiState.update { it.copy(otpError = msg, activeError = msg) }
            return false
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    loadingTitle = "Verifying OTP...",
                    loadingSubtitle = "Validating verification code with identity service",
                    otpError = null,
                    activeError = null
                )
            }

            val context = getApplication<Application>().applicationContext
            val challengeId = _uiState.value.challengeId
            val contact = _uiState.value.contactValue

            val result = repository.verifyOtp(context, challengeId, otp, contact)

            result.fold(
                onSuccess = { response ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            registrationToken = response.registrationToken,
                            attestationNonce = response.attestationNonce,
                            otpError = null,
                            activeError = null,
                            currentStep = RegistrationStep.PROFILE_SETUP
                        )
                    }
                },
                onFailure = { error ->
                    val msg = formatErrorMessage(
                        error,
                        "Invalid verification code. Please check your SMS or email and try again."
                    )
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loadingTitle = null,
                            loadingSubtitle = null,
                            otpError = msg,
                            activeError = msg
                        )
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
            _uiState.update { it.copy(usernameError = usernameValidationError, activeError = usernameValidationError) }
            return false
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    loadingTitle = "Checking Username...",
                    loadingSubtitle = "Validating username availability & generating 24 words",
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
                        val msg = "Username '@$user' is already taken or invalid. Please choose another."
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

                    // Generate genuine 24 BIP-39 mnemonic words (Account ID & 8-digit PIN are issued by backend on creation)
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
                    val msg = formatErrorMessage(error, "Unable to verify username availability.")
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
    // STEP 4: MASTER CREDENTIALS SETUP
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
            val msg = "Please check the box confirming you have safely written down your 24 recovery words."
            _uiState.update { it.copy(credentialsError = msg, activeError = msg) }
            return false
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    loadingTitle = "Deriving Keys...",
                    loadingSubtitle = "Deriving ML-DSA-44 & Curve25519 sovereign master credentials",
                    credentialsError = null,
                    activeError = null
                )
            }

            delay(300)

            _uiState.update {
                it.copy(
                    loadingTitle = "Securing Vault...",
                    loadingSubtitle = "Attesting hardware with Google StrongBox / TEE"
                )
            }

            val context = getApplication<Application>().applicationContext
            val state = _uiState.value
            val regToken = state.registrationToken?.trim()?.takeIf { it.isNotBlank() }
            if (regToken == null) {
                val msg = "Verification session is missing or expired. Please go back and verify your contact again."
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

            // Consume cached nonce once; clear from state so any retry requests a fresh challenge.
            val nonceForAttempt = state.attestationNonce
            _uiState.update { it.copy(attestationNonce = null) }

            val recoveryEmail = if (!state.isPhoneSelected) state.contactValue.trim() else null

            val result = repository.registerAccount(
                context = context,
                username = state.username,
                displayName = state.displayName,
                registrationToken = regToken,
                mnemonicWords = state.generated24Words,
                recoveryEmail = recoveryEmail,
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
            val msg = "Please confirm you have saved your Account ID and 8-digit Sovereign PIN before continuing."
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
                it.copy(currentStep = RegistrationStep.CONTACT_INPUT, otpError = null, activeError = null)
            }
            RegistrationStep.PROFILE_SETUP -> _uiState.update {
                it.copy(currentStep = RegistrationStep.OTP_VERIFICATION, displayNameError = null, usernameError = null, activeError = null)
            }
            RegistrationStep.CREDENTIALS_SETUP -> _uiState.update {
                it.copy(currentStep = RegistrationStep.PROFILE_SETUP, credentialsError = null, activeError = null)
            }
            RegistrationStep.REGISTERING, RegistrationStep.REGISTRATION_COMPLETE -> {}
        }
    }
}
