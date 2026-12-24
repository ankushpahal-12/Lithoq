package app.platform.client.core.security.privacy

import android.view.View
import android.view.Window
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Collections
import java.util.WeakHashMap

/**
 * Reason why Lithoq's OS-level Window-Focus & Multi-Window Privacy Curtain is engaged.
 */
enum class PrivacyCurtainReason {
    NONE,
    MULTI_WINDOW_SPLIT_SCREEN,
    WINDOW_FOCUS_LOST
}

/**
 * Pure JVM policy deciding when Lithoq must hide sensitive UI surfaces behind a
 * non-interactive privacy curtain (Split-Screen / Freeform multi-window or external
 * window focus loss such as the Notification Shade, Recents, Assistant, or overlays).
 */
object WindowFocusPrivacyPolicy {

    /**
     * Short debounce before engaging the focus-loss curtain so normal IPC handoffs
     * between `MainActivity` and in-app `ModalBottomSheet` / `DropdownMenu` windows
     * never produce a 1-frame flicker.
     */
    const val FOCUS_LOSS_DEBOUNCE_MS = 120L

    fun evaluateCurtainReason(
        hasActivityWindowFocus: Boolean,
        hasInternalOverlayFocus: Boolean,
        isInMultiWindowMode: Boolean,
        isInPictureInPictureMode: Boolean,
        isSensitiveUiActive: Boolean
    ): PrivacyCurtainReason {
        if (isInMultiWindowMode && !isInPictureInPictureMode) {
            return PrivacyCurtainReason.MULTI_WINDOW_SPLIT_SCREEN
        }
        if (!isSensitiveUiActive) {
            return PrivacyCurtainReason.NONE
        }
        if (!hasActivityWindowFocus && !hasInternalOverlayFocus) {
            return PrivacyCurtainReason.WINDOW_FOCUS_LOST
        }
        return PrivacyCurtainReason.NONE
    }

    /**
     * Resolves the synchronized curtain state to render on screen without waiting an extra
     * composition frame for immediate transitions (`NONE` and `MULTI_WINDOW_SPLIT_SCREEN`).
     */
    fun resolveEffectiveCurtainReason(
        targetReason: PrivacyCurtainReason,
        isFocusLossDebounceElapsed: Boolean
    ): PrivacyCurtainReason {
        return when (targetReason) {
            PrivacyCurtainReason.NONE,
            PrivacyCurtainReason.MULTI_WINDOW_SPLIT_SCREEN -> targetReason
            PrivacyCurtainReason.WINDOW_FOCUS_LOST -> {
                if (isFocusLossDebounceElapsed) PrivacyCurtainReason.WINDOW_FOCUS_LOST else PrivacyCurtainReason.NONE
            }
        }
    }
}

/**
 * Tracks focus across all Lithoq-owned [Window]s (activities, `ModalBottomSheet` dialogs,
 * date/time pickers) and Compose `DropdownMenu` popup views without leaking destroyed windows.
 */
object WindowFocusPrivacyGuard {

    private val lock = Any()
    private val focusedWindows = Collections.newSetFromMap(WeakHashMap<Window, Boolean>())
    private val focusedPopups = Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    private val _hasAnyFocusedAppWindow = MutableStateFlow(false)
    val hasAnyFocusedAppWindow: StateFlow<Boolean> = _hasAnyFocusedAppWindow.asStateFlow()

    fun onWindowFocusChanged(window: Window?, hasFocus: Boolean) {
        if (window == null) return
        val anyFocused = synchronized(lock) {
            if (hasFocus) {
                focusedWindows.add(window)
            } else {
                focusedWindows.remove(window)
            }
            focusedWindows.isNotEmpty() || focusedPopups.isNotEmpty()
        }
        _hasAnyFocusedAppWindow.value = anyFocused
    }

    fun syncWindowFocus(window: Window?) {
        if (window == null) return
        val hasFocus = runCatching { window.peekDecorView()?.hasWindowFocus() == true }.getOrDefault(false)
        onWindowFocusChanged(window, hasFocus)
    }

    fun releaseWindow(window: Window?) {
        if (window == null) return
        val anyFocused = synchronized(lock) {
            focusedWindows.remove(window)
            focusedWindows.isNotEmpty() || focusedPopups.isNotEmpty()
        }
        _hasAnyFocusedAppWindow.value = anyFocused
    }

    fun onPopupFocusChanged(view: View?, hasFocus: Boolean) {
        if (view == null) return
        val anyFocused = synchronized(lock) {
            if (hasFocus) {
                focusedPopups.add(view)
            } else {
                focusedPopups.remove(view)
            }
            focusedWindows.isNotEmpty() || focusedPopups.isNotEmpty()
        }
        _hasAnyFocusedAppWindow.value = anyFocused
    }

    fun releasePopup(view: View?) {
        if (view == null) return
        val anyFocused = synchronized(lock) {
            focusedPopups.remove(view)
            focusedWindows.isNotEmpty() || focusedPopups.isNotEmpty()
        }
        _hasAnyFocusedAppWindow.value = anyFocused
    }
}
