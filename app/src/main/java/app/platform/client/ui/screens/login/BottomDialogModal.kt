package app.platform.client.ui.screens.login

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth

/**
 * LITHOQ Universal Bottom-to-Up Dialog Modal.
 *
 * Handles all bottom-sheet dialogs consistently:
 * 1. Error dialogs (Required field, Invalid format, Unregistered account, Wrong PIN, Wrong OTP, Expired OTP).
 * 2. Processing dialogs (Verifying identifier, Verifying PIN, Dispatching OTP, Minting DPoP session).
 * 3. Outside floating circular close 'X' button.
 * 4. Custom content slot for format guides and progress pips.
 */
@Composable
fun BottomDialogModal(
    isOpen: Boolean,
    onDismiss: () -> Unit,
    title: String,
    description: String? = null,
    icon: ImageVector? = Icons.Default.ErrorOutline,
    iconColor: Color = Color(0xFFEF4444),
    iconBgColor: Color = Color(0xFFFEF2F2),
    primaryButtonText: String? = "Got it",
    onPrimaryClick: () -> Unit = onDismiss,
    secondaryButtonText: String? = null,
    onSecondaryClick: (() -> Unit)? = null,
    isProcessing: Boolean = false,
    processingStep: Int = 1,
    showOutsideCloseButton: Boolean = true,
    content: (@Composable ColumnScope.() -> Unit)? = null
) {
    val primaryTeal = Color(0xFF1E758C)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val borderLight = Color(0xFFE2E8F0)
    val metrics = LithoqMetrics

    AnimatedVisibility(
        visible = isOpen,
        enter = fadeIn(animationSpec = tween(240, easing = LithoqMotion.StandardEasing)),
        exit = fadeOut(animationSpec = tween(200, easing = LithoqMotion.StandardEasing))
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.58f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    if (!isProcessing) onDismiss()
                },
            contentAlignment = Alignment.BottomCenter
        ) {
            Column(
                modifier = Modifier
                    .responsiveMaxWidth(metrics.maxSheetWidth)
                    .animateEnterExit(
                        enter = LithoqMotion.bottomSheetEnter(),
                        exit = LithoqMotion.bottomSheetExit()
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {},
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Outside Floating Circular Close 'X' Button
                if (showOutsideCloseButton && !isProcessing) {
                    Surface(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(44.dp)
                            .shadow(10.dp, CircleShape),
                        shape = CircleShape,
                        color = Color.White
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close Dialog",
                                tint = textPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                }

                // Bottom Sheet Card
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .shadow(24.dp, RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)),
                    shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
                    color = Color.White
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .imePadding()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = metrics.modalPaddingH, vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        // Top Drag Handle Pill
                        Box(
                            modifier = Modifier
                                .width(44.dp)
                                .height(5.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(Color(0xFFCBD5E1))
                        )
                        Spacer(modifier = Modifier.height(18.dp))

                        if (isProcessing) {
                            // ── Processing State: Glowing Rotating Spinner ──
                            val infiniteTransition = rememberInfiniteTransition(label = "spinner")
                            val rotation by infiniteTransition.animateFloat(
                                initialValue = 0f,
                                targetValue = 360f,
                                animationSpec = infiniteRepeatable(
                                    animation = tween(1000, easing = LinearEasing),
                                    repeatMode = RepeatMode.Restart
                                ),
                                label = "rotation"
                            )

                            Box(
                                modifier = Modifier
                                    .size(62.dp)
                                    .padding(4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .rotate(rotation),
                                    color = primaryTeal,
                                    trackColor = primaryTeal.copy(alpha = 0.15f),
                                    strokeWidth = 3.5.dp
                                )
                                Icon(
                                    imageVector = Icons.Default.Shield,
                                    contentDescription = null,
                                    tint = primaryTeal,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(16.dp))

                            Text(
                                text = title,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = textPrimary,
                                textAlign = TextAlign.Center
                            )

                            if (!description.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = description,
                                    fontSize = 13.5.sp,
                                    color = textSecondary,
                                    textAlign = TextAlign.Center,
                                    lineHeight = 20.sp
                                )
                            }

                            Spacer(modifier = Modifier.height(18.dp))

                            // Step Progress Pips
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                repeat(3) { index ->
                                    val isCurrent = (index + 1) == processingStep
                                    val isPassed = (index + 1) < processingStep
                                    Box(
                                        modifier = Modifier
                                            .height(8.dp)
                                            .width(if (isCurrent) 24.dp else 8.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(
                                                if (isCurrent || isPassed) primaryTeal
                                                else Color(0xFFCBD5E1)
                                            )
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(12.dp))

                        } else {
                            // ── Error / Info State ──
                            if (icon != null) {
                                Box(
                                    modifier = Modifier
                                        .size(60.dp)
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(iconBgColor),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        tint = iconColor,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.height(16.dp))
                            }

                            Text(
                                text = title,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = textPrimary,
                                textAlign = TextAlign.Center
                            )

                            if (!description.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = description,
                                    fontSize = 14.sp,
                                    color = textSecondary,
                                    textAlign = TextAlign.Center,
                                    lineHeight = 21.sp
                                )
                            }

                            // Optional Custom Content Slot (e.g., Format Guide)
                            if (content != null) {
                                Spacer(modifier = Modifier.height(16.dp))
                                content()
                            }

                            Spacer(modifier = Modifier.height(24.dp))

                            // Actions
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (primaryButtonText != null) {
                                    Surface(
                                        onClick = onPrimaryClick,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = metrics.buttonMinHeight)
                                            .shadow(8.dp, RoundedCornerShape(26.dp)),
                                        shape = RoundedCornerShape(26.dp),
                                        color = primaryTeal
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = metrics.buttonMinHeight)
                                                .background(
                                                    Brush.horizontalGradient(
                                                        colors = listOf(primaryTeal, Color(0xFF2B8EA6))
                                                    )
                                                )
                                                .padding(horizontal = 18.dp, vertical = 12.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = primaryButtonText,
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                                letterSpacing = 0.3.sp,
                                                textAlign = TextAlign.Center
                                            )
                                        }
                                    }
                                }

                                if (secondaryButtonText != null && onSecondaryClick != null) {
                                    Surface(
                                        onClick = onSecondaryClick,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = metrics.smallButtonMinHeight)
                                            .border(1.5.dp, borderLight, RoundedCornerShape(24.dp)),
                                        shape = RoundedCornerShape(24.dp),
                                        color = Color.Transparent
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = metrics.smallButtonMinHeight)
                                                .padding(horizontal = 18.dp, vertical = 12.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = secondaryButtonText,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = textPrimary,
                                                textAlign = TextAlign.Center
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Format Guide Content Box helper for invalid identifier formats.
 */
@Composable
fun IdentifierFormatGuideContent() {
    val borderLight = Color(0xFFE2E8F0)
    val textSecondary = Color(0xFF64748B)
    val primaryTeal = Color(0xFF1E758C)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFFF8FAFC))
            .border(1.dp, borderLight, RoundedCornerShape(16.dp))
            .padding(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FormatGuideRow(
                bulletColor = primaryTeal,
                label = "Mobile:",
                example = "10 to 12 digits (e.g. +91 98765 43210)"
            )
            FormatGuideRow(
                bulletColor = primaryTeal,
                label = "Email:",
                example = "Standard address (e.g. alice@lithoq.enclave)"
            )
            FormatGuideRow(
                bulletColor = primaryTeal,
                label = "Account ID:",
                example = "14 characters (e.g. B7KQ-9XP2-M84D)"
            )
        }
    }
}

@Composable
private fun FormatGuideRow(
    bulletColor: Color,
    label: String,
    example: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .padding(top = 6.dp)
                .size(6.dp)
                .clip(CircleShape)
                .background(bulletColor)
        )
        Text(
            text = "$label $example",
            fontSize = 12.5.sp,
            color = Color(0xFF64748B),
            lineHeight = 17.sp
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Previews for Android Studio Design Inspection
// ─────────────────────────────────────────────────────────────────────────────

@Preview(name = "1. Required Field Dialog", showBackground = true)
@Composable
fun PreviewRequiredFieldDialog() {
    BottomDialogModal(
        isOpen = true,
        onDismiss = {},
        title = "Required Field",
        description = "Please enter your Account ID, Mobile number, or Email to continue.",
        icon = Icons.Default.WarningAmber,
        iconColor = Color(0xFFD97706),
        iconBgColor = Color(0xFFFFFBEB),
        primaryButtonText = "Got it"
    )
}

@Preview(name = "2. Invalid Format Dialog with Guide", showBackground = true)
@Composable
fun PreviewInvalidFormatDialog() {
    BottomDialogModal(
        isOpen = true,
        onDismiss = {},
        title = "Invalid Format",
        description = "The identifier entered is not a recognized phone number, email, or Account ID.",
        icon = Icons.Default.ErrorOutline,
        primaryButtonText = "Fix Identifier",
        content = { IdentifierFormatGuideContent() }
    )
}

@Preview(name = "3. Account Not Registered (404)", showBackground = true)
@Composable
fun PreviewAccountNotRegisteredDialog() {
    BottomDialogModal(
        isOpen = true,
        onDismiss = {},
        title = "Account Not Registered",
        description = "No LITHOQ account found matching +91 99999 00000. Would you like to create a new sovereign account?",
        icon = Icons.Default.ErrorOutline,
        primaryButtonText = "Create New Account",
        secondaryButtonText = "Try Another Identifier",
        onSecondaryClick = {}
    )
}

@Preview(name = "4. Wrong Sovereign PIN Dialog", showBackground = true)
@Composable
fun PreviewWrongPinDialog() {
    BottomDialogModal(
        isOpen = true,
        onDismiss = {},
        title = "Incorrect Sovereign PIN",
        description = "The PIN entered is incorrect. You have 4 attempts remaining before temporary account lockout.",
        icon = Icons.Default.Lock,
        primaryButtonText = "Try Again"
    )
}

@Preview(name = "5. Wrong OTP Dialog", showBackground = true)
@Composable
fun PreviewWrongOtpDialog() {
    BottomDialogModal(
        isOpen = true,
        onDismiss = {},
        title = "Invalid Verification Code",
        description = "The 6-digit code you entered is incorrect. Please check your SMS or Email and enter the authentic code.",
        icon = Icons.Default.ErrorOutline,
        primaryButtonText = "Try Again",
        secondaryButtonText = "Resend New Code",
        onSecondaryClick = {}
    )
}

@Preview(name = "6. Expired OTP Dialog", showBackground = true)
@Composable
fun PreviewExpiredOtpDialog() {
    BottomDialogModal(
        isOpen = true,
        onDismiss = {},
        title = "Verification Code Expired",
        description = "For security, your 6-digit code has expired after 5 minutes. Would you like to dispatch a fresh verification code?",
        icon = Icons.Default.Refresh,
        iconColor = Color(0xFFD97706),
        iconBgColor = Color(0xFFFFFBEB),
        primaryButtonText = "Resend Fresh Code",
        secondaryButtonText = "Cancel",
        onSecondaryClick = {}
    )
}

@Preview(name = "7. Processing / Verifying Dialog", showBackground = true)
@Composable
fun PreviewProcessingDialog() {
    BottomDialogModal(
        isOpen = true,
        onDismiss = {},
        title = "Verifying Identifier...",
        description = "Querying sovereign directory and establishing secure connection",
        isProcessing = true,
        processingStep = 1
    )
}
