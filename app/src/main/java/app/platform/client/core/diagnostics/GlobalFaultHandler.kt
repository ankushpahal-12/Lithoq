package app.platform.client.core.diagnostics

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

enum class FaultSeverity(val label: String) {
    CRITICAL("Critical"),
    ERROR("Error"),
    WARNING("Warning")
}

enum class FaultSource(val label: String) {
    UNCAUGHT_CRASH("App Crash"),
    COROUTINE("Background Task"),
    BACKGROUND_PREKEY("Prekey Engine"),
    NETWORK_API("Server / API"),
    SECURITY_POLICY("Security Guard"),
    NOTIFICATION_STREAM("Push / SSE")
}

data class CorrelatedFaultRecord(
    val faultId: String,
    val correlationId: String,
    val timestampMs: Long,
    val severity: FaultSeverity,
    val source: FaultSource,
    val title: String,
    val message: String,
    val endpointOrComponent: String? = null,
    val httpStatus: Int? = null,
    val stackPreview: String? = null
)

/**
 * Sovereign Global Exception Handler & Correlated Fault Telemetry Registry.
 *
 * Captures uncaught JVM thread crashes, unhandled coroutine failures, correlated HTTP 5xx
 * / security violations, and background daemon exceptions under deterministic correlation IDs
 * without ever persisting private keys, mnemonics, tokens, or PINs.
 */
object GlobalFaultHandler {

    private const val TAG = "GlobalFaultHandler"
    private const val PREFS_NAME = "lithoq_correlated_faults_prefs"
    private const val KEY_HAS_CRASH = "pending_crash_present"
    private const val KEY_FAULT_ID = "pending_crash_fault_id"
    private const val KEY_CORR_ID = "pending_crash_corr_id"
    private const val KEY_TIMESTAMP = "pending_crash_timestamp"
    private const val KEY_TITLE = "pending_crash_title"
    private const val KEY_MESSAGE = "pending_crash_message"
    private const val KEY_THREAD = "pending_crash_thread"
    private const val KEY_STACK = "pending_crash_stack"
    private const val KEY_FAULT_HISTORY_JSON = "fault_history_json"
    private const val MAX_RING_SIZE = 40
    private const val MAX_ALERT_QUEUE_SIZE = 12
    private const val ALERT_DEDUPE_WINDOW_MS = 60_000L

    private val isInstalled = AtomicBoolean(false)
    private val isHandlingCrash = AtomicBoolean(false)
    private val alertLock = Any()
    private val alertQueue = ArrayDeque<CorrelatedFaultRecord>()
    private val recentAlertTimestamps = ConcurrentHashMap<String, Long>()

    @Volatile
    private var appContext: Context? = null

    private val _faults = MutableStateFlow<List<CorrelatedFaultRecord>>(emptyList())
    val faults: StateFlow<List<CorrelatedFaultRecord>> = _faults.asStateFlow()

    private val _activeAlertFault = MutableStateFlow<CorrelatedFaultRecord?>(null)
    val activeAlertFault: StateFlow<CorrelatedFaultRecord?> = _activeAlertFault.asStateFlow()

    val coroutineExceptionHandler = CoroutineExceptionHandler { context, throwable ->
        if (throwable is CancellationException) return@CoroutineExceptionHandler
        val component = context[kotlinx.coroutines.CoroutineName]?.name ?: "BackgroundCoroutine"
        recordFault(
            source = FaultSource.COROUTINE,
            title = "Unhandled Background Exception",
            message = throwable.message ?: throwable::class.java.simpleName,
            severity = FaultSeverity.ERROR,
            endpointOrComponent = component,
            throwable = throwable,
            surfaceAlert = true
        )
    }

    /**
     * Installs process-wide uncaught exception capture, loads persisted fault history,
     * and replays any fatal crash saved just before the previous process terminated.
     */
    fun install(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        if (!isInstalled.compareAndSet(false, true)) {
            return
        }
        loadPersistedFaultHistory(appCtx)
        replayPendingFatalCrash(appCtx)

        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            if (isHandlingCrash.compareAndSet(false, true)) {
                try {
                    persistFatalCrashSynchronously(appCtx, thread, throwable)
                } catch (_: Throwable) {
                }
            }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    fun generateCorrelationId(): String {
        return UUID.randomUUID().toString()
    }

    fun newFaultRefId(): String {
        return "FLT-" + UUID.randomUUID().toString().replace("-", "").take(8).uppercase(Locale.US)
    }

    fun recordFault(
        source: FaultSource,
        title: String,
        message: String,
        correlationId: String? = null,
        severity: FaultSeverity = FaultSeverity.ERROR,
        endpointOrComponent: String? = null,
        httpStatus: Int? = null,
        throwable: Throwable? = null,
        surfaceAlert: Boolean = false
    ): CorrelatedFaultRecord {
        val cleanCorr = correlationId?.trim()?.takeIf { it.isNotBlank() } ?: newFaultRefId()
        val faultRef = newFaultRefId()
        val cleanTitle = sanitizeSensitiveText(title.trim().ifBlank { source.label }).take(96)
        val cleanMessage = sanitizeSensitiveText(
            message.trim().ifBlank { throwable?.javaClass?.simpleName ?: "Unexpected error" }
        ).take(320)
        val stack = throwable?.let { formatSanitizedStack(it) }
        val now = System.currentTimeMillis()

        val record = CorrelatedFaultRecord(
            faultId = faultRef,
            correlationId = cleanCorr,
            timestampMs = now,
            severity = severity,
            source = source,
            title = cleanTitle,
            message = cleanMessage,
            endpointOrComponent = endpointOrComponent?.trim()?.takeIf { it.isNotBlank() },
            httpStatus = httpStatus,
            stackPreview = stack
        )

        Log.e(
            TAG,
            "[ref=$faultRef corr=$cleanCorr severity=${severity.name} source=${source.name}] " +
                "${endpointOrComponent ?: "-"}: $cleanTitle — $cleanMessage"
        )

        var snapshot: List<CorrelatedFaultRecord> = emptyList()
        _faults.update { current ->
            val updated = (listOf(record) + current).take(MAX_RING_SIZE)
            snapshot = updated
            updated
        }
        appContext?.let { persistFaultHistory(it, snapshot) }

        if (surfaceAlert) {
            enqueueAlertIfNotDeduped(record, now)
        }

        return record
    }

    fun dismissActiveAlert() {
        synchronized(alertLock) {
            _activeAlertFault.value = if (alertQueue.isEmpty()) null else alertQueue.removeFirst()
        }
    }

    fun clearAllFaults() {
        synchronized(alertLock) {
            alertQueue.clear()
            _activeAlertFault.value = null
        }
        _faults.value = emptyList()
        recentAlertTimestamps.clear()
        appContext?.let { ctx ->
            try {
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .remove(KEY_FAULT_HISTORY_JSON)
                    .remove(KEY_HAS_CRASH)
                    .apply()
            } catch (_: Exception) {}
        }
    }

    fun formatTimestamp(epochMs: Long): String {
        return try {
            SimpleDateFormat("MMM dd, HH:mm:ss", Locale.US).format(Date(epochMs))
        } catch (_: Exception) {
            epochMs.toString()
        }
    }

    fun buildCopyableDiagnosticReport(record: CorrelatedFaultRecord): String {
        return buildString {
            appendLine("Lithoq Fault Report")
            appendLine("Fault Ref: ${record.faultId}")
            appendLine("Correlation ID: ${record.correlationId}")
            appendLine("Severity: ${record.severity.label}")
            appendLine("Source: ${record.source.label}")
            appendLine("Timestamp: ${formatTimestamp(record.timestampMs)}")
            record.endpointOrComponent?.let { appendLine("Target: $it") }
            record.httpStatus?.let { appendLine("HTTP Status: $it") }
            appendLine("Title: ${record.title}")
            appendLine("Detail: ${record.message}")
            record.stackPreview?.let {
                appendLine("Trace:")
                appendLine(it)
            }
        }.trim()
    }

    private fun enqueueAlertIfNotDeduped(record: CorrelatedFaultRecord, nowMs: Long) {
        val dedupeKey = "${record.source.name}|${record.title}|${record.httpStatus ?: 0}"
        val lastSurfaced = recentAlertTimestamps[dedupeKey] ?: 0L
        if (record.source != FaultSource.UNCAUGHT_CRASH && (nowMs - lastSurfaced) < ALERT_DEDUPE_WINDOW_MS) {
            return
        }
        recentAlertTimestamps[dedupeKey] = nowMs

        synchronized(alertLock) {
            if (_activeAlertFault.value == null) {
                _activeAlertFault.value = record
            } else if (alertQueue.size < MAX_ALERT_QUEUE_SIZE) {
                alertQueue.addLast(record)
            }
        }
    }

    private fun persistFatalCrashSynchronously(context: Context, thread: Thread, throwable: Throwable) {
        val faultId = newFaultRefId()
        val corrId = generateCorrelationId()
        val title = "Previous Session Crashed (${throwable.javaClass.simpleName})"
        val msg = sanitizeSensitiveText(throwable.message ?: throwable.javaClass.name).take(320)
        val stack = formatSanitizedStack(throwable)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HAS_CRASH, true)
            .putString(KEY_FAULT_ID, faultId)
            .putString(KEY_CORR_ID, corrId)
            .putLong(KEY_TIMESTAMP, System.currentTimeMillis())
            .putString(KEY_TITLE, title)
            .putString(KEY_MESSAGE, msg)
            .putString(KEY_THREAD, thread.name)
            .putString(KEY_STACK, stack)
            .commit()
    }

    private fun replayPendingFatalCrash(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_HAS_CRASH, false)) return

        val faultId = prefs.getString(KEY_FAULT_ID, null) ?: newFaultRefId()
        val corrId = prefs.getString(KEY_CORR_ID, null) ?: faultId
        val timestamp = prefs.getLong(KEY_TIMESTAMP, System.currentTimeMillis())
        val title = prefs.getString(KEY_TITLE, null) ?: "Previous Session Terminated Unexpectedly"
        val message = prefs.getString(KEY_MESSAGE, null) ?: "Uncaught runtime exception"
        val threadName = prefs.getString(KEY_THREAD, null)
        val stack = prefs.getString(KEY_STACK, null)

        prefs.edit()
            .putBoolean(KEY_HAS_CRASH, false)
            .remove(KEY_FAULT_ID)
            .remove(KEY_CORR_ID)
            .remove(KEY_TIMESTAMP)
            .remove(KEY_TITLE)
            .remove(KEY_MESSAGE)
            .remove(KEY_THREAD)
            .remove(KEY_STACK)
            .apply()

        val record = CorrelatedFaultRecord(
            faultId = faultId,
            correlationId = corrId,
            timestampMs = timestamp,
            severity = FaultSeverity.CRITICAL,
            source = FaultSource.UNCAUGHT_CRASH,
            title = title,
            message = message,
            endpointOrComponent = threadName?.let { "Thread: $it" },
            httpStatus = null,
            stackPreview = stack
        )

        var snapshot: List<CorrelatedFaultRecord> = emptyList()
        _faults.update { current ->
            val updated = (listOf(record) + current).take(MAX_RING_SIZE)
            snapshot = updated
            updated
        }
        persistFaultHistory(context, snapshot)
        enqueueAlertIfNotDeduped(record, System.currentTimeMillis())
    }

    private fun persistFaultHistory(context: Context, records: List<CorrelatedFaultRecord>) {
        try {
            val array = JSONArray()
            records.take(MAX_RING_SIZE).forEach { rec ->
                val obj = JSONObject()
                obj.put("faultId", rec.faultId)
                obj.put("correlationId", rec.correlationId)
                obj.put("timestampMs", rec.timestampMs)
                obj.put("severity", rec.severity.name)
                obj.put("source", rec.source.name)
                obj.put("title", rec.title)
                obj.put("message", rec.message)
                rec.endpointOrComponent?.let { obj.put("endpointOrComponent", it) }
                rec.httpStatus?.let { obj.put("httpStatus", it) }
                rec.stackPreview?.let { obj.put("stackPreview", it) }
                array.put(obj)
            }
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_FAULT_HISTORY_JSON, array.toString())
                .apply()
        } catch (_: Exception) {}
    }

    private fun loadPersistedFaultHistory(context: Context) {
        try {
            val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_FAULT_HISTORY_JSON, null)
                ?.takeIf { it.isNotBlank() } ?: return
            val array = JSONArray(raw)
            val restored = ArrayList<CorrelatedFaultRecord>(array.length().coerceAtMost(MAX_RING_SIZE))
            for (i in 0 until array.length().coerceAtMost(MAX_RING_SIZE)) {
                val obj = array.optJSONObject(i) ?: continue
                val sev = try {
                    FaultSeverity.valueOf(obj.optString("severity", FaultSeverity.ERROR.name))
                } catch (_: Exception) {
                    FaultSeverity.ERROR
                }
                val src = try {
                    FaultSource.valueOf(obj.optString("source", FaultSource.NETWORK_API.name))
                } catch (_: Exception) {
                    FaultSource.NETWORK_API
                }
                restored.add(
                    CorrelatedFaultRecord(
                        faultId = obj.optString("faultId").ifBlank { newFaultRefId() },
                        correlationId = obj.optString("correlationId").ifBlank { newFaultRefId() },
                        timestampMs = obj.optLong("timestampMs", System.currentTimeMillis()),
                        severity = sev,
                        source = src,
                        title = obj.optString("title", src.label),
                        message = obj.optString("message", "Recorded fault"),
                        endpointOrComponent = obj.optString("endpointOrComponent").takeIf { it.isNotBlank() },
                        httpStatus = if (obj.has("httpStatus")) obj.optInt("httpStatus") else null,
                        stackPreview = obj.optString("stackPreview").takeIf { it.isNotBlank() }
                    )
                )
            }
            if (restored.isNotEmpty()) {
                _faults.value = restored
            }
        } catch (_: Exception) {}
    }

    private fun formatSanitizedStack(throwable: Throwable): String {
        val lines = throwable.stackTrace.take(6).map { "  at ${it.className}.${it.methodName}(${it.fileName}:${it.lineNumber})" }
        val causeLine = throwable.cause?.let { "Caused by ${it.javaClass.simpleName}: ${sanitizeSensitiveText(it.message ?: "").take(120)}" }
        return (lines + listOfNotNull(causeLine)).joinToString("\n")
    }

    internal fun sanitizeSensitiveText(raw: String): String {
        var sanitized = raw
        sanitized = Regex("(?i)(Bearer|DPoP)\\s+[A-Za-z0-9._~+/-]+=*").replace(sanitized) {
            "${it.groupValues[1]} [REDACTED]"
        }
        sanitized = Regex("\\b[0-9a-fA-F]{48,}\\b").replace(sanitized, "[HEX_REDACTED]")
        sanitized = Regex("(?<![A-Za-z0-9._/-])[A-Za-z0-9+/]{40,}={0,2}(?![A-Za-z0-9._/-])")
            .replace(sanitized, "[B64_REDACTED]")
        sanitized = Regex("(?:\\b[a-z]{3,8}\\b\\s+){17,}\\b[a-z]{3,8}\\b")
            .replace(sanitized, "[MNEMONIC_REDACTED]")
        sanitized = Regex("(?i)(pin|otp|token|mnemonic|privateKey|secret)\\s*[:=]\\s*[^,;\\s}\"]+")
            .replace(sanitized) { "${it.groupValues[1]}=[REDACTED]" }
        return sanitized
    }
}
