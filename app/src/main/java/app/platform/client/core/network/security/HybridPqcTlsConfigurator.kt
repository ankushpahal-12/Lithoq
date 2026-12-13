package app.platform.client.core.network.security

import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Configures OkHttp's TLS 1.3 stack to prefer Hybrid Post-Quantum key exchange
 * (`X25519MLKEM768`) before classical `x25519` / `secp256r1` whenever the runtime
 * Conscrypt / BoringSSL / JDK provider supports TLS 1.3 named group configuration.
 *
 * Uses strict system TrustManager verification and degrades gracefully on older
 * Android builds (API 28-33) without loosening cipher or protocol restrictions.
 */
object HybridPqcTlsConfigurator {

    val PREFERRED_NAMED_GROUPS = arrayOf(
        "X25519MLKEM768",
        "x25519",
        "secp256r1",
        "secp384r1"
    )

    private val cachedSupport = AtomicReference<Boolean?>(null)

    fun isHybridPqcTlsSupportedByPlatform(): Boolean {
        cachedSupport.get()?.let { return it }
        val supported = try {
            val hasRuntimePqcGroup = android.os.Build.VERSION.SDK_INT >= 36 ||
                java.security.Security.getProviders().any { provider ->
                    provider.getService("KEM", "ML-KEM-768") != null ||
                        provider.getService("KEM", "ML-KEM") != null
                }
            if (!hasRuntimePqcGroup) {
                false
            } else {
                val sslContext = SSLContext.getInstance("TLS")
                sslContext.init(null, null, null)
                val testSocket = sslContext.socketFactory.createSocket() as? SSLSocket
                testSocket?.use { socket ->
                    val params = socket.sslParameters
                    tryApplyHybridNamedGroups(params) && applyNamedGroupsToSocket(socket, params)
                } ?: false
            }
        } catch (_: Throwable) {
            false
        }
        cachedSupport.set(supported)
        return supported
    }

    fun applyToBuilder(builder: OkHttpClient.Builder) {
        try {
            val trustManager = defaultSystemTrustManager() ?: return
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, arrayOf(trustManager), null)
            val wrappedFactory = HybridPqcSslSocketFactory(sslContext.socketFactory)
            builder.sslSocketFactory(wrappedFactory, trustManager)
        } catch (_: Throwable) {
            // Keep default platform SSLSocketFactory on restricted test / legacy runtimes
        }
    }

    internal fun defaultSystemTrustManager(): X509TrustManager? {
        return try {
            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            factory.init(null as KeyStore?)
            factory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
        } catch (_: Throwable) {
            null
        }
    }

    private fun tryApplyHybridNamedGroups(params: SSLParameters): Boolean {
        return try {
            val setNamedGroupsMethod = SSLParameters::class.java.getMethod(
                "setNamedGroups",
                Array<String>::class.java
            )
            setNamedGroupsMethod.invoke(params, PREFERRED_NAMED_GROUPS)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun applyNamedGroupsToSocket(socket: SSLSocket, params: SSLParameters): Boolean {
        return try {
            socket.sslParameters = params
            true
        } catch (_: Throwable) {
            false
        }
    }

    internal fun configureSocketForHybridPqc(socket: Socket): Socket {
        if (socket !is SSLSocket) return socket
        try {
            val params = socket.sslParameters
            val baselineParams = socket.sslParameters
            if (tryApplyHybridNamedGroups(params) && !applyNamedGroupsToSocket(socket, params)) {
                socket.sslParameters = baselineParams
            }
        } catch (_: Throwable) {
            // Fall back safely to default TLS 1.3 parameters
        }
        return socket
    }

    private class HybridPqcSslSocketFactory(
        private val delegate: SSLSocketFactory
    ) : SSLSocketFactory() {

        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

        override fun createSocket(): Socket =
            configureSocketForHybridPqc(delegate.createSocket())

        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            configureSocketForHybridPqc(delegate.createSocket(s, host, port, autoClose))

        override fun createSocket(host: String, port: Int): Socket =
            configureSocketForHybridPqc(delegate.createSocket(host, port))

        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            configureSocketForHybridPqc(delegate.createSocket(host, port, localHost, localPort))

        override fun createSocket(host: InetAddress, port: Int): Socket =
            configureSocketForHybridPqc(delegate.createSocket(host, port))

        override fun createSocket(
            address: InetAddress,
            port: Int,
            localAddress: InetAddress,
            localPort: Int
        ): Socket = configureSocketForHybridPqc(delegate.createSocket(address, port, localAddress, localPort))
    }
}
