package app.platform.client.ui.screens.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import androidx.compose.ui.draw.shadow
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.responsiveMaxWidth
/**
 * Sovereign Account Locked Screen / Modal.
 *
 * Triggered by:
 * 1. Redis Anti-Brute-Force Rate Limiting (5 failed PIN/OTP attempts -> 15 min lock).
 * 2. Emergency Panic Lockdown freeze.
 *
 * Displays a live countdown timer (MM:SS) and provides a direct path
 * to 24-Word Sovereign Recovery.
 */
@Composable
fun AccountLockedModal(
    initialRemainingSeconds: Long = 900L, // 15 minutes default
    onSovereignRecoveryClick: () -> Unit = {},
    onDismiss: () -> Unit = {}
) {
    var remainingSeconds by remember { mutableLongStateOf(initialRemainingSeconds) }

    // Live countdown ticker
    LaunchedEffect(remainingSeconds) {
        if (remainingSeconds > 0) {
            delay(1000L)
            remainingSeconds -= 1
        }
    }

    // Format remaining time as MM:SS
    val minutes = remainingSeconds / 60
    val seconds = remainingSeconds % 60
    val formattedTime = String.format("%02d:%02d", minutes, seconds)

    // Palette: Sovereign Amber / Warning Security Theme
    val bgObsidian = Color(0xFF0B0F19)
    val amberPrimary = Color(0xFFF59E0B)
    val amberGlow = Color(0x33F59E0B)
    val cardSurface = Color(0xFF131927)
    val pillBg = Color(0xFF221710)
    val pillBorder = Color(0xFF523218)
    val pillText = Color(0xFFFBBF24)
    val textPrimary = Color(0xFFFFFFFF)
    val textSecondary = Color(0xFF94A3B8)
    val footerText = Color(0xFF475569)
    val borderSubtle = Color(0xFF232D42)

    // Atmospheric Screen Gradient: Amber/Warning glow from above, decreasing to obsidian black at the bottom
    val bgScreenGradient = Brush.verticalGradient(
        colors = listOf(
            Color(0xFF2E1B0A), // Warm amber glow at the top
            Color(0xFF1E1308), // Decreasing down
            Color(0xFF130E07), // Transitioning
            Color(0xFF0B0F19)  // Deep obsidian black at the bottom
        )
    )

    // Button Gradient: Vibrant bright amber at the top, slightly decreasing towards the bottom
    val buttonGradient = Brush.verticalGradient(
        colors = listOf(
            Color(0xFFFBBF24), // Vibrant light amber
            Color(0xFFF59E0B), // Saturated gold
            Color(0xFFB45309)  // Deep rich bronze at the bottom
        )
    )

    // Pulsating aura animation for the glowing lock
    val infiniteTransition = rememberInfiniteTransition(label = "LockAura")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "PulseScale"
    )
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.60f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "PulseAlpha"
    )

    val metrics = LithoqMetrics

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(bgScreenGradient)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        val minContentHeight = maxHeight
        // Ambient amber radial halo
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .offset(y = (-90).dp)
                .size(metrics.haloSize)
                .scale(pulseScale)
                .background(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            amberPrimary.copy(alpha = pulseAlpha * 0.35f),
                            Color.Transparent
                        )
                    ),
                    shape = CircleShape
                )
        )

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
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Spacer(modifier = Modifier.height(8.dp))

                // Upper & Center Content
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier.padding(vertical = metrics.verticalSpacerSm)
                ) {
                // Status Pill Badge: "SECURITY LOCKOUT ACTIVE"
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(pillBg)
                        .border(1.dp, pillBorder, RoundedCornerShape(20.dp))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .background(amberPrimary, CircleShape)
                    )
                    Text(
                        text = "ACCOUNT TEMPORARILY LOCKED",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp,
                        color = pillText
                    )
                }

                Spacer(modifier = Modifier.height(metrics.verticalSpacerLg))

                // Hero Glowing Amber Lock Emblem
                val emblemOuter = if (metrics.isCompactHeight || metrics.isNarrow) 96.dp else 116.dp
                Box(
                    modifier = Modifier.size(emblemOuter),
                    contentAlignment = Alignment.Center
                ) {
                    // Outer diffuse glow ring
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .scale(pulseScale)
                            .background(amberGlow, CircleShape)
                            .border(1.dp, amberPrimary.copy(alpha = 0.35f), CircleShape)
                    )

                    // Core dark emblem container
                    Box(
                        modifier = Modifier
                            .size(emblemOuter * 0.71f)
                            .clip(CircleShape)
                            .background(Color(0xFF1C1813))
                            .border(1.5.dp, amberPrimary, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Account Locked",
                            tint = amberPrimary,
                            modifier = Modifier.size(emblemOuter * 0.34f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(metrics.verticalSpacerLg))

                // Headline
                Text(
                    text = "Security Cooldown Active",
                    fontSize = metrics.displaySp(23f),
                    fontWeight = FontWeight.Bold,
                    color = textPrimary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(10.dp))

                // Concise Threat Explanation
                Text(
                    text = "Multiple failed Sovereign PIN or authentication attempts detected. To defend against automated brute-force attacks, authentication inputs are frozen.",
                    fontSize = 13.sp,
                    color = textSecondary,
                    textAlign = TextAlign.Center,
                    lineHeight = 20.sp
                )

                Spacer(modifier = Modifier.height(metrics.verticalSpacerLg))

                // Countdown Timer Display Card
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = cardSurface,
                    border = androidx.compose.foundation.BorderStroke(1.dp, borderSubtle)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp, horizontal = metrics.cardPadding),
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
                                tint = amberPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "COOLDOWN TIMER",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = textSecondary,
                                letterSpacing = 1.sp
                            )
                        }

                        Text(
                            text = formattedTime,
                            fontSize = metrics.clampedSp(38f, maxFontScale = 1.15f),
                            fontWeight = FontWeight.Black,
                            fontFamily = FontFamily.Monospace,
                            color = if (remainingSeconds > 0) amberPrimary else Color(0xFF10B981),
                            letterSpacing = 2.sp,
                            maxLines = 1
                        )

                        Text(
                            text = if (remainingSeconds > 0) "Inputs unlock automatically when timer reaches zero" else "Cooldown complete. You may retry now.",
                            fontSize = 11.sp,
                            color = textSecondary,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            // Bottom Actions Section
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = metrics.sectionSpacing),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Primary Rounded Gradient Amber Button (Decreasing from top to bottom)
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .shadow(12.dp, RoundedCornerShape(26.dp), spotColor = amberPrimary)
                        .clip(RoundedCornerShape(26.dp))
                        .clickable { onSovereignRecoveryClick() },
                    shape = RoundedCornerShape(26.dp),
                    color = Color.Transparent,
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFFDE68A).copy(alpha = 0.4f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 52.dp)
                            .background(buttonGradient)
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = Color(0xFF0F172A)
                            )
                            Text(
                                text = "Unlock with 24-Word Seed",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF0F172A),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                // Secondary Dismiss / Back to Safe Login
                Text(
                    text = "Close & Wait for Cooldown",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = textSecondary,
                    modifier = Modifier
                        .clickable { onDismiss() }
                        .padding(vertical = 4.dp)
                )

                // Footer Security Mark
                Text(
                    text = "Lithoq Anti-Brute-Force Shield • RFC 9449 Enclave",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = footerText,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(4.dp))
            }
            }
        }
    }
}

// =============================================================================
// Jetpack Compose Previews for Android Studio Design / Split View
// =============================================================================

@Preview(name = "Account Locked - 15m Active", showSystemUi = true)
@Composable
fun AccountLockedModalPreview() {
    AccountLockedModal(
        initialRemainingSeconds = 899L,
        onSovereignRecoveryClick = {},
        onDismiss = {}
    )
}

@Preview(name = "Account Locked - Cooldown Complete", showSystemUi = true)
@Composable
fun AccountLockedModalExpiredPreview() {
    AccountLockedModal(
        initialRemainingSeconds = 0L,
        onSovereignRecoveryClick = {},
        onDismiss = {}
    )
}
