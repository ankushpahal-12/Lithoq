package app.platform.client.core.security.privacy

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.widget.Toast

/**
 * Pure JVM policy governing Android sensitive clipboard flags (`EXTRA_IS_SENSITIVE`) and
 * auto-wipe validation so decrypted chat text, safety numbers, links, and recovery secrets
 * never overwrite unrelated user clipboard items when the countdown expires.
 */
object ClipboardPrivacyPolicy {
    const val SENSITIVE_EXTRA_KEY = "android.content.extra.IS_SENSITIVE"
    const val DEFAULT_CHAT_WIPE_DELAY_MS = 45_000L
    const val RECOVERY_SECRET_WIPE_DELAY_MS = 30_000L
    const val DIAGNOSTICS_WIPE_DELAY_MS = 120_000L

    fun shouldWipeClipboardAfterTimeout(
        expectedSecretText: String,
        currentClipboardText: String?
    ): Boolean {
        if (expectedSecretText.isBlank()) return false
        return currentClipboardText == expectedSecretText
    }

    fun isWipeDeadlineElapsed(
        nowElapsedMs: Long,
        deadlineElapsedMs: Long
    ): Boolean = deadlineElapsedMs > 0L && nowElapsedMs >= deadlineElapsedMs

    fun buildAutoClearToastMessage(baseMessage: String?, autoWipeDelayMs: Long): String? {
        val clean = baseMessage?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (autoWipeDelayMs <= 0L) return clean
        if (clean.contains("auto-clear", ignoreCase = true)) return clean
        val seconds = ((autoWipeDelayMs + 999L) / 1000L).coerceAtLeast(1L)
        return "$clean • Auto-clears in ${seconds}s"
    }
}

/**
 * Centralized Android system clipboard helper enforcing `ClipDescription.EXTRA_IS_SENSITIVE`
 * (concealing Android 13+ floating preview overlays and suppressing OEM keyboard clipboard caching)
 * plus process-scoped main-Looper auto-wipe timers that survive navigation/sheet dismissal.
 */
object SovereignClipboardManager {

    private val wipeLock = Any()
    private val wipeHandler = Handler(Looper.getMainLooper())
    private var pendingWipeRunnable: Runnable? = null
    private var wipeGeneration = 0L
    private var trackedSecret: String? = null
    private var wipeDeadlineElapsedMs = 0L
    private var pendingDeferredWipe = false

    fun copySensitiveText(
        context: Context,
        label: String,
        text: String,
        toastMessage: String? = null,
        autoWipeDelayMs: Long = ClipboardPrivacyPolicy.DEFAULT_CHAT_WIPE_DELAY_MS
    ): Boolean {
        if (text.isBlank()) return false
        val appContext = context.applicationContext
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return false

        val sensitiveExtraKey = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ClipDescription.EXTRA_IS_SENSITIVE
        } else {
            ClipboardPrivacyPolicy.SENSITIVE_EXTRA_KEY
        }

        val clip = ClipData.newPlainText(label, text).apply {
            description.extras = PersistableBundle().apply {
                putBoolean(sensitiveExtraKey, true)
            }
        }

        return try {
            clipboard.setPrimaryClip(clip)
            scheduleAutoWipe(appContext, clipboard, text, autoWipeDelayMs)
            ClipboardPrivacyPolicy.buildAutoClearToastMessage(toastMessage, autoWipeDelayMs)?.let { msg ->
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun readPlainText(context: Context): String? {
        return runCatching {
            val clipboard = context.applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
        }.getOrNull()
    }

    /**
     * Immediately flushes any expired Lithoq-owned clipboard item when window focus returns
     * (handles Android 10+ background clipboard read denials while the user pasted elsewhere).
     */
    fun flushExpiredClipboardIfFocused(context: Context) {
        val secretToWipe: String
        val appContext = context.applicationContext
        val nowElapsed = SystemClock.elapsedRealtime()
        synchronized(wipeLock) {
            val activeSecret = trackedSecret ?: return
            val expired = pendingDeferredWipe ||
                ClipboardPrivacyPolicy.isWipeDeadlineElapsed(nowElapsed, wipeDeadlineElapsedMs)
            if (!expired) return
            pendingDeferredWipe = false
            pendingWipeRunnable?.let { wipeHandler.removeCallbacks(it) }
            pendingWipeRunnable = null
            wipeGeneration += 1L
            secretToWipe = activeSecret
        }
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return
        clearIfMatches(appContext, clipboard, secretToWipe)
    }

    /**
     * Immediately purges any Lithoq-owned clipboard secret during Duress/Panic wipes.
     */
    fun wipeOwnedClipboardNow(context: Context) {
        val appContext = context.applicationContext
        val secretToWipe: String?
        synchronized(wipeLock) {
            pendingWipeRunnable?.let { wipeHandler.removeCallbacks(it) }
            pendingWipeRunnable = null
            wipeGeneration += 1L
            secretToWipe = trackedSecret
            trackedSecret = null
            wipeDeadlineElapsedMs = 0L
            pendingDeferredWipe = false
        }
        if (secretToWipe == null) return
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return
        val primary = runCatching { clipboard.primaryClip }.getOrNull()
        val currentText = primary?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
        if (primary == null || ClipboardPrivacyPolicy.shouldWipeClipboardAfterTimeout(secretToWipe, currentText)) {
            if (!clearPrimaryClipSafely(clipboard)) {
                wipeHandler.post { clearPrimaryClipSafely(clipboard) }
            }
        }
    }

    private fun clearPrimaryClipSafely(clipboard: ClipboardManager): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                clipboard.clearPrimaryClip()
            } else {
                clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
            true
        }.getOrDefault(false)
    }

    private fun scheduleAutoWipe(
        appContext: Context,
        clipboard: ClipboardManager,
        expectedText: String,
        autoWipeDelayMs: Long
    ) {
        if (autoWipeDelayMs <= 0L) return
        val scheduledGeneration: Long
        val wipeTask: Runnable
        synchronized(wipeLock) {
            pendingWipeRunnable?.let { wipeHandler.removeCallbacks(it) }
            wipeGeneration += 1L
            scheduledGeneration = wipeGeneration
            trackedSecret = expectedText
            wipeDeadlineElapsedMs = SystemClock.elapsedRealtime() + autoWipeDelayMs
            pendingDeferredWipe = false
            wipeTask = Runnable {
                synchronized(wipeLock) {
                    if (scheduledGeneration != wipeGeneration) return@Runnable
                    pendingWipeRunnable = null
                }
                clearIfMatches(appContext, clipboard, expectedText)
            }
            pendingWipeRunnable = wipeTask
            wipeHandler.postDelayed(wipeTask, autoWipeDelayMs)
        }
    }

    private fun clearIfMatches(
        appContext: Context,
        clipboard: ClipboardManager,
        expectedText: String
    ) {
        val cm = runCatching {
            appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        }.getOrNull() ?: clipboard

        val primaryClip = runCatching { cm.primaryClip }.getOrNull()
        if (primaryClip == null) {
            // Android 10+ denies background primaryClip reads; retain pending expiry for focus return
            synchronized(wipeLock) {
                if (trackedSecret == expectedText) {
                    pendingDeferredWipe = true
                }
            }
            return
        }

        val currentText = primaryClip.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
        if (ClipboardPrivacyPolicy.shouldWipeClipboardAfterTimeout(expectedText, currentText)) {
            clearPrimaryClipSafely(cm)
        }
        synchronized(wipeLock) {
            if (trackedSecret == expectedText) {
                trackedSecret = null
                wipeDeadlineElapsedMs = 0L
                pendingDeferredWipe = false
            }
        }
    }
}
