package app.platform.client.core.call.service

import android.content.Context
import android.content.SharedPreferences
import app.platform.client.core.security.storage.FailClosedEncryptedPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persistent Call Privacy, IP-Blinding, CBR Audio & Option A Blind Call Token preferences.
 */
data class CallPrivacyPreferences(
    val relayOnlyIpPrivacy: Boolean = true,
    val useCbrOpus: Boolean = true,
    val preferBlindCallTokens: Boolean = true,
    val requireBlindCallTokensStrictly: Boolean = false,
    val ownCallWakeupToken: String? = null,
    val lastCallTokenBroadcastEpochMs: Long = 0L,
    val lastCallTokenBroadcastPeerCount: Int = 0
) {
    val allowDirectP2PForVerifiedContact: Boolean get() = !relayOnlyIpPrivacy
}

object CallPrivacyPreferencesManager {

    private const val PREFS_FILE = "lithoq_call_privacy_prefs"
    private const val KEY_RELAY_ONLY = "relay_only_ip_privacy"
    private const val KEY_CBR_OPUS = "use_cbr_opus"
    private const val KEY_PREFER_BLIND_TOKENS = "prefer_blind_call_tokens"
    private const val KEY_STRICT_BLIND_ONLY = "require_blind_call_tokens_strictly"
    private const val KEY_OWN_WAKEUP_TOKEN = "own_call_wakeup_token"
    private const val KEY_LAST_BROADCAST_TS = "last_call_token_broadcast_epoch_ms"
    private const val KEY_LAST_BROADCAST_PEERS = "last_call_token_broadcast_peer_count"

    private val lock = Any()

    @Volatile
    private var cachedPrefs: SharedPreferences? = null

    @Volatile
    private var loaded = false

    private val _preferencesFlow = MutableStateFlow(CallPrivacyPreferences())
    val preferencesFlow: StateFlow<CallPrivacyPreferences> = _preferencesFlow.asStateFlow()

    private fun getSharedPrefs(context: Context): SharedPreferences {
        cachedPrefs?.let { return it }
        return synchronized(lock) {
            cachedPrefs ?: FailClosedEncryptedPrefs.open(context.applicationContext, PREFS_FILE)
                .also { cachedPrefs = it }
        }
    }

    fun getPreferences(context: Context): CallPrivacyPreferences {
        if (loaded) return _preferencesFlow.value
        return synchronized(lock) {
            if (loaded) return _preferencesFlow.value
            val prefs = getSharedPrefs(context)
            val snapshot = CallPrivacyPreferences(
                relayOnlyIpPrivacy = prefs.getBoolean(KEY_RELAY_ONLY, true),
                useCbrOpus = prefs.getBoolean(KEY_CBR_OPUS, true),
                preferBlindCallTokens = prefs.getBoolean(KEY_PREFER_BLIND_TOKENS, true),
                requireBlindCallTokensStrictly = prefs.getBoolean(KEY_STRICT_BLIND_ONLY, false),
                ownCallWakeupToken = prefs.getString(KEY_OWN_WAKEUP_TOKEN, null),
                lastCallTokenBroadcastEpochMs = prefs.getLong(KEY_LAST_BROADCAST_TS, 0L),
                lastCallTokenBroadcastPeerCount = prefs.getInt(KEY_LAST_BROADCAST_PEERS, 0)
            )
            loaded = true
            _preferencesFlow.value = snapshot
            snapshot
        }
    }

    fun observePreferences(context: Context): StateFlow<CallPrivacyPreferences> {
        getPreferences(context)
        return preferencesFlow
    }

    fun setRelayOnlyIpPrivacy(context: Context, enabled: Boolean): CallPrivacyPreferences {
        return update(context) { it.copy(relayOnlyIpPrivacy = enabled) }
    }

    fun setUseCbrOpus(context: Context, enabled: Boolean): CallPrivacyPreferences {
        return update(context) { it.copy(useCbrOpus = enabled) }
    }

    fun setPreferBlindCallTokens(context: Context, enabled: Boolean): CallPrivacyPreferences {
        return update(context) {
            it.copy(
                preferBlindCallTokens = enabled,
                requireBlindCallTokensStrictly = if (enabled) it.requireBlindCallTokensStrictly else false
            )
        }
    }

    fun setRequireBlindCallTokensStrictly(context: Context, strict: Boolean): CallPrivacyPreferences {
        return update(context) {
            it.copy(
                preferBlindCallTokens = if (strict) true else it.preferBlindCallTokens,
                requireBlindCallTokensStrictly = strict
            )
        }
    }

    fun recordOwnCallWakeupToken(context: Context, wakeupToken: String?): CallPrivacyPreferences {
        val clean = wakeupToken?.trim()?.takeIf { it.isNotBlank() }
        return update(context) {
            val rotated = it.ownCallWakeupToken != clean
            it.copy(
                ownCallWakeupToken = clean,
                lastCallTokenBroadcastEpochMs = if (rotated) 0L else it.lastCallTokenBroadcastEpochMs
            )
        }
    }

    fun recordCallTokenBroadcast(
        context: Context,
        token: String,
        peerCount: Int,
        timestampMs: Long = System.currentTimeMillis()
    ): CallPrivacyPreferences {
        return update(context) {
            it.copy(
                ownCallWakeupToken = token,
                lastCallTokenBroadcastEpochMs = timestampMs,
                lastCallTokenBroadcastPeerCount = peerCount.coerceAtLeast(0)
            )
        }
    }

    fun clearSessionTokenState(context: Context) {
        update(context) {
            it.copy(
                ownCallWakeupToken = null,
                lastCallTokenBroadcastEpochMs = 0L,
                lastCallTokenBroadcastPeerCount = 0
            )
        }
    }

    private fun update(
        context: Context,
        transform: (CallPrivacyPreferences) -> CallPrivacyPreferences
    ): CallPrivacyPreferences {
        return synchronized(lock) {
            val base = getPreferences(context)
            val updated = transform(base)
            persist(context, updated)
            _preferencesFlow.value = updated
            updated
        }
    }

    private fun persist(context: Context, value: CallPrivacyPreferences) {
        try {
            val editor = getSharedPrefs(context).edit() ?: return
            editor.putBoolean(KEY_RELAY_ONLY, value.relayOnlyIpPrivacy)
            editor.putBoolean(KEY_CBR_OPUS, value.useCbrOpus)
            editor.putBoolean(KEY_PREFER_BLIND_TOKENS, value.preferBlindCallTokens)
            editor.putBoolean(KEY_STRICT_BLIND_ONLY, value.requireBlindCallTokensStrictly)
            if (value.ownCallWakeupToken.isNullOrBlank()) {
                editor.remove(KEY_OWN_WAKEUP_TOKEN)
            } else {
                editor.putString(KEY_OWN_WAKEUP_TOKEN, value.ownCallWakeupToken)
            }
            editor.putLong(KEY_LAST_BROADCAST_TS, value.lastCallTokenBroadcastEpochMs)
            editor.putInt(KEY_LAST_BROADCAST_PEERS, value.lastCallTokenBroadcastPeerCount)
            editor.apply()
        } catch (_: Exception) {
        }
    }
}
