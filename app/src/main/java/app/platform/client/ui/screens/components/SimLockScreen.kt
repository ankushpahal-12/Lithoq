package app.platform.client.ui.screens.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SimCardAlert
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.security.sim.SimHardLockReason
import app.platform.client.core.security.sim.SimHardLockState
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.responsiveMaxWidth

/**
 * Pure-white privacy & SIM verification gate overlay shown while handling
 * phone permission requests or transitioning to sign-out on SIM removal/swap.
 */
@Composable
fun SimLockScreen(
    lockState: SimHardLockState,
    isBusy: Boolean,
    errorMessage: String?,
    onRecheckSimClick: () -> Unit,
    onGrantPermissionClick: () -> Unit,
    onLockAndLogoutClick: () -> Unit
) {
    // Prevent dismissing back to private chats while SIM gate is active
    BackHandler(enabled = true) {}

    val isPermission = lockState.reason == SimHardLockReason.PERMISSION_REQUIRED
    val isSwap = lockState.reason == SimHardLockReason.SIM_SWAP_DETECTED
    val primaryTeal = Color(0xFF1E758C)
    val surfaceMuted = Color(0xFFF4F6F8)
    val borderLight = Color(0xFFE2E8F0)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val dangerRed = Color(0xFFDC2626)
    val dangerSoft = Color(0xFFFEF2F2)
    val amberAccent = Color(0xFFD97706)
    val amberSoft = Color(0xFFFFFBEB)

    val badgeTint = if (isSwap) dangerRed else amberAccent
    val badgeBg = if (isSwap) dangerSoft else amberSoft

    val titleText = when (lockState.reason) {
        SimHardLockReason.PERMISSION_REQUIRED -> "Phone permission required"
        SimHardLockReason.SIM_EJECTED -> "Registered SIM missing"
        SimHardLockReason.SIM_SWAP_DETECTED -> "Different SIM detected"
    }

    val bodyText = when (lockState.reason) {
        SimHardLockReason.PERMISSION_REQUIRED ->
            "Lithoq needs Phone permissions to confirm your registered SIM card before opening chats."
        SimHardLockReason.SIM_EJECTED ->
            "Signing out safely because your registered SIM card was removed. Your local chat history remains saved on this phone."
        SimHardLockReason.SIM_SWAP_DETECTED ->
            "Signing out safely because a different SIM card is inserted. Insert your registered SIM to sign back in — local chats remain saved."
    }

    val detectedLabel = when (lockState.reason) {
        SimHardLockReason.PERMISSION_REQUIRED -> "Permission not granted"
        SimHardLockReason.SIM_EJECTED -> lockState.observedCarrier?.takeIf {
            it.isNotBlank() && !it.equals("SIM_ABSENT", ignoreCase = true)
        } ?: "No active SIM"
        SimHardLockReason.SIM_SWAP_DETECTED -> lockState.observedCarrier?.takeIf {
            it.isNotBlank()
        } ?: "Unregistered SIM"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
            .systemBarsPadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .responsiveMaxWidth(LithoqMetrics.maxFormWidth)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = LithoqMetrics.formPaddingH, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(badgeBg),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isPermission) Icons.Default.Security else Icons.Default.SimCardAlert,
                    contentDescription = titleText,
                    tint = badgeTint,
                    modifier = Modifier.size(34.dp)
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            Text(
                text = titleText,
                fontSize = LithoqMetrics.displaySp(23f),
                fontWeight = FontWeight.Bold,
                color = textPrimary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = bodyText,
                fontSize = 14.sp,
                color = textSecondary,
                textAlign = TextAlign.Center,
                lineHeight = 20.sp
            )

            Spacer(modifier = Modifier.height(22.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = surfaceMuted,
                border = BorderStroke(1.dp, borderLight)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Registered SIM", fontSize = 13.sp, color = textSecondary)
                        Text(
                            text = lockState.expectedCarrier?.takeIf { it.isNotBlank() } ?: "Registered carrier",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textPrimary
                        )
                    }
                    HorizontalDivider(color = borderLight)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Current status", fontSize = 13.sp, color = textSecondary)
                        Text(
                            text = detectedLabel,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = badgeTint
                        )
                    }
                }
            }

            if (errorMessage != null) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = errorMessage,
                    color = dangerRed,
                    fontSize = 12.5.sp,
                    textAlign = TextAlign.Center,
                    lineHeight = 17.sp
                )
            }

            Spacer(modifier = Modifier.height(24.dp))

            if (isPermission) {
                Button(
                    onClick = onGrantPermissionClick,
                    enabled = !isBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = LithoqMetrics.buttonMinHeight),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = primaryTeal,
                        contentColor = Color.White
                    )
                ) {
                    Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Grant permission", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedButton(
                    onClick = onRecheckSimClick,
                    enabled = !isBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = LithoqMetrics.buttonMinHeight),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = surfaceMuted,
                        contentColor = textPrimary
                    ),
                    border = BorderStroke(1.dp, borderLight)
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = primaryTeal,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Check again", fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(bottom = 16.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = primaryTeal,
                        strokeWidth = 2.dp
                    )
                    Text(
                        text = "Signing out securely...",
                        fontSize = 13.sp,
                        color = textSecondary
                    )
                }
            }

            OutlinedButton(
                onClick = onLockAndLogoutClick,
                enabled = !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = LithoqMetrics.buttonMinHeight),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = dangerSoft,
                    contentColor = dangerRed
                ),
                border = BorderStroke(1.dp, Color(0xFFFECACA))
            ) {
                Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isPermission) "Sign out" else "Sign out now",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
