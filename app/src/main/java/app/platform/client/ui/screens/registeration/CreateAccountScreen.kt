package app.platform.client.ui.screens.registeration

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.ui.screens.login.BottomDialogModal
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth

private object RegistrationPalette {
    val BgScreen = Color.White
    val SurfaceMuted = Color(0xFFF4F6F8)
    val BorderLight = Color(0xFFE2E8F0)
    val PrimaryTeal = Color(0xFF1E758C)
    val TextPrimary = Color(0xFF0F172A)
    val TextSecondary = Color(0xFF64748B)
    val TextMuted = Color(0xFF94A3B8)
    val EmeraldAccent = Color(0xFF059669)
    val DangerRed = Color(0xFFDC2626)
}

private val clipboardWipeHandler = Handler(Looper.getMainLooper())
private var pendingClipboardWipeRunnable: Runnable? = null

private fun copySensitiveText(
    context: Context,
    label: String,
    secretText: String,
    toastLabel: String
) {
    if (secretText.isBlank()) return
    val appContext = context.applicationContext
    val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    val sensitiveExtraKey = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ClipDescription.EXTRA_IS_SENSITIVE
    } else {
        "android.content.extra.IS_SENSITIVE"
    }
    val clip = ClipData.newPlainText(label, secretText).apply {
        description.extras = PersistableBundle().apply {
            putBoolean(sensitiveExtraKey, true)
        }
    }
    clipboard.setPrimaryClip(clip)
    Toast.makeText(context, "$toastLabel Auto-clears in 45s.", Toast.LENGTH_SHORT).show()

    pendingClipboardWipeRunnable?.let { clipboardWipeHandler.removeCallbacks(it) }
    val wipeTask = Runnable {
        runCatching {
            val currentText = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
            if (currentText == secretText) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    clipboard.clearPrimaryClip()
                } else {
                    clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            }
        }
    }
    pendingClipboardWipeRunnable = wipeTask
    clipboardWipeHandler.postDelayed(wipeTask, 45_000L)
}

@Composable
fun CreateAccountScreen(
    viewModel: RegistrationViewModel = viewModel(),
    @Suppress("UNUSED_PARAMETER") initialMagicVerifyToken: String? = null,
    onRegistrationSuccess: () -> Unit = {},
    onBackClick: () -> Unit = {}
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val uiState by viewModel.uiState.collectAsState()
    var pendingPhoneAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    val simPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        SimBindingManager.invalidateCache()
        val action = pendingPhoneAction
        pendingPhoneAction = null
        if (SimBindingManager.hasAllRequiredSimPermissions(context)) {
            action?.invoke()
        } else {
            viewModel.reportSimPermissionRequired()
        }
    }

    val runWithRequiredSimPermission: (() -> Unit) -> Unit = { action ->
        if (!SimBindingManager.hasAllRequiredSimPermissions(context)) {
            pendingPhoneAction = action
            simPermissionLauncher.launch(SimBindingManager.getRequiredRuntimePermissions())
        } else {
            action()
        }
    }

    val metrics = LithoqMetrics

    BackHandler(
        enabled = uiState.currentStep != RegistrationStep.REGISTERING &&
            uiState.currentStep != RegistrationStep.REGISTRATION_COMPLETE
    ) {
        if (uiState.activeError != null && !uiState.isLoading) {
            viewModel.dismissError()
        } else {
            viewModel.handleBackNavigation(onBackClick)
        }
    }

    if (uiState.currentStep == RegistrationStep.REGISTERING) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(RegistrationPalette.BgScreen),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.padding(32.dp)
            ) {
                CircularProgressIndicator(
                    color = RegistrationPalette.PrimaryTeal,
                    strokeWidth = 3.5.dp,
                    modifier = Modifier.size(48.dp)
                )
                Text(
                    text = "Creating your account",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = RegistrationPalette.TextPrimary
                )
                Text(
                    text = "Preparing your encrypted account vault...",
                    fontSize = 14.sp,
                    color = RegistrationPalette.TextSecondary,
                    textAlign = TextAlign.Center
                )
            }
        }
        return
    }

    val stepLabel = when (uiState.currentStep) {
        RegistrationStep.CONTACT_INPUT -> "Step 1 of 5"
        RegistrationStep.OTP_VERIFICATION -> "Step 2 of 5"
        RegistrationStep.PROFILE_SETUP -> "Step 3 of 5"
        RegistrationStep.CREDENTIALS_SETUP -> "Step 4 of 5"
        RegistrationStep.REGISTERING -> ""
        RegistrationStep.REGISTRATION_COMPLETE -> "Step 5 of 5"
    }

    val headerTitle = when (uiState.currentStep) {
        RegistrationStep.CONTACT_INPUT -> "Enter your phone number"
        RegistrationStep.OTP_VERIFICATION -> "Verify your number"
        RegistrationStep.PROFILE_SETUP -> "Set up your profile"
        RegistrationStep.CREDENTIALS_SETUP -> "Back up your recovery words"
        RegistrationStep.REGISTERING -> ""
        RegistrationStep.REGISTRATION_COMPLETE -> "Your account is ready"
    }

    val headerSubtitle = when (uiState.currentStep) {
        RegistrationStep.CONTACT_INPUT ->
            "Lithoq checks your active SIM card and verifies your mobile number."
        RegistrationStep.OTP_VERIFICATION ->
            "Enter the 6-digit SMS code sent to ${uiState.maskedContact.ifBlank { uiState.contactValue }}."
        RegistrationStep.PROFILE_SETUP ->
            "Choose the name and username people see on Lithoq."
        RegistrationStep.CREDENTIALS_SETUP ->
            "Write these 24 words down in order. They restore your account if you lose both your phone and SIM."
        RegistrationStep.REGISTERING -> ""
        RegistrationStep.REGISTRATION_COMPLETE ->
            "Save your Sovereign Account ID and 8-digit Vault PIN before entering Lithoq."
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(RegistrationPalette.BgScreen)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Minimal flat top navigation bar matching LoginScreen
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .heightIn(min = 54.dp)
                    .padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (uiState.currentStep == RegistrationStep.REGISTRATION_COMPLETE) {
                    Icon(
                        imageVector = Icons.Default.VerifiedUser,
                        contentDescription = "Account Ready",
                        tint = RegistrationPalette.EmeraldAccent,
                        modifier = Modifier
                            .padding(start = 10.dp)
                            .size(22.dp)
                    )
                } else {
                    IconButton(onClick = { viewModel.handleBackNavigation(onBackClick) }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = RegistrationPalette.TextPrimary
                        )
                    }
                }

                if (stepLabel.isNotEmpty()) {
                    Text(
                        text = stepLabel,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = RegistrationPalette.TextSecondary,
                        modifier = Modifier.padding(end = 10.dp)
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = metrics.formPaddingH, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Column(modifier = Modifier.responsiveMaxWidth(metrics.maxFormWidth)) {
                    Text(
                        text = headerTitle,
                        fontSize = metrics.displaySp(25f),
                        fontWeight = FontWeight.Bold,
                        color = RegistrationPalette.TextPrimary
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = headerSubtitle,
                        fontSize = 14.sp,
                        color = RegistrationPalette.TextSecondary,
                        lineHeight = 20.sp
                    )

                    Spacer(modifier = Modifier.height(26.dp))

                    AnimatedContent(
                        targetState = uiState.currentStep,
                        transitionSpec = {
                            LithoqMotion.sharedAxisX(isForward = targetState.ordinal >= initialState.ordinal)
                        },
                        label = "RegistrationStepTransition"
                    ) { step ->
                        when (step) {
                            RegistrationStep.CONTACT_INPUT -> {
                                ContactInputStepContent(
                                    contactValue = uiState.contactValue,
                                    contactError = uiState.contactError,
                                    rateLimitLockSeconds = uiState.rateLimitLockSeconds,
                                    isLoading = uiState.isLoading,
                                    onContactChange = { viewModel.onContactChange(it) },
                                    onContinueClick = {
                                        focusManager.clearFocus()
                                        runWithRequiredSimPermission {
                                            viewModel.continueWithPhoneVerification(isResend = false)
                                        }
                                    }
                                )
                            }

                            RegistrationStep.OTP_VERIFICATION -> {
                                OtpVerificationStepContent(
                                    otpCode = uiState.otpCode,
                                    otpError = uiState.otpError,
                                    resendCooldownSeconds = uiState.resendCooldownSeconds,
                                    resendsRemaining = uiState.resendsRemaining,
                                    attemptsRemaining = uiState.attemptsRemaining,
                                    rateLimitLockSeconds = uiState.rateLimitLockSeconds,
                                    isLoading = uiState.isLoading,
                                    onOtpChange = { viewModel.onOtpChange(it) },
                                    onVerifyClick = {
                                        focusManager.clearFocus()
                                        viewModel.verifyOtp()
                                    },
                                    onResendCode = {
                                        runWithRequiredSimPermission {
                                            viewModel.continueWithPhoneVerification(isResend = true)
                                        }
                                    }
                                )
                            }

                            RegistrationStep.PROFILE_SETUP -> {
                                ProfileSetupStepContent(
                                    displayName = uiState.displayName,
                                    username = uiState.username,
                                    displayNameError = uiState.displayNameError,
                                    usernameError = uiState.usernameError,
                                    isLoading = uiState.isLoading,
                                    onDisplayNameChange = { viewModel.onDisplayNameChange(it) },
                                    onUsernameChange = { viewModel.onUsernameChange(it) },
                                    onContinueClick = {
                                        focusManager.clearFocus()
                                        viewModel.proceedToCredentials()
                                    }
                                )
                            }

                            RegistrationStep.CREDENTIALS_SETUP -> {
                                CredentialsSetupStepContent(
                                    words = uiState.generated24Words,
                                    hasSavedCredentials = uiState.hasSavedCredentials,
                                    credentialsError = uiState.credentialsError,
                                    isLoading = uiState.isLoading,
                                    onToggleSaved = { viewModel.onToggleSaveCredentials(it) },
                                    onRegisterClick = { viewModel.executeRegistration() },
                                    onCopyAllWords = {
                                        val allWords = uiState.generated24Words.joinToString(" ")
                                        copySensitiveText(
                                            context = context,
                                            label = "Lithoq 24 Recovery Words",
                                            secretText = allWords,
                                            toastLabel = "24 recovery words copied."
                                        )
                                    }
                                )
                            }

                            RegistrationStep.REGISTRATION_COMPLETE -> {
                                val rawPin = uiState.autoGeneratedPin.filter { it.isDigit() }
                                    .ifEmpty { uiState.autoGeneratedPin }
                                RegistrationCompleteStepContent(
                                    accountId = uiState.autoGeneratedAccountId,
                                    pinCode = uiState.autoGeneratedPin,
                                    wordCount = uiState.generated24Words.size,
                                    hasAcknowledgedIssuedPin = uiState.hasAcknowledgedIssuedPin,
                                    credentialsError = uiState.credentialsError,
                                    onToggleAcknowledged = { viewModel.onToggleAcknowledgeIssuedPin(it) },
                                    onContinueClick = { viewModel.completeOnboarding(onRegistrationSuccess) },
                                    onCopyAccountId = {
                                        copySensitiveText(
                                            context = context,
                                            label = "Lithoq Account ID",
                                            secretText = uiState.autoGeneratedAccountId,
                                            toastLabel = "Account ID copied."
                                        )
                                    },
                                    onCopyPin = {
                                        copySensitiveText(
                                            context = context,
                                            label = "Lithoq Vault PIN",
                                            secretText = rawPin,
                                            toastLabel = "8-digit Vault PIN copied."
                                        )
                                    },
                                    onCopyAllWords = {
                                        val allWords = uiState.generated24Words.joinToString(" ")
                                        copySensitiveText(
                                            context = context,
                                            label = "Lithoq 24 Recovery Words",
                                            secretText = allWords,
                                            toastLabel = "24 recovery words copied."
                                        )
                                    }
                                )
                            }

                            RegistrationStep.REGISTERING -> {}
                        }
                    }
                }
            }
        }

        // Unified Bottom Dialog Modal for Loading & Errors (matching LoginScreen)
        if (uiState.isLoading) {
            BottomDialogModal(
                isOpen = true,
                onDismiss = {},
                title = uiState.loadingTitle ?: "Processing",
                description = uiState.loadingSubtitle ?: "Please wait a moment",
                isProcessing = true,
                showOutsideCloseButton = false
            )
        } else if (uiState.activeError != null) {
            BottomDialogModal(
                isOpen = true,
                onDismiss = { viewModel.dismissError() },
                title = if (uiState.rateLimitLockSeconds > 0) "Too many attempts" else "Unable to continue",
                description = uiState.activeError,
                icon = Icons.Default.ErrorOutline,
                iconColor = RegistrationPalette.DangerRed,
                iconBgColor = Color(0xFFFEF2F2),
                primaryButtonText = "Got it",
                onPrimaryClick = { viewModel.dismissError() }
            )
        }
    }
}

// =========================================================================
// STEP COMPOSABLES (CARDLESS, FLAT #F4F6F8 INPUTS, SOLID #1E758C BUTTONS)
// =========================================================================

@Composable
private fun ContactInputStepContent(
    contactValue: String,
    contactError: String?,
    rateLimitLockSeconds: Int,
    isLoading: Boolean,
    onContactChange: (String) -> Unit,
    onContinueClick: () -> Unit
) {
    val isLocked = rateLimitLockSeconds > 0

    Column(modifier = Modifier.fillMaxWidth()) {
        FieldLabel("Mobile number")

        Spacer(modifier = Modifier.height(8.dp))

        FlatInputField(
            value = contactValue,
            onValueChange = onContactChange,
            placeholder = "+91 98765 43210",
            leadingIcon = Icons.Default.Phone,
            enabled = !isLoading && !isLocked,
            isError = contactError != null,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Phone,
                imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(onDone = { onContinueClick() }),
            trailingIcon = if (contactValue.isNotEmpty() && !isLocked) {
                {
                    IconButton(onClick = { onContactChange("") }) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Clear",
                            tint = RegistrationPalette.TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            } else null
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "Include country code. Lithoq checks cellular carrier verification first and falls back to SMS automatically.",
            fontSize = 12.sp,
            color = RegistrationPalette.TextSecondary,
            lineHeight = 17.sp
        )

        if (isLocked) {
            StepInlineMessage(
                text = "Verification paused for ${RegistrationViewModel.formatDurationMmSs(rateLimitLockSeconds)} due to too many attempts.",
                isError = true
            )
        } else if (contactError != null) {
            StepInlineMessage(text = contactError, isError = true)
        }

        Spacer(modifier = Modifier.height(24.dp))

        PrimaryActionButton(
            text = if (isLocked) {
                "Try again in ${RegistrationViewModel.formatDurationMmSs(rateLimitLockSeconds)}"
            } else {
                "Continue"
            },
            enabled = !isLoading && !isLocked && contactValue.isNotBlank(),
            onClick = onContinueClick
        )
    }
}

@Composable
private fun OtpVerificationStepContent(
    otpCode: String,
    otpError: String?,
    resendCooldownSeconds: Int,
    resendsRemaining: Int,
    attemptsRemaining: Int,
    rateLimitLockSeconds: Int,
    isLoading: Boolean,
    onOtpChange: (String) -> Unit,
    onVerifyClick: () -> Unit,
    onResendCode: () -> Unit
) {
    val isLocked = rateLimitLockSeconds > 0
    val canResend = !isLocked && resendCooldownSeconds == 0 && resendsRemaining > 0 && !isLoading

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            FieldLabel("6-digit verification code")
            Text(
                text = "${otpCode.length}/6",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.Monospace,
                color = if (otpCode.length == 6) {
                    RegistrationPalette.EmeraldAccent
                } else {
                    RegistrationPalette.TextMuted
                }
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        FlatInputField(
            value = otpCode,
            onValueChange = onOtpChange,
            placeholder = "000000",
            leadingIcon = Icons.Default.Lock,
            enabled = !isLoading && !isLocked,
            isError = otpError != null || isLocked,
            useMonospace = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(
                onDone = {
                    if (otpCode.length == 6 && !isLocked) onVerifyClick()
                }
            )
        )

        Spacer(modifier = Modifier.height(14.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val statusText = when {
                isLocked -> "Locked · Retry in ${RegistrationViewModel.formatDurationMmSs(rateLimitLockSeconds)}"
                resendCooldownSeconds > 0 ->
                    "Resend in ${RegistrationViewModel.formatDurationMmSs(resendCooldownSeconds)}"
                resendsRemaining > 0 -> "Didn't receive the SMS?"
                else -> "No resends remaining"
            }

            Text(
                text = statusText,
                fontSize = 12.5.sp,
                color = if (isLocked || resendsRemaining == 0) {
                    RegistrationPalette.DangerRed
                } else {
                    RegistrationPalette.TextSecondary
                }
            )

            val resendLabel = if (resendsRemaining > 0) {
                "Resend code ($resendsRemaining left)"
            } else {
                "Resend limit reached"
            }

            Text(
                text = resendLabel,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (canResend) RegistrationPalette.PrimaryTeal else RegistrationPalette.TextMuted,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = canResend) { onResendCode() }
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = if (isLocked) {
                "Verification temporarily locked after too many attempts."
            } else {
                "$attemptsRemaining of 7 verification attempts remaining"
            },
            fontSize = 12.sp,
            color = if (isLocked || attemptsRemaining <= 2) {
                RegistrationPalette.DangerRed
            } else {
                RegistrationPalette.TextSecondary
            }
        )

        if (otpError != null) {
            StepInlineMessage(text = otpError, isError = true)
        }

        Spacer(modifier = Modifier.height(24.dp))

        PrimaryActionButton(
            text = if (isLocked) {
                "Try again in ${RegistrationViewModel.formatDurationMmSs(rateLimitLockSeconds)}"
            } else {
                "Verify code"
            },
            enabled = otpCode.length == 6 && !isLocked && !isLoading,
            onClick = onVerifyClick
        )
    }
}

@Composable
private fun ProfileSetupStepContent(
    displayName: String,
    username: String,
    displayNameError: String?,
    usernameError: String?,
    isLoading: Boolean,
    onDisplayNameChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onContinueClick: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        FieldLabel("Display name")
        Spacer(modifier = Modifier.height(8.dp))
        FlatInputField(
            value = displayName,
            onValueChange = onDisplayNameChange,
            placeholder = "Jane Doe",
            leadingIcon = Icons.Default.Person,
            enabled = !isLoading,
            isError = displayNameError != null,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Next
            )
        )
        if (displayNameError != null) {
            StepInlineMessage(text = displayNameError, isError = true)
        }

        Spacer(modifier = Modifier.height(18.dp))

        FieldLabel("Username")
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedTextField(
            value = username,
            onValueChange = onUsernameChange,
            modifier = Modifier.fillMaxWidth(),
            enabled = !isLoading,
            isError = usernameError != null,
            placeholder = {
                Text(
                    text = "jane_doe",
                    color = RegistrationPalette.TextMuted,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            leadingIcon = {
                Text(
                    text = "@",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (username.isNotBlank()) {
                        RegistrationPalette.PrimaryTeal
                    } else {
                        RegistrationPalette.TextMuted
                    }
                )
            },
            textStyle = LocalTextStyle.current.copy(
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = RegistrationPalette.TextPrimary
            ),
            shape = RoundedCornerShape(14.dp),
            colors = flatTextFieldColors(),
            singleLine = true,
            maxLines = 1,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(onDone = { onContinueClick() })
        )

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "4–20 characters: lowercase letters, numbers, and underscores.",
            fontSize = 12.sp,
            color = RegistrationPalette.TextSecondary
        )

        if (usernameError != null) {
            StepInlineMessage(text = usernameError, isError = true)
        }

        Spacer(modifier = Modifier.height(24.dp))

        PrimaryActionButton(
            text = "Continue",
            enabled = displayName.isNotBlank() && username.isNotBlank() && !isLoading,
            onClick = onContinueClick
        )
    }
}

@Composable
private fun CredentialsSetupStepContent(
    words: List<String>,
    hasSavedCredentials: Boolean,
    credentialsError: String?,
    isLoading: Boolean,
    onToggleSaved: (Boolean) -> Unit,
    onRegisterClick: () -> Unit,
    onCopyAllWords: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            FieldLabel("24 Recovery Words")

            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = words.isNotEmpty()) { onCopyAllWords() },
                shape = RoundedCornerShape(10.dp),
                color = RegistrationPalette.SurfaceMuted
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = null,
                        tint = RegistrationPalette.PrimaryTeal,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Copy all",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = RegistrationPalette.PrimaryTeal
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Two-column non-truncating grid so even long BIP-39 words render without ellipsis clipping
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            words.chunked(2).forEachIndexed { rowIdx, rowWords ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rowWords.forEachIndexed { colIdx, word ->
                        val wordIndex = rowIdx * 2 + colIdx + 1
                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            color = RegistrationPalette.SurfaceMuted,
                            border = BorderStroke(1.dp, RegistrationPalette.BorderLight)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = wordIndex.toString().padStart(2, '0'),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    fontFamily = FontFamily.Monospace,
                                    color = RegistrationPalette.TextMuted
                                )
                                Text(
                                    text = word,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.Monospace,
                                    color = RegistrationPalette.TextPrimary,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                    if (rowWords.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        ConfirmationCheckRow(
            checked = hasSavedCredentials,
            label = "I have written down my 24 recovery words safely.",
            onCheckedChange = onToggleSaved
        )

        if (credentialsError != null) {
            StepInlineMessage(text = credentialsError, isError = true)
        }

        Spacer(modifier = Modifier.height(20.dp))

        PrimaryActionButton(
            text = "Create account",
            enabled = hasSavedCredentials && !isLoading,
            onClick = onRegisterClick
        )
    }
}

@Composable
private fun RegistrationCompleteStepContent(
    accountId: String,
    pinCode: String,
    wordCount: Int,
    hasAcknowledgedIssuedPin: Boolean,
    credentialsError: String?,
    onToggleAcknowledged: (Boolean) -> Unit,
    onContinueClick: () -> Unit,
    onCopyAccountId: () -> Unit,
    onCopyPin: () -> Unit,
    onCopyAllWords: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        CredentialSummaryRow(
            label = "SOVEREIGN ACCOUNT ID",
            value = accountId.ifBlank { "Unavailable" },
            valueColor = RegistrationPalette.PrimaryTeal,
            onCopy = if (accountId.isNotBlank()) onCopyAccountId else null
        )

        Spacer(modifier = Modifier.height(10.dp))

        CredentialSummaryRow(
            label = "8-DIGIT VAULT PIN",
            value = formatSovereignPin(pinCode),
            valueColor = RegistrationPalette.EmeraldAccent,
            onCopy = if (pinCode.isNotBlank()) onCopyPin else null
        )

        Spacer(modifier = Modifier.height(10.dp))

        CredentialSummaryRow(
            label = "24 RECOVERY WORDS",
            value = if (wordCount > 0) "$wordCount words backed up" else "Backed up",
            valueColor = RegistrationPalette.TextPrimary,
            onCopy = if (wordCount > 0) onCopyAllWords else null
        )

        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = "Copied credentials clear from the clipboard automatically after 45 seconds.",
            fontSize = 12.sp,
            color = RegistrationPalette.TextSecondary
        )

        Spacer(modifier = Modifier.height(14.dp))

        ConfirmationCheckRow(
            checked = hasAcknowledgedIssuedPin,
            label = "I have saved my Account ID and 8-digit Vault PIN.",
            onCheckedChange = onToggleAcknowledged
        )

        if (credentialsError != null) {
            StepInlineMessage(text = credentialsError, isError = true)
        }

        Spacer(modifier = Modifier.height(20.dp))

        PrimaryActionButton(
            text = "Continue to Lithoq",
            enabled = hasAcknowledgedIssuedPin,
            onClick = onContinueClick
        )
    }
}

// =========================================================================
// SHARED FLAT UI HELPERS
// =========================================================================

@Composable
private fun FieldLabel(text: String) {
    Text(
        text = text,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = RegistrationPalette.TextPrimary
    )
}

@Composable
private fun StepInlineMessage(text: String, isError: Boolean) {
    Spacer(modifier = Modifier.height(8.dp))
    Text(
        text = text,
        fontSize = 12.5.sp,
        color = if (isError) RegistrationPalette.DangerRed else RegistrationPalette.TextSecondary,
        lineHeight = 17.sp
    )
}

@Composable
private fun FlatInputField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    leadingIcon: ImageVector,
    enabled: Boolean = true,
    isError: Boolean = false,
    useMonospace: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailingIcon: (@Composable () -> Unit)? = null
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        isError = isError,
        placeholder = {
            Text(
                text = placeholder,
                color = RegistrationPalette.TextMuted,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        leadingIcon = {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = if (value.isNotBlank()) {
                    RegistrationPalette.PrimaryTeal
                } else {
                    RegistrationPalette.TextMuted
                },
                modifier = Modifier.size(19.dp)
            )
        },
        trailingIcon = trailingIcon,
        textStyle = LocalTextStyle.current.copy(
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = if (useMonospace) FontFamily.Monospace else FontFamily.Default,
            color = RegistrationPalette.TextPrimary
        ),
        shape = RoundedCornerShape(14.dp),
        colors = flatTextFieldColors(),
        singleLine = true,
        maxLines = 1,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions
    )
}

@Composable
private fun flatTextFieldColors(): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = RegistrationPalette.PrimaryTeal,
    unfocusedBorderColor = RegistrationPalette.BorderLight,
    disabledBorderColor = RegistrationPalette.BorderLight,
    errorBorderColor = RegistrationPalette.DangerRed,
    focusedContainerColor = RegistrationPalette.SurfaceMuted,
    unfocusedContainerColor = RegistrationPalette.SurfaceMuted,
    disabledContainerColor = RegistrationPalette.SurfaceMuted,
    errorContainerColor = RegistrationPalette.SurfaceMuted,
    focusedTextColor = RegistrationPalette.TextPrimary,
    unfocusedTextColor = RegistrationPalette.TextPrimary,
    cursorColor = RegistrationPalette.PrimaryTeal
)

@Composable
private fun PrimaryActionButton(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val metrics = LithoqMetrics
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = metrics.buttonMinHeight),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = RegistrationPalette.PrimaryTeal,
            contentColor = Color.White,
            disabledContainerColor = RegistrationPalette.TextMuted.copy(alpha = 0.45f),
            disabledContentColor = Color.White
        )
    ) {
        Text(
            text = text,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun ConfirmationCheckRow(
    checked: Boolean,
    label: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = CheckboxDefaults.colors(
                checkedColor = RegistrationPalette.PrimaryTeal,
                uncheckedColor = RegistrationPalette.TextMuted
            )
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = RegistrationPalette.TextPrimary,
            lineHeight = 18.sp
        )
    }
}

@Composable
private fun CredentialSummaryRow(
    label: String,
    value: String,
    valueColor: Color,
    onCopy: (() -> Unit)?
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = RegistrationPalette.SurfaceMuted,
        border = BorderStroke(1.dp, RegistrationPalette.BorderLight)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = RegistrationPalette.TextSecondary
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = value,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = valueColor
                )
            }
            if (onCopy != null) {
                IconButton(onClick = onCopy) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Copy $label",
                        tint = RegistrationPalette.PrimaryTeal,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

private fun formatSovereignPin(rawPin: String): String {
    val digits = rawPin.filter { it.isDigit() }
    return if (digits.length == 8) {
        "${digits.substring(0, 4)} ${digits.substring(4, 8)}"
    } else {
        rawPin.ifBlank { "Unavailable" }
    }
}
