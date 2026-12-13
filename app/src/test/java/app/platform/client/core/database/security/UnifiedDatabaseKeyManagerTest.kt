package app.platform.client.core.database.security

import android.content.Context
import app.platform.client.core.security.tamper.KernelProcInspector
import app.platform.client.core.security.tamper.TamperDetector
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.InvalidAlgorithmParameterException
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class UnifiedDatabaseKeyManagerTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("lithoq_db_key_test_").toFile()
    }

    @After
    fun tearDown() {
        UnifiedDatabaseKeyManager.backendOverride = null
        KernelProcInspector.backendOverrideForTests = null
        TamperDetector.isDebugBypassEnabled = false
        tempDir.deleteRecursively()
    }

    private fun generateTestAes256Key(): SecretKey {
        val kg = KeyGenerator.getInstance("AES")
        kg.init(256)
        return kg.generateKey()
    }

    @Test
    fun encryptAndDecryptWithKeyStoreSecretKey_generatesUniqueIvAndRoundTrips() {
        val key = generateTestAes256Key()
        val plaintext = ByteArray(32) { i -> (i * 7 + 3).toByte() }

        val sealedA = UnifiedDatabaseKeyManager.encryptWithKeyStoreSecretKey(key, plaintext)
        val sealedB = UnifiedDatabaseKeyManager.encryptWithKeyStoreSecretKey(key, plaintext)

        // 12-byte GCM IV + 32-byte passphrase + 16-byte GCM tag = 60 bytes
        assertEquals(60, sealedA.size)
        assertEquals(60, sealedB.size)
        // Unique randomized IV per encryption call
        assertFalse(sealedA.copyOfRange(0, 12).contentEquals(sealedB.copyOfRange(0, 12)))

        val unwrappedA = UnifiedDatabaseKeyManager.decryptWithKeyStoreSecretKey(key, sealedA)
        val unwrappedB = UnifiedDatabaseKeyManager.decryptWithKeyStoreSecretKey(key, sealedB)
        assertArrayEquals(plaintext, unwrappedA)
        assertArrayEquals(plaintext, unwrappedB)
    }

    @Test
    fun decryptWithKeyStoreSecretKey_rejectsIvOnlyOrTruncatedPayloads() {
        val key = generateTestAes256Key()

        // 12-byte IV-only payload (no ciphertext / no 16-byte tag)
        assertThrows(IllegalArgumentException::class.java) {
            UnifiedDatabaseKeyManager.decryptWithKeyStoreSecretKey(key, ByteArray(12))
        }
        // 28-byte IV + empty ciphertext + 16-byte tag (still invalid zero-byte passphrase)
        assertThrows(IllegalArgumentException::class.java) {
            UnifiedDatabaseKeyManager.decryptWithKeyStoreSecretKey(key, ByteArray(28))
        }
    }

    @Test
    fun decryptWithKeyStoreSecretKey_rejectsTamperedCiphertextAndBadKeyParams() {
        val key = generateTestAes256Key()
        val plaintext = ByteArray(32) { 0x42.toByte() }
        val sealed = UnifiedDatabaseKeyManager.encryptWithKeyStoreSecretKey(key, plaintext)
        sealed[sealed.lastIndex] = (sealed.lastIndex.toByte().toInt() xor 0xFF).toByte()

        assertThrows(AEADBadTagException::class.java) {
            UnifiedDatabaseKeyManager.decryptWithKeyStoreSecretKey(key, sealed)
        }

        // Simulate AndroidKeyStore throwing InvalidAlgorithmParameterException -> mapped to KeyInvalidatedException
        val brokenKey = object : SecretKey by key {
            override fun getEncoded(): ByteArray? = null
            override fun getFormat(): String? = null
            override fun getAlgorithm(): String = key.algorithm
        }
        assertThrows(KeyInvalidatedException::class.java) {
            UnifiedDatabaseKeyManager.encryptWithKeyStoreSecretKey(brokenKey, plaintext)
        }
    }

    @Test
    fun getOrCreatePassphraseFromDir_sealsAndReopensVaultCleanly() {
        val fakeBackend = InMemoryRandomizedKeyBackend(tempDir)
        UnifiedDatabaseKeyManager.backendOverride = fakeBackend

        val firstPassphrase = UnifiedDatabaseKeyManager.getOrCreatePassphraseFromDir(
            filesDir = tempDir,
            isDebuggable = true,
            isDeviceSecure = true
        )
        assertEquals(32, firstPassphrase.size)
        assertTrue(File(tempDir, UnifiedDatabaseKeyManager.VAULT_FILE).exists())

        val reopenedPassphrase = UnifiedDatabaseKeyManager.getOrCreatePassphraseFromDir(
            filesDir = tempDir,
            isDebuggable = true,
            isDeviceSecure = true
        )
        assertArrayEquals(firstPassphrase, reopenedPassphrase)
    }

    @Test
    fun getOrCreatePassphraseFromDir_recoversFromInvalidKeyOnFirstEncrypt() {
        val fakeBackend = InMemoryRandomizedKeyBackend(tempDir, failEncryptCount = 1)
        UnifiedDatabaseKeyManager.backendOverride = fakeBackend

        val passphrase = UnifiedDatabaseKeyManager.getOrCreatePassphraseFromDir(
            filesDir = tempDir,
            isDebuggable = true,
            isDeviceSecure = true
        )
        assertEquals(32, passphrase.size)
        assertEquals(2, fakeBackend.keyGenerationCount)
        assertArrayEquals(
            passphrase,
            UnifiedDatabaseKeyManager.getOrCreatePassphraseFromDir(
                filesDir = tempDir,
                isDebuggable = true,
                isDeviceSecure = true
            )
        )
    }

    @Test
    fun getOrCreatePassphraseFromDir_resetsTruncatedOrBadIvVaultFailClosed() {
        val fakeBackend = InMemoryRandomizedKeyBackend(tempDir)
        UnifiedDatabaseKeyManager.backendOverride = fakeBackend

        val vaultFile = File(tempDir, UnifiedDatabaseKeyManager.VAULT_FILE)
        // Truncated 20-byte vault (greater than 12B IV, missing full 16B tag + ciphertext)
        vaultFile.writeBytes(ByteArray(20) { 1 })

        assertThrows(SecurityException::class.java) {
            UnifiedDatabaseKeyManager.getOrCreatePassphraseFromDir(
                filesDir = tempDir,
                isDebuggable = true,
                isDeviceSecure = true
            )
        }
        // Corrupt vault must have been shredded so next open initializes cleanly
        assertFalse(vaultFile.exists())

        val recoveredPassphrase = UnifiedDatabaseKeyManager.getOrCreatePassphraseFromDir(
            filesDir = tempDir,
            isDebuggable = true,
            isDeviceSecure = true
        )
        assertEquals(32, recoveredPassphrase.size)
        assertTrue(vaultFile.exists())
    }

    @Test
    fun databaseMountAndPassphraseUnwrap_rejectFridaAndTracerPidBeforeKeyGeneration() {
        val fakeBackend = InMemoryRandomizedKeyBackend(tempDir)
        UnifiedDatabaseKeyManager.backendOverride = fakeBackend

        val cleanProcBackend = object : KernelProcInspector.ProcBackend {
            override fun readText(path: String, maxBytes: Int): String? = when (path) {
                "/proc/self/status" -> "Name:\tlithoq\nPid:\t1234\nPPid:\t1\nTracerPid:\t0\n"
                "/proc/self/maps" -> "7000-8000 r-xp 00000000 00:00 0 /data/app/app.platform.client/base.odex\n"
                "/proc/self/mounts" -> "/dev/block/dm-0 / ext4 ro 0 0\n"
                "/proc/net/tcp" -> "  sl  local_address rem_address   st\n"
                else -> null
            }

            override fun listEntries(dirPath: String): List<String> = when (dirPath) {
                "/proc/self/task" -> listOf("1234")
                "/proc/self/fd" -> emptyList()
                else -> emptyList()
            }

            override fun readLink(path: String): String? = null
            override fun accessExists(path: String): Boolean = false
        }

        val hookedFridaProcBackend = object : KernelProcInspector.ProcBackend by cleanProcBackend {
            override fun readText(path: String, maxBytes: Int): String? = when (path) {
                "/proc/self/status" -> "Name:\tlithoq\nPid:\t1234\nPPid:\t1\nTracerPid:\t4412\n"
                "/proc/self/maps" -> "7000-8000 r-xp 00000000 00:00 0 /data/local/tmp/frida-agent-64.so\n"
                else -> cleanProcBackend.readText(path, maxBytes)
            }
        }

        // Clean runtime passes DB mount guard and generates DB vault key cleanly
        KernelProcInspector.backendOverrideForTests = cleanProcBackend
        TamperDetector.assertPristineForDatabaseMount(isDebuggableApp = false)
        val cleanPassphrase = UnifiedDatabaseKeyManager.getOrCreatePassphraseFromDir(
            filesDir = tempDir,
            isDebuggable = false,
            isDeviceSecure = true
        )
        assertEquals(32, cleanPassphrase.size)
        assertEquals(1, fakeBackend.keyGenerationCount)

        // Attaching Frida / ptrace must block both DB mount guard and subsequent key unwrap
        KernelProcInspector.backendOverrideForTests = hookedFridaProcBackend
        assertThrows(SecurityException::class.java) {
            TamperDetector.assertPristineForDatabaseMount(isDebuggableApp = false)
        }
        val ex = assertThrows(SecurityException::class.java) {
            UnifiedDatabaseKeyManager.getOrCreatePassphraseFromDir(
                filesDir = tempDir,
                isDebuggable = false,
                isDeviceSecure = true
            )
        }
        assertTrue(ex.message?.contains("Integrity violation detected") == true)
        assertEquals(1, fakeBackend.keyGenerationCount)
    }

    private class InMemoryRandomizedKeyBackend(
        private val filesRoot: File,
        private var failEncryptCount: Int = 0
    ) : UnifiedDatabaseKeyManager.KeyCustodyBackend {

        private val keys = ConcurrentHashMap<String, SecretKey>()
        var keyGenerationCount = 0

        override fun isDebuggable(context: Context): Boolean = true
        override fun isDebuggerAttached(): Boolean = false
        override fun isDeviceSecure(context: Context): Boolean = true
        override fun sdkInt(): Int = 34
        override fun containsAlias(alias: String): Boolean = keys.containsKey(alias)
        override fun deleteAlias(alias: String) {
            keys.remove(alias)
        }

        override fun generateAesKey(alias: String, useStrongBox: Boolean, useUserAuth: Boolean) {
            keyGenerationCount++
            val kg = KeyGenerator.getInstance("AES")
            kg.init(256)
            keys[alias] = kg.generateKey()
        }

        override fun encrypt(alias: String, plaintext: ByteArray): ByteArray {
            if (failEncryptCount > 0) {
                failEncryptCount--
                throw KeyInvalidatedException(
                    "Simulated KeyStore IV rejection",
                    InvalidAlgorithmParameterException("Caller provided IV not permitted")
                )
            }
            val key = keys[alias] ?: throw IllegalStateException("Missing key $alias")
            return UnifiedDatabaseKeyManager.encryptWithKeyStoreSecretKey(key, plaintext)
        }

        override fun decrypt(alias: String, payload: ByteArray): ByteArray {
            val key = keys[alias] ?: throw IllegalStateException("Missing key $alias")
            return UnifiedDatabaseKeyManager.decryptWithKeyStoreSecretKey(key, payload)
        }

        override fun inspectKey(alias: String) = UnifiedDatabaseKeyManager.KeyCustodyStatus(
            keyAlias = alias,
            isKeyPresent = keys.containsKey(alias),
            isInsideSecureHardware = true,
            isStrongBoxBacked = false,
            isUserAuthenticationRequired = false
        )

        override fun filesDir(context: Context): File = filesRoot
    }
}
