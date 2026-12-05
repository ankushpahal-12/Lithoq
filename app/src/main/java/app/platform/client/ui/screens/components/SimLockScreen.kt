package app.platform.client.ui.screens.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.SimCardAlert
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.security.sim.SimHardLockReason
import app.platform.client.core.security.sim.SimHardLockState
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.responsiveMaxWidth

/**
 * Full-Screen Hardware/Carrier SIM-Binding Hard Lock Screen (Google Pay / Paytm pattern).
 *
 * Completely halts all app navigation & chat access whenever the bound SIM is ejected,
 * swapped for another SIM, or READ_PHONE_STATE permission is revoked after binding.
 */
@Composable
fun SimLockScreen(
    lockState: SimHardLockState,
    isBusy: Boolean,
    pinInput: String,
    isPinVisible: Boolean,
    errorMessage: String?,
    onPinChange: (String) -> Unit,
    onTogglePinVisibility: () -> Unit,
    onRecheckSimClick: () -> Unit,
    onGrantPermissionClick: () -> Unit,
    onAuthorizeNewSimClick: () -> Unit,
    onLockAndLogoutClick: () -> Unit
) {
    // Hard lock: prevent dismissing with system Back gesture
    BackHandler(enabled = true) {}

    val isSwap = lockState.reason == SimHardLockReason.SIM_SWAP_DETECTED
    val isPermission = lockState.reason == SimHardLockReason.PERMISSION_REQUIRED
    val accentColor = if (isSwap) Color(0xFFDC2626) else Color(0xFFF59E0B)
    val accentBg = if (isSwap) Color(0xFF281016) else Color(0xFF2B1C0B)
    val accentBorder = if (isSwap) Color(0xFF5B1B25) else Color(0xFF5C3A16)
    val pillTextColor = if (isSwap) Color(0xFFF87171) else Color(0xFFFBBF24)
    val textPrimary = Color.White
    val textSecondary = Color(0xFF94A3B8)
    val surfaceCard = Color(0xFF131927)
    val borderSubtle = Color(0xFF232D42)
    val primaryTeal = Color(0xFF1E758C)

    var showRebindForm by remember(lockState.reason) {
        mutableStateOf(isSwap)
    }

    val bgScreenGradient = Brush.verticalGradient(
        colors = listOf(
            if (isSwap) Color(0xFF340D15) else Color(0xFF2E1B0A),
            if (isSwap) Color(0xFF1E080E) else Color(0xFF1C1208),
            Color(0xFF0B0F19)
        )
    )

    val infiniteTransition = rememberInfiniteTransition(label = "SimLockGlow")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "SimPulseScale"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgScreenGradient)
            .systemBarsPadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .responsiveMaxWidth(LithoqMetrics.maxSheetWidth)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(104.dp)
                    .scale(pulseScale)
                    .clip(CircleShape)
                    .background(accentColor.copy(alpha = 0.16f))
                    .border(1.5.dp, accentColor.copy(alpha = 0.45f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isPermission) Icons.Default.Security else Icons.Default.SimCardAlert,
                    contentDescription = "SIM Lock",
                    tint = pillTextColor,
                    modifier = Modifier.size(48.dp)
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = accentBg,
                border = BorderStroke(1.dp, accentBorder)
            ) {
                Text(
                    text = when (lockState.reason) {
                        SimHardLockReason.SIM_EJECTED -> "SIM EJECTED • APP PAUSED"
                        SimHardLockReason.SIM_SWAP_DETECTED -> "SIM MISMATCH • ACCESS BLOCKED"
                        SimHardLockReason.PERMISSION_REQUIRED -> "PHONE PERMISSION REQUIRED"
                    },
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    color = pillTextColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = lockState.title,
                fontSize = 22.sp,
                fontWeight = FontWeight.ExtraBold,
                color = textPrimary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = lockState.message,
                fontSize = 14.sp,
                color = textSecondary,
                textAlign = TextAlign.Center,
                lineHeight = 20.sp
            )

            Spacer(modifier = Modifier.height(20.dp))

            // Hardware Carrier Diagnostic Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = surfaceCard,
                border = BorderStroke(1.dp, borderSubtle)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Registered SIM", fontSize = 12.sp, color = textSecondary)
                        Text(
                            text = lockState.expectedCarrier ?: "Bound SIM",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textPrimary
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Detected Slot Status", fontSize = 12.sp, color = textSecondary)
                        Text(
                            text = lockState.observedCarrier ?: "No Active SIM",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = pillTextColor
                        )
                    }
                    if (!lockState.boundHashPrefix.isNullOrBlank() || !lockState.observedHashPrefix.isNullOrBlank()) {
                        HorizontalDivider(color = borderSubtle)
                        Text(
                            text = "Bound SHA-256: ${lockState.boundHashPrefix ?: "-"}  |  Slot: ${lockState.observedHashPrefix ?: "Absent"}",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = textSecondary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            if (isPermission) {
                Button(
                    onClick = onGrantPermissionClick,
                    enabled = !isBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = LithoqMetrics.buttonMinHeight),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                ) {
                    Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Grant Phone Permission", color = Color.White, fontWeight = FontWeight.Bold)
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            Button(
                onClick = onRecheckSimClick,
                enabled = !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = LithoqMetrics.buttonMinHeight),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
            ) {
                if (isBusy && !showRebindForm) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = Color.White,
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Re-Check SIM Card", color = Color.White, fontWeight = FontWeight.Bold)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (!showRebindForm) {
                TextButton(onClick = { showRebindForm = true }) {
                    Text(
                        text = "Switched SIM permanently? Authorize with Sovereign PIN",
                        color = Color(0xFF7DD3FC),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            } else {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = surfaceCard,
                    border = BorderStroke(1.dp, borderSubtle)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.SimCard, contentDescription = null, tint = Color(0xFF7DD3FC), modifier = Modifier.size(18.dp))
                            Text(
                                text = "Authorize Replacement SIM",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = textPrimary
                            )
                        }
                        Text(
                            text = "Insert your new active SIM card and enter your 8-digit Sovereign PIN to transfer binding to it.",
                            fontSize = 12.sp,
                            color = textSecondary,
                            lineHeight = 16.sp
                        )
                        OutlinedTextField(
                            value = pinInput,
                            onValueChange = { onPinChange(it.filter { ch -> ch.isDigit() }.take(12)) },
                            label = { Text("8-Digit Sovereign PIN") },
                            singleLine = true,
                            visualTransformation = if (isPinVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            trailingIcon = {
                                IconButton(onClick = onTogglePinVisibility) {
                                    Icon(
                                        imageVector = if (isPinVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = "Toggle PIN visibility",
                                        tint = textSecondary
                                    )
                                }
                            },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Color(0xFF38BDF8),
                                unfocusedBorderColor = borderSubtle,
                                focusedTextColor = textPrimary,
                                unfocusedTextColor = textPrimary,
                                focusedLabelColor = Color(0xFF7DD3FC),
                                unfocusedLabelColor = textSecondary,
                                cursorColor = Color(0xFF38BDF8)
                            ),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        )
                        errorMessage?.let { err ->
                            Text(
                                text = err,
                                color = Color(0xFFF87171),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Button(
                            onClick = onAuthorizeNewSimClick,
                            enabled = !isBusy && pinInput.length >= 6,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = LithoqMetrics.buttonMinHeight),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7))
                        ) {
                            if (isBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = Color.White,
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Text("Authorize Inserted SIM", color = Color.White, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            if (errorMessage != null && !showRebindForm) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = errorMessage,
                    color = Color(0xFFF87171),
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            OutlinedButton(
                onClick = onLockAndLogoutClick,
                enabled = !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = LithoqMetrics.buttonMinHeight),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, accentBorder),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFF87171))
            ) {
                Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Emergency Lock & Log Out", fontWeight = FontWeight.Bold)
            }
        }
    }
}
