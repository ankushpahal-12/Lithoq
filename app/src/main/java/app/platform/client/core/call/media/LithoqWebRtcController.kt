package app.platform.client.core.call.media

import android.content.Context
import android.media.AudioAttributes
import app.platform.client.core.call.crypto.CallSFrameCipher
import app.platform.client.core.network.api.IceServerEntry
import app.platform.client.core.security.privacy.DisplayPrivacyShield
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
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
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

@Serializable
data class SerializableIceCandidate(
    val sdpMid: String?,
    val sdpMLineIndex: Int,
    val sdp: String
)

@Serializable
data class SerializableSdpPayload(
    val type: String,
    val sdp: String
)

/**
 * End-to-End Encrypted WebRTC PeerConnection Controller for Lithoq (`:8084` + `coturn`).
 *
 * Security & Privacy Invariants:
 * 1. **IP-Blinding by Default**: configures `IceTransportsType.RELAY` (`coturn`-only) unless the user
 *    explicitly enables direct P2P for a verified trusted contact (`allowDirectP2PForVerifiedContact`).
 * 2. **Mandatory Native SFrame / FrameCryptor (AES-256-GCM)**: every audio/video `RtpSender` and
 *    `RtpReceiver` attaches `CallSFrameCipher`'s C++ `FrameCryptor` (`discardFrameWhenCryptorNotReady = true`).
 * 3. **DTLS-SRTP Certificate Binding**: exposes the local ECDSA certificate SHA-256 fingerprint before
 *    SDP exchange so `CallPqxdhKeyAgreement` binds DTLS certs directly into the PQXDH key schedule.
 * 4. **CBR Opus Shaping**: optional Constant Bitrate Opus SDP shaping (`cbr=1;maxaveragebitrate=32000`)
 *    to resist VBR packet-size speech inference side channels.
 */
class LithoqWebRtcController(
    context: Context,
    private val callbacks: Listener
) {

    interface Listener {
        fun onLocalSessionDescriptionCreated(sdp: SerializableSdpPayload)
        fun onLocalIceCandidate(candidate: SerializableIceCandidate)
        fun onPeerConnectionStateChanged(state: PeerConnectionState)
        fun onRemoteVideoTrackReady(track: VideoTrack)
        fun onMediaSecurityFault(reason: String)
    }

    companion object {
        private const val LOCAL_STREAM_ID = "lithoq-e2ee-stream"
        private const val VIDEO_WIDTH = 720
        private const val VIDEO_HEIGHT = 1280
        private const val VIDEO_FPS = 30
        private val factoryInitDone = AtomicBoolean(false)

        fun ensureFactoryInitialized(context: Context) {
            if (factoryInitDone.compareAndSet(false, true)) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                        .setEnableInternalTracer(false)
                        .createInitializationOptions()
                )
            }
        }

        fun extractSdpSha256Fingerprint(sdp: String): String? {
            val line = sdp.lineSequence()
                .firstOrNull { it.trim().startsWith("a=fingerprint:sha-256 ", ignoreCase = true) }
                ?: return null
            return line.substringAfter("sha-256 ", "").trim().lowercase().takeIf { it.isNotBlank() }
        }

        fun computeCertificateSha256Fingerprint(pemCertificate: String): String {
            val base64Body = pemCertificate
                .lineSequence()
                .filter { !it.startsWith("-----") && it.isNotBlank() }
                .joinToString("")
            val der = Base64.getDecoder().decode(base64Body)
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(der)) as X509Certificate
            val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
            return digest.joinToString(":") { "%02x".format(it) }
        }
    }

    private val appContext = context.applicationContext
    val audioRouteManager = CallAudioRouteManager(appContext)

    private val _connectionState = MutableStateFlow(PeerConnectionState.NEW)
    val connectionState: StateFlow<PeerConnectionState> = _connectionState.asStateFlow()

    private val pendingRemoteIceCandidates = CopyOnWriteArrayList<IceCandidate>()

    private var eglBase: EglBase? = null
    private var audioDeviceModule: JavaAudioDeviceModule? = null
    private var factory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null

    private var localCertificate: RtcCertificatePem? = null
    private var sframeCipher: CallSFrameCipher? = null
    private var localSlotTag: String = "CALLER"
    private var remoteSlotTag: String = "CALLEE"
    private var cbrAudioEnabled: Boolean = true
    private var remoteDescriptionSet = false
    private var isFrontCamera = true
    private var remoteVideoSink: VideoSink? = null
    private var localVideoSink: VideoSink? = null

    private var audioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null
    private var audioSender: RtpSender? = null

    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var videoCapturer: CameraVideoCapturer? = null
    private var videoSource: VideoSource? = null
    private var localVideoTrack: VideoTrack? = null
    private var videoSender: RtpSender? = null
    private var remoteVideoTrack: VideoTrack? = null

    private val mediaLock = Any()

    fun getEglBaseContext(): EglBase.Context? = eglBase?.eglBaseContext

    fun prepareIdentityAndFactory(): String {
        synchronized(mediaLock) {
            ensureFactoryInitialized(appContext)

            if (eglBase == null) {
                eglBase = EglBase.create()
            }
            if (audioDeviceModule == null) {
                val callAudioAttributes = DisplayPrivacyShield.applyNoAudioCapturePolicy(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                ).build()
                audioDeviceModule = JavaAudioDeviceModule.builder(appContext)
                    .setAudioAttributes(callAudioAttributes)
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
            return computeCertificateSha256Fingerprint(localCertificate!!.certificate)
        }
    }

    fun initializeSession(
        iceServerEntries: List<IceServerEntry>,
        cipher: CallSFrameCipher,
        localSlot: String,
        enableVideo: Boolean,
        allowDirectP2PForVerifiedContact: Boolean = false,
        useCbrOpus: Boolean = true
    ) {
        synchronized(mediaLock) {
            prepareIdentityAndFactory()
            sframeCipher = cipher
            localSlotTag = localSlot.uppercase()
            remoteSlotTag = if (localSlotTag == "CALLER") "CALLEE" else "CALLER"
            cbrAudioEnabled = useCbrOpus
            remoteDescriptionSet = false
            pendingRemoteIceCandidates.clear()

            audioRouteManager.beginCallAudio(isVideoCall = enableVideo)
            cipher.ensureKeyProvider()

            val rtcIceServers = iceServerEntries.flatMap { entry ->
                if (entry.urls.isEmpty()) emptyList()
                else {
                    val b = PeerConnection.IceServer.builder(entry.urls)
                    if (entry.username.isNotBlank()) b.setUsername(entry.username)
                    if (entry.credential.isNotBlank()) b.setPassword(entry.credential)
                    listOf(b.createIceServer())
                }
            }

            val rtcConfig = PeerConnection.RTCConfiguration(rtcIceServers).apply {
                iceTransportsType = if (allowDirectP2PForVerifiedContact) {
                    IceTransportsType.ALL
                } else {
                    IceTransportsType.RELAY
                }
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
                rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
                certificate = localCertificate
            }

            val pcFactory = factory ?: throw IllegalStateException("PeerConnectionFactory not initialized")
            val pc = pcFactory.createPeerConnection(rtcConfig, createPeerConnectionObserver())
                ?: throw IllegalStateException("Failed creating WebRTC PeerConnection")
            peerConnection = pc

            // Audio source & track (mandatory encrypted sender)
            val audioConstraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
            }
            val aSource = pcFactory.createAudioSource(audioConstraints)
            val aTrack = pcFactory.createAudioTrack("lithoq-audio-0", aSource).apply { setEnabled(true) }
            audioSource = aSource
            localAudioTrack = aTrack

            val aSender = pc.addTrack(aTrack, listOf(LOCAL_STREAM_ID))
                ?: throw SecurityException("Failed adding encrypted local audio sender.")
            cipher.attachSenderCryptor(pcFactory, aSender, "$localSlotTag-audio")
            audioSender = aSender

            // Optional Camera Video source & track
            if (enableVideo) {
                startLocalVideoCaptureLocked(pcFactory, pc, cipher)
            }
        }
    }

    fun attachVideoSinks(localSink: VideoSink?, remoteSink: VideoSink?) {
        synchronized(mediaLock) {
            localVideoSink?.let { old -> try { localVideoTrack?.removeSink(old) } catch (_: Exception) {} }
            remoteVideoSink?.let { old -> try { remoteVideoTrack?.removeSink(old) } catch (_: Exception) {} }

            localVideoSink = localSink
            remoteVideoSink = remoteSink

            if (localSink != null) {
                localVideoTrack?.addSink(localSink)
            }
            if (remoteSink != null) {
                remoteVideoTrack?.addSink(remoteSink)
            }
        }
    }

    fun createOffer() {
        val pc = peerConnection ?: return
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", if (videoCapturer != null) "true" else "false"))
        }
        pc.createOffer(object : SdpObserverAdapter("createOffer") {
            override fun onCreateSuccess(desc: SessionDescription) {
                val shaped = maybeApplyCbrOpus(desc)
                pc.setLocalDescription(object : SdpObserverAdapter("setLocalOffer") {
                    override fun onSetSuccess() {
                        callbacks.onLocalSessionDescriptionCreated(
                            SerializableSdpPayload(shaped.type.canonicalForm(), shaped.description)
                        )
                    }

                    override fun onSetFailure(error: String) {
                        callbacks.onMediaSecurityFault("setLocalDescription(offer) failed: $error")
                    }
                }, shaped)
            }

            override fun onCreateFailure(error: String) {
                callbacks.onMediaSecurityFault("createOffer failed: $error")
            }
        }, constraints)
    }

    fun applyRemoteDescriptionAndMaybeAnswer(payload: SerializableSdpPayload, sendAnswer: Boolean) {
        val pc = peerConnection ?: return
        val sdpType = SessionDescription.Type.fromCanonicalForm(payload.type.lowercase())
        val remoteDesc = SessionDescription(sdpType, payload.sdp)

        pc.setRemoteDescription(object : SdpObserverAdapter("setRemote") {
            override fun onSetSuccess() {
                synchronized(mediaLock) {
                    remoteDescriptionSet = true
                    for (candidate in pendingRemoteIceCandidates) {
                        try { pc.addIceCandidate(candidate) } catch (_: Exception) {}
                    }
                    pendingRemoteIceCandidates.clear()
                }
                if (sendAnswer) {
                    createAndSetAnswer(pc)
                }
            }

            override fun onSetFailure(error: String) {
                callbacks.onMediaSecurityFault("setRemoteDescription failed: $error")
            }
        }, remoteDesc)
    }

    fun addRemoteIceCandidate(candidate: SerializableIceCandidate) {
        val rtcCandidate = IceCandidate(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp)
        synchronized(mediaLock) {
            val pc = peerConnection
            if (remoteDescriptionSet && pc != null) {
                pc.addIceCandidate(rtcCandidate)
            } else {
                pendingRemoteIceCandidates.add(rtcCandidate)
            }
        }
    }

    fun setMicMuted(muted: Boolean) {
        audioRouteManager.setMicrophoneMuted(muted)
        try { localAudioTrack?.setEnabled(!muted) } catch (_: Exception) {}
        try { audioDeviceModule?.setMicrophoneMute(muted) } catch (_: Exception) {}
    }

    fun setVideoEnabled(enabled: Boolean) {
        synchronized(mediaLock) {
            if (enabled && videoCapturer == null) {
                val pcFactory = factory ?: return
                val pc = peerConnection ?: return
                val cipher = sframeCipher ?: return
                startLocalVideoCaptureLocked(pcFactory, pc, cipher)
                return
            }
            try { localVideoTrack?.setEnabled(enabled) } catch (_: Exception) {}
        }
    }

    fun switchCamera() {
        val capturer = videoCapturer ?: return
        capturer.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFrontCameraNow: Boolean) {
                isFrontCamera = isFrontCameraNow
            }

            override fun onCameraSwitchError(errorDescription: String?) {
                // Keep active camera unchanged on transient hardware failure
            }
        })
    }

    fun ratchetEpoch(nextEpochIndex: Int) {
        sframeCipher?.ratchetMediaEpoch(nextEpochIndex)
    }

    fun shutdown() {
        synchronized(mediaLock) {
            remoteDescriptionSet = false
            pendingRemoteIceCandidates.clear()

            localVideoSink?.let { old -> try { localVideoTrack?.removeSink(old) } catch (_: Exception) {} }
            remoteVideoSink?.let { old -> try { remoteVideoTrack?.removeSink(old) } catch (_: Exception) {} }
            localVideoSink = null
            remoteVideoSink = null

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

            try { peerConnection?.close() } catch (_: Exception) {}
            try { peerConnection?.dispose() } catch (_: Exception) {}
            peerConnection = null
            audioSender = null
            videoSender = null
            remoteVideoTrack = null

            try { audioDeviceModule?.release() } catch (_: Exception) {}
            audioDeviceModule = null

            try { factory?.dispose() } catch (_: Exception) {}
            factory = null

            try { eglBase?.release() } catch (_: Exception) {}
            eglBase = null

            localCertificate = null
            audioRouteManager.endCallAudio()
            _connectionState.value = PeerConnectionState.CLOSED
        }
    }

    private fun startLocalVideoCaptureLocked(
        pcFactory: PeerConnectionFactory,
        pc: PeerConnection,
        cipher: CallSFrameCipher
    ) {
        val enumerator = Camera2Enumerator(appContext)
        val deviceNames = enumerator.deviceNames
        val chosenDevice = deviceNames.firstOrNull {
            if (isFrontCamera) enumerator.isFrontFacing(it) else enumerator.isBackFacing(it)
        } ?: deviceNames.firstOrNull() ?: return

        val capturer = enumerator.createCapturer(chosenDevice, null) ?: return
        val eglCtx = eglBase?.eglBaseContext ?: return
        val helper = SurfaceTextureHelper.create("LithoqCaptureThread", eglCtx)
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

        val vTrack = pcFactory.createVideoTrack("lithoq-video-0", vSource).apply { setEnabled(true) }
        localVideoSink?.let { vTrack.addSink(it) }

        val vSender = pc.addTrack(vTrack, listOf(LOCAL_STREAM_ID))
            ?: throw SecurityException("Failed adding encrypted local video sender.")
        cipher.attachSenderCryptor(pcFactory, vSender, "$localSlotTag-video")

        surfaceTextureHelper = helper
        videoCapturer = capturer
        videoSource = vSource
        localVideoTrack = vTrack
        videoSender = vSender
    }

    private fun createAndSetAnswer(pc: PeerConnection) {
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
        }
        pc.createAnswer(object : SdpObserverAdapter("createAnswer") {
            override fun onCreateSuccess(desc: SessionDescription) {
                val shaped = maybeApplyCbrOpus(desc)
                pc.setLocalDescription(object : SdpObserverAdapter("setLocalAnswer") {
                    override fun onSetSuccess() {
                        callbacks.onLocalSessionDescriptionCreated(
                            SerializableSdpPayload(shaped.type.canonicalForm(), shaped.description)
                        )
                    }

                    override fun onSetFailure(error: String) {
                        callbacks.onMediaSecurityFault("setLocalDescription(answer) failed: $error")
                    }
                }, shaped)
            }

            override fun onCreateFailure(error: String) {
                callbacks.onMediaSecurityFault("createAnswer failed: $error")
            }
        }, constraints)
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

    private fun createPeerConnectionObserver() = object : PeerConnection.Observer {
        override fun onSignalingChange(newState: PeerConnection.SignalingState?) {}

        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {}

        override fun onConnectionChange(newState: PeerConnectionState?) {
            if (newState != null) {
                _connectionState.value = newState
                callbacks.onPeerConnectionStateChanged(newState)
            }
        }

        override fun onIceConnectionReceivingChange(receiving: Boolean) {}

        override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {}

        override fun onIceCandidate(candidate: IceCandidate?) {
            if (candidate != null) {
                callbacks.onLocalIceCandidate(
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
            attachReceiverCryptorAndSink(receiver)
        }

        override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {
            if (receiver != null) {
                attachReceiverCryptorAndSink(receiver)
            }
        }
    }

    private fun attachReceiverCryptorAndSink(receiver: RtpReceiver) {
        val pcFactory = factory ?: return
        val cipher = sframeCipher ?: return
        val track = receiver.track() ?: return
        val kind = track.kind()
        try {
            cipher.attachReceiverCryptor(pcFactory, receiver, "$remoteSlotTag-$kind")
        } catch (t: Throwable) {
            callbacks.onMediaSecurityFault("Fail-closed receiver cryptor attach failed ($kind): ${t.message}")
            return
        }
        if (track is VideoTrack) {
            synchronized(mediaLock) {
                remoteVideoTrack = track
                remoteVideoSink?.let { track.addSink(it) }
            }
            callbacks.onRemoteVideoTrackReady(track)
        }
    }

    private open class SdpObserverAdapter(private val label: String) : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String) {}
        override fun onSetFailure(error: String) {}
    }
}
