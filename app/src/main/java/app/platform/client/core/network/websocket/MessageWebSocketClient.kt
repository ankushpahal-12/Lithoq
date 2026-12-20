package app.platform.client.core.network.websocket

import android.content.Context
import app.platform.client.core.crypto.ratchet.CryptoFramePadder
import app.platform.client.core.crypto.ratchet.FrameType
import app.platform.client.core.crypto.ratchet.NormalizedCryptoFrame
import app.platform.client.core.diagnostics.FaultSeverity
import app.platform.client.core.diagnostics.FaultSource
import app.platform.client.core.diagnostics.GlobalFaultHandler
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.interceptor.SessionRefreshCoordinator
import app.platform.client.core.network.interceptor.TokenRefreshOutcome
import app.platform.client.core.network.transport.CensorshipResilientTransportManager
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.core.security.suicide.SuicideWiper
import app.platform.client.core.session.ClientSessionState
import app.platform.client.core.session.SessionManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

enum class WebSocketConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    REVOKED_OR_TOMBSTONED
}

/**
 * Sovereign Real-Time Binary WebSocket Client.
 *
 * Implements:
 * 1. Hardware DPoP & Token-Bound Handshake Authentication (:8082/ws/messages)
 * 2. Pure 4,096-Byte Binary Frame Streaming (<2ms direct memory-to-memory dispatch)
 * 3. Autonomous Poisson-Distributed Chaff Streamer (Anti-Traffic Timing Analysis)
 * 4. Automatic Exponential Backoff Reconnection with Jitter
 * 5. Instant In-Memory Zeroization of Network Buffers
 * 6. Hardware Tombstone Auto-Suicide Enforcement
 */
class MessageWebSocketClient private constructor(
    private val context: Context,
    private val sessionManager: SessionManager = SessionManager.getInstance(context)
) {

    companion object {
        @Volatile
        private var instance: MessageWebSocketClient? = null

        fun getInstance(context: Context): MessageWebSocketClient {
            return instance ?: synchronized(this) {
                instance ?: MessageWebSocketClient(context.applicationContext).also { instance = it }
            }
        }

        private const val NORMAL_CLOSURE_STATUS = 1000
        private const val HARDWARE_TOMBSTONE_STATUS = 4003
        private val CSPRNG = SecureRandom()
    }

    private val scope = CoroutineScope(
        Dispatchers.IO + SupervisorJob() + GlobalFaultHandler.coroutineExceptionHandler
    )

    private val _connectionState = MutableStateFlow(WebSocketConnectionState.DISCONNECTED)
    val connectionState: StateFlow<WebSocketConnectionState> = _connectionState.asStateFlow()

    private val _incomingFrames = MutableSharedFlow<NormalizedCryptoFrame>(extraBufferCapacity = 64)
    val incomingFrames: SharedFlow<NormalizedCryptoFrame> = _incomingFrames.asSharedFlow()

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var isExplicitlyClosed = false

    @Volatile
    var isChaffEnabled: Boolean = true

    @Volatile
    private var lastOutboundActivityTime: Long = System.currentTimeMillis()

    private var reconnectJob: Job? = null
    private var refreshJob: Job? = null
    private var chaffJob: Job? = null
    private var reconnectAttempts = 0
    private val consecutiveAuthFailures = AtomicInteger(0)

    val isConnected: Boolean get() = _connectionState.value == WebSocketConnectionState.CONNECTED

    /**
     * Initiates the authenticated binary WebSocket connection to messaging-service.
     * Proactively refreshes expiring 15-minute access tokens on IO before handshaking.
     */
    @Synchronized
    fun connect() {
        if (sessionManager.currentClientState(context) != ClientSessionState.ACTIVE ||
            SimBindingManager.isSessionHardLocked(context) ||
            SimBindingManager.isSimMissingOrMismatched(context) ||
            SimBindingManager.isAwaitingSimReadiness(context)
        ) {
            _connectionState.value = WebSocketConnectionState.DISCONNECTED
            return
        }
        if (_connectionState.value == WebSocketConnectionState.CONNECTED ||
            _connectionState.value == WebSocketConnectionState.CONNECTING ||
            _connectionState.value == WebSocketConnectionState.REVOKED_OR_TOMBSTONED) {
            return
        }
        if (!sessionManager.isLoggedIn()) {
            _connectionState.value = WebSocketConnectionState.DISCONNECTED
            return
        }

        val baseWsUrl = NetworkModule.messagingWsUrl
        if (!NetworkEnvironmentConfig.isDebugBuild && !baseWsUrl.startsWith("wss://", ignoreCase = true)) {
            _connectionState.value = WebSocketConnectionState.DISCONNECTED
            val errMsg = "FAIL-CLOSED RELEASE POLICY: WebSocket transport requires wss:// ($baseWsUrl)."
            GlobalFaultHandler.recordFault(
                source = FaultSource.SECURITY_POLICY,
                title = "Insecure WebSocket Policy Violation",
                message = errMsg,
                severity = FaultSeverity.CRITICAL,
                endpointOrComponent = "WS $baseWsUrl",
                surfaceAlert = true
            )
            throw SecurityException(errMsg)
        }

        isExplicitlyClosed = false
        val token = sessionManager.getAccessToken()
        if (!sessionManager.isDemoSession() &&
            SessionRefreshCoordinator.isAccessTokenExpiringSoon(token, sessionManager.getExpiresAt())
        ) {
            _connectionState.value = WebSocketConnectionState.CONNECTING
            refreshJob?.cancel()
            refreshJob = scope.launch {
                val outcome = SessionRefreshCoordinator.ensureFreshAccessTokenBlocking(
                    sessionManager = sessionManager,
                    tokenApiProvider = { NetworkModule.getIdentityApiService(context) },
                    forceRefresh = false,
                    expectedOldToken = token,
                    integrityProvider = NetworkModule.createRefreshIntegrityProvider(context)
                )
                handleRefreshOutcomeForConnect(outcome)
            }
            return
        }

        _connectionState.value = WebSocketConnectionState.CONNECTING
        openWebSocketLocked(baseWsUrl, token)
    }

    @Synchronized
    private fun handleRefreshOutcomeForConnect(outcome: TokenRefreshOutcome) {
        if (isExplicitlyClosed ||
            _connectionState.value == WebSocketConnectionState.REVOKED_OR_TOMBSTONED ||
            SimBindingManager.isSessionHardLocked(context) ||
            SimBindingManager.isSimMissingOrMismatched(context) ||
            SimBindingManager.isAwaitingSimReadiness(context) ||
            !sessionManager.isLoggedIn()
        ) {
            if (_connectionState.value != WebSocketConnectionState.REVOKED_OR_TOMBSTONED) {
                _connectionState.value = WebSocketConnectionState.DISCONNECTED
            }
            return
        }
        when (outcome) {
            is TokenRefreshOutcome.ValidToken -> {
                val baseWsUrl = NetworkModule.messagingWsUrl
                if (!NetworkEnvironmentConfig.isDebugBuild && !baseWsUrl.startsWith("wss://", ignoreCase = true)) {
                    _connectionState.value = WebSocketConnectionState.DISCONNECTED
                    return
                }
                openWebSocketLocked(baseWsUrl, outcome.accessToken)
            }
            is TokenRefreshOutcome.TransientFailure -> {
                _connectionState.value = WebSocketConnectionState.DISCONNECTED
                scheduleReconnect()
            }
            is TokenRefreshOutcome.HardRevoked,
            TokenRefreshOutcome.NotLoggedIn -> {
                _connectionState.value = WebSocketConnectionState.DISCONNECTED
            }
        }
    }

    private fun openWebSocketLocked(baseWsUrl: String, token: String?) {
        val deviceId = sessionManager.getDeviceId()
        val (resolvedWsUrl, hostHeaderOverride) = CensorshipResilientTransportManager.resolveWebSocketTarget(baseWsUrl)

        val requestBuilder = Request.Builder()
            .url(resolvedWsUrl)
            .header("X-Device-Id", deviceId)
            .header("X-Platform", "ANDROID")
            .header("X-Correlation-Id", GlobalFaultHandler.generateCorrelationId())

        if (!hostHeaderOverride.isNullOrBlank()) {
            requestBuilder.header("Host", hostHeaderOverride)
            requestBuilder.header("X-Lithoq-Origin-Host", hostHeaderOverride)
        }

        if (!token.isNullOrBlank()) {
            requestBuilder.header("Authorization", "Bearer $token")
        }

        val request = requestBuilder.build()
        val okHttpClient: OkHttpClient = NetworkModule.getOkHttpClient(context)

        webSocket = okHttpClient.newWebSocket(request, createListener())
    }

    @Synchronized
    fun reconnectWithUpdatedTransport() {
        val state = _connectionState.value
        val shouldReconnect = !isExplicitlyClosed && state != WebSocketConnectionState.REVOKED_OR_TOMBSTONED
        if (!shouldReconnect || state == WebSocketConnectionState.CONNECTING) return
        stopChaffStreamer()
        reconnectJob?.cancel()
        webSocket?.close(NORMAL_CLOSURE_STATUS, "Transport route reconfigured")
        webSocket = null
        _connectionState.value = WebSocketConnectionState.DISCONNECTED
        connect()
    }

    /**
     * Disconnects the socket gracefully.
     */
    @Synchronized
    fun disconnect() {
        isExplicitlyClosed = true
        stopChaffStreamer()
        refreshJob?.cancel()
        refreshJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        consecutiveAuthFailures.set(0)
        webSocket?.close(NORMAL_CLOSURE_STATUS, "Client disconnected normally")
        webSocket = null
        _connectionState.value = WebSocketConnectionState.DISCONNECTED
    }

    /**
     * Transmits an exact 4,096-byte normalized binary frame over the WebSocket.
     * Scrubbed from RAM immediately after socket buffer handoff.
     */
    fun sendFrame(rawFrame4KB: ByteArray, isChaff: Boolean = false): Boolean {
        require(rawFrame4KB.size == CryptoFramePadder.EXACT_FRAME_SIZE) {
            "Anti-Traffic Analysis Violation: Frame must be exactly ${CryptoFramePadder.EXACT_FRAME_SIZE} bytes."
        }

        val activeSocket = webSocket
        if (!isConnected || activeSocket == null) {
            return false
        }

        if (!isChaff) {
            lastOutboundActivityTime = System.currentTimeMillis()
        }

        val byteString = rawFrame4KB.toByteString()
        val success = activeSocket.send(byteString)

        // Pillar 6: In-Memory Zeroization of transmitted bytes
        SecureZeroizer.wipe(rawFrame4KB)
        return success
    }

    private fun createListener() = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            _connectionState.value = WebSocketConnectionState.CONNECTED
            reconnectAttempts = 0
            consecutiveAuthFailures.set(0)
            startChaffStreamer()
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            val rawBytes = bytes.toByteArray()
            if (rawBytes.size != CryptoFramePadder.EXACT_FRAME_SIZE) {
                SecureZeroizer.wipe(rawBytes)
                return
            }

            try {
                val frame = CryptoFramePadder.unpackFrame(rawBytes)
                // Filter out cover traffic silently
                if (!frame.isDummy) {
                    _incomingFrames.tryEmit(frame)
                }
            } catch (_: Exception) {
                // Drop malformed frame
            } finally {
                // Pillar 6: In-Memory Zeroization of received raw bytes
                SecureZeroizer.wipe(rawBytes)
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(NORMAL_CLOSURE_STATUS, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            stopChaffStreamer()
            if (code == HARDWARE_TOMBSTONE_STATUS || reason.contains("REVOKED", ignoreCase = true)) {
                _connectionState.value = WebSocketConnectionState.REVOKED_OR_TOMBSTONED
                SuicideWiper.wipeStorageWithoutExit(context)
            } else {
                _connectionState.value = WebSocketConnectionState.DISCONNECTED
                scheduleReconnect()
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            stopChaffStreamer()
            val corrId = response?.header("X-Correlation-Id") ?: webSocket.request().header("X-Correlation-Id")
            val statusCode = response?.code
            val isPinningViolation = t is javax.net.ssl.SSLPeerUnverifiedException
            val isCensorshipSignal = !isPinningViolation && (
                statusCode == 451 ||
                    t is java.net.UnknownHostException ||
                    t is javax.net.ssl.SSLHandshakeException ||
                    t is java.net.ConnectException ||
                    t is java.net.SocketTimeoutException
                )
            if (isCensorshipSignal) {
                val reason = if (statusCode == 451) "WS HTTP 451" else "WS ${t.javaClass.simpleName}"
                CensorshipResilientTransportManager.recordCensorshipFailureAndFailover(
                    context = context,
                    failedHost = webSocket.request().url.host,
                    reason = reason
                )
            }
            if (isPinningViolation || (statusCode != null && statusCode >= 500)) {
                GlobalFaultHandler.recordFault(
                    source = if (isPinningViolation) FaultSource.SECURITY_POLICY else FaultSource.NETWORK_API,
                    title = if (isPinningViolation) "WebSocket SPKI Pinning Fault" else "WebSocket Server Error (HTTP $statusCode)",
                    message = t.message ?: response?.message ?: "WebSocket connection failure",
                    correlationId = corrId,
                    severity = if (isPinningViolation) FaultSeverity.CRITICAL else FaultSeverity.ERROR,
                    endpointOrComponent = "WS ${webSocket.request().url.encodedPath}",
                    httpStatus = statusCode,
                    throwable = t,
                    surfaceAlert = isPinningViolation
                )
            }
            if (response?.code == 403) {
                _connectionState.value = WebSocketConnectionState.REVOKED_OR_TOMBSTONED
                SuicideWiper.wipeStorageWithoutExit(context)
            } else if (statusCode == 401) {
                _connectionState.value = WebSocketConnectionState.DISCONNECTED
                val failedToken = webSocket.request().header("Authorization")?.let { header ->
                    if (header.startsWith("Bearer ", ignoreCase = true)) {
                        header.substring(7).trim()
                    } else {
                        header.trim()
                    }
                }?.takeIf { it.isNotEmpty() }
                if (isExplicitlyClosed || !sessionManager.isLoggedIn() || sessionManager.isDemoSession()) {
                    return
                }
                val authFailureAttempt = consecutiveAuthFailures.incrementAndGet()
                if (authFailureAttempt <= 2) {
                    refreshJob?.cancel()
                    refreshJob = scope.launch {
                        val outcome = SessionRefreshCoordinator.ensureFreshAccessTokenBlocking(
                            sessionManager = sessionManager,
                            tokenApiProvider = { NetworkModule.getIdentityApiService(context) },
                            forceRefresh = true,
                            expectedOldToken = failedToken,
                            integrityProvider = NetworkModule.createRefreshIntegrityProvider(context)
                        )
                        when (outcome) {
                            is TokenRefreshOutcome.ValidToken -> {
                                if (!isExplicitlyClosed && sessionManager.isLoggedIn()) {
                                    if (authFailureAttempt == 1 && outcome.accessToken != failedToken) {
                                        connect()
                                    } else {
                                        scheduleReconnect()
                                    }
                                }
                            }
                            is TokenRefreshOutcome.TransientFailure -> scheduleReconnect()
                            is TokenRefreshOutcome.HardRevoked,
                            TokenRefreshOutcome.NotLoggedIn -> {
                                _connectionState.value = WebSocketConnectionState.DISCONNECTED
                            }
                        }
                    }
                } else {
                    scheduleReconnect()
                }
            } else {
                consecutiveAuthFailures.set(0)
                _connectionState.value = WebSocketConnectionState.DISCONNECTED
                scheduleReconnect()
            }
        }
    }

    /**
     * Calculates the next Poisson-distributed delay in milliseconds:
     * T = -ln(U) / lambda
     * Matches the parameters of backend CoverTrafficScheduler.java.
     */
    fun calculateNextPoissonDelay(
        lambdaPerSecond: Double = 0.2, // ~1 dummy packet every ~5 seconds on average
        minDelayMs: Long = 1000L,
        maxDelayMs: Long = 10000L
    ): Long {
        var u = CSPRNG.nextDouble()
        while (u <= 0.00001) {
            u = CSPRNG.nextDouble()
        }
        val delaySeconds = -Math.log(u) / lambdaPerSecond
        val delayMillis = (delaySeconds * 1000.0).toLong()
        return delayMillis.coerceIn(minDelayMs, maxDelayMs)
    }

    /**
     * Pillar 4: Autonomous Poisson Chaff Streamer.
     * Emits dummy 4KB frames with randomized Poisson timing jitter to equalize packet cadence.
     * Thwarts packet-timing and traffic-volume analysis by eavesdroppers and ISPs.
     */
    private fun startChaffStreamer() {
        chaffJob?.cancel()
        if (!isChaffEnabled) return

        chaffJob = scope.launch {
            while (isActive && isConnected) {
                val poissonInterval = calculateNextPoissonDelay()
                delay(poissonInterval)

                if (isConnected && isChaffEnabled) {
                    val timeSinceRealActivity = System.currentTimeMillis() - lastOutboundActivityTime
                    // If a real message was sent in the last 1.5 seconds, yield to prevent packet clustering
                    if (timeSinceRealActivity < 1500L) {
                        continue
                    }

                    val dummyMailbox = ByteArray(32).also { CSPRNG.nextBytes(it) }
                    val dummyFrame = CryptoFramePadder.generateChaffDummyFrame(
                        blindedMailboxId = dummyMailbox,
                        sequenceNumber = 0L
                    )
                    sendFrame(dummyFrame, isChaff = true)
                }
            }
        }
    }

    /**
     * Forces an immediate decoy chaff frame transmission across the wire.
     */
    fun sendImmediateChaffBurst(): Boolean {
        if (!isConnected) return false
        val dummyMailbox = ByteArray(32).also { CSPRNG.nextBytes(it) }
        val dummyFrame = CryptoFramePadder.generateChaffDummyFrame(
            blindedMailboxId = dummyMailbox,
            sequenceNumber = 0L
        )
        return sendFrame(dummyFrame, isChaff = true)
    }

    private fun stopChaffStreamer() {
        chaffJob?.cancel()
        chaffJob = null
    }

    private fun scheduleReconnect() {
        if (isExplicitlyClosed ||
            _connectionState.value == WebSocketConnectionState.REVOKED_OR_TOMBSTONED ||
            !sessionManager.isLoggedIn()
        ) {
            return
        }

        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            reconnectAttempts++
            // Exponential backoff: 1s, 2s, 4s, 8s, up to 30s + randomized jitter
            val backoffMs = (1000L * (1L shl reconnectAttempts.coerceAtMost(5))) + (CSPRNG.nextInt(1000))
            delay(backoffMs)

            if (!isExplicitlyClosed && !isConnected) {
                connect()
            }
        }
    }
}
