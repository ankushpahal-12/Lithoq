package app.platform.client.ui.screens.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.database.security.HardwareBiometricUnlocker
import app.platform.client.core.database.security.UnifiedDatabaseKeyManager
import app.platform.client.core.security.privacy.AccessibilityAuditReport
import app.platform.client.core.security.privacy.AccessibilitySpywareGuard
import app.platform.client.core.security.privacy.UsbSecurityMonitor
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.repository.AccountRepository
import app.platform.client.repository.ChatBackupRepository
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.responsiveMaxWidth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen pure-white App Lock gate evaluating 6-digit PINs (with legacy 7-8 digit fallback),
 * persisted brute-force cooldowns, opt-in biometric unlock, silent Duress decoy wipe, and
 * strict zero-bypass "Forgot PIN?" full sign-out reset.
 */
@Composable
fun PinUnlockOverlay(
    onUnlocked: (duressTriggered: Boolean) -> Unit,
    onForgotPinSignOutComplete: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val isLegacyExtendedPin = remember(context) {
        DuressSecurityManager.hasLegacyExtendedPinLength(context)
    }
    val maxDigits = if (isLegacyExtendedPin) 8 else 6
    val biometricEnabled = remember(context) {
        DuressSecurityManager.isBiometricUnlockEnabled(context)
    }
    val canUseDeviceBiometric = remember(context, biometricEnabled) {
        biometricEnabled &&
            HardwareBiometricUnlocker.isDeviceAuthAvailable(context) &&
            HardwareBiometricUnlocker.findFragmentActivity(context) != null
    }

    var pinInput by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var isUnlocking by remember { mutableStateOf(false) }
    var showForgotPinSheet by remember { mutableStateOf(false) }
    var isResettingAccount by remember { mutableStateOf(false) }
    var cooldownRemainingMs by remember {
        mutableLongStateOf(DuressSecurityManager.getRemainingLockoutMs(context))
    }
    var accessibilityAudit by remember(context) {
        mutableStateOf(AccessibilityAuditReport())
    }
    DisposableEffect(context) {
        val unregister = AccessibilitySpywareGuard.registerListener(context) { report ->
            accessibilityAudit = report
        }
        onDispose { unregister() }
    }
    val usbLockBanner by UsbSecurityMonitor.usbLockWarningBanner.collectAsState()

    LaunchedEffect(cooldownRemainingMs) {
        if (cooldownRemainingMs > 0L) {
            delay(1000L)
            cooldownRemainingMs = DuressSecurityManager.getRemainingLockoutMs(context)
        }
    }

    val isLockedOut = cooldownRemainingMs > 0L
    val cooldownSeconds = ((cooldownRemainingMs + 999L) / 1000L).coerceAtLeast(0L)

    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val surfaceMuted = Color(0xFFF4F6F8)
    val borderLight = Color(0xFFE2E8F0)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val textMuted = Color(0xFF94A3B8)
    val dangerRed = Color(0xFFDC2626)
    val dangerBg = Color(0xFFFEF2F2)

    val metrics = LithoqMetrics

    fun triggerBiometricUnlock() {
        if (!canUseDeviceBiometric || isUnlocking || isResettingAccount) return
        errorText = null
        isUnlocking = true
        HardwareBiometricUnlocker.verifySensitiveAction(
            context = context,
            title = "Unlock Lithoq",
            subtitle = "Confirm your biometric or device screen lock to continue",
            onVerified = {
                DuressSecurityManager.clearFailedUnlockAttempts(context)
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

    fun submitPin(submitted: String) {
        if (isUnlocking || isResettingAccount) return
        val liveLockout = DuressSecurityManager.getRemainingLockoutMs(context)
        if (liveLockout > 0L) {
            cooldownRemainingMs = liveLockout
            pinInput = ""
            errorText = null
            return
        }
        val minLen = 6
        if (submitted.length !in minLen..maxDigits) {
            errorText = if (isLegacyExtendedPin) "Enter your 6–8 digit PIN." else "Enter all 6 digits."
            return
        }
        isUnlocking = true
        errorText = null
        val appCtx = context.applicationContext
        scope.launch {
            val outcome = withContext(Dispatchers.Default) {
                DuressSecurityManager.evaluateUnlockPin(appCtx, submitted)
            }
            when (outcome) {
                DuressSecurityManager.UnlockOutcome.UNLOCK_REAL -> {
                    isUnlocking = false
                    pinInput = ""
                    onUnlocked(false)
                }
                DuressSecurityManager.UnlockOutcome.UNLOCK_DURESS_DECOY -> {
                    withContext(Dispatchers.IO) {
                        DuressSecurityManager.executeSilentDuressAction(appCtx)
                    }
                    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                        ChatBackupRepository().notifyServerDuressTriggered(appCtx)
                    }
                    isUnlocking = false
                    pinInput = ""
                    onUnlocked(true)
                }
                DuressSecurityManager.UnlockOutcome.LOCKED_OUT -> {
                    isUnlocking = false
                    pinInput = ""
                    cooldownRemainingMs = DuressSecurityManager.getRemainingLockoutMs(appCtx)
                }
                DuressSecurityManager.UnlockOutcome.INVALID_PIN -> {
                    isUnlocking = false
                    pinInput = ""
                    val rem = DuressSecurityManager.getRemainingLockoutMs(appCtx)
                    cooldownRemainingMs = rem
                    if (rem <= 0L) {
                        val failed = DuressSecurityManager.getFailedUnlockAttempts(appCtx)
                        val leftBeforeLock = (5 - failed).coerceAtLeast(1)
                        errorText = if (failed in 1..4) {
                            "Incorrect App Lock PIN ($leftBeforeLock attempt${if (leftBeforeLock == 1) "" else "s"} left before cooldown)."
                        } else {
                            "Incorrect App Lock PIN."
                        }
                    } else {
                        errorText = null
                    }
                }
            }
        }
    }

    fun onDigitPressed(digit: Int) {
        if (isUnlocking || isResettingAccount || isLockedOut) return
        if (pinInput.length >= maxDigits) return
        errorText = null
        val updated = pinInput + digit.toString()
        pinInput = updated
        if (!isLegacyExtendedPin && updated.length == 6) {
            submitPin(updated)
        }
    }

    fun onBackspacePressed() {
        if (isUnlocking || isResettingAccount || pinInput.isEmpty()) return
        errorText = null
        pinInput = pinInput.dropLast(1)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
            .statusBarsPadding()
            .navigationBarsPadding()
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
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Spacer(modifier = Modifier.height(8.dp))

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val iconContainerSize = if (metrics.isCompactHeight || metrics.isNarrow) 54.dp else 64.dp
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

                        Spacer(modifier = Modifier.height(14.dp))

                        Text(
                            text = "Lithoq Locked",
                            fontSize = metrics.clampedSp(22f),
                            fontWeight = FontWeight.Bold,
                            color = textPrimary,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(5.dp))

                        Text(
                            text = when {
                                isLegacyExtendedPin -> "Enter your 6–8 digit App Lock PIN."
                                canUseDeviceBiometric -> "Enter your 6-digit PIN or use biometrics."
                                else -> "Enter your 6-digit App Lock PIN."
                            },
                            fontSize = 13.5.sp,
                            color = textSecondary,
                            textAlign = TextAlign.Center
                        )

                        if (usbLockBanner != null) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xFFFFFBEB),
                                border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.45f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Warning,
                                        contentDescription = null,
                                        tint = Color(0xFFD97706),
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = usbLockBanner.orEmpty(),
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFF92400E)
                                    )
                                }
                            }
                        }

                        if (accessibilityAudit.hasUntrustedServices) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Surface(
                                onClick = { AccessibilitySpywareGuard.openAccessibilitySettings(context) },
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xFFFFFBEB),
                                border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.45f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Warning,
                                        contentDescription = null,
                                        tint = Color(0xFFD97706),
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Screen reader active (${accessibilityAudit.primaryAppLabel}) · Tap to inspect",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFF92400E)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(22.dp))

                        val dotCount = if (isLegacyExtendedPin) maxOf(6, pinInput.length) else 6
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            repeat(dotCount) { idx ->
                                val filled = idx < pinInput.length
                                val hasErrorState = (errorText != null || isLockedOut) && pinInput.isEmpty()
                                Box(
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clip(CircleShape)
                                        .background(
                                            when {
                                                filled -> primaryTeal
                                                hasErrorState -> dangerRed.copy(alpha = 0.14f)
                                                else -> Color.Transparent
                                            }
                                        )
                                        .border(
                                            width = 2.dp,
                                            color = when {
                                                filled -> primaryTeal
                                                hasErrorState -> dangerRed
                                                else -> Color(0xFFCBD5E1)
                                            },
                                            shape = CircleShape
                                        )
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            when {
                                isUnlocking -> {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(15.dp),
                                            color = primaryTeal,
                                            strokeWidth = 2.dp
                                        )
                                        Text(
                                            text = "Verifying PIN...",
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = textSecondary
                                        )
                                    }
                                }
                                isLockedOut -> {
                                    Text(
                                        text = "Too many wrong attempts. Try again in ${cooldownSeconds}s.",
                                        color = dangerRed,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center
                                    )
                                }
                                errorText != null -> {
                                    Text(
                                        text = errorText!!,
                                        color = dangerRed,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val keyGap = 12.dp
                        val keypadEnabled = !isUnlocking && !isResettingAccount && !isLockedOut
                        Column(
                            modifier = Modifier.widthIn(max = 296.dp).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(keyGap)
                        ) {
                            listOf(
                                listOf(1, 2, 3),
                                listOf(4, 5, 6),
                                listOf(7, 8, 9)
                            ).forEach { row ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(keyGap)
                                ) {
                                    row.forEach { digit ->
                                        NumericPadButton(
                                            digit = digit.toString(),
                                            enabled = keypadEnabled,
                                            surfaceColor = surfaceMuted,
                                            borderColor = borderLight,
                                            textColor = textPrimary,
                                            modifier = Modifier.weight(1f),
                                            onClick = { onDigitPressed(digit) }
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(keyGap)
                            ) {
                                if (canUseDeviceBiometric) {
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(60.dp)
                                            .clip(RoundedCornerShape(18.dp))
                                            .background(tealSoft)
                                            .border(1.dp, primaryTeal.copy(alpha = 0.25f), RoundedCornerShape(18.dp))
                                            .clickable(enabled = !isUnlocking && !isResettingAccount) {
                                                triggerBiometricUnlock()
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Fingerprint,
                                            contentDescription = "Unlock with biometrics",
                                            tint = primaryTeal,
                                            modifier = Modifier.size(26.dp)
                                        )
                                    }
                                } else {
                                    Spacer(modifier = Modifier.weight(1f).height(60.dp))
                                }

                                NumericPadButton(
                                    digit = "0",
                                    enabled = keypadEnabled,
                                    surfaceColor = surfaceMuted,
                                    borderColor = borderLight,
                                    textColor = textPrimary,
                                    modifier = Modifier.weight(1f),
                                    onClick = { onDigitPressed(0) }
                                )

                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(60.dp)
                                        .clip(RoundedCornerShape(18.dp))
                                        .clickable(enabled = !isUnlocking && !isResettingAccount && pinInput.isNotEmpty()) {
                                            onBackspacePressed()
                                        }
                                        .alpha(if (pinInput.isNotEmpty()) 1f else 0.35f),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Backspace,
                                        contentDescription = "Backspace",
                                        tint = textPrimary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                        }

                        if (isLegacyExtendedPin) {
                            Spacer(modifier = Modifier.height(14.dp))
                            Button(
                                onClick = { submitPin(pinInput) },
                                enabled = keypadEnabled && pinInput.length in 6..8,
                                modifier = Modifier
                                    .widthIn(max = 296.dp)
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
                                    text = "Unlock (${pinInput.length}/8)",
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    TextButton(
                        onClick = { showForgotPinSheet = true },
                        enabled = !isUnlocking && !isResettingAccount,
                        modifier = Modifier.padding(top = 6.dp)
                    ) {
                        Text(
                            text = "Forgot App Lock PIN?",
                            color = primaryTeal,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }

    SettingsBottomSheet(
        isOpen = showForgotPinSheet,
        onDismiss = { if (!isResettingAccount) showForgotPinSheet = false },
        title = "Forgotten App Lock PIN?",
        subtitle = "Full device sign-out required to clear local lock",
        icon = Icons.Default.Warning,
        iconTint = dangerRed,
        iconBgColor = dangerBg,
        isDismissBlocked = isResettingAccount
    ) {
        Text(
            text = "For your security, Lithoq never allows resetting a forgotten local App Lock PIN with biometrics alone or bypassing the lock screen.",
            fontSize = 13.sp,
            color = textSecondary,
            lineHeight = 19.sp
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(dangerBg)
                .border(1.dp, dangerRed.copy(alpha = 0.28f), RoundedCornerShape(12.dp))
                .padding(12.dp)
        ) {
            Text(
                text = "Signing out removes your local session, forgotten App Lock PIN, Quick Re-Auth enrollment, and unbacked local messages on this device. You will need your phone/username, OTP, and 8-digit Sovereign PIN (plus your 6-digit Backup PIN if you restore cloud chats) to sign back in.",
                fontSize = 12.sp,
                color = dangerRed,
                lineHeight = 17.5.sp
            )
        }
        Button(
            onClick = {
                if (isResettingAccount) return@Button
                isResettingAccount = true
                val appCtx = context.applicationContext
                scope.launch {
                    withContext(NonCancellable + Dispatchers.IO) {
                        AccountRepository().logout(appCtx, preserveSavedAccount = false)
                        runCatching { LithoqDatabase.getInstance(appCtx).close() }
                        runCatching { UnifiedDatabaseKeyManager.purgeMasterKey(appCtx) }
                        DuressSecurityManager.clearAllLocalLockAndDuressForForgotPinReset(appCtx)
                    }
                    isResettingAccount = false
                    showForgotPinSheet = false
                    pinInput = ""
                    errorText = null
                    onForgotPinSignOutComplete()
                }
            },
            enabled = !isResettingAccount,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.buttonMinHeight),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = dangerRed)
        ) {
            if (isResettingAccount) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = Color.White,
                    strokeWidth = 2.dp
                )
            } else {
                Text(
                    text = "Sign Out & Wipe Local Lock",
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        OutlinedButton(
            onClick = { showForgotPinSheet = false },
            enabled = !isResettingAccount,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.smallButtonMinHeight),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, borderLight)
        ) {
            Text("Back to PIN Keypad", color = textPrimary, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun NumericPadButton(
    digit: String,
    enabled: Boolean,
    surfaceColor: Color,
    borderColor: Color,
    textColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .height(60.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(surfaceColor)
            .border(1.dp, borderColor, RoundedCornerShape(18.dp))
            .clickable(
                enabled = enabled,
                onClick = onClick
            )
            .alpha(if (enabled) 1f else 0.4f),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = digit,
            fontSize = 23.sp,
            fontWeight = FontWeight.SemiBold,
            color = textColor
        )
    }
}
