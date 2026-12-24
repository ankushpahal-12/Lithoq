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
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.Toast
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure JVM evaluator for Android obscured-touch flags so anti-tapjacking behavior can be
 * deterministically verified in unit tests across API levels.
 */
object TouchSecurityPolicy {
    const val FLAG_WINDOW_IS_OBSCURED = 0x00000001
    const val FLAG_WINDOW_IS_PARTIALLY_OBSCURED = 0x00000002
    private const val API_LEVEL_Q = 29

    fun isObscuredTouchFlags(flags: Int, sdkInt: Int): Boolean {
        if ((flags and FLAG_WINDOW_IS_OBSCURED) != 0) return true
        return sdkInt >= API_LEVEL_Q && (flags and FLAG_WINDOW_IS_PARTIALLY_OBSCURED) != 0
    }

    fun shouldDispatchCancelTransition(
        activeUnobscuredGesture: Boolean,
        isObscuredTouch: Boolean
    ): Boolean = activeUnobscuredGesture && isObscuredTouch
}

/**
 * Silicon Display Privacy & Anti-Screen Capture Shield.
 *
 * 1. Global Screenshot Blocking: Enforces FLAG_SECURE on all current and future Activities/Dialogs.
 * 2. Recents Screen Obfuscation: Prevents Android OS from caching task switcher previews.
 * 3. Android 12+ Non-System Overlay Hiding: Enforces `Window.setHideOverlayWindows(true)` via
 *    `HIDE_OVERLAY_WINDOWS` permission so floating overlays cannot draw atop Lithoq.
 * 4. Anti-Tapjacking Touch Filtering: Sets `filterTouchesWhenObscured = true` across view trees
 *    and wraps `Window.Callback` to drop `FLAG_WINDOW_IS_OBSCURED` / `FLAG_WINDOW_IS_PARTIALLY_OBSCURED` touches.
 * 5. Android 14+ Capture Detection: Detects hardware and software capture attempts.
 * 6. External & Virtual Display Guard: Detects active HDMI, Miracast, and scrcpy mirroring.
 */
object DisplayPrivacyShield : Application.ActivityLifecycleCallbacks {

    private const val TAPJACK_TOAST_COOLDOWN_MS = 4_000L

    private var onCaptureAttemptListener: (() -> Unit)? = null
    private var isInitialized = false

    private val hookedViewGroups = Collections.newSetFromMap(WeakHashMap<ViewGroup, Boolean>())
    private val securedWindows = Collections.newSetFromMap(WeakHashMap<Window, Boolean>())
    private val attachHookedWindows = Collections.newSetFromMap(WeakHashMap<Window, Boolean>())
    private val blockedObscuredTouchCount = AtomicInteger(0)

    @Volatile
    private var lastTapjackToastAtMs = 0L

    fun getBlockedTapjackAttempts(): Int = blockedObscuredTouchCount.get()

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
     * Enforces FLAG_SECURE, non-system overlay hiding (API 31+), and anti-tapjacking touch filtering
     * directly on a specific Activity window and its Recents preview.
     */
    fun secureWindow(activity: Activity) {
        secureWindow(activity.window, forceRefresh = true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                activity.setRecentsScreenshotEnabled(false)
            } catch (_: Throwable) {}
        }
    }

    /**
     * Applies FLAG_SECURE, `setHideOverlayWindows(true)` (API 31+), `filterTouchesWhenObscured`,
     * and obscured-touch `Window.Callback` filtering to any Activity or Dialog/Sheet [Window].
     */
    fun secureWindow(window: Window?, forceRefresh: Boolean = false) {
        if (window == null) return
        val alreadySecured = synchronized(securedWindows) {
            if (!forceRefresh && securedWindows.contains(window)) {
                true
            } else {
                securedWindows.add(window)
                false
            }
        }
        if (alreadySecured) return
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                window.setHideOverlayWindows(true)
            } catch (_: Throwable) {
                // Gracefully ignored if OEM policy or instrumentation denies HIDE_OVERLAY_WINDOWS
            }
        }
        installAntiTapjackingWindowCallback(window)
        try {
            val decorView = window.decorView
            applyFilterTouchesRecursively(decorView)
            val shouldHookAttach = synchronized(attachHookedWindows) {
                if (attachHookedWindows.contains(window)) {
                    false
                } else {
                    attachHookedWindows.add(window)
                    true
                }
            }
            if (shouldHookAttach) {
                val windowRef = java.lang.ref.WeakReference(window)
                decorView.addOnAttachStateChangeListener(
                    object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(v: View) {
                            val w = windowRef.get() ?: return
                            applyFilterTouchesRecursively(v)
                            WindowFocusPrivacyGuard.syncWindowFocus(w)
                        }

                        override fun onViewDetachedFromWindow(v: View) {
                            releaseModalWindow(windowRef.get())
                        }
                    }
                )
            }
            WindowFocusPrivacyGuard.syncWindowFocus(window)
        } catch (_: Throwable) {}
    }

    private val modalWindowsLock = Any()
    private val modalWindows = Collections.newSetFromMap(WeakHashMap<Window, Boolean>())
    @Volatile
    private var privacyCurtainEngaged = false

    /**
     * Hardens an imperative or Compose modal [Window] and tracks it so open in-app sheets/pickers
     * conceal gracefully when external focus loss or split-screen triggers the Privacy Curtain.
     */
    fun secureModalWindow(window: Window?) {
        if (window == null) return
        secureWindow(window)
        synchronized(modalWindowsLock) {
            modalWindows.add(window)
        }
        val targetAlpha = if (privacyCurtainEngaged) 0f else 1f
        runCatching { window.peekDecorView()?.alpha = targetAlpha }
    }

    /**
     * Releases focus and modal visibility tracking when a dialog or bottom sheet closes.
     */
    fun releaseModalWindow(window: Window?) {
        if (window == null) return
        synchronized(modalWindowsLock) {
            modalWindows.remove(window)
        }
        runCatching { window.peekDecorView()?.alpha = 1f }
        WindowFocusPrivacyGuard.releaseWindow(window)
    }

    /**
     * Synchronizes all active Lithoq modal/dialog windows with MainActivity's Privacy Curtain
     * so open half-height sheets or QR modals cannot remain visible when a shade/split locks focus.
     */
    fun setPrivacyCurtainEngaged(engaged: Boolean) {
        if (privacyCurtainEngaged == engaged) return
        privacyCurtainEngaged = engaged
        val snapshot = synchronized(modalWindowsLock) { modalWindows.toList() }
        val targetAlpha = if (engaged) 0f else 1f
        snapshot.forEach { w ->
            runCatching { w.peekDecorView()?.alpha = targetAlpha }
        }
    }

    /**
     * Hardens an already-shown imperative [android.app.Dialog] (such as DatePickerDialog
     * or TimePickerDialog) and tracks its window focus for the privacy curtain.
     */
    fun secureDialog(dialog: android.app.Dialog?) {
        secureModalWindow(dialog?.window)
    }

    private fun installAntiTapjackingWindowCallback(window: Window) {
        val current = window.callback ?: return
        if (current is AntiTapjackingWindowCallback) {
            WindowFocusPrivacyGuard.syncWindowFocus(window)
            return
        }
        val appContext = window.context.applicationContext
        window.callback = AntiTapjackingWindowCallback(current, appContext, java.lang.ref.WeakReference(window))
        WindowFocusPrivacyGuard.syncWindowFocus(window)
    }

    private fun applyFilterTouchesRecursively(view: View?) {
        if (view == null) return
        view.filterTouchesWhenObscured = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                // On Android 14+, hide app hierarchy from non-accessibility-tool scrapers.
                view.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
            } catch (_: Throwable) {}
        }
        if (view is ViewGroup) {
            val shouldHook = synchronized(hookedViewGroups) {
                if (hookedViewGroups.contains(view)) {
                    false
                } else {
                    hookedViewGroups.add(view)
                    true
                }
            }
            if (shouldHook) {
                view.setOnHierarchyChangeListener(
                    object : ViewGroup.OnHierarchyChangeListener {
                        override fun onChildViewAdded(parent: View?, child: View?) {
                            applyFilterTouchesRecursively(child)
                        }

                        override fun onChildViewRemoved(parent: View?, child: View?) = Unit
                    }
                )
            }
            for (i in 0 until view.childCount) {
                applyFilterTouchesRecursively(view.getChildAt(i))
            }
        }
    }

    private class AntiTapjackingWindowCallback(
        private val delegate: Window.Callback,
        private val appContext: Context,
        private val windowRef: java.lang.ref.WeakReference<Window>
    ) : Window.Callback by delegate {

        private var activeUnobscuredGesture = false

        override fun onWindowFocusChanged(hasFocus: Boolean) {
            WindowFocusPrivacyGuard.onWindowFocusChanged(windowRef.get(), hasFocus)
            delegate.onWindowFocusChanged(hasFocus)
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            val isObscured = TouchSecurityPolicy.isObscuredTouchFlags(event.flags, Build.VERSION.SDK_INT)
            if (isObscured) {
                if (TouchSecurityPolicy.shouldDispatchCancelTransition(activeUnobscuredGesture, isObscured)) {
                    activeUnobscuredGesture = false
                    val cancelEvent = MotionEvent.obtain(event)
                    try {
                        cancelEvent.action = MotionEvent.ACTION_CANCEL
                        delegate.dispatchTouchEvent(cancelEvent)
                    } finally {
                        cancelEvent.recycle()
                    }
                }
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    blockedObscuredTouchCount.incrementAndGet()
                    maybeWarnObscuredTouch(appContext)
                }
                return true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> activeUnobscuredGesture = true
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> activeUnobscuredGesture = false
            }
            return delegate.dispatchTouchEvent(event)
        }
    }

    private fun maybeWarnObscuredTouch(appContext: Context) {
        val now = System.currentTimeMillis()
        if (now - lastTapjackToastAtMs < TAPJACK_TOAST_COOLDOWN_MS) return
        lastTapjackToastAtMs = now
        Handler(Looper.getMainLooper()).post {
            runCatching {
                Toast.makeText(
                    appContext,
                    "Blocked touch under floating screen overlay for your security.",
                    Toast.LENGTH_SHORT
                ).show()
            }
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
            ?: return {}
        onDisplayStateChanged(isExternalOrVirtualDisplayActive(context))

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
    override fun onActivityStopped(activity: Activity) {
        WindowFocusPrivacyGuard.releaseWindow(activity.window)
    }
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {
        WindowFocusPrivacyGuard.releaseWindow(activity.window)
    }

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
