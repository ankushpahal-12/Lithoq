package app.platform.client.core.database.security

import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.util.Log
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Coordinates interactive OS Biometric / Device-Credential prompts when
 * [UnifiedDatabaseKeyManager] encounters a StrongBox/TEE User-Auth window expiry,
 * when unlocking App Lock, or when re-authenticating sensitive security actions.
 */
object HardwareBiometricUnlocker {

    private const val TAG = "HwBiometricUnlocker"

    fun findFragmentActivity(context: Context): FragmentActivity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is FragmentActivity) return current
            current = current.baseContext
        }
        return current as? FragmentActivity
    }

    private fun allowedAuthenticators(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            @Suppress("DEPRECATION")
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        }
    }

    fun isDeviceAuthAvailable(context: Context): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (km?.isDeviceSecure != true) return false
        return BiometricManager.from(context).canAuthenticate(allowedAuthenticators()) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }

    /**
     * Triggers an OS biometric / PIN prompt anchored to [activity] to reopen the
     * AndroidKeyStore user-authentication validity window for [UnifiedDatabaseKeyManager].
     */
    fun requestUnlock(
        activity: FragmentActivity,
        onUnlocked: () -> Unit = {},
        onFailedOrCanceled: (String?) -> Unit = {}
    ) {
        authenticatePrompt(
            activity = activity,
            title = "Unlock Hardware Key Custody",
            subtitle = "Verify your identity to access StrongBox-protected encrypted storage",
            onVerified = onUnlocked,
            onDenied = onFailedOrCanceled
        )
    }

    /**
     * Forces fresh OS Biometric / Device-Credential re-authentication before sensitive
     * security mutations or exports inside an active 90-day session.
     */
    fun verifySensitiveAction(
        context: Context,
        title: String,
        subtitle: String = "Confirm your device biometric or screen lock to continue",
        onVerified: () -> Unit,
        onDenied: (String) -> Unit
    ) {
        val activity = findFragmentActivity(context)
        if (activity == null) {
            onDenied("Unable to open device authentication from this screen.")
            return
        }
        authenticatePrompt(
            activity = activity,
            title = title,
            subtitle = subtitle,
            onVerified = onVerified,
            onDenied = { msg ->
                onDenied(msg?.takeIf { it.isNotBlank() } ?: "Device verification canceled.")
            }
        )
    }

    private fun authenticatePrompt(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        onVerified: () -> Unit,
        onDenied: (String?) -> Unit
    ) {
        val km = activity.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (km?.isDeviceSecure != true) {
            onDenied("Enable a device screen lock (PIN, pattern, or biometric) in Android Settings to authorize this action.")
            return
        }

        val authenticators = allowedAuthenticators()
        val biometricManager = BiometricManager.from(activity)
        val canAuth = biometricManager.canAuthenticate(authenticators)
        if (canAuth != BiometricManager.BIOMETRIC_SUCCESS) {
            Log.w(TAG, "BiometricManager.canAuthenticate returned $canAuth")
            onDenied("Hardware biometric or device credential unlock is currently unavailable.")
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    UnifiedDatabaseKeyManager.markAuthenticationSucceeded()
                    onVerified()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onDenied(errString.toString())
                }

                override fun onAuthenticationFailed() {
                    // BiometricPrompt handles retry feedback natively.
                }
            }
        )

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(authenticators)
            .build()

        prompt.authenticate(promptInfo)
    }
}
