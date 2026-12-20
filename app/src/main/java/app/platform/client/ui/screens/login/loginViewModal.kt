package app.platform.client.ui.screens.login

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.platform.client.core.crypto.vault.BackupStoragePreferences
import app.platform.client.core.database.dao.ConversationDao
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.AuthSessionResponse
import app.platform.client.core.network.api.ChatBackupStatusResponse
import app.platform.client.core.network.api.IdentityApiService
import app.platform.client.core.network.api.LoginRequest
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.network.model.extractHttpErrorMessage
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.core.session.SessionManager
import app.platform.client.repository.AccountRepository
import app.platform.client.repository.ChatBackupConsentRequiredException
import app.platform.client.repository.ChatBackupDriveAccountMismatchException
import app.platform.client.repository.ChatBackupLocalFileRequiredException
import app.platform.client.repository.ChatBackupRepository
import app.platform.client.repository.ChatBackupWebDavCredentialsRequiredException
import app.platform.client.repository.backup.GoogleDriveAuthManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ViewModel orchestrating the Single-Screen Progressive Login Flow.
 *
 * Responsibilities:
 * 1. Mathematical length and regex validation for 10-digit Indian Mobile, E.164, Account ID, and Email.
 * 2. Bottom-to-up sheet modal state management (Strictly zero inline error banners).
 * 3. Eye visibility toggle for the Sovereign PIN (8 digits) and Duress PIN (6-8 digits).
 * 4. 6-digit OTP countdown timer and resend dispatch.
 * 5. Session authentication, hardware token persistence, and new-phone 6-digit chat backup decryption.
 */
class LoginViewModel(
    private val apiService: IdentityApiService? = null
) : ViewModel() {

    private val accountRepository = AccountRepository(apiService)
    private val chatBackupRepository = ChatBackupRepository()
    private val _uiState = MutableStateFlow(LoginUiState())
    val uiState: StateFlow<LoginUiState> = _uiState.asStateFlow()

    private var otpTimerJob: Job? = null

    companion object {
        // Crockford Base32 Charset (Excludes I, L, O, 0, 1 to eliminate visual ambiguity)
        private val CROCKFORD_BASE32_REGEX = Regex("^[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}$", RegexOption.IGNORE_CASE)
        private val CROCKFORD_RAW_REGEX = Regex("^[A-HJ-NP-Z2-9]{12}$", RegexOption.IGNORE_CASE)

        // India TRAI Standard: Exactly 10 digits starting with 6, 7, 8, or 9
        private val INDIA_MOBILE_REGEX = Regex("^[6-9]\\d{9}$")

        // Global International E.164: + followed by 7 to 15 digits total
        private val GLOBAL_E164_REGEX = Regex("^\\+[1-9]\\d{6,14}$")

        // Simplified RFC 5322 Email Pattern
        private val EMAIL_REGEX = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")
    }

    private fun getService(context: Context): IdentityApiService {
        return apiService ?: NetworkModule.getIdentityApiService(context)
    }

    // =========================================================================
    // Format Validation & Length Calculation
    // =========================================================================

    fun isTestIdentifier(input: String?): Boolean {
        if (!NetworkEnvironmentConfig.isDebugBuild || input.isNullOrBlank()) return false
        val clean = input.trim().uppercase().removePrefix("AC-").removePrefix("AC ")
        return clean == "+919999999999" || clean == "9999999999" || clean == "+91 99999 99999" ||
               clean == "TEST-8842-DEM9" || clean == "TEST8842DEM9" ||
               clean == "DEMO@LITHOQ.APP" || clean == "DEMO_USER"
    }

    /**
     * Mathematical & algorithmic identifier detection.
     * Returns the detected type and normalized string, or (UNKNOWN, null) if invalid.
     */
    fun detectAndNormalizeIdentifier(rawInput: String): Pair<IdentifierType, String?> {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) return Pair(IdentifierType.UNKNOWN, null)

        // 1. Email Check
        if (trimmed.contains("@")) {
            val email = trimmed.lowercase()
            return if (EMAIL_REGEX.matches(email)) {
                Pair(IdentifierType.EMAIL, email)
            } else {
                Pair(IdentifierType.UNKNOWN, null)
            }
        }

        // 2. Account ID Check (Crockford Base32 14 chars with hyphens or 12 raw)
        val upperInput = trimmed.uppercase().removePrefix("AC-").removePrefix("AC ")
        if (CROCKFORD_BASE32_REGEX.matches(upperInput)) {
            return Pair(IdentifierType.ACCOUNT_ID, upperInput)
        }
        val noHyphens = upperInput.replace("-", "").replace(" ", "")
        if (CROCKFORD_RAW_REGEX.matches(noHyphens)) {
            // Auto-hyphenate into standard 14-char format: XXXX-XXXX-XXXX
            val formatted = "${noHyphens.substring(0, 4)}-${noHyphens.substring(4, 8)}-${noHyphens.substring(8, 12)}"
            return Pair(IdentifierType.ACCOUNT_ID, formatted)
        }

        // 3. Mobile Number Check
        val digitsOnly = trimmed.filter { it.isDigit() }
        val hasPlus = trimmed.startsWith("+")

        // Global E.164 with '+'
        if (hasPlus) {
            val e164Candidate = "+$digitsOnly"
            if (e164Candidate.startsWith("+91")) {
                val nationalTen = e164Candidate.substring(3)
                if (nationalTen.length == 10 && INDIA_MOBILE_REGEX.matches(nationalTen)) {
                    return Pair(IdentifierType.INDIAN_MOBILE, e164Candidate)
                }
            } else if (GLOBAL_E164_REGEX.matches(e164Candidate)) {
                return Pair(IdentifierType.INTERNATIONAL_MOBILE, e164Candidate)
            }
            return Pair(IdentifierType.UNKNOWN, null)
        }

        // Domestic trunk '0' prefix (11 digits: e.g. 09876543210)
        if (digitsOnly.startsWith("0") && digitsOnly.length == 11) {
            val tenDigits = digitsOnly.substring(1)
            if (INDIA_MOBILE_REGEX.matches(tenDigits)) {
                return Pair(IdentifierType.INDIAN_MOBILE, "+91$tenDigits")
            }
        }

        // India standard 10 digits without country code (e.g. 9876543210)
        if (digitsOnly.length == 10 && INDIA_MOBILE_REGEX.matches(digitsOnly)) {
            return Pair(IdentifierType.INDIAN_MOBILE, "+91$digitsOnly")
        }

        // India 12 digits starting with '91' (e.g. 919876543210)
        if (digitsOnly.startsWith("91") && digitsOnly.length == 12) {
            val tenDigits = digitsOnly.substring(2)
            if (INDIA_MOBILE_REGEX.matches(tenDigits)) {
                return Pair(IdentifierType.INDIAN_MOBILE, "+$digitsOnly")
            }
        }

        return Pair(IdentifierType.UNKNOWN, null)
    }

    // =========================================================================
    // User Input Event Handlers
    // =========================================================================

    fun showSimPermissionRequiredModal() {
        _uiState.update {
            it.copy(
                activeBottomSheet = LoginBottomSheetType.INVALID_FORMAT,
                bottomSheetTitle = "Phone Permission Required",
                bottomSheetDescription = "Grant Phone permission so Lithoq can verify that your registered SIM card is active in this device."
            )
        }
    }

    private fun checkActiveSimForLogin(context: Context, contactOrIdentifier: String?): Pair<String, String>? {
        val id = contactOrIdentifier?.trim()
        if (isTestIdentifier(id) || _uiState.value.challengeId == "ui-test-challenge-id") {
            return null
        }
        if (!SimBindingManager.hasPhoneStatePermission(context)) {
            return "Phone Permission Required" to "Grant Phone permission to verify your active SIM card before signing in."
        }
        SimBindingManager.invalidateCache()
        val snap = SimBindingManager.getSnapshot(context, forceRefresh = true)
        if (!snap.permissionGranted || !snap.simPresent || snap.simState == "ABSENT") {
            return "Active SIM Card Required" to "No active SIM card detected. Insert your registered SIM card into this phone to sign in."
        }
        if (!id.isNullOrBlank()) {
            val (type, normalized) = detectAndNormalizeIdentifier(id)
            if (type == IdentifierType.INDIAN_MOBILE || type == IdentifierType.INTERNATIONAL_MOBILE) {
                val expectedMsisdnHash = SimBindingManager.normalizePhoneMsisdnHash(normalized)
                val anyBlankSlot = snap.slotMsisdnHashes.any { it.isBlank() }
                val hasSlotMsisdn = snap.slotMsisdnHashes.any { it.isNotBlank() } || !snap.msisdnHash.isNullOrBlank()
                val matches = expectedMsisdnHash != null && (
                    snap.msisdnHash.equals(expectedMsisdnHash, ignoreCase = true) ||
                        snap.slotMsisdnHashes.any { it.equals(expectedMsisdnHash, ignoreCase = true) }
                    )
                val ambiguousDualSim = snap.slotFingerprintHashes.size > 1 && anyBlankSlot
                if (!ambiguousDualSim && hasSlotMsisdn && expectedMsisdnHash != null && !matches) {
                    return "Wrong SIM Card" to "The SIM card inserted in this phone belongs to a different mobile number. Only the registered SIM can access this account."
                }
            }
        }
        return null
    }

    fun onIdentifierChanged(value: String) {
        val (detected, _) = detectAndNormalizeIdentifier(value)
        _uiState.update {
            it.copy(
                identifier = value,
                detectedType = detected
            )
        }
    }

    fun onPinChanged(value: String) {
        val filtered = value.filter { it.isDigit() }.take(8)
        _uiState.update { it.copy(pin = filtered) }
    }

    fun togglePinVisibility() {
        _uiState.update { it.copy(isPinVisible = !it.isPinVisible) }
    }

    fun onOtpChanged(value: String) {
        val filtered = value.filter { it.isDigit() }.take(6)
        _uiState.update { it.copy(otpCode = filtered) }
    }

    fun onMagicLinkChanged(value: String) {
        _uiState.update { it.copy(magicLinkInput = value) }
    }

    /**
     * One-Click Email Magic Login Link (GET /api/v1/auth/magic-login?token=<magicToken>):
     * Validates the signed magic token, caches loginToken, and advances to the
     * 8-digit Sovereign PIN step without requiring an SMS/Email OTP.
     */
    fun verifyMagicLoginLink(context: Context, rawTokenOrUrl: String = _uiState.value.magicLinkInput) {
        val trimmed = rawTokenOrUrl.trim()
        if (trimmed.isBlank()) {
            _uiState.update {
                it.copy(
                    activeBottomSheet = LoginBottomSheetType.REQUIRED_FIELD_EMPTY,
                    bottomSheetTitle = "Magic Link Required",
                    bottomSheetDescription = "Please paste your email magic login link or token."
                )
            }
            return
        }

        val simBlock = checkActiveSimForLogin(context, _uiState.value.identifier)
        if (simBlock != null) {
            _uiState.update {
                it.copy(
                    activeBottomSheet = LoginBottomSheetType.INVALID_FORMAT,
                    bottomSheetTitle = simBlock.first,
                    bottomSheetDescription = simBlock.second
                )
            }
            return
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeBottomSheet = LoginBottomSheetType.PROCESSING,
                    bottomSheetTitle = "Verifying Magic Link",
                    bottomSheetDescription = "Validating 1-click authentication token...",
                    processingStep = 1
                )
            }

            when (val res = accountRepository.verifyMagicLoginToken(context, trimmed)) {
                is NetworkResult.Success -> {
                    val token = res.data.loginToken.orEmpty().trim()
                    if (token.isBlank()) {
                        _uiState.update {
                            it.copy(
                                activeBottomSheet = LoginBottomSheetType.INVALID_FORMAT,
                                bottomSheetTitle = "Invalid Magic Token",
                                bottomSheetDescription = "Server did not return a login credential."
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                loginToken = token,
                                magicLinkInput = "",
                                currentStep = LoginStep.PIN_INPUT,
                                activeBottomSheet = LoginBottomSheetType.NONE
                            )
                        }
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            activeBottomSheet = LoginBottomSheetType.EXPIRED_OTP,
                            bottomSheetTitle = "Magic Link Invalid or Expired",
                            bottomSheetDescription = res.message
                        )
                    }
                }
            }
        }
    }

    // =========================================================================
    // Step 1: Identifier Submission
    // =========================================================================

    fun submitIdentifier(context: Context) {
        val currentIdentifier = _uiState.value.identifier.trim()

        // 1. Required Field Validation
        if (currentIdentifier.isBlank()) {
            _uiState.update {
                it.copy(
                    activeBottomSheet = LoginBottomSheetType.REQUIRED_FIELD_EMPTY,
                    bottomSheetTitle = "Required Field",
                    bottomSheetDescription = "Please enter your Account ID, Mobile Number, or Email to continue."
                )
            }
            return
        }

        // 2. Format Validation
        val (type, normalized) = detectAndNormalizeIdentifier(currentIdentifier)
        val isTestMode = isTestIdentifier(currentIdentifier) || isTestIdentifier(normalized)

        if (isTestMode) {
            viewModelScope.launch {
                _uiState.update {
                    it.copy(
                        activeBottomSheet = LoginBottomSheetType.PROCESSING,
                        bottomSheetTitle = "Verifying Identifier",
                        bottomSheetDescription = "Initializing UI testing session...",
                        processingStep = 1
                    )
                }
                delay(300)
                _uiState.update {
                    it.copy(
                        challengeId = "ui-test-challenge-id",
                        maskedContact = "+91 99999 99999",
                        currentStep = LoginStep.PIN_INPUT,
                        activeBottomSheet = LoginBottomSheetType.NONE
                    )
                }
            }
            return
        }

        if (type == IdentifierType.UNKNOWN || normalized == null) {
            _uiState.update {
                it.copy(
                    activeBottomSheet = LoginBottomSheetType.INVALID_FORMAT,
                    bottomSheetTitle = "Invalid Format",
                    bottomSheetDescription = "The identifier entered does not match a valid 10-digit Mobile Number, Email, or 14-char Account ID."
                )
            }
            return
        }

        val simBlock = checkActiveSimForLogin(context, normalized)
        if (simBlock != null) {
            _uiState.update {
                it.copy(
                    activeBottomSheet = LoginBottomSheetType.INVALID_FORMAT,
                    bottomSheetTitle = simBlock.first,
                    bottomSheetDescription = simBlock.second
                )
            }
            return
        }

        // 3. Backend Verification & Dispatch OTP
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeBottomSheet = LoginBottomSheetType.PROCESSING,
                    bottomSheetTitle = "Verifying Identifier",
                    bottomSheetDescription = "Checking sovereign identity registry...",
                    processingStep = 1
                )
            }

            try {
                val service = getService(context)
                val response = service.sendLoginOtp(mapOf("contact" to normalized))

                if (response.isSuccessful && response.body() != null) {
                    val body = response.body()!!
                    _uiState.update {
                        it.copy(
                            challengeId = body.challengeId ?: "",
                            maskedContact = body.maskedContact ?: normalized,
                            pendingAccountStatus = body.accountStatus,
                            currentStep = LoginStep.PIN_INPUT,
                            activeBottomSheet = LoginBottomSheetType.NONE
                        )
                    }
                } else if (response.code() == 404) {
                    _uiState.update {
                        it.copy(
                            activeBottomSheet = LoginBottomSheetType.ACCOUNT_NOT_FOUND,
                            bottomSheetTitle = "Account Not Registered",
                            bottomSheetDescription = "We couldn't find an account matching this identifier. Please verify your details or create a new sovereign account."
                        )
                    }
                } else {
                    val err = extractHttpErrorMessage(response, "Failed to verify identifier.")
                    _uiState.update {
                        it.copy(
                            activeBottomSheet = LoginBottomSheetType.INVALID_FORMAT,
                            bottomSheetTitle = "Sign In Unavailable",
                            bottomSheetDescription = err
                        )
                    }
                }
            } catch (e: Exception) {
                // If offline or network unavailable, handle gracefully
                _uiState.update {
                    it.copy(
                        activeBottomSheet = LoginBottomSheetType.ACCOUNT_NOT_FOUND,
                        bottomSheetTitle = "Connection Error",
                        bottomSheetDescription = e.localizedMessage ?: "Unable to connect to sovereign verification service."
                    )
                }
            }
        }
    }

    // =========================================================================
    // Step 2: 8-digit Sovereign PIN Submission
    // =========================================================================

    fun submitPin(context: Context? = null) {
        val pin = _uiState.value.pin

        if (pin.isBlank() || pin.length < 6) {
            _uiState.update {
                it.copy(
                    activeBottomSheet = LoginBottomSheetType.REQUIRED_FIELD_EMPTY,
                    bottomSheetTitle = "PIN Required",
                    bottomSheetDescription = "Please enter your account PIN to continue."
                )
            }
            return
        }

        // If the user verified via 1-click GET /api/v1/auth/magic-login, complete POST /login immediately
        val cachedLoginToken = _uiState.value.loginToken.trim()
        if (cachedLoginToken.isNotBlank() && context != null) {
            completeLoginWithToken(context, cachedLoginToken, pin)
            return
        }

        val isTestMode = isTestIdentifier(_uiState.value.identifier) || _uiState.value.challengeId == "ui-test-challenge-id"
        if (isTestMode) {
            _uiState.update {
                it.copy(
                    activeBottomSheet = LoginBottomSheetType.PROCESSING,
                    bottomSheetTitle = "Verifying PIN",
                    bottomSheetDescription = "Validating sovereign hardware credentials...",
                    processingStep = 2
                )
            }
            viewModelScope.launch {
                delay(300)
                _uiState.update {
                    it.copy(
                        currentStep = LoginStep.OTP_INPUT,
                        activeBottomSheet = LoginBottomSheetType.NONE
                    )
                }
                startOtpCountdown()
            }
            return
        }

        // Prefer Silent Network Auth (carrier check over active SIM cellular data) before falling back to SMS OTP
        _uiState.update {
            it.copy(
                activeBottomSheet = LoginBottomSheetType.PROCESSING,
                bottomSheetTitle = "Verifying PIN & SIM",
                bottomSheetDescription = "Checking cellular carrier identity on your active SIM...",
                processingStep = 2
            )
        }

        viewModelScope.launch {
            if (context != null) {
                val (_, normalizedTarget) = detectAndNormalizeIdentifier(_uiState.value.identifier)
                val snaLoginToken = tryVerifySameNumberViaSna(context, normalizedTarget)
                if (!snaLoginToken.isNullOrBlank()) {
                    _uiState.update {
                        it.copy(
                            loginToken = snaLoginToken,
                            bottomSheetTitle = "Cellular Verified",
                            bottomSheetDescription = "Completing SIM-bound authentication...",
                            processingStep = 3
                        )
                    }
                    try {
                        executeAuthenticatedLogin(getService(context), context, snaLoginToken, pin)
                    } catch (e: Exception) {
                        _uiState.update {
                            it.copy(
                                activeBottomSheet = LoginBottomSheetType.WRONG_PIN,
                                bottomSheetTitle = "Authentication Failed",
                                bottomSheetDescription = e.localizedMessage ?: "Unable to complete login."
                            )
                        }
                    }
                    return@launch
                }
            } else {
                delay(350)
            }
            _uiState.update {
                it.copy(
                    currentStep = LoginStep.OTP_INPUT,
                    activeBottomSheet = LoginBottomSheetType.NONE
                )
            }
            startOtpCountdown()
        }
    }

    private suspend fun tryVerifySameNumberViaSna(context: Context, normalizedTarget: String?): String? {
        if (normalizedTarget.isNullOrBlank() || normalizedTarget.contains("@")) {
            return null
        }
        return try {
            val service = getService(context)
            val initRes = service.initiateAuthSna(mapOf("contact" to normalizedTarget))
            if (!initRes.isSuccessful || initRes.body() == null) {
                return null
            }
            val sna = initRes.body()!!
            val checkUrl = app.platform.client.repository.RegistrationRepository.resolveSnaCheckUrl(
                sna.checkUrl,
                sna.snaSessionId
            )
            val cellularMatched = app.platform.client.repository.RegistrationRepository.triggerCallbackOverCellular(
                context,
                checkUrl
            )
            if (!cellularMatched) {
                return null
            }
            val verifyRes = service.verifyAuthSna(mapOf("snaSessionId" to sna.snaSessionId))
            if (verifyRes.isSuccessful) {
                verifyRes.body()?.loginToken?.takeIf { it.isNotBlank() }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    // =========================================================================
    // Step 3: 6-digit OTP Submission & Final Login
    // =========================================================================

    fun submitOtp(context: Context) {
        val otp = _uiState.value.otpCode

        if (otp.isBlank() || otp.length < 6) {
            _uiState.update {
                it.copy(
                    activeBottomSheet = LoginBottomSheetType.REQUIRED_FIELD_EMPTY,
                    bottomSheetTitle = "Code Required",
                    bottomSheetDescription = "Please enter the 6-digit verification code sent to your contact."
                )
            }
            return
        }

        val isTestMode = NetworkEnvironmentConfig.isDebugBuild && (
            isTestIdentifier(_uiState.value.identifier) ||
            _uiState.value.challengeId == "ui-test-challenge-id" ||
            otp == "123456"
        )

        if (isTestMode) {
            viewModelScope.launch {
                _uiState.update {
                    it.copy(
                        activeBottomSheet = LoginBottomSheetType.PROCESSING,
                        bottomSheetTitle = "Finalizing Session",
                        bottomSheetDescription = "Minting hardware-bound sovereign keys...",
                        processingStep = 3
                    )
                }
                delay(350)
                val testSession = AuthSessionResponse(
                    sessionId = java.util.UUID.randomUUID().toString(),
                    accountId = "TEST-8842-DEM9",
                    username = "demo_user",
                    deviceType = "ANDROID",
                    accessToken = "test_sovereign_jwt_access_token_2026",
                    tokenType = "Bearer",
                    refreshToken = "test_sovereign_refresh_token_2026",
                    expiresAt = "2099-12-31T23:59:59Z",
                    recoveryPin = "88219034",
                    sovereignPin = "88219034"
                )
                SessionManager.getInstance(context).saveSession(testSession)
                _uiState.update {
                    it.copy(
                        currentStep = LoginStep.SUCCESS,
                        activeBottomSheet = LoginBottomSheetType.NONE
                    )
                }
            }
            return
        }

        if (!isTestMode) {
            val simBlock = checkActiveSimForLogin(context, _uiState.value.identifier)
            if (simBlock != null) {
                _uiState.update {
                    it.copy(
                        activeBottomSheet = LoginBottomSheetType.INVALID_FORMAT,
                        bottomSheetTitle = simBlock.first,
                        bottomSheetDescription = simBlock.second
                    )
                }
                return
            }
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeBottomSheet = LoginBottomSheetType.PROCESSING,
                    bottomSheetTitle = "Finalizing Session",
                    bottomSheetDescription = "Minting hardware-bound sovereign keys...",
                    processingStep = 3
                )
            }

            try {
                val service = getService(context)
                val verifyRes = service.verifyLoginOtp(
                    mapOf(
                        "challengeId" to _uiState.value.challengeId,
                        "otp" to otp
                    )
                )

                if (verifyRes.isSuccessful && verifyRes.body() != null) {
                    val loginToken = verifyRes.body()!!.loginToken ?: ""
                    executeAuthenticatedLogin(service, context, loginToken, _uiState.value.pin)
                } else {
                    val err = verifyRes.errorBody()?.string() ?: ""
                    if (err.contains("expired", ignoreCase = true)) {
                        _uiState.update {
                            it.copy(
                                activeBottomSheet = LoginBottomSheetType.EXPIRED_OTP,
                                bottomSheetTitle = "Code Expired",
                                bottomSheetDescription = "This verification code has expired. Please tap 'Resend Code' to request a new one."
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                activeBottomSheet = LoginBottomSheetType.WRONG_OTP,
                                bottomSheetTitle = "Invalid Code",
                                bottomSheetDescription = "The 6-digit verification code you entered is incorrect. Please check and try again."
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        activeBottomSheet = LoginBottomSheetType.WRONG_OTP,
                        bottomSheetTitle = "Verification Failed",
                        bottomSheetDescription = e.localizedMessage ?: "Unable to verify authentication code."
                    )
                }
            }
        }
    }

    private fun completeLoginWithToken(context: Context, loginToken: String, pin: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeBottomSheet = LoginBottomSheetType.PROCESSING,
                    bottomSheetTitle = "Signing In...",
                    bottomSheetDescription = "Completing hardware-attested magic link authentication...",
                    processingStep = 3
                )
            }
            try {
                executeAuthenticatedLogin(getService(context), context, loginToken, pin)
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        activeBottomSheet = LoginBottomSheetType.WRONG_PIN,
                        bottomSheetTitle = "Login Failed",
                        bottomSheetDescription = e.localizedMessage ?: "Unable to complete login."
                    )
                }
            }
        }
    }

    private suspend fun executeAuthenticatedLogin(
        service: IdentityApiService,
        context: Context,
        loginToken: String,
        pin: String
    ) {
        SimBindingManager.invalidateCache()
        val simSnapshot = SimBindingManager.getSnapshot(context, forceRefresh = true)
        if (!simSnapshot.permissionGranted || !simSnapshot.simPresent || simSnapshot.simState == "ABSENT") {
            _uiState.update {
                it.copy(
                    activeBottomSheet = LoginBottomSheetType.ACCOUNT_NOT_FOUND,
                    bottomSheetTitle = "Active SIM Required",
                    bottomSheetDescription = "Insert your registered SIM card into this phone to sign in."
                )
            }
            return
        }
        val deviceId = SessionManager.getInstance(context).getDeviceId()
        val attestationBundle = app.platform.client.core.crypto.attestation.StrongBoxAttestor
            .collectPostSignupAttestation(
                context = context,
                bindingMaterial = deviceId,
                fallbackIntegrityMaterial = "login:$deviceId",
                nonceFetcher = {
                    val chalRes = runCatching {
                        service.getAttestationChallenge(authHeader = "Bearer $loginToken")
                    }.getOrNull()
                    if (chalRes != null && chalRes.isSuccessful) {
                        chalRes.body()?.attestationNonce
                    } else {
                        null
                    }
                }
            )
        val loginRes = service.login(
            authHeader = "Bearer $loginToken",
            pinHeader = pin,
            request = LoginRequest(
                loginToken = loginToken,
                pin = pin,
                simBinding = simSnapshot.toApiPayload(),
                attestationCertificateChain = attestationBundle.certificateChainBase64.takeIf { it.isNotEmpty() },
                attestationNonce = attestationBundle.attestationNonce,
                playIntegrityToken = attestationBundle.playIntegrityToken
            )
        )

        if (loginRes.isSuccessful && loginRes.body() != null) {
            val session = loginRes.body()!!
            SessionManager.getInstance(context).saveSession(session)
            val (_, normalizedId) = detectAndNormalizeIdentifier(_uiState.value.identifier)
            SimBindingManager.pinCurrentSimLocally(
                context = context,
                accountId = session.accountId,
                snapshot = simSnapshot,
                registeredPhone = normalizedId
            )

            val isDeactivated = session.accountStatus.equals("DEACTIVATED", ignoreCase = true) ||
                _uiState.value.pendingAccountStatus.equals("DEACTIVATED", ignoreCase = true)
            if (isDeactivated) {
                _uiState.update {
                    it.copy(
                        activeBottomSheet = LoginBottomSheetType.PROCESSING,
                        bottomSheetTitle = "Reactivating Account...",
                        bottomSheetDescription = "Restoring your sovereign profile from the 30-day deactivation hold...",
                        processingStep = 3
                    )
                }
            }

            val postLoginResult = accountRepository.handlePostLoginReactivationAndKeys(
                context = context,
                session = session,
                otpAccountStatusHint = _uiState.value.pendingAccountStatus
            )

            postLoginResult.fold(
                onSuccess = {
                    if (session.duressTriggered) {
                        DuressSecurityManager.populateDecoyAfterRemoteDuress(context)
                        _uiState.update {
                            it.copy(
                                currentStep = LoginStep.SUCCESS,
                                activeBottomSheet = LoginBottomSheetType.NONE
                            )
                        }
                    } else {
                        val backupPrompt = findPendingCloudChatBackupForNewPhone(context)
                        if (backupPrompt != null) {
                            _uiState.update {
                                it.copy(
                                    pendingChatBackupStatus = backupPrompt,
                                    chatBackupPin = "",
                                    isChatBackupPinVisible = false,
                                    currentStep = LoginStep.CHAT_BACKUP_DECRYPT,
                                    activeBottomSheet = LoginBottomSheetType.NONE
                                )
                            }
                        } else {
                            _uiState.update {
                                it.copy(
                                    currentStep = LoginStep.SUCCESS,
                                    activeBottomSheet = LoginBottomSheetType.NONE
                                )
                            }
                        }
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            activeBottomSheet = LoginBottomSheetType.ACCOUNT_NOT_FOUND,
                            bottomSheetTitle = "Reactivation Unavailable",
                            bottomSheetDescription = err.message ?: "Unable to reactivate this account."
                        )
                    }
                }
            )
        } else if (loginRes.code() == 401 || loginRes.code() == 403) {
            val serverErr = extractHttpErrorMessage(loginRes, "")
            val isSimSwap = loginRes.code() == 403 && (
                serverErr.contains("SIM swap", ignoreCase = true) ||
                    serverErr.contains("SIM_SWAP", ignoreCase = true) ||
                    serverErr.contains("bound SIM", ignoreCase = true) ||
                    serverErr.contains("carrier/SIM", ignoreCase = true)
                )
            val isPinError = serverErr.contains("PIN", ignoreCase = true) &&
                !serverErr.contains("closed", ignoreCase = true) &&
                !serverErr.contains("deactivation", ignoreCase = true)
            if (isSimSwap) {
                _uiState.update {
                    it.copy(
                        activeBottomSheet = LoginBottomSheetType.ACCOUNT_NOT_FOUND,
                        bottomSheetTitle = "SIM Card Required",
                        bottomSheetDescription = serverErr.ifBlank {
                            "Only the registered SIM card for this mobile number can sign in. Insert your registered SIM or use 24-word Sovereign Recovery."
                        }
                    )
                }
            } else if (!isPinError && serverErr.isNotBlank()) {
                _uiState.update {
                    it.copy(
                        activeBottomSheet = LoginBottomSheetType.ACCOUNT_NOT_FOUND,
                        bottomSheetTitle = "Account Access Denied",
                        bottomSheetDescription = serverErr
                    )
                }
            } else {
                val remaining = (_uiState.value.pinAttemptsRemaining - 1).coerceAtLeast(0)
                if (remaining == 0) {
                    _uiState.update {
                        it.copy(
                            pinAttemptsRemaining = 0,
                            activeBottomSheet = LoginBottomSheetType.PIN_LOCKOUT,
                            bottomSheetTitle = "Account PIN Locked",
                            bottomSheetDescription = "Exceeded 5 failed PIN attempts. Sovereign Emergency Recovery is required."
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            pinAttemptsRemaining = remaining,
                            activeBottomSheet = LoginBottomSheetType.WRONG_PIN,
                            bottomSheetTitle = "Incorrect Sovereign PIN",
                            bottomSheetDescription = serverErr.ifBlank {
                                "The PIN entered is incorrect. $remaining attempts remaining before lockout."
                            }
                        )
                    }
                }
            }
        } else {
            val err = extractHttpErrorMessage(loginRes, "Login failed.")
            _uiState.update {
                it.copy(
                    activeBottomSheet = LoginBottomSheetType.WRONG_PIN,
                    bottomSheetTitle = "Authentication Failed",
                    bottomSheetDescription = err
                )
            }
        }
    }

    // =========================================================================
    // Step 4: New-Phone 6-Digit Encrypted Chat Backup Decryption
    // =========================================================================

    private suspend fun findPendingCloudChatBackupForNewPhone(
        context: Context
    ): ChatBackupStatusResponse? {
        return try {
            if (chatBackupRepository.isZeroFrictionCustodyArmed(context)) {
                return null
            }
            val hasLocalChats = withContext(Dispatchers.IO) {
                try {
                    val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                    ConversationDao(db).getAllConversations().isNotEmpty()
                } catch (_: Exception) {
                    false
                }
            }
            if (hasLocalChats) {
                return null
            }
            when (val statusRes = chatBackupRepository.getChatBackupStatus(context)) {
                is NetworkResult.Success -> {
                    val status = statusRes.data
                    if (status.configured && !status.shredded) status else null
                }
                is NetworkResult.Failure -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun onChatBackupPinChanged(value: String) {
        val filtered = value.filter { it.isDigit() }.take(6)
        _uiState.update { it.copy(chatBackupPin = filtered) }
    }

    fun toggleChatBackupPinVisibility() {
        _uiState.update { it.copy(isChatBackupPinVisible = !it.isChatBackupPinVisible) }
    }

    fun consumePendingDriveConsent() {
        _uiState.update { it.copy(pendingDriveConsentIntent = null) }
    }

    fun consumePendingLocalRestorePicker() {
        _uiState.update { it.copy(pendingLocalRestorePicker = false) }
    }

    fun onGoogleDriveConsentResult(context: Context, resultCode: Int, data: Intent?) {
        _uiState.update { it.copy(pendingDriveConsentIntent = null) }
        if (resultCode != Activity.RESULT_OK || data == null) {
            _uiState.update {
                it.copy(
                    activeBottomSheet = LoginBottomSheetType.WRONG_PIN,
                    bottomSheetTitle = "Google Drive Cancelled",
                    bottomSheetDescription = "Authorize Google Drive access to restore your encrypted chat backup."
                )
            }
            return
        }
        viewModelScope.launch {
            GoogleDriveAuthManager.parseResolutionResult(context, data).fold(
                onSuccess = { token -> submitChatBackupPin(context, driveAccessToken = token) },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            activeBottomSheet = LoginBottomSheetType.WRONG_PIN,
                            bottomSheetTitle = "Google Drive Failed",
                            bottomSheetDescription = err.message ?: "Unable to authorize Google Drive."
                        )
                    }
                }
            )
        }
    }

    fun onLocalRestoreUriSelected(context: Context, uri: Uri?) {
        _uiState.update { it.copy(pendingLocalRestorePicker = false) }
        if (uri == null) return
        submitChatBackupPin(context, localFileUri = uri)
    }

    fun onWebDavUrlChanged(value: String) {
        _uiState.update { it.copy(webDavUrlInput = value) }
    }

    fun onWebDavUsernameChanged(value: String) {
        _uiState.update { it.copy(webDavUsernameInput = value) }
    }

    fun onWebDavPasswordChanged(value: String) {
        _uiState.update { it.copy(webDavPasswordInput = value) }
    }

    fun switchGoogleAccountForChatRestore(context: Context) {
        viewModelScope.launch {
            when (val auth = GoogleDriveAuthManager.authorizeDriveAppData(context, forceAccountPicker = true)) {
                is GoogleDriveAuthManager.DriveAuthOutcome.Authorized -> {
                    _uiState.update { it.copy(showSwitchDriveAccountButton = false, activeBottomSheet = LoginBottomSheetType.NONE) }
                    submitChatBackupPin(context, driveAccessToken = auth.accessToken)
                }
                is GoogleDriveAuthManager.DriveAuthOutcome.ResolutionRequired -> {
                    _uiState.update {
                        it.copy(
                            showSwitchDriveAccountButton = false,
                            activeBottomSheet = LoginBottomSheetType.NONE,
                            pendingDriveConsentIntent = auth.pendingIntent
                        )
                    }
                }
                is GoogleDriveAuthManager.DriveAuthOutcome.Unavailable -> {
                    _uiState.update {
                        it.copy(
                            activeBottomSheet = LoginBottomSheetType.WRONG_PIN,
                            bottomSheetTitle = "Google Drive Unavailable",
                            bottomSheetDescription = auth.reason
                        )
                    }
                }
            }
        }
    }

    fun submitChatBackupPin(
        context: Context,
        driveAccessToken: String? = null,
        localFileUri: Uri? = null
    ) {
        val state = _uiState.value
        val pin = state.chatBackupPin.trim()
        if (pin.length != 6) {
            _uiState.update {
                it.copy(
                    activeBottomSheet = LoginBottomSheetType.REQUIRED_FIELD_EMPTY,
                    bottomSheetTitle = "6-Digit PIN Required",
                    bottomSheetDescription = "Enter your complete 6-digit Chat Backup PIN to download and decrypt your encrypted conversations."
                )
            }
            return
        }

        val webDavCfg = state.webDavUrlInput.trim().takeIf { it.isNotEmpty() }?.let { url ->
            val user = state.webDavUsernameInput.trim()
            val pass = state.webDavPasswordInput
            if (user.isNotEmpty() && pass.isNotEmpty()) {
                BackupStoragePreferences.WebDavConfig(url, user, pass)
            } else {
                null
            }
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    showSwitchDriveAccountButton = false,
                    activeBottomSheet = LoginBottomSheetType.PROCESSING,
                    bottomSheetTitle = "Decrypting Chats",
                    bottomSheetDescription = "Verifying archive & sealing hardware split-shares...",
                    processingStep = 3
                )
            }

            chatBackupRepository.downloadAndDecryptChatsWithPin(
                context = context,
                pin6 = pin,
                driveAccessToken = driveAccessToken,
                localFileUri = localFileUri,
                webDavOverride = webDavCfg
            ).fold(
                onSuccess = {
                    _uiState.update {
                        it.copy(
                            chatBackupPin = "",
                            pendingChatBackupStatus = null,
                            showSwitchDriveAccountButton = false,
                            showWebDavRestoreInputs = false,
                            currentStep = LoginStep.SUCCESS,
                            activeBottomSheet = LoginBottomSheetType.NONE
                        )
                    }
                },
                onFailure = { err ->
                    when (err) {
                        is ChatBackupConsentRequiredException -> {
                            _uiState.update {
                                it.copy(
                                    activeBottomSheet = LoginBottomSheetType.NONE,
                                    pendingDriveConsentIntent = err.pendingIntent
                                )
                            }
                            return@fold
                        }
                        is ChatBackupDriveAccountMismatchException -> {
                            _uiState.update {
                                it.copy(
                                    showSwitchDriveAccountButton = true,
                                    activeBottomSheet = LoginBottomSheetType.WRONG_PIN,
                                    bottomSheetTitle = "Wrong Google Account",
                                    bottomSheetDescription = err.message ?: "No backup found in this Google Drive account. Switch Google Account to pick the right one (0 PIN attempts spent)."
                                )
                            }
                            return@fold
                        }
                        is ChatBackupLocalFileRequiredException -> {
                            _uiState.update {
                                it.copy(
                                    activeBottomSheet = LoginBottomSheetType.NONE,
                                    pendingLocalRestorePicker = true
                                )
                            }
                            return@fold
                        }
                        is ChatBackupWebDavCredentialsRequiredException -> {
                            _uiState.update {
                                it.copy(
                                    showWebDavRestoreInputs = true,
                                    activeBottomSheet = LoginBottomSheetType.WRONG_PIN,
                                    bottomSheetTitle = "WebDAV Credentials Needed",
                                    bottomSheetDescription = err.message ?: "Enter your HTTPS WebDAV folder URL, username, and app password above."
                                )
                            }
                            return@fold
                        }
                    }
                    val refreshedStatus = try {
                        when (val st = chatBackupRepository.getChatBackupStatus(context)) {
                            is NetworkResult.Success -> st.data
                            else -> _uiState.value.pendingChatBackupStatus
                        }
                    } catch (_: Exception) {
                        _uiState.value.pendingChatBackupStatus
                    }
                    val msg = err.message ?: "Incorrect 6-digit Chat Backup PIN. Unable to decrypt chats."
                    val isShredded = msg.contains("shredded", ignoreCase = true) ||
                        refreshedStatus?.shredded == true
                    _uiState.update {
                        it.copy(
                            pendingChatBackupStatus = refreshedStatus,
                            activeBottomSheet = if (isShredded) {
                                LoginBottomSheetType.PIN_LOCKOUT
                            } else {
                                LoginBottomSheetType.WRONG_PIN
                            },
                            bottomSheetTitle = if (isShredded) {
                                "Chat Backup Shredded"
                            } else {
                                "Incorrect Backup PIN"
                            },
                            bottomSheetDescription = msg
                        )
                    }
                }
            )
        }
    }

    fun skipChatBackupDecrypt() {
        _uiState.update {
            it.copy(
                chatBackupPin = "",
                currentStep = LoginStep.SUCCESS,
                activeBottomSheet = LoginBottomSheetType.NONE
            )
        }
    }

    // =========================================================================
    // OTP Countdown Timer & Resend
    // =========================================================================

    private fun startOtpCountdown() {
        otpTimerJob?.cancel()
        _uiState.update { it.copy(otpCountdownSeconds = 300, isResendEnabled = false) }

        otpTimerJob = viewModelScope.launch {
            while (_uiState.value.otpCountdownSeconds > 0) {
                delay(1000)
                _uiState.update { it.copy(otpCountdownSeconds = it.otpCountdownSeconds - 1) }
            }
            _uiState.update { it.copy(isResendEnabled = true) }
        }
    }

    fun resendOtp(context: Context) {
        if (!_uiState.value.isResendEnabled) return
        startOtpCountdown()

        viewModelScope.launch {
            try {
                val service = getService(context)
                val (_, normalized) = detectAndNormalizeIdentifier(_uiState.value.identifier)
                if (normalized != null) {
                    val response = service.sendLoginOtp(mapOf("contact" to normalized))
                    if (response.isSuccessful && response.body() != null) {
                        _uiState.update { it.copy(challengeId = response.body()!!.challengeId ?: it.challengeId) }
                    }
                }
            } catch (_: Exception) {
                // Ignore silent background retry error
            }
        }
    }

    // =========================================================================
    // Step Navigation & Modal Dismiss
    // =========================================================================

    fun resetForNewFlow(prefillIdentifier: String? = null) {
        otpTimerJob?.cancel()
        otpTimerJob = null
        _uiState.value = LoginUiState()
        val trimmedPrefill = prefillIdentifier?.trim().orEmpty()
        if (trimmedPrefill.isNotBlank()) {
            onIdentifierChanged(trimmedPrefill)
        }
    }

    fun navigateBack(): Boolean {
        return when (_uiState.value.currentStep) {
            LoginStep.OTP_INPUT -> {
                _uiState.update { it.copy(currentStep = LoginStep.PIN_INPUT) }
                true
            }
            LoginStep.PIN_INPUT -> {
                _uiState.update { it.copy(currentStep = LoginStep.IDENTIFIER_INPUT) }
                true
            }
            else -> false // Delegates to activity finish / screen pop
        }
    }

    fun dismissBottomSheet() {
        _uiState.update { it.copy(activeBottomSheet = LoginBottomSheetType.NONE) }
    }

    // =========================================================================
    // UI Testing Dummy Login Support
    // =========================================================================

    fun showTestCredentialsDialog() {
        if (!NetworkEnvironmentConfig.isDebugBuild) return
        _uiState.update {
            it.copy(
                activeBottomSheet = LoginBottomSheetType.UI_TEST_CREDENTIALS,
                bottomSheetTitle = "UI Testing Credentials",
                bottomSheetDescription = "Use these pre-configured test credentials to sign into the app for UI testing without backend registration."
            )
        }
    }

    fun applyTestCredentials(context: Context, instantLogin: Boolean = false) {
        if (!NetworkEnvironmentConfig.isDebugBuild) return
        if (instantLogin) {
            _uiState.update {
                it.copy(
                    identifier = "+919999999999",
                    pin = "88219034",
                    otpCode = "123456",
                    activeBottomSheet = LoginBottomSheetType.PROCESSING,
                    bottomSheetTitle = "Instant Test Sign In",
                    bottomSheetDescription = "Initializing Sovereign Test Session...",
                    processingStep = 3
                )
            }
            viewModelScope.launch {
                delay(400)
                val testSession = AuthSessionResponse(
                    sessionId = java.util.UUID.randomUUID().toString(),
                    accountId = "TEST-8842-DEM9",
                    username = "demo_user",
                    deviceType = "ANDROID",
                    accessToken = "test_sovereign_jwt_access_token_2026",
                    tokenType = "Bearer",
                    refreshToken = "test_sovereign_refresh_token_2026",
                    expiresAt = "2099-12-31T23:59:59Z",
                    recoveryPin = "88219034",
                    sovereignPin = "88219034"
                )
                SessionManager.getInstance(context).saveSession(testSession)
                _uiState.update {
                    it.copy(
                        currentStep = LoginStep.SUCCESS,
                        activeBottomSheet = LoginBottomSheetType.NONE
                    )
                }
            }
        } else {
            when (_uiState.value.currentStep) {
                LoginStep.IDENTIFIER_INPUT -> onIdentifierChanged("+919999999999")
                LoginStep.PIN_INPUT -> onPinChanged("88219034")
                LoginStep.OTP_INPUT, LoginStep.SUCCESS -> onOtpChanged("123456")
                LoginStep.CHAT_BACKUP_DECRYPT -> onChatBackupPinChanged("123456")
            }
            dismissBottomSheet()
        }
    }
}
