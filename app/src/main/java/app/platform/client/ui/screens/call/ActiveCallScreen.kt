package app.platform.client.ui.screens.call

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Headset
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PhoneInTalk
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import app.platform.client.core.call.media.CallAudioRoute
import app.platform.client.core.call.media.GroupParticipantState
import app.platform.client.core.call.service.CallCoordinator
import app.platform.client.core.call.service.CallMode
import app.platform.client.core.call.service.CallPhase
import app.platform.client.core.call.service.CallSessionState
import app.platform.client.ui.theme.HybridBorderDark
import app.platform.client.ui.theme.HybridCanopyDark
import app.platform.client.ui.theme.HybridCanvasDark
import app.platform.client.ui.theme.HybridEmeraldAccent
import app.platform.client.ui.theme.HybridSentGradientEnd
import app.platform.client.ui.theme.HybridTextPrimary
import app.platform.client.ui.theme.HybridTextSecondary
import kotlinx.coroutines.launch
import org.webrtc.EglBase
import org.webrtc.PeerConnection.PeerConnectionState
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack
import kotlin.math.roundToInt

private val LithoqCallTeal = Color(0xFF1E758C)
private val LithoqCallStripBg = Color(0xFF0F766E)
private val LithoqCallCrimson = Color(0xFFDC2626)
private val LithoqCallMutedText = Color(0xFFFCA5A5)
private val LithoqCallDeepBg = Color(0xFF0B1120)

/**
 * Full-screen overlay host observing [CallCoordinator.sessionState].
 * Automatically displays the active audio/video call UI when not minimized,
 * and allows minimizing straight down to the live notification & in-app strip.
 */
@Composable
fun ActiveCallOverlayHost(
    coordinator: CallCoordinator = CallCoordinator.getInstance(LocalContext.current),
    modifier: Modifier = Modifier
) {
    val state by coordinator.sessionState.collectAsState()
    val remoteVideoTrack by coordinator.remoteVideoTrack.collectAsState()
    val groupVideoTracks by coordinator.groupRemoteVideoTracks.collectAsState()
    val coroutineScope = rememberCoroutineScope()

    val isActiveUiVisible = !state.isMinimized && state.phase in setOf(
        CallPhase.OUTGOING_RINGING,
        CallPhase.CONNECTING,
        CallPhase.ACTIVE,
        CallPhase.RECONNECTING
    )

    AnimatedVisibility(
        visible = isActiveUiVisible,
        enter = fadeIn(animationSpec = tween(220)),
        exit = fadeOut(animationSpec = tween(200)),
        modifier = modifier.fillMaxSize()
    ) {
        BackHandler(enabled = isActiveUiVisible) {
            coordinator.minimizeCall()
        }

        ActiveCallScreen(
            state = state,
            remoteVideoTrack = remoteVideoTrack,
            eglBaseContext = remember(
                state.callId,
                state.phase,
                state.isVideo,
                state.isLocalVideoEnabled,
                state.treekemEpoch,
                state.groupParticipants.size,
                groupVideoTracks.size
            ) {
                coordinator.getEglBaseContext()
            },
            onAttachVideoSinks = { localSink, remoteSink ->
                coordinator.attachVideoSinks(localSink, remoteSink)
            },
            groupVideoTracks = groupVideoTracks,
            onAttachGroupVideoSink = { slot, sink ->
                coordinator.attachGroupVideoSink(slot, sink)
            },
            onMinimize = { coordinator.minimizeCall() },
            onToggleMute = { coordinator.toggleMute() },
            onToggleSpeaker = { coordinator.toggleSpeaker() },
            onToggleVideo = { coordinator.toggleVideo() },
            onSwitchCamera = { coordinator.switchCamera() },
            onEndCall = {
                coroutineScope.launch {
                    coordinator.endCall("Hang up")
                }
            }
        )
    }
}

/**
 * Clean Minimalist Active Audio / Video Call Screen:
 * - Top-left minimize chevron icon -> minimizes to live ongoing notification & in-app return pill
 * - Subtle "End-to-end encrypted" label (no cryptographic jargon, codes, or BIP-39 words)
 * - Edge-to-edge remote WebRTC video + draggable self-camera PiP when video is enabled
 * - Icon-only bottom control dock (Audio Route, Video, Flip Camera when active, Mute, End Call)
 */
@Composable
fun ActiveCallScreen(
    state: CallSessionState,
    remoteVideoTrack: VideoTrack?,
    eglBaseContext: EglBase.Context?,
    onAttachVideoSinks: (localSink: SurfaceViewRenderer?, remoteSink: SurfaceViewRenderer?) -> Unit,
    onMinimize: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onToggleVideo: () -> Unit,
    onSwitchCamera: () -> Unit,
    onEndCall: () -> Unit,
    modifier: Modifier = Modifier,
    groupVideoTracks: Map<String, VideoTrack> = emptyMap(),
    onAttachGroupVideoSink: (slot: String, sink: SurfaceViewRenderer?) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    var chromeVisible by remember(state.callId) { mutableStateOf(true) }
    val showVideoSurface = state.isVideo || state.isLocalVideoEnabled || state.hasRemoteVideo

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            onToggleVideo()
        }
    }

    val handleVideoToggleClick: () -> Unit = {
        val turningOn = !state.isLocalVideoEnabled
        if (turningOn) {
            val hasCam = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
            if (hasCam) {
                onToggleVideo()
            } else {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        } else {
            onToggleVideo()
        }
    }

    if (state.mode == CallMode.GROUP_SFU_TREEKEM) {
        GroupCallGridSurfaceContent(
            state = state,
            groupVideoTracks = groupVideoTracks,
            eglBaseContext = eglBaseContext,
            onAttachGroupVideoSink = onAttachGroupVideoSink,
            onMinimize = onMinimize,
            onToggleMute = onToggleMute,
            onToggleSpeaker = onToggleSpeaker,
            onToggleVideo = handleVideoToggleClick,
            onSwitchCamera = onSwitchCamera,
            onEndCall = onEndCall,
            modifier = modifier
        )
    } else if (showVideoSurface) {
        VideoCallSurfaceContent(
            state = state,
            remoteVideoTrack = remoteVideoTrack,
            eglBaseContext = eglBaseContext,
            chromeVisible = chromeVisible,
            onToggleChrome = { chromeVisible = !chromeVisible },
            onAttachVideoSinks = onAttachVideoSinks,
            onMinimize = onMinimize,
            onToggleMute = onToggleMute,
            onToggleSpeaker = onToggleSpeaker,
            onToggleVideo = handleVideoToggleClick,
            onSwitchCamera = onSwitchCamera,
            onEndCall = onEndCall,
            modifier = modifier
        )
    } else {
        AudioCallSurfaceContent(
            state = state,
            onMinimize = onMinimize,
            onToggleMute = onToggleMute,
            onToggleSpeaker = onToggleSpeaker,
            onToggleVideo = handleVideoToggleClick,
            onEndCall = onEndCall,
            modifier = modifier
        )
    }
}

@Composable
private fun GroupCallGridSurfaceContent(
    state: CallSessionState,
    groupVideoTracks: Map<String, VideoTrack>,
    eglBaseContext: EglBase.Context?,
    onAttachGroupVideoSink: (slot: String, sink: SurfaceViewRenderer?) -> Unit,
    onMinimize: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onToggleVideo: () -> Unit,
    onSwitchCamera: () -> Unit,
    onEndCall: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bgBrush = remember {
        Brush.verticalGradient(
            colors = listOf(
                HybridCanvasDark,
                Color(0xFF102033),
                LithoqCallDeepBg
            )
        )
    }
    val participants = remember(state.groupParticipants, state.localParticipantSlot) {
        if (state.groupParticipants.isNotEmpty()) {
            state.groupParticipants
        } else {
            listOf(
                GroupParticipantState(
                    slot = state.localParticipantSlot ?: "HOST",
                    displayName = "You",
                    isLocal = true,
                    isMuted = state.isMuted,
                    isVideoEnabled = state.isLocalVideoEnabled,
                    connectionState = PeerConnectionState.CONNECTED
                )
            )
        }
    }
    val columnCount = when {
        participants.size <= 1 -> 1
        participants.size <= 4 -> 2
        else -> 3
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(bgBrush)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                MinimizeCallIconButton(onClick = onMinimize)

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 10.dp)
                ) {
                    Text(
                        text = state.peerDisplayName.ifBlank { "Group Call" },
                        color = HybridTextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${formatCallSubtitle(state)} • ${participants.size} in call",
                        color = HybridTextSecondary,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Surface(
                    color = HybridCanopyDark.copy(alpha = 0.85f),
                    shape = RoundedCornerShape(14.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, HybridBorderDark)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = HybridEmeraldAccent,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = "E${state.treekemEpoch.coerceAtLeast(1L)}",
                            color = HybridEmeraldAccent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(columnCount),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 14.dp)
            ) {
                items(
                    items = participants,
                    key = { it.slot }
                ) { participant ->
                    GroupParticipantVideoTile(
                        participant = participant,
                        hasVideo = (participant.isLocal && state.isLocalVideoEnabled) ||
                            (!participant.isLocal && (participant.isVideoEnabled || groupVideoTracks[participant.slot] != null)),
                        eglBaseContext = eglBaseContext,
                        onAttachVideoSink = { sink -> onAttachGroupVideoSink(participant.slot, sink) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(if (participants.size <= 2) 0.78f else 0.85f)
                    )
                }
            }

            CallControlDock(
                state = state,
                showCameraFlip = state.isLocalVideoEnabled,
                onToggleMute = onToggleMute,
                onToggleSpeaker = onToggleSpeaker,
                onToggleVideo = onToggleVideo,
                onSwitchCamera = onSwitchCamera,
                onEndCall = onEndCall
            )
        }
    }
}

@Composable
private fun GroupParticipantVideoTile(
    participant: GroupParticipantState,
    hasVideo: Boolean,
    eglBaseContext: EglBase.Context?,
    onAttachVideoSink: (SurfaceViewRenderer?) -> Unit,
    modifier: Modifier = Modifier
) {
    val borderColor = if (!participant.isMuted && participant.connectionState == PeerConnectionState.CONNECTED) {
        HybridEmeraldAccent.copy(alpha = 0.55f)
    } else {
        HybridBorderDark
    }
    val initial = participant.displayName.trim().firstOrNull()?.uppercase() ?: "P"

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xFF152236))
            .border(1.dp, borderColor, RoundedCornerShape(18.dp)),
        contentAlignment = Alignment.Center
    ) {
        if (hasVideo && eglBaseContext != null) {
            WebRtcVideoRendererView(
                eglBaseContext = eglBaseContext,
                mirror = participant.isLocal,
                isOverlay = false,
                onRendererReady = onAttachVideoSink,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(Brush.linearGradient(listOf(LithoqCallTeal, HybridSentGradientEnd))),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = initial,
                        color = Color.White,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (!participant.isLocal && participant.connectionState != PeerConnectionState.CONNECTED) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Connecting…",
                        color = HybridTextSecondary,
                        fontSize = 11.sp
                    )
                }
            }
        }

        Surface(
            color = Color(0xAA0B1120),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (participant.isLocal) "You" else participant.displayName,
                    color = HybridTextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (participant.isMuted) {
                    Icon(
                        imageVector = Icons.Rounded.MicOff,
                        contentDescription = "Muted",
                        tint = LithoqCallMutedText,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun AudioCallSurfaceContent(
    state: CallSessionState,
    onMinimize: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onToggleVideo: () -> Unit,
    onEndCall: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bgBrush = remember {
        Brush.verticalGradient(
            colors = listOf(
                HybridCanvasDark,
                Color(0xFF122134),
                LithoqCallDeepBg
            )
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(bgBrush)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top bar: Minimize icon + clean E2EE badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                MinimizeCallIconButton(onClick = onMinimize)

                EndToEndEncryptedBadge()

                Spacer(modifier = Modifier.size(42.dp))
            }

            // Center hero: Avatar + Peer Name + Timer + Waveform
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.weight(1f)
            ) {
                PeerAvatarHero(
                    displayName = state.peerDisplayName,
                    isActive = state.phase == CallPhase.ACTIVE
                )

                Spacer(modifier = Modifier.height(22.dp))

                Text(
                    text = state.peerDisplayName.ifBlank { "Lithoq Call" },
                    color = HybridTextPrimary,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = formatCallSubtitle(state),
                    color = HybridTextSecondary,
                    fontSize = 15.sp,
                    fontFamily = FontFamily.Monospace
                )

                Spacer(modifier = Modifier.height(16.dp))

                if (state.phase == CallPhase.ACTIVE) {
                    VoiceActivityWaveform(isMuted = state.isMuted)
                }
            }

            // Bottom icon-only control dock
            CallControlDock(
                state = state,
                showCameraFlip = false,
                onToggleMute = onToggleMute,
                onToggleSpeaker = onToggleSpeaker,
                onToggleVideo = onToggleVideo,
                onSwitchCamera = {},
                onEndCall = onEndCall
            )
        }
    }
}

@Composable
private fun VideoCallSurfaceContent(
    state: CallSessionState,
    remoteVideoTrack: VideoTrack?,
    eglBaseContext: EglBase.Context?,
    chromeVisible: Boolean,
    onToggleChrome: () -> Unit,
    onAttachVideoSinks: (localSink: SurfaceViewRenderer?, remoteSink: SurfaceViewRenderer?) -> Unit,
    onMinimize: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onToggleVideo: () -> Unit,
    onSwitchCamera: () -> Unit,
    onEndCall: () -> Unit,
    modifier: Modifier = Modifier
) {
    var localRenderer by remember { mutableStateOf<SurfaceViewRenderer?>(null) }
    var remoteRenderer by remember { mutableStateOf<SurfaceViewRenderer?>(null) }

    var pipOffsetX by remember(state.callId) { mutableFloatStateOf(0f) }
    var pipOffsetY by remember(state.callId) { mutableFloatStateOf(0f) }

    LaunchedEffect(localRenderer, remoteRenderer, remoteVideoTrack, state.isLocalVideoEnabled, eglBaseContext) {
        if (eglBaseContext != null) {
            onAttachVideoSinks(
                if (state.isLocalVideoEnabled) localRenderer else null,
                remoteRenderer
            )
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            onAttachVideoSinks(null, null)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF090E1A))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onToggleChrome
            )
    ) {
        // 1. Edge-to-edge remote WebRTC video or avatar fallback
        if (eglBaseContext != null && state.hasRemoteVideo) {
            WebRtcVideoRendererView(
                eglBaseContext = eglBaseContext,
                mirror = false,
                isOverlay = false,
                onRendererReady = { renderer ->
                    if (renderer == null) {
                        onAttachVideoSinks(if (state.isLocalVideoEnabled) localRenderer else null, null)
                    }
                    remoteRenderer = renderer
                },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color(0xFF102E3F), HybridCanvasDark, Color(0xFF08101C))
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                PeerAvatarHero(
                    displayName = state.peerDisplayName,
                    isActive = state.phase == CallPhase.ACTIVE
                )
            }
        }

        // Top & bottom subtle gradient scrim for readability over video
        if (chromeVisible) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color(0xBB090E1A), Color.Transparent)
                        )
                    )
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(160.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color(0xCC090E1A))
                        )
                    )
            )
        }

        // 2. Top chrome + draggable local self-camera PiP
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            AnimatedVisibility(
                visible = chromeVisible,
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(150)),
                modifier = Modifier.align(Alignment.TopStart)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MinimizeCallIconButton(onClick = onMinimize)

                    Surface(
                        color = HybridCanvasDark.copy(alpha = 0.82f),
                        shape = RoundedCornerShape(999.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, HybridBorderDark)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = HybridEmeraldAccent,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "${state.peerDisplayName.ifBlank { "Lithoq" }} • ${formatCallSubtitle(state)}",
                                color = HybridTextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Draggable Self-Camera PiP card in top-end corner
            if (state.isLocalVideoEnabled) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset { IntOffset(pipOffsetX.roundToInt(), pipOffsetY.roundToInt()) }
                        .size(width = 104.dp, height = 146.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(HybridCanopyDark)
                        .border(2.dp, HybridSentGradientEnd.copy(alpha = 0.85f), RoundedCornerShape(18.dp))
                        .pointerInput(state.callId) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                pipOffsetX = (pipOffsetX + dragAmount.x).coerceIn(-600f, 40f)
                                pipOffsetY = (pipOffsetY + dragAmount.y).coerceIn(-40f, 1100f)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (eglBaseContext != null) {
                        WebRtcVideoRendererView(
                            eglBaseContext = eglBaseContext,
                            mirror = true,
                            isOverlay = true,
                            onRendererReady = { renderer ->
                                if (renderer == null) {
                                    onAttachVideoSinks(null, remoteRenderer)
                                }
                                localRenderer = renderer
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text(
                            text = "You",
                            color = HybridTextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            // Bottom icon-only control dock
            AnimatedVisibility(
                visible = chromeVisible,
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(150)),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                CallControlDock(
                    state = state,
                    showCameraFlip = state.isLocalVideoEnabled,
                    onToggleMute = onToggleMute,
                    onToggleSpeaker = onToggleSpeaker,
                    onToggleVideo = onToggleVideo,
                    onSwitchCamera = onSwitchCamera,
                    onEndCall = onEndCall
                )
            }
        }
    }
}

/**
 * Reusable WebRTC [SurfaceViewRenderer] Compose bridge with automatic EglBase initialization
 * and safe native disposal.
 */
@Composable
fun WebRtcVideoRendererView(
    eglBaseContext: EglBase.Context,
    mirror: Boolean,
    isOverlay: Boolean,
    onRendererReady: (SurfaceViewRenderer?) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val renderer = remember(eglBaseContext) {
        SurfaceViewRenderer(context).apply {
            init(eglBaseContext, null)
            setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
            setEnableHardwareScaler(true)
            setMirror(mirror)
            setZOrderMediaOverlay(isOverlay)
        }
    }

    LaunchedEffect(mirror, isOverlay) {
        renderer.setMirror(mirror)
        renderer.setZOrderMediaOverlay(isOverlay)
    }

    DisposableEffect(renderer) {
        onRendererReady(renderer)
        onDispose {
            onRendererReady(null)
            try {
                renderer.clearImage()
                renderer.release()
            } catch (_: Exception) {
            }
        }
    }

    AndroidView(
        factory = { renderer },
        modifier = modifier
    )
}

/**
 * Compact top-of-screen in-app ongoing call strip shown when the call is minimized.
 * Tapping restores the full-screen active call UI immediately, mirroring the OS ongoing notification.
 */
@Composable
fun MinimizedCallBanner(
    state: CallSessionState,
    onReturnToCall: () -> Unit,
    onEndCall: () -> Unit,
    modifier: Modifier = Modifier
) {
    val visible = state.isMinimized && state.phase in setOf(
        CallPhase.OUTGOING_RINGING,
        CallPhase.CONNECTING,
        CallPhase.ACTIVE,
        CallPhase.RECONNECTING
    )
    if (!visible) return

    val transition = rememberInfiniteTransition(label = "minimized_dot_pulse")
    val dotAlpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dot_alpha"
    )

    Surface(
        color = LithoqCallStripBg,
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onReturnToCall)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF34D399).copy(alpha = dotAlpha))
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${state.peerDisplayName.ifBlank { "Ongoing call" }} • ${formatCallSubtitle(state)}",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "End-to-end encrypted • Tap to return",
                        color = Color(0xFFD1FAE5),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Surface(
                color = LithoqCallCrimson,
                shape = CircleShape,
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onEndCall)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.CallEnd,
                        contentDescription = "Hang up",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun MinimizeCallIconButton(onClick: () -> Unit) {
    Surface(
        color = HybridCanopyDark.copy(alpha = 0.88f),
        shape = CircleShape,
        border = androidx.compose.foundation.BorderStroke(1.dp, HybridBorderDark),
        modifier = Modifier
            .size(42.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = "Minimize call",
                tint = HybridTextPrimary,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

@Composable
private fun EndToEndEncryptedBadge() {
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
}

@Composable
private fun PeerAvatarHero(
    displayName: String,
    isActive: Boolean
) {
    val initial = displayName.trim().firstOrNull()?.uppercase() ?: "L"
    val ringColors = if (isActive) {
        listOf(LithoqCallTeal, HybridSentGradientEnd)
    } else {
        listOf(HybridBorderDark, LithoqCallTeal)
    }

    Box(
        modifier = Modifier
            .size(116.dp)
            .clip(CircleShape)
            .background(Brush.linearGradient(ringColors))
            .padding(3.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(HybridCanvasDark),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = initial,
                color = HybridTextPrimary,
                fontSize = 40.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun VoiceActivityWaveform(isMuted: Boolean) {
    val transition = rememberInfiniteTransition(label = "call_voice_wave")
    val bars = listOf(0, 140, 280, 420, 560)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier.height(26.dp)
    ) {
        bars.forEachIndexed { idx, offsetMs ->
            val factor by transition.animateFloat(
                initialValue = if (isMuted) 0.25f else 0.35f,
                targetValue = if (isMuted) 0.25f else 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(
                        durationMillis = 680 + (idx * 70),
                        delayMillis = offsetMs / 2,
                        easing = FastOutSlowInEasing
                    ),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "wave_bar_$idx"
            )
            val barColor = when {
                isMuted -> HybridBorderDark
                idx % 2 == 1 -> HybridEmeraldAccent
                else -> LithoqCallTeal
            }
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height((22f * factor).dp.coerceAtLeast(6.dp))
                    .clip(RoundedCornerShape(999.dp))
                    .background(barColor)
            )
        }
    }
}

@Composable
private fun CallControlDock(
    state: CallSessionState,
    showCameraFlip: Boolean,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onToggleVideo: () -> Unit,
    onSwitchCamera: () -> Unit,
    onEndCall: () -> Unit
) {
    Surface(
        color = HybridCanopyDark.copy(alpha = 0.94f),
        shape = RoundedCornerShape(28.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, HybridBorderDark),
        shadowElevation = 12.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showCameraFlip) {
                CallDockIconButton(
                    icon = Icons.Rounded.Cameraswitch,
                    contentDescription = "Flip camera",
                    active = false,
                    onClick = onSwitchCamera
                )
            }

            val routeIcon = when (state.audioRoute) {
                CallAudioRoute.SPEAKERPHONE -> Icons.AutoMirrored.Rounded.VolumeUp
                CallAudioRoute.BLUETOOTH -> Icons.Rounded.BluetoothAudio
                CallAudioRoute.WIRED_HEADSET -> Icons.Rounded.Headset
                CallAudioRoute.EARPIECE -> Icons.Rounded.PhoneInTalk
            }
            CallDockIconButton(
                icon = routeIcon,
                contentDescription = "Switch audio output",
                active = state.audioRoute != CallAudioRoute.EARPIECE,
                onClick = onToggleSpeaker
            )

            CallDockIconButton(
                icon = if (state.isLocalVideoEnabled) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff,
                contentDescription = "Toggle camera",
                active = state.isLocalVideoEnabled,
                onClick = onToggleVideo
            )

            CallDockIconButton(
                icon = if (state.isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                contentDescription = "Mute microphone",
                active = false,
                alert = state.isMuted,
                onClick = onToggleMute
            )

            Surface(
                color = LithoqCallCrimson,
                shape = CircleShape,
                shadowElevation = 6.dp,
                modifier = Modifier
                    .size(width = 58.dp, height = 48.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onEndCall)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.CallEnd,
                        contentDescription = "End call",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CallDockIconButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    alert: Boolean = false,
    onClick: () -> Unit
) {
    val bgColor = when {
        alert -> LithoqCallCrimson.copy(alpha = 0.22f)
        active -> LithoqCallTeal
        else -> HybridCanvasDark
    }
    val tintColor = when {
        alert -> LithoqCallMutedText
        else -> HybridTextPrimary
    }
    val borderStroke = if (alert) {
        androidx.compose.foundation.BorderStroke(1.dp, LithoqCallCrimson)
    } else {
        null
    }

    Surface(
        color = bgColor,
        shape = CircleShape,
        border = borderStroke,
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tintColor,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

private fun formatCallSubtitle(state: CallSessionState): String {
    if (state.isOnHold) return "On hold"
    return when (state.phase) {
        CallPhase.OUTGOING_RINGING -> "Calling…"
        CallPhase.INCOMING_RINGING -> "Ringing…"
        CallPhase.CONNECTING -> "Connecting…"
        CallPhase.RECONNECTING -> "Reconnecting…"
        CallPhase.ENDED -> state.endReason ?: "Ended"
        CallPhase.ACTIVE -> {
            val totalSec = state.durationSeconds.coerceAtLeast(0L)
            val hours = totalSec / 3600L
            val minutes = (totalSec % 3600L) / 60L
            val seconds = totalSec % 60L
            if (hours > 0L) {
                String.format(java.util.Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
            } else {
                String.format(java.util.Locale.US, "%02d:%02d", minutes, seconds)
            }
        }
        CallPhase.IDLE -> ""
    }
}
