package app.platform.client.core.security.privacy

import android.app.Activity
import android.app.Application
import android.content.Context
import android.hardware.display.DisplayManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.WindowManager

/**
 * Silicon Display Privacy & Anti-Screen Capture Shield.
 *
 * 1. Global Screenshot Blocking: Enforces FLAG_SECURE on all current and future Activities.
 * 2. Recents Screen Obfuscation: Prevents Android OS from caching task switcher previews.
 * 3. Android 14+ Capture Detection: Detects hardware and software capture attempts.
 * 4. External & Virtual Display Guard: Detects active HDMI, Miracast, and scrcpy mirroring.
 */
object DisplayPrivacyShield : Application.ActivityLifecycleCallbacks {

    private var onCaptureAttemptListener: (() -> Unit)? = null
    private var isInitialized = false

    /**
     * Initializes global protection across the entire application process.
     * Call this in your Application.onCreate().
     */
    fun initialize(application: Application, onCaptureAttempt: (() -> Unit)? = null) {
        if (isInitialized) return
        this.onCaptureAttemptListener = onCaptureAttempt
        application.registerActivityLifecycleCallbacks(this)
        enforceNoAudioCapture(application)
        isInitialized = true
    }

    /**
     * Blocks OS-level internal audio capture (AudioPlaybackCapture API) by other apps
     * on Android 10+ (API 29+) for calls and encrypted voice notes.
     */
    fun enforceNoAudioCapture(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                audioManager?.setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Attaches `ALLOW_CAPTURE_BY_NONE` directly onto an [AudioAttributes.Builder] on API 29+.
     */
    fun applyNoAudioCapturePolicy(builder: AudioAttributes.Builder): AudioAttributes.Builder {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
        }
        return builder
    }

    /**
     * Enforces FLAG_SECURE directly on a specific Activity window.
     */
    fun secureWindow(activity: Activity) {
        activity.window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            try {
                activity.setRecentsScreenshotEnabled(false)
            } catch (_: Throwable) {}
        }
    }

    /**
     * Checks if any external, HDMI, or virtual display (scrcpy, Chromecast, Miracast) is active.
     */
    fun isExternalOrVirtualDisplayActive(context: Context): Boolean {
        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            ?: return false
        val displays = displayManager.displays

        for (display in displays) {
            if (display.displayId == Display.DEFAULT_DISPLAY) continue

            // Flag 0x08 = FLAG_PRESENTATION, Flag 0x04 = FLAG_PRIVATE
            val isPresentation = (display.flags and Display.FLAG_PRESENTATION) != 0
            val isPublicOrVirtual = (display.flags and Display.FLAG_PRIVATE) == 0

            if (isPresentation || isPublicOrVirtual) {
                return true
            }
        }
        return false
    }

    /**
     * Registers a live [DisplayManager.DisplayListener] that notifies [onDisplayStateChanged]
     * whenever an external/virtual display connects, changes, or disconnects.
     * Returns an unregister callback for clean lifecycle disposal.
     */
    fun registerExternalDisplayListener(
        context: Context,
        onDisplayStateChanged: (Boolean) -> Unit
    ): () -> Unit {
        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        onDisplayStateChanged(isExternalOrVirtualDisplayActive(context))
        if (displayManager == null) return {}

        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {
                onDisplayStateChanged(isExternalOrVirtualDisplayActive(context))
            }

            override fun onDisplayRemoved(displayId: Int) {
                onDisplayStateChanged(isExternalOrVirtualDisplayActive(context))
            }

            override fun onDisplayChanged(displayId: Int) {
                onDisplayStateChanged(isExternalOrVirtualDisplayActive(context))
            }
        }
        displayManager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        return { displayManager.unregisterDisplayListener(listener) }
    }

    // =========================================================================
    // ActivityLifecycleCallbacks Implementation
    // =========================================================================

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        secureWindow(activity)
        registerAndroid14CaptureCallback(activity)
    }

    override fun onActivityResumed(activity: Activity) {
        secureWindow(activity)
    }

    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}

    private fun registerAndroid14CaptureCallback(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                activity.registerScreenCaptureCallback(activity.mainExecutor) {
                    onCaptureAttemptListener?.invoke()
                }
            } catch (ignored: Exception) {
                // Device-specific security manager fallback
            }
        }
    }
}
