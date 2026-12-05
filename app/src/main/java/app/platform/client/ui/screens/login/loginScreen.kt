package app.platform.client.ui.screens.login

import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth

/**
 * LITHOQ Single-Screen Progressive Login Flow.
 *
 * Key Architecture:
 * 1. Zero border-radius edge-to-edge top strip (Back button + LITHOQ brand); content scrolls underneath.
 * 2. Centered "Welcome Back" typography.
 * 3. Single-screen progressive transitions: Step 1 (Empty Identifier) -> Step 2 (8-digit PIN with eye toggle) -> Step 3 (6-digit OTP).
 * 4. Strictly ZERO inline error banners: All validations, errors, and progress states slide up in BottomDialogModal.
 */
@Composable
fun LoginScreen(
    onBackClick: () -> Unit,
    onNavigateToRegister: () -> Unit,
    onLoginSuccess: () -> Unit,
    onNavigateToRestore: () -> Unit = {},
    initialMagicLoginToken: String? = null,
    viewModel: LoginViewModel = viewModel()
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val uiState by viewModel.uiState.collectAsState()

    LaunchedEffect(initialMagicLoginToken) {
        if (!initialMagicLoginToken.isNullOrBlank()) {
            viewModel.verifyMagicLoginLink(context, initialMagicLoginToken)
        }
    }

    val primaryTeal = Color(0xFF1E758C)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val borderLight = Color(0xFFE2E8F0)
    val bgScreen = Color(0xFFF8FAFC)
    val metrics = LithoqMetrics

    // Trigger success callback when authentication completes
    LaunchedEffect(uiState.currentStep) {
        if (uiState.currentStep == LoginStep.SUCCESS) {
            onLoginSuccess()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgScreen)
    ) {
        Column(
            modifier = Modifier.fillMaxSize()
        ) {
            // ── 1. Edge-to-Edge Sticky Top Strip (Zero border radius) ──
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .shadow(elevation = 2.dp, shape = RectangleShape),
                shape = RectangleShape,
                color = Color.White
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            if (!viewModel.navigateBack()) {
                                onBackClick()
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = textPrimary
                        )
                    }

                    Spacer(modifier = Modifier.width(4.dp))

                    Text(
                        text = "LITHOQ",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Black,
                        color = primaryTeal,
                        letterSpacing = 2.sp
                    )
                }
            }

            // ── 2. Scrollable Body Content (Scrolls underneath top strip) ──
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = metrics.formPaddingH, vertical = metrics.verticalSpacerLg),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Column(
                    modifier = Modifier.responsiveMaxWidth(metrics.maxFormWidth),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                // Header (Centered)
                Text(
                    text = "Welcome Back",
                    fontSize = metrics.displaySp(26f),
                    fontWeight = FontWeight.ExtraBold,
                    color = textPrimary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = "Sign in to access your sovereign encrypted identity",
                    fontSize = 14.sp,
                    color = textSecondary,
                    textAlign = TextAlign.Center,
                    lineHeight = 20.sp
                )

                Spacer(modifier = Modifier.height(metrics.verticalSpacerLg))

                // Progressive Card Container
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    elevation = CardDefaults.cardElevation(defaultElevation = 3.dp),
                    border = BorderStroke(1.dp, borderLight)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(metrics.cardPadding)
                    ) {
                        AnimatedContent(
                            targetState = uiState.currentStep,
                            transitionSpec = {
                                LithoqMotion.sharedAxisX(
                                    isForward = targetState.ordinal >= initialState.ordinal
                                )
                            },
                            label = "loginSteps"
                        ) { step ->
                            when (step) {
                                LoginStep.IDENTIFIER_INPUT -> {
                                    // ── Step 1: Identifier Input ──
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Text(
                                            text = "ACCOUNT ID, MOBILE OR EMAIL",
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = textSecondary,
                                            letterSpacing = 0.8.sp
                                        )

                                        Spacer(modifier = Modifier.height(8.dp))

                                        OutlinedTextField(
                                            value = uiState.identifier,
                                            onValueChange = { viewModel.onIdentifierChanged(it) },
                                            modifier = Modifier.fillMaxWidth(),
                                            placeholder = {
                                                Text(
                                                    text = "Mobile, email or Account ID",
                                                    color = Color(0xFF94A3B8),
                                                    fontSize = 13.5.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            },
                                            leadingIcon = {
                                                Crossfade(
                                                    targetState = uiState.detectedType,
                                                    label = "identifierIcon"
                                                ) { detected ->
                                                    val icon = when (detected) {
                                                        IdentifierType.INDIAN_MOBILE,
                                                        IdentifierType.INTERNATIONAL_MOBILE -> Icons.Default.Phone
                                                        IdentifierType.EMAIL -> Icons.Default.Email
                                                        IdentifierType.ACCOUNT_ID -> Icons.Default.Key
                                                        IdentifierType.UNKNOWN -> Icons.Default.Person
                                                    }
                                                    Icon(
                                                        imageVector = icon,
                                                        contentDescription = null,
                                                        tint = if (detected != IdentifierType.UNKNOWN) primaryTeal else Color(0xFF94A3B8),
                                                        modifier = Modifier.size(19.dp)
                                                    )
                                                }
                                            },
                                            trailingIcon = if (uiState.identifier.isNotEmpty()) {
                                                {
                                                    IconButton(onClick = { viewModel.onIdentifierChanged("") }) {
                                                        Icon(
                                                            imageVector = Icons.Default.Close,
                                                            contentDescription = "Clear",
                                                            tint = Color(0xFF94A3B8),
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    }
                                                }
                                            } else null,
                                            textStyle = LocalTextStyle.current.copy(
                                                fontSize = 14.5.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = textPrimary
                                            ),
                                            shape = RoundedCornerShape(14.dp),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedBorderColor = primaryTeal,
                                                unfocusedBorderColor = borderLight,
                                                focusedContainerColor = Color(0xFFFAFAFA),
                                                unfocusedContainerColor = Color(0xFFFAFAFA),
                                                focusedTextColor = textPrimary,
                                                unfocusedTextColor = textPrimary,
                                                cursorColor = primaryTeal
                                            ),
                                            singleLine = true,
                                            maxLines = 1,
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.Email,
                                                imeAction = ImeAction.Done
                                            ),
                                            keyboardActions = KeyboardActions(
                                                onDone = {
                                                    focusManager.clearFocus()
                                                    viewModel.submitIdentifier(context)
                                                }
                                            )
                                        )

                                        Spacer(modifier = Modifier.height(12.dp))

                                        // Dynamic format guidance / detection line
                                        val isDetected = uiState.detectedType != IdentifierType.UNKNOWN
                                        val helperText = when (uiState.detectedType) {
                                            IdentifierType.INDIAN_MOBILE -> "Detected: 10-digit Indian mobile number"
                                            IdentifierType.INTERNATIONAL_MOBILE -> "Detected: International mobile number"
                                            IdentifierType.EMAIL -> "Detected: Email address"
                                            IdentifierType.ACCOUNT_ID -> "Detected: 14-char Sovereign Account ID"
                                            IdentifierType.UNKNOWN -> "Supports mobile, email, or B7KQ-9XP2-M84D"
                                        }
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                imageVector = if (isDetected) Icons.Default.CheckCircle else Icons.Default.Shield,
                                                contentDescription = null,
                                                tint = if (isDetected) Color(0xFF10B981) else primaryTeal,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Text(
                                                text = helperText,
                                                fontSize = 12.sp,
                                                color = if (isDetected) Color(0xFF047857) else textSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }

                                        Spacer(modifier = Modifier.height(22.dp))

                                        Button(
                                            onClick = {
                                                focusManager.clearFocus()
                                                viewModel.submitIdentifier(context)
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = metrics.buttonMinHeight),
                                            shape = RoundedCornerShape(14.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                                        ) {
                                            Text(
                                                text = "Continue",
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White
                                            )
                                        }

                                        Spacer(modifier = Modifier.height(14.dp))
                                        HorizontalDivider(color = borderLight)
                                        Spacer(modifier = Modifier.height(12.dp))

                                        Text(
                                            text = "OR MAGIC LOGIN LINK / TOKEN",
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = textSecondary,
                                            letterSpacing = 0.7.sp
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                        OutlinedTextField(
                                            value = uiState.magicLinkInput,
                                            onValueChange = { viewModel.onMagicLinkChanged(it) },
                                            modifier = Modifier.fillMaxWidth(),
                                            placeholder = {
                                                Text(
                                                    text = "Paste /magic-login?token=... or token",
                                                    color = Color(0xFF94A3B8),
                                                    fontSize = 12.5.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            },
                                            singleLine = true,
                                            shape = RoundedCornerShape(12.dp),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedBorderColor = primaryTeal,
                                                unfocusedBorderColor = borderLight,
                                                focusedContainerColor = Color(0xFFFAFAFA),
                                                unfocusedContainerColor = Color(0xFFFAFAFA)
                                            )
                                        )
                                        Spacer(modifier = Modifier.height(8.dp))
                                        OutlinedButton(
                                            onClick = {
                                                focusManager.clearFocus()
                                                viewModel.verifyMagicLoginLink(context)
                                            },
                                            enabled = uiState.magicLinkInput.isNotBlank(),
                                            modifier = Modifier.fillMaxWidth(),
                                            shape = RoundedCornerShape(12.dp)
                                        ) {
                                            Text(
                                                text = "Sign In with Magic Link",
                                                color = primaryTeal,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 13.5.sp
                                            )
                                        }
                                    }
                                }

                                LoginStep.PIN_INPUT -> {
                                    // ── Step 2: Sovereign PIN (8 digits) / Duress PIN (6-8 digits) Input ──
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "SOVEREIGN PIN (6–8 DIGITS)",
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = textSecondary,
                                                letterSpacing = 0.8.sp
                                            )
                                            Text(
                                                text = "${uiState.pin.length}/8",
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                fontFamily = FontFamily.Monospace,
                                                color = if (uiState.pin.length >= 6) Color(0xFF10B981) else Color(0xFF94A3B8)
                                            )
                                        }

                                        Spacer(modifier = Modifier.height(8.dp))

                                        OutlinedTextField(
                                            value = uiState.pin,
                                            onValueChange = { viewModel.onPinChanged(it) },
                                            modifier = Modifier.fillMaxWidth(),
                                            placeholder = {
                                                Text(
                                                    text = "Enter 6–8 digit PIN",
                                                    color = Color(0xFF94A3B8),
                                                    fontSize = 13.5.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Default.Lock,
                                                    contentDescription = null,
                                                    tint = primaryTeal,
                                                    modifier = Modifier.size(19.dp)
                                                )
                                            },
                                            trailingIcon = {
                                                IconButton(onClick = { viewModel.togglePinVisibility() }) {
                                                    Icon(
                                                        imageVector = if (uiState.isPinVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                                        contentDescription = if (uiState.isPinVisible) "Hide PIN" else "Show PIN",
                                                        tint = textSecondary
                                                    )
                                                }
                                            },
                                            textStyle = LocalTextStyle.current.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 15.5.sp,
                                                letterSpacing = if (uiState.pin.isNotEmpty() && !uiState.isPinVisible) 4.sp else 0.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = textPrimary
                                            ),
                                            visualTransformation = if (uiState.isPinVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                            shape = RoundedCornerShape(14.dp),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedBorderColor = primaryTeal,
                                                unfocusedBorderColor = borderLight,
                                                focusedContainerColor = Color(0xFFFAFAFA),
                                                unfocusedContainerColor = Color(0xFFFAFAFA),
                                                focusedTextColor = textPrimary,
                                                unfocusedTextColor = textPrimary,
                                                cursorColor = primaryTeal
                                            ),
                                            singleLine = true,
                                            maxLines = 1,
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.NumberPassword,
                                                imeAction = ImeAction.Done
                                            ),
                                            keyboardActions = KeyboardActions(
                                                onDone = {
                                                    focusManager.clearFocus()
                                                    viewModel.submitPin(context)
                                                }
                                            )
                                        )

                                        Spacer(modifier = Modifier.height(14.dp))

                                        // Simple clean line
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Lock,
                                                contentDescription = null,
                                                tint = primaryTeal,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Text(
                                                text = "8-digit Sovereign PIN or 6–8 digit Duress PIN",
                                                fontSize = 12.sp,
                                                color = textSecondary
                                            )
                                        }

                                        Spacer(modifier = Modifier.height(22.dp))

                                        Button(
                                            onClick = {
                                                focusManager.clearFocus()
                                                viewModel.submitPin(context)
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = metrics.buttonMinHeight),
                                            shape = RoundedCornerShape(14.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                                        ) {
                                            Text(
                                                text = if (uiState.loginToken.isNotBlank()) "Verify PIN & Log In" else "Verify PIN",
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White
                                            )
                                        }
                                    }
                                }

                                LoginStep.OTP_INPUT, LoginStep.SUCCESS -> {
                                    // ── Step 3: 6-digit OTP Verification ──
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "VERIFICATION CODE (OTP)",
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = textSecondary,
                                                letterSpacing = 0.8.sp
                                            )
                                            Text(
                                                text = "${uiState.otpCode.length}/6",
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                fontFamily = FontFamily.Monospace,
                                                color = if (uiState.otpCode.length == 6) Color(0xFF10B981) else Color(0xFF94A3B8)
                                            )
                                        }

                                        if (uiState.maskedContact.isNotBlank()) {
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Text(
                                                text = "Sent to ${uiState.maskedContact}",
                                                fontSize = 12.5.sp,
                                                color = primaryTeal,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }

                                        Spacer(modifier = Modifier.height(10.dp))

                                        OutlinedTextField(
                                            value = uiState.otpCode,
                                            onValueChange = { viewModel.onOtpChanged(it) },
                                            modifier = Modifier.fillMaxWidth(),
                                            placeholder = {
                                                Text(
                                                    text = "Enter 6-digit code",
                                                    color = Color(0xFF94A3B8),
                                                    fontSize = 13.5.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Default.Shield,
                                                    contentDescription = null,
                                                    tint = primaryTeal,
                                                    modifier = Modifier.size(19.dp)
                                                )
                                            },
                                            textStyle = LocalTextStyle.current.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 15.5.sp,
                                                letterSpacing = if (uiState.otpCode.isNotEmpty()) 4.sp else 0.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = textPrimary
                                            ),
                                            shape = RoundedCornerShape(14.dp),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedBorderColor = primaryTeal,
                                                unfocusedBorderColor = borderLight,
                                                focusedContainerColor = Color(0xFFFAFAFA),
                                                unfocusedContainerColor = Color(0xFFFAFAFA),
                                                focusedTextColor = textPrimary,
                                                unfocusedTextColor = textPrimary,
                                                cursorColor = primaryTeal
                                            ),
                                            singleLine = true,
                                            maxLines = 1,
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.Number,
                                                imeAction = ImeAction.Done
                                            ),
                                            keyboardActions = KeyboardActions(
                                                onDone = {
                                                    focusManager.clearFocus()
                                                    viewModel.submitOtp(context)
                                                }
                                            )
                                        )

                                        Spacer(modifier = Modifier.height(14.dp))

                                        // Countdown Timer & Resend
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            val minutes = uiState.otpCountdownSeconds / 60
                                            val seconds = uiState.otpCountdownSeconds % 60
                                            val formattedTime = String.format("%02d:%02d", minutes, seconds)

                                            Text(
                                                text = if (uiState.isResendEnabled) "Code expired" else "Resend in $formattedTime",
                                                fontSize = 12.sp,
                                                color = textSecondary
                                            )

                                            Text(
                                                text = "Resend Code",
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (uiState.isResendEnabled) primaryTeal else Color(0xFFCBD5E1),
                                                modifier = Modifier.clickable(enabled = uiState.isResendEnabled) {
                                                    viewModel.resendOtp(context)
                                                }
                                            )
                                        }

                                        Spacer(modifier = Modifier.height(24.dp))

                                        Button(
                                            onClick = {
                                                focusManager.clearFocus()
                                                viewModel.submitOtp(context)
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = metrics.buttonMinHeight),
                                            shape = RoundedCornerShape(14.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                                        ) {
                                            Text(
                                                text = "Verify & Log In",
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White
                                            )
                                        }
                                    }
                                }

                                LoginStep.CHAT_BACKUP_DECRYPT -> {
                                    // ── Step 4: New-Phone 6-Digit Encrypted Chat Backup Decryption ──
                                    val backupStatus = uiState.pendingChatBackupStatus
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "ENCRYPTED CHAT BACKUP PIN",
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = textSecondary,
                                                letterSpacing = 0.8.sp
                                            )
                                            Text(
                                                text = "${uiState.chatBackupPin.length}/6",
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                fontFamily = FontFamily.Monospace,
                                                color = if (uiState.chatBackupPin.length == 6) Color(0xFF10B981) else Color(0xFF94A3B8)
                                            )
                                        }

                                        Spacer(modifier = Modifier.height(8.dp))

                                        Surface(
                                            modifier = Modifier.fillMaxWidth(),
                                            shape = RoundedCornerShape(12.dp),
                                            color = Color(0xFFEFF6FF),
                                            border = BorderStroke(1.dp, Color(0xFF93C5FD))
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(12.dp),
                                                verticalArrangement = Arrangement.spacedBy(3.dp)
                                            ) {
                                                Text(
                                                    text = if (backupStatus != null)
                                                        "Archive v${backupStatus.backupVersion} • ${backupStatus.conversationCount} chats, ${backupStatus.messageCount} msgs"
                                                    else
                                                        "Cloud Encrypted Chat Archive Detected",
                                                    fontSize = 12.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = textPrimary
                                                )
                                                Text(
                                                    text = "Enter your 6-digit Chat Backup PIN to download and decrypt your conversations onto this phone (${backupStatus?.remainingAttempts ?: 10}/${backupStatus?.maxAttempts ?: 10} attempts left).",
                                                    fontSize = 11.5.sp,
                                                    color = Color(0xFF475569),
                                                    lineHeight = 16.sp
                                                )
                                            }
                                        }

                                        Spacer(modifier = Modifier.height(12.dp))

                                        OutlinedTextField(
                                            value = uiState.chatBackupPin,
                                            onValueChange = { viewModel.onChatBackupPinChanged(it) },
                                            modifier = Modifier.fillMaxWidth(),
                                            placeholder = {
                                                Text(
                                                    text = "Enter 6-digit Backup PIN",
                                                    color = Color(0xFF94A3B8),
                                                    fontSize = 13.5.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Default.Lock,
                                                    contentDescription = null,
                                                    tint = primaryTeal,
                                                    modifier = Modifier.size(19.dp)
                                                )
                                            },
                                            trailingIcon = {
                                                IconButton(onClick = { viewModel.toggleChatBackupPinVisibility() }) {
                                                    Icon(
                                                        imageVector = if (uiState.isChatBackupPinVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                                        contentDescription = if (uiState.isChatBackupPinVisible) "Hide Backup PIN" else "Show Backup PIN",
                                                        tint = textSecondary
                                                    )
                                                }
                                            },
                                            textStyle = LocalTextStyle.current.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 16.sp,
                                                letterSpacing = if (uiState.chatBackupPin.isNotEmpty() && !uiState.isChatBackupPinVisible) 4.sp else 1.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = textPrimary
                                            ),
                                            visualTransformation = if (uiState.isChatBackupPinVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                            shape = RoundedCornerShape(14.dp),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedBorderColor = primaryTeal,
                                                unfocusedBorderColor = borderLight,
                                                focusedContainerColor = Color(0xFFFAFAFA),
                                                unfocusedContainerColor = Color(0xFFFAFAFA),
                                                focusedTextColor = textPrimary,
                                                unfocusedTextColor = textPrimary,
                                                cursorColor = primaryTeal
                                            ),
                                            singleLine = true,
                                            maxLines = 1,
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.NumberPassword,
                                                imeAction = ImeAction.Done
                                            ),
                                            keyboardActions = KeyboardActions(
                                                onDone = {
                                                    focusManager.clearFocus()
                                                    viewModel.submitChatBackupPin(context)
                                                }
                                            )
                                        )

                                        Spacer(modifier = Modifier.height(18.dp))

                                        Button(
                                            onClick = {
                                                focusManager.clearFocus()
                                                viewModel.submitChatBackupPin(context)
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = metrics.buttonMinHeight),
                                            shape = RoundedCornerShape(14.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                                        ) {
                                            Text(
                                                text = "Download & Decrypt Chats",
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White
                                            )
                                        }

                                        Spacer(modifier = Modifier.height(8.dp))

                                        TextButton(
                                            onClick = { viewModel.skipChatBackupDecrypt() },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(
                                                text = "Skip for Now",
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = textSecondary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                // UI Testing Credentials Quick Access Chip (strictly Debug-only; disabled in Fail-Closed Release builds)
                if (NetworkEnvironmentConfig.isDebugBuild) {
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .clickable { viewModel.showTestCredentialsDialog() },
                        shape = RoundedCornerShape(20.dp),
                        color = Color(0xFFF1F5F9),
                        border = BorderStroke(1.dp, Color(0xFFCBD5E1))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .background(Color(0xFF10B981), CircleShape)
                            )
                            Text(
                                text = "UI Testing Credentials Available",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF334155)
                            )
                            Icon(
                                imageVector = Icons.Default.Info,
                                contentDescription = "Test Info",
                                tint = primaryTeal,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(18.dp))
                }

                // Footer Prompt to Register
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Don't have an account?",
                        fontSize = 13.5.sp,
                        color = textSecondary
                    )
                    Text(
                        text = "Create Account",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = primaryTeal,
                        modifier = Modifier.clickable { onNavigateToRegister() }
                    )
                }
                }
            }
        }

        // ── 3. Universal BottomDialogModal (Replaces all inline error banners) ──
        when (uiState.activeBottomSheet) {
            LoginBottomSheetType.REQUIRED_FIELD_EMPTY -> {
                BottomDialogModal(
                    isOpen = true,
                    onDismiss = { viewModel.dismissBottomSheet() },
                    title = uiState.bottomSheetTitle,
                    description = uiState.bottomSheetDescription,
                    icon = Icons.Default.WarningAmber,
                    iconColor = Color(0xFFF59E0B),
                    iconBgColor = Color(0xFFFEF3C7),
                    primaryButtonText = "Understood",
                    onPrimaryClick = { viewModel.dismissBottomSheet() }
                )
            }

            LoginBottomSheetType.INVALID_FORMAT -> {
                BottomDialogModal(
                    isOpen = true,
                    onDismiss = { viewModel.dismissBottomSheet() },
                    title = uiState.bottomSheetTitle,
                    description = uiState.bottomSheetDescription,
                    icon = Icons.Default.ErrorOutline,
                    iconColor = Color(0xFFEF4444),
                    iconBgColor = Color(0xFFFEF2F2),
                    primaryButtonText = "Check Guidelines",
                    onPrimaryClick = { viewModel.dismissBottomSheet() },
                    content = {
                        IdentifierFormatGuideContent()
                    }
                )
            }

            LoginBottomSheetType.ACCOUNT_NOT_FOUND -> {
                BottomDialogModal(
                    isOpen = true,
                    onDismiss = { viewModel.dismissBottomSheet() },
                    title = uiState.bottomSheetTitle,
                    description = uiState.bottomSheetDescription,
                    icon = Icons.Default.ErrorOutline,
                    iconColor = Color(0xFFEF4444),
                    iconBgColor = Color(0xFFFEF2F2),
                    primaryButtonText = "Create New Account",
                    onPrimaryClick = {
                        viewModel.dismissBottomSheet()
                        onNavigateToRegister()
                    },
                    secondaryButtonText = "Try Another Identifier",
                    onSecondaryClick = { viewModel.dismissBottomSheet() }
                )
            }

            LoginBottomSheetType.WRONG_PIN -> {
                BottomDialogModal(
                    isOpen = true,
                    onDismiss = { viewModel.dismissBottomSheet() },
                    title = uiState.bottomSheetTitle,
                    description = uiState.bottomSheetDescription,
                    icon = Icons.Default.Lock,
                    iconColor = Color(0xFFEF4444),
                    iconBgColor = Color(0xFFFEF2F2),
                    primaryButtonText = "Try Again",
                    onPrimaryClick = { viewModel.dismissBottomSheet() }
                )
            }

            LoginBottomSheetType.PIN_LOCKOUT -> {
                BottomDialogModal(
                    isOpen = true,
                    onDismiss = { viewModel.dismissBottomSheet() },
                    title = uiState.bottomSheetTitle,
                    description = uiState.bottomSheetDescription,
                    icon = Icons.Default.Lock,
                    iconColor = Color(0xFFDC2626),
                    iconBgColor = Color(0xFFFEE2E2),
                    primaryButtonText = if (uiState.currentStep == LoginStep.CHAT_BACKUP_DECRYPT) "Continue to Chats" else "Unlock via Sovereign Recovery",
                    onPrimaryClick = {
                        viewModel.dismissBottomSheet()
                        if (uiState.currentStep == LoginStep.CHAT_BACKUP_DECRYPT) {
                            viewModel.skipChatBackupDecrypt()
                        } else {
                            onNavigateToRestore()
                        }
                    }
                )
            }

            LoginBottomSheetType.WRONG_OTP -> {
                BottomDialogModal(
                    isOpen = true,
                    onDismiss = { viewModel.dismissBottomSheet() },
                    title = uiState.bottomSheetTitle,
                    description = uiState.bottomSheetDescription,
                    icon = Icons.Default.ErrorOutline,
                    iconColor = Color(0xFFEF4444),
                    iconBgColor = Color(0xFFFEF2F2),
                    primaryButtonText = "Try Again",
                    onPrimaryClick = { viewModel.dismissBottomSheet() }
                )
            }

            LoginBottomSheetType.EXPIRED_OTP -> {
                BottomDialogModal(
                    isOpen = true,
                    onDismiss = { viewModel.dismissBottomSheet() },
                    title = uiState.bottomSheetTitle,
                    description = uiState.bottomSheetDescription,
                    icon = Icons.Default.Refresh,
                    iconColor = Color(0xFFF59E0B),
                    iconBgColor = Color(0xFFFEF3C7),
                    primaryButtonText = "Resend Code",
                    onPrimaryClick = {
                        viewModel.dismissBottomSheet()
                        viewModel.resendOtp(context)
                    }
                )
            }

            LoginBottomSheetType.PROCESSING -> {
                BottomDialogModal(
                    isOpen = true,
                    onDismiss = {},
                    title = uiState.bottomSheetTitle,
                    description = uiState.bottomSheetDescription,
                    isProcessing = true,
                    processingStep = uiState.processingStep,
                    showOutsideCloseButton = false
                )
            }

            LoginBottomSheetType.UI_TEST_CREDENTIALS -> {
                if (NetworkEnvironmentConfig.isDebugBuild) {
                    BottomDialogModal(
                        isOpen = true,
                        onDismiss = { viewModel.dismissBottomSheet() },
                        title = "UI Testing Credentials",
                        description = "Test the app without registering or backend database setup. You can type these manually into the fields or use 1-Tap Sign In.",
                        icon = Icons.Default.Key,
                        iconColor = primaryTeal,
                        iconBgColor = Color(0xFFE6F4F8),
                        primaryButtonText = "1-Tap Instant Sign In",
                        onPrimaryClick = {
                            viewModel.applyTestCredentials(context, instantLogin = true)
                        },
                        secondaryButtonText = "Fill Current Step",
                        onSecondaryClick = {
                            viewModel.applyTestCredentials(context, instantLogin = false)
                        },
                        content = {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TestCredentialRow("Mobile", "+91 99999 99999", "Or 9999999999")
                                TestCredentialRow("Account ID", "TEST-8842-DEM9", "14-char Crockford")
                                TestCredentialRow("PIN", "88219034", "8-digit Sovereign PIN")
                                TestCredentialRow("OTP", "123456", "6-digit Verification Code")
                            }
                        }
                    )
                }
            }

            LoginBottomSheetType.NONE -> {
                // No dialog open
            }
        }
    }
}

@Composable
private fun TestCredentialRow(label: String, value: String, note: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFFF8FAFC),
        border = BorderStroke(1.dp, Color(0xFFE2E8F0))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = label.uppercase(),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF64748B)
                )
                Text(
                    text = value,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF0F172A),
                    fontFamily = FontFamily.Monospace
                )
            }
            Text(
                text = note,
                fontSize = 11.sp,
                color = Color(0xFF94A3B8)
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
fun LoginScreenPreview() {
    LoginScreen(
        onBackClick = {},
        onNavigateToRegister = {},
        onLoginSuccess = {}
    )
}
