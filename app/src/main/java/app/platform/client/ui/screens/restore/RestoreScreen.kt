package app.platform.client.ui.screens.restore

import android.widget.Toast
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RestoreScreen(
    viewModel: RestoreViewModel = viewModel(),
    onRestoreSuccess: () -> Unit = {},
    onBackClick: () -> Unit = {},
    onNavigateToRegister: () -> Unit = {}
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val uiState by viewModel.uiState.collectAsState()
    val bottomSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    // Palette: Sovereign Light Theme
    val bgCream = Color(0xFFF8F6F1)
    val cardWhite = Color(0xFFFFFFFF)
    val primaryTeal = Color(0xFF1E758C)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val borderLight = Color(0xFFE8E5DF)
    val amberWarning = Color(0xFFD97706)
    val successGreen = Color(0xFF16A34A)
    val metrics = LithoqMetrics

    // Full-Screen Restoring Progress Animation (Final stage)
    if (uiState.currentStep == RestoreStep.RESTORING) {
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
                    text = "Restoring Sovereign Identity",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = textPrimary
                )

                Text(
                    text = "Deriving post-quantum keys & decrypting local SQLCipher vault...",
                    fontSize = 14.sp,
                    color = textSecondary,
                    textAlign = TextAlign.Center
                )
            }
        }
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Restore Account",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = textPrimary
                    )
                },
                navigationIcon = {
                    IconButton(onClick = { viewModel.handleBackNavigation(onBackClick) }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = textPrimary
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = bgCream)
            )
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
            Box(modifier = Modifier.responsiveMaxWidth(metrics.maxFormWidth)) {
            // Step Content Transitions (Buttons hide while verifying, positioned directly below cards)
            AnimatedContent(
                targetState = uiState.currentStep,
                transitionSpec = {
                    LithoqMotion.sharedAxisX(isForward = targetState.ordinal >= initialState.ordinal)
                },
                label = "RestoreStepTransition"
            ) { step ->
                when (step) {
                    RestoreStep.ACCOUNT_ID -> {
                        AccountIdStepContent(
                            accountId = uiState.accountId,
                            accountIdError = uiState.accountIdError,
                            isLoading = uiState.isLoading,
                            onAccountIdChange = { viewModel.onAccountIdChange(it) },
                            onVerifyClick = { viewModel.verifyAccountId() },
                            onRecoverViaPhoneEmail = { viewModel.skipToContactRecovery() },
                            cardWhite = cardWhite,
                            primaryTeal = primaryTeal,
                            textPrimary = textPrimary,
                            textSecondary = textSecondary,
                            borderLight = borderLight,
                            onPaste = {
                                clipboardManager.getText()?.text?.let {
                                    viewModel.onAccountIdChange(it)
                                }
                            }
                        )
                    }

                    RestoreStep.VERIFY_CONTACT -> {
                        VerifyContactStepContent(
                            contactNumber = uiState.contactNumber,
                            contactError = uiState.contactError,
                            isLoading = uiState.isLoading,
                            onContactChange = { viewModel.onContactChange(it) },
                            onConfirmClick = { viewModel.verifyContact() },
                            onRecoverViaOtpClick = { viewModel.initiateDirectOtpRecovery(context) },
                            cardWhite = cardWhite,
                            primaryTeal = primaryTeal,
                            textPrimary = textPrimary,
                            textSecondary = textSecondary,
                            borderLight = borderLight
                        )
                    }

                    RestoreStep.WORDS_24 -> {
                        Words24StepContent(
                            words = uiState.words,
                            wordsError = uiState.wordsError,
                            filledCount = uiState.filledWordCount,
                            isLoading = uiState.isLoading,
                            onWordChange = { index, word -> viewModel.onWordChange(index, word) },
                            onPasteAll = {
                                clipboardManager.getText()?.text?.let { raw ->
                                    viewModel.parsePastedWords(raw)
                                    Toast.makeText(context, "24 words parsed from clipboard!", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onVerifyClick = { viewModel.proceedToPinFromWords() },
                            onSwitchToFallback = { viewModel.switchToFallbackOtp(context) },
                            cardWhite = cardWhite,
                            primaryTeal = primaryTeal,
                            textPrimary = textPrimary,
                            textSecondary = textSecondary,
                            borderLight = borderLight,
                            amberWarning = amberWarning,
                            successGreen = successGreen
                        )
                    }

                    RestoreStep.FALLBACK_OTP -> {
                        FallbackOtpStepContent(
                            contactTarget = uiState.recoveryMaskedTarget.ifBlank { uiState.contactNumber },
                            deliveryChannel = uiState.recoveryDeliveryChannel,
                            otpCode = uiState.otpCode,
                            otpError = uiState.otpError,
                            isLoading = uiState.isLoading,
                            onOtpChange = { viewModel.onOtpChange(it) },
                            onVerifyClick = { viewModel.verifyFallbackOtp(context, onSuccess = onRestoreSuccess) },
                            onResendClick = { viewModel.resendFallbackOtp(context) },
                            cardWhite = cardWhite,
                            primaryTeal = primaryTeal,
                            textPrimary = textPrimary,
                            textSecondary = textSecondary,
                            borderLight = borderLight
                        )
                    }

                    RestoreStep.PIN_CODE -> {
                        PinCodeStepContent(
                            pinCode = uiState.pinCode,
                            expectedPinLength = uiState.expectedPinLength,
                            pinError = uiState.pinError,
                            isLoading = uiState.isLoading,
                            onPinChange = { viewModel.onPinChange(it) },
                            onRestoreClick = { viewModel.executeRestore(context, onSuccess = onRestoreSuccess) },
                            cardWhite = cardWhite,
                            primaryTeal = primaryTeal,
                            textPrimary = textPrimary,
                            textSecondary = textSecondary,
                            borderLight = borderLight
                        )
                    }

                    RestoreStep.RESTORING -> {}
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
                    // STATE 1: VERIFYING / LOADING (Simple & clean)
                    // -------------------------------------------------------------
                    Spacer(modifier = Modifier.height(10.dp))

                    CircularProgressIndicator(
                        color = primaryTeal,
                        strokeWidth = 3.5.dp,
                        modifier = Modifier.size(48.dp)
                    )

                    Spacer(modifier = Modifier.height(18.dp))

                    Text(
                        text = uiState.loadingTitle ?: "Verifying...",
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
                    // STATE 2: VERIFICATION ERROR / ACCOUNT NOT FOUND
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
                                text = if (uiState.isAccountIdNotFound) "Account Not Found" else "Verification Error",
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

                    if (uiState.isAccountIdNotFound) {
                        // Action 1: "Register a New Account" Button
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = metrics.smallButtonMinHeight)
                                .clip(RoundedCornerShape(24.dp))
                                .clickable {
                                    viewModel.dismissError()
                                    onNavigateToRegister()
                                },
                            shape = RoundedCornerShape(24.dp),
                            color = primaryTeal
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = metrics.smallButtonMinHeight)
                                    .background(
                                        Brush.horizontalGradient(
                                            listOf(Color(0xFF1E758C), Color(0xFF2B8EA6))
                                        )
                                    )
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PersonAdd,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = "Create New Account",
                                        color = Color.White,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Action 2: "Try Another ID" Button
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = metrics.smallButtonMinHeight)
                                .clip(RoundedCornerShape(24.dp))
                                .clickable { viewModel.dismissError() },
                            shape = RoundedCornerShape(24.dp),
                            color = Color(0xFFF1F5F9)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = metrics.smallButtonMinHeight)
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Try Another Account ID",
                                    color = textSecondary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    } else {
                        // Generic "Got It, Try Again" Button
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
                    }

                    Spacer(modifier = Modifier.height(18.dp))
                }
            }
            }
        }
    }
}

// =========================================================================
// 1. STEP 1: ACCOUNT ID CONTENT
// =========================================================================

@Composable
private fun AccountIdStepContent(
    accountId: String,
    accountIdError: String?,
    isLoading: Boolean,
    onAccountIdChange: (String) -> Unit,
    onVerifyClick: () -> Unit,
    onRecoverViaPhoneEmail: () -> Unit,
    cardWhite: Color,
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color,
    borderLight: Color,
    onPaste: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            text = "Enter Your Account ID",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = textPrimary
        )
        Text(
            text = "Enter the Sovereign Account ID you received during registration to verify your identity.",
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
                if (accountIdError != null) Color(0xFFEF4444) else borderLight
            )
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                OutlinedTextField(
                    value = accountId,
                    onValueChange = onAccountIdChange,
                    label = { Text("Sovereign Account ID") },
                    placeholder = { Text("KTD6-G2FG-MC34") },
                    isError = accountIdError != null,
                    leadingIcon = {
                        Icon(
                            Icons.Default.Badge,
                            contentDescription = null,
                            tint = if (accountIdError != null) Color(0xFFDC2626) else primaryTeal
                        )
                    },
                    trailingIcon = {
                        IconButton(onClick = onPaste) {
                            Icon(
                                Icons.Default.ContentPaste,
                                contentDescription = "Paste ID",
                                tint = primaryTeal
                            )
                        }
                    },
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )
            }
        }

        // Action Button (Hides when loading/verifying, directly below card)
        AnimatedVisibility(
            visible = !isLoading,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FloatingPillButton(
                    text = "Verify Account ID",
                    onClick = onVerifyClick,
                    primaryColor = primaryTeal,
                    isReady = accountId.isNotBlank() && accountId.length >= 8
                )

                TextButton(
                    onClick = onRecoverViaPhoneEmail,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Forgot Account ID? Recover via Phone or Email OTP",
                        color = primaryTeal,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

// =========================================================================
// 2. STEP 2: VERIFY CONTACT CONTENT (PHONE OR EMAIL)
// =========================================================================

@Composable
private fun VerifyContactStepContent(
    contactNumber: String,
    contactError: String?,
    isLoading: Boolean,
    onContactChange: (String) -> Unit,
    onConfirmClick: () -> Unit,
    onRecoverViaOtpClick: () -> Unit,
    cardWhite: Color,
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color,
    borderLight: Color
) {
    val trimmedContact = contactNumber.trim()
    val isEmailReady = trimmedContact.contains("@") && trimmedContact.contains(".")
    val isPhoneReady = !trimmedContact.contains("@") && trimmedContact.filter { it.isDigit() }.length >= 10
    val isContactReady = isEmailReady || isPhoneReady

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            text = "Verify Account Contact",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = textPrimary
        )
        Text(
            text = "Enter your registered mobile number or email address to continue with 24-word recovery or request a recovery OTP.",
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
                if (contactError != null) Color(0xFFEF4444) else borderLight
            )
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                OutlinedTextField(
                    value = contactNumber,
                    onValueChange = onContactChange,
                    label = { Text("Registered Phone or Email") },
                    placeholder = { Text("+919876543210 or name@example.com") },
                    isError = contactError != null,
                    leadingIcon = {
                        Icon(
                            if (trimmedContact.contains("@")) Icons.Default.Email else Icons.Default.Phone,
                            contentDescription = null,
                            tint = if (contactError != null) Color(0xFFDC2626) else primaryTeal
                        )
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (trimmedContact.contains("@")) KeyboardType.Email else KeyboardType.Text
                    ),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )
            }
        }

        // Action Buttons (Hide when loading/verifying)
        AnimatedVisibility(
            visible = !isLoading,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FloatingPillButton(
                    text = "Continue to 24 Recovery Words",
                    onClick = onConfirmClick,
                    primaryColor = primaryTeal,
                    isReady = isContactReady
                )

                OutlinedButton(
                    onClick = onRecoverViaOtpClick,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(24.dp),
                    border = androidx.compose.foundation.BorderStroke(1.2.dp, primaryTeal)
                ) {
                    Text(
                        text = "Send Phone / Email Recovery OTP",
                        color = primaryTeal,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

// =========================================================================
// 3. STEP 3: 24 WORDS CONTENT (+ FALLBACK BUTTON)
// =========================================================================

@Composable
private fun Words24StepContent(
    words: List<String>,
    wordsError: String?,
    filledCount: Int,
    isLoading: Boolean,
    onWordChange: (Int, String) -> Unit,
    onPasteAll: () -> Unit,
    onVerifyClick: () -> Unit,
    onSwitchToFallback: () -> Unit,
    cardWhite: Color,
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color,
    borderLight: Color,
    amberWarning: Color,
    successGreen: Color
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(
            text = "Enter 24 Recovery Words",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = textPrimary
        )
        Text(
            text = "Enter the 24 words in exact order, or tap 'Paste All Words' to paste from your clipboard.",
            fontSize = 13.sp,
            color = textSecondary
        )

        // Card with 1-Tap Paste and Words Grid
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = cardWhite,
            shadowElevation = 2.dp,
            border = androidx.compose.foundation.BorderStroke(
                1.dp,
                if (wordsError != null) Color(0xFFEF4444) else borderLight
            )
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                // Header Action: Progress Pill + Paste All Words
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (filledCount == 24) successGreen.copy(alpha = 0.12f) else primaryTeal.copy(alpha = 0.1f)
                    ) {
                        Text(
                            text = "$filledCount / 24 Words",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            color = if (filledCount == 24) successGreen else primaryTeal,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onPasteAll() },
                        color = primaryTeal.copy(alpha = 0.12f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                Icons.Default.ContentPaste,
                                contentDescription = null,
                                tint = primaryTeal,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                "Paste All Words",
                                color = primaryTeal,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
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
                            val isBlankAndErrored = word.isBlank() && wordsError != null

                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 34.dp),
                                shape = RoundedCornerShape(6.dp),
                                color = when {
                                    word.isNotBlank() -> primaryTeal.copy(alpha = 0.08f)
                                    isBlankAndErrored -> Color(0xFFFEF2F2)
                                    else -> Color(0xFFF1F5F9)
                                },
                                border = when {
                                    isBlankAndErrored -> androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFEF4444))
                                    word.isNotBlank() -> androidx.compose.foundation.BorderStroke(1.dp, primaryTeal.copy(alpha = 0.3f))
                                    else -> null
                                }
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
                                        color = if (isBlankAndErrored) Color(0xFFEF4444) else textSecondary,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(
                                        text = word.ifBlank { "..." },
                                        fontSize = 11.sp,
                                        color = when {
                                            word.isNotBlank() -> textPrimary
                                            isBlankAndErrored -> Color(0xFFEF4444)
                                            else -> textSecondary.copy(alpha = 0.5f)
                                        },
                                        fontWeight = if (word.isNotBlank()) FontWeight.SemiBold else FontWeight.Normal,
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

        // Action Button (Hides when loading/verifying, directly below card)
        AnimatedVisibility(
            visible = !isLoading,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            FloatingPillButton(
                text = "Verify 24 Words",
                onClick = onVerifyClick,
                primaryColor = primaryTeal,
                isReady = filledCount == 24
            )
        }

        // FALLBACK: "Lost your 24 words?"
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { onSwitchToFallback() },
            shape = RoundedCornerShape(12.dp),
            color = amberWarning.copy(alpha = 0.08f),
            border = androidx.compose.foundation.BorderStroke(1.dp, amberWarning.copy(alpha = 0.25f))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Lost your 24 words?",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = amberWarning
                    )
                    Text(
                        text = "Recover via Phone or Email OTP verification",
                        fontSize = 11.sp,
                        color = textSecondary
                    )
                }
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = amberWarning,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
    }
}

// =========================================================================
// 3B. FALLBACK OTP STEP CONTENT
// =========================================================================

@Composable
private fun FallbackOtpStepContent(
    contactTarget: String,
    deliveryChannel: String,
    otpCode: String,
    otpError: String?,
    isLoading: Boolean,
    onOtpChange: (String) -> Unit,
    onVerifyClick: () -> Unit,
    onResendClick: () -> Unit,
    cardWhite: Color,
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color,
    borderLight: Color
) {
    val channelLabel = if (deliveryChannel.equals("PHONE", ignoreCase = true)) "phone number" else "email"
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            text = "Enter Recovery Code",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = textPrimary
        )
        Text(
            text = "We sent a 6-digit verification code to your $channelLabel ($contactTarget) to confirm account ownership.",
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
                    label = { Text("6-Digit Verification Code") },
                    placeholder = { Text("000000") },
                    isError = otpError != null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(
                        textAlign = TextAlign.Center,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 6.sp,
                        fontFamily = FontFamily.Monospace
                    ),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )
            }
        }

        // Action Button (Hides when loading/verifying, directly below card)
        AnimatedVisibility(
            visible = !isLoading,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FloatingPillButton(
                    text = "Verify & Recover Account",
                    onClick = onVerifyClick,
                    primaryColor = primaryTeal,
                    isReady = otpCode.length == 6
                )
                TextButton(
                    onClick = onResendClick,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Resend Verification Code",
                        color = primaryTeal,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

// =========================================================================
// 4. STEP 4: VAULT / SOVEREIGN PIN CONTENT
// =========================================================================

@Composable
private fun PinCodeStepContent(
    pinCode: String,
    expectedPinLength: Int,
    pinError: String?,
    isLoading: Boolean,
    onPinChange: (String) -> Unit,
    onRestoreClick: () -> Unit,
    cardWhite: Color,
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color,
    borderLight: Color
) {
    val isVaultMode = expectedPinLength == 6
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            text = if (isVaultMode) "Enter 6-Digit Vault PIN" else "Enter 8-Digit Sovereign PIN",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = textPrimary
        )
        Text(
            text = if (isVaultMode) {
                "Enter the 6-digit Backup Vault PIN you configured to unwrap your encrypted master keys."
            } else {
                "Enter the 8-digit Sovereign PIN issued during registration to complete 3-factor verification."
            },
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
                if (pinError != null) Color(0xFFEF4444) else borderLight
            )
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                OutlinedTextField(
                    value = pinCode,
                    onValueChange = onPinChange,
                    label = { Text(if (isVaultMode) "6-Digit Backup Vault PIN" else "8-Digit Sovereign PIN") },
                    placeholder = { Text(if (isVaultMode) "••••••" else "••••••••") },
                    isError = pinError != null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(
                        textAlign = TextAlign.Center,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 6.sp,
                        fontFamily = FontFamily.Monospace
                    ),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = if (isVaultMode) {
                        "PIN decrypts your escrowed Backup Key Vault"
                    } else {
                        "Combined with your 24 words to authorize this device"
                    },
                    fontSize = 11.sp,
                    color = textSecondary
                )
            }
        }

        // Action Button (Hides when loading/verifying, directly below card)
        AnimatedVisibility(
            visible = !isLoading,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            FloatingPillButton(
                text = "Restore Sovereign Account",
                onClick = onRestoreClick,
                primaryColor = primaryTeal,
                isReady = pinCode.length == expectedPinLength
            )
        }
    }
}

// =========================================================================
// FLOATING PILL BUTTON (Dual: Visual Feedback + Clickable Validation)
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
