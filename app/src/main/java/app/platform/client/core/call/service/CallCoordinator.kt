package app.platform.client.core.call.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telecom.CallAudioState
import android.telecom.DisconnectCause
import androidx.core.content.ContextCompat
import app.platform.client.core.call.crypto.CallPqxdhKeyAgreement
import app.platform.client.core.call.crypto.CallPqxdhKeyAgreement.DerivedCallSecrets
import app.platform.client.core.call.crypto.CallPqxdhKeyAgreement.InitiatorPendingState
import app.platform.client.core.call.crypto.CallPqxdhKeyAgreement.PqxdhCallInit
import app.platform.client.core.call.crypto.CallPqxdhKeyAgreement.PqxdhCallResponse
import app.platform.client.core.call.crypto.CallSFrameCipher
import app.platform.client.core.call.crypto.GroupCallTreeKemCoordinator
import app.platform.client.core.call.media.CallAudioRoute
import app.platform.client.core.call.media.GroupParticipantState
import app.platform.client.core.call.media.LithoqGroupCallController
import app.platform.client.core.call.media.LithoqWebRtcController
import app.platform.client.core.call.media.SerializableIceCandidate
import app.platform.client.core.call.media.SerializableSdpPayload
import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.database.dao.IdentityKeyDao
import app.platform.client.core.database.dao.PeerIdentityTrustDao
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.database.security.DatabaseAuthRequiredException
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.CallActionRequest
import app.platform.client.core.network.api.IceServerEntry
import app.platform.client.core.network.api.InitiateCallRequest
import app.platform.client.core.network.api.SignalingEnvelope
import app.platform.client.core.network.api.SphinxFileTunnelClient
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.network.websocket.CallSignalingWebSocketClient
import app.platform.client.core.network.websocket.WebSocketConnectionState
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.session.SessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.webrtc.EglBase
import org.webrtc.FrameCryptor.FrameCryptionState
import org.webrtc.PeerConnection.PeerConnectionState
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class CallPhase {
    IDLE,
    INCOMING_RINGING,
    OUTGOING_RINGING,
    CONNECTING,
    ACTIVE,
    RECONNECTING,
    ENDED
}

enum class CallDirection {
    INCOMING,
    OUTGOING
}

enum class CallMode {
    BLIND_WAKEUP,
    ACCOUNT_FANOUT,
    GROUP_SFU_TREEKEM
}

data class CallSessionState(
    val callId: String = "",
    val phase: CallPhase = CallPhase.IDLE,
    val direction: CallDirection = CallDirection.OUTGOING,
    val mode: CallMode = CallMode.ACCOUNT_FANOUT,
    val peerDisplayName: String = "",
    val peerAccountId: String? = null,
    val isVideo: Boolean = false,
    val isLocalVideoEnabled: Boolean = false,
    val isMinimized: Boolean = false,
    val isMuted: Boolean = false,
    val isOnHold: Boolean = false,
    val audioRoute: CallAudioRoute = CallAudioRoute.EARPIECE,
    val connectedAtEpochMs: Long? = null,
    val durationSeconds: Long = 0L,
    val hasRemoteVideo: Boolean = false,
    val statusLabel: String = "End-to-end encrypted",
    val endReason: String? = null,
    val errorMessage: String? = null,
    val groupId: String? = null,
    val localParticipantSlot: String? = null,
    val treekemEpoch: Long = 0L,
    val mediaTopology: String = "P2P_SFRAME",
    val groupParticipants: List<GroupParticipantState> = emptyList()
)

data class IncomingCallSignal(
    val callId: String,
    val mode: CallMode,
    val isVideo: Boolean,
    val peerDisplayName: String,
    val peerAccountId: String? = null,
    val sealedInvite: String? = null,
    val calleeProof: String? = null,
    val wakeupToken: String? = null,
    val groupId: String? = null
)

data class CompletedCallSummary(
    val callId: String,
    val peerAccountId: String?,
    val peerDisplayName: String,
    val direction: CallDirection,
    val isVideo: Boolean,
    val outcome: String,
    val startedAtEpochMs: Long,
    val connectedAtEpochMs: Long?,
    val endedAtEpochMs: Long,
    val durationSeconds: Long
)

interface CallHistorySink {
    fun onCallCompleted(summary: CompletedCallSummary)
}

/**
 * Single Source of Truth Orchestrator for E2EE Voice & Video Calls.
 *
 * Unifies:
 * - Dual-mode `:8084` REST + `/ws/calls` signaling (Option A Blind Wakeup & Option B Account Fan-Out)
 * - Ephemeral X25519 + ML-KEM-1024 + ML-DSA-44 + DTLS-SRTP binding (`CallPqxdhKeyAgreement`)
 * - Hardware/C++ `FrameCryptor` AES-256-GCM SFrame media encryption (`CallSFrameCipher`)
 * - Relay-by-default IP-blinding WebRTC media engine (`LithoqWebRtcController`)
 * - `CallForegroundService` ringing -> active promotion & minimize/restore notification return flow
 * - `LithoqConnectionService` carrier GSM / Bluetooth / Android Auto arbitration
 */
class CallCoordinator private constructor(context: Context) {

    companion object {
        private const val PQXDH_FIXED_FRAME_BYTES = 11_264
        private const val RING_FALLBACK_TIMEOUT_MS = 65_000L
        private const val ICE_BATCH_WINDOW_MS = 100L
        private const val PQXDH_RETRY_INTERVAL_MS = 1_250L
        private val CSPRNG = SecureRandom()

        private val JSON = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
            coerceInputValues = true
        }

        @Volatile
        private var instance: CallCoordinator? = null

        fun getInstance(context: Context): CallCoordinator {
            return instance ?: synchronized(this) {
                instance ?: CallCoordinator(context.applicationContext).also { instance = it }
            }
        }
    }

    @Serializable
    private data class PqxdhWireFrame(
        val kind: String,
        val init: PqxdhCallInit? = null,
        val response: PqxdhCallResponse? = null
    )

    @Serializable
    private data class MediaStatePayload(
        val micMuted: Boolean,
        val videoEnabled: Boolean
    )

    @Serializable
    private data class KeyRatchetPayload(
        val epochIndex: Int
    )

    private val appContext = context.applicationContext
    private val sessionManager = SessionManager.getInstance(appContext)
    private val wsClient = CallSignalingWebSocketClient.getInstance(appContext)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val lifecycleMutex = Mutex()
    private val outboundSequence = AtomicLong(0L)
    private val ratchetEpoch = AtomicInteger(0)

    private val _sessionState = MutableStateFlow(CallSessionState())
    val sessionState: StateFlow<CallSessionState> = _sessionState.asStateFlow()

    private val _remoteVideoTrack = MutableStateFlow<VideoTrack?>(null)
    val remoteVideoTrack: StateFlow<VideoTrack?> = _remoteVideoTrack.asStateFlow()

    private val _groupRemoteVideoTracks = MutableStateFlow<Map<String, VideoTrack>>(emptyMap())
    val groupRemoteVideoTracks: StateFlow<Map<String, VideoTrack>> = _groupRemoteVideoTracks.asStateFlow()

    @Volatile
    private var historySink: CallHistorySink? = null

    private var webRtcController: LithoqWebRtcController? = null
    private var groupCallController: LithoqGroupCallController? = null
    private var groupTreeKemCoordinator: GroupCallTreeKemCoordinator? = null
    private var localParticipantSlot: String? = null
    private var sframeCipher: CallSFrameCipher? = null
    private var initiatorPending: InitiatorPendingState? = null
    private var lastSentInitEnvelope: PqxdhCallInit? = null
    private var cachedIceServers: List<IceServerEntry> = emptyList()
    private var allowDirectP2PForCurrentCall: Boolean = false
    private var callerCapabilityToken: String? = null
    private var calleeProofToken: String? = null
    private var pendingSealedInvite: String? = null
    private var localDtlsFingerprint: String? = null
    private var callStartedAtMs: Long = 0L

    private var envelopeObserverJob: Job? = null
    private var killSwitchObserverJob: Job? = null
    private var wsStateObserverJob: Job? = null
    private var audioRouteObserverJob: Job? = null
    private var audioMuteObserverJob: Job? = null
    private var durationTickerJob: Job? = null
    private var ringTimeoutJob: Job? = null
    private var pqxdhRetryJob: Job? = null
    private var iceBatchFlushJob: Job? = null
    private var groupParticipantsObserverJob: Job? = null
    private var groupVideoTracksObserverJob: Job? = null
    private var groupAudioRouteObserverJob: Job? = null
    private var groupAudioMuteObserverJob: Job? = null
    private val pendingLocalIceBatch = mutableListOf<SerializableIceCandidate>()
    private val pendingGroupIceBatches = ConcurrentHashMap<String, MutableList<SerializableIceCandidate>>()
    private val pendingGroupIceJobs = ConcurrentHashMap<String, Job>()
    private val pendingPreWelcomeGroupEnvelopes = mutableListOf<SignalingEnvelope>()
    private val iceLock = Any()

    init {
        startGlobalSocketObservers()
    }

    fun registerHistorySink(sink: CallHistorySink?) {
        historySink = sink
    }

    fun getEglBaseContext(): EglBase.Context? =
        webRtcController?.getEglBaseContext() ?: groupCallController?.getEglBaseContext()

    fun getGroupEglBaseContext(): EglBase.Context? = groupCallController?.getEglBaseContext()

    fun attachVideoSinks(localSink: VideoSink?, remoteSink: VideoSink?) {
        webRtcController?.attachVideoSinks(localSink, remoteSink)
    }

    fun attachGroupVideoSink(slot: String, sink: VideoSink?) {
        groupCallController?.attachVideoSink(slot, sink)
    }

    suspend fun startOutgoingCall(
        peerDisplayName: String,
        isVideo: Boolean,
        peerAccountId: String? = null,
        wakeupTokens: List<String>? = null,
        sealedInvite: String? = null,
        calleeAuthDigest: String? = null,
        allowDirectP2PForVerifiedContact: Boolean = false
    ): Result<String> = lifecycleMutex.withLock {
        if (_sessionState.value.phase !in setOf(CallPhase.IDLE, CallPhase.ENDED)) {
            return Result.failure(IllegalStateException("Another call is already active."))
        }
        if (!hasRecordAudioPermission()) {
            return Result.failure(SecurityException("Microphone permission required to start a call."))
        }

        cleanupInternal(recordSummary = false, outcomeLabel = "RESET")

        val useBlindMode = !wakeupTokens.isNullOrEmpty()
        val callMode = if (useBlindMode) CallMode.BLIND_WAKEUP else CallMode.ACCOUNT_FANOUT
        if (!useBlindMode && peerAccountId.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("Target peer account or wakeup token is required."))
        }

        when (val securityVerdict = IncomingCallSecurityGuard.evaluateCallSecurity(appContext, peerAccountId, peerDisplayName)) {
            is IncomingCallSecurityVerdict.BlockedCaller ->
                return Result.failure(SecurityException("Unblock contact before placing a call."))
            is IncomingCallSecurityVerdict.KtEquivocationBlocked ->
                return Result.failure(SecurityException("Key Transparency conflict detected: ${securityVerdict.alertMessage}"))
            is IncomingCallSecurityVerdict.UnverifiedKeyChangeBlocked ->
                return Result.failure(SecurityException("Security code changed for ${securityVerdict.peerName}. Verify in chat first."))
            IncomingCallSecurityVerdict.HardLockedOrSessionMissing ->
                return Result.failure(SecurityException("Session locked or unavailable."))
            is IncomingCallSecurityVerdict.Allowed -> {
                if (securityVerdict.deferredUntilUnlock && !useBlindMode) {
                    return Result.failure(SecurityException("Unlock encrypted storage to verify contact before calling."))
                }
            }
        }

        return try {
            val verifiedForDirectP2P = allowDirectP2PForVerifiedContact &&
                BlindCallTokenManager.isPeerVerifiedForDirectP2P(appContext, peerAccountId)
            allowDirectP2PForCurrentCall = verifiedForDirectP2P
            callStartedAtMs = System.currentTimeMillis()
            val controller = createWebRtcController()
            val dtlsFp = controller.prepareIdentityAndFactory()
            localDtlsFingerprint = dtlsFp

            val iceServers = fetchIceServers(anonymous = useBlindMode)
            cachedIceServers = iceServers

            val initiateVoucher = fetchBlindVoucherBestEffort(anonymous = useBlindMode)
            val request = InitiateCallRequest(
                wakeupTokens = if (useBlindMode) wakeupTokens else null,
                targetAccountId = if (useBlindMode) null else peerAccountId,
                sealedInvite = sealedInvite,
                calleeAuthDigest = if (useBlindMode) calleeAuthDigest else null,
                video = isVideo,
                callerDeviceId = if (useBlindMode) null else sessionManager.getDeviceId()
            )
            val initResponse = NetworkModule.executeCall(appContext, anonymous = useBlindMode) { api ->
                api.initiateCall(request, blindVoucher = initiateVoucher)
            }.unwrapOrThrow()

            val callId = initResponse.callId
            callerCapabilityToken = initResponse.callerCapabilityToken

            _sessionState.value = CallSessionState(
                callId = callId,
                phase = CallPhase.OUTGOING_RINGING,
                direction = CallDirection.OUTGOING,
                mode = callMode,
                peerDisplayName = peerDisplayName.ifBlank { "Lithoq Call" },
                peerAccountId = peerAccountId,
                isVideo = isVideo,
                isLocalVideoEnabled = isVideo && hasCameraPermission(),
                audioRoute = if (isVideo) CallAudioRoute.SPEAKERPHONE else CallAudioRoute.EARPIECE,
                statusLabel = "Calling…"
            )

            CallForegroundService.startOrUpdate(appContext)
            LithoqConnectionService.reportOutgoingCall(
                context = appContext,
                callId = callId,
                displayName = peerDisplayName,
                isVideo = isVideo
            )

            wsClient.connect(
                callId = callId,
                slot = "CALLER",
                anonymousMode = useBlindMode,
                callerCapabilityToken = callerCapabilityToken
            )

            startRingTimeout(callId, initResponse.ringTtlSeconds * 1_000L)
            launchOutgoingHandshakeLoop(callId, peerAccountId)
            Result.success(callId)
        } catch (t: Throwable) {
            cleanupInternal(recordSummary = false, outcomeLabel = "FAILED")
            _sessionState.update {
                it.copy(
                    phase = CallPhase.ENDED,
                    endReason = t.message ?: "Unable to start call",
                    errorMessage = t.message
                )
            }
            Result.failure(t)
        }
    }

    fun onIncomingCallSignal(signal: IncomingCallSignal) {
        scope.launch {
            lifecycleMutex.withLock {
                val verdict = IncomingCallSecurityGuard.evaluateCallSecurity(
                    context = appContext,
                    peerAccountId = signal.peerAccountId,
                    candidateDisplayName = signal.peerDisplayName
                )
                val safeDisplayName = when (verdict) {
                    is IncomingCallSecurityVerdict.Allowed -> {
                        if (verdict.deferredUntilUnlock) {
                            "Lithoq"
                        } else {
                            verdict.resolvedDisplayName?.ifBlank { signal.peerDisplayName } ?: signal.peerDisplayName
                        }
                    }
                    is IncomingCallSecurityVerdict.BlockedCaller,
                    is IncomingCallSecurityVerdict.KtEquivocationBlocked,
                    is IncomingCallSecurityVerdict.UnverifiedKeyChangeBlocked,
                    IncomingCallSecurityVerdict.HardLockedOrSessionMissing -> return@withLock
                }

                val current = _sessionState.value
                if (current.phase !in setOf(CallPhase.IDLE, CallPhase.ENDED)) {
                    // Busy on another call: politely reject duplicate ring if Mode B/proof known.
                    if (current.callId != signal.callId) {
                        sendRejectBestEffort(signal.callId, signal.mode == CallMode.BLIND_WAKEUP, signal.calleeProof, "BUSY")
                    }
                    return@withLock
                }

                cleanupInternal(recordSummary = false, outcomeLabel = "RESET")
                callStartedAtMs = System.currentTimeMillis()
                calleeProofToken = signal.calleeProof
                pendingSealedInvite = signal.sealedInvite

                _sessionState.value = CallSessionState(
                    callId = signal.callId,
                    phase = CallPhase.INCOMING_RINGING,
                    direction = CallDirection.INCOMING,
                    mode = signal.mode,
                    peerDisplayName = safeDisplayName.ifBlank {
                        if (signal.mode == CallMode.GROUP_SFU_TREEKEM) "Group Call" else "Lithoq Call"
                    },
                    peerAccountId = signal.peerAccountId,
                    isVideo = signal.isVideo,
                    isLocalVideoEnabled = false,
                    audioRoute = if (signal.isVideo) CallAudioRoute.SPEAKERPHONE else CallAudioRoute.EARPIECE,
                    statusLabel = when {
                        signal.mode == CallMode.GROUP_SFU_TREEKEM && signal.isVideo -> "Incoming encrypted group video call"
                        signal.mode == CallMode.GROUP_SFU_TREEKEM -> "Incoming encrypted group call"
                        signal.isVideo -> "Incoming video call"
                        else -> "Incoming call"
                    },
                    groupId = signal.groupId,
                    mediaTopology = if (signal.mode == CallMode.GROUP_SFU_TREEKEM) "MESH_SFRAME_TREEKEM" else "P2P_SFRAME"
                )

                CallForegroundService.startOrUpdate(appContext)
                LithoqConnectionService.reportIncomingCall(
                    context = appContext,
                    callId = signal.callId,
                    displayName = safeDisplayName.ifBlank { "Lithoq Call" },
                    isVideo = signal.isVideo
                )
                startRingTimeout(signal.callId, RING_FALLBACK_TIMEOUT_MS)
            }
        }
    }

    fun onCallLifecycleSignal(eventType: String, callId: String, reason: String?) {
        scope.launch {
            lifecycleMutex.withLock {
                val current = _sessionState.value
                if (current.callId != callId || current.phase == CallPhase.IDLE || current.phase == CallPhase.ENDED) {
                    return@withLock
                }
                val normalized = eventType.uppercase()
                if (current.mode == CallMode.GROUP_SFU_TREEKEM && normalized == "CALL_REJECT") {
                    return@withLock
                }
                if (normalized == "ACCEPTED_ELSEWHERE" && current.phase != CallPhase.INCOMING_RINGING) {
                    return@withLock
                }
                val outcomeLabel = when (normalized) {
                    "CALL_CANCEL" -> "MISSED"
                    "ACCEPTED_ELSEWHERE" -> "ANSWERED_ELSEWHERE"
                    "CALL_REJECT" -> "DECLINED"
                    else -> "ENDED"
                }
                val friendlyReason = when (normalized) {
                    "ACCEPTED_ELSEWHERE" -> "Answered on another device"
                    "CALL_REJECT" -> "Declined"
                    "CALL_CANCEL" -> "Missed call"
                    else -> reason ?: "Call ended"
                }
                finishCallLocked(outcomeLabel, friendlyReason, DisconnectCause.REMOTE)
            }
        }
    }

    suspend fun answerIncomingCallFromNotification(callId: String? = null): Boolean {
        if (!hasRecordAudioPermission()) {
            restoreFromMinimized()
            return false
        }
        return answerIncomingCall(callId)
    }

    suspend fun answerIncomingCall(callId: String? = null): Boolean = lifecycleMutex.withLock {
        val current = _sessionState.value
        val targetCallId = callId?.takeIf { it.isNotBlank() } ?: current.callId
        if (current.phase != CallPhase.INCOMING_RINGING || current.callId != targetCallId) {
            return false
        }
        if (!hasRecordAudioPermission()) {
            _sessionState.update { it.copy(errorMessage = "Microphone permission required to answer.") }
            return false
        }

        var effectivePeerId = current.peerAccountId
        var effectiveCandidateName = current.peerDisplayName
        var effectiveIsVideo = current.isVideo
        var effectiveGroupId = current.groupId

        if (current.mode == CallMode.GROUP_SFU_TREEKEM) {
            val groupRes = GroupCallTreeKemCoordinator.verifyCompactGroupInvite(appContext, pendingSealedInvite)
            when {
                groupRes.lockedUntilUnlock -> {
                    _sessionState.update {
                        it.copy(errorMessage = "Unlock encrypted storage to verify group call before answering.")
                    }
                    return false
                }
                groupRes.invite == null || (!current.groupId.isNullOrBlank() && groupRes.invite.groupId != current.groupId) -> {
                    finishCallLocked("SECURITY_TERMINATED", "Unable to verify group call invite", DisconnectCause.RESTRICTED)
                    return false
                }
                else -> {
                    val verified = groupRes.invite
                    effectiveGroupId = verified.groupId
                    effectivePeerId = verified.hostAccountId
                    effectiveCandidateName = verified.groupTitle.ifBlank { current.peerDisplayName }
                    effectiveIsVideo = verified.isVideo || current.isVideo
                    _sessionState.update {
                        it.copy(
                            groupId = effectiveGroupId,
                            peerAccountId = effectivePeerId,
                            peerDisplayName = effectiveCandidateName,
                            isVideo = effectiveIsVideo
                        )
                    }
                }
            }
        } else if (current.mode == CallMode.BLIND_WAKEUP && calleeProofToken.isNullOrBlank()) {
            val blindRes = BlindCallTokenManager.resolveIncomingBlindInvite(appContext, pendingSealedInvite)
            when {
                blindRes.lockedUntilUnlock -> {
                    _sessionState.update {
                        it.copy(errorMessage = "Unlock encrypted storage to verify caller before answering.")
                    }
                    return false
                }
                blindRes.verifiedInvite == null -> {
                    finishCallLocked("SECURITY_TERMINATED", "Unable to verify blind call invite", DisconnectCause.RESTRICTED)
                    return false
                }
                else -> {
                    val verified = blindRes.verifiedInvite
                    calleeProofToken = verified.calleeProof
                    effectivePeerId = verified.callerAccountId
                    effectiveCandidateName = verified.callerDisplayName
                    effectiveIsVideo = verified.isVideo || current.isVideo
                    _sessionState.update {
                        it.copy(
                            peerAccountId = effectivePeerId,
                            peerDisplayName = verified.callerDisplayName.ifBlank { it.peerDisplayName },
                            isVideo = effectiveIsVideo
                        )
                    }
                }
            }
        }

        val answerSecurity = IncomingCallSecurityGuard.evaluateCallSecurity(
            context = appContext,
            peerAccountId = effectivePeerId,
            candidateDisplayName = effectiveCandidateName
        )
        when (answerSecurity) {
            is IncomingCallSecurityVerdict.BlockedCaller -> {
                finishCallLocked("BLOCKED", "Blocked caller", DisconnectCause.RESTRICTED)
                return false
            }
            is IncomingCallSecurityVerdict.KtEquivocationBlocked -> {
                _sessionState.update { it.copy(errorMessage = answerSecurity.alertMessage) }
                finishCallLocked("KT_EQUIVOCATION", "Blocked: Key Transparency conflict detected", DisconnectCause.RESTRICTED)
                return false
            }
            is IncomingCallSecurityVerdict.UnverifiedKeyChangeBlocked -> {
                _sessionState.update { it.copy(errorMessage = answerSecurity.notice) }
                finishCallLocked("UNVERIFIED_KEY_CHANGE", "Verify contact safety number first", DisconnectCause.RESTRICTED)
                return false
            }
            IncomingCallSecurityVerdict.HardLockedOrSessionMissing -> {
                finishCallLocked("SECURITY_TERMINATED", "Session locked", DisconnectCause.RESTRICTED)
                return false
            }
            is IncomingCallSecurityVerdict.Allowed -> {
                if (answerSecurity.deferredUntilUnlock) {
                    _sessionState.update {
                        it.copy(errorMessage = "Unlock encrypted storage to verify caller before answering.")
                    }
                    return false
                }
                val refreshedName = answerSecurity.resolvedDisplayName
                if (!refreshedName.isNullOrBlank() && refreshedName != _sessionState.value.peerDisplayName) {
                    _sessionState.update { it.copy(peerDisplayName = refreshedName) }
                }
            }
        }

        if (current.mode == CallMode.GROUP_SFU_TREEKEM) {
            return answerIncomingGroupCallLocked(
                current = current,
                targetCallId = targetCallId,
                groupId = effectiveGroupId ?: "grp-$targetCallId",
                enableVideo = effectiveIsVideo && hasCameraPermission()
            )
        }

        return try {
            ringTimeoutJob?.cancel()
            val callPrefs = CallPrivacyPreferencesManager.getPreferences(appContext)
            allowDirectP2PForCurrentCall = callPrefs.allowDirectP2PForVerifiedContact &&
                BlindCallTokenManager.isPeerVerifiedForDirectP2P(appContext, effectivePeerId)
            val anonymous = current.mode == CallMode.BLIND_WAKEUP
            val controller = createWebRtcController()
            localDtlsFingerprint = controller.prepareIdentityAndFactory()
            cachedIceServers = fetchIceServers(anonymous)

            val acceptBody = CallActionRequest(
                deviceId = if (anonymous) null else sessionManager.getDeviceId(),
                calleeProof = calleeProofToken
            )
            NetworkModule.executeCall(appContext, anonymous = anonymous) { api ->
                api.acceptCall(targetCallId, acceptBody, calleeProofToken)
            }.unwrapOrThrow()

            _sessionState.update {
                it.copy(
                    phase = CallPhase.CONNECTING,
                    isLocalVideoEnabled = it.isVideo && hasCameraPermission(),
                    statusLabel = "Connecting…"
                )
            }
            CallForegroundService.startOrUpdate(appContext)
            LithoqConnectionService.markActive(targetCallId)

            wsClient.connect(
                callId = targetCallId,
                slot = "CALLEE",
                anonymousMode = anonymous,
                calleeProof = calleeProofToken
            )

            scope.launch {
                val connected = withTimeoutOrNull(12_000L) {
                    wsClient.connectionState.first { it == WebSocketConnectionState.CONNECTED }
                    true
                } ?: false
                if (connected) {
                    sendWireFrame(targetCallId, "KEY_RATCHET", PqxdhWireFrame(kind = "CALLEE_READY"))
                } else {
                    lifecycleMutex.withLock {
                        if (_sessionState.value.callId == targetCallId && _sessionState.value.phase == CallPhase.CONNECTING) {
                            finishCallLocked("FAILED", "Signaling connection timed out", DisconnectCause.ERROR)
                        }
                    }
                }
            }
            true
        } catch (t: Throwable) {
            finishCallLocked("FAILED", t.message ?: "Unable to answer call", DisconnectCause.ERROR)
            false
        }
    }

    suspend fun declineIncomingCall(callId: String? = null) = lifecycleMutex.withLock {
        val current = _sessionState.value
        val targetCallId = callId?.takeIf { it.isNotBlank() } ?: current.callId
        if (targetCallId.isBlank() || current.callId != targetCallId) return@withLock

        val anonymous = current.mode == CallMode.BLIND_WAKEUP
        sendRejectBestEffort(targetCallId, anonymous, calleeProofToken, "DECLINED")
        finishCallLocked("DECLINED", "Call declined", DisconnectCause.REJECTED)
    }

    suspend fun startOutgoingGroupCall(
        groupId: String,
        groupDisplayName: String,
        memberAccountIds: List<String>,
        isVideo: Boolean,
        allowDirectP2PForVerifiedGroup: Boolean = false
    ): Result<String> = lifecycleMutex.withLock {
        if (_sessionState.value.phase !in setOf(CallPhase.IDLE, CallPhase.ENDED)) {
            return Result.failure(IllegalStateException("Another call is already active."))
        }
        if (!hasRecordAudioPermission()) {
            return Result.failure(SecurityException("Microphone permission required to start a group call."))
        }

        cleanupInternal(recordSummary = false, outcomeLabel = "RESET")

        val cleanGroupId = groupId.trim()
        val myAccountId = sessionManager.getAccountId()?.trim()?.takeIf { it.isNotBlank() }
            ?: return Result.failure(SecurityException("Account session missing."))
        val myDisplayName = sessionManager.getDisplayName()?.takeIf { it.isNotBlank() }
            ?: sessionManager.getUsername()?.takeIf { it.isNotBlank() }
            ?: "You"
        val recipientAccountIds = memberAccountIds
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.equals(myAccountId, ignoreCase = true) && !it.equals("self", ignoreCase = true) }
            .distinct()
        if (recipientAccountIds.isEmpty()) {
            return Result.failure(IllegalArgumentException("Select at least one other group member to call."))
        }

        when (val securityVerdict = IncomingCallSecurityGuard.evaluateCallSecurity(appContext, null, groupDisplayName)) {
            is IncomingCallSecurityVerdict.KtEquivocationBlocked ->
                return Result.failure(SecurityException("Key Transparency conflict detected: ${securityVerdict.alertMessage}"))
            IncomingCallSecurityVerdict.HardLockedOrSessionMissing ->
                return Result.failure(SecurityException("Session locked or unavailable."))
            is IncomingCallSecurityVerdict.Allowed -> {
                if (securityVerdict.deferredUntilUnlock) {
                    return Result.failure(SecurityException("Unlock encrypted storage before starting a group call."))
                }
            }
            else -> Unit
        }

        return try {
            callStartedAtMs = System.currentTimeMillis()
            val (dsaPriv, dsaPub) = loadLocalSigningKeyPair()
            val ed25519Priv = loadLocalEd25519PrivateKey()
            val persistentDsaPair = loadLocalPersistentMldsaKeyPair()
            val compactInvite = try {
                ed25519Priv?.let { priv ->
                    GroupCallTreeKemCoordinator.buildSignedCompactGroupInvite(
                        callId = cleanGroupId,
                        groupId = cleanGroupId,
                        hostAccountId = myAccountId,
                        groupTitle = groupDisplayName.ifBlank { "Encrypted Group" },
                        isVideo = isVideo,
                        ed25519PrivateKey = priv,
                        mldsaPrivateKey = persistentDsaPair?.first,
                        mldsaPublicKey = persistentDsaPair?.second
                    )
                }
            } finally {
                ed25519Priv?.let { SecureZeroizer.wipe(it) }
                persistentDsaPair?.first?.let { SecureZeroizer.wipe(it) }
            }

            cachedIceServers = fetchIceServers(anonymous = false)
            val initiateVoucher = fetchBlindVoucherBestEffort(anonymous = false)
            val request = InitiateCallRequest(
                targetAccountId = recipientAccountIds.first(),
                sealedInvite = compactInvite,
                video = isVideo,
                callerDeviceId = sessionManager.getDeviceId(),
                groupCall = true,
                groupId = cleanGroupId,
                participantAccountIds = recipientAccountIds,
                maxParticipants = (recipientAccountIds.size + 1).coerceIn(2, 16)
            )
            val initResponse = NetworkModule.executeCall(appContext, anonymous = false) { api ->
                api.initiateCall(request, blindVoucher = initiateVoucher)
            }.unwrapOrThrow()

            val callId = initResponse.callId
            val assignedSlot = initResponse.participantSlot?.ifBlank { "HOST" } ?: "HOST"
            callerCapabilityToken = initResponse.callerCapabilityToken
            localParticipantSlot = assignedSlot

            val tkCoord = GroupCallTreeKemCoordinator(
                callId = callId,
                groupId = cleanGroupId,
                localSlot = assignedSlot,
                localAccountId = myAccountId,
                localDisplayName = myDisplayName,
                localMlDsaPrivateKey = dsaPriv,
                localMlDsaPublicKey = dsaPub
            )
            groupTreeKemCoordinator = tkCoord

            val initialSecrets = tkCoord.initAsHost(appContext)
            val cipher = CallSFrameCipher.createGroupCipher(
                mediaRootKey = initialSecrets.mediaSFrameRootKey,
                ratchetSalt = initialSecrets.mediaRatchetSalt,
                signalingKey = initialSecrets.signalingKey,
                callId = callId
            ) { _, cryptionState ->
                if (cryptionState == FrameCryptionState.KEYRATCHETED) {
                    _sessionState.update { it.copy(statusLabel = "End-to-end encrypted") }
                }
            }
            sframeCipher = cipher

            val enableLocalVideo = isVideo && hasCameraPermission()
            val groupCtrl = createGroupCallController()
            groupCtrl.initializeGroupMedia(
                iceServerEntries = cachedIceServers,
                cipher = cipher,
                mySlot = assignedSlot,
                myDisplayName = myDisplayName,
                enableVideo = enableLocalVideo,
                allowDirectP2PForVerifiedGroup = allowDirectP2PForVerifiedGroup,
                useCbrOpus = CallPrivacyPreferencesManager.getPreferences(appContext).useCbrOpus
            )
            initialSecrets.wipe()
            observeGroupControllerFlows(groupCtrl)

            _sessionState.value = CallSessionState(
                callId = callId,
                phase = CallPhase.OUTGOING_RINGING,
                direction = CallDirection.OUTGOING,
                mode = CallMode.GROUP_SFU_TREEKEM,
                peerDisplayName = groupDisplayName.ifBlank { "Group Call" },
                peerAccountId = null,
                isVideo = isVideo,
                isLocalVideoEnabled = enableLocalVideo,
                audioRoute = if (isVideo) CallAudioRoute.SPEAKERPHONE else CallAudioRoute.EARPIECE,
                statusLabel = "Ringing group (${recipientAccountIds.size})…",
                groupId = cleanGroupId,
                localParticipantSlot = assignedSlot,
                treekemEpoch = tkCoord.getCurrentEpoch().coerceAtLeast(1L),
                mediaTopology = initResponse.mediaTopology,
                groupParticipants = groupCtrl.participants.value
            )

            CallForegroundService.startOrUpdate(appContext)
            LithoqConnectionService.reportOutgoingCall(
                context = appContext,
                callId = callId,
                displayName = groupDisplayName.ifBlank { "Group Call" },
                isVideo = isVideo
            )

            wsClient.connect(
                callId = callId,
                slot = assignedSlot,
                anonymousMode = false,
                callerCapabilityToken = callerCapabilityToken
            )
            startRingTimeout(callId, initResponse.ringTtlSeconds * 1_000L)
            Result.success(callId)
        } catch (t: Throwable) {
            cleanupInternal(recordSummary = false, outcomeLabel = "FAILED")
            _sessionState.update {
                it.copy(
                    phase = CallPhase.ENDED,
                    endReason = t.message ?: "Unable to start group call",
                    errorMessage = t.message
                )
            }
            Result.failure(t)
        }
    }

    suspend fun endCall(reason: String = "Hang up") = lifecycleMutex.withLock {
        val current = _sessionState.value
        if (current.phase == CallPhase.IDLE || current.phase == CallPhase.ENDED) return@withLock

        val anonymous = current.mode == CallMode.BLIND_WAKEUP
        val isCancelable = current.direction == CallDirection.OUTGOING && current.phase == CallPhase.OUTGOING_RINGING

        if (current.mode == CallMode.GROUP_SFU_TREEKEM) {
            try {
                NetworkModule.executeCall(appContext, anonymous = false) { api ->
                    api.leaveGroupCall(
                        callId = current.callId,
                        slot = localParticipantSlot,
                        endForAll = isCancelable,
                        request = CallActionRequest(
                            deviceId = sessionManager.getDeviceId(),
                            reason = reason,
                            calleeProof = calleeProofToken,
                            callerCapabilityToken = callerCapabilityToken
                        ),
                        callerCapabilityToken = callerCapabilityToken,
                        calleeProof = calleeProofToken
                    )
                }
            } catch (_: Exception) {
            }
            val outcome = if (isCancelable) "CANCELLED" else "COMPLETED"
            finishCallLocked(outcome, reason, DisconnectCause.LOCAL)
            return@withLock
        }

        try {
            wsClient.sendHangup(current.callId)
        } catch (_: Exception) {
        }

        try {
            NetworkModule.executeCall(appContext, anonymous = anonymous) { api ->
                val actionBody = CallActionRequest(
                    deviceId = if (anonymous) null else sessionManager.getDeviceId(),
                    reason = reason,
                    calleeProof = calleeProofToken,
                    callerCapabilityToken = callerCapabilityToken
                )
                if (isCancelable) {
                    api.cancelCall(current.callId, actionBody, callerCapabilityToken)
                } else {
                    api.hangupCall(current.callId, actionBody, callerCapabilityToken, calleeProofToken)
                }
            }
        } catch (_: Exception) {
        }

        val outcome = if (isCancelable) "CANCELLED" else "COMPLETED"
        finishCallLocked(outcome, reason, DisconnectCause.LOCAL)
    }

    fun minimizeCall() {
        val phase = _sessionState.value.phase
        if (phase in setOf(CallPhase.CONNECTING, CallPhase.ACTIVE, CallPhase.RECONNECTING, CallPhase.OUTGOING_RINGING)) {
            _sessionState.update { it.copy(isMinimized = true) }
            CallForegroundService.startOrUpdate(appContext)
        }
    }

    fun restoreFromMinimized() {
        _sessionState.update { it.copy(isMinimized = false) }
        val phase = _sessionState.value.phase
        if (phase !in setOf(CallPhase.IDLE, CallPhase.ENDED)) {
            CallForegroundService.startOrUpdate(appContext)
        }
    }

    fun toggleMute() {
        val nextMuted = !_sessionState.value.isMuted
        webRtcController?.setMicMuted(nextMuted)
        groupCallController?.setMicMuted(nextMuted)
        _sessionState.update { it.copy(isMuted = nextMuted) }
        sendMediaStateUpdate()
    }

    fun toggleSpeaker() {
        val routeMgr = webRtcController?.audioRouteManager ?: groupCallController?.audioRouteManager ?: return
        val nextRoute = routeMgr.toggleSpeaker()
        _sessionState.update { it.copy(audioRoute = nextRoute) }
    }

    fun setAudioRoute(route: CallAudioRoute) {
        webRtcController?.audioRouteManager?.setRoute(route)
        groupCallController?.audioRouteManager?.setRoute(route)
        _sessionState.update { it.copy(audioRoute = route) }
    }

    fun toggleVideo() {
        val current = _sessionState.value
        val nextEnabled = !current.isLocalVideoEnabled
        if (nextEnabled && !hasCameraPermission()) {
            _sessionState.update { it.copy(errorMessage = "Camera permission required for video.") }
            return
        }
        webRtcController?.setVideoEnabled(nextEnabled)
        groupCallController?.setVideoEnabled(nextEnabled)
        _sessionState.update {
            it.copy(
                isVideo = current.isVideo || nextEnabled,
                isLocalVideoEnabled = nextEnabled
            )
        }
        CallForegroundService.startOrUpdate(appContext)
        sendMediaStateUpdate()
    }

    fun switchCamera() {
        webRtcController?.switchCamera()
        groupCallController?.switchCamera()
    }

    fun ratchetSessionKey() {
        val current = _sessionState.value
        val cipher = sframeCipher ?: return
        if (current.phase != CallPhase.ACTIVE) return

        val nextEpoch = ratchetEpoch.incrementAndGet()
        cipher.ratchetMediaEpoch(nextEpoch)
        val seq = outboundSequence.incrementAndGet()
        val encrypted = cipher.encryptSignalingPayload(
            messageType = "KEY_RATCHET",
            sequence = seq,
            plaintextUtf8 = JSON.encodeToString(KeyRatchetPayload(nextEpoch))
        )
        wsClient.sendEnvelope(current.callId, "KEY_RATCHET", encrypted, explicitSequence = seq)
    }

    fun onTelecomShowIncomingUi(callId: String) {
        CallForegroundService.startOrUpdate(appContext)
    }

    fun onTelecomUiFallbackRequired(callId: String) {
        CallForegroundService.startOrUpdate(appContext)
    }

    fun onTelecomAnswer(callId: String, isVideo: Boolean) {
        scope.launch {
            answerIncomingCall(callId)
        }
    }

    fun onTelecomReject(callId: String) {
        scope.launch {
            declineIncomingCall(callId)
        }
    }

    fun onTelecomDisconnect(callId: String, reason: String) {
        scope.launch {
            endCall(reason)
        }
    }

    fun onTelecomHoldChanged(callId: String, onHold: Boolean) {
        if (_sessionState.value.callId != callId) return
        webRtcController?.setMicMuted(onHold || _sessionState.value.isMuted)
        groupCallController?.setMicMuted(onHold || _sessionState.value.isMuted)
        _sessionState.update {
            it.copy(
                isOnHold = onHold,
                statusLabel = if (onHold) "On hold" else "End-to-end encrypted"
            )
        }
    }

    @Suppress("DEPRECATION")
    fun onTelecomAudioStateChanged(callId: String, state: CallAudioState) {
        if (_sessionState.value.callId != callId) return
        val mapped = when (state.route) {
            CallAudioState.ROUTE_BLUETOOTH -> CallAudioRoute.BLUETOOTH
            CallAudioState.ROUTE_SPEAKER -> CallAudioRoute.SPEAKERPHONE
            CallAudioState.ROUTE_WIRED_HEADSET -> CallAudioRoute.WIRED_HEADSET
            else -> CallAudioRoute.EARPIECE
        }
        _sessionState.update { it.copy(audioRoute = mapped) }
    }

    private fun startGlobalSocketObservers() {
        envelopeObserverJob?.cancel()
        envelopeObserverJob = scope.launch {
            wsClient.incomingEnvelopes.collect { envelope ->
                handleIncomingEnvelope(envelope)
            }
        }

        killSwitchObserverJob?.cancel()
        killSwitchObserverJob = scope.launch {
            wsClient.killSwitchEvents.collect { reason ->
                lifecycleMutex.withLock {
                    finishCallLocked("SECURITY_TERMINATED", reason, DisconnectCause.RESTRICTED)
                }
            }
        }

        wsStateObserverJob?.cancel()
        wsStateObserverJob = scope.launch {
            wsClient.connectionState.collect { wsState ->
                if (wsState == WebSocketConnectionState.REVOKED_OR_TOMBSTONED) {
                    lifecycleMutex.withLock {
                        finishCallLocked("SECURITY_TERMINATED", "Session revoked", DisconnectCause.RESTRICTED)
                    }
                }
            }
        }
    }

    private fun launchOutgoingHandshakeLoop(callId: String, peerAccountId: String?) {
        pqxdhRetryJob?.cancel()
        pqxdhRetryJob = scope.launch {
            val connected = withTimeoutOrNull(15_000L) {
                wsClient.connectionState.first { it == WebSocketConnectionState.CONNECTED }
                true
            } ?: false
            if (!connected) {
                lifecycleMutex.withLock {
                    if (_sessionState.value.callId == callId && _sessionState.value.phase == CallPhase.OUTGOING_RINGING) {
                        finishCallLocked("FAILED", "Unable to reach signaling relay", DisconnectCause.ERROR)
                    }
                }
                return@launch
            }

            val dtlsFp = localDtlsFingerprint ?: return@launch
            val (dsaPriv, dsaPub) = loadLocalSigningKeyPair()
            val peerPrekeyKem = loadPeerMlKemPublicKey(peerAccountId)
            val (initMsg, pending) = CallPqxdhKeyAgreement.beginInitiatorHandshake(
                callId = callId,
                localDtlsFingerprint = dtlsFp,
                callerMlDsaPrivateKey = dsaPriv,
                callerMlDsaPublicKey = dsaPub,
                recipientPrekeyMlKemPublic = peerPrekeyKem
            )
            initiatorPending?.wipe()
            initiatorPending = pending
            lastSentInitEnvelope = initMsg

            while (isActive && _sessionState.value.callId == callId && sframeCipher == null) {
                sendWireFrame(callId, "PQXDH_INIT", PqxdhWireFrame(kind = "INIT", init = initMsg))
                delay(PQXDH_RETRY_INTERVAL_MS)
            }
        }
    }

    private suspend fun handleIncomingEnvelope(envelope: SignalingEnvelope) {
        val current = _sessionState.value
        if (current.callId.isBlank() || envelope.callId != current.callId) return

        when (envelope.messageType.uppercase()) {
            "HANGUP" -> {
                if (current.mode == CallMode.GROUP_SFU_TREEKEM) {
                    val leftSlot = envelope.senderSlot?.takeIf { it.isNotBlank() }
                    if (leftSlot != null && leftSlot != localParticipantSlot) {
                        handleGroupParticipantLeft(leftSlot, reason = envelope.reason)
                    }
                    return
                }
                lifecycleMutex.withLock {
                    finishCallLocked("COMPLETED", "Ended by peer", DisconnectCause.REMOTE)
                }
            }

            "PARTICIPANT_JOIN" -> {
                if (current.mode == CallMode.GROUP_SFU_TREEKEM) {
                    handleGroupParticipantJoin(envelope)
                }
            }

            "TREEKEM_WELCOME" -> {
                if (current.mode == CallMode.GROUP_SFU_TREEKEM) {
                    handleGroupTreeKemWelcome(envelope)
                }
            }

            "TREEKEM_COMMIT" -> {
                if (current.mode == CallMode.GROUP_SFU_TREEKEM) {
                    handleGroupTreeKemCommit(envelope)
                }
            }

            "PARTICIPANT_LEFT" -> {
                if (current.mode == CallMode.GROUP_SFU_TREEKEM) {
                    val leftSlot = envelope.senderSlot?.takeIf { it.isNotBlank() } ?: return
                    handleGroupParticipantLeft(leftSlot, reason = envelope.reason)
                }
            }

            "PQXDH_INIT" -> {
                val b64 = envelope.paddedCiphertextB64 ?: return
                val frame = decodePaddedWireFrame(b64) ?: return
                if (frame.kind == "INIT" && frame.init != null && current.direction == CallDirection.INCOMING) {
                    handleCalleeReceivedInit(frame.init)
                } else if (frame.kind == "RESPONSE" && frame.response != null && current.direction == CallDirection.OUTGOING) {
                    handleCallerReceivedResponse(frame.response)
                }
            }

            "KEY_RATCHET" -> {
                val b64 = envelope.paddedCiphertextB64 ?: return
                val activeCipher = sframeCipher
                if (activeCipher == null) {
                    val frame = decodePaddedWireFrame(b64)
                    if (frame?.kind == "CALLEE_READY" && current.direction == CallDirection.OUTGOING) {
                        val cachedInit = lastSentInitEnvelope
                        if (cachedInit != null) {
                            sendWireFrame(current.callId, "PQXDH_INIT", PqxdhWireFrame(kind = "INIT", init = cachedInit))
                        }
                    }
                } else {
                    val jsonText = activeCipher.decryptSignalingPayload("KEY_RATCHET", envelope.sequence, b64)
                    val ratchet = JSON.decodeFromString<KeyRatchetPayload>(jsonText)
                    activeCipher.ratchetMediaEpoch(ratchet.epochIndex)
                }
            }

            "SDP_OFFER" -> {
                val activeCipher = sframeCipher
                if (activeCipher == null) {
                    if (current.mode == CallMode.GROUP_SFU_TREEKEM) enqueuePreWelcomeEnvelope(envelope)
                    return
                }
                val b64 = envelope.paddedCiphertextB64 ?: return
                val jsonText = activeCipher.decryptSignalingPayload("SDP_OFFER", envelope.sequence, b64)
                val sdpPayload = JSON.decodeFromString<SerializableSdpPayload>(jsonText)
                if (current.mode == CallMode.GROUP_SFU_TREEKEM) {
                    val remoteSlot = envelope.senderSlot?.takeIf { it.isNotBlank() } ?: return
                    groupCallController?.applyRemoteSdp(remoteSlot, sdpPayload)
                } else {
                    webRtcController?.applyRemoteDescriptionAndMaybeAnswer(sdpPayload, sendAnswer = true)
                }
            }

            "SDP_ANSWER" -> {
                val activeCipher = sframeCipher
                if (activeCipher == null) {
                    if (current.mode == CallMode.GROUP_SFU_TREEKEM) enqueuePreWelcomeEnvelope(envelope)
                    return
                }
                val b64 = envelope.paddedCiphertextB64 ?: return
                val jsonText = activeCipher.decryptSignalingPayload("SDP_ANSWER", envelope.sequence, b64)
                val sdpPayload = JSON.decodeFromString<SerializableSdpPayload>(jsonText)
                if (current.mode == CallMode.GROUP_SFU_TREEKEM) {
                    val remoteSlot = envelope.senderSlot?.takeIf { it.isNotBlank() } ?: return
                    groupCallController?.applyRemoteSdp(remoteSlot, sdpPayload)
                } else {
                    webRtcController?.applyRemoteDescriptionAndMaybeAnswer(sdpPayload, sendAnswer = false)
                }
            }

            "ICE_BATCH" -> {
                val activeCipher = sframeCipher
                if (activeCipher == null) {
                    if (current.mode == CallMode.GROUP_SFU_TREEKEM) enqueuePreWelcomeEnvelope(envelope)
                    return
                }
                val b64 = envelope.paddedCiphertextB64 ?: return
                val jsonText = activeCipher.decryptSignalingPayload("ICE_BATCH", envelope.sequence, b64)
                val candidates = JSON.decodeFromString<List<SerializableIceCandidate>>(jsonText)
                if (current.mode == CallMode.GROUP_SFU_TREEKEM) {
                    val remoteSlot = envelope.senderSlot?.takeIf { it.isNotBlank() } ?: return
                    val gCtrl = groupCallController ?: return
                    for (candidate in candidates) {
                        gCtrl.addRemoteIceCandidate(remoteSlot, candidate)
                    }
                } else {
                    val controller = webRtcController ?: return
                    for (candidate in candidates) {
                        controller.addRemoteIceCandidate(candidate)
                    }
                }
            }

            "MEDIA_STATE" -> {
                val activeCipher = sframeCipher
                if (activeCipher == null) {
                    if (current.mode == CallMode.GROUP_SFU_TREEKEM) enqueuePreWelcomeEnvelope(envelope)
                    return
                }
                val b64 = envelope.paddedCiphertextB64 ?: return
                val jsonText = activeCipher.decryptSignalingPayload("MEDIA_STATE", envelope.sequence, b64)
                val mediaState = JSON.decodeFromString<MediaStatePayload>(jsonText)
                if (current.mode == CallMode.GROUP_SFU_TREEKEM) {
                    val remoteSlot = envelope.senderSlot?.takeIf { it.isNotBlank() } ?: return
                    groupCallController?.updateRemoteMediaState(remoteSlot, mediaState.micMuted, mediaState.videoEnabled)
                }
                _sessionState.update { it.copy(hasRemoteVideo = mediaState.videoEnabled || it.hasRemoteVideo) }
            }
        }
    }

    private suspend fun handleCalleeReceivedInit(init: PqxdhCallInit) = lifecycleMutex.withLock {
        val current = _sessionState.value
        if (current.callId != init.callId || sframeCipher != null) return@withLock

        val controller = webRtcController ?: return@withLock
        val dtlsFp = localDtlsFingerprint ?: return@withLock
        val (dsaPriv, dsaPub, localKyberPriv) = loadLocalCryptoKeys(requireUnlocked = current.mode == CallMode.ACCOUNT_FANOUT)
        val expectedCallerDsaPub = loadPeerMlDsaPublicKey(current.peerAccountId, current.mode == CallMode.ACCOUNT_FANOUT)

        val (responseMsg, secrets) = CallPqxdhKeyAgreement.respondToInitiatorHandshake(
            init = init,
            calleeDtlsFingerprint = dtlsFp,
            calleeMlDsaPrivateKey = dsaPriv,
            calleeMlDsaPublicKey = dsaPub,
            expectedCallerMlDsaPublicKey = expectedCallerDsaPub,
            localPrekeyMlKemPrivateKey = localKyberPriv
        )

        installCipherAndStartMediaLocked(current.callId, "CALLEE", secrets, controller, current.isLocalVideoEnabled)
        secrets.wipe()
        sendWireFrame(current.callId, "PQXDH_INIT", PqxdhWireFrame(kind = "RESPONSE", response = responseMsg))
    }

    private suspend fun handleCallerReceivedResponse(response: PqxdhCallResponse) = lifecycleMutex.withLock {
        val current = _sessionState.value
        val pending = initiatorPending ?: return@withLock
        val initMsg = lastSentInitEnvelope ?: return@withLock
        if (current.callId != response.callId || sframeCipher != null) return@withLock

        pqxdhRetryJob?.cancel()
        ringTimeoutJob?.cancel()

        val controller = webRtcController ?: return@withLock
        val expectedCalleeDsaPub = loadPeerMlDsaPublicKey(current.peerAccountId, current.mode == CallMode.ACCOUNT_FANOUT)

        val secrets = CallPqxdhKeyAgreement.finishInitiatorHandshake(
            pending = pending,
            response = response,
            initSignatureB64 = initMsg.signatureB64,
            expectedCalleeMlDsaPublicKey = expectedCalleeDsaPub
        )
        pending.wipe()
        initiatorPending = null

        _sessionState.update {
            it.copy(phase = CallPhase.CONNECTING, statusLabel = "Connecting…")
        }
        CallForegroundService.startOrUpdate(appContext)
        LithoqConnectionService.markActive(current.callId)

        installCipherAndStartMediaLocked(current.callId, "CALLER", secrets, controller, current.isLocalVideoEnabled)
        secrets.wipe()
        controller.createOffer()
    }

    private fun installCipherAndStartMediaLocked(
        callId: String,
        slot: String,
        secrets: DerivedCallSecrets,
        controller: LithoqWebRtcController,
        enableVideo: Boolean
    ) {
        val cipher = CallSFrameCipher.create(secrets, callId) { _, cryptionState ->
            if (cryptionState == FrameCryptionState.KEYRATCHETED) {
                _sessionState.update { it.copy(statusLabel = "End-to-end encrypted") }
            }
        }
        sframeCipher = cipher

        controller.initializeSession(
            iceServerEntries = cachedIceServers,
            cipher = cipher,
            localSlot = slot,
            enableVideo = enableVideo,
            allowDirectP2PForVerifiedContact = allowDirectP2PForCurrentCall,
            useCbrOpus = CallPrivacyPreferencesManager.getPreferences(appContext).useCbrOpus
        )

        audioRouteObserverJob?.cancel()
        audioRouteObserverJob = scope.launch {
            controller.audioRouteManager.activeRoute.collect { route ->
                _sessionState.update { it.copy(audioRoute = route) }
            }
        }
        audioMuteObserverJob?.cancel()
        audioMuteObserverJob = scope.launch {
            controller.audioRouteManager.isMuted.collect { muted ->
                _sessionState.update { it.copy(isMuted = muted) }
            }
        }
    }

    private fun createWebRtcController(): LithoqWebRtcController {
        val controller = LithoqWebRtcController(
            context = appContext,
            callbacks = object : LithoqWebRtcController.Listener {
                override fun onLocalSessionDescriptionCreated(sdp: SerializableSdpPayload) {
                    val activeCallId = _sessionState.value.callId
                    val cipher = sframeCipher ?: return
                    val msgType = if (sdp.type.equals("offer", ignoreCase = true)) "SDP_OFFER" else "SDP_ANSWER"
                    val seq = outboundSequence.incrementAndGet()
                    val encrypted = cipher.encryptSignalingPayload(
                        messageType = msgType,
                        sequence = seq,
                        plaintextUtf8 = JSON.encodeToString(sdp)
                    )
                    wsClient.sendEnvelope(activeCallId, msgType, encrypted, explicitSequence = seq)
                }

                override fun onLocalIceCandidate(candidate: SerializableIceCandidate) {
                    synchronized(iceLock) {
                        pendingLocalIceBatch.add(candidate)
                        if (iceBatchFlushJob?.isActive != true) {
                            iceBatchFlushJob = scope.launch {
                                delay(ICE_BATCH_WINDOW_MS)
                                flushLocalIceBatch()
                            }
                        }
                    }
                }

                override fun onPeerConnectionStateChanged(state: PeerConnectionState) {
                    scope.launch {
                        handlePeerConnectionStateChanged(state)
                    }
                }

                override fun onRemoteVideoTrackReady(track: VideoTrack) {
                    _remoteVideoTrack.value = track
                    _sessionState.update { it.copy(hasRemoteVideo = true, isVideo = true) }
                }

                override fun onMediaSecurityFault(reason: String) {
                    scope.launch {
                        lifecycleMutex.withLock {
                            finishCallLocked("FAILED", reason, DisconnectCause.ERROR)
                        }
                    }
                }
            }
        )
        webRtcController = controller
        return controller
    }

    private fun flushLocalIceBatch() {
        val snapshot: List<SerializableIceCandidate>
        synchronized(iceLock) {
            if (pendingLocalIceBatch.isEmpty()) return
            snapshot = pendingLocalIceBatch.toList()
            pendingLocalIceBatch.clear()
        }
        val activeCallId = _sessionState.value.callId
        val cipher = sframeCipher ?: return
        val seq = outboundSequence.incrementAndGet()
        val encrypted = cipher.encryptSignalingPayload(
            messageType = "ICE_BATCH",
            sequence = seq,
            plaintextUtf8 = JSON.encodeToString(snapshot)
        )
        wsClient.sendEnvelope(activeCallId, "ICE_BATCH", encrypted, explicitSequence = seq)
    }

    private suspend fun handlePeerConnectionStateChanged(state: PeerConnectionState) {
        lifecycleMutex.withLock {
            val current = _sessionState.value
            if (current.phase == CallPhase.IDLE || current.phase == CallPhase.ENDED) return@withLock

            when (state) {
                PeerConnectionState.CONNECTED -> {
                    ringTimeoutJob?.cancel()
                    val connectedAt = current.connectedAtEpochMs ?: System.currentTimeMillis()
                    _sessionState.update {
                        it.copy(
                            phase = CallPhase.ACTIVE,
                            connectedAtEpochMs = connectedAt,
                            statusLabel = "End-to-end encrypted"
                        )
                    }
                    startDurationTicker(current.callId, connectedAt)
                    CallForegroundService.startOrUpdate(appContext)
                    LithoqConnectionService.markActive(current.callId)
                }

                PeerConnectionState.DISCONNECTED -> {
                    if (current.phase == CallPhase.ACTIVE) {
                        _sessionState.update {
                            it.copy(phase = CallPhase.RECONNECTING, statusLabel = "Reconnecting…")
                        }
                    }
                }

                PeerConnectionState.FAILED, PeerConnectionState.CLOSED -> {
                    finishCallLocked("FAILED", "Media connection lost", DisconnectCause.ERROR)
                }

                else -> Unit
            }
        }
    }

    private fun startDurationTicker(callId: String, connectedAtMs: Long) {
        if (durationTickerJob?.isActive == true) return
        durationTickerJob = scope.launch {
            while (isActive) {
                val cur = _sessionState.value
                if (cur.callId != callId || cur.phase !in setOf(CallPhase.ACTIVE, CallPhase.RECONNECTING)) break
                val elapsed = ((System.currentTimeMillis() - connectedAtMs) / 1000L).coerceAtLeast(0L)
                _sessionState.update { it.copy(durationSeconds = elapsed) }
                delay(1_000L)
            }
        }
    }

    private fun startRingTimeout(callId: String, ttlMs: Long) {
        ringTimeoutJob?.cancel()
        ringTimeoutJob = scope.launch {
            delay(ttlMs.coerceIn(15_000L, 180_000L))
            lifecycleMutex.withLock {
                val cur = _sessionState.value
                if (cur.callId == callId && cur.phase in setOf(CallPhase.INCOMING_RINGING, CallPhase.OUTGOING_RINGING)) {
                    val outcome = if (cur.direction == CallDirection.INCOMING) "MISSED" else "NO_ANSWER"
                    val label = if (cur.direction == CallDirection.INCOMING) "Missed call" else "No answer"
                    finishCallLocked(outcome, label, DisconnectCause.MISSED)
                }
            }
        }
    }

    private fun finishCallLocked(outcome: String, reason: String, disconnectCauseCode: Int) {
        val snapshot = _sessionState.value
        val activeCallId = snapshot.callId
        cleanupInternal(recordSummary = activeCallId.isNotBlank(), outcomeLabel = outcome)

        if (activeCallId.isNotBlank()) {
            LithoqConnectionService.markEnded(activeCallId, disconnectCauseCode)
        }
        CallForegroundService.stop(appContext)

        _sessionState.value = snapshot.copy(
            phase = CallPhase.ENDED,
            isMinimized = false,
            endReason = reason,
            statusLabel = reason
        )
    }

    private fun cleanupInternal(recordSummary: Boolean, outcomeLabel: String) {
        val snapshot = _sessionState.value
        if (recordSummary && snapshot.callId.isNotBlank()) {
            val endedAt = System.currentTimeMillis()
            val duration = snapshot.connectedAtEpochMs?.let { ((endedAt - it) / 1000L).coerceAtLeast(0L) } ?: 0L
            historySink?.onCallCompleted(
                CompletedCallSummary(
                    callId = snapshot.callId,
                    peerAccountId = snapshot.peerAccountId,
                    peerDisplayName = snapshot.peerDisplayName,
                    direction = snapshot.direction,
                    isVideo = snapshot.isVideo,
                    outcome = outcomeLabel,
                    startedAtEpochMs = if (callStartedAtMs > 0L) callStartedAtMs else endedAt,
                    connectedAtEpochMs = snapshot.connectedAtEpochMs,
                    endedAtEpochMs = endedAt,
                    durationSeconds = duration
                )
            )
        }

        ringTimeoutJob?.cancel()
        ringTimeoutJob = null
        pqxdhRetryJob?.cancel()
        pqxdhRetryJob = null
        durationTickerJob?.cancel()
        durationTickerJob = null
        audioRouteObserverJob?.cancel()
        audioRouteObserverJob = null
        audioMuteObserverJob?.cancel()
        audioMuteObserverJob = null
        iceBatchFlushJob?.cancel()
        iceBatchFlushJob = null
        groupParticipantsObserverJob?.cancel()
        groupParticipantsObserverJob = null
        groupVideoTracksObserverJob?.cancel()
        groupVideoTracksObserverJob = null
        groupAudioRouteObserverJob?.cancel()
        groupAudioRouteObserverJob = null
        groupAudioMuteObserverJob?.cancel()
        groupAudioMuteObserverJob = null
        pendingGroupIceJobs.values.forEach { it.cancel() }
        pendingGroupIceJobs.clear()
        synchronized(iceLock) {
            pendingLocalIceBatch.clear()
            pendingGroupIceBatches.clear()
            pendingPreWelcomeGroupEnvelopes.clear()
        }

        try { wsClient.disconnect("Call ended") } catch (_: Exception) {}
        try { webRtcController?.shutdown() } catch (_: Exception) {}
        webRtcController = null
        try { groupCallController?.shutdown() } catch (_: Exception) {}
        groupCallController = null
        _remoteVideoTrack.value = null
        _groupRemoteVideoTracks.value = emptyMap()

        try { groupTreeKemCoordinator?.wipe() } catch (_: Exception) {}
        groupTreeKemCoordinator = null
        localParticipantSlot = null
        try { sframeCipher?.wipe() } catch (_: Exception) {}
        sframeCipher = null
        try { initiatorPending?.wipe() } catch (_: Exception) {}
        initiatorPending = null
        lastSentInitEnvelope = null

        callerCapabilityToken = null
        calleeProofToken = null
        pendingSealedInvite = null
        localDtlsFingerprint = null
        cachedIceServers = emptyList()
        outboundSequence.set(0L)
        ratchetEpoch.set(0)
        callStartedAtMs = 0L
    }

    private fun sendMediaStateUpdate() {
        val cur = _sessionState.value
        val cipher = sframeCipher ?: return
        val seq = outboundSequence.incrementAndGet()
        val encrypted = cipher.encryptSignalingPayload(
            messageType = "MEDIA_STATE",
            sequence = seq,
            plaintextUtf8 = JSON.encodeToString(
                MediaStatePayload(micMuted = cur.isMuted, videoEnabled = cur.isLocalVideoEnabled)
            )
        )
        wsClient.sendEnvelope(cur.callId, "MEDIA_STATE", encrypted, explicitSequence = seq)
    }

    private suspend fun sendRejectBestEffort(
        callId: String,
        anonymous: Boolean,
        calleeProof: String?,
        reason: String
    ) {
        try {
            NetworkModule.executeCall(appContext, anonymous = anonymous) { api ->
                api.rejectCall(
                    callId = callId,
                    request = CallActionRequest(
                        deviceId = if (anonymous) null else sessionManager.getDeviceId(),
                        reason = reason,
                        calleeProof = calleeProof
                    ),
                    calleeProof = calleeProof
                )
            }
        } catch (_: Exception) {
        }
    }

    private suspend fun fetchBlindVoucherBestEffort(anonymous: Boolean): String? {
        if (!anonymous) return null
        return try {
            SphinxFileTunnelClient.fetchUnlinkedBlindVoucher(appContext)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun fetchIceServers(anonymous: Boolean): List<IceServerEntry> {
        val iceVoucher = fetchBlindVoucherBestEffort(anonymous)
        val resp = NetworkModule.executeCall(appContext, anonymous = anonymous) { api ->
            api.getIceServers(includePublicStun = false, blindVoucher = iceVoucher)
        }.unwrapOrThrow()
        return resp.iceServers
    }

    private fun <T> NetworkResult<T>.unwrapOrThrow(): T = when (this) {
        is NetworkResult.Success -> data
        is NetworkResult.Failure -> throw IllegalStateException(message)
    }

    private fun sendWireFrame(callId: String, messageType: String, frame: PqxdhWireFrame) {
        val rawJson = JSON.encodeToString(frame).toByteArray(StandardCharsets.UTF_8)
        require(rawJson.size <= PQXDH_FIXED_FRAME_BYTES - 4) {
            "PQXDH wire frame exceeded fixed bucket (${rawJson.size} bytes)."
        }
        val bucket = ByteArray(PQXDH_FIXED_FRAME_BYTES)
        CSPRNG.nextBytes(bucket)
        ByteBuffer.wrap(bucket).putInt(rawJson.size)
        System.arraycopy(rawJson, 0, bucket, 4, rawJson.size)
        val paddedB64 = Base64.getEncoder().encodeToString(bucket)
        val seq = outboundSequence.incrementAndGet()
        wsClient.sendEnvelope(callId, messageType, paddedB64, explicitSequence = seq)
    }

    private fun decodePaddedWireFrame(paddedB64: String): PqxdhWireFrame? {
        return try {
            val raw = Base64.getDecoder().decode(paddedB64.trim())
            if (raw.size < 4) return null
            val len = ByteBuffer.wrap(raw, 0, 4).int
            if (len <= 0 || 4 + len > raw.size) return null
            val jsonText = String(raw, 4, len, StandardCharsets.UTF_8)
            JSON.decodeFromString<PqxdhWireFrame>(jsonText)
        } catch (_: Exception) {
            null
        }
    }

    private fun loadLocalSigningKeyPair(): Pair<ByteArray, ByteArray> {
        val (priv, pub, _) = loadLocalCryptoKeys(requireUnlocked = false)
        return priv to pub
    }

    private fun loadLocalCryptoKeys(requireUnlocked: Boolean = false): Triple<ByteArray, ByteArray, ByteArray?> {
        try {
            val db = LithoqDatabase.getInstance(appContext).openWritableDatabase(appContext)
            val record = IdentityKeyDao(db).getIdentityKeys()
            val priv = record?.mldsaPrivateKey
            val pub = record?.mldsaPublicKey
            val kyberPriv = record?.kyberPrivateKey?.takeIf { it.isNotEmpty() }
            if (priv != null && priv.isNotEmpty() && pub != null && pub.isNotEmpty()) {
                return Triple(priv, pub, kyberPriv)
            }
        } catch (authEx: DatabaseAuthRequiredException) {
            if (requireUnlocked) throw SecurityException("Encrypted identity keys locked", authEx)
        } catch (_: Exception) {
        }
        val ephemeral = MlDsaEngine.generateKeyPair()
        return Triple(ephemeral.privateKey, ephemeral.publicKey, null)
    }

    private fun loadLocalEd25519PrivateKey(): ByteArray? {
        return try {
            val db = LithoqDatabase.getInstance(appContext).openWritableDatabase(appContext)
            IdentityKeyDao(db).getIdentityKeys()?.ed25519PrivateKey?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    private fun loadLocalPersistentMldsaKeyPair(): Pair<ByteArray, ByteArray>? {
        return try {
            val db = LithoqDatabase.getInstance(appContext).openWritableDatabase(appContext)
            val record = IdentityKeyDao(db).getIdentityKeys() ?: return null
            val priv = record.mldsaPrivateKey?.takeIf { it.isNotEmpty() } ?: return null
            val pub = record.mldsaPublicKey?.takeIf { it.isNotEmpty() } ?: return null
            priv to pub
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun answerIncomingGroupCallLocked(
        current: CallSessionState,
        targetCallId: String,
        groupId: String,
        enableVideo: Boolean
    ): Boolean {
        return try {
            ringTimeoutJob?.cancel()
            cachedIceServers = fetchIceServers(anonymous = false)

            val joinResp = NetworkModule.executeCall(appContext, anonymous = false) { api ->
                api.joinGroupCall(
                    callId = targetCallId,
                    request = CallActionRequest(
                        deviceId = sessionManager.getDeviceId(),
                        calleeProof = calleeProofToken
                    ),
                    calleeProof = calleeProofToken
                )
            }.unwrapOrThrow()

            val assignedSlot = joinResp.participantSlot.ifBlank { "P-1" }
            localParticipantSlot = assignedSlot
            val myAccountId = sessionManager.getAccountId().orEmpty()
            val myDisplayName = sessionManager.getDisplayName()?.takeIf { it.isNotBlank() }
                ?: sessionManager.getUsername()?.takeIf { it.isNotBlank() }
                ?: assignedSlot
            val (dsaPriv, dsaPub) = loadLocalSigningKeyPair()

            val tkCoord = GroupCallTreeKemCoordinator(
                callId = targetCallId,
                groupId = groupId,
                localSlot = assignedSlot,
                localAccountId = myAccountId,
                localDisplayName = myDisplayName,
                localMlDsaPrivateKey = dsaPriv,
                localMlDsaPublicKey = dsaPub
            )
            groupTreeKemCoordinator = tkCoord

            _sessionState.update {
                it.copy(
                    phase = CallPhase.CONNECTING,
                    groupId = groupId,
                    localParticipantSlot = assignedSlot,
                    treekemEpoch = joinResp.treekemEpoch,
                    mediaTopology = joinResp.mediaTopology,
                    isLocalVideoEnabled = enableVideo,
                    statusLabel = "Securing TreeKEM group…"
                )
            }
            CallForegroundService.startOrUpdate(appContext)
            LithoqConnectionService.markActive(targetCallId)

            wsClient.connect(
                callId = targetCallId,
                slot = assignedSlot,
                anonymousMode = false,
                calleeProof = calleeProofToken
            )

            pqxdhRetryJob?.cancel()
            pqxdhRetryJob = scope.launch {
                val connected = withTimeoutOrNull(15_000L) {
                    wsClient.connectionState.first { it == WebSocketConnectionState.CONNECTED }
                    true
                } ?: false
                if (!connected) {
                    lifecycleMutex.withLock {
                        if (_sessionState.value.callId == targetCallId && sframeCipher == null) {
                            finishCallLocked("FAILED", "Signaling connection timed out", DisconnectCause.ERROR)
                        }
                    }
                    return@launch
                }

                val hello = tkCoord.buildSignedJoinHello()
                val helloB64 = Base64.getEncoder().encodeToString(
                    JSON.encodeToString(hello).toByteArray(StandardCharsets.UTF_8)
                )
                while (isActive && _sessionState.value.callId == targetCallId && sframeCipher == null) {
                    wsClient.sendEnvelope(
                        callId = targetCallId,
                        messageType = "PARTICIPANT_JOIN",
                        paddedCiphertextB64 = helloB64,
                        targetSlot = "HOST"
                    )
                    delay(PQXDH_RETRY_INTERVAL_MS)
                }
            }
            true
        } catch (t: Throwable) {
            finishCallLocked("FAILED", t.message ?: "Unable to join group call", DisconnectCause.ERROR)
            false
        }
    }

    private suspend fun handleGroupParticipantJoin(envelope: SignalingEnvelope) = lifecycleMutex.withLock {
        val current = _sessionState.value
        val tkCoord = groupTreeKemCoordinator ?: return@withLock
        if (current.callId != envelope.callId || !tkCoord.isLeader()) return@withLock
        val b64 = envelope.paddedCiphertextB64 ?: return@withLock

        val hello = try {
            val raw = Base64.getDecoder().decode(b64.trim())
            JSON.decodeFromString<GroupCallTreeKemCoordinator.GroupJoinHelloPayload>(String(raw, StandardCharsets.UTF_8))
        } catch (_: Exception) {
            return@withLock
        }
        if (hello.callId != current.callId || hello.slot == localParticipantSlot) return@withLock

        val (welcome, commitWire, secrets) = try {
            tkCoord.handleLeaderJoinMember(appContext, hello)
        } catch (_: Exception) {
            return@withLock
        }

        try {
            val activeTags = secrets.activeSlots.flatMap { listOf("$it-audio", "$it-video") }
            val cipher = sframeCipher
            if (cipher == null) {
                sframeCipher = CallSFrameCipher.createGroupCipher(
                    mediaRootKey = secrets.mediaSFrameRootKey,
                    ratchetSalt = secrets.mediaRatchetSalt,
                    signalingKey = secrets.signalingKey,
                    callId = current.callId
                )
            } else if (secrets.epoch > current.treekemEpoch) {
                cipher.ratchetGroupEpoch(
                    nextEpochNumber = secrets.epoch,
                    nextGroupMediaRoot = secrets.mediaSFrameRootKey,
                    nextSignalingKey = secrets.signalingKey,
                    activeParticipantTags = activeTags
                )
            }
            _sessionState.update { it.copy(treekemEpoch = secrets.epoch) }
        } finally {
            secrets.wipe()
        }

        val enc = Base64.getEncoder()
        wsClient.sendEnvelope(
            callId = current.callId,
            messageType = "TREEKEM_WELCOME",
            paddedCiphertextB64 = enc.encodeToString(
                JSON.encodeToString(welcome).toByteArray(StandardCharsets.UTF_8)
            ),
            targetSlot = hello.slot,
            epoch = welcome.targetEpoch
        )
        if (commitWire != null) {
            wsClient.sendEnvelope(
                callId = current.callId,
                messageType = "TREEKEM_COMMIT",
                paddedCiphertextB64 = enc.encodeToString(
                    JSON.encodeToString(commitWire).toByteArray(StandardCharsets.UTF_8)
                ),
                epoch = commitWire.targetEpoch
            )
        }

        val mySlot = localParticipantSlot ?: "HOST"
        groupCallController?.connectPeerSlot(
            remoteSlot = hello.slot,
            displayName = hello.displayName,
            accountId = hello.accountId,
            initiateOffer = slotRank(mySlot) < slotRank(hello.slot)
        )
    }

    private suspend fun handleGroupTreeKemWelcome(envelope: SignalingEnvelope) = lifecycleMutex.withLock {
        val current = _sessionState.value
        val tkCoord = groupTreeKemCoordinator ?: return@withLock
        val mySlot = localParticipantSlot ?: return@withLock
        if (current.callId != envelope.callId || sframeCipher != null) return@withLock
        val b64 = envelope.paddedCiphertextB64 ?: return@withLock

        val welcome = try {
            val raw = Base64.getDecoder().decode(b64.trim())
            JSON.decodeFromString<GroupCallTreeKemCoordinator.GroupWelcomeEnvelope>(String(raw, StandardCharsets.UTF_8))
        } catch (_: Exception) {
            return@withLock
        }
        if (welcome.targetSlot != mySlot) return@withLock

        val secrets = try {
            tkCoord.applyWelcomeEnvelope(appContext, welcome, expectedHostAccountId = current.peerAccountId)
        } catch (t: Throwable) {
            finishCallLocked("SECURITY_TERMINATED", t.message ?: "Invalid TreeKEM Welcome", DisconnectCause.RESTRICTED)
            return@withLock
        }

        pqxdhRetryJob?.cancel()
        ringTimeoutJob?.cancel()

        try {
            val cipher = CallSFrameCipher.createGroupCipher(
                mediaRootKey = secrets.mediaSFrameRootKey,
                ratchetSalt = secrets.mediaRatchetSalt,
                signalingKey = secrets.signalingKey,
                callId = current.callId
            ) { _, cryptionState ->
                if (cryptionState == FrameCryptionState.KEYRATCHETED) {
                    _sessionState.update { it.copy(statusLabel = "End-to-end encrypted") }
                }
            }
            sframeCipher = cipher

            val myDisplayName = sessionManager.getDisplayName()?.takeIf { it.isNotBlank() }
                ?: sessionManager.getUsername()?.takeIf { it.isNotBlank() }
                ?: mySlot
            val enableVideo = current.isLocalVideoEnabled || (current.isVideo && hasCameraPermission())
            val allowDirectP2P = CallPrivacyPreferencesManager.getPreferences(appContext).allowDirectP2PForVerifiedContact
            val groupCtrl = createGroupCallController()
            groupCtrl.initializeGroupMedia(
                iceServerEntries = cachedIceServers,
                cipher = cipher,
                mySlot = mySlot,
                myDisplayName = myDisplayName,
                enableVideo = enableVideo,
                allowDirectP2PForVerifiedGroup = allowDirectP2P,
                useCbrOpus = CallPrivacyPreferencesManager.getPreferences(appContext).useCbrOpus
            )
            observeGroupControllerFlows(groupCtrl)

            for (slot in secrets.activeSlots) {
                if (slot != mySlot) {
                    groupCtrl.connectPeerSlot(
                        remoteSlot = slot,
                        displayName = tkCoord.getSlotDisplayName(slot) ?: slot,
                        accountId = tkCoord.getSlotAccountId(slot),
                        initiateOffer = slotRank(mySlot) < slotRank(slot)
                    )
                }
            }

            _sessionState.update {
                it.copy(
                    phase = CallPhase.CONNECTING,
                    isLocalVideoEnabled = enableVideo,
                    treekemEpoch = secrets.epoch,
                    statusLabel = "End-to-end encrypted",
                    groupParticipants = groupCtrl.participants.value
                )
            }
            CallForegroundService.startOrUpdate(appContext)
        } finally {
            secrets.wipe()
        }
        replayQueuedGroupEnvelopes(current.callId)
    }

    private fun enqueuePreWelcomeEnvelope(envelope: SignalingEnvelope) {
        synchronized(iceLock) {
            if (pendingPreWelcomeGroupEnvelopes.size < 64) {
                pendingPreWelcomeGroupEnvelopes.add(envelope)
            }
        }
    }

    private fun replayQueuedGroupEnvelopes(expectedCallId: String) {
        val activeCipher = sframeCipher ?: return
        val gCtrl = groupCallController ?: return
        val queued: List<SignalingEnvelope>
        synchronized(iceLock) {
            if (pendingPreWelcomeGroupEnvelopes.isEmpty()) return
            queued = pendingPreWelcomeGroupEnvelopes.filter { it.callId == expectedCallId }
            pendingPreWelcomeGroupEnvelopes.clear()
        }
        for (env in queued) {
            try {
                val b64 = env.paddedCiphertextB64 ?: continue
                val remoteSlot = env.senderSlot?.takeIf { it.isNotBlank() } ?: continue
                val msgType = env.messageType.uppercase()
                val jsonText = activeCipher.decryptSignalingPayload(msgType, env.sequence, b64)
                when (msgType) {
                    "SDP_OFFER", "SDP_ANSWER" -> {
                        val sdpPayload = JSON.decodeFromString<SerializableSdpPayload>(jsonText)
                        gCtrl.applyRemoteSdp(remoteSlot, sdpPayload)
                    }
                    "ICE_BATCH" -> {
                        val candidates = JSON.decodeFromString<List<SerializableIceCandidate>>(jsonText)
                        candidates.forEach { gCtrl.addRemoteIceCandidate(remoteSlot, it) }
                    }
                    "MEDIA_STATE" -> {
                        val mediaState = JSON.decodeFromString<MediaStatePayload>(jsonText)
                        gCtrl.updateRemoteMediaState(remoteSlot, mediaState.micMuted, mediaState.videoEnabled)
                        _sessionState.update { it.copy(hasRemoteVideo = mediaState.videoEnabled || it.hasRemoteVideo) }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun handleGroupTreeKemCommit(envelope: SignalingEnvelope) = lifecycleMutex.withLock {
        val current = _sessionState.value
        val tkCoord = groupTreeKemCoordinator ?: return@withLock
        val cipher = sframeCipher ?: return@withLock
        val mySlot = localParticipantSlot ?: return@withLock
        if (current.callId != envelope.callId) return@withLock
        val b64 = envelope.paddedCiphertextB64 ?: return@withLock

        val commitWire = try {
            val raw = Base64.getDecoder().decode(b64.trim())
            JSON.decodeFromString<GroupCallTreeKemCoordinator.GroupCommitWire>(String(raw, StandardCharsets.UTF_8))
        } catch (_: Exception) {
            return@withLock
        }
        if (commitWire.leaderSlot == mySlot) return@withLock

        val secrets = try {
            tkCoord.applyCommitWire(appContext, commitWire)
        } catch (t: Throwable) {
            finishCallLocked("SECURITY_TERMINATED", t.message ?: "TreeKEM commit verification failed", DisconnectCause.RESTRICTED)
            return@withLock
        }

        try {
            cipher.ratchetGroupEpoch(
                nextEpochNumber = secrets.epoch,
                nextGroupMediaRoot = secrets.mediaSFrameRootKey,
                nextSignalingKey = secrets.signalingKey,
                activeParticipantTags = secrets.activeSlots.flatMap { listOf("$it-audio", "$it-video") }
            )
            commitWire.evictedSlot?.let { evicted -> groupCallController?.removePeerSlot(evicted) }
            val gCtrl = groupCallController
            if (gCtrl != null) {
                for (desc in commitWire.roster) {
                    if (desc.slot != mySlot) {
                        gCtrl.connectPeerSlot(
                            remoteSlot = desc.slot,
                            displayName = desc.displayName,
                            accountId = desc.accountId,
                            initiateOffer = slotRank(mySlot) < slotRank(desc.slot)
                        )
                    }
                }
            }
            _sessionState.update { it.copy(treekemEpoch = secrets.epoch) }
        } finally {
            secrets.wipe()
        }
    }

    private suspend fun handleGroupParticipantLeft(leftSlot: String, reason: String?) = lifecycleMutex.withLock {
        val current = _sessionState.value
        if (current.mode != CallMode.GROUP_SFU_TREEKEM || current.phase == CallPhase.ENDED) return@withLock
        if (leftSlot == localParticipantSlot) {
            if (reason.equals("KICKED", ignoreCase = true)) {
                finishCallLocked("COMPLETED", "Removed from group call", DisconnectCause.REMOTE)
            }
            return@withLock
        }

        groupCallController?.removePeerSlot(leftSlot)
        val tkCoord = groupTreeKemCoordinator
        val cipher = sframeCipher
        if (tkCoord != null && cipher != null && tkCoord.isLeaderOrSuccessionAfter(leftSlot)) {
            val evicted = tkCoord.leaderEvictParticipant(leftSlot)
            if (evicted != null) {
                val (commitWire, nextSecrets) = evicted
                try {
                    cipher.ratchetGroupEpoch(
                        nextEpochNumber = nextSecrets.epoch,
                        nextGroupMediaRoot = nextSecrets.mediaSFrameRootKey,
                        nextSignalingKey = nextSecrets.signalingKey,
                        activeParticipantTags = nextSecrets.activeSlots.flatMap { listOf("$it-audio", "$it-video") }
                    )
                    _sessionState.update { it.copy(treekemEpoch = nextSecrets.epoch) }
                } finally {
                    nextSecrets.wipe()
                }
                wsClient.sendEnvelope(
                    callId = current.callId,
                    messageType = "TREEKEM_COMMIT",
                    paddedCiphertextB64 = Base64.getEncoder().encodeToString(
                        JSON.encodeToString(commitWire).toByteArray(StandardCharsets.UTF_8)
                    ),
                    epoch = commitWire.targetEpoch
                )
            }
        }
    }

    private fun createGroupCallController(): LithoqGroupCallController {
        val controller = LithoqGroupCallController(
            context = appContext,
            callbacks = object : LithoqGroupCallController.Listener {
                override fun onPeerSdpCreated(targetSlot: String, sdp: SerializableSdpPayload) {
                    val activeCallId = _sessionState.value.callId
                    val cipher = sframeCipher ?: return
                    val msgType = if (sdp.type.equals("offer", ignoreCase = true)) "SDP_OFFER" else "SDP_ANSWER"
                    val seq = outboundSequence.incrementAndGet()
                    val encrypted = cipher.encryptSignalingPayload(
                        messageType = msgType,
                        sequence = seq,
                        plaintextUtf8 = JSON.encodeToString(sdp)
                    )
                    wsClient.sendEnvelope(
                        callId = activeCallId,
                        messageType = msgType,
                        paddedCiphertextB64 = encrypted,
                        explicitSequence = seq,
                        targetSlot = targetSlot
                    )
                }

                override fun onPeerIceCandidate(targetSlot: String, candidate: SerializableIceCandidate) {
                    synchronized(iceLock) {
                        val list = pendingGroupIceBatches.getOrPut(targetSlot) { mutableListOf() }
                        list.add(candidate)
                        if (pendingGroupIceJobs[targetSlot]?.isActive != true) {
                            pendingGroupIceJobs[targetSlot] = scope.launch {
                                delay(ICE_BATCH_WINDOW_MS)
                                flushGroupIceBatchForSlot(targetSlot)
                            }
                        }
                    }
                }

                override fun onPeerStateChanged(remoteSlot: String, state: PeerConnectionState) {
                    scope.launch {
                        handleGroupPeerConnectionStateChanged(state)
                    }
                }

                override fun onGroupSecurityFault(reason: String) {
                    scope.launch {
                        lifecycleMutex.withLock {
                            finishCallLocked("FAILED", reason, DisconnectCause.ERROR)
                        }
                    }
                }
            }
        )
        groupCallController = controller
        return controller
    }

    private fun observeGroupControllerFlows(controller: LithoqGroupCallController) {
        groupParticipantsObserverJob?.cancel()
        groupParticipantsObserverJob = scope.launch {
            controller.participants.collect { participants ->
                _sessionState.update { state ->
                    if (state.mode == CallMode.GROUP_SFU_TREEKEM) {
                        val anyRemoteVideo = participants.any { !it.isLocal && it.isVideoEnabled }
                        state.copy(
                            groupParticipants = participants,
                            hasRemoteVideo = anyRemoteVideo || state.hasRemoteVideo
                        )
                    } else state
                }
            }
        }
        groupVideoTracksObserverJob?.cancel()
        groupVideoTracksObserverJob = scope.launch {
            controller.remoteVideoTracks.collect { tracks ->
                _groupRemoteVideoTracks.value = tracks
            }
        }
        groupAudioRouteObserverJob?.cancel()
        groupAudioRouteObserverJob = scope.launch {
            controller.audioRouteManager.activeRoute.collect { route ->
                _sessionState.update { it.copy(audioRoute = route) }
            }
        }
        groupAudioMuteObserverJob?.cancel()
        groupAudioMuteObserverJob = scope.launch {
            controller.audioRouteManager.isMuted.collect { muted ->
                _sessionState.update { it.copy(isMuted = muted) }
            }
        }
    }

    private fun flushGroupIceBatchForSlot(targetSlot: String) {
        val snapshot: List<SerializableIceCandidate>
        synchronized(iceLock) {
            val list = pendingGroupIceBatches[targetSlot] ?: return
            if (list.isEmpty()) return
            snapshot = list.toList()
            list.clear()
        }
        val activeCallId = _sessionState.value.callId
        val cipher = sframeCipher ?: return
        val seq = outboundSequence.incrementAndGet()
        val encrypted = cipher.encryptSignalingPayload(
            messageType = "ICE_BATCH",
            sequence = seq,
            plaintextUtf8 = JSON.encodeToString(snapshot)
        )
        wsClient.sendEnvelope(
            callId = activeCallId,
            messageType = "ICE_BATCH",
            paddedCiphertextB64 = encrypted,
            explicitSequence = seq,
            targetSlot = targetSlot
        )
    }

    private suspend fun handleGroupPeerConnectionStateChanged(state: PeerConnectionState) {
        lifecycleMutex.withLock {
            val current = _sessionState.value
            if (current.phase == CallPhase.IDLE || current.phase == CallPhase.ENDED) return@withLock
            if (state == PeerConnectionState.CONNECTED) {
                ringTimeoutJob?.cancel()
                val connectedAt = current.connectedAtEpochMs ?: System.currentTimeMillis()
                _sessionState.update {
                    it.copy(
                        phase = CallPhase.ACTIVE,
                        connectedAtEpochMs = connectedAt,
                        statusLabel = "End-to-end encrypted"
                    )
                }
                startDurationTicker(current.callId, connectedAt)
                CallForegroundService.startOrUpdate(appContext)
                LithoqConnectionService.markActive(current.callId)
            }
        }
    }

    private fun slotRank(slot: String): Int {
        return if (slot.equals("HOST", ignoreCase = true)) 0
        else slot.removePrefix("P-").toIntOrNull() ?: Int.MAX_VALUE
    }

    private fun loadPeerMlDsaPublicKey(peerAccountId: String?, failClosedOnAuthLock: Boolean = false): ByteArray? {
        if (peerAccountId.isNullOrBlank()) return null
        return try {
            val db = LithoqDatabase.getInstance(appContext).openWritableDatabase(appContext)
            PeerIdentityTrustDao(db).getPeerTrust(peerAccountId)?.pqcIdentityKeyPublic?.takeIf { it.isNotEmpty() }
        } catch (authEx: DatabaseAuthRequiredException) {
            if (failClosedOnAuthLock) throw SecurityException("Encrypted trust store locked during call verification", authEx)
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun loadPeerMlKemPublicKey(peerAccountId: String?): ByteArray? {
        if (peerAccountId.isNullOrBlank()) return null
        return try {
            val db = LithoqDatabase.getInstance(appContext).openWritableDatabase(appContext)
            PeerIdentityTrustDao(db).getPeerTrust(peerAccountId)?.kyberIdentityKeyPublic?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }
}
