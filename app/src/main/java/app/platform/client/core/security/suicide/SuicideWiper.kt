package app.platform.client.core.security.suicide

import android.content.Context
import android.os.Process
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.security.privacy.SenderFileAliasStore
import java.io.File
import java.io.RandomAccessFile
import java.security.KeyStore
import kotlin.system.exitProcess

object SuicideWiper {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"

    /**
     * Executes an irreversible hardware tombstone and data wipe.
     *
     * @param context Application context
     * @param reason Security reason (e.g. "HARDWARE_PERMANENTLY_REVOKED")
     */
    fun executeSuicideWipe(context: Context, reason: String): Nothing {
        try {
            runCatching {
                app.platform.client.core.security.privacy.SovereignClipboardManager
                    .wipeOwnedClipboardNow(context)
            }
            runCatching {
                app.platform.client.core.database.remainders.ReminderAlarmScheduler.cancelAllAlarms(context)
            }
            runCatching {
                app.platform.client.core.database.scheduled.ScheduledSendScheduler.cancelAndWipeAll(context)
            }
            // 1. Purge Android KeyStore (StrongBox & TEE keys)
            purgeKeyStore()

            // 2. Shred Databases (SQLCipher databases & journals)
            shredDatabases(context)

            // 3. Wipe SharedPreferences
            wipeSharedPreferences(context)

            // 4. Wipe internal file storage and caches
            shredDirectory(context.filesDir)
            shredDirectory(context.cacheDir)
            shredDirectory(context.noBackupFilesDir)
        } catch (ignored: Exception) {
            // Must not abort process termination even if an intermediate IO step fails
        } finally {
            // 5. Forceful process termination
            terminateProcess()
        }
    }

    /**
     * Shreds all local vaults, databases, and KeyStore keys without immediate process termination.
     * Allows presenting the full-screen tombstone modal to the user before exit.
     */
    fun wipeStorageWithoutExit(context: Context) {
        try {
            runCatching {
                app.platform.client.core.security.privacy.SovereignClipboardManager
                    .wipeOwnedClipboardNow(context)
            }
            runCatching {
                app.platform.client.core.database.remainders.ReminderAlarmScheduler.cancelAllAlarms(context)
            }
            runCatching {
                app.platform.client.core.database.scheduled.ScheduledSendScheduler.cancelAndWipeAll(context)
            }
            purgeKeyStore()
            shredDatabases(context)
            wipeSharedPreferences(context)
            shredDirectory(context.filesDir)
            shredDirectory(context.cacheDir)
            shredDirectory(context.noBackupFilesDir)
        } catch (_: Exception) {}
    }

    /**
     * Forcefully terminates the process.
     */
    fun terminateProcess(): Nothing {
        Process.killProcess(Process.myPid())
        exitProcess(0)
    }

    /**
     * Deletes all cryptographic aliases stored in the Android KeyStore.
     */
    private fun purgeKeyStore() {
        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val aliases = keyStore.aliases()
            while (aliases.hasMoreElements()) {
                val alias = aliases.nextElement()
                keyStore.deleteEntry(alias)
            }
        } catch (ignored: Exception) {}
    }

    /**
     * Overwrites and deletes all database files in the app's database directory.
     */
    private fun shredDatabases(context: Context) {
        val databaseNames = context.databaseList() ?: return
        for (dbName in databaseNames) {
            val dbFile = context.getDatabasePath(dbName)
            if (dbFile != null && dbFile.exists()) {
                shredFile(dbFile)
            }
        }
    }

    /**
     * Clears all XML and EncryptedSharedPreferences.
     */
    private fun wipeSharedPreferences(context: Context) {
        try {
            SenderFileAliasStore.resetInMemoryOnly()
        } catch (_: Throwable) {}
        val sharedPrefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
        if (sharedPrefsDir.exists() && sharedPrefsDir.isDirectory) {
            shredDirectory(sharedPrefsDir)
        }
    }

    /**
     * Recursively shreds and unlinks files in a directory.
     */
    private fun shredDirectory(dir: File?) {
        if (dir == null || !dir.exists()) return

        val files = dir.listFiles() ?: return
        for (file in files) {
            if (file.isDirectory) {
                shredDirectory(file)
            } else {
                shredFile(file)
            }
        }
        dir.delete()
    }

    /**
     * Overwrites file contents with zeros before unlinking to prevent flash recovery.
     */
    private fun shredFile(file: File) {
        try {
            if (file.exists() && file.isFile) {
                val length = file.length()
                if (length > 0) {
                    RandomAccessFile(file, "rws").use { raf ->
                        raf.seek(0)
                        val zeroChunk = ByteArray(4096)
                        var remaining = length
                        while (remaining > 0) {
                            val toWrite = minOf(remaining, zeroChunk.size.toLong()).toInt()
                            raf.write(zeroChunk, 0, toWrite)
                            remaining -= toWrite
                        }
                    }
                }
                file.delete()
            }
        } catch (ignored: Exception) {
            file.delete()
        }
    }
}