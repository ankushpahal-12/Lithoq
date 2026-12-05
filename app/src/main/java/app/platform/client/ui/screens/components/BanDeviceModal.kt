package app.platform.client.ui.screens.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.responsiveMaxWidth

/**
 * Sovereign Full-Screen Device Banned / Hardware Tombstone Screen.
 *
 * Activated when identity-service returns HTTP 403 HARDWARE_PERMANENTLY_REVOKED.
 * 1. Blocks all system Back gestures (no app navigation permitted).
 * 2. Informs the user that hardware has been untrusted by sovereign protocol.
 * 3. Confirms local database and cryptographic keys have been purged.
 * 4. Provides a single clear "Exit Application" action.
 */
@Composable
fun BanDeviceModal(
    onExitApp: () -> Unit,
    onContactSupport: () -> Unit = {}
) {
    // Intercept and permanently block system Back navigation
    BackHandler(enabled = true) {
        // Intentionally no-op: device is permanently tombstoned
    }

    // Palette: Sovereign Threat Theme
    val bgObsidian = Color(0xFF0B0F19)
    val crimsonPrimary = Color(0xFFDC2626)
    val crimsonGlow = Color(0x33DC2626)
    val pillBg = Color(0xFF1E1217)
    val pillBorder = Color(0xFF4C151E)
    val pillText = Color(0xFFF87171)
    val textPrimary = Color(0xFFFFFFFF)
    val textSecondary = Color(0xFF94A3B8)
    val footerText = Color(0xFF475569)

    // Atmospheric Screen Gradient: Rich crimson from above, smoothly decreasing to obsidian black at the bottom
    val bgScreenGradient = Brush.verticalGradient(
        colors = listOf(
            Color(0xFF380C14), // Deep rich crimson at the top
            Color(0xFF24080F), // Softly decreasing red
            Color(0xFF14080D), // Transitioning
            Color(0xFF0B0F19)  // Deep obsidian black at the bottom
        )
    )

    // Button Gradient: Vibrant intense red at the top, slightly decreasing/darkening towards the bottom
    val buttonGradient = Brush.verticalGradient(
        colors = listOf(
            Color(0xFFEF4444), // Vibrant light red from above
            Color(0xFFDC2626), // Saturated crimson in the middle
            Color(0xFF881318)  // Decreasing to deep dark red at the bottom
        )
    )

    // Pulsating aura animation for the glowing shield
    val infiniteTransition = rememberInfiniteTransition(label = "TombstoneGlow")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "PulseScale"
    )
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.65f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = FastOutSlowInEasing),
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
        // Ambient crimson radial halo in center-upper area
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .offset(y = (-80).dp)
                .size(metrics.haloSize)
                .scale(pulseScale)
                .background(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            crimsonPrimary.copy(alpha = pulseAlpha * 0.35f),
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
                // Status Pill Badge: "ACCESS TERMINATED"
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
                            .background(Color(0xFFEF4444), CircleShape)
                    )
                    Text(
                        text = "ACCESS TERMINATED",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.3.sp,
                        color = pillText
                    )
                }

                Spacer(modifier = Modifier.height(metrics.verticalSpacerLg))

                // Hero Glowing Crimson Shield Emblem
                val emblemOuter = if (metrics.isCompactHeight || metrics.isNarrow) 98.dp else 120.dp
                Box(
                    modifier = Modifier.size(emblemOuter),
                    contentAlignment = Alignment.Center
                ) {
                    // Outer diffuse glow ring
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .scale(pulseScale)
                            .background(crimsonGlow, CircleShape)
                            .border(1.dp, crimsonPrimary.copy(alpha = 0.3f), CircleShape)
                    )

                    // Core dark emblem container
                    Box(
                        modifier = Modifier
                            .size(emblemOuter * 0.72f)
                            .clip(CircleShape)
                            .background(Color(0xFF161014))
                            .border(1.5.dp, crimsonPrimary, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = "Revoked Shield",
                                tint = crimsonPrimary,
                                modifier = Modifier.size(emblemOuter * 0.38f)
                            )
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = "Locked",
                                tint = Color.White,
                                modifier = Modifier.size(emblemOuter * 0.17f)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(metrics.verticalSpacerLg))

                // Primary Headline
                Text(
                    text = "Device Permanently Banned",
                    fontSize = metrics.displaySp(24f),
                    fontWeight = FontWeight.Bold,
                    color = textPrimary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(14.dp))

                // Clean Description Text
                Text(
                    text = "This device has been permanently restricted from accessing the Lithoq network by sovereign security protocol. All local encryption keys, active sessions, and sensitive vaults have been wiped from this phone.",
                    fontSize = 14.sp,
                    color = textSecondary,
                    textAlign = TextAlign.Center,
                    lineHeight = 22.sp
                )
            }

            // Bottom Actions Section
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = metrics.sectionSpacing),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Primary Rounded Gradient Crimson Button (Red decreasing from top to bottom)
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .shadow(12.dp, RoundedCornerShape(26.dp), spotColor = crimsonPrimary)
                        .clip(RoundedCornerShape(26.dp))
                        .clickable { onExitApp() },
                    shape = RoundedCornerShape(26.dp),
                    color = Color.Transparent,
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFF87171).copy(alpha = 0.35f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 52.dp)
                            .background(buttonGradient)
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Exit Application",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            letterSpacing = 0.4.sp
                        )
                    }
                }

                // Secondary Subtle Support Link
                Text(
                    text = "Contact Support & Verification",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = textSecondary,
                    modifier = Modifier
                        .clickable { onContactSupport() }
                        .padding(vertical = 4.dp)
                )

                // Footer Security Mark
                Text(
                    text = "Lithoq Zero-Trust Enclave",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = footerText
                )

                Spacer(modifier = Modifier.height(4.dp))
            }
            }
        }
    }
}

// =============================================================================
// Jetpack Compose Preview for Android Studio Design / Split View
// =============================================================================

@Preview(name = "Ban Device Tombstone Screen", showSystemUi = true)
@Composable
fun BanDeviceModalPreview() {
    BanDeviceModal(
        onExitApp = {},
        onContactSupport = {}
    )
}
