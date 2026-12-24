package app.platform.client.ui.screens.login

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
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
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.platform.client.core.crypto.vault.BackupStorageTarget
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth

/**
 * Clean cardless progressive Login flow (Phone/Account ID -> PIN -> Carrier SNA or OTP -> Backup).
 * Deep-link magic tokens remain handled silently when opened by the OS without a manual paste box.
 */
@Composable
fun LoginScreen(
    onBackClick: () -> Unit,
    onNavigateToRegister: () -> Unit,
    onLoginSuccess: () -> Unit,
    onNavigateToRestore: () -> Unit = {},
    initialMagicLoginToken: String? = null,
    initialIdentifier: String? = null,
    viewModel: LoginViewModel = viewModel()
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val uiState by viewModel.uiState.collectAsState()
    var useAccountIdMode by rememberSaveable { mutableStateOf(false) }
    var pendingPermissionAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    val simPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        SimBindingManager.invalidateCache()
        val pending = pendingPermissionAction
        pendingPermissionAction = null
        if (SimBindingManager.hasAllRequiredSimPermissions(context)) {
            pending?.invoke()
        } else {
            viewModel.showSimPermissionRequiredModal()
        }
    }

    val driveConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onGoogleDriveConsentResult(context, result.resultCode, result.data)
    }

    val localRestoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        viewModel.onLocalRestoreUriSelected(context, uri)
    }

    LaunchedEffect(uiState.pendingDriveConsentIntent) {
        val pending = uiState.pendingDriveConsentIntent ?: return@LaunchedEffect
        viewModel.consumePendingDriveConsent()
        driveConsentLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
    }

    LaunchedEffect(uiState.pendingLocalRestorePicker) {
        if (!uiState.pendingLocalRestorePicker) return@LaunchedEffect
        viewModel.consumePendingLocalRestorePicker()
        localRestoreLauncher.launch(arrayOf("*/*"))
    }

    val runWithSimPermission: (() -> Unit) -> Unit = { action ->
        if (!viewModel.isTestIdentifier(uiState.identifier) &&
            !SimBindingManager.hasAllRequiredSimPermissions(context)
        ) {
            pendingPermissionAction = action
            simPermissionLauncher.launch(SimBindingManager.getRequiredRuntimePermissions())
        } else {
            action()
        }
    }

    var initializedFlow by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!initializedFlow || viewModel.uiState.value.currentStep == LoginStep.SUCCESS) {
            val prefill = initialIdentifier?.trim()?.takeIf { it.isNotBlank() }
            viewModel.resetForNewFlow(prefill)
            useAccountIdMode = prefill?.matches(Regex("^[A-Za-z0-9]{4}-[A-Za-z0-9]{4}-[A-Za-z0-9]{4}$")) == true
            initializedFlow = true
        }
    }

    LaunchedEffect(initialMagicLoginToken) {
        if (!initialMagicLoginToken.isNullOrBlank()) {
            viewModel.verifyMagicLoginLink(context, initialMagicLoginToken)
        }
    }

    LaunchedEffect(initialIdentifier) {
        val prefill = initialIdentifier?.trim()?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (prefill.matches(Regex("^[A-Za-z0-9]{4}-[A-Za-z0-9]{4}-[A-Za-z0-9]{4}$"))) {
            useAccountIdMode = true
        }
        val state = viewModel.uiState.value
        if (state.currentStep == LoginStep.IDENTIFIER_INPUT &&
            (state.identifier.isBlank() || !state.identifier.equals(prefill, ignoreCase = true))
        ) {
            viewModel.onIdentifierChanged(prefill)
        }
    }

    LaunchedEffect(uiState.currentStep) {
        if (uiState.currentStep == LoginStep.SUCCESS) {
            viewModel.resetForNewFlow()
            onLoginSuccess()
        }
    }

    val primaryTeal = Color(0xFF1E758C)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val textMuted = Color(0xFF94A3B8)
    val surfaceMuted = Color(0xFFF4F6F8)
    val borderLight = Color(0xFFE2E8F0)
    val bgScreen = Color.White
    val metrics = LithoqMetrics

    val stepLabel = when (uiState.currentStep) {
        LoginStep.IDENTIFIER_INPUT -> "Step 1 of 3"
        LoginStep.PIN_INPUT -> "Step 2 of 3"
        LoginStep.OTP_INPUT -> "Step 3 of 3"
        LoginStep.CHAT_BACKUP_DECRYPT -> "Backup restore"
        LoginStep.SUCCESS -> ""
    }

    val headerTitle = when (uiState.currentStep) {
        LoginStep.IDENTIFIER_INPUT -> if (useAccountIdMode) "Enter your Account ID" else "Enter your phone number"
        LoginStep.PIN_INPUT -> "Enter your PIN"
        LoginStep.OTP_INPUT -> "Verify your number"
        LoginStep.CHAT_BACKUP_DECRYPT -> "Restore chat backup"
        LoginStep.SUCCESS -> "Signing in"
    }

    val headerSubtitle = when (uiState.currentStep) {
        LoginStep.IDENTIFIER_INPUT -> if (useAccountIdMode) {
            "Enter your 14-character Account ID with your registered SIM inserted."
        } else {
            "Lithoq checks the SIM card in this phone before signing in."
        }
        LoginStep.PIN_INPUT -> if (uiState.maskedContact.isNotBlank()) {
            "Confirming access for ${uiState.maskedContact}"
        } else {
            "Enter your account PIN to continue"
        }
        LoginStep.OTP_INPUT -> if (uiState.maskedContact.isNotBlank()) {
            "Enter the 6-digit code sent to ${uiState.maskedContact}"
        } else {
            "Enter the 6-digit verification code"
        }
        LoginStep.CHAT_BACKUP_DECRYPT -> "Enter your 6-digit backup PIN to restore conversations onto this phone."
        LoginStep.SUCCESS -> "Opening your encrypted chats..."
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgScreen)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Minimal flat top navigation bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .heightIn(min = 54.dp)
                    .padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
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

                if (stepLabel.isNotEmpty()) {
                    Text(
                        text = stepLabel,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = textSecondary,
                        modifier = Modifier.padding(end = 10.dp)
                    )
                }
            }

            // Cardless clean scroll body
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = metrics.formPaddingH, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Column(
                    modifier = Modifier.responsiveMaxWidth(metrics.maxFormWidth)
                ) {
                    Text(
                        text = headerTitle,
                        fontSize = metrics.displaySp(25f),
                        fontWeight = FontWeight.Bold,
                        color = textPrimary
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = headerSubtitle,
                        fontSize = 14.sp,
                        color = textSecondary,
                        lineHeight = 20.sp
                    )

                    Spacer(modifier = Modifier.height(28.dp))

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
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = if (useAccountIdMode) "Account ID" else "Phone number",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = textPrimary
                                        )
                                        Text(
                                            text = if (useAccountIdMode) "Use phone number" else "Use Account ID",
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = primaryTeal,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable {
                                                    useAccountIdMode = !useAccountIdMode
                                                    viewModel.onIdentifierChanged("")
                                                }
                                                .padding(horizontal = 4.dp, vertical = 2.dp)
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(8.dp))

                                    OutlinedTextField(
                                        value = uiState.identifier,
                                        onValueChange = { viewModel.onIdentifierChanged(it) },
                                        modifier = Modifier.fillMaxWidth(),
                                        placeholder = {
                                            Text(
                                                text = if (useAccountIdMode) "B7KQ-9XP2-M84D" else "+91 98765 43210",
                                                color = textMuted,
                                                fontSize = 14.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = if (useAccountIdMode) Icons.Default.Key else Icons.Default.Phone,
                                                contentDescription = null,
                                                tint = if (uiState.identifier.isNotBlank()) primaryTeal else textMuted,
                                                modifier = Modifier.size(19.dp)
                                            )
                                        },
                                        trailingIcon = if (uiState.identifier.isNotEmpty()) {
                                            {
                                                IconButton(onClick = { viewModel.onIdentifierChanged("") }) {
                                                    Icon(
                                                        imageVector = Icons.Default.Close,
                                                        contentDescription = "Clear",
                                                        tint = textMuted,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            }
                                        } else null,
                                        textStyle = LocalTextStyle.current.copy(
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Medium,
                                            fontFamily = if (useAccountIdMode) FontFamily.Monospace else FontFamily.Default,
                                            color = textPrimary
                                        ),
                                        shape = RoundedCornerShape(14.dp),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = primaryTeal,
                                            unfocusedBorderColor = borderLight,
                                            focusedContainerColor = surfaceMuted,
                                            unfocusedContainerColor = surfaceMuted,
                                            focusedTextColor = textPrimary,
                                            unfocusedTextColor = textPrimary,
                                            cursorColor = primaryTeal
                                        ),
                                        singleLine = true,
                                        maxLines = 1,
                                        keyboardOptions = KeyboardOptions(
                                            autoCorrectEnabled = !useAccountIdMode,
                                            keyboardType = if (useAccountIdMode) KeyboardType.Ascii else KeyboardType.Phone,
                                            imeAction = ImeAction.Done
                                        ),
                                        keyboardActions = KeyboardActions(
                                            onDone = {
                                                focusManager.clearFocus()
                                                runWithSimPermission { viewModel.submitIdentifier(context) }
                                            }
                                        )
                                    )

                                    Spacer(modifier = Modifier.height(24.dp))

                                    Button(
                                        onClick = {
                                            focusManager.clearFocus()
                                            runWithSimPermission { viewModel.submitIdentifier(context) }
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
                                }
                            }

                            LoginStep.PIN_INPUT -> {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Account PIN",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = textPrimary
                                        )
                                        Text(
                                            text = "${uiState.pin.length}/8",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            fontFamily = FontFamily.Monospace,
                                            color = if (uiState.pin.length >= 6) Color(0xFF059669) else textMuted
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(8.dp))

                                    OutlinedTextField(
                                        value = uiState.pin,
                                        onValueChange = { viewModel.onPinChanged(it) },
                                        modifier = Modifier.fillMaxWidth(),
                                        placeholder = {
                                            Text(
                                                text = "Enter PIN",
                                                color = textMuted,
                                                fontSize = 14.sp,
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
                                            fontSize = 16.sp,
                                            letterSpacing = if (uiState.pin.isNotEmpty() && !uiState.isPinVisible) 4.sp else 0.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = textPrimary
                                        ),
                                        visualTransformation = if (uiState.isPinVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                        shape = RoundedCornerShape(14.dp),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = primaryTeal,
                                            unfocusedBorderColor = borderLight,
                                            focusedContainerColor = surfaceMuted,
                                            unfocusedContainerColor = surfaceMuted,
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

                                    Spacer(modifier = Modifier.height(24.dp))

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
                                            text = if (uiState.loginToken.isNotBlank()) "Sign In" else "Continue",
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }
                                }
                            }

                            LoginStep.OTP_INPUT, LoginStep.SUCCESS -> {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Verification code",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = textPrimary
                                        )
                                        Text(
                                            text = "${uiState.otpCode.length}/6",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            fontFamily = FontFamily.Monospace,
                                            color = if (uiState.otpCode.length == 6) Color(0xFF059669) else textMuted
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(8.dp))

                                    OutlinedTextField(
                                        value = uiState.otpCode,
                                        onValueChange = { viewModel.onOtpChanged(it) },
                                        modifier = Modifier.fillMaxWidth(),
                                        placeholder = {
                                            Text(
                                                text = "Enter 6-digit code",
                                                color = textMuted,
                                                fontSize = 14.sp,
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
                                            fontSize = 16.sp,
                                            letterSpacing = if (uiState.otpCode.isNotEmpty()) 4.sp else 0.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = textPrimary
                                        ),
                                        shape = RoundedCornerShape(14.dp),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = primaryTeal,
                                            unfocusedBorderColor = borderLight,
                                            focusedContainerColor = surfaceMuted,
                                            unfocusedContainerColor = surfaceMuted,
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
                                            fontSize = 12.5.sp,
                                            color = textSecondary
                                        )

                                        Text(
                                            text = "Resend code",
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (uiState.isResendEnabled) primaryTeal else textMuted,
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
                                            text = "Verify & Sign In",
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }
                                }
                            }

                            LoginStep.CHAT_BACKUP_DECRYPT -> {
                                val backupStatus = uiState.pendingChatBackupStatus
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(surfaceMuted)
                                            .padding(horizontal = 14.dp, vertical = 12.dp)
                                    ) {
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = if (backupStatus != null) {
                                                    val src = BackupStorageTarget.fromWire(backupStatus.storageProvider).displayLabel
                                                    val driveHint = backupStatus.maskedDriveEmail?.trim()?.takeIf { it.isNotEmpty() }
                                                    val srcWithHint = if (driveHint != null) "$src ($driveHint)" else src
                                                    "${backupStatus.conversationCount} chats • ${backupStatus.messageCount} messages • $srcWithHint"
                                                } else {
                                                    "Encrypted chat backup found"
                                                },
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = textPrimary
                                            )
                                            Text(
                                                text = "${backupStatus?.remainingAttempts ?: 10} of ${backupStatus?.maxAttempts ?: 10} attempts remaining",
                                                fontSize = 12.sp,
                                                color = textSecondary
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(16.dp))

                                    if (uiState.showWebDavRestoreInputs ||
                                        BackupStorageTarget.fromWire(backupStatus?.storageProvider) == BackupStorageTarget.BYO_WEBDAV
                                    ) {
                                        OutlinedTextField(
                                            value = uiState.webDavUrlInput,
                                            onValueChange = { viewModel.onWebDavUrlChanged(it) },
                                            modifier = Modifier.fillMaxWidth(),
                                            label = { Text("HTTPS WebDAV / Nextcloud URL") },
                                            singleLine = true,
                                            shape = RoundedCornerShape(12.dp)
                                        )
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            OutlinedTextField(
                                                value = uiState.webDavUsernameInput,
                                                onValueChange = { viewModel.onWebDavUsernameChanged(it) },
                                                modifier = Modifier.weight(1f),
                                                label = { Text("Username") },
                                                singleLine = true,
                                                shape = RoundedCornerShape(12.dp)
                                            )
                                            OutlinedTextField(
                                                value = uiState.webDavPasswordInput,
                                                onValueChange = { viewModel.onWebDavPasswordChanged(it) },
                                                modifier = Modifier.weight(1f),
                                                label = { Text("App Password") },
                                                singleLine = true,
                                                visualTransformation = PasswordVisualTransformation(),
                                                keyboardOptions = KeyboardOptions(
                                                    autoCorrectEnabled = false,
                                                    keyboardType = KeyboardType.Password
                                                ),
                                                shape = RoundedCornerShape(12.dp)
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(14.dp))
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Backup PIN",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = textPrimary
                                        )
                                        Text(
                                            text = "${uiState.chatBackupPin.length}/6",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            fontFamily = FontFamily.Monospace,
                                            color = if (uiState.chatBackupPin.length == 6) Color(0xFF059669) else textMuted
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(8.dp))

                                    OutlinedTextField(
                                        value = uiState.chatBackupPin,
                                        onValueChange = { viewModel.onChatBackupPinChanged(it) },
                                        modifier = Modifier.fillMaxWidth(),
                                        placeholder = {
                                            Text(
                                                text = "Enter 6-digit backup PIN",
                                                color = textMuted,
                                                fontSize = 14.sp,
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
                                            focusedContainerColor = surfaceMuted,
                                            unfocusedContainerColor = surfaceMuted,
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

                                    Spacer(modifier = Modifier.height(22.dp))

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
                                            text = "Restore Chats",
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }
                                    if (uiState.showSwitchDriveAccountButton) {
                                        Spacer(modifier = Modifier.height(10.dp))
                                        OutlinedButton(
                                            onClick = { viewModel.switchGoogleAccountForChatRestore(context) },
                                            modifier = Modifier.fillMaxWidth(),
                                            shape = RoundedCornerShape(14.dp)
                                        ) {
                                            Text(
                                                text = "Switch Google Account",
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = primaryTeal
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(8.dp))

                                    TextButton(
                                        onClick = { viewModel.skipChatBackupDecrypt() },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = "Skip for now",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = textSecondary
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(26.dp))

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Don't have an account?",
                                fontSize = 13.5.sp,
                                color = textSecondary
                            )
                            Text(
                                text = "Create account",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = primaryTeal,
                                modifier = Modifier.clickable { onNavigateToRegister() }
                            )
                        }

                        Text(
                            text = "Lost phone & SIM? Recover with 24 words",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = textSecondary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onNavigateToRestore() }
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )

                        if (NetworkEnvironmentConfig.isDebugBuild) {
                            TextButton(onClick = { viewModel.showTestCredentialsDialog() }) {
                                Text(
                                    text = "Fill demo credentials",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = primaryTeal
                                )
                            }
                        }
                    }
                }
            }
        }

        // Bottom-sheet modals for validation, progress, and errors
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
                    primaryButtonText = "Got it",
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
                    primaryButtonText = "Try again",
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
                    primaryButtonText = "Create account",
                    onPrimaryClick = {
                        viewModel.dismissBottomSheet()
                        onNavigateToRegister()
                    },
                    secondaryButtonText = "Try another number",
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
                    primaryButtonText = "Try again",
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
                    primaryButtonText = if (uiState.currentStep == LoginStep.CHAT_BACKUP_DECRYPT) {
                        "Continue to chats"
                    } else {
                        "Recover with 24 words"
                    },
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
                    primaryButtonText = "Try again",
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
                    primaryButtonText = "Resend code",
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
                        title = "Demo credentials",
                        description = "Use these debug-only credentials to fill fields or sign in immediately.",
                        icon = Icons.Default.Key,
                        iconColor = primaryTeal,
                        iconBgColor = Color(0xFFE6F4F8),
                        primaryButtonText = "Instant sign in",
                        onPrimaryClick = {
                            viewModel.applyTestCredentials(context, instantLogin = true)
                        },
                        secondaryButtonText = "Fill current step",
                        onSecondaryClick = {
                            viewModel.applyTestCredentials(context, instantLogin = false)
                        },
                        content = {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TestCredentialRow("Mobile", "+91 99999 99999", "or 9999999999")
                                TestCredentialRow("Account ID", "TEST-8842-DEM9", "14-char ID")
                                TestCredentialRow("PIN", "88219034", "8 digits")
                                TestCredentialRow("OTP", "123456", "6 digits")
                            }
                        }
                    )
                }
            }

            LoginBottomSheetType.NONE -> {}
        }
    }
}

@Composable
private fun TestCredentialRow(label: String, value: String, note: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFFF4F6F8))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = Color(0xFF64748B)
            )
            Text(
                text = value,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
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

@Preview(showBackground = true)
@Composable
fun LoginScreenPreview() {
    LoginScreen(
        onBackClick = {},
        onNavigateToRegister = {},
        onLoginSuccess = {}
    )
}
