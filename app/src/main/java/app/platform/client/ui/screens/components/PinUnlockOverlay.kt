package app.platform.client.ui.screens.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.database.security.HardwareBiometricUnlocker
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.repository.ChatBackupRepository
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.responsiveMaxWidth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Full-screen pure-white App Lock gate evaluating standard App Lock & silent Duress PIN.
 */
@Composable
fun PinUnlockOverlay(
    onUnlocked: (duressTriggered: Boolean) -> Unit
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var pinInput by remember { mutableStateOf("") }
    var isPinVisible by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var isUnlocking by remember { mutableStateOf(false) }

    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val surfaceMuted = Color(0xFFF4F6F8)
    val borderLight = Color(0xFFE2E8F0)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val textMuted = Color(0xFF94A3B8)
    val dangerRed = Color(0xFFDC2626)

    val metrics = LithoqMetrics
    val canUseDeviceBiometric = remember(context) {
        HardwareBiometricUnlocker.isDeviceAuthAvailable(context) &&
            HardwareBiometricUnlocker.findFragmentActivity(context) != null
    }

    fun triggerBiometricUnlock() {
        if (isUnlocking) return
        focusManager.clearFocus()
        errorText = null
        isUnlocking = true
        HardwareBiometricUnlocker.verifySensitiveAction(
            context = context,
            title = "Unlock Lithoq",
            subtitle = "Confirm your biometric or device screen lock to continue",
            onVerified = {
                isUnlocking = false
                pinInput = ""
                onUnlocked(false)
            },
            onDenied = { reason ->
                isUnlocking = false
                errorText = reason
            }
        )
    }

    fun attemptUnlock() {
        if (pinInput.length < 6) {
            errorText = "Enter at least 6 digits."
            return
        }
        if (isUnlocking) return
        focusManager.clearFocus()
        isUnlocking = true
        val submitted = pinInput
        scope.launch {
            when (DuressSecurityManager.evaluateUnlockPin(context, submitted)) {
                DuressSecurityManager.UnlockOutcome.UNLOCK_REAL -> {
                    isUnlocking = false
                    pinInput = ""
                    onUnlocked(false)
                }
                DuressSecurityManager.UnlockOutcome.UNLOCK_DURESS_DECOY -> {
                    DuressSecurityManager.executeSilentDuressAction(context)
                    scope.launch(Dispatchers.IO) {
                        ChatBackupRepository().notifyServerDuressTriggered(context)
                    }
                    isUnlocking = false
                    pinInput = ""
                    onUnlocked(true)
                }
                DuressSecurityManager.UnlockOutcome.INVALID_PIN -> {
                    isUnlocking = false
                    pinInput = ""
                    errorText = "Incorrect App Lock PIN."
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val minContentHeight = maxHeight
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = metrics.formPaddingH, vertical = metrics.sectionSpacing),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Column(
                    modifier = Modifier
                        .responsiveMaxWidth(metrics.maxFormWidth)
                        .heightIn(min = (minContentHeight - (metrics.sectionSpacing * 2)).coerceAtLeast(0.dp)),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val iconContainerSize = if (metrics.isCompactHeight || metrics.isNarrow) 58.dp else 68.dp
                    Box(
                        modifier = Modifier
                            .size(iconContainerSize)
                            .clip(RoundedCornerShape(18.dp))
                            .background(tealSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "App locked",
                            tint = primaryTeal,
                            modifier = Modifier.size(iconContainerSize * 0.46f)
                        )
                    }

                    Spacer(modifier = Modifier.height(metrics.sectionSpacing))

                    Text(
                        text = "Lithoq Locked",
                        fontSize = metrics.clampedSp(23f),
                        fontWeight = FontWeight.Bold,
                        color = textPrimary,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = "Enter your App Lock PIN to open your chats.",
                        fontSize = 14.sp,
                        color = textSecondary,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(metrics.verticalSpacerLg))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "App Lock PIN",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textPrimary
                        )
                        Text(
                            text = "${pinInput.length}/8",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            fontFamily = FontFamily.Monospace,
                            color = textMuted
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { raw ->
                            pinInput = raw.filter { it.isDigit() }.take(8)
                            errorText = null
                        },
                        placeholder = {
                            Text(
                                text = "Enter 6–8 digit PIN",
                                color = textMuted,
                                fontSize = 14.sp
                            )
                        },
                        singleLine = true,
                        enabled = !isUnlocking,
                        isError = errorText != null,
                        textStyle = LocalTextStyle.current.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 18.sp,
                            letterSpacing = if (pinInput.isNotEmpty() && !isPinVisible) 4.sp else 1.sp,
                            color = textPrimary
                        ),
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = if (pinInput.isNotEmpty()) primaryTeal else textMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        visualTransformation = if (isPinVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.NumberPassword,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(onDone = { attemptUnlock() }),
                        trailingIcon = {
                            IconButton(onClick = { isPinVisible = !isPinVisible }) {
                                Icon(
                                    imageVector = if (isPinVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (isPinVisible) "Hide PIN" else "Show PIN",
                                    tint = textSecondary,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = primaryTeal,
                            unfocusedBorderColor = borderLight,
                            errorBorderColor = dangerRed,
                            focusedContainerColor = surfaceMuted,
                            unfocusedContainerColor = surfaceMuted,
                            errorContainerColor = surfaceMuted,
                            focusedTextColor = textPrimary,
                            unfocusedTextColor = textPrimary,
                            cursorColor = primaryTeal
                        ),
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    )

                    if (errorText != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = errorText!!,
                            color = dangerRed,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Spacer(modifier = Modifier.height(22.dp))

                    Button(
                        onClick = { attemptUnlock() },
                        enabled = !isUnlocking && pinInput.length >= 6,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = metrics.buttonMinHeight),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = primaryTeal,
                            contentColor = Color.White,
                            disabledContainerColor = textMuted.copy(alpha = 0.45f),
                            disabledContentColor = Color.White
                        )
                    ) {
                        Text(
                            text = if (isUnlocking) "Unlocking..." else "Unlock",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    if (canUseDeviceBiometric) {
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = { triggerBiometricUnlock() },
                            enabled = !isUnlocking,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = metrics.buttonMinHeight),
                            shape = RoundedCornerShape(14.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, borderLight),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = primaryTeal
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Default.Fingerprint,
                                contentDescription = null,
                                tint = primaryTeal,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Use Biometric / Screen Lock",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}
