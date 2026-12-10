package app.platform.client.ui.screens.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.responsiveMaxWidth
import kotlinx.coroutines.delay

/**
 * Pure-white temporary cooldown screen triggered after repeated failed authentication attempts.
 */
@Composable
fun AccountLockedModal(
    initialRemainingSeconds: Long = 900L,
    onSovereignRecoveryClick: () -> Unit = {},
    onDismiss: () -> Unit = {}
) {
    var remainingSeconds by remember(initialRemainingSeconds) { mutableLongStateOf(initialRemainingSeconds) }

    LaunchedEffect(remainingSeconds) {
        if (remainingSeconds > 0) {
            delay(1000L)
            remainingSeconds -= 1
        }
    }

    val minutes = remainingSeconds / 60
    val seconds = remainingSeconds % 60
    val formattedTime = String.format("%02d:%02d", minutes, seconds)

    val primaryTeal = Color(0xFF1E758C)
    val surfaceMuted = Color(0xFFF4F6F8)
    val borderLight = Color(0xFFE2E8F0)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val amberAccent = Color(0xFFD97706)
    val amberSoft = Color(0xFFFFFBEB)
    val emeraldAccent = Color(0xFF059669)

    val metrics = LithoqMetrics

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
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
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(amberSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "Temporarily locked",
                        tint = amberAccent,
                        modifier = Modifier.size(34.dp)
                    )
                }

                Spacer(modifier = Modifier.height(22.dp))

                Text(
                    text = "Too many failed attempts",
                    fontSize = metrics.displaySp(23f),
                    fontWeight = FontWeight.Bold,
                    color = textPrimary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = "Sign-ins are paused temporarily to protect your account. Wait for the timer below, or recover access using your 24-word phrase.",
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp, horizontal = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.HourglassTop,
                                contentDescription = null,
                                tint = amberAccent,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Try again in",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = textSecondary
                            )
                        }

                        Text(
                            text = formattedTime,
                            fontSize = metrics.clampedSp(34f, maxFontScale = 1.15f),
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = if (remainingSeconds > 0) amberAccent else emeraldAccent,
                            letterSpacing = 2.sp,
                            maxLines = 1
                        )

                        Text(
                            text = if (remainingSeconds > 0) {
                                "Unlocks automatically when the countdown ends"
                            } else {
                                "Cooldown complete. You can sign in again."
                            },
                            fontSize = 12.sp,
                            color = textSecondary,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                Button(
                    onClick = onSovereignRecoveryClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = metrics.buttonMinHeight),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = primaryTeal,
                        contentColor = Color.White
                    )
                ) {
                    Text(
                        text = "Recover with 24 words",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = metrics.buttonMinHeight),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = surfaceMuted,
                        contentColor = textPrimary
                    ),
                    border = BorderStroke(1.dp, borderLight)
                ) {
                    Text(
                        text = if (remainingSeconds > 0) "Close" else "Try again",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = textPrimary
                    )
                }
            }
        }
    }
}

@Preview(name = "Account Locked - Active", showSystemUi = true)
@Composable
fun AccountLockedModalPreview() {
    AccountLockedModal(initialRemainingSeconds = 899L)
}

@Preview(name = "Account Locked - Ready", showSystemUi = true)
@Composable
fun AccountLockedModalExpiredPreview() {
    AccountLockedModal(initialRemainingSeconds = 0L)
}
