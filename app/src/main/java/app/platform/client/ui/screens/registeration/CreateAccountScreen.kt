package app.platform.client.ui.screens.registeration

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateAccountScreen(
    viewModel: RegistrationViewModel = viewModel(),
    initialMagicVerifyToken: String? = null,
    onRegistrationSuccess: () -> Unit = {},
    onBackClick: () -> Unit = {}
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val uiState by viewModel.uiState.collectAsState()
    val bottomSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var hasPromptedSimPermission by remember { mutableStateOf(false) }
    var pendingPhoneVerificationAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val simPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        SimBindingManager.invalidateCache()
        val action = pendingPhoneVerificationAction
        pendingPhoneVerificationAction = null
        action?.invoke()
    }
    val runWithOptionalSimPermission: (() -> Unit) -> Unit = { action ->
        if (uiState.isPhoneSelected &&
            !hasPromptedSimPermission &&
            !SimBindingManager.hasPhoneStatePermission(context)
        ) {
            hasPromptedSimPermission = true
            pendingPhoneVerificationAction = action
            simPermissionLauncher.launch(SimBindingManager.getRequiredRuntimePermissions())
        } else {
            action()
        }
    }

    LaunchedEffect(initialMagicVerifyToken) {
        if (!initialMagicVerifyToken.isNullOrBlank()) {
            viewModel.verifyMagicLink(initialMagicVerifyToken)
        }
    }

    // Palette: Sovereign Light Theme
    val bgCream = Color(0xFFF8F6F1)
    val cardWhite = Color(0xFFFFFFFF)
    val primaryTeal = Color(0xFF1E758C)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val borderLight = Color(0xFFE8E5DF)
    val emeraldAccent = Color(0xFF059669)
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

    // Final Stage Progress Animation (if registered)
    if (uiState.currentStep == RegistrationStep.REGISTERING) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(bgCream),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(20.dp),
                modifier = Modifier.padding(32.dp)
            ) {
                CircularProgressIndicator(
                    color = primaryTeal,
                    strokeWidth = 3.5.dp,
                    modifier = Modifier.size(54.dp)
                )

                Text(
                    text = "Finalizing Account Registration",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = textPrimary
                )

                Text(
                    text = "Encrypting local vault and securing sovereign post-quantum keys...",
                    fontSize = 14.sp,
                    color = textSecondary,
                    textAlign = TextAlign.Center
                )
            }
        }
        return
    }

    val currentStepTitle = when (uiState.currentStep) {
        RegistrationStep.CONTACT_INPUT -> "Verify Contact"
        RegistrationStep.OTP_VERIFICATION -> "Verify Code"
        RegistrationStep.PROFILE_SETUP -> "Profile Setup"
        RegistrationStep.CREDENTIALS_SETUP -> "Master Credentials"
        RegistrationStep.REGISTERING -> ""
        RegistrationStep.REGISTRATION_COMPLETE -> "Save Your Credentials"
    }

    Scaffold(
        topBar = {
            // Edge-to-edge sticky top strip with ZERO border radius (RectangleShape)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RectangleShape,
                color = cardWhite,
                shadowElevation = 2.dp
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .heightIn(min = 56.dp)
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (uiState.currentStep == RegistrationStep.REGISTRATION_COMPLETE) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Icon(
                                imageVector = Icons.Default.VerifiedUser,
                                contentDescription = "Registered",
                                tint = emeraldAccent
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        } else {
                            IconButton(onClick = { viewModel.handleBackNavigation(onBackClick) }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = textPrimary
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                        }
                        Text(
                            text = currentStepTitle,
                            fontSize = 18.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = textPrimary,
                            letterSpacing = (-0.3).sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    HorizontalDivider(thickness = 1.dp, color = borderLight)
                }
            }
        },
        containerColor = bgCream
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = metrics.formPaddingH, vertical = metrics.sectionSpacing),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier.responsiveMaxWidth(metrics.maxFormWidth)
            ) {
            // Step Content Transitions (Buttons hide while verifying, positioned directly below cards)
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
                            isPhoneSelected = uiState.isPhoneSelected,
                            contactValue = uiState.contactValue,
                            contactError = uiState.contactError,
                            isLoading = uiState.isLoading,
                            onToggleSelection = { viewModel.onContactTypeToggle(it) },
                            onContactChange = { viewModel.onContactChange(it) },
                            onSendCodeClick = { runWithOptionalSimPermission { viewModel.sendVerificationCode() } },
                            onVerifySnaClick = { runWithOptionalSimPermission { viewModel.initiateAndVerifySna() } },
                            cardWhite = cardWhite,
                            primaryTeal = primaryTeal,
                            textPrimary = textPrimary,
                            textSecondary = textSecondary,
                            borderLight = borderLight
                        )
                    }

                    RegistrationStep.OTP_VERIFICATION -> {
                        OtpVerificationStepContent(
                            isPhoneSelected = uiState.isPhoneSelected,
                            contactTarget = uiState.contactValue,
                            otpCode = uiState.otpCode,
                            magicLinkInput = uiState.magicLinkInput,
                            otpError = uiState.otpError,
                            isLoading = uiState.isLoading,
                            onOtpChange = { viewModel.onOtpChange(it) },
                            onMagicLinkChange = { viewModel.onMagicLinkInputChange(it) },
                            onVerifyClick = { viewModel.verifyOtp() },
                            onVerifyMagicLinkClick = { viewModel.verifyMagicLink() },
                            onResendCode = { viewModel.sendVerificationCode() },
                            cardWhite = cardWhite,
                            primaryTeal = primaryTeal,
                            textPrimary = textPrimary,
                            textSecondary = textSecondary,
                            borderLight = borderLight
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
                            onContinueClick = { viewModel.proceedToCredentials() },
                            cardWhite = cardWhite,
                            primaryTeal = primaryTeal,
                            textPrimary = textPrimary,
                            textSecondary = textSecondary,
                            borderLight = borderLight
                        )
                    }

                    RegistrationStep.CREDENTIALS_SETUP -> {
                        CredentialsSetupStepContent(
                            accountId = uiState.autoGeneratedAccountId,
                            pinCode = uiState.autoGeneratedPin,
                            words = uiState.generated24Words,
                            hasSavedCredentials = uiState.hasSavedCredentials,
                            isLoading = uiState.isLoading,
                            onToggleSaved = { viewModel.onToggleSaveCredentials(it) },
                            onRegisterClick = { viewModel.executeRegistration() },
                            onCopyAllWords = {
                                val allWords = uiState.generated24Words.joinToString(" ")
                                clipboardManager.setText(AnnotatedString(allWords))
                                Toast.makeText(context, "All 24 words copied to clipboard!", Toast.LENGTH_SHORT).show()
                            },
                            cardWhite = cardWhite,
                            primaryTeal = primaryTeal,
                            textPrimary = textPrimary,
                            textSecondary = textSecondary,
                            borderLight = borderLight,
                            emeraldAccent = emeraldAccent
                        )
                    }

                    RegistrationStep.REGISTRATION_COMPLETE -> {
                        val rawPin = uiState.autoGeneratedPin.filter { it.isDigit() }
                            .ifEmpty { uiState.autoGeneratedPin }
                        RegistrationCompleteStepContent(
                            accountId = uiState.autoGeneratedAccountId,
                            pinCode = uiState.autoGeneratedPin,
                            hasAcknowledgedIssuedPin = uiState.hasAcknowledgedIssuedPin,
                            onToggleAcknowledged = { viewModel.onToggleAcknowledgeIssuedPin(it) },
                            onContinueClick = { viewModel.completeOnboarding(onRegistrationSuccess) },
                            onCopyAccountId = {
                                clipboardManager.setText(AnnotatedString(uiState.autoGeneratedAccountId))
                                Toast.makeText(context, "Account ID copied to clipboard!", Toast.LENGTH_SHORT).show()
                            },
                            onCopyPin = {
                                clipboardManager.setText(AnnotatedString(rawPin))
                                Toast.makeText(context, "8-digit Sovereign PIN copied to clipboard!", Toast.LENGTH_SHORT).show()
                            },
                            onCopyAllWords = {
                                val allWords = uiState.generated24Words.joinToString(" ")
                                clipboardManager.setText(AnnotatedString(allWords))
                                Toast.makeText(context, "All 24 words copied to clipboard!", Toast.LENGTH_SHORT).show()
                            },
                            cardWhite = cardWhite,
                            primaryTeal = primaryTeal,
                            textPrimary = textPrimary,
                            textSecondary = textSecondary,
                            borderLight = borderLight,
                            emeraldAccent = emeraldAccent
                        )
                    }

                    RegistrationStep.REGISTERING -> {}
                }
            }
            }
        }
    }

    // =========================================================================
    // DYNAMIC BOTTOM-TO-UP MODAL SHEET (Handles both "Verifying..." & Errors)
    // =========================================================================
    val isModalOpen = uiState.isLoading || uiState.activeError != null
    if (isModalOpen) {
        ModalBottomSheet(
            onDismissRequest = {
                if (!uiState.isLoading) {
                    viewModel.dismissError()
                }
            },
            sheetState = bottomSheetState,
            containerColor = cardWhite,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            dragHandle = { BottomSheetDefaults.DragHandle() }
        ) {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .responsiveMaxWidth(metrics.maxSheetWidth)
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = metrics.modalPaddingH, vertical = 12.dp),
                horizontalAlignment = if (uiState.isLoading) Alignment.CenterHorizontally else Alignment.Start
            ) {
                if (uiState.isLoading) {
                    // -------------------------------------------------------------
                    // STATE 1: LOADING / PROCESSING (Simple & Clean)
                    // -------------------------------------------------------------
                    Spacer(modifier = Modifier.height(10.dp))

                    CircularProgressIndicator(
                        color = primaryTeal,
                        strokeWidth = 3.5.dp,
                        modifier = Modifier.size(48.dp)
                    )

                    Spacer(modifier = Modifier.height(18.dp))

                    Text(
                        text = uiState.loadingTitle ?: "Processing...",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = textPrimary,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = uiState.loadingSubtitle ?: "Please wait a moment",
                        fontSize = 13.sp,
                        color = textSecondary,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(28.dp))
                } else {
                    // -------------------------------------------------------------
                    // STATE 2: VERIFICATION ERROR MODAL WITH RED CIRCULAR CROSS
                    // -------------------------------------------------------------
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .background(Color(0xFFDC2626), RoundedCornerShape(15.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Error",
                                    tint = Color.White,
                                    modifier = Modifier.size(17.dp)
                                )
                            }

                            Text(
                                text = "Verification Error",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFDC2626)
                            )
                        }

                        IconButton(onClick = { viewModel.dismissError() }) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close",
                                tint = textSecondary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Text(
                        text = uiState.activeError ?: "Verification check failed. Please verify and try again.",
                        fontSize = 14.sp,
                        color = textPrimary,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.Medium
                    )

                    Spacer(modifier = Modifier.height(24.dp))

                    // "Got It, Try Again" Action Button
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = metrics.smallButtonMinHeight)
                            .clip(RoundedCornerShape(24.dp))
                            .clickable { viewModel.dismissError() },
                        shape = RoundedCornerShape(24.dp),
                        color = Color(0xFFDC2626)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = metrics.smallButtonMinHeight)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Got It, Try Again",
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(18.dp))
                }
            }
            }
        }
    }
}

// =========================================================================
// 1. STEP 1: CONTACT INPUT STEP CONTENT
// =========================================================================

@Composable
private fun ContactInputStepContent(
    isPhoneSelected: Boolean,
    contactValue: String,
    contactError: String?,
    isLoading: Boolean,
    onToggleSelection: (Boolean) -> Unit,
    onContactChange: (String) -> Unit,
    onSendCodeClick: () -> Unit,
    onVerifySnaClick: () -> Unit,
    cardWhite: Color,
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color,
    borderLight: Color
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            text = "Create Your Account",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = textPrimary
        )
        Text(
            text = "Choose your preferred contact method to receive your 6-digit verification code.",
            fontSize = 14.sp,
            color = textSecondary
        )

        // Segmented Selector Pill
        Surface(
            modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
            shape = RoundedCornerShape(24.dp),
            color = cardWhite,
            border = androidx.compose.foundation.BorderStroke(1.dp, borderLight)
        ) {
            Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(24.dp))
                        .background(if (isPhoneSelected) primaryTeal else Color.Transparent)
                        .clickable { onToggleSelection(true) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Phone Number",
                        color = if (isPhoneSelected) Color.White else textSecondary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(24.dp))
                        .background(if (!isPhoneSelected) primaryTeal else Color.Transparent)
                        .clickable { onToggleSelection(false) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Email Address",
                        color = if (!isPhoneSelected) Color.White else textSecondary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp
                    )
                }
            }
        }

        // Contact Input Field Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = cardWhite,
            shadowElevation = 2.dp,
            border = androidx.compose.foundation.BorderStroke(
                1.dp,
                if (contactError != null) Color(0xFFEF4444) else borderLight
            )
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                OutlinedTextField(
                    value = contactValue,
                    onValueChange = onContactChange,
                    label = { Text(if (isPhoneSelected) "Mobile Number" else "Email Address") },
                    placeholder = {
                        Text(
                            text = if (isPhoneSelected) "+91 98765 43210" else "name@example.com",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    isError = contactError != null,
                    leadingIcon = {
                        Crossfade(targetState = isPhoneSelected, label = "ContactIconTransition") { isPhone ->
                            Icon(
                                imageVector = if (isPhone) Icons.Default.Phone else Icons.Default.Email,
                                contentDescription = if (isPhone) "Phone Icon" else "Email Icon",
                                tint = if (contactError != null) Color(0xFFDC2626) else primaryTeal
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (isPhoneSelected) KeyboardType.Phone else KeyboardType.Email
                    ),
                    singleLine = true,
                    maxLines = 1,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = primaryTeal,
                        unfocusedBorderColor = borderLight,
                        focusedTextColor = textPrimary,
                        unfocusedTextColor = textPrimary,
                        cursorColor = primaryTeal
                    )
                )
            }
        }

        // Action Button: Directly below the Card (Hides when loading/verifying)
        AnimatedVisibility(
            visible = !isLoading,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FloatingPillButton(
                    text = "Send Verification Code",
                    onClick = onSendCodeClick,
                    primaryColor = primaryTeal,
                    isReady = contactValue.isNotBlank()
                )
                if (isPhoneSelected) {
                    OutlinedButton(
                        onClick = onVerifySnaClick,
                        enabled = contactValue.isNotBlank(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(32.dp),
                        border = androidx.compose.foundation.BorderStroke(
                            1.2.dp,
                            if (contactValue.isNotBlank()) primaryTeal else borderLight
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = primaryTeal)
                    ) {
                        Icon(
                            imageVector = Icons.Default.VerifiedUser,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Instant Carrier Verify (No OTP)",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

// =========================================================================
// 2. STEP 2: OTP VERIFICATION STEP CONTENT
// =========================================================================

@Composable
private fun OtpVerificationStepContent(
    isPhoneSelected: Boolean,
    contactTarget: String,
    otpCode: String,
    magicLinkInput: String,
    otpError: String?,
    isLoading: Boolean,
    onOtpChange: (String) -> Unit,
    onMagicLinkChange: (String) -> Unit,
    onVerifyClick: () -> Unit,
    onVerifyMagicLinkClick: () -> Unit,
    onResendCode: () -> Unit,
    cardWhite: Color,
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color,
    borderLight: Color
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            text = "Verify Your Code",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = textPrimary
        )
        Text(
            text = "We sent a 6-digit verification code to $contactTarget.",
            fontSize = 14.sp,
            color = textSecondary
        )

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = cardWhite,
            shadowElevation = 2.dp,
            border = androidx.compose.foundation.BorderStroke(
                1.dp,
                if (otpError != null) Color(0xFFEF4444) else borderLight
            )
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                OutlinedTextField(
                    value = otpCode,
                    onValueChange = onOtpChange,
                    label = { Text("6-Digit Code") },
                    placeholder = { Text("123456", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    isError = otpError != null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    maxLines = 1,
                    textStyle = LocalTextStyle.current.copy(
                        textAlign = TextAlign.Center,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 6.sp,
                        fontFamily = FontFamily.Monospace,
                        color = textPrimary
                    ),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = primaryTeal,
                        unfocusedBorderColor = borderLight,
                        focusedTextColor = textPrimary,
                        unfocusedTextColor = textPrimary,
                        cursorColor = primaryTeal
                    )
                )

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Didn't receive code? ",
                        fontSize = 12.sp,
                        color = textSecondary
                    )
                    Text(
                        text = "Resend Code",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = primaryTeal,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .clickable { onResendCode() }
                    )
                }
            }
        }

        // Action Button: Directly below the Card (Hides when loading/verifying)
        AnimatedVisibility(
            visible = !isLoading,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FloatingPillButton(
                    text = "Verify & Continue",
                    onClick = onVerifyClick,
                    primaryColor = primaryTeal,
                    isReady = otpCode.length == 6
                )
                if (!isPhoneSelected) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = cardWhite,
                        border = androidx.compose.foundation.BorderStroke(1.dp, borderLight)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Or verify with email magic link / token",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = textSecondary
                            )
                            OutlinedTextField(
                                value = magicLinkInput,
                                onValueChange = onMagicLinkChange,
                                placeholder = { Text("Paste /magic-verify?token=... or token", fontSize = 12.5.sp) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp)
                            )
                            OutlinedButton(
                                onClick = onVerifyMagicLinkClick,
                                enabled = magicLinkInput.isNotBlank(),
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("Verify Magic Link", color = primaryTeal, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

// =========================================================================
// 3. STEP 3: PROFILE SETUP (MERGED DISPLAY NAME & @USERNAME)
// =========================================================================

@Composable
private fun ProfileSetupStepContent(
    displayName: String,
    username: String,
    displayNameError: String?,
    usernameError: String?,
    isLoading: Boolean,
    onDisplayNameChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onContinueClick: () -> Unit,
    cardWhite: Color,
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color,
    borderLight: Color
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            text = "Profile Information",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = textPrimary
        )
        Text(
            text = "Set up your public persona for encrypted sovereign chats.",
            fontSize = 14.sp,
            color = textSecondary
        )

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = cardWhite,
            shadowElevation = 2.dp,
            border = androidx.compose.foundation.BorderStroke(1.dp, borderLight)
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Display Name
                OutlinedTextField(
                    value = displayName,
                    onValueChange = onDisplayNameChange,
                    label = { Text("Display Name") },
                    placeholder = { Text("Jane Doe", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    isError = displayNameError != null,
                    leadingIcon = {
                        Icon(
                            Icons.Default.Person,
                            contentDescription = null,
                            tint = if (displayNameError != null) Color(0xFFDC2626) else primaryTeal
                        )
                    },
                    singleLine = true,
                    maxLines = 1,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = primaryTeal,
                        unfocusedBorderColor = borderLight,
                        focusedTextColor = textPrimary,
                        unfocusedTextColor = textPrimary,
                        cursorColor = primaryTeal
                    )
                )

                // Username with @ prefix
                OutlinedTextField(
                    value = username,
                    onValueChange = onUsernameChange,
                    label = { Text("Username") },
                    placeholder = { Text("jane_doe", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    isError = usernameError != null,
                    leadingIcon = {
                        Icon(
                            Icons.Default.AlternateEmail,
                            contentDescription = null,
                            tint = if (usernameError != null) Color(0xFFDC2626) else primaryTeal
                        )
                    },
                    prefix = { Text("@", color = primaryTeal, fontWeight = FontWeight.Bold) },
                    singleLine = true,
                    maxLines = 1,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = primaryTeal,
                        unfocusedBorderColor = borderLight,
                        focusedTextColor = textPrimary,
                        unfocusedTextColor = textPrimary,
                        cursorColor = primaryTeal
                    )
                )

                Text(
                    text = "4–20 characters starting with a letter (a–z, 0–9, _). Peers use this to find you.",
                    fontSize = 12.sp,
                    color = textSecondary
                )
            }
        }

        // Action Button: Directly below the Card (Hides when loading/verifying)
        AnimatedVisibility(
            visible = !isLoading,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            FloatingPillButton(
                text = "Continue to Credentials",
                onClick = onContinueClick,
                primaryColor = primaryTeal,
                isReady = displayName.trim().length >= 2 &&
                    username.length in 4..20 &&
                    username.firstOrNull() in 'a'..'z'
            )
        }
    }
}

// =========================================================================
// 4. STEP 4: MASTER CREDENTIALS SETUP (+ COPY ALL WORDS BUTTON)
// =========================================================================

internal fun formatSovereignPin(rawPin: String): String {
    val digits = rawPin.filter { it.isDigit() }
    return if (digits.length == 8) {
        "${digits.substring(0, 4)}-${digits.substring(4)}"
    } else {
        rawPin
    }
}

@Composable
private fun CredentialSummaryCard(
    label: String,
    valueText: String,
    placeholderText: String,
    valueColor: Color,
    valueFontSizeSp: Float,
    letterSpacingSp: Float = 0f,
    onCopy: (() -> Unit)?,
    cardWhite: Color,
    textSecondary: Color,
    borderLight: Color
) {
    val hasIssuedValue = valueText.isNotBlank()
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = cardWhite,
        shadowElevation = 2.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, borderLight)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(label, fontSize = 10.sp, color = textSecondary, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = if (hasIssuedValue) valueText else placeholderText,
                    fontSize = if (hasIssuedValue) valueFontSizeSp.sp else 13.sp,
                    fontWeight = if (hasIssuedValue) FontWeight.Bold else FontWeight.Medium,
                    fontFamily = if (hasIssuedValue) FontFamily.Monospace else FontFamily.Default,
                    letterSpacing = if (hasIssuedValue) letterSpacingSp.sp else 0.sp,
                    color = if (hasIssuedValue) valueColor else textSecondary
                )
            }

            if (hasIssuedValue && onCopy != null) {
                IconButton(onClick = onCopy) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy $label", tint = valueColor)
                }
            } else {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = "Issued on registration",
                    tint = textSecondary.copy(alpha = 0.6f),
                    modifier = Modifier.padding(end = 10.dp).size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun CredentialsSetupStepContent(
    accountId: String,
    pinCode: String,
    words: List<String>,
    hasSavedCredentials: Boolean,
    isLoading: Boolean,
    onToggleSaved: (Boolean) -> Unit,
    onRegisterClick: () -> Unit,
    onCopyAllWords: () -> Unit,
    cardWhite: Color,
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color,
    borderLight: Color,
    emeraldAccent: Color
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(
            text = "Master Sovereign Credentials",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = textPrimary
        )
        Text(
            text = "Save your 24 recovery words below. Your Sovereign Account ID and 8-digit Vault PIN will be issued and shown for backup once registration succeeds.",
            fontSize = 13.sp,
            color = textSecondary
        )

        CredentialSummaryCard(
            label = "SOVEREIGN ACCOUNT ID",
            valueText = accountId,
            placeholderText = "Issued on registration (XXXX-XXXX-XXXX)",
            valueColor = primaryTeal,
            valueFontSizeSp = 15f,
            onCopy = null,
            cardWhite = cardWhite,
            textSecondary = textSecondary,
            borderLight = borderLight
        )

        CredentialSummaryCard(
            label = "SECURE 8-DIGIT VAULT PIN",
            valueText = if (pinCode.isBlank()) "" else formatSovereignPin(pinCode),
            placeholderText = "8-digit PIN issued on registration",
            valueColor = emeraldAccent,
            valueFontSizeSp = 18f,
            letterSpacingSp = 3f,
            onCopy = null,
            cardWhite = cardWhite,
            textSecondary = textSecondary,
            borderLight = borderLight
        )

        // 3. 24 Sovereign Words Card with "Copy All Words"
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = cardWhite,
            shadowElevation = 2.dp,
            border = androidx.compose.foundation.BorderStroke(1.dp, borderLight)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("24 SOVEREIGN RECOVERY WORDS", fontSize = 10.sp, color = primaryTeal, fontWeight = FontWeight.Bold)

                    // 1-Tap Copy All Words Button
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onCopyAllWords() },
                        color = primaryTeal.copy(alpha = 0.12f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = null,
                                tint = primaryTeal,
                                modifier = Modifier.size(13.dp)
                            )
                            Text("Copy All Words", color = primaryTeal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Compact 3-Column Grid of 24 Words
                words.chunked(3).forEachIndexed { rowIndex, rowWords ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        rowWords.forEachIndexed { colIndex, word ->
                            val wordIndex = rowIndex * 3 + colIndex
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 32.dp),
                                shape = RoundedCornerShape(6.dp),
                                color = primaryTeal.copy(alpha = 0.08f),
                                border = androidx.compose.foundation.BorderStroke(1.dp, primaryTeal.copy(alpha = 0.25f))
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 6.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${wordIndex + 1}.",
                                        fontSize = 9.sp,
                                        color = textSecondary,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(
                                        text = word,
                                        fontSize = 11.sp,
                                        color = textPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Safety Checkbox Confirmation
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable { onToggleSaved(!hasSavedCredentials) }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = hasSavedCredentials,
                onCheckedChange = { onToggleSaved(it) },
                colors = CheckboxDefaults.colors(checkedColor = primaryTeal)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "I have safely written down my 24 recovery words.",
                fontSize = 12.sp,
                color = textPrimary,
                fontWeight = FontWeight.Medium
            )
        }

        // Action Button: Directly below the Card (Hides when loading/verifying)
        AnimatedVisibility(
            visible = !isLoading,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            FloatingPillButton(
                text = "Register Account",
                onClick = onRegisterClick,
                primaryColor = primaryTeal,
                isReady = hasSavedCredentials
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
    }
}

// =========================================================================
// 5. STEP 5: BACKEND-ISSUED ACCOUNT ID & 8-DIGIT SOVEREIGN PIN BACKUP
// =========================================================================

@Composable
private fun RegistrationCompleteStepContent(
    accountId: String,
    pinCode: String,
    hasAcknowledgedIssuedPin: Boolean,
    onToggleAcknowledged: (Boolean) -> Unit,
    onContinueClick: () -> Unit,
    onCopyAccountId: () -> Unit,
    onCopyPin: () -> Unit,
    onCopyAllWords: () -> Unit,
    cardWhite: Color,
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color,
    borderLight: Color,
    emeraldAccent: Color
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = emeraldAccent.copy(alpha = 0.08f),
            border = androidx.compose.foundation.BorderStroke(1.dp, emeraldAccent.copy(alpha = 0.28f))
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = emeraldAccent,
                    modifier = Modifier.size(24.dp)
                )
                Column {
                    Text(
                        text = "Account Created — Save Your PIN & ID",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = textPrimary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Write down or copy your Sovereign Account ID and 8-digit Vault PIN now. You will need both for logins and security actions.",
                        fontSize = 12.sp,
                        color = textSecondary,
                        lineHeight = 16.sp
                    )
                }
            }
        }

        CredentialSummaryCard(
            label = "SOVEREIGN ACCOUNT ID",
            valueText = accountId,
            placeholderText = "Unavailable",
            valueColor = primaryTeal,
            valueFontSizeSp = 16f,
            onCopy = onCopyAccountId,
            cardWhite = cardWhite,
            textSecondary = textSecondary,
            borderLight = borderLight
        )

        CredentialSummaryCard(
            label = "SECURE 8-DIGIT VAULT PIN",
            valueText = formatSovereignPin(pinCode),
            placeholderText = "See recovery email",
            valueColor = emeraldAccent,
            valueFontSizeSp = 20f,
            letterSpacingSp = 3f,
            onCopy = if (pinCode.isNotBlank()) onCopyPin else null,
            cardWhite = cardWhite,
            textSecondary = textSecondary,
            borderLight = borderLight
        )

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = cardWhite,
            border = androidx.compose.foundation.BorderStroke(1.dp, borderLight)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("24 RECOVERY WORDS", fontSize = 10.sp, color = textSecondary, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text("Backed up with your master keypair", fontSize = 12.sp, color = textPrimary)
                }
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onCopyAllWords() },
                    color = primaryTeal.copy(alpha = 0.12f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.Default.ContentCopy,
                            contentDescription = null,
                            tint = primaryTeal,
                            modifier = Modifier.size(13.dp)
                        )
                        Text("Copy Words", color = primaryTeal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable { onToggleAcknowledged(!hasAcknowledgedIssuedPin) }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = hasAcknowledgedIssuedPin,
                onCheckedChange = { onToggleAcknowledged(it) },
                colors = CheckboxDefaults.colors(checkedColor = primaryTeal)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "I have saved my Account ID and 8-digit Sovereign PIN.",
                fontSize = 12.sp,
                color = textPrimary,
                fontWeight = FontWeight.Medium
            )
        }

        FloatingPillButton(
            text = "Continue to Lithoq",
            onClick = onContinueClick,
            primaryColor = primaryTeal,
            isReady = hasAcknowledgedIssuedPin
        )

        Spacer(modifier = Modifier.height(10.dp))
    }
}

// =========================================================================
// FLOATING PILL BUTTON
// =========================================================================

@Composable
private fun FloatingPillButton(
    text: String,
    onClick: () -> Unit,
    primaryColor: Color,
    isReady: Boolean = true
) {
    val metrics = LithoqMetrics
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = metrics.buttonMinHeight)
            .shadow(if (isReady) 8.dp else 2.dp, RoundedCornerShape(32.dp))
            .clip(RoundedCornerShape(32.dp))
            .clickable { onClick() },
        shape = RoundedCornerShape(32.dp),
        color = if (isReady) primaryColor else Color(0xFF94A3B8)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = metrics.buttonMinHeight)
                .background(
                    if (isReady) {
                        Brush.horizontalGradient(
                            listOf(
                                Color(0xFF1E758C),
                                Color(0xFF2B8EA6)
                            )
                        )
                    } else {
                        Brush.horizontalGradient(
                            listOf(
                                Color(0xFF94A3B8),
                                Color(0xFFA0AEC0)
                            )
                        )
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = text,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.5.sp
                )
                Icon(
                    imageVector = Icons.Default.ArrowForward,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
