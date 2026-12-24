package app.platform.client.ui.screens.call

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.platform.client.MainActivity
import app.platform.client.core.call.service.BlindCallTokenManager
import app.platform.client.core.call.service.CallCoordinator
import app.platform.client.core.call.service.CallPhase
import app.platform.client.core.call.service.CallPrivacyPreferencesManager
import app.platform.client.core.notifications.NotificationPreferencesManager
import app.platform.client.core.notifications.SovereignNotificationChannels
import app.platform.client.core.security.privacy.DisplayPrivacyShield
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.ui.theme.HybridCanvasDark
import app.platform.client.ui.theme.HybridEmeraldAccent
import app.platform.client.ui.theme.HybridSentGradientEnd
import app.platform.client.ui.theme.HybridTextPrimary
import app.platform.client.ui.theme.HybridTextSecondary
import app.platform.client.ui.theme.LithoqTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Shared Compose helper for initiating encrypted voice/video calls from Chats, Calls Tab,
 * Contacts, or Profiles without duplicating permission checks or coordinator launch logic.
 */
@Composable
fun rememberEncryptedCallLauncher(
    context: Context,
    scope: CoroutineScope
): (peerDisplayName: String, peerAccountId: String?, isVideo: Boolean) -> Unit {
    var pendingName by remember { mutableStateOf<String?>(null) }
    var pendingAccountId by remember { mutableStateOf<String?>(null) }
    var pendingVideo by remember { mutableStateOf(false) }

    fun dispatchCall(name: String, accountId: String?, isVideo: Boolean) {
        if (accountId.isNullOrBlank()) {
            Toast.makeText(context, "Unable to place call: contact ID unavailable.", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            val prefs = CallPrivacyPreferencesManager.getPreferences(context)
            val allowDirectP2P = prefs.allowDirectP2PForVerifiedContact &&
                BlindCallTokenManager.isPeerVerifiedForDirectP2P(context, accountId)
            val preparedBlind = if (prefs.preferBlindCallTokens) {
                BlindCallTokenManager.prepareOutgoingBlindCall(
                    context = context,
                    peerAccountId = accountId,
                    fallbackPeerDisplayName = name,
                    isVideo = isVideo
                )
            } else {
                null
            }
            if (prefs.preferBlindCallTokens && prefs.requireBlindCallTokensStrictly && preparedBlind == null) {
                Toast.makeText(
                    context,
                    "Strict blind call blocked: ${name.ifBlank { "contact" }} has not synced a blind call token yet.",
                    Toast.LENGTH_LONG
                ).show()
                return@launch
            }
            if (preparedBlind == null && prefs.preferBlindCallTokens) {
                BlindCallTokenManager.sendOwnCallTokenToPeerAsync(context, accountId)
            }
            val res = CallCoordinator.getInstance(context).startOutgoingCall(
                peerDisplayName = name,
                isVideo = isVideo,
                peerAccountId = accountId,
                wakeupTokens = preparedBlind?.wakeupTokens,
                sealedInvite = preparedBlind?.sealedInvite,
                calleeAuthDigest = preparedBlind?.calleeAuthDigest,
                allowDirectP2PForVerifiedContact = allowDirectP2P
            )
            res.onFailure { err ->
                Toast.makeText(context, err.message ?: "Unable to start encrypted call", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val hasAudio = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val targetName = pendingName
        val targetAccountId = pendingAccountId
        val targetVideo = pendingVideo
        pendingName = null
        pendingAccountId = null

        if (!hasAudio) {
            Toast.makeText(context, "Microphone permission is required to make calls.", Toast.LENGTH_SHORT).show()
            return@rememberLauncherForActivityResult
        }
        if (targetName != null) {
            val hasCamera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            dispatchCall(targetName, targetAccountId, targetVideo && hasCamera)
        }
    }

    return remember(context, scope) {
        { peerDisplayName: String, peerAccountId: String?, isVideo: Boolean ->
            val hasAudio = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val hasCamera = !isVideo || ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

            if (hasAudio && hasCamera) {
                dispatchCall(peerDisplayName, peerAccountId, isVideo)
            } else {
                pendingName = peerDisplayName
                pendingAccountId = peerAccountId
                pendingVideo = isVideo
                val perms = if (isVideo) {
                    arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
                } else {
                    arrayOf(Manifest.permission.RECORD_AUDIO)
                }
                permissionLauncher.launch(perms)
            }
        }
    }
}

/**
 * Shared Compose helper for initiating E2EE Multi-Party Group Calls (`GROUP_SFU_TREEKEM`)
 * from group conversation screens with TreeKEM epoch key agreement + SFrame per-sender encryption.
 */
@Composable
fun rememberEncryptedGroupCallLauncher(
    context: Context,
    scope: CoroutineScope
): (groupId: String, groupTitle: String, memberAccountIds: List<String>, isVideo: Boolean) -> Unit {
    var pendingGroupId by remember { mutableStateOf<String?>(null) }
    var pendingTitle by remember { mutableStateOf("") }
    var pendingMembers by remember { mutableStateOf<List<String>>(emptyList()) }
    var pendingVideo by remember { mutableStateOf(false) }

    fun dispatchGroupCall(groupId: String, title: String, members: List<String>, isVideo: Boolean) {
        if (groupId.isBlank() || members.isEmpty()) {
            Toast.makeText(context, "Unable to start group call: group members unavailable.", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            val prefs = CallPrivacyPreferencesManager.getPreferences(context)
            val res = CallCoordinator.getInstance(context).startOutgoingGroupCall(
                groupId = groupId,
                groupDisplayName = title,
                memberAccountIds = members,
                isVideo = isVideo,
                allowDirectP2PForVerifiedGroup = prefs.allowDirectP2PForVerifiedContact
            )
            res.onFailure { err ->
                Toast.makeText(context, err.message ?: "Unable to start encrypted group call", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val hasAudio = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val gId = pendingGroupId
        val title = pendingTitle
        val members = pendingMembers
        val targetVideo = pendingVideo
        pendingGroupId = null
        pendingMembers = emptyList()

        if (!hasAudio) {
            Toast.makeText(context, "Microphone permission is required for group calls.", Toast.LENGTH_SHORT).show()
            return@rememberLauncherForActivityResult
        }
        if (!gId.isNullOrBlank()) {
            val hasCamera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            dispatchGroupCall(gId, title, members, targetVideo && hasCamera)
        }
    }

    return remember(context, scope) {
        { groupId: String, groupTitle: String, memberAccountIds: List<String>, isVideo: Boolean ->
            val hasAudio = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val hasCamera = !isVideo || ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

            if (hasAudio && hasCamera) {
                dispatchGroupCall(groupId, groupTitle, memberAccountIds, isVideo)
            } else {
                pendingGroupId = groupId
                pendingTitle = groupTitle
                pendingMembers = memberAccountIds
                pendingVideo = isVideo
                val perms = if (isVideo) {
                    arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
                } else {
                    arrayOf(Manifest.permission.RECORD_AUDIO)
                }
                permissionLauncher.launch(perms)
            }
        }
    }
}

/**
 * Dedicated full-screen Lockscreen Ringing UI triggered by [CallForegroundService] full-screen intent.
 * Clean minimalist design: shows only peer identity, "End-to-end encrypted", and icon-only
 * Decline / Answer actions.
 */
class IncomingCallActivity : ComponentActivity() {

    private var activityInMultiWindowMode by mutableStateOf(false)
    private var activityInPictureInPictureMode by mutableStateOf(false)

    override fun onMultiWindowModeChanged(
        isInMultiWindowMode: Boolean,
        newConfig: android.content.res.Configuration
    ) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        activityInMultiWindowMode = isInMultiWindowMode
        activityInPictureInPictureMode = this.isInPictureInPictureMode
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: android.content.res.Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        activityInPictureInPictureMode = isInPictureInPictureMode
        activityInMultiWindowMode = this.isInMultiWindowMode
    }

    override fun onResume() {
        super.onResume()
        activityInMultiWindowMode = this.isInMultiWindowMode
        activityInPictureInPictureMode = this.isInPictureInPictureMode
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        configureLockscreenVisibility()
        DisplayPrivacyShield.secureWindow(this)
        activityInMultiWindowMode = this.isInMultiWindowMode
        activityInPictureInPictureMode = this.isInPictureInPictureMode

        setContent {
            LithoqTheme {
                val coordinator = remember { CallCoordinator.getInstance(applicationContext) }
                val state by coordinator.sessionState.collectAsState()
                val scope = rememberCoroutineScope()

                val answerPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) { results ->
                    val micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
                        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                    if (micGranted) {
                        scope.launch {
                            coordinator.answerIncomingCall(state.callId)
                            openMainActiveCallScreen(state.callId)
                        }
                    } else {
                        Toast.makeText(this, "Microphone permission is required to answer.", Toast.LENGTH_SHORT).show()
                    }
                }

                LaunchedEffect(state.phase) {
                    when (state.phase) {
                        CallPhase.CONNECTING,
                        CallPhase.ACTIVE,
                        CallPhase.RECONNECTING -> openMainActiveCallScreen(state.callId)

                        CallPhase.IDLE,
                        CallPhase.ENDED -> finish()

                        else -> Unit
                    }
                }

                BackHandler(enabled = state.phase == CallPhase.INCOMING_RINGING) {
                    // Prevent accidental back press from dropping a live incoming call ring.
                }

                val securityRefreshTick = remember { mutableStateOf(0) }
                androidx.compose.runtime.DisposableEffect(this@IncomingCallActivity) {
                    val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                        if (event == androidx.lifecycle.Lifecycle.Event.ON_START ||
                            event == androidx.lifecycle.Lifecycle.Event.ON_RESUME
                        ) {
                            securityRefreshTick.value += 1
                        }
                    }
                    this@IncomingCallActivity.lifecycle.addObserver(observer)
                    onDispose {
                        this@IncomingCallActivity.lifecycle.removeObserver(observer)
                    }
                }
                val appLockEnabled = remember(securityRefreshTick.value) {
                    runCatching { DuressSecurityManager.isAppLockEnabled(this@IncomingCallActivity) }
                        .getOrDefault(false)
                }
                val notifPrefs = remember(securityRefreshTick.value) {
                    runCatching { NotificationPreferencesManager.getPreferences(this@IncomingCallActivity) }
                        .getOrNull()
                }
                val keyguardManager = remember {
                    getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                }
                val isLockscreenActive = keyguardManager?.isKeyguardLocked == true
                val redactCallerIdentity = (notifPrefs?.blindWakeupPreviewOnly == true) ||
                    (notifPrefs?.hideMessageContent == true) ||
                    (appLockEnabled && isLockscreenActive)
                val visibleCallerName = if (redactCallerIdentity) {
                    "Incoming Encrypted Call"
                } else {
                    state.peerDisplayName
                }

                IncomingCallRingingScreen(
                    peerDisplayName = visibleCallerName,
                    isVideo = state.isVideo,
                    onDecline = {
                        scope.launch {
                            coordinator.declineIncomingCall(state.callId)
                            finish()
                        }
                    },
                    onAnswer = {
                        dismissLockscreenIfPresent()
                        val hasAudio = ContextCompat.checkSelfPermission(
                            this,
                            Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        val hasCam = !state.isVideo || ContextCompat.checkSelfPermission(
                            this,
                            Manifest.permission.CAMERA
                        ) == PackageManager.PERMISSION_GRANTED

                        if (hasAudio && hasCam) {
                            scope.launch {
                                coordinator.answerIncomingCall(state.callId)
                                openMainActiveCallScreen(state.callId)
                            }
                        } else {
                            val req = if (state.isVideo) {
                                arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
                            } else {
                                arrayOf(Manifest.permission.RECORD_AUDIO)
                            }
                            answerPermissionLauncher.launch(req)
                        }
                    }
                )

                if (activityInMultiWindowMode && !activityInPictureInPictureMode) {
                    app.platform.client.ui.screens.components.LithoqPrivacyCurtainOverlay(
                        reason = app.platform.client.core.security.privacy.PrivacyCurtainReason.MULTI_WINDOW_SPLIT_SCREEN
                    )
                }
            }
        }
    }

    private fun configureLockscreenVisibility() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_ALLOW_LOCK_WHILE_SCREEN_ON
        )
    }

    private fun dismissLockscreenIfPresent() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                if (km?.isKeyguardLocked == true) {
                    km.requestDismissKeyguard(this, null)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun openMainActiveCallScreen(callId: String) {
        try {
            val intent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(SovereignNotificationChannels.EXTRA_OPEN_ACTIVE_CALL, true)
                putExtra(SovereignNotificationChannels.EXTRA_CALL_ID, callId)
            }
            startActivity(intent)
        } catch (_: Exception) {
        }
        finish()
    }
}

@Composable
private fun IncomingCallRingingScreen(
    peerDisplayName: String,
    isVideo: Boolean,
    onDecline: () -> Unit,
    onAnswer: () -> Unit
) {
    val transition = rememberInfiniteTransition(label = "incoming_ring_pulse")
    val pulseScale by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1.18f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse_scale"
    )
    val pulseAlpha by transition.animateFloat(
        initialValue = 0.65f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse_alpha"
    )

    val initial = peerDisplayName.trim().firstOrNull()?.uppercase() ?: "L"
    val bgBrush = remember {
        Brush.verticalGradient(
            listOf(HybridCanvasDark, Color(0xFF132238), Color(0xFF0B1120))
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgBrush)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 20.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Subtle top encryption badge
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = HybridEmeraldAccent,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "End-to-end encrypted",
                    color = HybridTextSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            // Center pulsing ring + caller identity
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.weight(1f)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(134.dp)
                            .scale(pulseScale)
                            .alpha(pulseAlpha)
                            .border(2.dp, HybridEmeraldAccent, CircleShape)
                    )
                    Box(
                        modifier = Modifier
                            .size(118.dp)
                            .clip(CircleShape)
                            .background(Brush.linearGradient(listOf(Color(0xFF1E758C), HybridSentGradientEnd)))
                            .border(2.dp, HybridEmeraldAccent.copy(alpha = 0.7f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = initial,
                            color = HybridTextPrimary,
                            fontSize = 42.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                Text(
                    text = peerDisplayName.ifBlank { "Lithoq Call" },
                    color = HybridTextPrimary,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = if (isVideo) "Incoming video call…" else "Incoming voice call…",
                    color = HybridTextSecondary,
                    fontSize = 15.sp
                )
            }

            // Icon-only Decline & Answer controls
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = Color(0xFFDC2626),
                    shape = CircleShape,
                    shadowElevation = 10.dp,
                    modifier = Modifier
                        .size(68.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDecline)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.CallEnd,
                            contentDescription = "Decline call",
                            tint = Color.White,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }

                Surface(
                    color = HybridEmeraldAccent,
                    shape = CircleShape,
                    shadowElevation = 10.dp,
                    modifier = Modifier
                        .size(68.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onAnswer)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isVideo) Icons.Rounded.Videocam else Icons.Rounded.Call,
                            contentDescription = "Answer call",
                            tint = Color.White,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }
            }
        }
    }
}
