package app.platform.client.core.network.interceptor

import okhttp3.CacheControl
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Silicon Anti-Forensic Zero-Disk-Cache Interceptor.
 *
 * 1. Enforces 'Cache-Control: no-store, no-cache, must-revalidate' on outbound requests.
 * 2. Overrides incoming response headers to prohibit downstream proxies or OS layers from caching.
 * 3. Strips conditional cache headers (ETag, If-None-Match) to prevent tracking vectors.
 */
class AntiForensicCacheInterceptor : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()

        // Strip any conditional caching headers and enforce strict no-store
        val antiForensicRequest = originalRequest.newBuilder()
            .cacheControl(
                CacheControl.Builder()
                    .noStore()
                    .noCache()
                    .build()
            )
            .header("Pragma", "no-cache")
            .header("Expires", "0")
            .removeHeader("If-Modified-Since")
            .removeHeader("If-None-Match")
            .build()

        val response = chain.proceed(antiForensicRequest)

        // Sanitize the response headers to guarantee no caching occurs
        return response.newBuilder()
            .header("Cache-Control", "no-store, no-cache, must-revalidate, max-age=0")
            .header("Pragma", "no-cache")
            .header("Expires", "0")
            .build()
    }
}