package app.platform.client.core.call.service

import android.content.Context
import android.content.SharedPreferences
import app.platform.client.core.security.storage.FailClosedEncryptedPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom
import java.util.Base64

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
    val lastCallTokenBroadcastPeerCount: Int = 0,
    val ownPqCallPushKeyB64: String? = null,
    val previousOwnPqCallPushKeyB64: String? = null,
    val lastCallTokenBroadcastVersion: Int = 0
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
    private const val KEY_OWN_PQ_PUSH_KEY = "own_pq_call_push_key_b64"
    private const val KEY_PREV_OWN_PQ_PUSH_KEY = "prev_own_pq_call_push_key_b64"
    private const val KEY_LAST_BROADCAST_VERSION = "last_call_token_broadcast_version"
    private const val KEY_PINNED_V2_GROUP_HOSTS = "pinned_v2_group_invite_hosts"
    private val csprng = SecureRandom()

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
                lastCallTokenBroadcastPeerCount = prefs.getInt(KEY_LAST_BROADCAST_PEERS, 0),
                ownPqCallPushKeyB64 = prefs.getString(KEY_OWN_PQ_PUSH_KEY, null),
                previousOwnPqCallPushKeyB64 = prefs.getString(KEY_PREV_OWN_PQ_PUSH_KEY, null),
                lastCallTokenBroadcastVersion = prefs.getInt(KEY_LAST_BROADCAST_VERSION, 0)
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
        timestampMs: Long = System.currentTimeMillis(),
        broadcastVersion: Int = 2
    ): CallPrivacyPreferences {
        return update(context) {
            it.copy(
                ownCallWakeupToken = token,
                lastCallTokenBroadcastEpochMs = timestampMs,
                lastCallTokenBroadcastPeerCount = peerCount.coerceAtLeast(0),
                lastCallTokenBroadcastVersion = broadcastVersion
            )
        }
    }

    fun isPeerV2GroupHostPinned(context: Context, hostAccountId: String): Boolean {
        val normalized = hostAccountId.trim().uppercase()
        if (normalized.isEmpty()) return false
        return synchronized(lock) {
            val existing = getSharedPrefs(context).getStringSet(KEY_PINNED_V2_GROUP_HOSTS, emptySet()).orEmpty()
            normalized in existing
        }
    }

    fun markPeerV2GroupHostPinned(context: Context, hostAccountId: String) {
        val normalized = hostAccountId.trim().uppercase()
        if (normalized.isEmpty()) return
        synchronized(lock) {
            val prefs = getSharedPrefs(context)
            val updated = LinkedHashSet(prefs.getStringSet(KEY_PINNED_V2_GROUP_HOSTS, emptySet()).orEmpty())
            if (updated.add(normalized)) {
                prefs.edit().putStringSet(KEY_PINNED_V2_GROUP_HOSTS, updated).apply()
            }
        }
    }

    fun getOrCreateOwnPqCallPushKey(context: Context): ByteArray {
        val currentB64 = getPreferences(context).ownPqCallPushKeyB64
        val decoded = currentB64?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
            ?.takeIf { it.size == 32 }
        if (decoded != null) return decoded

        val generated = ByteArray(32).also { csprng.nextBytes(it) }
        val encoded = Base64.getEncoder().encodeToString(generated)
        update(context) {
            if (!it.ownPqCallPushKeyB64.isNullOrBlank()) it
            else it.copy(ownPqCallPushKeyB64 = encoded)
        }
        val finalB64 = getPreferences(context).ownPqCallPushKeyB64 ?: encoded
        return runCatching { Base64.getDecoder().decode(finalB64) }
            .getOrNull()
            ?.takeIf { it.size == 32 }
            ?: generated
    }

    fun getOwnPqCallPushMasterKeys(context: Context): List<ByteArray> {
        val primary = getOrCreateOwnPqCallPushKey(context)
        val prevB64 = getPreferences(context).previousOwnPqCallPushKeyB64
        val prev = prevB64?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
            ?.takeIf { it.size == 32 && !it.contentEquals(primary) }
        return if (prev != null) listOf(primary, prev) else listOf(primary)
    }

    fun rotateOwnPqCallPushKey(context: Context): ByteArray {
        val nextKey = ByteArray(32).also { csprng.nextBytes(it) }
        val nextB64 = Base64.getEncoder().encodeToString(nextKey)
        update(context) {
            it.copy(
                previousOwnPqCallPushKeyB64 = it.ownPqCallPushKeyB64 ?: it.previousOwnPqCallPushKeyB64,
                ownPqCallPushKeyB64 = nextB64,
                lastCallTokenBroadcastEpochMs = 0L
            )
        }
        return nextKey
    }

    fun clearSessionTokenState(context: Context) {
        update(context) {
            it.copy(
                ownCallWakeupToken = null,
                lastCallTokenBroadcastEpochMs = 0L,
                lastCallTokenBroadcastPeerCount = 0,
                ownPqCallPushKeyB64 = null,
                previousOwnPqCallPushKeyB64 = null,
                lastCallTokenBroadcastVersion = 0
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
            editor.putInt(KEY_LAST_BROADCAST_VERSION, value.lastCallTokenBroadcastVersion)
            if (value.ownPqCallPushKeyB64.isNullOrBlank()) {
                editor.remove(KEY_OWN_PQ_PUSH_KEY)
            } else {
                editor.putString(KEY_OWN_PQ_PUSH_KEY, value.ownPqCallPushKeyB64)
            }
            if (value.previousOwnPqCallPushKeyB64.isNullOrBlank()) {
                editor.remove(KEY_PREV_OWN_PQ_PUSH_KEY)
            } else {
                editor.putString(KEY_PREV_OWN_PQ_PUSH_KEY, value.previousOwnPqCallPushKeyB64)
            }
            editor.apply()
        } catch (_: Exception) {
        }
    }
}
