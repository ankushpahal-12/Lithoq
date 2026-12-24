package app.platform.client.ui.screens.chat.components

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AlternateEmail
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PersonSearch
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.network.api.PeerProfileResponse
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.theme.LithoqMotion
import kotlinx.coroutines.delay
import java.security.SecureRandom

private val primaryTeal = Color(0xFF1E758C)
private val tealSoft = Color(0xFFE6F4F8)
private val surfaceMuted = Color(0xFFF4F6F8)
private val textPrimary = Color(0xFF0F172A)
private val textSecondary = Color(0xFF64748B)
private val textMuted = Color(0xFF94A3B8)
private val borderLight = Color(0xFFE2E8F0)
private val crimsonRed = Color(0xFFDC2626)

/**
 * Reusable 4-digit PIN segmented input box with optional visibility toggle and "Generate PIN" pill.
 */
@Composable
fun ChatPinDigitBoxes(
    pin: String,
    onPinChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    enabled: Boolean = true,
    showGenerateButton: Boolean = false,
    initialRevealed: Boolean = false,
    focusRequester: FocusRequester? = null,
    onDone: (() -> Unit)? = null
) {
    var revealed by remember { mutableStateOf(initialRevealed) }
    val cleanPin = pin.filter { it.isDigit() }.take(4)

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(contentAlignment = Alignment.Center) {
            BasicTextField(
                value = cleanPin,
                onValueChange = { updated ->
                    onPinChange(updated.filter { it.isDigit() }.take(4))
                },
                enabled = enabled,
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.NumberPassword,
                    imeAction = if (onDone != null) ImeAction.Done else ImeAction.Next
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (cleanPin.length == 4) onDone?.invoke()
                    }
                ),
                cursorBrush = SolidColor(Color.Transparent),
                textStyle = TextStyle(color = Color.Transparent, fontSize = 1.sp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(62.dp)
                    .let { if (focusRequester != null) it.focusRequester(focusRequester) else it },
                decorationBox = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        for (index in 0 until 4) {
                            val char = cleanPin.getOrNull(index)
                            val isActive = enabled && (cleanPin.length == index || (cleanPin.length == 4 && index == 3))
                            val borderColor = when {
                                isError -> crimsonRed
                                isActive -> primaryTeal
                                char != null -> Color(0xFFCBD5E1)
                                else -> borderLight
                            }
                            val bgColor = when {
                                isError -> Color(0xFFFEF2F2)
                                isActive -> Color(0xFFF0F9FB)
                                else -> surfaceMuted
                            }
                            Box(
                                modifier = Modifier
                                    .width(56.dp)
                                    .height(58.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(bgColor)
                                    .border(
                                        width = if (isActive || isError) 1.6.dp else 1.dp,
                                        color = borderColor,
                                        shape = RoundedCornerShape(14.dp)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = when {
                                        char == null -> ""
                                        revealed -> char.toString()
                                        else -> "●"
                                    },
                                    color = textPrimary,
                                    fontSize = if (revealed) 22.sp else 18.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = if (showGenerateButton) Arrangement.SpaceBetween else Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showGenerateButton) {
                Surface(
                    onClick = {
                        if (enabled) {
                            onPinChange(generateRandomFourDigitPin())
                            revealed = true
                        }
                    },
                    shape = CircleShape,
                    color = tealSoft
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoFixHigh,
                            contentDescription = null,
                            tint = primaryTeal,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Generate 4-digit PIN",
                            color = primaryTeal,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            TextButton(
                onClick = { revealed = !revealed }
            ) {
                Icon(
                    imageVector = if (revealed) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = null,
                    tint = textSecondary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = if (revealed) "Hide" else "Show",
                    color = textSecondary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

private fun generateRandomFourDigitPin(): String {
    val rng = SecureRandom()
    while (true) {
        val code = (1000 + rng.nextInt(9000)).toString()
        val distinct = code.toSet().size
        // Avoid trivial all-same patterns like 1111 or 4444
        if (distinct >= 2) return code
    }
}

/**
 * Bottom-to-up sheet for first-time Chat PIN setup OR 2-step Change Chat PIN (Old PIN -> New PIN).
 */
@Composable
fun ChatPinSetupBottomSheet(
    isOpen: Boolean,
    isAlreadySet: Boolean,
    isSaving: Boolean,
    errorMessage: String?,
    resetToStep1Signal: Int = 0,
    onDismiss: () -> Unit,
    onSubmit: (oldPin: String?, newPin: String) -> Unit
) {
    var step by rememberSaveable(isOpen, isAlreadySet) {
        mutableIntStateOf(if (isAlreadySet) 1 else 2)
    }
    var oldPinInput by rememberSaveable(isOpen) { mutableStateOf("") }
    var newPinInput by rememberSaveable(isOpen) { mutableStateOf("") }
    var localError by remember(isOpen) { mutableStateOf<String?>(null) }

    LaunchedEffect(resetToStep1Signal) {
        if (resetToStep1Signal > 0 && isAlreadySet) {
            step = 1
        }
    }

    LaunchedEffect(isOpen) {
        if (!isOpen) {
            oldPinInput = ""
            newPinInput = ""
            localError = null
        }
    }

    val effectiveError = localError ?: errorMessage
    val isStep1OldPin = isAlreadySet && step == 1

    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = { if (!isSaving) onDismiss() },
        title = when {
            !isAlreadySet -> "Set a 4-digit Chat PIN"
            isStep1OldPin -> "Verify current Chat PIN"
            else -> "Choose new Chat PIN"
        },
        subtitle = when {
            !isAlreadySet -> "Required before people can message your @username or QR code"
            isStep1OldPin -> "Step 1 of 2 • Enter your current 4-digit PIN first"
            else -> "Step 2 of 2 • Enter or generate your new 4-digit PIN"
        },
        icon = Icons.Default.Lock,
        iconTint = primaryTeal,
        iconBgColor = tealSoft,
        isDismissBlocked = isSaving,
        footerContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        if (isAlreadySet && step == 2 && !isSaving) {
                            step = 1
                            localError = null
                        } else if (!isSaving) {
                            onDismiss()
                        }
                    },
                    enabled = !isSaving,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, borderLight)
                ) {
                    Text(
                        text = if (isAlreadySet && step == 2) "Back" else "Cancel",
                        color = textPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Button(
                    onClick = {
                        localError = null
                        if (isStep1OldPin) {
                            if (oldPinInput.length != 4) {
                                localError = "Enter all 4 digits of your current Chat PIN."
                            } else {
                                step = 2
                            }
                        } else {
                            if (newPinInput.length != 4) {
                                localError = "Enter or generate a 4-digit Chat PIN."
                            } else if (isAlreadySet && oldPinInput == newPinInput) {
                                localError = "New Chat PIN must be different from your current PIN."
                            } else {
                                onSubmit(if (isAlreadySet) oldPinInput else null, newPinInput)
                            }
                        }
                    },
                    enabled = !isSaving && (if (isStep1OldPin) oldPinInput.length == 4 else newPinInput.length == 4),
                    modifier = Modifier
                        .weight(1.35f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = Color.White,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text(
                            text = when {
                                isStep1OldPin -> "Continue"
                                isAlreadySet -> "Update Chat PIN"
                                else -> "Save Chat PIN"
                            },
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    ) {
        AnimatedContent(
            targetState = isStep1OldPin,
            transitionSpec = {
                LithoqMotion.sharedAxisX(isForward = !targetState)
            },
            label = "ChatPinStepTransition"
        ) { showingOldStep ->
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (showingOldStep) {
                    ChatPinDigitBoxes(
                        pin = oldPinInput,
                        onPinChange = {
                            oldPinInput = it
                            localError = null
                        },
                        isError = !effectiveError.isNullOrBlank(),
                        enabled = !isSaving,
                        showGenerateButton = false,
                        onDone = {
                            if (oldPinInput.length == 4) {
                                localError = null
                                step = 2
                            }
                        }
                    )
                } else {
                    ChatPinDigitBoxes(
                        pin = newPinInput,
                        onPinChange = {
                            newPinInput = it
                            localError = null
                        },
                        isError = !effectiveError.isNullOrBlank(),
                        enabled = !isSaving,
                        showGenerateButton = true,
                        onDone = {
                            if (newPinInput.length == 4) {
                                onSubmit(if (isAlreadySet) oldPinInput else null, newPinInput)
                            }
                        }
                    )
                    Text(
                        text = if (isAlreadySet) {
                            "Existing chats stay connected. New people messaging your @username or QR code will need this updated PIN."
                        } else {
                            "Choose something separate from your 8-digit Sovereign PIN. You can view or change it anytime in Profile or Settings."
                        },
                        color = textSecondary,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp
                    )
                }

                if (!effectiveError.isNullOrBlank()) {
                    Surface(
                        color = Color(0xFFFEF2F2),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = effectiveError,
                            color = crimsonRed,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Bottom-to-up Sender PIN Gate sheet shown before messaging a peer discovered by @username or QR code.
 */
@Composable
fun PeerChatPinGateBottomSheet(
    peer: PeerProfileResponse?,
    isVerifying: Boolean,
    errorMessage: String?,
    attemptsRemaining: Int?,
    cooldownSeconds: Long,
    onDismiss: () -> Unit,
    onSubmitPin: (String) -> Unit
) {
    val safePeer = peer ?: return
    val handle = safePeer.username.trim().let {
        if (it.startsWith("@")) it else "@$it"
    }
    val displayName = safePeer.displayName.trim().ifBlank { handle.removePrefix("@") }
    val firstName = displayName.substringBefore(" ").ifBlank { handle.removePrefix("@") }

    var pinInput by remember(safePeer.username) { mutableStateOf("") }
    var remainingCooldown by remember(safePeer.username, cooldownSeconds) {
        mutableStateOf(cooldownSeconds.coerceAtLeast(0L))
    }

    LaunchedEffect(cooldownSeconds, safePeer.username) {
        remainingCooldown = cooldownSeconds.coerceAtLeast(0L)
        while (remainingCooldown > 0L) {
            delay(1000L)
            remainingCooldown--
        }
    }

    val isLockedOut = remainingCooldown > 0L

    SettingsBottomSheet(
        isOpen = true,
        onDismiss = { if (!isVerifying) onDismiss() },
        title = if (safePeer.pinNotConfigured) {
            "$displayName's requests paused"
        } else {
            "Enter $handle's Chat PIN"
        },
        subtitle = if (safePeer.pinNotConfigured) {
            "$handle hasn't enabled username messaging yet"
        } else {
            "Ask $firstName for their 4-digit Chat PIN to connect"
        },
        icon = Icons.Default.LockOpen,
        iconTint = primaryTeal,
        iconBgColor = tealSoft,
        isDismissBlocked = isVerifying,
        footerContent = {
            if (safePeer.pinNotConfigured) {
                Button(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                ) {
                    Text("Got it", color = Color.White, fontWeight = FontWeight.Bold)
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        enabled = !isVerifying,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, borderLight)
                    ) {
                        Text("Cancel", color = textPrimary, fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = { onSubmitPin(pinInput) },
                        enabled = !isVerifying && !isLockedOut && pinInput.length == 4,
                        modifier = Modifier
                            .weight(1.4f)
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                    ) {
                        if (isVerifying) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = Color.White,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text(
                                text = "Verify & Chat",
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = surfaceMuted,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(tealSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = displayName.take(2).uppercase(),
                            color = primaryTeal,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = displayName,
                            color = textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = handle,
                            color = textSecondary,
                            fontSize = 12.5.sp
                        )
                    }
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = primaryTeal,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            if (safePeer.pinNotConfigured) {
                Text(
                    text = "$firstName needs to set a 4-digit Chat PIN in their Lithoq Profile before accepting new @username or QR chats.",
                    color = textSecondary,
                    fontSize = 13.5.sp,
                    lineHeight = 19.sp
                )
            } else {
                ChatPinDigitBoxes(
                    pin = pinInput,
                    onPinChange = { pinInput = it },
                    isError = !errorMessage.isNullOrBlank() || isLockedOut,
                    enabled = !isVerifying && !isLockedOut,
                    showGenerateButton = false,
                    onDone = {
                        if (!isLockedOut && pinInput.length == 4) {
                            onSubmitPin(pinInput)
                        }
                    }
                )

                val cooldownText = if (isLockedOut) {
                    val mins = remainingCooldown / 60
                    val secs = remainingCooldown % 60
                    String.format("Too many incorrect PINs. Try again in %02d:%02d", mins, secs)
                } else null

                val statusMsg = cooldownText ?: errorMessage ?: attemptsRemaining?.let {
                    if (it in 1..4) "$it attempt${if (it == 1) "" else "s"} remaining before cooldown" else null
                }

                if (!statusMsg.isNullOrBlank()) {
                    Surface(
                        color = if (isLockedOut || !errorMessage.isNullOrBlank()) Color(0xFFFEF2F2) else Color(0xFFFFFBEB),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = statusMsg,
                            color = if (isLockedOut || !errorMessage.isNullOrBlank()) crimsonRed else Color(0xFFB45309),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Bottom-to-up QR Invite Resolver / Scanner sheet supporting pasted opaque invite tokens or QR scans.
 */
@Composable
fun QrInviteResolverBottomSheet(
    isOpen: Boolean,
    isResolving: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onResolveQrToken: (String) -> Unit
) {
    val context = LocalContext.current
    var codeInput by rememberSaveable(isOpen) { mutableStateOf("") }

    LaunchedEffect(isOpen) {
        if (!isOpen) codeInput = ""
    }

    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = { if (!isResolving) onDismiss() },
        title = "Connect by QR invite",
        subtitle = "Enter or paste a Lithoq QR code token to start a private chat",
        icon = Icons.Default.QrCodeScanner,
        iconTint = primaryTeal,
        iconBgColor = tealSoft,
        isDismissBlocked = isResolving,
        footerContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !isResolving,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, borderLight)
                ) {
                    Text("Cancel", color = textPrimary, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = { onResolveQrToken(codeInput.trim()) },
                    enabled = !isResolving && codeInput.trim().length >= 8,
                    modifier = Modifier
                        .weight(1.35f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                ) {
                    if (isResolving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = Color.White,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("Verify QR Invite", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = surfaceMuted,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        if (codeInput.isEmpty()) {
                            Text(
                                text = "Paste QR invite token (LQQR1:...)",
                                color = textMuted,
                                fontSize = 14.sp
                            )
                        }
                        BasicTextField(
                            value = codeInput,
                            onValueChange = { codeInput = it.take(72) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                autoCorrectEnabled = false,
                                keyboardType = KeyboardType.Ascii,
                                imeAction = ImeAction.Done
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    if (codeInput.trim().length >= 8 && !isResolving) {
                                        onResolveQrToken(codeInput.trim())
                                    }
                                }
                            ),
                            cursorBrush = SolidColor(primaryTeal),
                            textStyle = TextStyle(color = textPrimary, fontSize = 14.5.sp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    IconButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
                            if (!clipText.isNullOrBlank()) {
                                codeInput = clipText.take(72)
                            } else {
                                Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentPaste,
                            contentDescription = "Paste invite code",
                            tint = primaryTeal,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                Surface(
                    color = Color(0xFFFEF2F2),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = errorMessage,
                        color = crimsonRed,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                    )
                }
            }
        }
    }
}

/**
 * Shared Privacy & Discovery Bottom Sheet for Settings (Phone discovery switch + Chat PIN controls).
 */
@Composable
fun PrivacyDiscoveryBottomSheet(
    isOpen: Boolean,
    phoneDiscoveryEnabled: Boolean,
    chatPinSet: Boolean,
    chatPinRequired: Boolean,
    isUpdating: Boolean,
    onDismiss: () -> Unit,
    onTogglePhoneDiscovery: (Boolean) -> Unit,
    onToggleChatPinRequired: (Boolean) -> Unit,
    onOpenSetOrChangeChatPin: () -> Unit
) {
    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = onDismiss,
        title = "Privacy & discovery",
        subtitle = "Control how others can find and message you",
        icon = Icons.Default.AlternateEmail,
        iconTint = primaryTeal,
        iconBgColor = tealSoft
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(enabled = !isUpdating) { onTogglePhoneDiscovery(!phoneDiscoveryEnabled) }
                    .padding(horizontal = 6.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.PersonSearch,
                        contentDescription = null,
                        tint = primaryTeal,
                        modifier = Modifier.size(21.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Find me by phone number",
                            color = textPrimary,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (phoneDiscoveryEnabled) {
                                "Contacts with your number can discover you"
                            } else {
                                "Off — your mobile number stays completely unlisted"
                            },
                            color = textSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
                Switch(
                    checked = phoneDiscoveryEnabled,
                    enabled = !isUpdating,
                    onCheckedChange = { onTogglePhoneDiscovery(it) }
                )
            }

            HorizontalDivider(color = Color(0xFFF1F5F9))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(enabled = !isUpdating) { onToggleChatPinRequired(!chatPinRequired) }
                    .padding(horizontal = 6.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = primaryTeal,
                        modifier = Modifier.size(21.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Require Chat PIN for @username & QR",
                            color = textPrimary,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (chatPinRequired) {
                                "Strangers must enter your 4-digit PIN first"
                            } else {
                                "Anyone with your @username or QR can message you"
                            },
                            color = textSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
                Switch(
                    checked = chatPinRequired,
                    enabled = !isUpdating,
                    onCheckedChange = { onToggleChatPinRequired(it) }
                )
            }

            HorizontalDivider(color = Color(0xFFF1F5F9))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onOpenSetOrChangeChatPin)
                    .padding(horizontal = 6.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = if (chatPinSet) Icons.Default.CheckCircle else Icons.Default.LockOpen,
                        contentDescription = null,
                        tint = if (chatPinSet) Color(0xFF059669) else primaryTeal,
                        modifier = Modifier.size(21.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = if (chatPinSet) "Change 4-digit Chat PIN" else "Set a 4-digit Chat PIN",
                            color = textPrimary,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (chatPinSet) {
                                "Active • Existing chats remain connected"
                            } else {
                                "Set a PIN so people you share it with can chat via @username"
                            },
                            color = textSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
                Text(
                    text = if (chatPinSet) "Change" else "Set PIN",
                    color = primaryTeal,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
