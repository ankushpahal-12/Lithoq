package app.platform.client.core.crypto.vault

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.platform.client.core.security.storage.FailClosedEncryptedPrefs
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

enum class BackupStorageTarget(val wireValue: String, val displayLabel: String) {
    GOOGLE_DRIVE_APPDATA("GOOGLE_DRIVE_APPDATA", "Google Drive (App Folder)"),
    LOCAL_FILE("LOCAL_FILE", "Local .lqb3 File"),
    BYO_WEBDAV("BYO_WEBDAV", "BYO WebDAV / Nextcloud"),
    POSTGRES_INLINE("POSTGRES_INLINE", "Legacy Server Storage");

    companion object {
        fun fromWire(value: String?): BackupStorageTarget {
            val clean = value?.trim()?.uppercase()
            return entries.firstOrNull { it.wireValue == clean } ?: GOOGLE_DRIVE_APPDATA
        }
    }
}

/**
 * Hardware-backed encrypted preferences holding backup destination selection, Drive connection/fileId
 * hints, local-only BYO WebDAV credentials, and non-blocking backup attention warnings.
 * WebDAV credentials NEVER leave this encrypted local preference file for identity-service.
 */
object BackupStoragePreferences {

    data class WebDavConfig(
        val serverUrl: String,
        val username: String,
        val appPassword: String
    )

    data class BackupAttentionState(
        val code: String,
        val message: String
    )

    data class BackupScheduleConfig(
        val scheduleOption: String = "DAILY",
        val customIntervalValue: Int = 12,
        val customIntervalUnit: String = "HOURS",
        val wifiOnly: Boolean = true
    )

    data class BackupDateRangeConfig(
        val rangeOption: String = "ALL",
        val sinceDate: String = "2026-09-01",
        val localFromDate: String = "2026-10-01",
        val localToDate: String = ""
    )

    data class DateRangeValidationResult(
        val isValid: Boolean,
        val errorMessage: String? = null,
        val minTimestampMs: Long? = null,
        val maxTimestampMs: Long? = null
    )

    data class CloudNarrowingAssessment(
        val isNarrowing: Boolean,
        val warningMessage: String? = null
    )

    const val CODE_DRIVE_QUOTA_EXCEEDED = "DRIVE_QUOTA_EXCEEDED"
    const val CODE_DRIVE_CONSENT_REQUIRED = "DRIVE_CONSENT_REQUIRED"
    const val CODE_WEBDAV_AUTH_FAILED = "WEBDAV_AUTH_FAILED"
    const val CODE_WEBDAV_QUOTA_EXCEEDED = "WEBDAV_QUOTA_EXCEEDED"

    private const val PREFS_FILE = "lithoq_backup_storage_prefs"
    private const val KEY_SELECTED_TARGET = "selected_target"
    private const val KEY_ACCOUNT_ID = "storage_account_id"
    private const val KEY_DRIVE_FILE_ID = "drive_file_id"
    private const val KEY_DRIVE_BACKUP_VERSION = "drive_backup_version"
    private const val KEY_DRIVE_CONNECTED = "drive_connected"
    private const val KEY_DRIVE_MASKED_EMAIL = "drive_masked_email"
    private const val KEY_SYNC_MASKED_DRIVE_EMAIL = "sync_masked_drive_email"
    private const val KEY_WEBDAV_URL = "webdav_server_url"
    private const val KEY_WEBDAV_USER = "webdav_username"
    private const val KEY_WEBDAV_PASS = "webdav_app_password"
    private const val KEY_WEBDAV_OBJECT_REF = "webdav_last_object_ref"
    private const val KEY_ATTENTION_CODE = "attention_code"
    private const val KEY_ATTENTION_MSG = "attention_message"
    private const val KEY_LAST_SILENT_SYNC_MS = "last_silent_sync_ms"
    private const val KEY_LAST_SILENT_MSG_COUNT = "last_silent_msg_count"
    private const val KEY_SCHEDULE_OPTION = "backup_schedule_option"
    private const val KEY_SCHEDULE_CUSTOM_VALUE = "backup_schedule_custom_value"
    private const val KEY_SCHEDULE_CUSTOM_UNIT = "backup_schedule_custom_unit"
    private const val KEY_SCHEDULE_WIFI_ONLY = "backup_schedule_wifi_only"
    private const val KEY_DATE_RANGE_OPTION = "backup_date_range_option"
    private const val KEY_DATE_SINCE = "backup_date_since"
    private const val KEY_DATE_LOCAL_FROM = "backup_date_local_from"
    private const val KEY_DATE_LOCAL_TO = "backup_date_local_to"
    private const val KEY_LAST_CLOUD_RANGE_OPTION = "last_cloud_range_option"
    private const val KEY_LAST_CLOUD_SINCE_DATE = "last_cloud_since_date"
    private const val KEY_CONFIRMED_NARROW_SIGNATURE = "confirmed_narrow_signature"

    private const val DEFAULT_DAILY_INTERVAL_MS = 24L * 60L * 60L * 1000L
    private val STRICT_ISO_DATE_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ISO_LOCAL_DATE.withResolverStyle(ResolverStyle.STRICT)

    private fun getPrefs(context: Context) = FailClosedEncryptedPrefs.open(context, PREFS_FILE)

    private fun matchesAccount(prefsAccount: String?, accountId: String?): Boolean {
        if (accountId.isNullOrBlank() || prefsAccount.isNullOrBlank()) return true
        return prefsAccount.equals(accountId.trim(), ignoreCase = true)
    }

    fun hasExplicitTargetSelection(context: Context, accountId: String?): Boolean {
        val prefs = getPrefs(context)
        if (!matchesAccount(prefs.getString(KEY_ACCOUNT_ID, null), accountId)) return false
        return !prefs.getString(KEY_SELECTED_TARGET, null).isNullOrBlank()
    }

    fun getSelectedTarget(context: Context, accountId: String?): BackupStorageTarget {
        val prefs = getPrefs(context)
        if (!matchesAccount(prefs.getString(KEY_ACCOUNT_ID, null), accountId)) {
            return BackupStorageTarget.GOOGLE_DRIVE_APPDATA
        }
        return BackupStorageTarget.fromWire(prefs.getString(KEY_SELECTED_TARGET, null))
    }

    fun saveSelectedTarget(context: Context, accountId: String, target: BackupStorageTarget) {
        val effective = if (target == BackupStorageTarget.POSTGRES_INLINE) {
            BackupStorageTarget.GOOGLE_DRIVE_APPDATA
        } else {
            target
        }
        getPrefs(context).edit()
            .putString(KEY_ACCOUNT_ID, accountId.trim().uppercase())
            .putString(KEY_SELECTED_TARGET, effective.wireValue)
            .apply()
    }

    fun markDriveConnected(context: Context, accountId: String, connected: Boolean) {
        val ed = getPrefs(context).edit()
            .putString(KEY_ACCOUNT_ID, accountId.trim().uppercase())
            .putBoolean(KEY_DRIVE_CONNECTED, connected)
        if (!connected) {
            ed.remove(KEY_DRIVE_FILE_ID)
                .remove(KEY_DRIVE_BACKUP_VERSION)
                .remove(KEY_DRIVE_MASKED_EMAIL)
        }
        ed.apply()
    }

    fun saveDriveMaskedEmailHint(context: Context, accountId: String, maskedEmail: String?) {
        val clean = maskedEmail?.trim()?.takeIf { it.isNotEmpty() }
        val ed = getPrefs(context).edit()
            .putString(KEY_ACCOUNT_ID, accountId.trim().uppercase())
        if (clean != null) {
            ed.putString(KEY_DRIVE_MASKED_EMAIL, clean)
        } else {
            ed.remove(KEY_DRIVE_MASKED_EMAIL)
        }
        ed.apply()
    }

    fun getDriveMaskedEmailHint(context: Context, accountId: String?): String? {
        val prefs = getPrefs(context)
        if (!matchesAccount(prefs.getString(KEY_ACCOUNT_ID, null), accountId)) return null
        return prefs.getString(KEY_DRIVE_MASKED_EMAIL, null)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun setSyncMaskedDriveEmailEnabled(context: Context, accountId: String, enabled: Boolean) {
        getPrefs(context).edit()
            .putString(KEY_ACCOUNT_ID, accountId.trim().uppercase())
            .putBoolean(KEY_SYNC_MASKED_DRIVE_EMAIL, enabled)
            .apply()
    }

    fun isSyncMaskedDriveEmailEnabled(context: Context, accountId: String?): Boolean {
        val prefs = getPrefs(context)
        if (!matchesAccount(prefs.getString(KEY_ACCOUNT_ID, null), accountId)) return false
        return prefs.getBoolean(KEY_SYNC_MASKED_DRIVE_EMAIL, false)
    }

    fun isDriveConnected(context: Context, accountId: String?): Boolean {
        val prefs = getPrefs(context)
        if (!matchesAccount(prefs.getString(KEY_ACCOUNT_ID, null), accountId)) return false
        return prefs.getBoolean(KEY_DRIVE_CONNECTED, false)
    }

    fun saveDriveFileRef(context: Context, accountId: String, fileId: String, backupVersion: Long) {
        getPrefs(context).edit()
            .putString(KEY_ACCOUNT_ID, accountId.trim().uppercase())
            .putString(KEY_DRIVE_FILE_ID, fileId.trim())
            .putLong(KEY_DRIVE_BACKUP_VERSION, backupVersion)
            .putBoolean(KEY_DRIVE_CONNECTED, true)
            .apply()
    }

    fun getLastDriveFileRef(context: Context, accountId: String?): String? {
        val prefs = getPrefs(context)
        if (!matchesAccount(prefs.getString(KEY_ACCOUNT_ID, null), accountId)) return null
        return prefs.getString(KEY_DRIVE_FILE_ID, null)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun saveWebDavConfig(context: Context, accountId: String, config: WebDavConfig) {
        getPrefs(context).edit()
            .putString(KEY_ACCOUNT_ID, accountId.trim().uppercase())
            .putString(KEY_WEBDAV_URL, config.serverUrl.trim())
            .putString(KEY_WEBDAV_USER, config.username.trim())
            .putString(KEY_WEBDAV_PASS, config.appPassword)
            .apply()
    }

    fun getWebDavConfig(context: Context, accountId: String?): WebDavConfig? {
        val prefs = getPrefs(context)
        if (!matchesAccount(prefs.getString(KEY_ACCOUNT_ID, null), accountId)) return null
        val url = prefs.getString(KEY_WEBDAV_URL, null)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val user = prefs.getString(KEY_WEBDAV_USER, null)?.trim().orEmpty()
        val pass = prefs.getString(KEY_WEBDAV_PASS, null).orEmpty()
        if (user.isEmpty() || pass.isEmpty()) return null
        return WebDavConfig(serverUrl = url, username = user, appPassword = pass)
    }

    fun clearWebDavConfig(context: Context) {
        getPrefs(context).edit()
            .remove(KEY_WEBDAV_URL)
            .remove(KEY_WEBDAV_USER)
            .remove(KEY_WEBDAV_PASS)
            .remove(KEY_WEBDAV_OBJECT_REF)
            .apply()
    }

    fun saveLastWebDavObjectRef(context: Context, accountId: String, objectRef: String) {
        getPrefs(context).edit()
            .putString(KEY_ACCOUNT_ID, accountId.trim().uppercase())
            .putString(KEY_WEBDAV_OBJECT_REF, objectRef.trim())
            .apply()
    }

    fun getLastWebDavObjectRef(context: Context, accountId: String?): String? {
        val prefs = getPrefs(context)
        if (!matchesAccount(prefs.getString(KEY_ACCOUNT_ID, null), accountId)) return null
        return prefs.getString(KEY_WEBDAV_OBJECT_REF, null)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun saveBackupAttention(context: Context, accountId: String, code: String, message: String) {
        getPrefs(context).edit()
            .putString(KEY_ACCOUNT_ID, accountId.trim().uppercase())
            .putString(KEY_ATTENTION_CODE, code)
            .putString(KEY_ATTENTION_MSG, message)
            .apply()
    }

    fun getBackupAttention(context: Context, accountId: String?): BackupAttentionState? {
        val prefs = getPrefs(context)
        if (!matchesAccount(prefs.getString(KEY_ACCOUNT_ID, null), accountId)) return null
        val code = prefs.getString(KEY_ATTENTION_CODE, null)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val msg = prefs.getString(KEY_ATTENTION_MSG, null)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return BackupAttentionState(code = code, message = msg)
    }

    fun clearBackupAttention(context: Context) {
        getPrefs(context).edit()
            .remove(KEY_ATTENTION_CODE)
            .remove(KEY_ATTENTION_MSG)
            .apply()
    }

    fun recordSilentSyncCompleted(context: Context, accountId: String, messageCount: Int, nowMs: Long = System.currentTimeMillis()) {
        getPrefs(context).edit()
            .putString(KEY_ACCOUNT_ID, accountId.trim().uppercase())
            .putLong(KEY_LAST_SILENT_SYNC_MS, nowMs)
            .putInt(KEY_LAST_SILENT_MSG_COUNT, messageCount)
            .apply()
    }

    fun saveScheduleConfig(
        context: Context,
        accountId: String,
        scheduleOption: String,
        customIntervalValue: Int,
        customIntervalUnit: String,
        wifiOnly: Boolean
    ) {
        val cleanOpt = scheduleOption.trim().uppercase(Locale.ROOT)
            .takeIf { it in setOf("MANUAL", "DAILY", "WEEKLY", "CUSTOM") } ?: "DAILY"
        val cleanUnit = customIntervalUnit.trim().uppercase(Locale.ROOT)
            .takeIf { it in setOf("HOURS", "DAYS") } ?: "HOURS"
        getPrefs(context).edit()
            .putString(KEY_ACCOUNT_ID, accountId.trim().uppercase())
            .putString(KEY_SCHEDULE_OPTION, cleanOpt)
            .putInt(KEY_SCHEDULE_CUSTOM_VALUE, customIntervalValue.coerceIn(1, 365))
            .putString(KEY_SCHEDULE_CUSTOM_UNIT, cleanUnit)
            .putBoolean(KEY_SCHEDULE_WIFI_ONLY, wifiOnly)
            .apply()
    }

    fun getScheduleConfig(context: Context, accountId: String?): BackupScheduleConfig {
        val prefs = getPrefs(context)
        if (!matchesAccount(prefs.getString(KEY_ACCOUNT_ID, null), accountId)) {
            return BackupScheduleConfig()
        }
        return BackupScheduleConfig(
            scheduleOption = prefs.getString(KEY_SCHEDULE_OPTION, "DAILY") ?: "DAILY",
            customIntervalValue = prefs.getInt(KEY_SCHEDULE_CUSTOM_VALUE, 12).coerceIn(1, 365),
            customIntervalUnit = prefs.getString(KEY_SCHEDULE_CUSTOM_UNIT, "HOURS") ?: "HOURS",
            wifiOnly = prefs.getBoolean(KEY_SCHEDULE_WIFI_ONLY, true)
        )
    }

    fun saveDateRangeConfig(
        context: Context,
        accountId: String,
        rangeOption: String,
        sinceDate: String,
        localFromDate: String,
        localToDate: String
    ) {
        val cleanOpt = rangeOption.trim().uppercase(Locale.ROOT)
            .takeIf { it in setOf("ALL", "DAYS_30", "DAYS_90", "SINCE") } ?: "ALL"
        getPrefs(context).edit()
            .putString(KEY_ACCOUNT_ID, accountId.trim().uppercase())
            .putString(KEY_DATE_RANGE_OPTION, cleanOpt)
            .putString(KEY_DATE_SINCE, sinceDate.trim())
            .putString(KEY_DATE_LOCAL_FROM, localFromDate.trim())
            .putString(KEY_DATE_LOCAL_TO, localToDate.trim())
            .apply()
    }

    fun getDateRangeConfig(context: Context, accountId: String?): BackupDateRangeConfig {
        val prefs = getPrefs(context)
        if (!matchesAccount(prefs.getString(KEY_ACCOUNT_ID, null), accountId)) {
            return BackupDateRangeConfig()
        }
        return BackupDateRangeConfig(
            rangeOption = prefs.getString(KEY_DATE_RANGE_OPTION, "ALL") ?: "ALL",
            sinceDate = prefs.getString(KEY_DATE_SINCE, "2026-09-01") ?: "2026-09-01",
            localFromDate = prefs.getString(KEY_DATE_LOCAL_FROM, "2026-10-01") ?: "2026-10-01",
            localToDate = prefs.getString(KEY_DATE_LOCAL_TO, "") ?: ""
        )
    }

    fun scopeSignature(rangeConfig: BackupDateRangeConfig): String {
        val opt = rangeConfig.rangeOption.trim().uppercase(Locale.ROOT)
        return "$opt:${rangeConfig.sinceDate.trim()}"
    }

    fun recordUploadedCloudHistoryScope(
        context: Context,
        accountId: String,
        target: BackupStorageTarget,
        rangeConfig: BackupDateRangeConfig
    ) {
        if (target != BackupStorageTarget.GOOGLE_DRIVE_APPDATA && target != BackupStorageTarget.BYO_WEBDAV) {
            return
        }
        getPrefs(context).edit()
            .putString(KEY_ACCOUNT_ID, accountId.trim().uppercase())
            .putString(KEY_LAST_CLOUD_RANGE_OPTION, rangeConfig.rangeOption.trim().uppercase(Locale.ROOT))
            .putString(KEY_LAST_CLOUD_SINCE_DATE, rangeConfig.sinceDate.trim())
            .apply()
    }

    fun getLastCloudRangeOption(context: Context, accountId: String?): String? {
        val prefs = getPrefs(context)
        if (!matchesAccount(prefs.getString(KEY_ACCOUNT_ID, null), accountId)) return null
        return prefs.getString(KEY_LAST_CLOUD_RANGE_OPTION, null)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun getLastCloudSinceDate(context: Context, accountId: String?): String? {
        val prefs = getPrefs(context)
        if (!matchesAccount(prefs.getString(KEY_ACCOUNT_ID, null), accountId)) return null
        return prefs.getString(KEY_LAST_CLOUD_SINCE_DATE, null)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun confirmCloudNarrowingScope(context: Context, accountId: String, rangeConfig: BackupDateRangeConfig) {
        getPrefs(context).edit()
            .putString(KEY_ACCOUNT_ID, accountId.trim().uppercase())
            .putString(KEY_CONFIRMED_NARROW_SIGNATURE, scopeSignature(rangeConfig))
            .apply()
    }

    fun clearCloudNarrowingConfirmation(context: Context) {
        getPrefs(context).edit().remove(KEY_CONFIRMED_NARROW_SIGNATURE).apply()
    }

    fun isCloudNarrowingConfirmed(context: Context, accountId: String?, rangeConfig: BackupDateRangeConfig): Boolean {
        val prefs = getPrefs(context)
        if (!matchesAccount(prefs.getString(KEY_ACCOUNT_ID, null), accountId)) return false
        val savedSig = prefs.getString(KEY_CONFIRMED_NARROW_SIGNATURE, null) ?: return false
        return savedSig == scopeSignature(rangeConfig)
    }

    fun assessCloudHistoryNarrowing(
        target: BackupStorageTarget,
        hasActiveRemoteBackup: Boolean,
        remoteMessageCount: Int,
        previousCloudRangeOption: String?,
        previousCloudSinceDate: String?,
        candidateConfig: BackupDateRangeConfig,
        estimatedFilteredMessageCount: Int?
    ): CloudNarrowingAssessment {
        if (!hasActiveRemoteBackup ||
            (target != BackupStorageTarget.GOOGLE_DRIVE_APPDATA && target != BackupStorageTarget.BYO_WEBDAV)
        ) {
            return CloudNarrowingAssessment(isNarrowing = false)
        }
        val candOpt = candidateConfig.rangeOption.trim().uppercase(Locale.ROOT)
        if (candOpt == "ALL") {
            return CloudNarrowingAssessment(isNarrowing = false)
        }
        val prevOpt = previousCloudRangeOption?.trim()?.uppercase(Locale.ROOT)
        val strictlyNarrowerScope = when {
            prevOpt == "ALL" -> true
            prevOpt == "DAYS_90" && candOpt == "DAYS_30" -> true
            prevOpt == "SINCE" && candOpt == "SINCE" -> {
                val prevDate = parseIsoLocalDateStrict(previousCloudSinceDate.orEmpty())
                val nextDate = parseIsoLocalDateStrict(candidateConfig.sinceDate)
                prevDate != null && nextDate != null && nextDate.isAfter(prevDate)
            }
            else -> false
        }
        val shrinksRemoteMessageCount = estimatedFilteredMessageCount != null &&
            remoteMessageCount > 0 &&
            estimatedFilteredMessageCount < remoteMessageCount

        if (!strictlyNarrowerScope && !shrinksRemoteMessageCount) {
            return CloudNarrowingAssessment(isNarrowing = false)
        }

        val scopeLabel = when (candOpt) {
            "DAYS_30" -> "Last 30 days"
            "DAYS_90" -> "Last 90 days"
            "SINCE" -> "Since ${candidateConfig.sinceDate.trim().ifBlank { "selected date" }}"
            else -> candOpt
        }
        val destinationName = if (target == BackupStorageTarget.GOOGLE_DRIVE_APPDATA) "Google Drive" else "WebDAV"
        val remoteSummary = if (remoteMessageCount > 0) {
            "currently holds $remoteMessageCount messages"
        } else {
            "currently holds full chat history"
        }
        val localCountSummary = if (estimatedFilteredMessageCount != null && remoteMessageCount > 0) {
            " (only ~$estimatedFilteredMessageCount messages included instead of $remoteMessageCount)"
        } else {
            ""
        }
        return CloudNarrowingAssessment(
            isNarrowing = true,
            warningMessage = "Your $destinationName backup $remoteSummary. Switching to \"$scopeLabel\"$localCountSummary will replace the fuller cloud snapshot and permanently lose older archived messages on your next backup upload."
        )
    }

    fun isoDateToUtcPickerMillis(raw: String): Long? =
        parseIsoLocalDateStrict(raw)?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli()

    fun utcPickerMillisToIsoDate(utcMillis: Long): String =
        Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC).toLocalDate().toString()

    fun validateDateRange(
        rangeConfig: BackupDateRangeConfig,
        target: BackupStorageTarget,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): DateRangeValidationResult {
        return when (val opt = rangeConfig.rangeOption.trim().uppercase(Locale.ROOT)) {
            "ALL" -> DateRangeValidationResult(isValid = true)
            "DAYS_30" -> DateRangeValidationResult(
                isValid = true,
                minTimestampMs = (nowMs - 30L * 24L * 60L * 60L * 1000L).coerceAtLeast(0L),
                maxTimestampMs = null
            )
            "DAYS_90" -> DateRangeValidationResult(
                isValid = true,
                minTimestampMs = (nowMs - 90L * 24L * 60L * 60L * 1000L).coerceAtLeast(0L),
                maxTimestampMs = null
            )
            "SINCE" -> {
                if (target == BackupStorageTarget.LOCAL_FILE) {
                    val fromDate = parseIsoLocalDateStrict(rangeConfig.localFromDate)
                        ?: return DateRangeValidationResult(
                            isValid = false,
                            errorMessage = "Select a valid From date (YYYY-MM-DD) for custom local export."
                        )
                    val cleanTo = rangeConfig.localToDate.trim()
                    val toDate = if (cleanTo.isNotEmpty()) {
                        parseIsoLocalDateStrict(cleanTo) ?: return DateRangeValidationResult(
                            isValid = false,
                            errorMessage = "Select a valid To date (YYYY-MM-DD) for custom local export."
                        )
                    } else {
                        null
                    }
                    if (toDate != null && toDate.isBefore(fromDate)) {
                        return DateRangeValidationResult(
                            isValid = false,
                            errorMessage = "To date must be on or after From date."
                        )
                    }
                    val minMs = fromDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
                    val maxMs = toDate?.plusDays(1L)?.atStartOfDay(zoneId)?.toInstant()?.toEpochMilli()?.minus(1L)
                    DateRangeValidationResult(isValid = true, minTimestampMs = minMs, maxTimestampMs = maxMs)
                } else {
                    val since = parseIsoLocalDateStrict(rangeConfig.sinceDate)
                        ?: return DateRangeValidationResult(
                            isValid = false,
                            errorMessage = "Pick a valid start date (YYYY-MM-DD) for filtered cloud backups."
                        )
                    DateRangeValidationResult(
                        isValid = true,
                        minTimestampMs = since.atStartOfDay(zoneId).toInstant().toEpochMilli(),
                        maxTimestampMs = null
                    )
                }
            }
            else -> DateRangeValidationResult(
                isValid = false,
                errorMessage = "Unsupported date range selection ($opt)."
            )
        }
    }

    fun computeTimestampBounds(
        rangeConfig: BackupDateRangeConfig,
        target: BackupStorageTarget,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Pair<Long?, Long?> {
        val validation = validateDateRange(rangeConfig, target, nowMs, zoneId)
        if (!validation.isValid) {
            throw IllegalArgumentException(validation.errorMessage ?: "Invalid backup date range.")
        }
        return validation.minTimestampMs to validation.maxTimestampMs
    }

    private fun parseIsoLocalDateStrict(raw: String): LocalDate? = runCatching {
        val clean = raw.trim().takeIf { it.isNotEmpty() } ?: return null
        LocalDate.parse(clean, STRICT_ISO_DATE_FORMATTER)
    }.getOrNull()

    fun scheduleIntervalMillis(config: BackupScheduleConfig): Long = when (config.scheduleOption.trim().uppercase(Locale.ROOT)) {
        "MANUAL" -> Long.MAX_VALUE
        "WEEKLY" -> 7L * 24L * 60L * 60L * 1000L
        "CUSTOM" -> {
            val unitMs = if (config.customIntervalUnit.equals("DAYS", ignoreCase = true)) {
                24L * 60L * 60L * 1000L
            } else {
                60L * 60L * 1000L
            }
            config.customIntervalValue.coerceIn(1, 365).toLong() * unitMs
        }
        else -> DEFAULT_DAILY_INTERVAL_MS
    }

    fun isWifiConnected(context: Context): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return@runCatching true
            val network = cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }.getOrDefault(false)
    }

    fun scheduleAutoBackupIntervalMillis(config: BackupScheduleConfig): Long =
        maxOf(15L * 60L * 1000L, scheduleIntervalMillis(config))

    internal fun evaluateCadenceDue(
        scheduleCfg: BackupScheduleConfig,
        lastSyncMs: Long,
        nowMs: Long
    ): Boolean {
        if (scheduleCfg.scheduleOption.equals("MANUAL", ignoreCase = true)) {
            return false
        }
        if (lastSyncMs <= 0L) return true
        val elapsed = (nowMs - lastSyncMs).coerceAtLeast(0L)
        return elapsed >= scheduleIntervalMillis(scheduleCfg)
    }

    fun shouldRunSilentSync(context: Context, accountId: String, currentMessageCount: Int, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (currentMessageCount <= 0) return false
        val target = getSelectedTarget(context, accountId)
        if (target == BackupStorageTarget.LOCAL_FILE || target == BackupStorageTarget.POSTGRES_INLINE) {
            return false
        }
        val scheduleCfg = getScheduleConfig(context, accountId)
        if (scheduleCfg.scheduleOption.equals("MANUAL", ignoreCase = true)) {
            return false
        }
        if (scheduleCfg.wifiOnly && !isWifiConnected(context)) {
            return false
        }
        val prefs = getPrefs(context)
        val isSameAccount = matchesAccount(prefs.getString(KEY_ACCOUNT_ID, null), accountId)
        val lastMs = if (isSameAccount) prefs.getLong(KEY_LAST_SILENT_SYNC_MS, 0L) else 0L
        return evaluateCadenceDue(scheduleCfg, lastMs, nowMs)
    }

    fun clearAll(context: Context) {
        getPrefs(context).edit().clear().apply()
    }
}
