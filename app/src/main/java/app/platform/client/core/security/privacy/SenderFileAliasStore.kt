package app.platform.client.core.security.privacy

import android.content.Context
import android.content.SharedPreferences
import app.platform.client.core.network.api.SovereignChunkCrypto
import app.platform.client.core.security.storage.FailClosedEncryptedPrefs
import app.platform.client.ui.screens.chat.components.ChatFileHelper
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class MediaDisplayNames(
    val primaryName: String,
    val sentAsLabel: String?,
    val mimeType: String,
    val blobId: String,
    val isPending: Boolean
)

/**
 * Option A + Option B Hybrid Sender-Only Encrypted Alias Store.
 *
 * Stores `blobId -> originalFileName` strictly on the sender's local device inside
 * `FailClosedEncryptedPrefs`, completely isolated from the :8083 File Vault, network wire,
 * `[MEDIA:...]` Double Ratchet payload, and recipient caches.
 */
object SenderFileAliasStore {

    private const val PREFS_FILE = "lithoq_sender_file_aliases"
    private const val KEY_PREFIX = "alias_"
    private const val MAX_ALIAS_LENGTH = 120

    private val lock = Any()
    private val inMemoryCache = ConcurrentHashMap<String, String>()

    @Volatile
    private var cachedPrefs: SharedPreferences? = null

    @Volatile
    private var loaded: Boolean = false

    fun normalizeBlobKey(blobId: String): String {
        return blobId.trim()
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9_-]"), "")
            .take(64)
    }

    /**
     * Extracts and cleans a user-facing leaf filename, returning null if empty or synthetic
     * (e.g. camera captures, voice notes, or already anonymized `lithoq_*` filenames).
     */
    fun sanitizeDisplayAlias(originalFileName: String): String? {
        val leaf = originalFileName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace("..", "")
            .replace(Regex("[\\u0000-\\u001F\\u007F]"), "")
            .trim()
            .trim('.')
            .take(MAX_ALIAS_LENGTH)
        if (leaf.isBlank() || SovereignFileSanitizer.isSyntheticUploadName(leaf)) {
            return null
        }
        return leaf
    }

    fun saveAlias(context: Context, blobId: String, originalFileName: String): String? {
        val key = normalizeBlobKey(blobId)
        val cleanAlias = sanitizeDisplayAlias(originalFileName)
        if (key.isBlank() || cleanAlias == null) return null

        ensureLoaded(context)
        inMemoryCache[key] = cleanAlias
        try {
            getPrefs(context)?.edit()?.putString("$KEY_PREFIX$key", cleanAlias)?.apply()
        } catch (_: Throwable) {
        }
        return cleanAlias
    }

    fun getAlias(context: Context, blobId: String): String? {
        val key = normalizeBlobKey(blobId)
        if (key.isBlank()) return null
        ensureLoaded(context)
        return inMemoryCache[key]
    }

    /**
     * Pure-Kotlin display resolver for Option A + Option B hybrid UX:
     * - Sender (`isFromMe == true`) sees local original alias (if any) + `Sent as lithoq_<id>_...`
     * - Recipient (`isFromMe == false`) sees strictly the anonymized wire filename.
     */
    fun resolveDisplayNamesWithLookup(
        rawText: String,
        isFromMe: Boolean,
        localAliasLookup: (blobId: String) -> String?
    ): MediaDisplayNames {
        if (SovereignChunkCrypto.isBurnedViewOnceText(rawText)) {
            val burnedMime = SovereignChunkCrypto.parseBurnedViewOnceMime(rawText)
            val burnedBlobId = SovereignChunkCrypto.parseBurnedViewOnceBlobId(rawText)
            return MediaDisplayNames(
                primaryName = "View-once ${SovereignChunkCrypto.viewOnceCategoryLabel(burnedMime)}",
                sentAsLabel = null,
                mimeType = burnedMime.ifBlank { "application/octet-stream" },
                blobId = burnedBlobId,
                isPending = false
            )
        }
        val parsed = SovereignChunkCrypto.decodeDescriptor(rawText)
        val parts = if (rawText.startsWith("[MEDIA:")) {
            rawText.removePrefix("[MEDIA:").removeSuffix("]").split(":")
        } else {
            emptyList()
        }
        val mimeType = parsed?.mimeType ?: parts.getOrNull(0) ?: "application/octet-stream"
        val blobId = parsed?.blobId ?: parts.getOrNull(1) ?: ""
        val wireName = parsed?.fileName?.takeIf { it.isNotBlank() }
            ?: parts.getOrNull(5)?.takeIf { it.isNotBlank() }
            ?: if (mimeType.contains("image", ignoreCase = true)) "Image.jpg" else "attachment.bin"

        val isPending = blobId.equals("pending", ignoreCase = true) || blobId.isBlank()
        if (parsed?.envelope?.vo == true) {
            return MediaDisplayNames(
                primaryName = "View-once ${SovereignChunkCrypto.viewOnceCategoryLabel(mimeType)}",
                sentAsLabel = null,
                mimeType = mimeType,
                blobId = blobId,
                isPending = isPending
            )
        }

        val alias = if (isFromMe && !isPending) {
            sanitizeDisplayAlias(localAliasLookup(blobId).orEmpty())
        } else {
            null
        }

        return if (alias != null && alias != wireName) {
            MediaDisplayNames(
                primaryName = alias,
                sentAsLabel = if (wireName.startsWith("lithoq_", ignoreCase = true)) wireName else null,
                mimeType = mimeType,
                blobId = blobId,
                isPending = isPending
            )
        } else {
            MediaDisplayNames(
                primaryName = wireName,
                sentAsLabel = null,
                mimeType = mimeType,
                blobId = blobId,
                isPending = isPending
            )
        }
    }

    fun resolveDisplayNames(
        context: Context,
        rawText: String,
        isFromMe: Boolean
    ): MediaDisplayNames {
        return resolveDisplayNamesWithLookup(rawText, isFromMe) { blobId ->
            getAlias(context, blobId)
        }
    }

    fun removeAlias(context: Context, blobId: String) {
        val key = normalizeBlobKey(blobId)
        if (key.isBlank()) return
        inMemoryCache.remove(key)
        try {
            getPrefs(context)?.edit()?.remove("$KEY_PREFIX$key")?.apply()
        } catch (_: Throwable) {
        }
    }

    fun removeAliasesFromDescriptors(context: Context, rawContents: Iterable<String>) {
        val appContext = context.applicationContext
        for (raw in rawContents) {
            if (!raw.startsWith("[MEDIA:")) continue
            val parsed = SovereignChunkCrypto.decodeDescriptor(raw) ?: continue
            val blobId = parsed.blobId
            if (blobId.isNotBlank()) {
                removeAlias(appContext, blobId)
                ChatFileHelper.purgeMediaCacheForBlob(appContext, blobId)
            }
        }
    }

    fun clearAll(context: Context) {
        synchronized(lock) {
            inMemoryCache.clear()
            loaded = false
            try {
                getPrefs(context)?.edit()?.clear()?.apply()
            } catch (_: Throwable) {
            }
            cachedPrefs = null
        }
    }

    fun resetInMemoryOnly() {
        inMemoryCache.clear()
        loaded = false
        cachedPrefs = null
    }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            try {
                val prefs = getPrefs(context)
                prefs?.all?.forEach { (k, v) ->
                    if (k.startsWith(KEY_PREFIX) && v is String && v.isNotBlank()) {
                        val normKey = normalizeBlobKey(k.removePrefix(KEY_PREFIX))
                        if (normKey.isNotBlank()) {
                            inMemoryCache[normKey] = v
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                loaded = true
            }
        }
    }

    private fun getPrefs(context: Context): SharedPreferences? {
        cachedPrefs?.let { return it }
        return synchronized(lock) {
            cachedPrefs ?: try {
                FailClosedEncryptedPrefs.open(context.applicationContext, PREFS_FILE).also {
                    cachedPrefs = it
                }
            } catch (_: Throwable) {
                null
            }
        }
    }
}
