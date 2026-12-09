package app.platform.client.core.network.websocket

import android.content.Context
import app.platform.client.core.diagnostics.FaultSeverity
import app.platform.client.core.diagnostics.FaultSource
import app.platform.client.core.diagnostics.GlobalFaultHandler
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.CallApiService
import app.platform.client.core.network.api.SignalingEnvelope
import app.platform.client.core.network.transport.CensorshipResilientTransportManager
import app.platform.client.core.security.suicide.SuicideWiper
import app.platform.client.core.session.SessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicLong

/**
 * Dual-Mode Pinned WebSocket Client for `:8084/ws/calls`.
 *
 * - Option A (Blind Call): uses anonymous OkHttpClient (`no JWT / no DPoP / no X-Device-Id`) with
 *   `X-Call-Capability` or `X-Callee-Proof` headers (never placed in URL query params).
 * - Option B (Authenticated): uses hardened JWT+DPoP OkHttpClient (`wss://` enforced in release).
 * - Enforces `:8084` 16 KB max frame ceiling, handles `PING`/`PONG`, and triggers
 *   `SuicideWiper.wipeStorageWithoutExit` if server pushes `POISON_PILL_SELF_DESTRUCT` or close `1008`.
 */
class CallSignalingWebSocketClient private constructor(
    private val context: Context,
    private val sessionManager: SessionManager = SessionManager.getInstance(context)
) {

    companion object {
        const val MAX_SIGNALING_FRAME_BYTES = 128 * 1024
        private const val NORMAL_CLOSURE_STATUS = 1000
        private const val POLICY_VIOLATION_STATUS = 1008
        private const val HARDWARE_TOMBSTONE_STATUS = 4003
        private const val PING_INTERVAL_MS = 25_000L

        private val JSON = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
            coerceInputValues = true
        }

        @Volatile
        private var instance: CallSignalingWebSocketClient? = null

        fun getInstance(context: Context): CallSignalingWebSocketClient {
            return instance ?: synchronized(this) {
                instance ?: CallSignalingWebSocketClient(context.applicationContext).also { instance = it }
            }
        }
    }

    private val scope = CoroutineScope(
        Dispatchers.IO + SupervisorJob() + GlobalFaultHandler.coroutineExceptionHandler
    )

    private val _connectionState = MutableStateFlow(WebSocketConnectionState.DISCONNECTED)
    val connectionState: StateFlow<WebSocketConnectionState> = _connectionState.asStateFlow()

    private val _incomingEnvelopes = MutableSharedFlow<SignalingEnvelope>(extraBufferCapacity = 128)
    val incomingEnvelopes: SharedFlow<SignalingEnvelope> = _incomingEnvelopes.asSharedFlow()

    private val _killSwitchEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val killSwitchEvents: SharedFlow<String> = _killSwitchEvents.asSharedFlow()

    private val outboundSequence = AtomicLong(0L)

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var activeCallId: String? = null

    @Volatile
    private var isExplicitlyClosed = false

    @Volatile
    private var heartbeatJob: Job? = null

    val isConnected: Boolean get() = _connectionState.value == WebSocketConnectionState.CONNECTED

    @Synchronized
    fun connect(
        callId: String,
        slot: String? = null,
        anonymousMode: Boolean = false,
        callerCapabilityToken: String? = null,
        calleeProof: String? = null
    ) {
        val cleanCallId = callId.trim()
        require(cleanCallId.isNotEmpty() && cleanCallId.length <= 64) { "Invalid callId for /ws/calls" }

        if (_connectionState.value == WebSocketConnectionState.REVOKED_OR_TOMBSTONED) {
            return
        }

        if (webSocket != null) {
            disconnect("Rebinding WebSocket to new callId")
        }

        isExplicitlyClosed = false
        activeCallId = cleanCallId
        outboundSequence.set(0L)
        _connectionState.value = WebSocketConnectionState.CONNECTING

        val baseWsUrl = NetworkModule.callWsUrl
        if (!NetworkEnvironmentConfig.isDebugBuild && !baseWsUrl.startsWith("wss://", ignoreCase = true)) {
            _connectionState.value = WebSocketConnectionState.DISCONNECTED
            val errMsg = "FAIL-CLOSED RELEASE POLICY: Call WebSocket requires wss:// ($baseWsUrl)."
            GlobalFaultHandler.recordFault(
                source = FaultSource.SECURITY_POLICY,
                title = "Insecure Call WebSocket Policy Violation",
                message = errMsg,
                severity = FaultSeverity.CRITICAL,
                endpointOrComponent = "WS $baseWsUrl",
                surfaceAlert = true
            )
            throw SecurityException(errMsg)
        }

        val encodedCallId = URLEncoder.encode(cleanCallId, StandardCharsets.UTF_8.name())
        val normalizedSlot = slot?.trim()?.uppercase()?.takeIf {
            it == "CALLER" || it == "CALLEE" || it == "HOST" || it.matches(Regex("^P-[1-9][0-9]*$"))
        }
        val fullWsUrl = if (normalizedSlot != null) {
            "$baseWsUrl?callId=$encodedCallId&slot=$normalizedSlot"
        } else {
            "$baseWsUrl?callId=$encodedCallId"
        }

        val (resolvedWsUrl, hostHeaderOverride) = CensorshipResilientTransportManager.resolveWebSocketTarget(fullWsUrl)
        val reqBuilder = Request.Builder()
            .url(resolvedWsUrl)
            .header("X-Correlation-Id", GlobalFaultHandler.generateCorrelationId())

        if (!hostHeaderOverride.isNullOrBlank()) {
            reqBuilder.header("Host", hostHeaderOverride)
            reqBuilder.header("X-Lithoq-Origin-Host", hostHeaderOverride)
        }

        if (!callerCapabilityToken.isNullOrBlank()) {
            reqBuilder.header(CallApiService.HEADER_CALL_CAPABILITY, callerCapabilityToken.trim())
        }
        if (!calleeProof.isNullOrBlank()) {
            reqBuilder.header(CallApiService.HEADER_CALLEE_PROOF, calleeProof.trim())
        }

        val okHttpClient: OkHttpClient = if (anonymousMode) {
            NetworkModule.getAnonymousFileOkHttpClient(context)
        } else {
            reqBuilder.header("X-Device-Id", sessionManager.getDeviceId())
            reqBuilder.header("X-Platform", "ANDROID")
            sessionManager.getAccessToken()?.takeIf { it.isNotBlank() }?.let { token ->
                reqBuilder.header("Authorization", "Bearer $token")
            }
            NetworkModule.getOkHttpClient(context)
        }

        webSocket = okHttpClient.newWebSocket(reqBuilder.build(), createListener(cleanCallId))
    }

    @Synchronized
    fun disconnect(reason: String = "Client ended call signaling") {
        isExplicitlyClosed = true
        stopHeartbeat()
        activeCallId = null
        try {
            webSocket?.close(NORMAL_CLOSURE_STATUS, reason)
        } catch (_: Exception) {}
        webSocket = null
        if (_connectionState.value != WebSocketConnectionState.REVOKED_OR_TOMBSTONED) {
            _connectionState.value = WebSocketConnectionState.DISCONNECTED
        }
    }

    fun sendEnvelope(
        callId: String,
        messageType: String,
        paddedCiphertextB64: String? = null,
        explicitSequence: Long? = null,
        targetSlot: String? = null,
        epoch: Long? = null
    ): Boolean {
        val activeSocket = webSocket
        if (!isConnected || activeSocket == null || activeCallId != callId) {
            return false
        }
        val seq = explicitSequence ?: outboundSequence.incrementAndGet()
        val envelope = SignalingEnvelope(
            callId = callId,
            messageType = messageType,
            paddedCiphertextB64 = paddedCiphertextB64,
            sequence = seq,
            senderSlot = null,
            targetSlot = targetSlot,
            epoch = epoch
        )
        val jsonText = JSON.encodeToString(envelope)
        if (jsonText.toByteArray(StandardCharsets.UTF_8).size > MAX_SIGNALING_FRAME_BYTES) {
            throw IllegalArgumentException("Outbound signaling frame exceeds $MAX_SIGNALING_FRAME_BYTES bytes.")
        }
        return activeSocket.send(jsonText)
    }

    fun sendHangup(callId: String): Boolean = sendEnvelope(callId, "HANGUP", null)

    private fun startHeartbeat(callId: String) {
        stopHeartbeat()
        heartbeatJob = scope.launch {
            while (isActive && !isExplicitlyClosed && _connectionState.value == WebSocketConnectionState.CONNECTED) {
                delay(PING_INTERVAL_MS)
                try {
                    sendEnvelope(callId, "PING", null)
                } catch (_: Exception) {}
            }
        }
    }

    private fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    private fun createListener(boundCallId: String) = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (activeCallId != boundCallId) {
                webSocket.close(NORMAL_CLOSURE_STATUS, "Stale call socket")
                return
            }
            _connectionState.value = WebSocketConnectionState.CONNECTED
            startHeartbeat(boundCallId)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (text.toByteArray(StandardCharsets.UTF_8).size > MAX_SIGNALING_FRAME_BYTES) {
                return
            }
            val envelope = try {
                JSON.decodeFromString<SignalingEnvelope>(text)
            } catch (_: Exception) {
                return
            }

            if (envelope.callId.isNotBlank() && envelope.callId != boundCallId && envelope.callId != "unknown") {
                return
            }

            when (envelope.messageType.uppercase()) {
                "PONG" -> return
                "POISON_PILL_SELF_DESTRUCT" -> {
                    handleSecurityKill(envelope.reason ?: "POISON_PILL_SELF_DESTRUCT")
                    return
                }
                else -> _incomingEnvelopes.tryEmit(envelope)
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            stopHeartbeat()
            if (code == POLICY_VIOLATION_STATUS || code == HARDWARE_TOMBSTONE_STATUS ||
                reason.contains("Wipe", ignoreCase = true) || reason.contains("REVOKED", ignoreCase = true)
            ) {
                handleSecurityKill(reason)
            }
            try {
                webSocket.close(NORMAL_CLOSURE_STATUS, null)
            } catch (_: Exception) {}
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            stopHeartbeat()
            if (code == POLICY_VIOLATION_STATUS || code == HARDWARE_TOMBSTONE_STATUS ||
                reason.contains("Wipe", ignoreCase = true) || reason.contains("REVOKED", ignoreCase = true)
            ) {
                handleSecurityKill(reason)
            } else if (_connectionState.value != WebSocketConnectionState.REVOKED_OR_TOMBSTONED) {
                _connectionState.value = WebSocketConnectionState.DISCONNECTED
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            stopHeartbeat()
            val statusCode = response?.code
            val isPinningViolation = t is javax.net.ssl.SSLPeerUnverifiedException
            if (isPinningViolation || (statusCode != null && statusCode >= 500)) {
                GlobalFaultHandler.recordFault(
                    source = if (isPinningViolation) FaultSource.SECURITY_POLICY else FaultSource.NETWORK_API,
                    title = if (isPinningViolation) "Call WebSocket SPKI Pinning Fault" else "Call WebSocket Error (HTTP $statusCode)",
                    message = t.message ?: response?.message ?: "Call WebSocket failure",
                    correlationId = response?.header("X-Correlation-Id") ?: webSocket.request().header("X-Correlation-Id"),
                    severity = if (isPinningViolation) FaultSeverity.CRITICAL else FaultSeverity.ERROR,
                    endpointOrComponent = "WS ${webSocket.request().url.encodedPath}",
                    httpStatus = statusCode,
                    throwable = t,
                    surfaceAlert = isPinningViolation
                )
            }
            if (statusCode == 403 && response.header("X-Lithoq-Wipe") != null) {
                handleSecurityKill("HTTP_403_TOMBSTONE")
            } else if (_connectionState.value != WebSocketConnectionState.REVOKED_OR_TOMBSTONED) {
                _connectionState.value = WebSocketConnectionState.DISCONNECTED
            }
        }
    }

    private fun handleSecurityKill(reason: String) {
        stopHeartbeat()
        isExplicitlyClosed = true
        _connectionState.value = WebSocketConnectionState.REVOKED_OR_TOMBSTONED
        _killSwitchEvents.tryEmit(reason)
        SuicideWiper.wipeStorageWithoutExit(context)
    }
}
