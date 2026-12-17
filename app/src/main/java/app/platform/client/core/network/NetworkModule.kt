package app.platform.client.core.network

import android.content.Context
import android.os.Build
import app.platform.client.R
import app.platform.client.core.crypto.attestation.StrongBoxAttestor
import app.platform.client.core.crypto.vault.BackupEnclaveOprfClient
import app.platform.client.core.network.api.CallApiService
import app.platform.client.core.network.api.FileApiService
import app.platform.client.core.network.api.IdentityApiService
import app.platform.client.core.network.api.MessagingApiService
import app.platform.client.core.network.dpop.DPoPInterceptor
import app.platform.client.core.network.websocket.CallSignalingWebSocketClient
import app.platform.client.core.network.websocket.MessageWebSocketClient
import app.platform.client.core.network.factory.HttpClientFactory
import app.platform.client.core.network.factory.RetrofitFactory
import app.platform.client.core.network.interceptor.*
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.network.model.safeApiCall
import app.platform.client.core.network.monitor.NetworkMonitor
import app.platform.client.core.network.monitor.NetworkRiskAssessor
import app.platform.client.core.network.monitor.NetworkStatus
import app.platform.client.core.network.security.BuildFailClosedGuard
import app.platform.client.core.network.transport.CensorshipResilientTransportManager
import app.platform.client.core.notifications.SseNotificationStreamClient
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.core.session.SessionManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import retrofit2.Response
import java.io.IOException

/**
 * Sovereign Network Manager & Module.
 *
 * Central orchestrator for all network operations in Lithoq:
 * 1. HardwareTombstoneInterceptor: Auto-Suicide wipe on 403 hardware revoke ("HARDWARE_PERMANENTLY_REVOKED").
 * 2. PlatformGuardInterceptor: Attaches 'X-Platform: ANDROID' + 'X-Device-Id'.
 * 3. RFC 9449 DPoP: Hardware-attested single-use Proof-of-Possession signatures.
 * 4. Micro-PoW (mPoW): Autonomous Hashcash anti-abuse challenge solving.
 * 5. SovereignTokenAuthenticator: Thread-safe mutex-guarded 401 token refresh.
 * 6. RateLimitRetryInterceptor: Exponential backoff with jitter on 429.
 * 7. AuthTokenInterceptor: Dynamic Bearer token injection from SessionManager.
 * 8. AntiForensic & Traffic Padding: 512-byte quantum padding & zero-disk cache.
 * 9. NetworkMonitor: Reactive network status (Flow<NetworkStatus>).
 * 10. Universal safeApiCall: Typed NetworkResult<T> error mapping.
 */
object NetworkModule {

    private const val PREFS_NAME = "lithoq_dev_network_prefs"
    private const val KEY_IDENTITY_URL = "identity_base_url"
    private const val KEY_MESSAGING_URL = "messaging_base_url"
    private const val KEY_FILE_URL = "file_base_url"
    private const val KEY_CALL_URL = "call_base_url"

    @Volatile
    private var initialized = false

    private fun assertDebugMutableEndpoint(propertyName: String) {
        if (!NetworkEnvironmentConfig.isDebugBuild) {
            throw SecurityException(
                "FAIL-CLOSED RELEASE POLICY: NetworkModule.$propertyName cannot be overridden at runtime in release builds."
            )
        }
    }

    @Volatile
    private var _baseUrl: String = resolveDefaultBaseUrl(
        port = 8081,
        buildConfigOverride = "",
        isEmulator = isAndroidEmulator()
    )

    var baseUrl: String
        get() = _baseUrl
        set(value) {
            assertDebugMutableEndpoint("baseUrl")
            _baseUrl = normalizeBaseUrl(value)
            resetService()
        }

    @Volatile
    private var _messagingBaseUrl: String = resolveDefaultBaseUrl(
        port = 8082,
        buildConfigOverride = "",
        isEmulator = isAndroidEmulator()
    )

    var messagingBaseUrl: String
        get() = _messagingBaseUrl
        set(value) {
            assertDebugMutableEndpoint("messagingBaseUrl")
            _messagingBaseUrl = normalizeBaseUrl(value)
            resetMessagingService()
        }

    @Volatile
    private var _fileBaseUrl: String = resolveDefaultBaseUrl(
        port = 8083,
        buildConfigOverride = "",
        isEmulator = isAndroidEmulator()
    )

    var fileBaseUrl: String
        get() = _fileBaseUrl
        set(value) {
            assertDebugMutableEndpoint("fileBaseUrl")
            _fileBaseUrl = normalizeBaseUrl(value)
            resetFileService()
        }

    @Volatile
    private var _callBaseUrl: String = resolveDefaultBaseUrl(
        port = 8084,
        buildConfigOverride = "",
        isEmulator = isAndroidEmulator()
    )

    var callBaseUrl: String
        get() = _callBaseUrl
        set(value) {
            assertDebugMutableEndpoint("callBaseUrl")
            _callBaseUrl = normalizeBaseUrl(value)
            resetCallService()
        }

    val messagingWsUrl: String
        get() {
            val base = messagingBaseUrl.removeSuffix("/")
            return if (base.startsWith("https://")) {
                base.replace("https://", "wss://") + "/ws/messages"
            } else {
                base.replace("http://", "ws://") + "/ws/messages"
            }
        }

    val callWsUrl: String
        get() {
            val base = callBaseUrl.removeSuffix("/")
            return if (base.startsWith("https://")) {
                base.replace("https://", "wss://") + "/ws/calls"
            } else {
                base.replace("http://", "ws://") + "/ws/calls"
            }
        }

    internal fun resolveDefaultBaseUrl(
        port: Int,
        buildConfigOverride: String,
        isEmulator: Boolean,
        isDebugBuild: Boolean = NetworkEnvironmentConfig.isDebugBuild
    ): String {
        val trimmedOverride = buildConfigOverride.trim()
        if (trimmedOverride.isNotEmpty()) {
            return normalizeBaseUrl(trimmedOverride, isDebugBuild = isDebugBuild)
        }
        if (!isDebugBuild) {
            return "https://${SovereignCertificatePinner.DEFAULT_PRODUCTION_DOMAIN}/"
        }
        val host = if (isEmulator) "10.0.2.2" else "localhost"
        return "http://$host:$port/"
    }

    internal fun normalizeBaseUrl(
        rawUrl: String,
        isDebugBuild: Boolean = NetworkEnvironmentConfig.isDebugBuild
    ): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return trimmed
        val withScheme = when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("http://", ignoreCase = true) -> {
                if (!isDebugBuild) {
                    throw SecurityException("FAIL-CLOSED RELEASE POLICY: Cleartext http:// URLs are prohibited in release builds ($trimmed).")
                }
                trimmed
            }
            else -> if (isDebugBuild) "http://$trimmed" else "https://$trimmed"
        }
        return if (withScheme.endsWith("/")) withScheme else "$withScheme/"
    }

    private fun safeResUrl(context: Context, resId: Int): String {
        return try {
            context.getString(resId).trim()
        } catch (_: Throwable) {
            ""
        }
    }

    private fun isAndroidEmulator(): Boolean {
        return try {
            val fingerprint = Build.FINGERPRINT.orEmpty()
            val model = Build.MODEL.orEmpty()
            val manufacturer = Build.MANUFACTURER.orEmpty()
            val brand = Build.BRAND.orEmpty()
            val device = Build.DEVICE.orEmpty()
            val product = Build.PRODUCT.orEmpty()
            val hardware = Build.HARDWARE.orEmpty()

            fingerprint.startsWith("generic") ||
                fingerprint.startsWith("unknown") ||
                model.contains("google_sdk") ||
                model.contains("Emulator") ||
                model.contains("Android SDK built for") ||
                manufacturer.contains("Genymotion") ||
                hardware.contains("goldfish") ||
                hardware.contains("ranchu") ||
                (brand.startsWith("generic") && device.startsWith("generic")) ||
                product == "google_sdk" ||
                product == "sdk_gphone64_x86_64" ||
                product == "emulator" ||
                product == "simulator"
        } catch (_: Throwable) {
            false
        }
    }

    fun initialize(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appCtx = context.applicationContext
            BuildFailClosedGuard.lockDebugBypassesInRelease()
            CensorshipResilientTransportManager.initialize(appCtx)
            CensorshipResilientTransportManager.setOnRouteChangedListener {
                onTransportRouteChanged(appCtx)
            }
            val emulator = isAndroidEmulator()
            val buildIdentity = safeResUrl(appCtx, R.string.lithoq_identity_base_url)
            val buildMessaging = safeResUrl(appCtx, R.string.lithoq_messaging_base_url)
            val buildFile = safeResUrl(appCtx, R.string.lithoq_file_base_url)
            val buildCall = safeResUrl(appCtx, R.string.lithoq_call_base_url)

            _baseUrl = resolveDefaultBaseUrl(8081, buildIdentity, emulator)
            _messagingBaseUrl = resolveDefaultBaseUrl(8082, buildMessaging, emulator)
            _fileBaseUrl = resolveDefaultBaseUrl(8083, buildFile, emulator)
            _callBaseUrl = resolveDefaultBaseUrl(8084, buildCall, emulator)

            if (NetworkEnvironmentConfig.isDebugBuild) {
                val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val savedIdentity = prefs.getString(KEY_IDENTITY_URL, null)?.trim()
                val savedMessaging = prefs.getString(KEY_MESSAGING_URL, null)?.trim()
                val savedFile = prefs.getString(KEY_FILE_URL, null)?.trim()
                val savedCall = prefs.getString(KEY_CALL_URL, null)?.trim()
                if (!savedIdentity.isNullOrEmpty()) {
                    _baseUrl = normalizeBaseUrl(savedIdentity)
                }
                if (!savedMessaging.isNullOrEmpty()) {
                    _messagingBaseUrl = normalizeBaseUrl(savedMessaging)
                }
                if (!savedFile.isNullOrEmpty()) {
                    _fileBaseUrl = normalizeBaseUrl(savedFile)
                }
                if (!savedCall.isNullOrEmpty()) {
                    _callBaseUrl = normalizeBaseUrl(savedCall)
                }
            }
            resetService()
            resetMessagingService()
            resetFileService()
            resetCallService()
            initialized = true
        }
    }

    fun setServerUrls(
        context: Context,
        identityUrl: String,
        messagingUrl: String,
        fileUrl: String = "",
        callUrl: String = ""
    ) {
        if (!NetworkEnvironmentConfig.isDebugBuild) {
            throw SecurityException("FAIL-CLOSED RELEASE POLICY: Server endpoints cannot be overridden at runtime in release builds.")
        }
        val normalizedIdentity = normalizeBaseUrl(identityUrl)
        val normalizedMessaging = normalizeBaseUrl(messagingUrl)
        val normalizedFile = if (fileUrl.isNotBlank()) normalizeBaseUrl(fileUrl) else fileBaseUrl
        val normalizedCall = if (callUrl.isNotBlank()) normalizeBaseUrl(callUrl) else callBaseUrl
        val appCtx = context.applicationContext
        val editor = appCtx
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_IDENTITY_URL, normalizedIdentity)
            .putString(KEY_MESSAGING_URL, normalizedMessaging)
        if (fileUrl.isNotBlank()) {
            editor.putString(KEY_FILE_URL, normalizedFile)
        }
        if (callUrl.isNotBlank()) {
            editor.putString(KEY_CALL_URL, normalizedCall)
        }
        editor.apply()
        baseUrl = normalizedIdentity
        messagingBaseUrl = normalizedMessaging
        if (fileUrl.isNotBlank()) {
            fileBaseUrl = normalizedFile
        }
        if (callUrl.isNotBlank()) {
            callBaseUrl = normalizedCall
        }
        initialized = true
        notifyEndpointsChanged(appCtx)
    }

    fun resetServerUrlsToDefault(context: Context) {
        val appCtx = context.applicationContext
        if (NetworkEnvironmentConfig.isDebugBuild) {
            appCtx
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_IDENTITY_URL)
                .remove(KEY_MESSAGING_URL)
                .remove(KEY_FILE_URL)
                .remove(KEY_CALL_URL)
                .apply()
        }
        val emulator = isAndroidEmulator()
        _baseUrl = resolveDefaultBaseUrl(8081, safeResUrl(appCtx, R.string.lithoq_identity_base_url), emulator)
        _messagingBaseUrl = resolveDefaultBaseUrl(8082, safeResUrl(appCtx, R.string.lithoq_messaging_base_url), emulator)
        _fileBaseUrl = resolveDefaultBaseUrl(8083, safeResUrl(appCtx, R.string.lithoq_file_base_url), emulator)
        _callBaseUrl = resolveDefaultBaseUrl(8084, safeResUrl(appCtx, R.string.lithoq_call_base_url), emulator)
        resetService()
        resetMessagingService()
        resetFileService()
        resetCallService()
        initialized = true
        notifyEndpointsChanged(appCtx)
    }

    private fun notifyEndpointsChanged(context: Context) {
        try {
            app.platform.client.core.network.api.SphinxFileTunnelClient.invalidateCircuitCache()
        } catch (_: Exception) {}
        onTransportRouteChanged(context.applicationContext)
        try {
            val sseStatus = SseNotificationStreamClient.status.value
            if (SessionManager.getInstance(context).isLoggedIn() &&
                sseStatus != app.platform.client.core.notifications.SseConnectionStatus.IDLE &&
                sseStatus != app.platform.client.core.notifications.SseConnectionStatus.PAUSED
            ) {
                SseNotificationStreamClient.restart(context.applicationContext)
            }
        } catch (_: Exception) {}
    }

    @Volatile
    private var identityApiService: IdentityApiService? = null

    @Volatile
    private var messagingApiService: MessagingApiService? = null

    @Volatile
    private var fileApiService: FileApiService? = null

    @Volatile
    private var callApiService: CallApiService? = null

    @Volatile
    private var anonymousCallApiService: CallApiService? = null

    @Volatile
    private var anonymousMessagingApiService: MessagingApiService? = null

    @Volatile
    private var okHttpClient: OkHttpClient? = null

    @Volatile
    private var anonymousFileOkHttpClient: OkHttpClient? = null

    @Volatile
    private var networkMonitor: NetworkMonitor? = null

    /**
     * Retrieves or initializes the reactive NetworkMonitor.
     */
    fun getNetworkMonitor(context: Context): NetworkMonitor {
        return networkMonitor ?: synchronized(this) {
            networkMonitor ?: NetworkMonitor(context.applicationContext).also { networkMonitor = it }
        }
    }

    /**
     * Returns a reactive Flow of network connectivity changes.
     */
    fun getNetworkStatus(context: Context): Flow<NetworkStatus> {
        return getNetworkMonitor(context).status
    }

    /**
     * Fast check to see if the device is currently connected to the internet.
     */
    fun isOnline(context: Context): Boolean {
        return getNetworkMonitor(context).isCurrentlyOnline()
    }

    /**
     * Collects periodic (7-day / post-reboot) StrongBox KeyStore + Play Integrity proof
     * for /api/v1/auth/refresh without blocking offline sessions.
     */
    fun createRefreshIntegrityProvider(context: Context): RefreshIntegrityProvider {
        val appCtx = context.applicationContext ?: context
        return RefreshIntegrityProvider { sessionManager, serverChallengeNonce ->
            val (due, rebootDetected) = sessionManager.isPeriodicIntegrityCheckDue()
            if (serverChallengeNonce.isNullOrBlank() && !due) {
                return@RefreshIntegrityProvider null
            }
            if (!isOnline(appCtx)) {
                throw IOException("Offline during periodic session integrity check")
            }
            val api = getIdentityApiService(appCtx)
            val bundle = runBlocking {
                StrongBoxAttestor.collectPostSignupAttestation(
                    context = appCtx,
                    bindingMaterial = sessionManager.getDeviceId(),
                    fallbackIntegrityMaterial = "refresh:${sessionManager.getAccountId().orEmpty()}:${sessionManager.getDeviceId()}",
                    serverNonce = serverChallengeNonce,
                    nonceFetcher = {
                        try {
                            val chalRes = api.getAttestationChallenge()
                            if (chalRes.isSuccessful) chalRes.body()?.attestationNonce else null
                        } catch (_: Exception) {
                            null
                        }
                    }
                )
            }
            if (bundle.attestationNonce.isNullOrBlank() &&
                bundle.certificateChainBase64.isEmpty() &&
                bundle.playIntegrityToken.isNullOrBlank()
            ) {
                if (serverChallengeNonce.isNullOrBlank()) {
                    return@RefreshIntegrityProvider null
                }
            }
            RefreshIntegritySubmission(
                attestationNonce = bundle.attestationNonce ?: serverChallengeNonce,
                attestationCertificateChain = bundle.certificateChainBase64.takeIf { it.isNotEmpty() },
                playIntegrityToken = bundle.playIntegrityToken,
                rebootDetected = rebootDetected
            )
        }
    }

    /**
     * Builds and caches the hardened OkHttpClient with censorship-resilient transport and fail-closed guards.
     */
    fun getOkHttpClient(context: Context): OkHttpClient {
        initialize(context)
        return okHttpClient ?: synchronized(this) {
            okHttpClient ?: run {
                val appCtx = context.applicationContext
                val isDebug = NetworkEnvironmentConfig.isDebugBuild
                BuildFailClosedGuard.assertReleaseInvariants(appCtx, baseUrl, messagingBaseUrl, fileBaseUrl, callBaseUrl)

                val sessionManager = SessionManager.getInstance(appCtx)
                val cfg = CensorshipResilientTransportManager.getConfig(appCtx)

                // Correlated multi-stage zero-trust censorship-resilient interceptor chain:
                // AuthTokenInterceptor attaches Authorization Bearer BEFORE DPoPInterceptor so every
                // retry (PoW/RateLimit) and outgoing request carries a fresh DPoP proof bound via 'ath'.
                val riskAssessor = NetworkRiskAssessor(appCtx)
                val interceptors = listOf(
                    CorrelationInterceptor(),
                    CensorshipTransportInterceptor(context = appCtx),
                    PlatformGuardInterceptor(
                        deviceIdProvider = { sessionManager.getDeviceId() },
                        networkRiskProvider = { riskAssessor.assess().toRiskHeaderValue() },
                        simContextProvider = { SimBindingManager.getOutgoingHeadersSnapshot(appCtx) }
                    ),
                    AuthTokenInterceptor(tokenProvider = sessionManager),
                    PoWChallengeInterceptor(),
                    RateLimitRetryInterceptor(maxRetries = 3, defaultBackoffMs = 800L),
                    DPoPInterceptor(),
                    HardwareTombstoneInterceptor(context = appCtx),
                    SimSwapGuardInterceptor(context = appCtx)
                )

                // Thread-safe single-flight 401 token refresh authenticator
                val refreshIntegrityProvider = createRefreshIntegrityProvider(appCtx)
                val authenticator = SovereignTokenAuthenticator(
                    sessionManager = sessionManager,
                    tokenApiProvider = { getIdentityApiService(appCtx) },
                    integrityProvider = refreshIntegrityProvider,
                    onSessionRevoked = { reason, isSimViolation ->
                        sessionManager.clearSessionDueToExpiration(
                            reason = reason,
                            isSimViolation = isSimViolation
                        )
                    }
                )

                val originHost = try {
                    java.net.URI.create(baseUrl).host?.takeIf { it.isNotBlank() }
                        ?: SovereignCertificatePinner.DEFAULT_PRODUCTION_DOMAIN
                } catch (_: Exception) {
                    SovereignCertificatePinner.DEFAULT_PRODUCTION_DOMAIN
                }

                HttpClientFactory.create(
                    interceptors = interceptors,
                    authenticator = authenticator,
                    certificatePinner = SovereignCertificatePinner.create(
                        productionHostname = originHost,
                        isDebug = isDebug,
                        customPins = cfg.spkiPins,
                        additionalHosts = CensorshipResilientTransportManager.collectPinningHosts(baseUrl, messagingBaseUrl, fileBaseUrl, callBaseUrl)
                    ),
                    isDebug = isDebug,
                    dns = CensorshipResilientTransportManager.dnsResolver,
                    proxySelector = CensorshipResilientTransportManager.dynamicProxySelector
                ).also { okHttpClient = it }
            }
        }
    }

    suspend fun refreshSignedTransportBridges(context: Context): NetworkResult<app.platform.client.core.network.api.SignedBridgeManifestResponse> {
        val manifestRes = execute(context) { api -> api.getSignedTransportBridges() }
        if (manifestRes !is NetworkResult.Success) {
            return manifestRes
        }
        val jwksRes = execute(context) { api -> api.getJwks() }
        if (jwksRes !is NetworkResult.Success) {
            return when (jwksRes) {
                is NetworkResult.Failure -> jwksRes
                else -> NetworkResult.Failure.SecurityViolation("Unable to fetch server JWKS for manifest verification.")
            }
        }
        val verified = CensorshipResilientTransportManager.applySignedManifest(
            context = context,
            manifest = manifestRes.data,
            jwks = jwksRes.data
        )
        if (!verified) {
            return NetworkResult.Failure.SecurityViolation(
                "MANIFEST_SIGNATURE_INVALID: Signed bridge manifest failed RSA/ML-DSA-44 cryptographic verification."
            )
        }
        synchronized(this) {
            identityApiService = null
            messagingApiService = null
            fileApiService = null
            anonymousMessagingApiService = null
            callApiService = null
            anonymousCallApiService = null
            okHttpClient = null
            anonymousFileOkHttpClient = null
        }
        NetworkManager.onTransportUpdated()
        onTransportRouteChanged(context.applicationContext)
        return manifestRes
    }

    private fun onTransportRouteChanged(context: Context) {
        try {
            okHttpClient?.connectionPool?.evictAll()
            anonymousFileOkHttpClient?.connectionPool?.evictAll()
        } catch (_: Exception) {}
        try {
            app.platform.client.core.network.api.SphinxFileTunnelClient.invalidateCircuitCache()
        } catch (_: Exception) {}
        NetworkManager.onTransportUpdated()
        try {
            MessageWebSocketClient.getInstance(context).reconnectWithUpdatedTransport()
        } catch (_: Exception) {}
        try {
            SseNotificationStreamClient.onTransportRouteChanged(context)
        } catch (_: Exception) {}
    }

    /**
     * Builds and caches the Retrofit IdentityApiService.
     */
    fun getIdentityApiService(context: Context): IdentityApiService {
        initialize(context)
        return identityApiService ?: synchronized(this) {
            identityApiService ?: run {
                val client = getOkHttpClient(context)
                RetrofitFactory.createService<IdentityApiService>(
                    baseUrl = baseUrl,
                    okHttpClient = client
                ).also { identityApiService = it }
            }
        }
    }

    /**
     * Builds and caches the Retrofit MessagingApiService (Port 8082).
     */
    fun getMessagingApiService(context: Context): MessagingApiService {
        initialize(context)
        return messagingApiService ?: synchronized(this) {
            messagingApiService ?: run {
                val client = getOkHttpClient(context)
                RetrofitFactory.createService<MessagingApiService>(
                    baseUrl = messagingBaseUrl,
                    okHttpClient = client
                ).also { messagingApiService = it }
            }
        }
    }

    /**
     * Option B (Unlinkable Network Client for :8083):
     * Dedicated OkHttpClient with ZERO AuthTokenInterceptor, ZERO DPoPInterceptor,
     * and ZERO PlatformGuardInterceptor — preserves Tor/Orbot proxy + encrypted DoH +
     * SPKI CertificatePinner + PoW auto-solving without leaking any user/device identity.
     */
    fun getAnonymousFileOkHttpClient(context: Context): OkHttpClient {
        initialize(context)
        return anonymousFileOkHttpClient ?: synchronized(this) {
            anonymousFileOkHttpClient ?: run {
                val appCtx = context.applicationContext
                val isDebug = NetworkEnvironmentConfig.isDebugBuild
                BuildFailClosedGuard.assertReleaseInvariants(appCtx, baseUrl, messagingBaseUrl, fileBaseUrl, callBaseUrl)
                val cfg = CensorshipResilientTransportManager.getConfig(appCtx)

                val anonymousInterceptors = listOf(
                    CensorshipTransportInterceptor(context = appCtx),
                    SimSwapGuardInterceptor(context = appCtx),
                    PoWChallengeInterceptor(),
                    RateLimitRetryInterceptor(maxRetries = 3, defaultBackoffMs = 800L)
                )

                val fileHost = try {
                    java.net.URI.create(fileBaseUrl).host?.takeIf { it.isNotBlank() }
                        ?: SovereignCertificatePinner.DEFAULT_PRODUCTION_DOMAIN
                } catch (_: Exception) {
                    SovereignCertificatePinner.DEFAULT_PRODUCTION_DOMAIN
                }

                HttpClientFactory.create(
                    interceptors = anonymousInterceptors,
                    authenticator = null,
                    certificatePinner = SovereignCertificatePinner.create(
                        productionHostname = fileHost,
                        isDebug = isDebug,
                        customPins = cfg.spkiPins,
                        additionalHosts = CensorshipResilientTransportManager.collectPinningHosts(baseUrl, messagingBaseUrl, fileBaseUrl, callBaseUrl)
                    ),
                    isDebug = isDebug,
                    dns = CensorshipResilientTransportManager.dnsResolver,
                    proxySelector = CensorshipResilientTransportManager.dynamicProxySelector
                ).also { anonymousFileOkHttpClient = it }
            }
        }
    }

    /**
     * Unlinkable Onion Relay Client (:8082 /api/v1/onion endpoints):
     * Uses the zero-identity anonymous OkHttpClient (no Authorization JWT, no DPoP,
     * no X-Device-Id) while honoring Tor/Obfs4 SOCKS5, Domain Fronting, Bridges, and DoH.
     */
    fun getAnonymousMessagingApiService(context: Context): MessagingApiService {
        initialize(context)
        return anonymousMessagingApiService ?: synchronized(this) {
            anonymousMessagingApiService ?: run {
                val client = getAnonymousFileOkHttpClient(context)
                RetrofitFactory.createService<MessagingApiService>(
                    baseUrl = messagingBaseUrl,
                    okHttpClient = client
                ).also { anonymousMessagingApiService = it }
            }
        }
    }

    /**
     * Builds and caches the Retrofit FileApiService (Port 8083) using the anonymous unlinkable client.
     */
    fun getFileApiService(context: Context): FileApiService {
        initialize(context)
        return fileApiService ?: synchronized(this) {
            fileApiService ?: run {
                val client = getAnonymousFileOkHttpClient(context)
                RetrofitFactory.createService<FileApiService>(
                    baseUrl = fileBaseUrl,
                    okHttpClient = client
                ).also { fileApiService = it }
            }
        }
    }

    /**
     * Builds and caches the authenticated CallApiService (Port 8084, Option B JWT+DPoP).
     */
    fun getCallApiService(context: Context): CallApiService {
        initialize(context)
        return callApiService ?: synchronized(this) {
            callApiService ?: run {
                val client = getOkHttpClient(context)
                RetrofitFactory.createService<CallApiService>(
                    baseUrl = callBaseUrl,
                    okHttpClient = client
                ).also { callApiService = it }
            }
        }
    }

    /**
     * Builds and caches the zero-identity anonymous CallApiService (Port 8084, Option A Blind/PoW).
     */
    fun getAnonymousCallApiService(context: Context): CallApiService {
        initialize(context)
        return anonymousCallApiService ?: synchronized(this) {
            anonymousCallApiService ?: run {
                val client = getAnonymousFileOkHttpClient(context)
                RetrofitFactory.createService<CallApiService>(
                    baseUrl = callBaseUrl,
                    okHttpClient = client
                ).also { anonymousCallApiService = it }
            }
        }
    }

    fun getCallWebSocketClient(context: Context): CallSignalingWebSocketClient {
        return CallSignalingWebSocketClient.getInstance(context)
    }

    suspend fun <T> executeCall(
        context: Context,
        anonymous: Boolean = false,
        call: suspend (CallApiService) -> Response<T>
    ): NetworkResult<T> {
        val monitor = getNetworkMonitor(context)
        val api = if (anonymous) getAnonymousCallApiService(context) else getCallApiService(context)
        return safeApiCall(monitor) {
            call(api)
        }
    }

    /**
     * Retrieves the singleton Sovereign Real-Time Binary WebSocket client.
     */
    fun getMessageWebSocketClient(context: Context): MessageWebSocketClient {
        return MessageWebSocketClient.getInstance(context)
    }

    /**
     * Executes an API call against messaging-service with full error typing and offline guards.
     */
    suspend fun <T> executeMessaging(
        context: Context,
        call: suspend (MessagingApiService) -> Response<T>
    ): NetworkResult<T> {
        val monitor = getNetworkMonitor(context)
        val api = getMessagingApiService(context)
        return safeApiCall(monitor) {
            call(api)
        }
    }

    /**
     * Executes an API call against file-service (:8083) with full error typing and offline guards.
     */
    suspend fun <T> executeFile(
        context: Context,
        call: suspend (FileApiService) -> Response<T>
    ): NetworkResult<T> {
        val monitor = getNetworkMonitor(context)
        val api = getFileApiService(context)
        return safeApiCall(monitor) {
            call(api)
        }
    }

    /**
     * Universal high-level execution method.
     * Repositories call this to execute API calls with full safety, offline guards, and error typing.
     */
    suspend fun <T> execute(
        context: Context,
        call: suspend (IdentityApiService) -> Response<T>
    ): NetworkResult<T> {
        val monitor = getNetworkMonitor(context)
        val api = getIdentityApiService(context)
        return safeApiCall(monitor) {
            call(api)
        }
    }

    private fun resetService() {
        synchronized(this) {
            identityApiService = null
            okHttpClient = null
            BackupEnclaveOprfClient.clearCachedServerKeys()
        }
    }

    private fun resetMessagingService() {
        synchronized(this) {
            messagingApiService = null
            anonymousMessagingApiService = null
        }
    }

    private fun resetFileService() {
        synchronized(this) {
            fileApiService = null
            anonymousFileOkHttpClient = null
        }
    }

    private fun resetCallService() {
        synchronized(this) {
            callApiService = null
            anonymousCallApiService = null
        }
    }
}
