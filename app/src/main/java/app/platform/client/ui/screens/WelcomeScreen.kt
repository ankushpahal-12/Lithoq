package app.platform.client.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.graphics.vector.ImageVector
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
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.core.session.QuickAuthKeyManager
import app.platform.client.core.session.SavedAccountSummary
import app.platform.client.core.session.SessionManager
import app.platform.client.repository.AccountRepository
import app.platform.client.repository.QuickReauthRevokedException
import app.platform.client.repository.SimPermissionRequiredForQuickAuthException
import app.platform.client.ui.screens.emergency.EmergencyPanicLockScreen
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqResponsiveMetrics
import app.platform.client.ui.theme.responsiveMaxWidth
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue

private object WelcomePalette {
    val BgScreen = Color.White
    val SurfaceMuted = Color(0xFFF4F6F8)
    val BorderLight = Color(0xFFE2E8F0)
    val PrimaryTeal = Color(0xFF1E758C)
    val PrimaryTealBright = Color(0xFF24839C)
    val PrimaryTealDark = Color(0xFF175E72)
    val PrimaryTealLight = Color(0xFF2992AC)
    val TealSoft = Color(0xFFE6F4F8)
    val TealBorder = Color(0xFFBAE0EA)
    val MidTealBorder = Color(0xFFBDE1EB)
    val GlowEdgeTop = Color(0xFF9DD5E4)
    val GlowEdgeMid = Color(0xFFD9F1F7)
    val GlowEdgeBottom = Color(0xFF99D2E2)
    val TextPrimary = Color(0xFF0F172A)
    val TextSecondary = Color(0xFF64748B)
    val MidTealSub = Color(0xFF476470)
    val TextMuted = Color(0xFF94A3B8)
    val QuietPillText = Color(0xFF334155)
    val DotInactive = PrimaryTeal.copy(alpha = 0.28f)
    val DangerRed = Color(0xFFDC2626)

    val PrimaryCtaGradient = Brush.verticalGradient(
        colors = listOf(PrimaryTealBright, PrimaryTeal, PrimaryTealDark)
    )
    val MidTealCardGradient = Brush.verticalGradient(
        colors = listOf(Color(0xFFECF7FA), Color(0xFFE1F2F6))
    )
    val LightCardGradient = Brush.verticalGradient(
        colors = listOf(Color.White, Color(0xFFF8FAFC))
    )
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
 * Pure hand-swipe 4-page Welcome onboarding screen (3 illustration slides + centered no-image launchpad).
 */
@Composable
fun WelcomeScreen(
    onLoginClick: () -> Unit = {},
    onRegisterClick: () -> Unit = {},
    onRestoreClick: () -> Unit = {},
    onPrefilledLoginClick: (String) -> Unit = { onLoginClick() },
    onQuickLoginSuccess: () -> Unit = {}
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val accountRepository = remember { AccountRepository() }
    val sessionManager = remember(context) { SessionManager.getInstance(context) }
    val savedAccount by sessionManager.savedAccountFlow.collectAsState()

    var isEmergencyOpen by remember { mutableStateOf(false) }
    var isQuickSigningIn by remember { mutableStateOf(false) }
    var quickSignInError by remember { mutableStateOf<String?>(null) }
    var pendingSimRetryAccount by remember { mutableStateOf<SavedAccountSummary?>(null) }
    var simRetryTriggeredAccount by remember { mutableStateOf<SavedAccountSummary?>(null) }

    val quickSimPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        SimBindingManager.invalidateCache()
        val target = pendingSimRetryAccount ?: savedAccount
        pendingSimRetryAccount = null
        if (target != null && SimBindingManager.hasAllRequiredSimPermissions(context)) {
            simRetryTriggeredAccount = target
        } else {
            quickSignInError = "Phone state permission is required to verify your registered SIM card."
        }
    }

    fun launchQuickSignIn(targetAccount: SavedAccountSummary) {
        if (isQuickSigningIn) return
        if (!targetAccount.quickReauthEnrolled ||
            !QuickAuthKeyManager.isEnrolledForAccount(
                context = context,
                accountId = targetAccount.accountId,
                deviceId = sessionManager.getDeviceId()
            )
        ) {
            onPrefilledLoginClick(targetAccount.accountId)
            return
        }

        quickSignInError = null
        isQuickSigningIn = true
        coroutineScope.launch {
            val prepOutcome = accountRepository.prepareQuickBiometricChallenge(context, targetAccount)
            prepOutcome.fold(
                onSuccess = { prepared ->
                    QuickAuthKeyManager.authenticateAndSignTranscript(
                        context = context,
                        accountId = prepared.accountId,
                        deviceId = prepared.deviceId,
                        username = prepared.username,
                        transcript = prepared.transcript
                    ) { signOutcome ->
                        when (signOutcome) {
                            is QuickAuthKeyManager.UnlockSignResult.Signed -> {
                                coroutineScope.launch {
                                    val loginOutcome = accountRepository.completeQuickBiometricLogin(
                                        context = context,
                                        prepared = prepared,
                                        pqcSignatureBase64 = signOutcome.signatureBase64
                                    )
                                    isQuickSigningIn = false
                                    loginOutcome.fold(
                                        onSuccess = { onQuickLoginSuccess() },
                                        onFailure = { err ->
                                            quickSignInError = err.message
                                                ?: "Quick sign-in failed. Please use full sign-in."
                                        }
                                    )
                                }
                            }
                            is QuickAuthKeyManager.UnlockSignResult.Invalidated -> {
                                isQuickSigningIn = false
                                coroutineScope.launch {
                                    accountRepository.forgetSavedAccount(context)
                                }
                                quickSignInError = signOutcome.message
                            }
                            is QuickAuthKeyManager.UnlockSignResult.Failed -> {
                                isQuickSigningIn = false
                                quickSignInError = signOutcome.message
                            }
                            QuickAuthKeyManager.UnlockSignResult.Canceled -> {
                                isQuickSigningIn = false
                            }
                        }
                    }
                },
                onFailure = { err ->
                    isQuickSigningIn = false
                    when (err) {
                        is SimPermissionRequiredForQuickAuthException -> {
                            pendingSimRetryAccount = targetAccount
                            quickSimPermissionLauncher.launch(SimBindingManager.getRequiredRuntimePermissions())
                        }
                        is QuickReauthRevokedException -> {
                            quickSignInError = err.message
                        }
                        else -> {
                            quickSignInError = err.message ?: "Unable to prepare quick sign-in."
                        }
                    }
                }
            )
        }
    }

    LaunchedEffect(simRetryTriggeredAccount) {
        val target = simRetryTriggeredAccount ?: return@LaunchedEffect
        simRetryTriggeredAccount = null
        launchQuickSignIn(target)
    }

    val onSavedAccountContinueClick: (SavedAccountSummary) -> Unit = { target ->
        if (!target.quickReauthEnrolled ||
            !QuickAuthKeyManager.isEnrolledForAccount(
                context = context,
                accountId = target.accountId,
                deviceId = sessionManager.getDeviceId()
            )
        ) {
            onPrefilledLoginClick(target.accountId)
        } else if (!SimBindingManager.hasAllRequiredSimPermissions(context)) {
            pendingSimRetryAccount = target
            quickSimPermissionLauncher.launch(SimBindingManager.getRequiredRuntimePermissions())
        } else {
            launchQuickSignIn(target)
        }
    }

    var lastSavedAccountId by remember { mutableStateOf(savedAccount?.accountId) }
    LaunchedEffect(savedAccount?.accountId) {
        val currentId = savedAccount?.accountId
        if (currentId != null && currentId != lastSavedAccountId) {
            quickSignInError = null
        }
        if (currentId != null) {
            lastSavedAccountId = currentId
        }
    }

    val totalWelcomePages = WELCOME_SLIDES.size + 1
    val actionsPageIndex = WELCOME_SLIDES.size
    val initialWelcomePage = remember(savedAccount != null) {
        if (savedAccount != null) actionsPageIndex else lastWelcomeSlideIndex.coerceIn(0, actionsPageIndex)
    }

    val pagerState = rememberPagerState(
        initialPage = initialWelcomePage,
        pageCount = { totalWelcomePages }
    )

    LaunchedEffect(pagerState.currentPage) {
        lastWelcomeSlideIndex = pagerState.currentPage
    }

    val metrics = LithoqMetrics

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(WelcomePalette.BgScreen)
    ) {
        val availableHeight = maxHeight
        val artHeight = (availableHeight * 0.34f).coerceIn(180.dp, 268.dp)

        WelcomeGlowBackdrop(modifier = Modifier.fillMaxSize())

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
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

                    if (page < WELCOME_SLIDES.size) {
                        WelcomeSlidePage(
                            slide = WELCOME_SLIDES[page],
                            artHeight = artHeight,
                            pageOffset = pageOffset,
                            metrics = metrics
                        )
                    } else {
                        val localKeyReady = savedAccount?.let { saved ->
                            saved.quickReauthEnrolled &&
                                QuickAuthKeyManager.isEnrolledForAccount(
                                    context = context,
                                    accountId = saved.accountId,
                                    deviceId = sessionManager.getDeviceId()
                                )
                        } == true

                        WelcomeActionsPage(
                            savedAccount = savedAccount,
                            hardwareBioReady = localKeyReady,
                            isQuickSigningIn = isQuickSigningIn,
                            quickSignInError = quickSignInError,
                            pageOffset = pageOffset,
                            metrics = metrics,
                            onSavedAccountContinueClick = { saved -> onSavedAccountContinueClick(saved) },
                            onUseFullSignInClick = { saved -> onPrefilledLoginClick(saved.accountId) },
                            onForgetSavedAccountClick = {
                                if (!isQuickSigningIn) {
                                    quickSignInError = null
                                    coroutineScope.launch {
                                        accountRepository.forgetSavedAccount(context)
                                    }
                                }
                            },
                            onDismissQuickSignInError = { quickSignInError = null },
                            onLoginClick = onLoginClick,
                            onRegisterClick = onRegisterClick
                        )
                    }
                }

                WelcomePagerDots(
                    pageCount = totalWelcomePages,
                    currentPage = pagerState.currentPage,
                    modifier = Modifier.padding(top = 4.dp, bottom = if (metrics.isCompactHeight) 8.dp else 12.dp)
                )

                WelcomeBottomDock(
                    isFinalPage = pagerState.currentPage == actionsPageIndex,
                    metrics = metrics
                )
            }
        }

        EmergencyPanicLockScreen(
            isOpen = isEmergencyOpen,
            onBackClick = { isEmergencyOpen = false },
            onRestoreClick = {
                isEmergencyOpen = false
                onRestoreClick()
            }
        )
    }
}

@Composable
private fun WelcomeTopBar(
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
            Text(
                text = "Lithoq",
                color = WelcomePalette.TextPrimary,
                fontSize = 17.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.3).sp,
                maxLines = 1
            )
        }

        Spacer(modifier = Modifier.width(10.dp))

        Surface(
            onClick = onOpenEmergency,
            modifier = Modifier.heightIn(min = 34.dp),
            shape = RoundedCornerShape(17.dp),
            color = Color.White.copy(alpha = 0.88f),
            border = BorderStroke(1.dp, WelcomePalette.TealBorder)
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

private enum class WelcomeCardTier {
    PRIMARY_TEAL,
    MID_TEAL,
    LIGHT
}

/**
 * Luminous top-and-bottom aqua-teal ambient backdrop fading into a crisp white focal center.
 */
@Composable
private fun WelcomeGlowBackdrop(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        drawRect(
            brush = Brush.verticalGradient(
                0.00f to WelcomePalette.GlowEdgeTop,
                0.24f to WelcomePalette.GlowEdgeMid,
                0.43f to Color.White,
                0.57f to Color.White,
                0.76f to WelcomePalette.GlowEdgeMid,
                1.00f to WelcomePalette.GlowEdgeBottom
            )
        )

        val haloRadius = (size.width * 0.95f).coerceAtLeast(1f)

        drawRect(
            brush = Brush.radialGradient(
                0.00f to WelcomePalette.PrimaryTeal.copy(alpha = 0.34f),
                0.48f to WelcomePalette.PrimaryTealLight.copy(alpha = 0.16f),
                1.00f to Color.Transparent,
                center = Offset(size.width * 0.5f, -size.height * 0.04f),
                radius = haloRadius
            )
        )

        drawRect(
            brush = Brush.radialGradient(
                0.00f to WelcomePalette.PrimaryTeal.copy(alpha = 0.36f),
                0.48f to WelcomePalette.PrimaryTealLight.copy(alpha = 0.18f),
                1.00f to Color.Transparent,
                center = Offset(size.width * 0.5f, size.height * 1.04f),
                radius = haloRadius
            )
        )
    }
}

@Composable
private fun WelcomeActionsPage(
    savedAccount: SavedAccountSummary?,
    hardwareBioReady: Boolean,
    isQuickSigningIn: Boolean,
    quickSignInError: String?,
    pageOffset: Float,
    metrics: LithoqResponsiveMetrics,
    onSavedAccountContinueClick: (SavedAccountSummary) -> Unit,
    onUseFullSignInClick: (SavedAccountSummary) -> Unit,
    onForgetSavedAccountClick: () -> Unit,
    onDismissQuickSignInError: () -> Unit,
    onLoginClick: () -> Unit,
    onRegisterClick: () -> Unit
) {
    val hasSavedAccount = savedAccount != null

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 6.dp, vertical = 12.dp)
            .graphicsLayer {
                val scale = 1f - (pageOffset * 0.05f)
                scaleX = scale
                scaleY = scale
                alpha = 1f - (pageOffset * 0.35f)
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = if (hasSavedAccount) "Welcome back" else "Continue to Lithoq",
            fontSize = metrics.clampedSp(25f),
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.4).sp,
            lineHeight = 31.sp,
            color = WelcomePalette.TextPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 8.dp)
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = if (hasSavedAccount) {
                "Continue instantly with biometrics, or sign in with another account."
            } else {
                "Sign in to your sovereign account or create a new encrypted identity."
            },
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = WelcomePalette.TextSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .padding(horizontal = 4.dp)
        )

        Spacer(modifier = Modifier.height(if (metrics.isCompactHeight) 18.dp else 24.dp))

        AnimatedVisibility(visible = !hasSavedAccount && !quickSignInError.isNullOrBlank()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                shape = RoundedCornerShape(14.dp),
                color = Color.White.copy(alpha = 0.94f),
                border = BorderStroke(1.dp, WelcomePalette.BorderLight)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = quickSignInError.orEmpty(),
                        color = WelcomePalette.DangerRed,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onDismissQuickSignInError,
                        modifier = Modifier.size(26.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Dismiss quick sign-in notice",
                            tint = WelcomePalette.TextMuted,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AnimatedVisibility(visible = hasSavedAccount) {
                savedAccount?.let { saved ->
                    SavedAccountContinueCard(
                        savedAccount = saved,
                        hardwareBioReady = hardwareBioReady,
                        isLoading = isQuickSigningIn,
                        errorMessage = quickSignInError,
                        onContinueClick = { onSavedAccountContinueClick(saved) },
                        onUseFullSignInClick = { onUseFullSignInClick(saved) },
                        onForgetClick = onForgetSavedAccountClick,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            WelcomeActionCard(
                title = "Log in",
                subtitle = if (hasSavedAccount) {
                    "Use a different phone or Account ID"
                } else {
                    "Sign in with your phone & 8-digit PIN"
                },
                icon = Icons.AutoMirrored.Filled.Login,
                tier = if (hasSavedAccount) WelcomeCardTier.MID_TEAL else WelcomeCardTier.PRIMARY_TEAL,
                onClick = onLoginClick
            )

            WelcomeActionCard(
                title = "Sign up",
                subtitle = "Create a new end-to-end encrypted account",
                icon = Icons.Default.PersonAdd,
                tier = if (hasSavedAccount) WelcomeCardTier.LIGHT else WelcomeCardTier.MID_TEAL,
                onClick = onRegisterClick
            )
        }
    }
}

@Composable
private fun WelcomeActionCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    tier: WelcomeCardTier,
    onClick: () -> Unit
) {
    val cardBrush = when (tier) {
        WelcomeCardTier.PRIMARY_TEAL -> WelcomePalette.PrimaryCtaGradient
        WelcomeCardTier.MID_TEAL -> WelcomePalette.MidTealCardGradient
        WelcomeCardTier.LIGHT -> WelcomePalette.LightCardGradient
    }
    val borderColor = when (tier) {
        WelcomeCardTier.PRIMARY_TEAL -> WelcomePalette.PrimaryTealDark
        WelcomeCardTier.MID_TEAL -> WelcomePalette.MidTealBorder
        WelcomeCardTier.LIGHT -> WelcomePalette.BorderLight
    }
    val iconContainerColor = when (tier) {
        WelcomeCardTier.PRIMARY_TEAL -> Color.White.copy(alpha = 0.20f)
        WelcomeCardTier.MID_TEAL -> Color.White
        WelcomeCardTier.LIGHT -> WelcomePalette.TealSoft
    }
    val iconTint = when (tier) {
        WelcomeCardTier.PRIMARY_TEAL -> Color.White
        WelcomeCardTier.MID_TEAL, WelcomeCardTier.LIGHT -> WelcomePalette.PrimaryTeal
    }
    val titleColor = if (tier == WelcomeCardTier.PRIMARY_TEAL) Color.White else WelcomePalette.TextPrimary
    val subColor = when (tier) {
        WelcomeCardTier.PRIMARY_TEAL -> Color.White.copy(alpha = 0.88f)
        WelcomeCardTier.MID_TEAL -> WelcomePalette.MidTealSub
        WelcomeCardTier.LIGHT -> WelcomePalette.TextSecondary
    }
    val chevronColor = when (tier) {
        WelcomeCardTier.PRIMARY_TEAL -> Color.White
        WelcomeCardTier.MID_TEAL -> WelcomePalette.PrimaryTeal
        WelcomeCardTier.LIGHT -> WelcomePalette.TextMuted
    }

    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = when (tier) {
            WelcomeCardTier.PRIMARY_TEAL -> 4.dp
            WelcomeCardTier.MID_TEAL -> 1.dp
            WelcomeCardTier.LIGHT -> 0.dp
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(cardBrush)
                .heightIn(min = 60.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(13.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(iconContainerColor),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(20.dp)
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    color = titleColor,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.2).sp
                )
                Text(
                    text = subtitle,
                    color = subColor,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
            }

            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = chevronColor,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun SavedAccountContinueCard(
    savedAccount: SavedAccountSummary,
    hardwareBioReady: Boolean,
    isLoading: Boolean,
    errorMessage: String?,
    onContinueClick: () -> Unit,
    onUseFullSignInClick: () -> Unit,
    onForgetClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val avatarInitial = savedAccount.username
        .trim()
        .removePrefix("@")
        .firstOrNull()
        ?.uppercaseChar()
        ?.toString()
        ?: "L"

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = Color.White.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, WelcomePalette.TealBorder),
        shadowElevation = 2.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(WelcomePalette.PrimaryCtaGradient),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = avatarInitial,
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (hardwareBioReady) {
                            "Saved account • Hardware biometric ready"
                        } else {
                            "Saved account • Quick sign-in"
                        },
                        color = WelcomePalette.PrimaryTeal,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "@${savedAccount.username}",
                        color = WelcomePalette.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = savedAccount.accountId,
                        color = WelcomePalette.TextMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1
                    )
                }

                IconButton(
                    onClick = onForgetClick,
                    enabled = !isLoading,
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Remove saved account",
                        tint = WelcomePalette.TextMuted,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    color = WelcomePalette.DangerRed,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
            }

            Surface(
                onClick = onContinueClick,
                enabled = !isLoading,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = Color.Transparent,
                shadowElevation = 2.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(WelcomePalette.PrimaryCtaGradient)
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = Color.White,
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Verifying device...",
                            color = Color.White,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    } else {
                        if (hardwareBioReady) {
                            Icon(
                                imageVector = Icons.Default.Fingerprint,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(
                            text = "Continue as @${savedAccount.username}",
                            color = Color.White,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                TextButton(
                    onClick = onUseFullSignInClick,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Text(
                        text = "Use full sign-in instead",
                        color = WelcomePalette.PrimaryTeal,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun WelcomeBottomDock(
    isFinalPage: Boolean,
    metrics: LithoqResponsiveMetrics
) {
    val dockMinHeight = if (isFinalPage) {
        28.dp
    } else if (metrics.isCompactHeight) {
        56.dp
    } else {
        72.dp
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = dockMinHeight)
            .padding(bottom = if (metrics.isCompactHeight) 8.dp else 14.dp),
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = isFinalPage,
            transitionSpec = {
                (fadeIn(tween(220, delayMillis = 40)) +
                    slideInVertically(tween(240, easing = FastOutSlowInEasing)) { it / 6 })
                    .togetherWith(
                        fadeOut(tween(140)) +
                            slideOutVertically(tween(140)) { it / 6 }
                    )
            },
            label = "WelcomeBottomDockReveal"
        ) { onFinalPage ->
            if (!onFinalPage) {
                SwipeContinueHint(
                    label = "Swipe left to continue",
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                Text(
                    text = "Need emergency lock or recovery? Tap Emergency lock above",
                    color = WelcomePalette.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun SwipeContinueHint(
    label: String = "Swipe left to continue",
    modifier: Modifier = Modifier
) {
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
            text = label,
            color = WelcomePalette.QuietPillText,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium
        )
        Spacer(modifier = Modifier.width(6.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
            contentDescription = null,
            tint = WelcomePalette.QuietPillText,
            modifier = Modifier
                .size(15.dp)
                .graphicsLayer { translationX = nudgeOffset.dp.toPx() }
        )
    }
}
