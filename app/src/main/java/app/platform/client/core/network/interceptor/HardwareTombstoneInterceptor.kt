package app.platform.client.core.network.interceptor

import android.content.Context
import app.platform.client.core.security.suicide.BannedDeviceManager
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Silicon Hardware Tombstone Interceptor.
 *
 * Couplings directly with backend HardwareTombstoneFilter:
 * When the server returns HTTP 403 FORBIDDEN with:
 * - "HARDWARE_PERMANENTLY_REVOKED" or "BRICK_AND_TERMINATE"
 *
 * This interceptor immediately intercepts the response and invokes
 * SuicideWiper.executeSuicideWipe() to securely purge all KeyStore keys,
 * shred local databases, and terminate the process.
 */
class HardwareTombstoneInterceptor(
    private val context: Context
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())

        if (response.code == 403) {
            // Peek response body without consuming original stream
            val peekedBody = try {
                response.peekBody(1024).string()
            } catch (ignored: Exception) {
                ""
            }

            if (peekedBody.contains("HARDWARE_PERMANENTLY_REVOKED") ||
                peekedBody.contains("BRICK_AND_TERMINATE")
            ) {
                // Irreversible hardware wipe & activate full-screen BanDeviceModal
                BannedDeviceManager.markDeviceBanned(
                    context = context,
                    reason = "HARDWARE_PERMANENTLY_REVOKED"
                )
            }
        }

        return response
    }
}