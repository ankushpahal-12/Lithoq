package app.platform.client.core.database.security

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Coordinates interactive OS Biometric / Device-Credential prompts when
 * [UnifiedDatabaseKeyManager] encounters a StrongBox/TEE User-Auth window expiry.
 */
object HardwareBiometricUnlocker {

    private const val TAG = "HwBiometricUnlocker"

    /**
     * Triggers an OS biometric / PIN prompt anchored to [activity] to reopen the
     * AndroidKeyStore user-authentication validity window for [UnifiedDatabaseKeyManager].
     */
    fun requestUnlock(
        activity: FragmentActivity,
        onUnlocked: () -> Unit = {},
        onFailedOrCanceled: (String?) -> Unit = {}
    ) {
        val km = activity.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (km?.isDeviceSecure != true) {
            onFailedOrCanceled("Screen lock is not enabled on this device.")
            return
        }

        val authenticators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            @Suppress("DEPRECATION")
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        }

        val biometricManager = BiometricManager.from(activity)
        val canAuth = biometricManager.canAuthenticate(authenticators)
        if (canAuth != BiometricManager.BIOMETRIC_SUCCESS) {
            Log.w(TAG, "BiometricManager.canAuthenticate returned $canAuth")
            onFailedOrCanceled("Hardware biometric or device credential unlock is currently unavailable.")
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    UnifiedDatabaseKeyManager.markAuthenticationSucceeded()
                    onUnlocked()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onFailedOrCanceled(errString.toString())
                }

                override fun onAuthenticationFailed() {
                    // BiometricPrompt handles retry feedback natively.
                }
            }
        )

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock Hardware Key Custody")
            .setSubtitle("Verify your identity to access StrongBox-protected encrypted storage")
            .setAllowedAuthenticators(authenticators)
            .build()

        prompt.authenticate(promptInfo)
    }
}
