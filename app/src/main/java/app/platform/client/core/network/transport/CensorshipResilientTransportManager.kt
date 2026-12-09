package app.platform.client.core.network.transport

import android.content.Context
import android.content.SharedPreferences
import app.platform.client.core.security.storage.FailClosedEncryptedPrefs
import app.platform.client.R
import app.platform.client.core.diagnostics.FaultSeverity
import app.platform.client.core.diagnostics.FaultSource
import app.platform.client.core.diagnostics.GlobalFaultHandler
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.SignedBridgeManifestResponse
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.session.SessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class TransportMode(val label: String) {
    DIRECT_DOH("Direct HTTPS + Encrypted DoH"),
    DOMAIN_FRONTED_CDN("Domain Fronted CDN Tunnel (Auto)"),
    BRIDGE_FAILOVER("Multi-Bridge Mirror (Auto)"),
    TOR_ORBOT_SOCKS("Tor / Orbot SOCKS5 (Auto)"),
    OBFS4_BRIDGE("Obfs4 Pluggable Bridge (Auto)")
}

data class CensorshipTransportConfig(
    val mode: TransportMode = TransportMode.DIRECT_DOH,
    val dohEnabled: Boolean = true,
    val strictDoh: Boolean = false,
    val autoFailoverEnabled: Boolean = true,
    val frontingHost: String = "",
    val bridgeUrls: List<String> = emptyList(),
    val spkiPins: List<String> = emptyList(),
    val socksProxyHost: String = "127.0.0.1",
    val socksProxyPort: Int = 9050,
    val activeBridgeIndex: Int = 0,
    val sphinxOnionRoutingEnabled: Boolean = true,
    val requireAnonymousFileTransport: Boolean = false
)

/**
 * Coordinates Censorship-Resilient Transport across Retrofit/OkHttp and WebSockets:
 * 1. Encrypted DoH bootstrap resolution (`CensorshipResilientDns`)
 * 2. TLS SNI Domain Fronting (`frontingHost` TLS SNI + inner `Host` origin header)
 * 3. Multi-Bridge HTTPS mirror failover with circuit-breaker cooldowns
 * 4. Tor / Orbot SOCKS5 routing
 */
object CensorshipResilientTransportManager {

    private const val PREFS_FILE = "lithoq_transport_resilience_prefs"
    private const val KEY_FRONTING_HOST = "fronting_host"
    private const val KEY_BRIDGE_URLS = "bridge_urls_csv"
    private const val KEY_SPKI_PINS = "spki_pins_csv"
    private const val KEY_LAST_MANIFEST_SYNC_MS = "last_manifest_sync_ms"
    private const val KEY_LAST_MANIFEST_ATTEMPT_MS = "last_manifest_attempt_ms"
    private const val DEFAULT_ORBOT_SOCKS_PORT = 9050
    private const val DEFAULT_OBFS4_SOCKS_PORT = 47351
    private const val CIRCUIT_COOLDOWN_MS = 5 * 60 * 1000L
    private const val SOCKS_PROBE_TIMEOUT_MS = 120
    private const val SOCKS_PROBE_CACHE_MS = 15_000L
    private const val MANIFEST_SYNC_INTERVAL_MS = 6L * 60L * 60L * 1000L
    private const val MANIFEST_RETRY_BACKOFF_MS = 30L * 60L * 1000L
    private const val PRIMARY_ORIGIN_COOLDOWN_KEY = "__primary_origin__"

    private val degradedUntilMs = ConcurrentHashMap<String, Long>()
    private val socksReachableCache = ConcurrentHashMap<Int, Pair<Long, Boolean>>()
    private val backgroundScope = CoroutineScope(
        Dispatchers.IO + SupervisorJob() + GlobalFaultHandler.coroutineExceptionHandler
    )
    private val isManifestSyncInFlight = AtomicBoolean(false)
    private val lastSyncAttemptNanos = AtomicLong(Long.MIN_VALUE)
    private const val SYNC_ATTEMPT_DEBOUNCE_NANOS = 2L * 60L * 1000L * 1_000_000L

    @Volatile
    private var onRouteChangedListener: ((TransportMode) -> Unit)? = null

    @Volatile
    private var cachedConfig: CensorshipTransportConfig = CensorshipTransportConfig()

    @Volatile
    private var isInitialized = false

    private val _activeRouteSummary = MutableStateFlow(TransportMode.DIRECT_DOH.label)
    val activeRouteSummary: StateFlow<String> = _activeRouteSummary.asStateFlow()

    val dnsResolver: CensorshipResilientDns by lazy {
        CensorshipResilientDns(
            isDohEnabledProvider = { cachedConfig.dohEnabled },
            isStrictDohProvider = {
                cachedConfig.strictDoh && !NetworkEnvironmentConfig.isDebugBuild
            },
            proxySelectorProvider = { dynamicProxySelector }
        )
    }

    fun setOnRouteChangedListener(listener: ((TransportMode) -> Unit)?) {
        onRouteChangedListener = listener
    }

    private fun notifyRouteChangedAsync(mode: TransportMode) {
        val listener = onRouteChangedListener ?: return
        backgroundScope.launch {
            try {
                listener(mode)
            } catch (_: Exception) {}
        }
    }

    /**
     * Dynamic OkHttp ProxySelector that keeps direct / DoH traffic proxy-free unless
     * censorship auto-failover escalates to an actively running local Tor/Orbot or Obfs4 daemon.
     */
    val dynamicProxySelector: ProxySelector = object : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> {
            val host = uri?.host?.trim().orEmpty()
            if (host.isNotEmpty() && isLocalLoopbackHost(host)) {
                return listOf(Proxy.NO_PROXY)
            }
            return listOf(buildProxyIfEnabled() ?: Proxy.NO_PROXY)
        }

        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
            val cfg = cachedConfig
            if ((cfg.mode == TransportMode.TOR_ORBOT_SOCKS || cfg.mode == TransportMode.OBFS4_BRIDGE) &&
                sa is InetSocketAddress
            ) {
                degradedUntilMs["socks:${sa.port}"] = System.currentTimeMillis() + CIRCUIT_COOLDOWN_MS
                socksReachableCache.remove(sa.port)
                val recovered = cfg.copy(mode = TransportMode.DIRECT_DOH, socksProxyPort = DEFAULT_ORBOT_SOCKS_PORT)
                cachedConfig = recovered
                updateSummary(recovered)
                notifyRouteChangedAsync(recovered.mode)
            }
        }
    }

    private fun getPrefs(context: Context): SharedPreferences =
        FailClosedEncryptedPrefs.open(context, PREFS_FILE)

    private fun safeRes(context: Context, resId: Int): String {
        return try {
            context.resources.getString(resId).trim()
        } catch (_: Throwable) {
            ""
        }
    }

    fun initialize(context: Context, forceReload: Boolean = false): CensorshipTransportConfig {
        if (isInitialized && !forceReload) {
            return cachedConfig
        }
        val prefs = getPrefs(context)
        val buildPins = splitCsv(safeRes(context, R.string.lithoq_spki_pins))
        val buildFront = safeRes(context, R.string.lithoq_fronting_host)
        val buildBridges = sanitizeBridgeUrls(splitCsv(safeRes(context, R.string.lithoq_bridge_urls)))

        val savedFront = prefs.getString(KEY_FRONTING_HOST, null)?.trim().orEmpty()
        val savedBridges = prefs.getString(KEY_BRIDGE_URLS, null)?.let { sanitizeBridgeUrls(splitCsv(it)) }
        val savedPins = prefs.getString(KEY_SPKI_PINS, null)?.let { splitCsv(it) }

        val activeMode = cachedConfig.mode
        val cfg = CensorshipTransportConfig(
            mode = activeMode,
            dohEnabled = true,
            strictDoh = !NetworkEnvironmentConfig.isDebugBuild,
            autoFailoverEnabled = true,
            frontingHost = savedFront.ifBlank { buildFront },
            bridgeUrls = if (!savedBridges.isNullOrEmpty()) savedBridges else buildBridges,
            spkiPins = if (NetworkEnvironmentConfig.isDebugBuild && !savedPins.isNullOrEmpty()) {
                savedPins
            } else if (buildPins.isNotEmpty()) {
                buildPins
            } else {
                savedPins.orEmpty()
            },
            socksProxyHost = "127.0.0.1",
            socksProxyPort = cachedConfig.socksProxyPort.coerceIn(1, 65535),
            activeBridgeIndex = cachedConfig.activeBridgeIndex.coerceAtLeast(0),
            sphinxOnionRoutingEnabled = true,
            requireAnonymousFileTransport = false
        )
        cachedConfig = cfg
        isInitialized = true
        updateSummary(cfg)
        return cfg
    }

    fun getConfig(context: Context? = null): CensorshipTransportConfig {
        if (context != null) {
            return initialize(context)
        }
        return cachedConfig
    }

    fun saveConfig(context: Context, update: CensorshipTransportConfig): CensorshipTransportConfig {
        val sanitizedBridges = sanitizeBridgeUrls(update.bridgeUrls)
        if (!NetworkEnvironmentConfig.isDebugBuild) {
            for (bridge in sanitizedBridges) {
                require(bridge.startsWith("https://", ignoreCase = true)) {
                    "Release fail-closed policy rejects non-HTTPS bridge URL: $bridge"
                }
            }
        }

        val clean = update.copy(
            dohEnabled = true,
            strictDoh = !NetworkEnvironmentConfig.isDebugBuild,
            autoFailoverEnabled = true,
            sphinxOnionRoutingEnabled = true,
            frontingHost = update.frontingHost.trim(),
            bridgeUrls = sanitizedBridges,
            spkiPins = update.spkiPins.map { it.trim() }.filter { it.isNotBlank() },
            socksProxyHost = update.socksProxyHost.trim().ifBlank { "127.0.0.1" },
            socksProxyPort = update.socksProxyPort.coerceIn(1, 65535),
            activeBridgeIndex = if (sanitizedBridges.isEmpty()) 0 else update.activeBridgeIndex % sanitizedBridges.size
        )

        getPrefs(context).edit()
            .putString(KEY_FRONTING_HOST, clean.frontingHost)
            .putString(KEY_BRIDGE_URLS, clean.bridgeUrls.joinToString(","))
            .putString(KEY_SPKI_PINS, clean.spkiPins.joinToString(","))
            .apply()

        degradedUntilMs.clear()
        dnsResolver.clearCache()
        cachedConfig = clean
        updateSummary(clean)
        return clean
    }

    /**
     * Silently keeps signed bridge mirrors and fronting hosts fresh in the background
     * without exposing manual sync controls in UI.
     */
    fun triggerSilentBridgeSync(context: Context, force: Boolean = false) {
        val appContext = context.applicationContext
        val nowNanos = System.nanoTime()
        val prevAttempt = lastSyncAttemptNanos.get()
        if (!force && prevAttempt != Long.MIN_VALUE && (nowNanos - prevAttempt) < SYNC_ATTEMPT_DEBOUNCE_NANOS) {
            return
        }
        if (!isManifestSyncInFlight.compareAndSet(false, true)) {
            return
        }
        backgroundScope.launch {
            try {
                if (!NetworkModule.isOnline(appContext)) return@launch
                if (!SessionManager.getInstance(appContext).isLoggedIn()) return@launch

                val prefs = getPrefs(appContext)
                val nowMs = System.currentTimeMillis()
                val lastSyncedMs = prefs.getLong(KEY_LAST_MANIFEST_SYNC_MS, 0L)
                val lastAttemptMs = prefs.getLong(KEY_LAST_MANIFEST_ATTEMPT_MS, 0L)
                val neverSynced = lastSyncedMs == 0L && (nowMs - lastAttemptMs) >= MANIFEST_RETRY_BACKOFF_MS
                val stale = lastSyncedMs > 0L && (nowMs - lastSyncedMs) >= MANIFEST_SYNC_INTERVAL_MS
                val retryBackoffElapsed = (nowMs - lastAttemptMs) >= MANIFEST_RETRY_BACKOFF_MS
                if (!force && ((!neverSynced && !stale) || !retryBackoffElapsed)) return@launch

                lastSyncAttemptNanos.set(System.nanoTime())
                prefs.edit().putLong(KEY_LAST_MANIFEST_ATTEMPT_MS, nowMs).apply()
                when (val result = NetworkModule.refreshSignedTransportBridges(appContext)) {
                    is NetworkResult.Success -> {
                        prefs.edit().putLong(KEY_LAST_MANIFEST_SYNC_MS, System.currentTimeMillis()).apply()
                    }
                    is NetworkResult.Failure.SecurityViolation -> {
                        GlobalFaultHandler.recordFault(
                            source = FaultSource.SECURITY_POLICY,
                            title = "Signed Bridge Manifest Rejected",
                            message = result.message,
                            severity = FaultSeverity.CRITICAL,
                            endpointOrComponent = "SignedManifestVerifier",
                            surfaceAlert = !NetworkEnvironmentConfig.isDebugBuild
                        )
                    }
                    else -> {
                        // Offline, 404 (not provisioned), or transient error: respect backoff cleanly.
                    }
                }
            } catch (_: Exception) {
                // Silent background maintenance must never disrupt active UX
            } finally {
                isManifestSyncInFlight.set(false)
            }
        }
    }

    fun buildProxyIfEnabled(): Proxy? {
        val cfg = cachedConfig
        return when (cfg.mode) {
            TransportMode.TOR_ORBOT_SOCKS -> Proxy(
                Proxy.Type.SOCKS,
                InetSocketAddress.createUnresolved(cfg.socksProxyHost, cfg.socksProxyPort)
            )
            TransportMode.OBFS4_BRIDGE -> {
                val obfsPort = if (cfg.socksProxyPort == 9050) DEFAULT_OBFS4_SOCKS_PORT else cfg.socksProxyPort
                Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(cfg.socksProxyHost, obfsPort))
            }
            else -> null
        }
    }

    fun isAnonymousFileTransportActive(cfg: CensorshipTransportConfig = cachedConfig): Boolean {
        return cfg.sphinxOnionRoutingEnabled ||
            cfg.mode == TransportMode.TOR_ORBOT_SOCKS ||
            cfg.mode == TransportMode.OBFS4_BRIDGE
    }

    fun collectPinningHosts(
        baseIdentityUrl: String,
        baseMessagingUrl: String,
        baseFileUrl: String = "",
        baseCallUrl: String = ""
    ): List<String> {
        val hosts = linkedSetOf<String>()
        baseIdentityUrl.toHttpUrlOrNull()?.host?.let { hosts.add(it) }
        baseMessagingUrl.toHttpUrlOrNull()?.host?.let { hosts.add(it) }
        if (baseFileUrl.isNotBlank()) baseFileUrl.toHttpUrlOrNull()?.host?.let { hosts.add(it) }
        if (baseCallUrl.isNotBlank()) baseCallUrl.toHttpUrlOrNull()?.host?.let { hosts.add(it) }
        val cfg = cachedConfig
        if (cfg.frontingHost.isNotBlank()) hosts.add(cfg.frontingHost)
        cfg.bridgeUrls.forEach { bridge -> bridge.toHttpUrlOrNull()?.host?.let { hosts.add(it) } }
        return hosts.filter { it.isNotBlank() && !isLocalLoopbackHost(it) }
    }

    fun transformHttpRequest(original: Request, bypassDegradedCheck: Boolean = false): Request {
        val originHost = original.url.host

        // Preserve local emulator / localhost development traffic directly
        if (isLocalLoopbackHost(originHost) && NetworkEnvironmentConfig.isDebugBuild) {
            return original
        }

        val cfg = maybeRecoverPrimaryRoute()
        val now = System.currentTimeMillis()
        if (cfg.mode == TransportMode.DOMAIN_FRONTED_CDN && cfg.frontingHost.isNotBlank()) {
            val isHealthy = bypassDegradedCheck || (degradedUntilMs[cfg.frontingHost] ?: 0L) <= now
            if (isHealthy) {
                val frontedUrl = original.url.newBuilder()
                    .scheme("https")
                    .host(cfg.frontingHost)
                    .port(443)
                    .build()
                return original.newBuilder()
                    .url(frontedUrl)
                    .header("Host", originHost)
                    .header("X-Lithoq-Origin-Host", originHost)
                    .header("X-Lithoq-Transport", "DOMAIN_FRONTED_CDN")
                    .build()
            }
        }

        if ((cfg.mode == TransportMode.BRIDGE_FAILOVER || cfg.mode == TransportMode.OBFS4_BRIDGE) && cfg.bridgeUrls.isNotEmpty()) {
            val bridgeUrl = selectHealthyBridge(cfg, now)
            val parsedBridge = bridgeUrl?.toHttpUrlOrNull()
            if (parsedBridge != null) {
                val bridgedUrl = original.url.newBuilder()
                    .scheme(parsedBridge.scheme)
                    .host(parsedBridge.host)
                    .port(parsedBridge.port)
                    .build()
                return original.newBuilder()
                    .url(bridgedUrl)
                    .header("X-Lithoq-Origin-Host", originHost)
                    .header("X-Lithoq-Transport", "BRIDGE_FAILOVER")
                    .build()
            }
        }

        return original
    }

    fun resolveWebSocketTarget(baseWsUrl: String): Pair<String, String?> {
        val httpEquivalent = baseWsUrl
            .replaceFirst("wss://", "https://", ignoreCase = true)
            .replaceFirst("ws://", "http://", ignoreCase = true)
            .toHttpUrlOrNull() ?: return Pair(baseWsUrl, null)

        val originHost = httpEquivalent.host
        if (isLocalLoopbackHost(originHost) && NetworkEnvironmentConfig.isDebugBuild) {
            return Pair(baseWsUrl, null)
        }

        val cfg = maybeRecoverPrimaryRoute()
        val now = System.currentTimeMillis()
        if (cfg.mode == TransportMode.DOMAIN_FRONTED_CDN && cfg.frontingHost.isNotBlank()) {
            if ((degradedUntilMs[cfg.frontingHost] ?: 0L) <= now) {
                val target = httpEquivalent.newBuilder()
                    .scheme("https")
                    .host(cfg.frontingHost)
                    .port(443)
                    .build()
                    .toString()
                    .replaceFirst("https://", "wss://")
                return Pair(target, originHost)
            }
        }

        if ((cfg.mode == TransportMode.BRIDGE_FAILOVER || cfg.mode == TransportMode.OBFS4_BRIDGE) && cfg.bridgeUrls.isNotEmpty()) {
            val parsedBridge = selectHealthyBridge(cfg, now)?.toHttpUrlOrNull()
            if (parsedBridge != null) {
                val target = httpEquivalent.newBuilder()
                    .scheme(parsedBridge.scheme)
                    .host(parsedBridge.host)
                    .port(parsedBridge.port)
                    .build()
                    .toString()
                    .replaceFirst("https://", "wss://")
                    .replaceFirst("http://", "ws://")
                return Pair(target, originHost)
            }
        }

        return Pair(baseWsUrl, null)
    }

    /**
     * Marks a failing route host under cooldown and automatically escalates along:
     * Direct + DoH -> Domain Fronted CDN -> Signed Mirror Bridges -> Live Orbot/Tor or Obfs4 SOCKS5
     * (only when actively listening on localhost).
     */
    @Synchronized
    fun recordCensorshipFailureAndFailover(
        context: Context?,
        failedHost: String,
        reason: String
    ): Boolean {
        val cfg = cachedConfig
        if (!cfg.autoFailoverEnabled) return false
        if (isLocalLoopbackHost(failedHost) && NetworkEnvironmentConfig.isDebugBuild) {
            return false
        }

        val now = System.currentTimeMillis()
        degradedUntilMs[failedHost] = now + CIRCUIT_COOLDOWN_MS
        if (cfg.mode == TransportMode.DIRECT_DOH) {
            degradedUntilMs[PRIMARY_ORIGIN_COOLDOWN_KEY] = now + CIRCUIT_COOLDOWN_MS
        }

        // Advance active mirror bridge if healthy alternate bridge exists
        if (cfg.mode == TransportMode.BRIDGE_FAILOVER && cfg.bridgeUrls.size > 1) {
            val nextIdx = findNextHealthyBridgeIndex(cfg, now)
            if (nextIdx != null && nextIdx != cfg.activeBridgeIndex) {
                val updated = cfg.copy(activeBridgeIndex = nextIdx)
                cachedConfig = updated
                updateSummary(updated)
                return true
            }
        }

        val canUseFronting = cfg.frontingHost.isNotBlank() &&
            (degradedUntilMs[cfg.frontingHost] ?: 0L) <= now
        val healthyBridgeIdx = findNextHealthyBridgeIndex(cfg, now)

        val updated: CensorshipTransportConfig? = when {
            cfg.mode == TransportMode.DIRECT_DOH && canUseFronting ->
                cfg.copy(mode = TransportMode.DOMAIN_FRONTED_CDN)

            (cfg.mode == TransportMode.DIRECT_DOH || cfg.mode == TransportMode.DOMAIN_FRONTED_CDN) &&
                healthyBridgeIdx != null ->
                cfg.copy(mode = TransportMode.BRIDGE_FAILOVER, activeBridgeIndex = healthyBridgeIdx)

            cfg.mode != TransportMode.TOR_ORBOT_SOCKS &&
                (degradedUntilMs["socks:$DEFAULT_ORBOT_SOCKS_PORT"] ?: 0L) <= now &&
                isLocalSocksProxyListening(cfg.socksProxyHost, DEFAULT_ORBOT_SOCKS_PORT) ->
                cfg.copy(mode = TransportMode.TOR_ORBOT_SOCKS, socksProxyPort = DEFAULT_ORBOT_SOCKS_PORT)

            cfg.mode != TransportMode.OBFS4_BRIDGE &&
                (degradedUntilMs["socks:$DEFAULT_OBFS4_SOCKS_PORT"] ?: 0L) <= now &&
                isLocalSocksProxyListening(cfg.socksProxyHost, DEFAULT_OBFS4_SOCKS_PORT) ->
                cfg.copy(mode = TransportMode.OBFS4_BRIDGE, socksProxyPort = DEFAULT_OBFS4_SOCKS_PORT)

            else -> null
        }

        if (updated != null) {
            cachedConfig = updated
            _activeRouteSummary.value = "${updated.mode.label} (Escalated: $reason)"
            notifyRouteChangedAsync(updated.mode)
            if (context != null && updated.bridgeUrls.isEmpty() && updated.frontingHost.isBlank()) {
                triggerSilentBridgeSync(context, force = false)
            }
            return true
        }
        return false
    }

    @Synchronized
    private fun maybeRecoverPrimaryRoute(): CensorshipTransportConfig {
        val cfg = cachedConfig
        if (cfg.mode == TransportMode.DIRECT_DOH) return cfg
        val now = System.currentTimeMillis()
        val originCooldownUntil = degradedUntilMs[PRIMARY_ORIGIN_COOLDOWN_KEY] ?: 0L
        if (now >= originCooldownUntil) {
            val recovered = cfg.copy(
                mode = TransportMode.DIRECT_DOH,
                socksProxyPort = DEFAULT_ORBOT_SOCKS_PORT
            )
            cachedConfig = recovered
            updateSummary(recovered)
            notifyRouteChangedAsync(recovered.mode)
            return recovered
        }
        return cfg
    }

    private fun findNextHealthyBridgeIndex(cfg: CensorshipTransportConfig, nowMs: Long): Int? {
        if (cfg.bridgeUrls.isEmpty()) return null
        val size = cfg.bridgeUrls.size
        for (offset in 1..size) {
            val idx = (cfg.activeBridgeIndex + offset) % size
            val candidate = cfg.bridgeUrls[idx]
            val host = candidate.toHttpUrlOrNull()?.host ?: candidate
            if ((degradedUntilMs[host] ?: 0L) <= nowMs) {
                return idx
            }
        }
        return null
    }

    private fun isLocalSocksProxyListening(host: String, port: Int): Boolean {
        val now = System.currentTimeMillis()
        socksReachableCache[port]?.let { (ts, cachedResult) ->
            if ((now - ts) < SOCKS_PROBE_CACHE_MS) {
                return cachedResult
            }
        }
        val alive = try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), SOCKS_PROBE_TIMEOUT_MS)
                true
            }
        } catch (_: Exception) {
            false
        }
        socksReachableCache[port] = now to alive
        return alive
    }

    fun applySignedManifest(
        context: Context,
        manifest: SignedBridgeManifestResponse,
        jwks: app.platform.client.core.network.api.JwksResponse
    ): Boolean {
        if (!SignedManifestVerifier.verify(context, manifest, jwks)) {
            return false
        }

        val current = getConfig(context)
        val validBridges = sanitizeBridgeUrls(manifest.bridgeUrls)
        val mergedFront = manifest.frontingHosts.firstOrNull { it.isNotBlank() } ?: current.frontingHost
        val mergedPins = if (!NetworkEnvironmentConfig.isDebugBuild && manifest.spkiPins.isNotEmpty()) {
            (current.spkiPins + manifest.spkiPins).distinct()
        } else {
            current.spkiPins
        }

        val nextBridges = if (validBridges.isNotEmpty()) validBridges else current.bridgeUrls
        if (current.frontingHost == mergedFront &&
            current.bridgeUrls == nextBridges &&
            current.spkiPins == mergedPins
        ) {
            return true
        }

        saveConfig(
            context,
            current.copy(
                frontingHost = mergedFront,
                bridgeUrls = nextBridges,
                spkiPins = mergedPins
            )
        )
        return true
    }

    private fun selectHealthyBridge(cfg: CensorshipTransportConfig, nowMs: Long): String? {
        if (cfg.bridgeUrls.isEmpty()) return null
        val size = cfg.bridgeUrls.size
        for (offset in 0 until size) {
            val candidate = cfg.bridgeUrls[(cfg.activeBridgeIndex + offset) % size]
            val host = candidate.toHttpUrlOrNull()?.host ?: candidate
            if ((degradedUntilMs[host] ?: 0L) <= nowMs) {
                return candidate
            }
        }
        return cfg.bridgeUrls[cfg.activeBridgeIndex % size]
    }

    private fun updateSummary(cfg: CensorshipTransportConfig) {
        val dohTag = if (cfg.dohEnabled) {
            if (cfg.strictDoh && !NetworkEnvironmentConfig.isDebugBuild) "Strict DoH" else "DoH"
        } else {
            "System DNS"
        }
        val onionTag = if (cfg.sphinxOnionRoutingEnabled) " • Sphinx File Onion" else ""
        _activeRouteSummary.value = "${cfg.mode.label} • $dohTag$onionTag"
    }

    private fun isLocalLoopbackHost(host: String): Boolean {
        val lower = host.lowercase()
        return lower == "localhost" || lower == "127.0.0.1" || lower == "10.0.2.2" || lower.startsWith("192.168.")
    }

    private fun sanitizeBridgeUrls(urls: List<String>): List<String> {
        return urls.map { it.trim() }
            .filter { it.isNotBlank() }
            .filter { it.startsWith("https://", ignoreCase = true) || (NetworkEnvironmentConfig.isDebugBuild && it.startsWith("http://", ignoreCase = true)) }
            .distinct()
    }

    private fun splitCsv(raw: String): List<String> {
        return raw.split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() }
    }
}
