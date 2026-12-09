package app.platform.client.repository

import android.content.Context
import android.content.SharedPreferences
import app.platform.client.core.call.service.CallCoordinator
import app.platform.client.core.call.service.CallDirection
import app.platform.client.core.call.service.CallHistorySink
import app.platform.client.core.call.service.CompletedCallSummary
import app.platform.client.core.database.dao.CallLogDao
import app.platform.client.core.database.dao.CallLogEntity
import app.platform.client.core.database.dao.CallLogPeerSummary
import app.platform.client.core.database.dao.ConversationDao
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.security.storage.FailClosedEncryptedPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class CallDayGroup(
    val dayLabel: String,
    val entries: List<CallLogEntity>
)

/**
 * Local SQLCipher Call History Repository.
 *
 * Security & UX guarantees:
 * - Zero cloud/server call-log persistence: `:8084` holds call state in RAM for <= 60s only.
 * - All local records reside exclusively inside hardware-key-sealed SQLCipher (`call_logs` v11+)
 *   and are instantaneously destroyed by `SuicideWiper` on panic/revocation.
 * - Honors Zero-History privacy toggle backed by `FailClosedEncryptedPrefs`; when disabled, no
 *   call records are persisted on device.
 */
class CallHistoryRepository private constructor(context: Context) : CallHistorySink {

    companion object {
        private const val PREFS_FILE = "lithoq_call_history_prefs"
        private const val KEY_LOCAL_HISTORY_ENABLED = "local_call_history_enabled"

        @Volatile
        private var instance: CallHistoryRepository? = null

        fun getInstance(context: Context): CallHistoryRepository {
            return instance ?: synchronized(this) {
                instance ?: CallHistoryRepository(context.applicationContext).also { instance = it }
            }
        }

        fun normalizePeerKey(
            peerAccountId: String?,
            peerDisplayName: String,
            fallbackCallId: String
        ): String {
            val acc = peerAccountId?.trim()?.takeIf { it.isNotEmpty() }
            if (acc != null) return "acct:$acc"
            val name = peerDisplayName.trim().lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }
            if (name != null) return "name:$name"
            return "call:$fallbackCallId"
        }

        fun formatDurationCompact(durationSeconds: Long): String {
            if (durationSeconds <= 0L) return "—"
            val hours = durationSeconds / 3600L
            val minutes = (durationSeconds % 3600L) / 60L
            val seconds = durationSeconds % 60L
            return when {
                hours > 0L -> "${hours}h ${minutes}m"
                minutes > 0L -> "${minutes}m ${seconds}s"
                else -> "${seconds}s"
            }
        }

        fun formatDayHeader(epochMs: Long): String {
            val fmt = SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.getDefault())
            return fmt.format(Date(epochMs))
        }

        fun formatSummaryTimestamp(epochMs: Long): String {
            val now = Calendar.getInstance()
            val target = Calendar.getInstance().apply { timeInMillis = epochMs }
            val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(epochMs))

            val sameYear = now.get(Calendar.YEAR) == target.get(Calendar.YEAR)
            val todayDay = now.get(Calendar.DAY_OF_YEAR)
            val targetDay = target.get(Calendar.DAY_OF_YEAR)

            return when {
                sameYear && todayDay == targetDay -> "Today, $timeStr"
                sameYear && todayDay - 1 == targetDay -> "Yesterday, $timeStr"
                sameYear && (todayDay - targetDay in 2..6) -> {
                    val dayName = SimpleDateFormat("EEEE", Locale.getDefault()).format(Date(epochMs))
                    "$dayName, $timeStr"
                }
                else -> {
                    val dateStr = SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(epochMs))
                    "$dateStr, $timeStr"
                }
            }
        }

        fun formatTimeRange(entry: CallLogEntity): String {
            val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())
            val startStr = timeFmt.format(Date(entry.startedAtEpochMs))
            if (entry.connectedAtEpochMs == null || entry.durationSeconds <= 0L) {
                return startStr
            }
            val endStr = timeFmt.format(Date(entry.endedAtEpochMs))
            return "$startStr – $endStr"
        }

        fun describeKind(entry: CallLogEntity): String {
            val media = if (entry.isVideo) "video" else "voice"
            return when {
                entry.direction.equals("INCOMING", ignoreCase = true) && entry.isMissedOrUnanswered ->
                    "Missed $media call"
                entry.direction.equals("INCOMING", ignoreCase = true) ->
                    "Incoming $media call"
                else ->
                    "Outgoing $media call"
            }
        }

        fun describeOutcome(entry: CallLogEntity): String {
            return when (entry.outcome.uppercase(Locale.ROOT)) {
                "COMPLETED" -> "Answered"
                "MISSED" -> "Missed"
                "NO_ANSWER" -> "No answer"
                "DECLINED" -> "Declined"
                "CANCELLED" -> "Cancelled"
                "ANSWERED_ELSEWHERE" -> "Answered on another device"
                "SECURITY_TERMINATED" -> "Ended by security lock"
                "FAILED" -> "Failed"
                else -> entry.outcome.lowercase(Locale.ROOT).replaceFirstChar { it.uppercase() }
            }
        }
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val prefsLock = Any()

    @Volatile
    private var cachedPrefs: SharedPreferences? = null

    private val _localHistoryEnabled = MutableStateFlow(true)
    val localHistoryEnabled: StateFlow<Boolean> = _localHistoryEnabled.asStateFlow()

    private val _peerSummaries = MutableStateFlow<List<CallLogPeerSummary>>(emptyList())
    val peerSummaries: StateFlow<List<CallLogPeerSummary>> = _peerSummaries.asStateFlow()

    private val _historyVersion = MutableStateFlow(0L)
    val historyVersion: StateFlow<Long> = _historyVersion.asStateFlow()

    fun bindToCoordinator() {
        CallCoordinator.getInstance(appContext).registerHistorySink(this)
    }

    suspend fun syncPreferenceState(): Boolean = withContext(Dispatchers.IO) {
        val enabled = readHistoryEnabledFlag()
        _localHistoryEnabled.value = enabled
        enabled
    }

    fun isLocalHistoryEnabled(): Boolean {
        val enabled = readHistoryEnabledFlag()
        _localHistoryEnabled.value = enabled
        return enabled
    }

    suspend fun setLocalHistoryEnabled(
        enabled: Boolean,
        clearExistingWhenDisabled: Boolean = false
    ) = withContext(Dispatchers.IO) {
        synchronized(prefsLock) {
            getEncryptedPrefs().edit().putBoolean(KEY_LOCAL_HISTORY_ENABLED, enabled).apply()
        }
        _localHistoryEnabled.value = enabled
        if (!enabled && clearExistingWhenDisabled) {
            clearAllHistory()
        } else {
            refreshPeerSummaries()
        }
    }

    override fun onCallCompleted(summary: CompletedCallSummary) {
        scope.launch {
            if (!isLocalHistoryEnabled()) return@launch
            try {
                val db = LithoqDatabase.getInstance(appContext).openWritableDatabase(appContext)
                var resolvedName = summary.peerDisplayName.trim().ifBlank { "Lithoq Call" }
                var resolvedUsername: String? = null

                if (!summary.peerAccountId.isNullOrBlank()) {
                    val convo = runCatching {
                        ConversationDao(db).getAllConversations()
                            .firstOrNull { it.peerAccountId == summary.peerAccountId }
                    }.getOrNull()
                    if (convo != null) {
                        if (resolvedName == "Lithoq Call" && convo.peerDisplayName.isNotBlank()) {
                            resolvedName = convo.peerDisplayName
                        }
                        resolvedUsername = convo.peerUsername.takeIf { it.isNotBlank() }
                    }
                }

                val entity = CallLogEntity(
                    callId = summary.callId,
                    peerKey = normalizePeerKey(summary.peerAccountId, resolvedName, summary.callId),
                    peerAccountId = summary.peerAccountId,
                    peerDisplayName = resolvedName,
                    peerUsername = resolvedUsername,
                    direction = if (summary.direction == CallDirection.INCOMING) "INCOMING" else "OUTGOING",
                    isVideo = summary.isVideo,
                    outcome = summary.outcome,
                    startedAtEpochMs = summary.startedAtEpochMs,
                    connectedAtEpochMs = summary.connectedAtEpochMs,
                    endedAtEpochMs = summary.endedAtEpochMs,
                    durationSeconds = summary.durationSeconds
                )
                CallLogDao(db).insertOrUpdate(entity)
                _historyVersion.value = _historyVersion.value + 1L
                refreshPeerSummariesLocked(db)
            } catch (_: Exception) {
                // Locked database or transient crypto error: fail safely without crashing coordinator.
            }
        }
    }

    suspend fun refreshPeerSummaries(): List<CallLogPeerSummary> = withContext(Dispatchers.IO) {
        if (!isLocalHistoryEnabled()) {
            _peerSummaries.value = emptyList()
            return@withContext emptyList()
        }
        try {
            val db = LithoqDatabase.getInstance(appContext).openWritableDatabase(appContext)
            refreshPeerSummariesLocked(db)
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun loadCompleteHistoryForPeer(peerKey: String): List<CallDayGroup> = withContext(Dispatchers.IO) {
        if (!isLocalHistoryEnabled() || peerKey.isBlank()) {
            return@withContext emptyList()
        }
        try {
            val db = LithoqDatabase.getInstance(appContext).openWritableDatabase(appContext)
            val entries = CallLogDao(db).getCallsForPeer(peerKey)
            groupEntriesByDay(entries)
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun deleteCall(callId: String) = withContext(Dispatchers.IO) {
        if (callId.isBlank()) return@withContext
        try {
            val db = LithoqDatabase.getInstance(appContext).openWritableDatabase(appContext)
            CallLogDao(db).deleteCall(callId)
            _historyVersion.value = _historyVersion.value + 1L
            refreshPeerSummariesLocked(db)
        } catch (_: Exception) {
        }
    }

    suspend fun deletePeerHistory(peerKey: String) = withContext(Dispatchers.IO) {
        if (peerKey.isBlank()) return@withContext
        try {
            val db = LithoqDatabase.getInstance(appContext).openWritableDatabase(appContext)
            CallLogDao(db).deletePeerHistory(peerKey)
            _historyVersion.value = _historyVersion.value + 1L
            refreshPeerSummariesLocked(db)
        } catch (_: Exception) {
        }
    }

    suspend fun clearAllHistory() = withContext(Dispatchers.IO) {
        try {
            val db = LithoqDatabase.getInstance(appContext).openWritableDatabase(appContext)
            CallLogDao(db).clearAll()
            _historyVersion.value = _historyVersion.value + 1L
            _peerSummaries.value = emptyList()
        } catch (_: Exception) {
            _peerSummaries.value = emptyList()
        }
    }

    fun groupEntriesByDay(entries: List<CallLogEntity>): List<CallDayGroup> {
        if (entries.isEmpty()) return emptyList()
        val grouped = LinkedHashMap<String, MutableList<CallLogEntity>>()
        for (entry in entries.sortedByDescending { it.startedAtEpochMs }) {
            val dayLabel = formatDayHeader(entry.startedAtEpochMs)
            grouped.getOrPut(dayLabel) { mutableListOf() }.add(entry)
        }
        return grouped.map { (day, list) -> CallDayGroup(dayLabel = day, entries = list) }
    }

    private fun refreshPeerSummariesLocked(db: net.zetetic.database.sqlcipher.SQLiteDatabase): List<CallLogPeerSummary> {
        val list = if (readHistoryEnabledFlag()) CallLogDao(db).getPeerSummaries() else emptyList()
        _peerSummaries.value = list
        return list
    }

    private fun readHistoryEnabledFlag(): Boolean {
        return synchronized(prefsLock) {
            runCatching { getEncryptedPrefs().getBoolean(KEY_LOCAL_HISTORY_ENABLED, true) }
                .getOrDefault(true)
        }
    }

    private fun getEncryptedPrefs(): SharedPreferences {
        cachedPrefs?.let { return it }
        return synchronized(prefsLock) {
            cachedPrefs ?: FailClosedEncryptedPrefs.open(appContext, PREFS_FILE).also { cachedPrefs = it }
        }
    }
}
