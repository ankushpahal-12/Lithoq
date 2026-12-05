package app.platform.client.core.notifications

import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * OS-level Firebase Cloud Messaging (FCM) receiver.
 *
 * Wakes Lithoq even when swiped away or killed by Android Doze / OEM battery managers:
 * - {@link #onNewToken(String)} immediately pushes rotated FCM registration tokens to identity-service.
 * - {@link #onMessageReceived(RemoteMessage)} handles silent zero-knowledge data payloads on Firebase's
 *   worker thread inside Android's push wakeup budget without exposing plaintext in transit.
 */
class LithoqFirebaseMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d(TAG, "FCM registration token rotated; scheduling backend sync.")
        PushNotificationCoordinator.onFcmTokenRefreshed(applicationContext, token)
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        val payloadData = buildMap {
            putAll(remoteMessage.data)
            remoteMessage.notification?.title?.takeIf { it.isNotBlank() }?.let { putIfAbsent("title", it) }
            remoteMessage.notification?.body?.takeIf { it.isNotBlank() }?.let { putIfAbsent("message", it) }
        }
        Log.d(TAG, "FCM wakeup received: eventType=${payloadData["eventType"] ?: "MAILBOX_WAKEUP"}")

        runBlocking(Dispatchers.IO) {
            withTimeoutOrNull(WAKEUP_EXECUTION_BUDGET_MS) {
                PushNotificationCoordinator.handleRemoteFcmWakeup(applicationContext, payloadData)
            } ?: Log.w(TAG, "FCM wakeup execution exceeded ${WAKEUP_EXECUTION_BUDGET_MS}ms budget.")
        }
    }

    companion object {
        private const val TAG = "LithoqFcmService"
        private const val WAKEUP_EXECUTION_BUDGET_MS = 9_000L
    }
}
