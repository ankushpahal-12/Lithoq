package app.platform.client.core.network

import android.content.Context
import app.platform.client.core.network.api.CallApiService
import app.platform.client.core.network.api.FileApiService
import app.platform.client.core.network.api.IdentityApiService
import app.platform.client.core.network.api.MessagingApiService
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
import app.platform.client.core.session.SessionManager
import kotlinx.coroutines.flow.Flow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import retrofit2.Response

class NetworkManager private constructor(private val context: Context) {

    companion object {
        @Volatile
        private var instance: NetworkManager? = null

        fun getInstance(context: Context): NetworkManager {
            return instance ?: synchronized(this) {
                instance ?: NetworkManager(context.applicationContext).also { instance = it }
            }
        }

        fun onTransportUpdated() {
            try {
                instance?.syncFromModuleAndRebuild()
            } catch (_: Exception) {}
        }
    }

    val monitor: NetworkMonitor = NetworkModule.getNetworkMonitor(context)
    val networkStatus: Flow<NetworkStatus> = monitor.status

    init {
        NetworkModule.initialize(context)
    }

    private fun assertDebugMutableEndpoint(propertyName: String) {
        if (!NetworkEnvironmentConfig.isDebugBuild) {
            throw SecurityException(
                "FAIL-CLOSED RELEASE POLICY: NetworkManager.$propertyName cannot be overridden at runtime in release builds."
            )
        }
    }

    @Volatile
    private var _baseUrl: String = NetworkModule.baseUrl

    var baseUrl: String
        get() = _baseUrl
        set(value) {
            assertDebugMutableEndpoint("baseUrl")
            _baseUrl = NetworkModule.normalizeBaseUrl(value)
            rebuildServices()
        }

    @Volatile
    private var _messagingBaseUrl: String = NetworkModule.messagingBaseUrl

    var messagingBaseUrl: String
        get() = _messagingBaseUrl
        set(value) {
            assertDebugMutableEndpoint("messagingBaseUrl")
            _messagingBaseUrl = NetworkModule.normalizeBaseUrl(value)
            rebuildServices()
        }

    @Volatile
    private var _fileBaseUrl: String = NetworkModule.fileBaseUrl

    var fileBaseUrl: String
        get() = _fileBaseUrl
        set(value) {
            assertDebugMutableEndpoint("fileBaseUrl")
            _fileBaseUrl = NetworkModule.normalizeBaseUrl(value)
            rebuildServices()
        }

    @Volatile
    private var _callBaseUrl: String = NetworkModule.callBaseUrl

    var callBaseUrl: String
        get() = _callBaseUrl
        set(value) {
            assertDebugMutableEndpoint("callBaseUrl")
            _callBaseUrl = NetworkModule.normalizeBaseUrl(value)
            rebuildServices()
        }

    private val sessionManager = SessionManager.getInstance(context)

    @Volatile
    private var okHttpClient: OkHttpClient = buildOkHttpClient()

    @Volatile
    private var identityApiService: IdentityApiService = buildIdentityApiService()

    @Volatile
    private var messagingApiService: MessagingApiService = buildMessagingApiService()

    @Volatile
    private var fileApiService: FileApiService = buildFileApiService()

    @Volatile
    private var callApiService: CallApiService = buildCallApiService()

    private fun buildOkHttpClient(): OkHttpClient {
        val isDebug = NetworkEnvironmentConfig.isDebugBuild
        BuildFailClosedGuard.assertReleaseInvariants(context, baseUrl, messagingBaseUrl, fileBaseUrl, callBaseUrl)
        val cfg = CensorshipResilientTransportManager.getConfig(context)
        val riskAssessor = NetworkRiskAssessor(context)
        val interceptors = listOf(
            CensorshipTransportInterceptor(context = context),
            PlatformGuardInterceptor(
                deviceIdProvider = { sessionManager.getDeviceId() },
                networkRiskProvider = { riskAssessor.assess().toRiskHeaderValue() }
            ),
            HardwareTombstoneInterceptor(context = context),
            RateLimitRetryInterceptor(maxRetries = 3, defaultBackoffMs = 800L),
            AuthTokenInterceptor(tokenProvider = sessionManager)
        )

        val originHost = baseUrl.toHttpUrlOrNull()?.host ?: SovereignCertificatePinner.DEFAULT_PRODUCTION_DOMAIN
        return HttpClientFactory.create(
            interceptors = interceptors,
            certificatePinner = SovereignCertificatePinner.create(
                productionHostname = originHost,
                isDebug = isDebug,
                customPins = cfg.spkiPins,
                additionalHosts = CensorshipResilientTransportManager.collectPinningHosts(baseUrl, messagingBaseUrl, fileBaseUrl, callBaseUrl)
            ),
            isDebug = isDebug,
            dns = CensorshipResilientTransportManager.dnsResolver,
            proxySelector = CensorshipResilientTransportManager.dynamicProxySelector
        )
    }

    private fun buildIdentityApiService(): IdentityApiService {
        return RetrofitFactory.createService(
            baseUrl = baseUrl,
            okHttpClient = okHttpClient
        )
    }

    private fun buildMessagingApiService(): MessagingApiService {
        return RetrofitFactory.createService(
            baseUrl = messagingBaseUrl,
            okHttpClient = okHttpClient
        )
    }

    private fun buildFileApiService(): FileApiService {
        return RetrofitFactory.createService(
            baseUrl = fileBaseUrl,
            okHttpClient = NetworkModule.getAnonymousFileOkHttpClient(context)
        )
    }

    private fun buildCallApiService(): CallApiService {
        return RetrofitFactory.createService(
            baseUrl = callBaseUrl,
            okHttpClient = NetworkModule.getOkHttpClient(context)
        )
    }

    @Synchronized
    private fun syncFromModuleAndRebuild() {
        if (NetworkEnvironmentConfig.isDebugBuild) {
            _baseUrl = NetworkModule.baseUrl
            _messagingBaseUrl = NetworkModule.messagingBaseUrl
            _fileBaseUrl = NetworkModule.fileBaseUrl
            _callBaseUrl = NetworkModule.callBaseUrl
        }
        rebuildServices()
    }

    @Synchronized
    private fun rebuildServices() {
        okHttpClient = buildOkHttpClient()
        identityApiService = buildIdentityApiService()
        messagingApiService = buildMessagingApiService()
        fileApiService = buildFileApiService()
        callApiService = buildCallApiService()
    }

    fun getIdentityService(): IdentityApiService = identityApiService
    fun getMessagingService(): MessagingApiService = messagingApiService
    fun getFileService(): FileApiService = fileApiService
    fun getCallService(): CallApiService = callApiService

    suspend fun <T> executeMessaging(call: suspend (MessagingApiService) -> Response<T>): NetworkResult<T> {
        return safeApiCall(monitor) {
            call(messagingApiService)
        }
    }

    suspend fun <T> executeFile(call: suspend (FileApiService) -> Response<T>): NetworkResult<T> {
        return safeApiCall(monitor) {
            call(fileApiService)
        }
    }

    suspend fun <T> executeCall(
        anonymous: Boolean = false,
        call: suspend (CallApiService) -> Response<T>
    ): NetworkResult<T> {
        val api = if (anonymous) NetworkModule.getAnonymousCallApiService(context) else callApiService
        return safeApiCall(monitor) {
            call(api)
        }
    }

    /**
     * Executes any Retrofit suspend call through the unified safety pipeline.
     */
    suspend fun <T> execute(call: suspend (IdentityApiService) -> Response<T>): NetworkResult<T> {
        return safeApiCall(monitor) {
            call(identityApiService)
        }
    }
}