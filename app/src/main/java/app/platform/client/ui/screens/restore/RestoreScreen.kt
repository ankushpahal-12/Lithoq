package app.platform.client.ui.screens.restore

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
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

private object RestorePalette {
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

private fun readClipboardText(context: Context): String? {
    val cm = context.applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        ?: return null
    val clip = cm.primaryClip ?: return null
    if (clip.itemCount <= 0) return null
    return clip.getItemAt(0)?.coerceToText(context)?.toString()?.takeIf { it.isNotBlank() }
}

@Composable
fun RestoreScreen(
    viewModel: RestoreViewModel = viewModel(),
    onRestoreSuccess: () -> Unit = {},
    onBackClick: () -> Unit = {},
    @Suppress("UNUSED_PARAMETER") onNavigateToRegister: () -> Unit = {}
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val uiState by viewModel.uiState.collectAsState()
    var pendingSimAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    val simPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        SimBindingManager.invalidateCache()
        val action = pendingSimAction
        pendingSimAction = null
        if (SimBindingManager.hasAllRequiredSimPermissions(context)) {
            action?.invoke()
        } else {
            viewModel.reportSimPermissionRequired()
        }
    }

    val runWithRequiredSimPermission: (() -> Unit) -> Unit = { action ->
        if (!SimBindingManager.hasAllRequiredSimPermissions(context)) {
            pendingSimAction = action
            simPermissionLauncher.launch(SimBindingManager.getRequiredRuntimePermissions())
        } else {
            action()
        }
    }

    val metrics = LithoqMetrics

    BackHandler(enabled = uiState.currentStep != RestoreStep.RESTORING) {
        if (uiState.activeError != null && !uiState.isLoading) {
            viewModel.dismissError()
        } else {
            viewModel.handleBackNavigation(onBackClick)
        }
    }

    if (uiState.currentStep == RestoreStep.RESTORING) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(RestorePalette.BgScreen),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.padding(32.dp)
            ) {
                CircularProgressIndicator(
                    color = RestorePalette.PrimaryTeal,
                    strokeWidth = 3.5.dp,
                    modifier = Modifier.size(48.dp)
                )
                Text(
                    text = "Restoring your account",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = RestorePalette.TextPrimary
                )
                Text(
                    text = "Preparing your chats and device security...",
                    fontSize = 14.sp,
                    color = RestorePalette.TextSecondary,
                    textAlign = TextAlign.Center
                )
            }
        }
        return
    }

    val stepLabel = when (uiState.currentStep) {
        RestoreStep.ACCOUNT_LOOKUP -> "Step 1 of 3"
        RestoreStep.WORDS_24, RestoreStep.FALLBACK_OTP -> "Step 2 of 3"
        RestoreStep.PIN_CODE -> "Step 3 of 3"
        RestoreStep.RESTORING -> ""
    }

    val headerTitle = when (uiState.currentStep) {
        RestoreStep.ACCOUNT_LOOKUP -> "Recover your account"
        RestoreStep.WORDS_24 -> "Enter recovery words"
        RestoreStep.FALLBACK_OTP -> "Verify your code"
        RestoreStep.PIN_CODE -> if (uiState.expectedPinLength == 6) "Enter backup PIN" else "Enter Vault PIN"
        RestoreStep.RESTORING -> ""
    }

    val headerSubtitle = when (uiState.currentStep) {
        RestoreStep.ACCOUNT_LOOKUP ->
            "Enter your phone number or Account ID with your active SIM inserted."
        RestoreStep.WORDS_24 ->
            "Type all 24 recovery words in exact order, or tap Paste all."
        RestoreStep.FALLBACK_OTP -> {
            val target = uiState.recoveryMaskedTarget.ifBlank { uiState.identifier }
            "Enter the 6-digit verification code sent to $target."
        }
        RestoreStep.PIN_CODE -> if (uiState.expectedPinLength == 6) {
            "Enter your 6-digit Backup Vault PIN to unlock your recovery keys."
        } else {
            "Enter your 8-digit Vault PIN to finish restoring access."
        }
        RestoreStep.RESTORING -> ""
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(RestorePalette.BgScreen)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Minimal Flat Top Navigation Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .heightIn(min = 54.dp)
                    .padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = {
                    focusManager.clearFocus()
                    viewModel.handleBackNavigation(onBackClick)
                }) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = RestorePalette.TextPrimary
                    )
                }

                if (stepLabel.isNotEmpty()) {
                    Text(
                        text = stepLabel,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = RestorePalette.TextSecondary,
                        modifier = Modifier.padding(end = 10.dp)
                    )
                }
            }

            // Cardless Scroll Body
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
                        color = RestorePalette.TextPrimary
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = headerSubtitle,
                        fontSize = 14.sp,
                        color = RestorePalette.TextSecondary,
                        lineHeight = 20.sp
                    )

                    Spacer(modifier = Modifier.height(26.dp))

                    AnimatedContent(
                        targetState = uiState.currentStep,
                        transitionSpec = {
                            LithoqMotion.sharedAxisX(isForward = targetState.ordinal >= initialState.ordinal)
                        },
                        label = "RestoreStepTransition"
                    ) { step ->
                        when (step) {
                            RestoreStep.ACCOUNT_LOOKUP -> {
                                AccountLookupStepContent(
                                    identifier = uiState.identifier,
                                    isAccountIdMode = uiState.isAccountIdMode,
                                    identifierError = uiState.identifierError,
                                    rateLimitLockSeconds = uiState.rateLimitLockSeconds,
                                    isLoading = uiState.isLoading,
                                    onToggleMode = { viewModel.toggleIdentifierMode() },
                                    onIdentifierChange = { viewModel.onIdentifierChange(it) },
                                    onPasteId = {
                                        readClipboardText(context)?.let { text ->
                                            viewModel.onIdentifierChange(text)
                                        }
                                    },
                                    onWordsContinueClick = {
                                        focusManager.clearFocus()
                                        runWithRequiredSimPermission {
                                            viewModel.proceedToWordsFromLookup(context)
                                        }
                                    },
                                    onOtpRecoverClick = {
                                        focusManager.clearFocus()
                                        runWithRequiredSimPermission {
                                            viewModel.initiateOtpRecovery(context, isResend = false)
                                        }
                                    }
                                )
                            }

                            RestoreStep.WORDS_24 -> {
                                Words24StepContent(
                                    words = uiState.words,
                                    filledCount = uiState.filledWordCount,
                                    areAllWordsFilled = uiState.areAll24WordsFilled,
                                    wordsError = uiState.wordsError,
                                    isLoading = uiState.isLoading,
                                    onWordChange = { idx, word -> viewModel.onWordChange(idx, word) },
                                    onPasteMulti = { raw ->
                                        val count = viewModel.parsePastedWords(raw)
                                        if (count > 0) {
                                            Toast.makeText(
                                                context,
                                                "Filled $count recovery words",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        } else {
                                            Toast.makeText(
                                                context,
                                                "Clipboard does not contain recovery words",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    },
                                    onPasteAll = {
                                        val clipText = readClipboardText(context)
                                        if (clipText != null) {
                                            val count = viewModel.parsePastedWords(clipText)
                                            Toast.makeText(
                                                context,
                                                "Filled $count recovery words",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        } else {
                                            Toast.makeText(
                                                context,
                                                "Clipboard is empty",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    },
                                    onContinueClick = {
                                        focusManager.clearFocus()
                                        viewModel.proceedToPinFromWords()
                                    },
                                    onSwitchToOtpClick = {
                                        focusManager.clearFocus()
                                        runWithRequiredSimPermission {
                                            viewModel.initiateOtpRecovery(context, isResend = false)
                                        }
                                    }
                                )
                            }

                            RestoreStep.FALLBACK_OTP -> {
                                FallbackOtpStepContent(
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
                                        runWithRequiredSimPermission {
                                            viewModel.verifyFallbackOtp(context, onSuccess = onRestoreSuccess)
                                        }
                                    },
                                    onResendClick = {
                                        runWithRequiredSimPermission {
                                            viewModel.initiateOtpRecovery(context, isResend = true)
                                        }
                                    }
                                )
                            }

                            RestoreStep.PIN_CODE -> {
                                PinCodeStepContent(
                                    pinCode = uiState.pinCode,
                                    expectedPinLength = uiState.expectedPinLength,
                                    isPinVisible = uiState.isPinVisible,
                                    pinError = uiState.pinError,
                                    isLoading = uiState.isLoading,
                                    onPinChange = { viewModel.onPinChange(it) },
                                    onTogglePinVisibility = { viewModel.togglePinVisibility() },
                                    onRestoreClick = {
                                        focusManager.clearFocus()
                                        runWithRequiredSimPermission {
                                            viewModel.executeRestore(context, onSuccess = onRestoreSuccess)
                                        }
                                    }
                                )
                            }

                            RestoreStep.RESTORING -> {}
                        }
                    }
                }
            }
        }

        // Unified Bottom Dialog Modal for Loading & Errors (matching LoginScreen & CreateAccountScreen)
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
                iconColor = RestorePalette.DangerRed,
                iconBgColor = Color(0xFFFEF2F2),
                primaryButtonText = "Try again",
                onPrimaryClick = { viewModel.dismissError() }
            )
        }
    }
}

// =========================================================================
// STEP 1: ACCOUNT LOOKUP (PHONE NUMBER OR ACCOUNT ID)
// =========================================================================

@Composable
private fun AccountLookupStepContent(
    identifier: String,
    isAccountIdMode: Boolean,
    identifierError: String?,
    rateLimitLockSeconds: Int,
    isLoading: Boolean,
    onToggleMode: () -> Unit,
    onIdentifierChange: (String) -> Unit,
    onPasteId: () -> Unit,
    onWordsContinueClick: () -> Unit,
    onOtpRecoverClick: () -> Unit
) {
    val isLocked = rateLimitLockSeconds > 0

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (isAccountIdMode) "Account ID" else "Phone number",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = RestorePalette.TextPrimary
            )
            Text(
                text = if (isAccountIdMode) "Use phone number" else "Use Account ID",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = RestorePalette.PrimaryTeal,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = !isLoading) { onToggleMode() }
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        OutlinedTextField(
            value = identifier,
            onValueChange = onIdentifierChange,
            modifier = Modifier.fillMaxWidth(),
            enabled = !isLoading,
            isError = identifierError != null,
            placeholder = {
                Text(
                    text = if (isAccountIdMode) "AC-XXXX-XXXX-XXXX" else "+91 98765 43210",
                    color = RestorePalette.TextMuted,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = if (isAccountIdMode) Icons.Default.Key else Icons.Default.Phone,
                    contentDescription = null,
                    tint = if (identifier.isNotBlank()) RestorePalette.PrimaryTeal else RestorePalette.TextMuted,
                    modifier = Modifier.size(19.dp)
                )
            },
            trailingIcon = {
                if (identifier.isNotEmpty()) {
                    IconButton(onClick = { onIdentifierChange("") }) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Clear",
                            tint = RestorePalette.TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                } else if (isAccountIdMode) {
                    IconButton(onClick = onPasteId) {
                        Icon(
                            imageVector = Icons.Default.ContentPaste,
                            contentDescription = "Paste Account ID",
                            tint = RestorePalette.PrimaryTeal,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            },
            textStyle = LocalTextStyle.current.copy(
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = if (isAccountIdMode) FontFamily.Monospace else FontFamily.Default,
                color = RestorePalette.TextPrimary
            ),
            shape = RoundedCornerShape(14.dp),
            colors = restoreTextFieldColors(),
            singleLine = true,
            maxLines = 1,
            keyboardOptions = KeyboardOptions(
                keyboardType = if (isAccountIdMode) KeyboardType.Ascii else KeyboardType.Phone,
                imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(onDone = { onWordsContinueClick() })
        )

        if (identifierError != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = identifierError,
                fontSize = 12.5.sp,
                color = RestorePalette.DangerRed,
                lineHeight = 17.sp
            )
        }

        Spacer(modifier = Modifier.height(24.dp))

        Button(
            onClick = onWordsContinueClick,
            enabled = !isLoading && identifier.isNotBlank(),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.buttonMinHeight),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = RestorePalette.PrimaryTeal,
                contentColor = Color.White,
                disabledContainerColor = RestorePalette.TextMuted.copy(alpha = 0.45f),
                disabledContentColor = Color.White
            )
        ) {
            Text(
                text = "Continue with 24 words",
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        OutlinedButton(
            onClick = onOtpRecoverClick,
            enabled = !isLoading && !isLocked && identifier.isNotBlank(),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.buttonMinHeight),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = RestorePalette.SurfaceMuted,
                contentColor = RestorePalette.TextPrimary
            ),
            border = BorderStroke(1.dp, RestorePalette.BorderLight)
        ) {
            Text(
                text = if (isLocked) {
                    "Code locked · ${RestoreViewModel.formatDurationMmSs(rateLimitLockSeconds)}"
                } else {
                    "Send verification code instead"
                },
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (isLocked) RestorePalette.DangerRed else RestorePalette.TextPrimary
            )
        }
    }
}

// =========================================================================
// STEP 2A: EDITABLE 2-COLUMN 24-WORD RECOVERY GRID
// =========================================================================

@Composable
private fun Words24StepContent(
    words: List<String>,
    filledCount: Int,
    areAllWordsFilled: Boolean,
    wordsError: String?,
    isLoading: Boolean,
    onWordChange: (Int, String) -> Unit,
    onPasteMulti: (String) -> Unit,
    onPasteAll: () -> Unit,
    onContinueClick: () -> Unit,
    onSwitchToOtpClick: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "$filledCount of 24 words entered",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (filledCount == 24) RestorePalette.EmeraldAccent else RestorePalette.TextPrimary
            )

            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = !isLoading) { onPasteAll() },
                shape = RoundedCornerShape(10.dp),
                color = RestorePalette.SurfaceMuted,
                border = BorderStroke(1.dp, RestorePalette.BorderLight)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentPaste,
                        contentDescription = null,
                        tint = RestorePalette.PrimaryTeal,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Paste all",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = RestorePalette.PrimaryTeal
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Editable 2-column grid so users can type individual words OR paste all 24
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
                        val wordIndex = rowIdx * 2 + colIdx
                        EditableWordCell(
                            indexOneBased = wordIndex + 1,
                            value = word,
                            hasErrorHighlight = wordsError != null && word.isBlank(),
                            imeAction = if (wordIndex == 23) ImeAction.Done else ImeAction.Next,
                            onValueChange = { incoming ->
                                val normalized = incoming.replace("\r", " ").replace("\n", " ")
                                if (normalized.trim().contains(" ")) {
                                    onPasteMulti(normalized)
                                } else {
                                    onWordChange(wordIndex, normalized.trim())
                                }
                            },
                            onDone = onContinueClick,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        if (wordsError != null) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = wordsError,
                fontSize = 12.5.sp,
                color = RestorePalette.DangerRed,
                lineHeight = 17.sp
            )
        }

        Spacer(modifier = Modifier.height(20.dp))

        Button(
            onClick = onContinueClick,
            enabled = areAllWordsFilled && !isLoading,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.buttonMinHeight),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = RestorePalette.PrimaryTeal,
                contentColor = Color.White,
                disabledContainerColor = RestorePalette.TextMuted.copy(alpha = 0.45f),
                disabledContentColor = Color.White
            )
        ) {
            Text(
                text = "Continue",
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(enabled = !isLoading) { onSwitchToOtpClick() }
                .padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.Center
        ) {
            Text(
                text = "Don't have your 24 words? Use verification code",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = RestorePalette.PrimaryTeal
            )
        }
    }
}

@Composable
private fun EditableWordCell(
    indexOneBased: Int,
    value: String,
    hasErrorHighlight: Boolean,
    imeAction: ImeAction,
    onValueChange: (String) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier
) {
    var isFocused by remember { mutableStateOf(false) }

    val borderColor = when {
        hasErrorHighlight -> RestorePalette.DangerRed
        isFocused -> RestorePalette.PrimaryTeal
        else -> RestorePalette.BorderLight
    }
    val cellBg = if (hasErrorHighlight) Color(0xFFFEF2F2) else RestorePalette.SurfaceMuted

    Row(
        modifier = modifier
            .heightIn(min = 42.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(cellBg)
            .border(1.dp, borderColor, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Text(
            text = indexOneBased.toString().padStart(2, '0'),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = FontFamily.Monospace,
            color = if (hasErrorHighlight) RestorePalette.DangerRed else RestorePalette.TextMuted
        )

        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(
                    text = "word",
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    color = RestorePalette.TextMuted.copy(alpha = 0.7f),
                    maxLines = 1
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { isFocused = it.isFocused },
                singleLine = true,
                cursorBrush = SolidColor(RestorePalette.PrimaryTeal),
                textStyle = TextStyle(
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    color = RestorePalette.TextPrimary
                ),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Ascii,
                    autoCorrectEnabled = false,
                    imeAction = imeAction
                ),
                keyboardActions = KeyboardActions(
                    onDone = { onDone() }
                )
            )
        }
    }
}

// =========================================================================
// STEP 2B: RECOVERY OTP VERIFICATION WITH TIMERS & LOCKOUT
// =========================================================================

@Composable
private fun FallbackOtpStepContent(
    otpCode: String,
    otpError: String?,
    resendCooldownSeconds: Int,
    resendsRemaining: Int,
    attemptsRemaining: Int,
    rateLimitLockSeconds: Int,
    isLoading: Boolean,
    onOtpChange: (String) -> Unit,
    onVerifyClick: () -> Unit,
    onResendClick: () -> Unit
) {
    val isLocked = rateLimitLockSeconds > 0
    val canResend = !isLocked && resendCooldownSeconds == 0 && resendsRemaining > 0 && !isLoading

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "6-digit verification code",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = RestorePalette.TextPrimary
            )
            Text(
                text = "${otpCode.length}/6",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.Monospace,
                color = if (otpCode.length == 6) RestorePalette.EmeraldAccent else RestorePalette.TextMuted
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        OutlinedTextField(
            value = otpCode,
            onValueChange = onOtpChange,
            modifier = Modifier.fillMaxWidth(),
            enabled = !isLoading && !isLocked,
            isError = otpError != null || isLocked,
            placeholder = {
                Text(
                    text = "000000",
                    color = RestorePalette.TextMuted,
                    fontSize = 14.sp
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = if (otpCode.isNotEmpty()) RestorePalette.PrimaryTeal else RestorePalette.TextMuted,
                    modifier = Modifier.size(19.dp)
                )
            },
            textStyle = LocalTextStyle.current.copy(
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
                color = RestorePalette.TextPrimary
            ),
            shape = RoundedCornerShape(14.dp),
            colors = restoreTextFieldColors(),
            singleLine = true,
            maxLines = 1,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(
                onDone = { if (otpCode.length == 6 && !isLocked) onVerifyClick() }
            )
        )

        Spacer(modifier = Modifier.height(14.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val statusText = when {
                isLocked -> "Locked · Retry in ${RestoreViewModel.formatDurationMmSs(rateLimitLockSeconds)}"
                resendCooldownSeconds > 0 ->
                    "Resend in ${RestoreViewModel.formatDurationMmSs(resendCooldownSeconds)}"
                resendsRemaining > 0 -> "Didn't receive a code?"
                else -> "No resends remaining"
            }

            Text(
                text = statusText,
                fontSize = 12.5.sp,
                color = if (isLocked || resendsRemaining == 0) {
                    RestorePalette.DangerRed
                } else {
                    RestorePalette.TextSecondary
                }
            )

            Text(
                text = if (resendsRemaining > 0) "Resend code ($resendsRemaining left)" else "Resend limit reached",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (canResend) RestorePalette.PrimaryTeal else RestorePalette.TextMuted,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = canResend) { onResendClick() }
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
                RestorePalette.DangerRed
            } else {
                RestorePalette.TextSecondary
            }
        )

        if (otpError != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = otpError,
                fontSize = 12.5.sp,
                color = RestorePalette.DangerRed,
                lineHeight = 17.sp
            )
        }

        Spacer(modifier = Modifier.height(24.dp))

        Button(
            onClick = onVerifyClick,
            enabled = otpCode.length == 6 && !isLocked && !isLoading,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.buttonMinHeight),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = RestorePalette.PrimaryTeal,
                contentColor = Color.White,
                disabledContainerColor = RestorePalette.TextMuted.copy(alpha = 0.45f),
                disabledContentColor = Color.White
            )
        ) {
            Text(
                text = if (isLocked) {
                    "Try again in ${RestoreViewModel.formatDurationMmSs(rateLimitLockSeconds)}"
                } else {
                    "Verify & Continue"
                },
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

// =========================================================================
// STEP 3: PIN ENTRY (6-DIGIT BACKUP VAULT OR 8-DIGIT VAULT PIN)
// =========================================================================

@Composable
private fun PinCodeStepContent(
    pinCode: String,
    expectedPinLength: Int,
    isPinVisible: Boolean,
    pinError: String?,
    isLoading: Boolean,
    onPinChange: (String) -> Unit,
    onTogglePinVisibility: () -> Unit,
    onRestoreClick: () -> Unit
) {
    val isVaultMode = expectedPinLength == 6

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (isVaultMode) "6-digit Backup PIN" else "8-digit Vault PIN",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = RestorePalette.TextPrimary
            )
            Text(
                text = "${pinCode.length}/$expectedPinLength",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.Monospace,
                color = if (pinCode.length == expectedPinLength) {
                    RestorePalette.EmeraldAccent
                } else {
                    RestorePalette.TextMuted
                }
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        OutlinedTextField(
            value = pinCode,
            onValueChange = onPinChange,
            modifier = Modifier.fillMaxWidth(),
            enabled = !isLoading,
            isError = pinError != null,
            placeholder = {
                Text(
                    text = if (isVaultMode) "Enter 6-digit PIN" else "Enter 8-digit PIN",
                    color = RestorePalette.TextMuted,
                    fontSize = 14.sp
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = if (pinCode.isNotEmpty()) RestorePalette.PrimaryTeal else RestorePalette.TextMuted,
                    modifier = Modifier.size(19.dp)
                )
            },
            trailingIcon = {
                IconButton(onClick = onTogglePinVisibility) {
                    Icon(
                        imageVector = if (isPinVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = if (isPinVisible) "Hide PIN" else "Show PIN",
                        tint = RestorePalette.TextSecondary,
                        modifier = Modifier.size(19.dp)
                    )
                }
            },
            singleLine = true,
            visualTransformation = if (isPinVisible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.NumberPassword,
                imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(
                onDone = {
                    if (pinCode.length == expectedPinLength && !isLoading) {
                        onRestoreClick()
                    }
                }
            ),
            textStyle = LocalTextStyle.current.copy(
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
                letterSpacing = if (pinCode.isNotEmpty() && !isPinVisible) 3.sp else 0.5.sp,
                color = RestorePalette.TextPrimary
            ),
            shape = RoundedCornerShape(14.dp),
            colors = restoreTextFieldColors()
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = if (isVaultMode) {
                "Unlocks your encrypted cloud backup onto this phone."
            } else {
                "Verified alongside your 24 recovery words to bind this phone and SIM."
            },
            fontSize = 12.sp,
            color = RestorePalette.TextSecondary,
            lineHeight = 17.sp
        )

        if (pinError != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = pinError,
                fontSize = 12.5.sp,
                color = RestorePalette.DangerRed,
                lineHeight = 17.sp
            )
        }

        Spacer(modifier = Modifier.height(24.dp))

        Button(
            onClick = onRestoreClick,
            enabled = pinCode.length == expectedPinLength && !isLoading,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.buttonMinHeight),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = RestorePalette.PrimaryTeal,
                contentColor = Color.White,
                disabledContainerColor = RestorePalette.TextMuted.copy(alpha = 0.45f),
                disabledContentColor = Color.White
            )
        ) {
            Text(
                text = "Restore account",
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun restoreTextFieldColors(): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = RestorePalette.PrimaryTeal,
    unfocusedBorderColor = RestorePalette.BorderLight,
    disabledBorderColor = RestorePalette.BorderLight,
    errorBorderColor = RestorePalette.DangerRed,
    focusedContainerColor = RestorePalette.SurfaceMuted,
    unfocusedContainerColor = RestorePalette.SurfaceMuted,
    disabledContainerColor = RestorePalette.SurfaceMuted,
    errorContainerColor = RestorePalette.SurfaceMuted,
    focusedTextColor = RestorePalette.TextPrimary,
    unfocusedTextColor = RestorePalette.TextPrimary,
    cursorColor = RestorePalette.PrimaryTeal
)
