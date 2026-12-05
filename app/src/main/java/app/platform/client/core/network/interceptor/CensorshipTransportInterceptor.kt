package app.platform.client.core.network.interceptor

import android.content.Context
import app.platform.client.core.network.transport.CensorshipResilientTransportManager
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * Applies Domain Fronting / HTTPS Mirror Bridge routing and transparent censorship failover.
 *
 * Strictly preserves Fail-Closed TLS guarantees: an [SSLPeerUnverifiedException] (certificate pin
 * mismatch / MITM) immediately aborts and NEVER triggers unpinned fallback or retry.
 */
class CensorshipTransportInterceptor(
    private val context: Context
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val routed = CensorshipResilientTransportManager.transformHttpRequest(original)

        try {
            val response = chain.proceed(routed)
            // HTTP 451 Unavailable For Legal Reasons indicates network/gateway censorship block
            if (response.code == 451) {
                response.close()
                val switched = CensorshipResilientTransportManager.recordCensorshipFailureAndFailover(
                    context = context,
                    failedHost = routed.url.host,
                    reason = "HTTP 451"
                )
                if (switched && isIdempotent(original.method)) {
                    val failoverReq = CensorshipResilientTransportManager.transformHttpRequest(original)
                    return chain.proceed(failoverReq)
                }
            }
            return response
        } catch (pinEx: SSLPeerUnverifiedException) {
            // Active MITM / SPKI Pin mismatch: ALWAYS FAIL CLOSED
            throw pinEx
        } catch (ioEx: IOException) {
            val isCensorshipSignal = ioEx is UnknownHostException ||
                ioEx is SSLHandshakeException ||
                ioEx is ConnectException ||
                ioEx is SocketTimeoutException

            if (isCensorshipSignal) {
                val switched = CensorshipResilientTransportManager.recordCensorshipFailureAndFailover(
                    context = context,
                    failedHost = routed.url.host,
                    reason = ioEx.javaClass.simpleName
                )
                if (switched && isIdempotent(original.method)) {
                    val failoverReq = CensorshipResilientTransportManager.transformHttpRequest(original)
                    return chain.proceed(failoverReq)
                }
            }
            throw ioEx
        }
    }

    private fun isIdempotent(method: String): Boolean {
        return method.equals("GET", ignoreCase = true) ||
            method.equals("HEAD", ignoreCase = true) ||
            method.equals("OPTIONS", ignoreCase = true)
    }
}
