package app.platform.client.ui.screens

import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockReset
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.R
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.network.NetworkModule
import app.platform.client.ui.screens.components.DebugServerEndpointDialog
import app.platform.client.ui.screens.components.DevServerEndpointHelper
import app.platform.client.ui.screens.emergency.EmergencyPanicLockScreen
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqResponsiveMetrics
import app.platform.client.ui.theme.responsiveMaxWidth
import kotlin.math.absoluteValue

private object WelcomePalette {
    val BgScreen = Color.White
    val SurfaceMuted = Color(0xFFF4F6F8)
    val BorderLight = Color(0xFFE2E8F0)
    val PrimaryTeal = Color(0xFF1E758C)
    val PrimaryTealLight = Color(0xFF2992AC)
    val TextPrimary = Color(0xFF0F172A)
    val TextSecondary = Color(0xFF64748B)
    val TextMuted = Color(0xFF94A3B8)
    val QuietPillText = Color(0xFF475569)
    val DotInactive = Color(0xFFCBD5E1)
    val DangerRed = Color(0xFFDC2626)
}

@Immutable
private data class WelcomeSlideSpec(
    @param:DrawableRes val illustrationRes: Int,
    val contentDescription: String,
    val title: String,
    val subtitle: String
)

private val WELCOME_SLIDES = listOf(
    WelcomeSlideSpec(
        illustrationRes = R.drawable.welcome_slide_1,
        contentDescription = "Private encrypted message bubbles",
        title = "Talk freely, stay private",
        subtitle = "Simple messaging that stays strictly between you and the people you trust."
    ),
    WelcomeSlideSpec(
        illustrationRes = R.drawable.welcome_slide_2,
        contentDescription = "Clear voice and video calls",
        title = "Clear voice and video calls",
        subtitle = "Message one-to-one or catch up on clear calls without clutter or distractions."
    ),
    WelcomeSlideSpec(
        illustrationRes = R.drawable.welcome_slide_3,
        contentDescription = "Your space and device protection",
        title = "Your space, your control",
        subtitle = "No ads, no noise, and only you decide how your account stays protected."
    )
)

// Preserves the current slide across Welcome -> Login/Signup -> Back transitions within the session.
private var lastWelcomeSlideIndex: Int = 0

/**
 * Pure hand-swipe 3-slide Welcome onboarding screen with progressive CTA reveal on the final slide.
 */
@Composable
fun WelcomeScreen(
    onLoginClick: () -> Unit = {},
    onRegisterClick: () -> Unit = {},
    onRestoreClick: () -> Unit = {}
) {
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

    val pagerState = rememberPagerState(
        initialPage = lastWelcomeSlideIndex.coerceIn(0, WELCOME_SLIDES.lastIndex),
        pageCount = { WELCOME_SLIDES.size }
    )

    LaunchedEffect(pagerState.currentPage) {
        lastWelcomeSlideIndex = pagerState.currentPage
    }

    val metrics = LithoqMetrics

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(WelcomePalette.BgScreen)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        val availableHeight = maxHeight
        val artHeight = (availableHeight * 0.34f).coerceIn(180.dp, 268.dp)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = metrics.formPaddingH, vertical = metrics.verticalSpacerSm),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier
                    .responsiveMaxWidth(metrics.maxFormWidth)
                    .fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                WelcomeTopBar(
                    isDebugBuild = NetworkEnvironmentConfig.isDebugBuild,
                    activeIdentityUrl = activeIdentityUrl,
                    activeMessagingUrl = activeMessagingUrl,
                    activeFileUrl = activeFileUrl,
                    onOpenServerDialog = {
                        activeIdentityUrl = NetworkModule.baseUrl
                        activeMessagingUrl = NetworkModule.messagingBaseUrl
                        activeFileUrl = NetworkModule.fileBaseUrl
                        isServerDialogOpen = true
                    },
                    onOpenEmergency = { isEmergencyOpen = true }
                )

                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    beyondViewportPageCount = 1
                ) { page ->
                    val pageOffset = ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction)
                        .absoluteValue
                        .coerceIn(0f, 1f)

                    WelcomeSlidePage(
                        slide = WELCOME_SLIDES[page],
                        artHeight = artHeight,
                        pageOffset = pageOffset,
                        metrics = metrics
                    )
                }

                WelcomePagerDots(
                    pageCount = WELCOME_SLIDES.size,
                    currentPage = pagerState.currentPage,
                    modifier = Modifier.padding(top = 4.dp, bottom = if (metrics.isCompactHeight) 8.dp else 12.dp)
                )

                WelcomeBottomDock(
                    isFinalSlide = pagerState.currentPage == WELCOME_SLIDES.lastIndex,
                    metrics = metrics,
                    onRegisterClick = onRegisterClick,
                    onLoginClick = onLoginClick,
                    onRestoreClick = onRestoreClick
                )
            }
        }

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
                primaryTeal = WelcomePalette.PrimaryTeal,
                textSecondary = WelcomePalette.TextSecondary,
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

@Composable
private fun WelcomeTopBar(
    isDebugBuild: Boolean,
    activeIdentityUrl: String,
    activeMessagingUrl: String,
    activeFileUrl: String,
    onOpenServerDialog: () -> Unit,
    onOpenEmergency: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f, fill = false),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            LithoqBrandMark(size = 28.dp)
            if (isDebugBuild) {
                val hostLabel = DevServerEndpointHelper.formatCompactEndpointSummary(
                    identityUrl = activeIdentityUrl,
                    messagingUrl = activeMessagingUrl,
                    fileUrl = activeFileUrl
                )
                Surface(
                    onClick = onOpenServerDialog,
                    modifier = Modifier.heightIn(min = 34.dp),
                    shape = RoundedCornerShape(17.dp),
                    color = WelcomePalette.SurfaceMuted,
                    border = BorderStroke(1.dp, WelcomePalette.BorderLight)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Dns,
                            contentDescription = "Server URL",
                            tint = WelcomePalette.PrimaryTeal,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = hostLabel,
                            color = WelcomePalette.TextPrimary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            } else {
                Text(
                    text = "Lithoq",
                    color = WelcomePalette.TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp,
                    maxLines = 1
                )
            }
        }

        Spacer(modifier = Modifier.width(10.dp))

        Surface(
            onClick = onOpenEmergency,
            modifier = Modifier.heightIn(min = 34.dp),
            shape = RoundedCornerShape(17.dp),
            color = WelcomePalette.SurfaceMuted,
            border = BorderStroke(1.dp, WelcomePalette.BorderLight)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = "Emergency lock",
                    tint = WelcomePalette.DangerRed,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = "Emergency lock",
                    color = WelcomePalette.QuietPillText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun LithoqBrandMark(size: Dp) {
    Canvas(modifier = Modifier.size(size)) {
        val s = this.size.minDimension / 108f
        drawRoundRect(
            brush = Brush.linearGradient(
                colors = listOf(WelcomePalette.PrimaryTealLight, WelcomePalette.PrimaryTeal),
                start = Offset(20f * s, 20f * s),
                end = Offset(88f * s, 88f * s)
            ),
            topLeft = Offset(6f * s, 6f * s),
            size = androidx.compose.ui.geometry.Size(96f * s, 96f * s),
            cornerRadius = CornerRadius(26f * s, 26f * s)
        )

        val shieldPath = Path().apply {
            moveTo(54f * s, 27f * s)
            lineTo(77f * s, 36.5f * s)
            lineTo(77f * s, 55f * s)
            cubicTo(77f * s, 64f * s, 66f * s, 74f * s, 54f * s, 81f * s)
            cubicTo(42f * s, 74f * s, 31f * s, 64f * s, 31f * s, 55f * s)
            lineTo(31f * s, 36.5f * s)
            close()
        }
        drawPath(path = shieldPath, color = WelcomePalette.TextPrimary)

        drawCircle(
            color = Color.White,
            radius = 8.5f * s,
            center = Offset(54f * s, 51.5f * s),
            style = Stroke(width = 4.5f * s)
        )
        drawLine(
            color = Color.White,
            start = Offset(59.5f * s, 57.5f * s),
            end = Offset(66.5f * s, 65f * s),
            strokeWidth = 4.8f * s,
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun WelcomeSlidePage(
    slide: WelcomeSlideSpec,
    artHeight: Dp,
    pageOffset: Float,
    metrics: LithoqResponsiveMetrics
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 6.dp, vertical = 8.dp)
            .graphicsLayer {
                val scale = 1f - (pageOffset * 0.06f)
                scaleX = scale
                scaleY = scale
                alpha = 1f - (pageOffset * 0.35f)
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(artHeight),
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(id = slide.illustrationRes),
                contentDescription = slide.contentDescription,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }

        Spacer(modifier = Modifier.height(if (metrics.isCompactHeight) 14.dp else 20.dp))

        Text(
            text = slide.title,
            fontSize = metrics.clampedSp(24f),
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.4).sp,
            lineHeight = 30.sp,
            color = WelcomePalette.TextPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 8.dp)
        )

        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = slide.subtitle,
            fontSize = 14.5.sp,
            lineHeight = 21.sp,
            color = WelcomePalette.TextSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .padding(horizontal = 4.dp)
        )
    }
}

@Composable
private fun WelcomePagerDots(
    pageCount: Int,
    currentPage: Int,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(pageCount) { index ->
            val selected = index == currentPage
            val width by animateDpAsState(
                targetValue = if (selected) 24.dp else 6.dp,
                animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
                label = "WelcomeDotWidth"
            )
            val color by animateColorAsState(
                targetValue = if (selected) WelcomePalette.PrimaryTeal else WelcomePalette.DotInactive,
                animationSpec = tween(durationMillis = 220),
                label = "WelcomeDotColor"
            )
            Box(
                modifier = Modifier
                    .width(width)
                    .height(6.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(color)
            )
        }
    }
}

@Composable
private fun WelcomeBottomDock(
    isFinalSlide: Boolean,
    metrics: LithoqResponsiveMetrics,
    onRegisterClick: () -> Unit,
    onLoginClick: () -> Unit,
    onRestoreClick: () -> Unit
) {
    val dockMinHeight = if (metrics.isCompactHeight) 148.dp else 172.dp

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = dockMinHeight)
            .padding(bottom = if (metrics.isCompactHeight) 6.dp else 14.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        AnimatedContent(
            targetState = isFinalSlide,
            transitionSpec = {
                (fadeIn(tween(240, delayMillis = 50)) +
                    slideInVertically(tween(260, easing = FastOutSlowInEasing)) { it / 5 })
                    .togetherWith(
                        fadeOut(tween(150)) +
                            slideOutVertically(tween(150)) { it / 6 }
                    )
            },
            label = "WelcomeBottomDockReveal"
        ) { showCtas ->
            if (!showCtas) {
                SwipeContinueHint(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = if (metrics.isCompactHeight) 16.dp else 24.dp)
                )
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(11.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Button(
                        onClick = onRegisterClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = metrics.buttonMinHeight),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = WelcomePalette.PrimaryTeal,
                            contentColor = Color.White
                        )
                    ) {
                        Text(
                            text = "Create account",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    OutlinedButton(
                        onClick = onLoginClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = metrics.buttonMinHeight),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = WelcomePalette.SurfaceMuted,
                            contentColor = WelcomePalette.TextPrimary
                        ),
                        border = BorderStroke(1.dp, WelcomePalette.BorderLight)
                    ) {
                        Text(
                            text = "Log in",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = WelcomePalette.TextPrimary
                        )
                    }

                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onRestoreClick)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.LockReset,
                            contentDescription = null,
                            tint = WelcomePalette.TextSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Recover with 24-word phrase",
                            color = WelcomePalette.TextSecondary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SwipeContinueHint(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "SwipeHintNudge")
    val nudgeOffset by transition.animateFloat(
        initialValue = 0f,
        targetValue = 5f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "SwipeHintOffset"
    )

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Swipe left to continue",
            color = WelcomePalette.TextMuted,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium
        )
        Spacer(modifier = Modifier.width(6.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
            contentDescription = null,
            tint = WelcomePalette.TextMuted,
            modifier = Modifier
                .size(15.dp)
                .graphicsLayer { translationX = nudgeOffset.dp.toPx() }
        )
    }
}
