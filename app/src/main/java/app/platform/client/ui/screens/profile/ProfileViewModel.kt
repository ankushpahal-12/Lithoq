package app.platform.client.ui.screens.profile

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.platform.client.core.crypto.AvatarSyncManager
import app.platform.client.core.database.security.HardwareBiometricUnlocker
import app.platform.client.core.network.api.FileTransferRateLimiter
import app.platform.client.core.network.api.TransferDirection
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.core.session.SessionManager
import app.platform.client.repository.AccountRepository
import app.platform.client.ui.screens.chat.components.ChatFileHelper
import app.platform.client.ui.screens.chat.components.FileTransferErrorMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * ViewModel managing real Sovereign Profile state, Display Name editing,
 * Recovery Email binding, 2-step Contact Number/Email Migration,
 * and Circular E2EE Avatar privacy/rotation controls.
 */
class ProfileViewModel(
    private val accountRepository: AccountRepository = AccountRepository()
) : ViewModel() {

    private val _uiState = MutableStateFlow(ProfileUiState())
    val uiState: StateFlow<ProfileUiState> = _uiState.asStateFlow()

    private val emailRegex = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

    // Transient RAM-only handles for active preview sheet so Privacy Shield toggle re-scrubs live
    private var lastPickedUri: Uri? = null
    private var lastPickedMime: String = "image/jpeg"
    private var lastPickedBitmap: Bitmap? = null

    fun loadProfile(context: Context) {
        viewModelScope.launch {
            try {
                val sessionManager = SessionManager.getInstance(context)
                val cachedSessionId = sessionManager.getAccountId()
                val cachedSessionUser = sessionManager.getUsername()
                val isDemo = app.platform.client.core.network.NetworkEnvironmentConfig.isDebugBuild &&
                    (cachedSessionId == "TEST-8842-DEM9" ||
                        sessionManager.getAccessToken()?.startsWith("test_") == true)

                val localAccount = accountRepository.getAccount(context)
                val duressHidden = DuressSecurityManager.isDuressModeActive(context) ||
                    localAccount?.isPanicLocked == true
                val effectiveAccountId = localAccount?.accountId ?: cachedSessionId.orEmpty()
                val rawUsername = localAccount?.username ?: cachedSessionUser.orEmpty()
                val formattedUsername = formatHandle(rawUsername)

                val cachedDisplayName = localAccount?.displayName?.takeIf { it.isNotBlank() }
                    ?: sessionManager.getDisplayName()?.takeIf { it.isNotBlank() }
                    ?: when {
                        isDemo -> "Demo User"
                        rawUsername.isNotBlank() -> rawUsername
                            .removePrefix("@")
                            .replace('_', ' ')
                            .replaceFirstChar { it.uppercase() }
                        else -> "Lithoq User"
                    }

                val cachedContact = sessionManager.getPrimaryContact()?.takeIf { it.isNotBlank() }
                    ?: if (isDemo) "+91 99999 99999" else "Verified on server"

                val cachedRecovery = localAccount?.recoveryEmail?.takeIf { it.isNotBlank() }
                    ?: sessionManager.getRecoveryEmail()?.takeIf { it.isNotBlank() }
                    ?: "Not configured"

                _uiState.update {
                    it.copy(
                        accountId = effectiveAccountId.ifBlank { "UNLINKED" },
                        username = formattedUsername.ifBlank { "@user" },
                        displayName = cachedDisplayName,
                        contactNumber = cachedContact,
                        emailId = cachedRecovery,
                        accountStatus = if (isDemo) "UI TEST MODE" else "ACTIVE",
                        isDemoMode = isDemo,
                        isLoading = !isDemo && effectiveAccountId.isNotBlank(),
                        avatarLocalPath = if (duressHidden) null else localAccount?.avatarLocalPath,
                        avatarVisibility = localAccount?.avatarVisibility ?: it.avatarVisibility,
                        avatarRotateDays = localAccount?.avatarRotateDays ?: it.avatarRotateDays,
                        isDuressHidden = duressHidden
                    )
                }

                if (isDemo) {
                    _uiState.update { it.copy(isLoading = false) }
                    return@launch
                }

                when (val result = accountRepository.syncProfileWithServer(context)) {
                    is NetworkResult.Success -> {
                        val fresh = result.data
                        val refreshedLocal = accountRepository.getAccount(context)
                        val hiddenNow = DuressSecurityManager.isDuressModeActive(context) ||
                            refreshedLocal?.isPanicLocked == true
                        _uiState.update {
                            it.copy(
                                accountId = fresh.accountId,
                                username = formatHandle(fresh.username),
                                displayName = fresh.displayName,
                                contactNumber = fresh.maskedContact?.takeIf { c -> c.isNotBlank() } ?: it.contactNumber,
                                contactType = fresh.contactType,
                                emailId = fresh.maskedRecoveryEmail?.takeIf { e -> e.isNotBlank() } ?: "Not configured",
                                accountStatus = fresh.status,
                                createdAtDisplay = formatMemberSince(fresh.createdAt),
                                avatarVisibility = fresh.avatarVisibility.ifBlank { it.avatarVisibility },
                                avatarLocalPath = if (hiddenNow) null else refreshedLocal?.avatarLocalPath ?: it.avatarLocalPath,
                                isDuressHidden = hiddenNow,
                                isLoading = false
                            )
                        }
                    }
                    is NetworkResult.Failure -> {
                        _uiState.update { it.copy(isLoading = false) }
                    }
                }
            } catch (_: Throwable) {
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Display Name Editing
    // -------------------------------------------------------------------------

    fun openEditNameDialog() {
        _uiState.update {
            it.copy(
                isEditNameDialogOpen = true,
                tempDisplayName = it.displayName
            )
        }
    }

    fun closeEditNameDialog() {
        _uiState.update { it.copy(isEditNameDialogOpen = false) }
    }

    fun onTempDisplayNameChange(newName: String) {
        _uiState.update { it.copy(tempDisplayName = newName.take(80)) }
    }

    fun saveDisplayName(context: Context) {
        val newName = _uiState.value.tempDisplayName.trim()
        if (newName.length < 2) {
            _uiState.update { it.copy(feedbackMessage = "Display name must be at least 2 characters.") }
            return
        }

        val sessionManager = SessionManager.getInstance(context)
        if (_uiState.value.isDemoMode) {
            sessionManager.saveDisplayName(newName)
            _uiState.update {
                it.copy(
                    displayName = newName,
                    isEditNameDialogOpen = false,
                    feedbackMessage = "Display name updated"
                )
            }
            return
        }

        _uiState.update { it.copy(isSaving = true) }
        viewModelScope.launch {
            val result = accountRepository.updateDisplayName(context, newName)
            _uiState.update { it.copy(isSaving = false) }
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            displayName = result.data.displayName,
                            isEditNameDialogOpen = false,
                            feedbackMessage = "Display name updated"
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(feedbackMessage = extractCleanError(result.message, "Failed to update display name."))
                    }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // QR Identity Sheet
    // -------------------------------------------------------------------------

    fun setQrSheetVisible(show: Boolean) {
        _uiState.update { it.copy(showQrSheet = show) }
    }

    // -------------------------------------------------------------------------
    // PIN-Verified Mobile Number Migration & Auto SIM-Bind Flow
    // -------------------------------------------------------------------------

    fun openContactMigrationSheet(context: Context? = null) {
        if (context != null && !_uiState.value.isDemoMode) {
            HardwareBiometricUnlocker.verifySensitiveAction(
                context = context,
                title = "Change Mobile Number",
                subtitle = "Confirm your biometric or device screen lock before entering your 8-digit Sovereign PIN",
                onVerified = { openContactMigrationSheetInternal() },
                onDenied = { reason ->
                    _uiState.update { it.copy(feedbackMessage = reason) }
                }
            )
            return
        }
        openContactMigrationSheetInternal()
    }

    private fun openContactMigrationSheetInternal() {
        SimBindingManager.endNumberChangeWindow()
        _uiState.update {
            it.copy(
                showContactMigrationSheet = true,
                contactMigrationStep = ContactMigrationStep.PIN_VERIFY,
                tempMigrationPinInput = "",
                isMigrationPinVisible = false,
                contactMigrationPermitToken = null,
                contactMigrationChallengeId = null,
                contactMigrationMaskedTarget = "",
                tempNewContactInput = "",
                tempContactOtpInput = "",
                contactMigrationError = null,
                isContactMigrating = false
            )
        }
    }

    fun closeContactMigrationSheet(context: Context? = null) {
        val state = _uiState.value
        if (state.isContactMigrating) return
        val hadActivePermit = !state.contactMigrationPermitToken.isNullOrBlank()
        if (hadActivePermit && context != null) {
            SimBindingManager.cancelNumberChangeAndLogout(context)
        } else {
            SimBindingManager.endNumberChangeWindow(context = context, recheckSim = context != null)
        }
        _uiState.update {
            it.copy(
                showContactMigrationSheet = false,
                contactMigrationStep = ContactMigrationStep.PIN_VERIFY,
                tempMigrationPinInput = "",
                isMigrationPinVisible = false,
                contactMigrationPermitToken = null,
                contactMigrationError = null
            )
        }
    }

    fun onMigrationPinChange(pin: String) {
        val digits = pin.filter { it.isDigit() }.take(8)
        _uiState.update { it.copy(tempMigrationPinInput = digits, contactMigrationError = null) }
    }

    fun toggleMigrationPinVisibility() {
        _uiState.update { it.copy(isMigrationPinVisible = !it.isMigrationPinVisible) }
    }

    fun verifyMigrationPin(context: Context) {
        val pin = _uiState.value.tempMigrationPinInput.trim()
        if (pin.length < 6) {
            _uiState.update { it.copy(contactMigrationError = "Enter your 8-digit Sovereign PIN to continue.") }
            return
        }

        if (_uiState.value.isDemoMode) {
            _uiState.update {
                it.copy(
                    contactMigrationStep = ContactMigrationStep.NEW_NUMBER_INPUT,
                    contactMigrationPermitToken = "demo-number-change-permit",
                    tempMigrationPinInput = "",
                    contactMigrationError = null
                )
            }
            return
        }

        val snap = SimBindingManager.getSnapshot(context, forceRefresh = true)
        if (!snap.permissionGranted || !snap.simPresent || snap.simState == "ABSENT") {
            _uiState.update {
                it.copy(contactMigrationError = "Keep your current registered SIM card inserted while verifying your identity.")
            }
            return
        }

        _uiState.update { it.copy(isContactMigrating = true, contactMigrationError = null) }
        viewModelScope.launch {
            val result = accountRepository.verifyPinForContactMigration(context, pin)
            _uiState.update { it.copy(isContactMigrating = false) }
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            contactMigrationStep = ContactMigrationStep.NEW_NUMBER_INPUT,
                            contactMigrationPermitToken = result.data.permitToken,
                            tempMigrationPinInput = "",
                            contactMigrationError = null
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            contactMigrationError = extractCleanError(
                                result.message,
                                "Identity verification failed. Check your Sovereign PIN."
                            )
                        )
                    }
                }
            }
        }
    }

    fun onTempNewContactChange(value: String) {
        _uiState.update { it.copy(tempNewContactInput = value, contactMigrationError = null) }
    }

    fun onTempContactOtpChange(otp: String) {
        val digits = otp.filter { it.isDigit() }.take(6)
        _uiState.update { it.copy(tempContactOtpInput = digits, contactMigrationError = null) }
    }

    fun resetContactMigrationToInput() {
        if (_uiState.value.isContactMigrating) return
        _uiState.update {
            it.copy(
                contactMigrationStep = ContactMigrationStep.NEW_NUMBER_INPUT,
                tempContactOtpInput = "",
                contactMigrationError = null
            )
        }
    }

    fun sendContactMigrationOtp(context: Context) {
        val state = _uiState.value
        val permit = state.contactMigrationPermitToken?.takeIf { it.isNotBlank() }
        if (permit == null) {
            _uiState.update {
                it.copy(
                    contactMigrationStep = ContactMigrationStep.PIN_VERIFY,
                    contactMigrationError = "Verify your Sovereign PIN before entering a new mobile number."
                )
            }
            return
        }

        val raw = state.tempNewContactInput.trim()
        val validationError = validateContactInput(raw)
        if (validationError != null) {
            _uiState.update { it.copy(contactMigrationError = validationError) }
            return
        }

        if (state.isDemoMode) {
            _uiState.update {
                it.copy(
                    contactMigrationStep = ContactMigrationStep.OTP_VERIFY,
                    contactMigrationChallengeId = "demo-contact-migration-challenge",
                    contactMigrationMaskedTarget = maskPreviewContact(raw),
                    contactMigrationError = null,
                    feedbackMessage = "Demo code sent (use 123456)"
                )
            }
            return
        }

        _uiState.update { it.copy(isContactMigrating = true, contactMigrationError = null) }
        viewModelScope.launch {
            val result = accountRepository.sendContactMigrationOtp(context, raw, permit)
            _uiState.update { it.copy(isContactMigrating = false) }
            result.onSuccess { response ->
                _uiState.update {
                    it.copy(
                        contactMigrationStep = ContactMigrationStep.OTP_VERIFY,
                        contactMigrationChallengeId = response.challengeId,
                        contactMigrationMaskedTarget = response.maskedContact,
                        contactMigrationError = null
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        contactMigrationError = extractCleanError(
                            err.message,
                            "Unable to send verification SMS to this number."
                        )
                    )
                }
            }
        }
    }

    fun verifyContactMigrationViaSna(context: Context) {
        val state = _uiState.value
        val permit = state.contactMigrationPermitToken?.takeIf { it.isNotBlank() }
        if (permit == null) {
            _uiState.update {
                it.copy(
                    contactMigrationStep = ContactMigrationStep.PIN_VERIFY,
                    contactMigrationError = "Verify your Sovereign PIN first."
                )
            }
            return
        }

        val raw = state.tempNewContactInput.trim()
        val validationError = validateContactInput(raw)
        if (validationError != null) {
            _uiState.update { it.copy(contactMigrationError = validationError) }
            return
        }

        if (state.isDemoMode) {
            val masked = maskPreviewContact(raw)
            SessionManager.getInstance(context).savePrimaryContact(masked)
            _uiState.update {
                it.copy(
                    contactNumber = masked,
                    contactType = "PHONE",
                    showContactMigrationSheet = false,
                    contactMigrationStep = ContactMigrationStep.PIN_VERIFY,
                    feedbackMessage = "Mobile number updated & SIM bound"
                )
            }
            return
        }

        _uiState.update { it.copy(isContactMigrating = true, contactMigrationError = null) }
        viewModelScope.launch {
            val snaRes = accountRepository.verifyPhoneViaSnaForContactMigration(context, raw, permit)
            val verificationToken = snaRes.getOrElse { err ->
                _uiState.update {
                    it.copy(
                        isContactMigrating = false,
                        contactMigrationError = extractCleanError(
                            err.message,
                            "Carrier cellular check failed. Use the 6-digit SMS code instead."
                        )
                    )
                }
                return@launch
            }.registrationToken

            val result = accountRepository.migrateContact(
                context = context,
                verificationToken = verificationToken,
                permitToken = permit,
                newNormalizedPhoneHint = raw
            )
            _uiState.update { it.copy(isContactMigrating = false) }
            handleMigrationCompletion(raw, result)
        }
    }

    fun confirmContactMigration(context: Context) {
        val state = _uiState.value
        val permit = state.contactMigrationPermitToken?.takeIf { it.isNotBlank() }
        if (permit == null) {
            _uiState.update {
                it.copy(
                    contactMigrationStep = ContactMigrationStep.PIN_VERIFY,
                    contactMigrationError = "Verify your Sovereign PIN first."
                )
            }
            return
        }
        val otp = state.tempContactOtpInput.trim()
        if (otp.length != 6) {
            _uiState.update { it.copy(contactMigrationError = "Enter all 6 digits of the verification code.") }
            return
        }

        if (state.isDemoMode) {
            if (otp != "123456") {
                _uiState.update { it.copy(contactMigrationError = "Enter 123456 to continue in demo mode.") }
                return
            }
            val masked = maskPreviewContact(state.tempNewContactInput.trim())
            SessionManager.getInstance(context).savePrimaryContact(masked)
            _uiState.update {
                it.copy(
                    contactNumber = masked,
                    contactType = "PHONE",
                    showContactMigrationSheet = false,
                    contactMigrationStep = ContactMigrationStep.PIN_VERIFY,
                    feedbackMessage = "Mobile number updated & SIM bound"
                )
            }
            return
        }

        _uiState.update { it.copy(isContactMigrating = true, contactMigrationError = null) }
        viewModelScope.launch {
            val raw = state.tempNewContactInput.trim()
            val result = accountRepository.verifyAndMigrateContact(
                context = context,
                challengeId = state.contactMigrationChallengeId,
                otp = otp,
                newContact = raw,
                permitToken = permit
            )
            _uiState.update { it.copy(isContactMigrating = false) }
            handleMigrationCompletion(raw, result)
        }
    }

    private fun handleMigrationCompletion(rawInput: String, result: NetworkResult<app.platform.client.core.network.api.UserProfileResponse>) {
        when (result) {
            is NetworkResult.Success -> {
                val fresh = result.data
                val feedback = when (fresh.simBindingAction) {
                    "AUTO_BOUND" -> "Mobile number updated & new SIM bound"
                    "AWAITING_NEW_SIM" -> "Mobile number updated — insert your new SIM to sign in"
                    else -> "Mobile number updated"
                }
                _uiState.update {
                    it.copy(
                        contactNumber = fresh.maskedContact?.takeIf { c -> c.isNotBlank() }
                            ?: maskPreviewContact(rawInput),
                        contactType = fresh.contactType ?: "PHONE",
                        showContactMigrationSheet = false,
                        contactMigrationStep = ContactMigrationStep.PIN_VERIFY,
                        contactMigrationPermitToken = null,
                        feedbackMessage = feedback
                    )
                }
            }
            is NetworkResult.Failure -> {
                _uiState.update {
                    it.copy(
                        contactMigrationError = extractCleanError(
                            result.message,
                            "Verification or mobile number update failed. Please try again."
                        )
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Emergency Recovery Email Actions
    // -------------------------------------------------------------------------

    fun openRecoveryEmailDialog() {
        _uiState.update {
            it.copy(
                showRecoveryEmailDialog = true,
                recoveryEmailOtpSent = false,
                recoveryEmailChallengeId = null,
                tempEmailInput = if (it.emailId != "Not configured" && !it.emailId.contains("*")) it.emailId else "",
                tempOtpInput = ""
            )
        }
    }

    fun closeRecoveryEmailDialog() {
        _uiState.update { it.copy(showRecoveryEmailDialog = false) }
    }

    fun onTempEmailChange(email: String) {
        _uiState.update { it.copy(tempEmailInput = email) }
    }

    fun onTempOtpChange(otp: String) {
        val digits = otp.filter { it.isDigit() }.take(6)
        _uiState.update { it.copy(tempOtpInput = digits) }
    }

    fun sendRecoveryEmailOtp(context: Context) {
        val email = _uiState.value.tempEmailInput.trim()
        if (!emailRegex.matches(email)) {
            _uiState.update { it.copy(feedbackMessage = "Enter a valid recovery email address.") }
            return
        }

        if (_uiState.value.isDemoMode) {
            _uiState.update {
                it.copy(
                    recoveryEmailChallengeId = "demo-recovery-email-challenge",
                    recoveryEmailOtpSent = true,
                    feedbackMessage = "Demo code sent (use 123456)"
                )
            }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true) }
            val result = accountRepository.sendRecoveryEmailOtp(context, email)
            _uiState.update { it.copy(isSaving = false) }
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            recoveryEmailChallengeId = result.data.challengeId,
                            recoveryEmailOtpSent = true,
                            feedbackMessage = "Verification code sent to $email"
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(feedbackMessage = extractCleanError(result.message, "Failed to send verification email."))
                    }
                }
            }
        }
    }

    fun confirmRecoveryEmail(context: Context) {
        val state = _uiState.value
        val otp = state.tempOtpInput.trim()
        if (otp.length != 6) {
            _uiState.update { it.copy(feedbackMessage = "Enter the 6-digit verification code.") }
            return
        }

        if (state.isDemoMode) {
            if (otp != "123456") {
                _uiState.update { it.copy(feedbackMessage = "Enter 123456 to continue in demo mode.") }
                return
            }
            val masked = maskPreviewContact(state.tempEmailInput.trim())
            SessionManager.getInstance(context).saveRecoveryEmail(masked)
            _uiState.update {
                it.copy(
                    emailId = masked,
                    showRecoveryEmailDialog = false,
                    feedbackMessage = "Recovery email updated"
                )
            }
            return
        }

        val challengeId = state.recoveryEmailChallengeId ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true) }
            val result = accountRepository.confirmRecoveryEmail(context, challengeId, otp)
            _uiState.update { it.copy(isSaving = false) }
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            emailId = result.data.maskedRecoveryEmail ?: maskPreviewContact(it.tempEmailInput.trim()),
                            showRecoveryEmailDialog = false,
                            feedbackMessage = "Recovery email saved"
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(feedbackMessage = extractCleanError(result.message, "Failed to verify OTP code."))
                    }
                }
            }
        }
    }

    fun removeRecoveryEmail(context: Context) {
        if (_uiState.value.isDemoMode) {
            SessionManager.getInstance(context).saveRecoveryEmail(null)
            _uiState.update {
                it.copy(
                    emailId = "Not configured",
                    showRecoveryEmailDialog = false,
                    feedbackMessage = "Recovery email removed."
                )
            }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true) }
            val result = accountRepository.removeRecoveryEmail(context)
            _uiState.update { it.copy(isSaving = false) }
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            emailId = "Not configured",
                            showRecoveryEmailDialog = false,
                            feedbackMessage = "Recovery email removed."
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(feedbackMessage = extractCleanError(result.message, "Failed to remove recovery email."))
                    }
                }
            }
        }
    }

    fun logout(context: Context, onComplete: () -> Unit) {
        viewModelScope.launch {
            accountRepository.logout(context)
            onComplete()
        }
    }

    fun clearFeedbackMessage() {
        _uiState.update { it.copy(feedbackMessage = null) }
    }

    // -------------------------------------------------------------------------
    // Circular Avatar & Privacy Controls
    // -------------------------------------------------------------------------

    fun openAvatarSourceSheet() {
        _uiState.update { it.copy(showAvatarSourceSheet = true) }
    }

    fun dismissAvatarSourceSheet() {
        _uiState.update { it.copy(showAvatarSourceSheet = false) }
    }

    fun onAvatarUriPicked(context: Context, uri: Uri, mimeType: String) {
        lastPickedUri = uri
        lastPickedMime = mimeType
        lastPickedBitmap = null
        _uiState.update { it.copy(showAvatarSourceSheet = false) }
        val shield = _uiState.value.privacyShieldMode
        viewModelScope.launch {
            val sanitized = withContext(Dispatchers.IO) {
                ChatFileHelper.sanitizeAvatarFromUri(
                    context = context,
                    uri = uri,
                    mimeType = mimeType,
                    privacyShieldMode = shield
                )
            }
            if (sanitized == null) {
                _uiState.update {
                    it.copy(
                        avatarUiError = FileTransferErrorMapper.fromAvatarThrowable(
                            throwable = IllegalArgumentException("Unable to decode or sanitize photo"),
                            direction = TransferDirection.UPLOAD,
                            fileLabel = "Profile photo"
                        )
                    )
                }
            } else {
                _uiState.value.pendingAvatarCleanBytes?.let { SecureZeroizer.wipe(it) }
                _uiState.update {
                    it.copy(
                        pendingAvatarCleanBytes = sanitized.cleanBytes,
                        pendingAvatarMimeType = sanitized.outputMimeType,
                        showAvatarPreviewSheet = true
                    )
                }
            }
        }
    }

    fun onAvatarCameraBitmapCaptured(context: Context, bitmap: Bitmap) {
        lastPickedBitmap = bitmap
        lastPickedUri = null
        lastPickedMime = "image/jpeg"
        _uiState.update { it.copy(showAvatarSourceSheet = false) }
        val shield = _uiState.value.privacyShieldMode
        viewModelScope.launch {
            val sanitized = withContext(Dispatchers.IO) {
                ChatFileHelper.sanitizeAvatarFromBitmap(
                    bitmap = bitmap,
                    mimeType = "image/jpeg",
                    privacyShieldMode = shield
                )
            }
            if (sanitized == null) {
                _uiState.update {
                    it.copy(
                        avatarUiError = FileTransferErrorMapper.fromAvatarThrowable(
                            throwable = IllegalArgumentException("Unable to sanitize camera photo"),
                            direction = TransferDirection.UPLOAD,
                            fileLabel = "Profile photo"
                        )
                    )
                }
            } else {
                _uiState.value.pendingAvatarCleanBytes?.let { SecureZeroizer.wipe(it) }
                _uiState.update {
                    it.copy(
                        pendingAvatarCleanBytes = sanitized.cleanBytes,
                        pendingAvatarMimeType = sanitized.outputMimeType,
                        showAvatarPreviewSheet = true
                    )
                }
            }
        }
    }

    fun togglePrivacyShield(context: Context, enabled: Boolean) {
        _uiState.update { it.copy(privacyShieldMode = enabled) }
        val uri = lastPickedUri
        val bmp = lastPickedBitmap
        if (_uiState.value.showAvatarPreviewSheet && (uri != null || bmp != null)) {
            viewModelScope.launch {
                val reSanitized = withContext(Dispatchers.IO) {
                    when {
                        uri != null -> ChatFileHelper.sanitizeAvatarFromUri(
                            context = context,
                            uri = uri,
                            mimeType = lastPickedMime,
                            privacyShieldMode = enabled
                        )
                        bmp != null -> ChatFileHelper.sanitizeAvatarFromBitmap(
                            bitmap = bmp,
                            mimeType = "image/jpeg",
                            privacyShieldMode = enabled
                        )
                        else -> null
                    }
                }
                if (reSanitized != null) {
                    _uiState.value.pendingAvatarCleanBytes?.let { SecureZeroizer.wipe(it) }
                    _uiState.update {
                        it.copy(
                            pendingAvatarCleanBytes = reSanitized.cleanBytes,
                            pendingAvatarMimeType = reSanitized.outputMimeType
                        )
                    }
                }
            }
        }
    }

    fun setRotateDaysSelection(days: Int) {
        val safe = AvatarSyncManager.normalizeRotateDays(days)
        _uiState.update { it.copy(avatarRotateDays = safe) }
    }

    fun dismissAvatarPreview() {
        _uiState.value.pendingAvatarCleanBytes?.let { SecureZeroizer.wipe(it) }
        lastPickedUri = null
        lastPickedBitmap = null
        _uiState.update {
            it.copy(
                showAvatarPreviewSheet = false,
                pendingAvatarCleanBytes = null
            )
        }
    }

    fun confirmAvatarUpload(context: Context) {
        val state = _uiState.value
        val bytes = state.pendingAvatarCleanBytes ?: return
        if (state.isUploadingAvatar) return

        val cooldown = FileTransferRateLimiter.remainingCooldownSeconds("avatar_upload")
        if (cooldown > 0) {
            _uiState.update {
                it.copy(
                    avatarUiError = FileTransferErrorMapper.formatAvatarRateLimitError(
                        retryAfterSeconds = cooldown,
                        direction = TransferDirection.UPLOAD,
                        fileLabel = "Profile photo"
                    )
                )
            }
            return
        }
        if (!FileTransferRateLimiter.tryAcquireActionTap("avatar_upload")) return

        _uiState.update { it.copy(isUploadingAvatar = true) }
        viewModelScope.launch {
            val res = AvatarSyncManager.uploadAndPublishUserAvatar(
                context = context,
                cleanImageBytes = bytes,
                visibility = state.avatarVisibility,
                rotateDays = state.avatarRotateDays
            )
            res.onSuccess { updated ->
                _uiState.value.pendingAvatarCleanBytes?.let { SecureZeroizer.wipe(it) }
                lastPickedUri = null
                lastPickedBitmap = null
                _uiState.update {
                    it.copy(
                        isUploadingAvatar = false,
                        showAvatarPreviewSheet = false,
                        pendingAvatarCleanBytes = null,
                        avatarLocalPath = updated.avatarLocalPath,
                        avatarVisibility = updated.avatarVisibility,
                        avatarRotateDays = updated.avatarRotateDays,
                        isDuressHidden = false,
                        feedbackMessage = "Profile photo updated"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isUploadingAvatar = false,
                        avatarUiError = FileTransferErrorMapper.fromAvatarThrowable(
                            throwable = err,
                            direction = TransferDirection.UPLOAD,
                            fileLabel = "Profile photo"
                        )
                    )
                }
            }
        }
    }

    fun updateAvatarVisibility(context: Context, visibility: String) {
        val state = _uiState.value
        val normalized = AvatarSyncManager.normalizeVisibility(visibility)
        if (normalized == state.avatarVisibility) return
        val cooldown = FileTransferRateLimiter.remainingCooldownSeconds("avatar_upload")
        if (cooldown > 0) {
            _uiState.update {
                it.copy(
                    avatarUiError = FileTransferErrorMapper.formatAvatarRateLimitError(
                        retryAfterSeconds = cooldown,
                        direction = TransferDirection.UPLOAD,
                        fileLabel = "Photo privacy"
                    )
                )
            }
            return
        }
        if (normalized == "EVERYONE" && state.avatarLocalPath.isNullOrBlank()) {
            _uiState.update { it.copy(feedbackMessage = "Add a profile photo before setting visibility to Everyone.") }
            return
        }
        _uiState.update { it.copy(isSaving = true) }
        viewModelScope.launch {
            val res = AvatarSyncManager.setUserAvatarPrivacyAndRotation(
                context = context,
                visibility = normalized,
                rotateDays = state.avatarRotateDays
            )
            _uiState.update { it.copy(isSaving = false) }
            res.onSuccess { updated ->
                _uiState.update {
                    it.copy(
                        avatarVisibility = updated.avatarVisibility,
                        avatarLocalPath = updated.avatarLocalPath,
                        avatarRotateDays = updated.avatarRotateDays,
                        feedbackMessage = "Photo visibility set to ${
                            when (updated.avatarVisibility) {
                                "EVERYONE" -> "Everyone"
                                "NOBODY" -> "Nobody"
                                else -> "Contacts Only"
                            }
                        }"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        avatarUiError = FileTransferErrorMapper.fromAvatarThrowable(
                            throwable = err,
                            direction = TransferDirection.UPLOAD,
                            fileLabel = "Photo privacy"
                        )
                    )
                }
            }
        }
    }

    fun updateAvatarRotateDays(context: Context, rotateDays: Int) {
        val safe = AvatarSyncManager.normalizeRotateDays(rotateDays)
        val state = _uiState.value
        val previous = state.avatarRotateDays
        if (safe == previous) return
        _uiState.update { it.copy(avatarRotateDays = safe) }
        viewModelScope.launch {
            val res = AvatarSyncManager.setUserAvatarPrivacyAndRotation(
                context = context,
                visibility = state.avatarVisibility,
                rotateDays = safe
            )
            res.onFailure { err ->
                _uiState.update {
                    it.copy(
                        avatarRotateDays = previous,
                        avatarUiError = FileTransferErrorMapper.fromAvatarThrowable(
                            throwable = err,
                            direction = TransferDirection.UPLOAD,
                            fileLabel = "Avatar rotation setting"
                        )
                    )
                }
            }
        }
    }

    fun removeAndShredUserAvatar(context: Context) {
        _uiState.update { it.copy(showAvatarSourceSheet = false, isSaving = true) }
        viewModelScope.launch {
            val res = AvatarSyncManager.removeUserAvatar(context)
            _uiState.update { it.copy(isSaving = false) }
            res.onSuccess {
                _uiState.update {
                    it.copy(
                        avatarLocalPath = null,
                        avatarRotateDays = 0,
                        feedbackMessage = "Profile photo removed"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        avatarUiError = FileTransferErrorMapper.fromAvatarThrowable(
                            throwable = err,
                            direction = TransferDirection.UPLOAD,
                            fileLabel = "Profile photo removal"
                        )
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Private @username / QR Chat PIN & Phone Discovery Controls
    // -------------------------------------------------------------------------

    private var isObservingPrivacy = false

    fun observePrivacyState(context: Context) {
        if (isObservingPrivacy) return
        isObservingPrivacy = true
        val appCtx = context.applicationContext
        viewModelScope.launch {
            SessionManager.getInstance(appCtx).privacyDiscoveryFlow.collect { snap ->
                _uiState.update {
                    it.copy(
                        phoneDiscoveryEnabled = snap.phoneDiscoveryEnabled,
                        chatPinSet = snap.chatPinSet,
                        chatPinRequired = snap.chatPinRequired,
                        qrInviteToken = snap.qrInviteToken ?: it.qrInviteToken,
                        qrAutoExpireHours = snap.qrAutoExpireHours,
                        qrExpiresAt = snap.qrExpiresAt,
                        localChatPinPreview = snap.localChatPinPreview
                    )
                }
            }
        }
    }

    fun openChatPinSheet() {
        _uiState.update {
            it.copy(
                showChatPinSheet = true,
                chatPinError = null
            )
        }
    }

    fun dismissChatPinSheet() {
        _uiState.update {
            it.copy(
                showChatPinSheet = false,
                chatPinError = null
            )
        }
    }

    fun submitChatPin(context: Context, oldPin: String?, newPin: String) {
        val state = _uiState.value
        if (state.isSavingChatPin) return
        val cleanNew = newPin.trim()
        val cleanOld = oldPin?.trim()

        if (state.isDemoMode) {
            SessionManager.getInstance(context).savePrivacyDiscovery(
                phoneDiscoveryEnabled = state.phoneDiscoveryEnabled,
                chatPinSet = true,
                chatPinRequired = state.chatPinRequired,
                qrInviteToken = state.qrInviteToken ?: "DEMO-QR-INVITE",
                qrAutoExpireHours = state.qrAutoExpireHours,
                qrExpiresAt = state.qrExpiresAt,
                localChatPinPreview = cleanNew
            )
            _uiState.update {
                it.copy(
                    chatPinSet = true,
                    localChatPinPreview = cleanNew,
                    showChatPinSheet = false,
                    chatPinError = null,
                    feedbackMessage = if (state.chatPinSet) "Chat PIN updated" else "Chat PIN saved"
                )
            }
            return
        }

        _uiState.update { it.copy(isSavingChatPin = true, chatPinError = null) }
        viewModelScope.launch {
            when (val res = accountRepository.setOrChangeChatPin(context, cleanOld, cleanNew)) {
                is NetworkResult.Success -> {
                    val wasSet = state.chatPinSet
                    _uiState.update {
                        it.copy(
                            isSavingChatPin = false,
                            showChatPinSheet = false,
                            chatPinError = null,
                            feedbackMessage = if (wasSet) "Chat PIN updated" else "Chat PIN saved"
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    val cleanMsg = extractCleanError(res.message, "Failed to update Chat PIN.")
                    val wrongOldPin = cleanMsg.contains("Current Chat PIN", ignoreCase = true) ||
                        cleanMsg.contains("incorrect", ignoreCase = true) ||
                        res is NetworkResult.Failure.RateLimited
                    _uiState.update {
                        it.copy(
                            isSavingChatPin = false,
                            chatPinError = cleanMsg,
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

    fun togglePhoneDiscovery(context: Context, enabled: Boolean) {
        val state = _uiState.value
        if (state.isUpdatingDiscovery) return

        if (state.isDemoMode) {
            SessionManager.getInstance(context).savePrivacyDiscovery(
                phoneDiscoveryEnabled = enabled,
                chatPinSet = state.chatPinSet,
                chatPinRequired = state.chatPinRequired,
                qrInviteToken = state.qrInviteToken,
                qrAutoExpireHours = state.qrAutoExpireHours,
                qrExpiresAt = state.qrExpiresAt
            )
            _uiState.update {
                it.copy(
                    phoneDiscoveryEnabled = enabled,
                    feedbackMessage = if (enabled) "Phone number discovery enabled" else "Phone number discovery disabled"
                )
            }
            return
        }

        _uiState.update { it.copy(isUpdatingDiscovery = true) }
        viewModelScope.launch {
            when (val res = accountRepository.updatePrivacyDiscovery(context, phoneDiscoveryEnabled = enabled)) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isUpdatingDiscovery = false,
                            feedbackMessage = if (res.data.phoneDiscoveryEnabled) {
                                "Phone number discovery enabled"
                            } else {
                                "Phone number discovery turned off"
                            }
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isUpdatingDiscovery = false,
                            feedbackMessage = extractCleanError(res.message, "Failed to update discovery setting.")
                        )
                    }
                }
            }
        }
    }

    fun resetQrInvite(context: Context, resetToken: Boolean = true, autoExpireHours: Int? = null) {
        val state = _uiState.value
        if (state.isResettingQr) return

        if (state.isDemoMode) {
            val newToken = if (resetToken) "DEMO-${System.currentTimeMillis()}" else state.qrInviteToken
            SessionManager.getInstance(context).savePrivacyDiscovery(
                phoneDiscoveryEnabled = state.phoneDiscoveryEnabled,
                chatPinSet = state.chatPinSet,
                chatPinRequired = state.chatPinRequired,
                qrInviteToken = newToken,
                qrAutoExpireHours = autoExpireHours ?: state.qrAutoExpireHours,
                qrExpiresAt = state.qrExpiresAt
            )
            _uiState.update {
                it.copy(
                    qrInviteToken = newToken,
                    qrAutoExpireHours = autoExpireHours ?: it.qrAutoExpireHours,
                    feedbackMessage = if (resetToken) "QR code reset" else "QR auto-reset schedule updated"
                )
            }
            return
        }

        _uiState.update { it.copy(isResettingQr = true) }
        viewModelScope.launch {
            when (val res = accountRepository.resetQrInvite(context, resetToken = resetToken, autoExpireHours = autoExpireHours)) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isResettingQr = false,
                            feedbackMessage = if (resetToken) "QR code reset" else "QR auto-reset updated"
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isResettingQr = false,
                            feedbackMessage = extractCleanError(res.message, "Failed to update QR invite.")
                        )
                    }
                }
            }
        }
    }

    fun dismissAvatarError() {
        _uiState.update { it.copy(avatarUiError = null) }
    }

    fun retryAvatarAction(context: Context) {
        _uiState.update { it.copy(avatarUiError = null) }
        if (_uiState.value.pendingAvatarCleanBytes != null) {
            confirmAvatarUpload(context)
        }
    }

    override fun onCleared() {
        _uiState.value.pendingAvatarCleanBytes?.let { SecureZeroizer.wipe(it) }
        lastPickedUri = null
        lastPickedBitmap = null
        super.onCleared()
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun formatHandle(raw: String): String {
        val clean = raw.trim()
        if (clean.isBlank()) return ""
        return if (clean.startsWith("@")) clean else "@$clean"
    }

    private fun formatMemberSince(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return try {
            val instant = Instant.parse(raw)
            DateTimeFormatter.ofPattern("MMM yyyy")
                .withZone(ZoneId.systemDefault())
                .format(instant)
        } catch (_: Exception) {
            null
        }
    }

    private fun validateContactInput(input: String): String? {
        if (input.isBlank()) return "Enter your new mobile phone number."
        if (input.contains("@")) return "Primary number change supports mobile phone numbers only."
        val digits = input.filter { it.isDigit() }
        return when {
            digits.length < 10 -> "Enter a valid 10-digit mobile number (with or without country code)."
            digits.length > 15 -> "Mobile number cannot exceed 15 digits."
            else -> null
        }
    }

    private fun maskPreviewContact(contact: String): String {
        return if (contact.contains("@")) {
            val atIndex = contact.indexOf("@")
            if (atIndex <= 1) "***${contact.substring(atIndex)}" else "${contact.take(2)}***${contact.substring(atIndex)}"
        } else {
            val clean = contact.filter { !it.isWhitespace() }
            if (clean.length <= 4) clean else "${clean.take(4)}******${clean.takeLast(4)}"
        }
    }

    private fun extractCleanError(raw: String?, fallback: String): String {
        if (raw.isNullOrBlank()) return fallback
        return try {
            val json = JSONObject(raw)
            json.optString("message").takeIf { it.isNotBlank() }
                ?: json.optString("error").takeIf { it.isNotBlank() }
                ?: fallback
        } catch (_: Exception) {
            raw
        }
    }
}
