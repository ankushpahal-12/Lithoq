package app.platform.client.core.call.media

import android.content.Context
import android.media.AudioAttributes
import app.platform.client.core.call.crypto.CallSFrameCipher
import app.platform.client.core.network.api.IceServerEntry
import app.platform.client.core.security.privacy.DisplayPrivacyShield
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnection.IceTransportsType
import org.webrtc.PeerConnection.PeerConnectionState
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtcCertificatePem
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSink
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

data class GroupParticipantState(
    val slot: String,
    val displayName: String,
    val accountId: String? = null,
    val isLocal: Boolean = false,
    val isMuted: Boolean = false,
    val isVideoEnabled: Boolean = false,
    val connectionState: PeerConnectionState = PeerConnectionState.NEW
)

/**
 * Multi-Party E2EE WebRTC Group Call Media Controller (`MODE_GROUP_SFU_TREEKEM`).
 *
 * Security & Media Guarantees:
 * - Every local sender & remote receiver attaches a native C++ WebRTC `FrameCryptor` AES-256-GCM
 *   using per-participant keys derived from the active TreeKEM group epoch (`CallSFrameCipher`).
 * - Enforces `IceTransportsType.RELAY` unless verified-only direct P2P opt-in is enabled.
 * - Supports SFU grant metadata (`SFU_SFRAME_TREEKEM`) as well as direct TURN-relayed mesh peer
 *   connections (`MESH_SFRAME_TREEKEM`) sharing a single camera, mic, and `JavaAudioDeviceModule`
 *   configured with `ALLOW_CAPTURE_BY_NONE`.
 */
class LithoqGroupCallController(
    context: Context,
    private val callbacks: Listener
) {

    interface Listener {
        fun onPeerSdpCreated(targetSlot: String, sdp: SerializableSdpPayload)
        fun onPeerIceCandidate(targetSlot: String, candidate: SerializableIceCandidate)
        fun onPeerStateChanged(remoteSlot: String, state: PeerConnectionState)
        fun onGroupSecurityFault(reason: String)
    }

    private data class PeerSlotHandle(
        val slot: String,
        val peerConnection: PeerConnection,
        var audioSender: RtpSender? = null,
        var videoSender: RtpSender? = null,
        var remoteVideoTrack: VideoTrack? = null,
        var remoteDescriptionSet: Boolean = false,
        val pendingRemoteIce: CopyOnWriteArrayList<IceCandidate> = CopyOnWriteArrayList()
    )

    companion object {
        private const val LOCAL_STREAM_ID = "lithoq-group-stream"
        private const val VIDEO_WIDTH = 480
        private const val VIDEO_HEIGHT = 640
        private const val VIDEO_FPS = 24
    }

    private val appContext = context.applicationContext
    val audioRouteManager = CallAudioRouteManager(appContext)

    private val mediaLock = Any()
    private val peerSlots = ConcurrentHashMap<String, PeerSlotHandle>()
    private val attachedVideoSinks = ConcurrentHashMap<String, VideoSink>()

    private val _participants = MutableStateFlow<List<GroupParticipantState>>(emptyList())
    val participants: StateFlow<List<GroupParticipantState>> = _participants.asStateFlow()

    private val _remoteVideoTracks = MutableStateFlow<Map<String, VideoTrack>>(emptyMap())
    val remoteVideoTracks: StateFlow<Map<String, VideoTrack>> = _remoteVideoTracks.asStateFlow()

    private var eglBase: EglBase? = null
    private var audioDeviceModule: JavaAudioDeviceModule? = null
    private var factory: PeerConnectionFactory? = null
    private var localCertificate: RtcCertificatePem? = null
    private var sframeCipher: CallSFrameCipher? = null

    private var audioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var videoCapturer: CameraVideoCapturer? = null
    private var videoSource: VideoSource? = null
    private var localVideoTrack: VideoTrack? = null
    private var localVideoSink: VideoSink? = null

    private var iceServers: List<PeerConnection.IceServer> = emptyList()
    private var allowDirectP2P: Boolean = false
    private var cbrAudioEnabled: Boolean = true
    private var localSlot: String = "HOST"
    private var isFrontCamera: Boolean = true

    fun getEglBaseContext(): EglBase.Context? = eglBase?.eglBaseContext

    fun initializeGroupMedia(
        iceServerEntries: List<IceServerEntry>,
        cipher: CallSFrameCipher,
        mySlot: String,
        myDisplayName: String,
        enableVideo: Boolean,
        allowDirectP2PForVerifiedGroup: Boolean,
        useCbrOpus: Boolean
    ) {
        synchronized(mediaLock) {
            LithoqWebRtcController.ensureFactoryInitialized(appContext)
            sframeCipher = cipher
            localSlot = mySlot
            allowDirectP2P = allowDirectP2PForVerifiedGroup
            cbrAudioEnabled = useCbrOpus

            if (eglBase == null) eglBase = EglBase.create()
            if (audioDeviceModule == null) {
                val attrs = DisplayPrivacyShield.applyNoAudioCapturePolicy(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                ).build()
                audioDeviceModule = JavaAudioDeviceModule.builder(appContext)
                    .setAudioAttributes(attrs)
                    .setUseHardwareAcousticEchoCanceler(JavaAudioDeviceModule.isBuiltInAcousticEchoCancelerSupported())
                    .setUseHardwareNoiseSuppressor(JavaAudioDeviceModule.isBuiltInNoiseSuppressorSupported())
                    .createAudioDeviceModule()
            }
            if (factory == null) {
                val ctx = eglBase!!.eglBaseContext
                factory = PeerConnectionFactory.builder()
                    .setAudioDeviceModule(audioDeviceModule)
                    .setVideoEncoderFactory(DefaultVideoEncoderFactory(ctx, true, true))
                    .setVideoDecoderFactory(DefaultVideoDecoderFactory(ctx))
                    .createPeerConnectionFactory()
            }
            if (localCertificate == null) {
                localCertificate = RtcCertificatePem.generateCertificate(PeerConnection.KeyType.ECDSA)
            }

            audioRouteManager.beginCallAudio(isVideoCall = enableVideo)
            cipher.ensureKeyProvider()
            cipher.installGroupParticipantKey(mySlot)

            iceServers = iceServerEntries.flatMap { entry ->
                if (entry.urls.isEmpty()) emptyList()
                else {
                    val b = PeerConnection.IceServer.builder(entry.urls)
                    if (entry.username.isNotBlank()) b.setUsername(entry.username)
                    if (entry.credential.isNotBlank()) b.setPassword(entry.credential)
                    listOf(b.createIceServer())
                }
            }

            val pcFactory = factory!!
            val audioConstraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
            }
            audioSource = pcFactory.createAudioSource(audioConstraints)
            localAudioTrack = pcFactory.createAudioTrack("lithoq-grp-audio", audioSource).apply { setEnabled(true) }

            if (enableVideo) {
                startLocalVideoCaptureLocked(pcFactory)
            }

            _participants.value = listOf(
                GroupParticipantState(
                    slot = mySlot,
                    displayName = myDisplayName.ifBlank { "You" },
                    isLocal = true,
                    isMuted = false,
                    isVideoEnabled = localVideoTrack != null,
                    connectionState = PeerConnectionState.CONNECTED
                )
            )
        }
    }

    fun connectPeerSlot(
        remoteSlot: String,
        displayName: String,
        accountId: String?,
        initiateOffer: Boolean
    ) {
        synchronized(mediaLock) {
            if (remoteSlot == localSlot) return
            val existing = peerSlots[remoteSlot]
            upsertParticipantLocked(remoteSlot, displayName, accountId)
            if (existing != null) return

            val pcFactory = factory ?: return
            val cipher = sframeCipher ?: return
            cipher.installGroupParticipantKey(remoteSlot)

            val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
                iceTransportsType = if (allowDirectP2P) IceTransportsType.ALL else IceTransportsType.RELAY
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
                rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
                certificate = localCertificate
            }

            lateinit var handle: PeerSlotHandle
            val pc = pcFactory.createPeerConnection(rtcConfig, createObserver { remoteSlot })
                ?: throw IllegalStateException("Failed creating group PeerConnection for $remoteSlot")
            handle = PeerSlotHandle(slot = remoteSlot, peerConnection = pc)
            peerSlots[remoteSlot] = handle

            localAudioTrack?.let { aTrack ->
                val aSender = pc.addTrack(aTrack, listOf(LOCAL_STREAM_ID))
                    ?: throw SecurityException("Failed adding group audio sender for $remoteSlot")
                cipher.attachSenderCryptor(pcFactory, aSender, "$localSlot-audio")
                handle.audioSender = aSender
            }
            localVideoTrack?.let { vTrack ->
                val vSender = pc.addTrack(vTrack, listOf(LOCAL_STREAM_ID))
                    ?: throw SecurityException("Failed adding group video sender for $remoteSlot")
                cipher.attachSenderCryptor(pcFactory, vSender, "$localSlot-video")
                handle.videoSender = vSender
            }

            if (initiateOffer) {
                createOfferForPeer(handle)
            }
        }
    }

    fun applyRemoteSdp(remoteSlot: String, payload: SerializableSdpPayload) {
        val handle = peerSlots[remoteSlot] ?: return
        val pc = handle.peerConnection
        val sdpType = SessionDescription.Type.fromCanonicalForm(payload.type.lowercase())
        val desc = SessionDescription(sdpType, payload.sdp)

        pc.setRemoteDescription(object : SdpObserverAdapter("grpSetRemote-$remoteSlot") {
            override fun onSetSuccess() {
                synchronized(mediaLock) {
                    handle.remoteDescriptionSet = true
                    for (ice in handle.pendingRemoteIce) {
                        try { pc.addIceCandidate(ice) } catch (_: Exception) {}
                    }
                    handle.pendingRemoteIce.clear()
                }
                if (sdpType == SessionDescription.Type.OFFER) {
                    createAnswerForPeer(handle)
                }
            }

            override fun onSetFailure(error: String) {
                callbacks.onGroupSecurityFault("setRemoteDescription ($remoteSlot) failed: $error")
            }
        }, desc)
    }

    fun addRemoteIceCandidate(remoteSlot: String, candidate: SerializableIceCandidate) {
        val handle = peerSlots[remoteSlot] ?: return
        val ice = IceCandidate(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp)
        synchronized(mediaLock) {
            if (handle.remoteDescriptionSet) {
                handle.peerConnection.addIceCandidate(ice)
            } else {
                handle.pendingRemoteIce.add(ice)
            }
        }
    }

    fun updateRemoteMediaState(remoteSlot: String, micMuted: Boolean, videoEnabled: Boolean) {
        _participants.update { list ->
            list.map { p ->
                if (p.slot == remoteSlot) p.copy(isMuted = micMuted, isVideoEnabled = videoEnabled) else p
            }
        }
    }

    fun removePeerSlot(remoteSlot: String) {
        synchronized(mediaLock) {
            val removed = peerSlots.remove(remoteSlot)
            removed?.let { h ->
                attachedVideoSinks.remove(remoteSlot)?.let { sink ->
                    try { h.remoteVideoTrack?.removeSink(sink) } catch (_: Exception) {}
                }
                try { h.peerConnection.close() } catch (_: Exception) {}
                try { h.peerConnection.dispose() } catch (_: Exception) {}
            }
            _remoteVideoTracks.update { it - remoteSlot }
            _participants.update { list -> list.filterNot { it.slot == remoteSlot } }
        }
    }

    fun attachVideoSink(slot: String, sink: VideoSink?) {
        synchronized(mediaLock) {
            if (slot == localSlot) {
                localVideoSink?.let { old -> try { localVideoTrack?.removeSink(old) } catch (_: Exception) {} }
                localVideoSink = sink
                if (sink != null) localVideoTrack?.addSink(sink)
                return
            }
            val handle = peerSlots[slot]
            val old = attachedVideoSinks.remove(slot)
            if (old != null) {
                try { handle?.remoteVideoTrack?.removeSink(old) } catch (_: Exception) {}
            }
            if (sink != null) {
                attachedVideoSinks[slot] = sink
                handle?.remoteVideoTrack?.addSink(sink)
            }
        }
    }

    fun setMicMuted(muted: Boolean) {
        audioRouteManager.setMicrophoneMuted(muted)
        try { localAudioTrack?.setEnabled(!muted) } catch (_: Exception) {}
        try { audioDeviceModule?.setMicrophoneMute(muted) } catch (_: Exception) {}
        _participants.update { list ->
            list.map { if (it.isLocal) it.copy(isMuted = muted) else it }
        }
    }

    fun setVideoEnabled(enabled: Boolean) {
        synchronized(mediaLock) {
            if (enabled && videoCapturer == null) {
                val pcFactory = factory ?: return
                val cipher = sframeCipher ?: return
                startLocalVideoCaptureLocked(pcFactory)
                val vTrack = localVideoTrack ?: return
                for (handle in peerSlots.values) {
                    val sender = handle.peerConnection.addTrack(vTrack, listOf(LOCAL_STREAM_ID))
                    if (sender != null) {
                        cipher.attachSenderCryptor(pcFactory, sender, "$localSlot-video")
                        handle.videoSender = sender
                        createOfferForPeer(handle)
                    }
                }
            } else {
                try { localVideoTrack?.setEnabled(enabled) } catch (_: Exception) {}
            }
            _participants.update { list ->
                list.map { if (it.isLocal) it.copy(isVideoEnabled = enabled) else it }
            }
        }
    }

    fun switchCamera() {
        val capturer = videoCapturer ?: return
        capturer.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFrontCameraNow: Boolean) {
                isFrontCamera = isFrontCameraNow
            }
            override fun onCameraSwitchError(errorDescription: String?) {}
        })
    }

    fun shutdown() {
        synchronized(mediaLock) {
            localVideoSink?.let { old -> try { localVideoTrack?.removeSink(old) } catch (_: Exception) {} }
            localVideoSink = null

            for ((slot, handle) in peerSlots) {
                attachedVideoSinks.remove(slot)?.let { sink ->
                    try { handle.remoteVideoTrack?.removeSink(sink) } catch (_: Exception) {}
                }
                try { handle.peerConnection.close() } catch (_: Exception) {}
                try { handle.peerConnection.dispose() } catch (_: Exception) {}
            }
            peerSlots.clear()
            attachedVideoSinks.clear()
            _remoteVideoTracks.value = emptyMap()
            _participants.value = emptyList()

            try { videoCapturer?.stopCapture() } catch (_: Exception) {}
            try { videoCapturer?.dispose() } catch (_: Exception) {}
            videoCapturer = null
            try { surfaceTextureHelper?.dispose() } catch (_: Exception) {}
            surfaceTextureHelper = null
            try { localVideoTrack?.dispose() } catch (_: Exception) {}
            localVideoTrack = null
            try { videoSource?.dispose() } catch (_: Exception) {}
            videoSource = null
            try { localAudioTrack?.dispose() } catch (_: Exception) {}
            localAudioTrack = null
            try { audioSource?.dispose() } catch (_: Exception) {}
            audioSource = null

            try { sframeCipher?.wipe() } catch (_: Exception) {}
            sframeCipher = null
            try { audioDeviceModule?.release() } catch (_: Exception) {}
            audioDeviceModule = null
            try { factory?.dispose() } catch (_: Exception) {}
            factory = null
            try { eglBase?.release() } catch (_: Exception) {}
            eglBase = null
            localCertificate = null
            audioRouteManager.endCallAudio()
        }
    }

    private fun startLocalVideoCaptureLocked(pcFactory: PeerConnectionFactory) {
        val enumerator = Camera2Enumerator(appContext)
        val deviceNames = enumerator.deviceNames
        val chosen = deviceNames.firstOrNull {
            if (isFrontCamera) enumerator.isFrontFacing(it) else enumerator.isBackFacing(it)
        } ?: deviceNames.firstOrNull() ?: return
        val capturer = enumerator.createCapturer(chosen, null) ?: return
        val eglCtx = eglBase?.eglBaseContext ?: return
        val helper = SurfaceTextureHelper.create("LithoqGrpCapture", eglCtx)
        val vSource = pcFactory.createVideoSource(capturer.isScreencast)
        capturer.initialize(helper, appContext, vSource.capturerObserver)
        try {
            capturer.startCapture(VIDEO_WIDTH, VIDEO_HEIGHT, VIDEO_FPS)
        } catch (_: Exception) {
            try { capturer.dispose() } catch (_: Exception) {}
            try { helper.dispose() } catch (_: Exception) {}
            try { vSource.dispose() } catch (_: Exception) {}
            return
        }
        val vTrack = pcFactory.createVideoTrack("lithoq-grp-video", vSource).apply { setEnabled(true) }
        localVideoSink?.let { vTrack.addSink(it) }
        surfaceTextureHelper = helper
        videoCapturer = capturer
        videoSource = vSource
        localVideoTrack = vTrack
    }

    private fun createOfferForPeer(handle: PeerSlotHandle) {
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
        }
        handle.peerConnection.createOffer(object : SdpObserverAdapter("grpOffer-${handle.slot}") {
            override fun onCreateSuccess(desc: SessionDescription) {
                val shaped = maybeApplyCbrOpus(desc)
                handle.peerConnection.setLocalDescription(object : SdpObserverAdapter("grpSetLocalOffer-${handle.slot}") {
                    override fun onSetSuccess() {
                        callbacks.onPeerSdpCreated(
                            handle.slot,
                            SerializableSdpPayload(shaped.type.canonicalForm(), shaped.description)
                        )
                    }
                    override fun onSetFailure(error: String) {
                        callbacks.onGroupSecurityFault("setLocalDescription (${handle.slot}) failed: $error")
                    }
                }, shaped)
            }
            override fun onCreateFailure(error: String) {
                callbacks.onGroupSecurityFault("createOffer (${handle.slot}) failed: $error")
            }
        }, constraints)
    }

    private fun createAnswerForPeer(handle: PeerSlotHandle) {
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
        }
        handle.peerConnection.createAnswer(object : SdpObserverAdapter("grpAnswer-${handle.slot}") {
            override fun onCreateSuccess(desc: SessionDescription) {
                val shaped = maybeApplyCbrOpus(desc)
                handle.peerConnection.setLocalDescription(object : SdpObserverAdapter("grpSetLocalAnswer-${handle.slot}") {
                    override fun onSetSuccess() {
                        callbacks.onPeerSdpCreated(
                            handle.slot,
                            SerializableSdpPayload(shaped.type.canonicalForm(), shaped.description)
                        )
                    }
                    override fun onSetFailure(error: String) {
                        callbacks.onGroupSecurityFault("setLocalAnswer (${handle.slot}) failed: $error")
                    }
                }, shaped)
            }
            override fun onCreateFailure(error: String) {
                callbacks.onGroupSecurityFault("createAnswer (${handle.slot}) failed: $error")
            }
        }, constraints)
    }

    private fun createObserver(slotProvider: () -> String) = object : PeerConnection.Observer {
        override fun onSignalingChange(newState: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {}
        override fun onConnectionChange(newState: PeerConnectionState?) {
            val slot = slotProvider()
            if (newState != null) {
                _participants.update { list ->
                    list.map { if (it.slot == slot) it.copy(connectionState = newState) else it }
                }
                callbacks.onPeerStateChanged(slot, newState)
            }
        }
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {}
        override fun onIceCandidate(candidate: IceCandidate?) {
            if (candidate != null) {
                callbacks.onPeerIceCandidate(
                    slotProvider(),
                    SerializableIceCandidate(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp)
                )
            }
        }
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
        override fun onAddStream(stream: MediaStream?) {}
        override fun onRemoveStream(stream: MediaStream?) {}
        override fun onDataChannel(dataChannel: DataChannel?) {}
        override fun onRenegotiationNeeded() {}
        override fun onTrack(transceiver: RtpTransceiver?) {
            val receiver = transceiver?.receiver ?: return
            attachRemoteReceiverLocked(slotProvider(), receiver)
        }
        override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {
            if (receiver != null) {
                attachRemoteReceiverLocked(slotProvider(), receiver)
            }
        }
    }

    private fun attachRemoteReceiverLocked(remoteSlot: String, receiver: RtpReceiver) {
        val pcFactory = factory ?: return
        val cipher = sframeCipher ?: return
        val track = receiver.track() ?: return
        val kind = track.kind()
        try {
            cipher.attachReceiverCryptor(pcFactory, receiver, "$remoteSlot-$kind")
        } catch (t: Throwable) {
            callbacks.onGroupSecurityFault("Fail-closed SFrame receiver attach failed ($remoteSlot-$kind): ${t.message}")
            return
        }
        if (track is VideoTrack) {
            synchronized(mediaLock) {
                peerSlots[remoteSlot]?.remoteVideoTrack = track
                attachedVideoSinks[remoteSlot]?.let { track.addSink(it) }
                _remoteVideoTracks.update { it + (remoteSlot to track) }
                _participants.update { list ->
                    list.map { if (it.slot == remoteSlot) it.copy(isVideoEnabled = true) else it }
                }
            }
        }
    }

    private fun upsertParticipantLocked(slot: String, displayName: String, accountId: String?) {
        _participants.update { current ->
            if (current.any { it.slot == slot }) {
                current.map {
                    if (it.slot == slot) it.copy(displayName = displayName.ifBlank { it.displayName }) else it
                }
            } else {
                current + GroupParticipantState(
                    slot = slot,
                    displayName = displayName.ifBlank { slot },
                    accountId = accountId,
                    isLocal = false
                )
            }
        }
    }

    private fun maybeApplyCbrOpus(desc: SessionDescription): SessionDescription {
        if (!cbrAudioEnabled) return desc
        val lines = desc.description.split("\r\n").toMutableList()
        var opusPt: String? = null
        val rtpmapRegex = Regex("^a=rtpmap:(\\d+)\\s+opus/48000.*", RegexOption.IGNORE_CASE)
        for (line in lines) {
            val m = rtpmapRegex.matchEntire(line.trim())
            if (m != null) {
                opusPt = m.groupValues[1]
                break
            }
        }
        if (opusPt == null) return desc

        val fmtpPrefix = "a=fmtp:$opusPt "
        var modified = false
        for (i in lines.indices) {
            if (lines[i].startsWith(fmtpPrefix)) {
                var value = lines[i]
                if (!value.contains("cbr=1")) value += ";cbr=1"
                if (!value.contains("maxaveragebitrate=")) value += ";maxaveragebitrate=32000"
                lines[i] = value
                modified = true
                break
            }
        }
        if (!modified) {
            lines.add("${fmtpPrefix}minptime=10;useinbandfec=1;cbr=1;maxaveragebitrate=32000")
        }
        return SessionDescription(desc.type, lines.joinToString("\r\n"))
    }

    private open class SdpObserverAdapter(private val label: String) : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String) {}
        override fun onSetFailure(error: String) {}
    }
}
