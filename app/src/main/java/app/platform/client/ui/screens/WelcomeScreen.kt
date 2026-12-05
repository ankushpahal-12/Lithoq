package app.platform.client.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LockReset
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.network.NetworkModule
import app.platform.client.ui.screens.components.DebugServerEndpointDialog
import app.platform.client.ui.screens.components.DevServerEndpointHelper
import app.platform.client.ui.screens.emergency.EmergencyPanicLockScreen
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.responsiveMaxWidth

@Composable
fun WelcomeScreen(
    onLoginClick: () -> Unit = {},
    onRegisterClick: () -> Unit = {},
    onRestoreClick: () -> Unit = {}
) {
    // Palette: Light Theme
    val bgCream = Color(0xFFF8F6F1)
    val cardWhite = Color(0xFFFFFFFF)
    val primaryTeal = Color(0xFF1E758C)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val borderLight = Color(0xFFE8E5DF)

    val context = LocalContext.current
    var isEmergencyOpen by remember { mutableStateOf(false) }
    var isServerDialogOpen by remember { mutableStateOf(false) }
    var activeIdentityUrl by remember { mutableStateOf(NetworkModule.baseUrl) }
    var activeMessagingUrl by remember { mutableStateOf(NetworkModule.messagingBaseUrl) }
    var activeFileUrl by remember { mutableStateOf(NetworkModule.fileBaseUrl) }

    LaunchedEffect(Unit) {
        activeIdentityUrl = NetworkModule.baseUrl
        activeMessagingUrl = NetworkModule.messagingBaseUrl
        activeFileUrl = NetworkModule.fileBaseUrl
    }

    val metrics = LithoqMetrics

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(bgCream)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        val minContentHeight = maxHeight
        // Scroll-safe responsive container so branding and bottom CTAs never collide on short or narrow screens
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
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (NetworkEnvironmentConfig.isDebugBuild) {
                        val hostLabel = DevServerEndpointHelper.formatCompactEndpointSummary(
                            identityUrl = activeIdentityUrl,
                            messagingUrl = activeMessagingUrl,
                            fileUrl = activeFileUrl
                        )
                        Surface(
                            onClick = {
                                activeIdentityUrl = NetworkModule.baseUrl
                                activeMessagingUrl = NetworkModule.messagingBaseUrl
                                activeFileUrl = NetworkModule.fileBaseUrl
                                isServerDialogOpen = true
                            },
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .heightIn(min = 38.dp),
                            shape = RoundedCornerShape(19.dp),
                            color = cardWhite,
                            shadowElevation = 2.dp,
                            border = BorderStroke(1.2.dp, borderLight)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Dns,
                                    contentDescription = "Server URL",
                                    tint = primaryTeal,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = hostLabel,
                                    color = textPrimary,
                                    fontSize = 11.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                    } else {
                        Spacer(modifier = Modifier.width(1.dp))
                    }

                    // Top-Right Emergency 'i' Button
                    IconButton(
                        onClick = { isEmergencyOpen = true },
                        modifier = Modifier
                            .size(38.dp)
                            .shadow(2.dp, CircleShape)
                            .clip(CircleShape)
                            .background(cardWhite)
                            .border(1.2.dp, borderLight, CircleShape)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = "Emergency Defenses",
                            tint = Color(0xFFDC2626),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.weight(1f).heightIn(min = metrics.verticalSpacerSm))

                // Center Branding
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(if (metrics.isCompactHeight) 10.dp else 16.dp)
                ) {
                    // App Icon Circle
                    val badgeSize = metrics.heroBadgeSize
                    Box(
                        modifier = Modifier
                            .size(badgeSize)
                            .shadow(12.dp, CircleShape)
                            .clip(CircleShape)
                            .background(
                                brush = Brush.linearGradient(
                                    colors = listOf(
                                        Color(0xFF1E758C),
                                        Color(0xFF38BDF8)
                                    )
                                )
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(badgeSize * 0.52f)
                        )
                    }

                    Spacer(modifier = Modifier.height(2.dp))

                    // App Name
                    Text(
                        text = "LITHOQ",
                        fontSize = metrics.clampedSp(28f),
                        fontWeight = FontWeight.Black,
                        letterSpacing = 4.sp,
                        color = textPrimary,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1
                    )

                    // Friendly Human Subtitle (Zero Jargon)
                    Text(
                        text = "Simple, private messaging",
                        fontSize = 15.sp,
                        color = textSecondary,
                        textAlign = TextAlign.Center
                    )
                }

                Spacer(modifier = Modifier.weight(1f).heightIn(min = metrics.verticalSpacerLg))

                // Bottom Actions (Floating Action Buttons)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = if (metrics.isCompactHeight) 8.dp else 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Button 1: Log In (Primary Floating Pill for Existing Users)
                    Surface(
                        onClick = { onLoginClick() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = metrics.buttonMinHeight)
                            .shadow(8.dp, RoundedCornerShape(32.dp)),
                        shape = RoundedCornerShape(32.dp),
                        color = primaryTeal
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = metrics.buttonMinHeight)
                                .background(
                                    brush = Brush.horizontalGradient(
                                        colors = listOf(
                                            Color(0xFF1E758C),
                                            Color(0xFF2B8EA6)
                                        )
                                    )
                                )
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "Log In",
                                    color = Color.White,
                                    fontSize = 15.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.5.sp
                                )
                                Icon(
                                    imageVector = Icons.Default.ArrowForward,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }

                    // Button 2: Register Your Account (Outlined White Framed Pill)
                    Surface(
                        onClick = { onRegisterClick() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = metrics.buttonMinHeight)
                            .border(1.2.dp, borderLight, RoundedCornerShape(32.dp)),
                        shape = RoundedCornerShape(32.dp),
                        color = cardWhite
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = metrics.buttonMinHeight)
                                .padding(horizontal = 20.dp, vertical = 13.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Register Your Account",
                                color = textPrimary,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.3.sp,
                                textAlign = TextAlign.Center
                            )
                        }
                    }

                    // Button 3: Restore Your Account (Text link)
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onRestoreClick() }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.LockReset,
                            contentDescription = null,
                            tint = textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Restore Sovereign Account",
                            color = textSecondary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        // Emergency Panic Lock Screen (slides in edge-to-edge from right to left)
        EmergencyPanicLockScreen(
            isOpen = isEmergencyOpen,
            onBackClick = { isEmergencyOpen = false }
        )

        if (NetworkEnvironmentConfig.isDebugBuild && isServerDialogOpen) {
            DebugServerEndpointDialog(
                isOpen = true,
                initialIdentityUrl = activeIdentityUrl,
                initialMessagingUrl = activeMessagingUrl,
                initialFileUrl = activeFileUrl,
                primaryTeal = primaryTeal,
                textSecondary = textSecondary,
                onDismiss = { isServerDialogOpen = false },
                onSave = { newIdentity, newMessaging, newFile ->
                    NetworkModule.setServerUrls(context, newIdentity, newMessaging, newFile)
                    activeIdentityUrl = NetworkModule.baseUrl
                    activeMessagingUrl = NetworkModule.messagingBaseUrl
                    activeFileUrl = NetworkModule.fileBaseUrl
                    isServerDialogOpen = false
                    Toast.makeText(
                        context,
                        "Servers set (:8081 / :8082 / :8083)",
                        Toast.LENGTH_SHORT
                    ).show()
                },
                onReset = {
                    NetworkModule.resetServerUrlsToDefault(context)
                    activeIdentityUrl = NetworkModule.baseUrl
                    activeMessagingUrl = NetworkModule.messagingBaseUrl
                    activeFileUrl = NetworkModule.fileBaseUrl
                    isServerDialogOpen = false
                    Toast.makeText(
                        context,
                        "Reset to $activeIdentityUrl",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            )
        }
    }
}
