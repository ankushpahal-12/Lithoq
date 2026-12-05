package app.platform.client.core.security.database

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import app.platform.client.core.database.security.UnifiedDatabaseKeyManager
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.security.tamper.TamperDetector
import net.zetetic.database.sqlcipher.SQLiteConnection
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteDatabaseHook
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import java.io.FileOutputStream
import java.security.SecureRandom

/**
 * Silicon Sovereign Encrypted Database Manager.
 *
 * Combines 256-bit AES SQLCipher encryption with StrongBox/TEE hardware key storage,
 * runtime anti-forensic defenses, background memory zeroization, and cryptographic suicide wiping.
 *
 * 5 Pillars Enforced:
 * 1. Full Page Encryption: 256-bit AES via SQLCipher across schema, data, indexes, and WAL.
 * 2. Hardware Keystore: 32-byte random passphrase encapsulated in StrongBox / TEE HSM.
 * 3. Filesystem Sandboxing: Stored strictly in internal storage; backups blocked via Manifest & XML rules.
 * 4. Runtime Memory Protection: Zero-String byte array handling, TracerPid/Frida detection, and auto-close on background.
 * 5. Minimal Persistence & Secure Deletion: PRAGMA secure_delete = ON, multi-pass file shredder, and KeyStore purging.
 */
object EncryptedDatabaseManager : Application.ActivityLifecycleCallbacks {

    private const val DEFAULT_DB_NAME = "lithoq_sovereign.db"
    private val random = SecureRandom()

    private var activeDatabase: SQLiteDatabase? = null
    private var foregroundActivityCount = 0
    private var isInitialized = false

    init {
        try {
            System.loadLibrary("sqlcipher")
        } catch (_: UnsatisfiedLinkError) {
            // Already loaded by runtime or framework
        }
    }

    /**
     * Initializes background lifecycle monitoring. Call in Application.onCreate() or MainActivity.
     */
    fun initialize(application: Application) {
        if (isInitialized) return
        application.registerActivityLifecycleCallbacks(this)
        isInitialized = true
    }

    /**
     * Opens or mounts the encrypted SQLCipher database using hardware-encapsulated keys.
     * Enforces anti-tamper and anti-debugging checks before mounting.
     */
    @Synchronized
    fun openDatabase(
        context: Context,
        dbName: String = DEFAULT_DB_NAME
    ): SQLiteDatabase {
        activeDatabase?.let {
            if (it.isOpen) return it
        }

        // 1. Defend Against Runtime Tampering & Debuggers
        TamperDetector.assertPristineEnvironment()

        // 2. Strict Internal Storage Enforcement
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // 3. Configure Forensic-Resistant PRAGMAs
        val hook = createSecurityHook()

        // 4. Retrieve Key via Unified Hardware Keystore and Zeroize from RAM Immediately
        return UnifiedDatabaseKeyManager.withPassphrase(context) { passphrase ->
            val db = SQLiteDatabase.openOrCreateDatabase(
                dbFile.absolutePath,
                passphrase,
                null,
                null,
                hook
            )
            activeDatabase = db
            db
        }
    }

    /**
     * Creates a SupportOpenHelperFactory configured with hardware keys and security PRAGMAs
     * for seamless integration with Android Room (Room.databaseBuilder).
     */
    fun createRoomHelperFactory(context: Context): SupportOpenHelperFactory {
        TamperDetector.assertPristineEnvironment()
        val hook = createSecurityHook()

        return UnifiedDatabaseKeyManager.withPassphrase(context) { passphrase ->
            // SupportOpenHelperFactory clones or stores the key bytes internally in native memory
            SupportOpenHelperFactory(passphrase.copyOf(), hook, true)
        }
    }

    /**
     * Closes the active database and purges in-memory handles.
     */
    @Synchronized
    fun closeDatabase() {
        activeDatabase?.let {
            if (it.isOpen) {
                try {
                    it.close()
                } catch (_: Exception) {}
            }
        }
        activeDatabase = null
    }

    /**
     * Cryptographic Suicide / Forensic Wiper:
     * 1. Closes the database.
     * 2. Overwrites .db, -wal, -shm, and -journal files with random bytes across multiple passes.
     * 3. Syncs file descriptors and deletes files.
     * 4. Purges Android Keystore master keys and shreds the key envelope.
     */
    @Synchronized
    fun shredAndWipeDatabase(context: Context, dbName: String = DEFAULT_DB_NAME) {
        closeDatabase()

        val mainDb = context.getDatabasePath(dbName)
        val walDb = File(mainDb.path + "-wal")
        val shmDb = File(mainDb.path + "-shm")
        val journalDb = File(mainDb.path + "-journal")

        listOf(mainDb, walDb, shmDb, journalDb).forEach { file ->
            shredFile(file)
        }

        // Purge hardware Keystore master key and vault file via unified manager
        UnifiedDatabaseKeyManager.purgeMasterKey(context)
    }

    private fun shredFile(file: File) {
        if (!file.exists() || !file.isFile) return

        try {
            val length = file.length()
            if (length > 0) {
                val bufferSize = 4096
                val buffer = ByteArray(bufferSize)

                FileOutputStream(file).use { fos ->
                    // Pass 1: Cryptographic random noise
                    var written = 0L
                    while (written < length) {
                        random.nextBytes(buffer)
                        val toWrite = minOf(bufferSize.toLong(), length - written).toInt()
                        fos.write(buffer, 0, toWrite)
                        written += toWrite
                    }
                    fos.fd.sync()

                    // Pass 2: Overwrite with all zeroes
                    SecureZeroizer.wipe(buffer)
                    written = 0L
                    fos.channel.position(0)
                    while (written < length) {
                        val toWrite = minOf(bufferSize.toLong(), length - written).toInt()
                        fos.write(buffer, 0, toWrite)
                        written += toWrite
                    }
                    fos.fd.sync()
                }
            }
        } catch (_: Exception) {
            // Best effort shredding
        } finally {
            file.delete()
        }
    }

    private fun createSecurityHook(): SQLiteDatabaseHook {
        return object : SQLiteDatabaseHook {
            override fun preKey(connection: SQLiteConnection) {
                // Pre-key settings if required
            }

            override fun postKey(connection: SQLiteConnection) {
                // Overwrite deleted records with zeroes immediately
                connection.execute("PRAGMA secure_delete = ON;", null, null)

                // Clean memory buffers in SQLCipher C runtime
                connection.execute("PRAGMA cipher_memory_security = ON;", null, null)

                // Automatic vacuum to prevent slack space retention
                connection.execute("PRAGMA auto_vacuum = FULL;", null, null)

                // 4KB page size aligned with Android flash storage blocks
                connection.execute("PRAGMA cipher_page_size = 4096;", null, null)

                // High iteration count for PBKDF2 key derivation
                connection.execute("PRAGMA kdf_iter = 256000;", null, null)
            }
        }
    }

    // --- Lifecycle Callbacks: Background Memory Defense ---

    override fun onActivityStarted(activity: Activity) {
        foregroundActivityCount++
    }

    override fun onActivityStopped(activity: Activity) {
        foregroundActivityCount = maxOf(0, foregroundActivityCount - 1)
        if (foregroundActivityCount == 0) {
            // App entered background or screen turned off: close database to dump keys from RAM
            closeDatabase()
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}
