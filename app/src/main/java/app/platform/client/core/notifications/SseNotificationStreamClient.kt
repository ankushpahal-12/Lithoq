package app.platform.client.core.notifications

import android.content.Context
import android.util.Log
import app.platform.client.core.diagnostics.FaultSeverity
import app.platform.client.core.diagnostics.FaultSource
import app.platform.client.core.diagnostics.GlobalFaultHandler
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.NotificationEventDto
import app.platform.client.core.network.interceptor.SessionRefreshCoordinator
import app.platform.client.core.network.interceptor.TokenRefreshOutcome
import app.platform.client.core.network.transport.CensorshipResilientTransportManager
import app.platform.client.core.session.ClientSessionState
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
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Request
import java.util.UUID
import java.util.concurrent.TimeUnit

enum class SseConnectionStatus(val label: String) {
    IDLE("Idle"),
    CONNECTING("Connecting"),
    CONNECTED("Live SSE"),
    PAUSED("Paused"),
    ERROR("Reconnecting")
}

data class NotificationFeedEntry(
    val id: String = UUID.randomUUID().toString(),
    val eventType: String,
    val title: String,
    val summary: String,
    val timestampEpochMs: Long = System.currentTimeMillis(),
    val suppressedByMuteOrOff: Boolean = false
)

/**
 * Persistent Server-Sent Events (SSE) client subscribing to GET /api/v1/notifications/stream.
 *
 * Clones NetworkModule's hardened OkHttpClient (with DoH, Fronting/Bridge routing, SPKI pinning,
 * AuthTokenInterceptor, DPoPInterceptor, and SovereignTokenAuthenticator) and overrides only
 * readTimeout = 0 for infinite streaming with heartbeat tolerance.
 */
object SseNotificationStreamClient {

    private const val TAG = "SseNotificationClient"
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val streamScope = CoroutineScope(
        Dispatchers.IO + SupervisorJob() + GlobalFaultHandler.coroutineExceptionHandler
    )
    private val stateLock = Any()

    @Volatile
    private var streamJob: Job? = null

    @Volatile
    private var activeCall: Call? = null

    private val _status = MutableStateFlow(SseConnectionStatus.IDLE)
    val status: StateFlow<SseConnectionStatus> = _status.asStateFlow()

    private val _lastEventEpochMs = MutableStateFlow(0L)
    val lastEventEpochMs: StateFlow<Long> = _lastEventEpochMs.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _recentFeed = MutableStateFlow<List<NotificationFeedEntry>>(emptyList())
    val recentFeed: StateFlow<List<NotificationFeedEntry>> = _recentFeed.asStateFlow()

    private val _events = MutableSharedFlow<NotificationEventDto>(extraBufferCapacity = 32)
    val events: SharedFlow<NotificationEventDto> = _events.asSharedFlow()

    fun start(context: Context) {
        val appContext = context.applicationContext
        val prefs = NotificationPreferencesManager.getPreferences(appContext)
        val sessionManager = SessionManager.getInstance(appContext)

        if (!prefs.notificationsEnabled || !prefs.realtimeSseEnabled) {
            stop(pausedByUser = true)
            return
        }
        if (sessionManager.currentClientState(appContext) != ClientSessionState.ACTIVE) {
            stop(pausedByUser = false)
            return
        }

        synchronized(stateLock) {
            if (streamJob?.isActive == true) {
                return
            }
            _status.value = SseConnectionStatus.CONNECTING
            _lastError.value = null
            streamJob = streamScope.launch {
                runStreamLoop(appContext)
            }
        }
    }

    fun restart(context: Context) {
        stop(pausedByUser = false)
        start(context)
    }

    fun onTransportRouteChanged(context: Context) {
        val shouldRestart = synchronized(stateLock) {
            streamJob?.isActive == true && _status.value == SseConnectionStatus.ERROR
        }
        if (shouldRestart) {
            restart(context.applicationContext)
        }
    }

    fun stop(pausedByUser: Boolean = false) {
        synchronized(stateLock) {
            try {
                activeCall?.cancel()
            } catch (_: Exception) {
            } finally {
                activeCall = null
            }
            streamJob?.cancel()
            streamJob = null
            _status.value = if (pausedByUser) SseConnectionStatus.PAUSED else SseConnectionStatus.IDLE
        }
    }

    fun recordFeedEntry(entry: NotificationFeedEntry) {
        synchronized(stateLock) {
            _lastEventEpochMs.value = entry.timestampEpochMs
            _recentFeed.value = (listOf(entry) + _recentFeed.value).take(12)
        }
    }

    private suspend fun runStreamLoop(context: Context) {
        var backoffMs = 2_000L
        while (streamScope.isActive) {
            val prefs = NotificationPreferencesManager.getPreferences(context)
            val session = SessionManager.getInstance(context)
            if (!prefs.notificationsEnabled || !prefs.realtimeSseEnabled) {
                _status.value = SseConnectionStatus.PAUSED
                return
            }
            if (session.currentClientState(context) != ClientSessionState.ACTIVE) {
                _status.value = SseConnectionStatus.IDLE
                return
            }

            _status.value = SseConnectionStatus.CONNECTING
            try {
                NetworkModule.initialize(context)
                if (!session.isDemoSession() &&
                    SessionRefreshCoordinator.isAccessTokenExpiringSoon(
                        accessToken = session.getAccessToken(),
                        fallbackExpiresAtIso = session.getExpiresAt()
                    )
                ) {
                    val outcome = SessionRefreshCoordinator.ensureFreshAccessTokenBlocking(
                        sessionManager = session,
                        tokenApiProvider = { NetworkModule.getIdentityApiService(context) },
                        forceRefresh = false,
                        integrityProvider = NetworkModule.createRefreshIntegrityProvider(context)
                    )
                    if (outcome is TokenRefreshOutcome.HardRevoked || !session.isLoggedIn()) {
                        _status.value = SseConnectionStatus.IDLE
                        return
                    }
                }
                val base = NetworkModule.baseUrl.removeSuffix("/")
                val sseUrl = "$base/api/v1/notifications/stream"
                val streamingClient = NetworkModule.getOkHttpClient(context)
                    .newBuilder()
                    .readTimeout(0L, TimeUnit.MILLISECONDS)
                    .retryOnConnectionFailure(true)
                    .build()

                val reqCorrelationId = GlobalFaultHandler.generateCorrelationId()
                val request = Request.Builder()
                    .url(sseUrl)
                    .header("Accept", "text/event-stream")
                    .header("Cache-Control", "no-cache")
                    .header("X-Correlation-Id", reqCorrelationId)
                    .get()
                    .build()

                val call = streamingClient.newCall(request)
                activeCall = call

                call.execute().use { response ->
                    val respCorrId = response.header("X-Correlation-Id")?.takeIf { it.isNotBlank() } ?: reqCorrelationId
                    if (response.code == 401) {
                        _lastError.value = "Session unauthorized (HTTP 401)"
                        if (!SessionManager.getInstance(context).isLoggedIn()) {
                            _status.value = SseConnectionStatus.IDLE
                            return
                        }
                        _status.value = SseConnectionStatus.ERROR
                    } else if (!response.isSuccessful) {
                        _status.value = SseConnectionStatus.ERROR
                        _lastError.value = "SSE stream failed (HTTP ${response.code})"
                        if (response.code == 451) {
                            CensorshipResilientTransportManager.recordCensorshipFailureAndFailover(
                                context = context,
                                failedHost = response.request.url.host,
                                reason = "SSE HTTP 451"
                            )
                        } else if (response.code >= 500) {
                            GlobalFaultHandler.recordFault(
                                source = FaultSource.NOTIFICATION_STREAM,
                                title = "SSE Stream Server Error (HTTP ${response.code})",
                                message = "Notification stream returned HTTP ${response.code}",
                                correlationId = respCorrId,
                                severity = FaultSeverity.ERROR,
                                endpointOrComponent = "GET /api/v1/notifications/stream",
                                httpStatus = response.code,
                                surfaceAlert = false
                            )
                        }
                    } else {
                        val body = response.body
                        if (body == null) {
                            _status.value = SseConnectionStatus.ERROR
                            _lastError.value = "Empty SSE response body"
                        } else {
                            backoffMs = 2_000L
                            _status.value = SseConnectionStatus.CONNECTED
                            _lastError.value = null
                            readSseFrames(body.source())
                        }
                    }
                }
            } catch (e: Exception) {
                val isPinningViolation = e is javax.net.ssl.SSLPeerUnverifiedException
                val isCensorshipSignal = !isPinningViolation && (
                    e is java.net.UnknownHostException ||
                        e is javax.net.ssl.SSLHandshakeException ||
                        e is java.net.ConnectException ||
                        e is java.net.SocketTimeoutException
                    )
                if (isCensorshipSignal) {
                    CensorshipResilientTransportManager.recordCensorshipFailureAndFailover(
                        context = context,
                        failedHost = NetworkModule.baseUrl.let { java.net.URI.create(it).host.orEmpty() },
                        reason = "SSE ${e.javaClass.simpleName}"
                    )
                }
                if (isPinningViolation) {
                    GlobalFaultHandler.recordFault(
                        source = FaultSource.SECURITY_POLICY,
                        title = "SSE Stream SPKI Pinning Fault",
                        message = e.message ?: e.javaClass.simpleName,
                        severity = FaultSeverity.CRITICAL,
                        endpointOrComponent = "GET /api/v1/notifications/stream",
                        throwable = e,
                        surfaceAlert = true
                    )
                }
                if (streamScope.isActive && SessionManager.getInstance(context).isLoggedIn()) {
                    _status.value = SseConnectionStatus.ERROR
                    _lastError.value = e.message ?: "Stream disconnected"
                    Log.w(TAG, "SSE stream error: ${e.message}")
                }
            } finally {
                activeCall = null
            }

            val latestPrefs = NotificationPreferencesManager.getPreferences(context)
            if (!latestPrefs.notificationsEnabled || !latestPrefs.realtimeSseEnabled) {
                _status.value = SseConnectionStatus.PAUSED
                return
            }
            if (!SessionManager.getInstance(context).isLoggedIn()) {
                _status.value = SseConnectionStatus.IDLE
                return
            }

            delay(backoffMs)
            backoffMs = (backoffMs * 2L).coerceAtMost(60_000L)
        }
    }

    private fun readSseFrames(source: okio.BufferedSource) {
        var eventName: String? = null
        val dataLines = mutableListOf<String>()

        while (!source.exhausted()) {
            val line = source.readUtf8Line() ?: break
            when {
                line.isEmpty() -> {
                    if (dataLines.isNotEmpty() || !eventName.isNullOrBlank()) {
                        dispatchFrame(eventName, dataLines.joinToString("\n"))
                    }
                    eventName = null
                    dataLines.clear()
                }
                line.startsWith(":") -> {
                    // Heartbeat comment (: ping) keeps connection healthy
                    _status.value = SseConnectionStatus.CONNECTED
                }
                line.startsWith("event:") -> {
                    eventName = line.removePrefix("event:").trim()
                }
                line.startsWith("data:") -> {
                    dataLines.add(line.removePrefix("data:").trimStart())
                }
            }
        }
    }

    private fun dispatchFrame(rawEventName: String?, rawData: String) {
        val parsed = try {
            if (rawData.startsWith("{")) {
                json.decodeFromString(NotificationEventDto.serializer(), rawData)
            } else {
                NotificationEventDto(
                    eventType = rawEventName.orEmpty(),
                    message = rawData
                )
            }
        } catch (_: Exception) {
            NotificationEventDto(
                eventType = rawEventName.orEmpty(),
                message = rawData
            )
        }

        val resolvedType = parsed.eventType.ifBlank { parsed.status.orEmpty() }
            .ifBlank { rawEventName.orEmpty() }
            .uppercase()

        if (resolvedType.isBlank()) return

        _lastEventEpochMs.value = System.currentTimeMillis()
        _events.tryEmit(parsed.copy(eventType = resolvedType))
    }
}
