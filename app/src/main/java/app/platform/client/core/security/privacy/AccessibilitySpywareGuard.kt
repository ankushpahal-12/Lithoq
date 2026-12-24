package app.platform.client.core.security.privacy

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityManager

/**
 * Normalized descriptor of an active Android AccessibilityService examined for window scraping.
 */
data class AccessibilityServiceCandidate(
    val id: String,
    val packageName: String,
    val displayLabel: String,
    val isSystemApp: Boolean,
    val canRetrieveWindowContent: Boolean
)

/**
 * Flagged non-system accessibility service capable of reading screen text across apps.
 */
data class SuspiciousAccessibilityService(
    val id: String,
    val packageName: String,
    val displayLabel: String
)

/**
 * Result of auditing active OS Accessibility services.
 */
data class AccessibilityAuditReport(
    val untrustedServices: List<SuspiciousAccessibilityService> = emptyList()
) {
    val hasUntrustedServices: Boolean
        get() = untrustedServices.isNotEmpty()

    val primaryAppLabel: String
        get() = untrustedServices.firstOrNull()?.displayLabel.orEmpty()

    val warningSummary: String?
        get() = when (untrustedServices.size) {
            0 -> null
            1 -> "Non-system screen-reading Accessibility service active: ${untrustedServices.first().displayLabel}"
            else -> "${untrustedServices.size} non-system screen-reading Accessibility services active (${untrustedServices.first().displayLabel})"
        }
}

/**
 * Pure JVM classifier deciding which active Accessibility services pose a screen-scraping risk.
 * System/vendor accessibility tools (such as factory or updated Google TalkBack) stay permitted.
 */
object AccessibilityAuditPolicy {

    fun evaluateServices(candidates: List<AccessibilityServiceCandidate>): AccessibilityAuditReport {
        if (candidates.isEmpty()) return AccessibilityAuditReport()
        val suspicious = candidates
            .asSequence()
            .filter { !it.isSystemApp && it.canRetrieveWindowContent }
            .distinctBy { it.packageName.trim().lowercase() }
            .map { candidate ->
                SuspiciousAccessibilityService(
                    id = candidate.id,
                    packageName = candidate.packageName,
                    displayLabel = candidate.displayLabel.ifBlank { candidate.packageName }
                )
            }
            .toList()
        return AccessibilityAuditReport(untrustedServices = suspicious)
    }
}

/**
 * Runtime OS-level Accessibility spyware detector & live listener.
 *
 * Defends against malicious sideloaded/third-party Accessibility services that read decrypted
 * message bubbles, PIN screens, or view-once media out of the UI Accessibility node tree.
 */
object AccessibilitySpywareGuard {

    fun evaluate(context: Context): AccessibilityAuditReport {
        return try {
            val am = context.applicationContext.getSystemService(Context.ACCESSIBILITY_SERVICE)
                as? AccessibilityManager ?: return AccessibilityAuditReport()
            val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                ?: emptyList()
            if (enabled.isEmpty()) return AccessibilityAuditReport()

            val pm = context.packageManager
            val candidates = enabled.mapNotNull { info ->
                val svcInfo = info.resolveInfo?.serviceInfo
                val appInfo = svcInfo?.applicationInfo
                val pkg = (svcInfo?.packageName ?: info.id.substringBefore('/')).trim()
                if (pkg.isBlank()) return@mapNotNull null

                val resolvedAppInfo = appInfo ?: runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
                val isSystemApp = resolvedAppInfo != null &&
                    (resolvedAppInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
                val label = runCatching {
                    resolvedAppInfo?.let { pm.getApplicationLabel(it).toString() }
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: pkg
                val canReadWindow = (info.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT) != 0

                AccessibilityServiceCandidate(
                    id = info.id,
                    packageName = pkg,
                    displayLabel = label,
                    isSystemApp = isSystemApp,
                    canRetrieveWindowContent = canReadWindow
                )
            }
            AccessibilityAuditPolicy.evaluateServices(candidates)
        } catch (_: Throwable) {
            AccessibilityAuditReport()
        }
    }

    /**
     * Registers live OS listeners for Accessibility service enable/disable transitions and invokes
     * [onAuditChanged] immediately and on every subsequent change.
     */
    fun registerListener(
        context: Context,
        onAuditChanged: (AccessibilityAuditReport) -> Unit
    ): () -> Unit {
        val appContext = context.applicationContext
        val am = appContext.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        onAuditChanged(evaluate(appContext))
        if (am == null) return {}

        val mainHandler = Handler(Looper.getMainLooper())
        val stateListener = AccessibilityManager.AccessibilityStateChangeListener {
            mainHandler.post { onAuditChanged(evaluate(appContext)) }
        }
        val touchListener = AccessibilityManager.TouchExplorationStateChangeListener {
            mainHandler.post { onAuditChanged(evaluate(appContext)) }
        }
        val settingsObserver = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                onAuditChanged(evaluate(appContext))
            }
        }
        am.addAccessibilityStateChangeListener(stateListener)
        am.addTouchExplorationStateChangeListener(touchListener)
        runCatching {
            val enabledServicesUri = Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            appContext.contentResolver.registerContentObserver(enabledServicesUri, false, settingsObserver)
        }
        return {
            runCatching { am.removeAccessibilityStateChangeListener(stateListener) }
            runCatching { am.removeTouchExplorationStateChangeListener(touchListener) }
            runCatching { appContext.contentResolver.unregisterContentObserver(settingsObserver) }
        }
    }

    fun openAccessibilitySettings(context: Context) {
        runCatching {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}
