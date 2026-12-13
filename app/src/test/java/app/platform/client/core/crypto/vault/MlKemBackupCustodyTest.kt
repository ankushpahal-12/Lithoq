package app.platform.client.core.crypto.vault

import app.platform.client.core.crypto.mnemonic.SovereignKeyDeriver
import app.platform.client.core.crypto.pqc.MlKemEngine
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.SecureRandom
import javax.crypto.AEADBadTagException

class MlKemBackupCustodyTest {

    @Test
    fun sovereignKeyDeriver_derivesDeterministicMlKem1024BackupIdentityFromSeed() {
        val seedA = ByteArray(64) { i -> (i * 11 + 5).toByte() }
        val seedB = ByteArray(64) { i -> (i * 11 + 5).toByte() }
        val differentSeed = ByteArray(64) { i -> (i * 13 + 1).toByte() }

        val keys1 = SovereignKeyDeriver.deriveAll(seedA)
        val keys2 = SovereignKeyDeriver.deriveAll(seedB)
        val keysDiff = SovereignKeyDeriver.deriveAll(differentSeed)

        val kp1 = keys1.backupMlKemKeyPair
        val kp2 = keys2.backupMlKemKeyPair
        val kpDiff = keysDiff.backupMlKemKeyPair

        assertNotNull(kp1)
        assertNotNull(kp2)
        assertNotNull(kpDiff)

        assertEquals(MlKemEngine.PUBLIC_KEY_SIZE, kp1!!.publicKey.size)
        assertEquals(MlKemEngine.PRIVATE_KEY_SIZE, kp1.privateKey.size)
        assertArrayEquals(kp1.publicKey, kp2!!.publicKey)
        assertArrayEquals(kp1.privateKey, kp2.privateKey)
        assertEquals(false, kp1.publicKey.contentEquals(kpDiff!!.publicKey))
    }

    @Test
    fun hybridMlKem1024PinOprfWrap_roundTripsAndRejectsAnyTamperedSecretOrAad() {
        val seed = ByteArray(64) { i -> (i + 17).toByte() }
        val kp = SovereignKeyDeriver.deriveBackupMlKemKeyPair(seed)
        val otherKp = SovereignKeyDeriver.deriveBackupMlKemKeyPair(ByteArray(64) { i -> (i + 99).toByte() })

        val chatBackupKey = ByteArray(32) { i -> (0xA0 xor i).toByte() }
        val salt = ByteArray(16) { i -> (i * 3 + 7).toByte() }
        val oprfSecret = ByteArray(32) { i -> (i * 5 + 9).toByte() }
        val accountId = "AC-9J4K2M8P1Q3R"

        val bundle = HardwareSplitShareCustodyManager.wrapChatKeyWithSecrets(
            accountId = accountId,
            pin6 = "482913",
            chatBackupKey = chatBackupKey,
            salt = salt,
            oprfHardeningSecret = oprfSecret,
            pqPublicKey = kp.publicKey,
            random = SecureRandom()
        )

        assertNotNull(bundle.kemCiphertextBase64)

        val restored = HardwareSplitShareCustodyManager.unwrapChatKeyWithPin(
            pin6 = "482913",
            wrappedChatKeyBase64 = bundle.wrappedChatKeyBase64,
            chatSaltBase64 = bundle.chatSaltBase64,
            oprfHardeningSecret = oprfSecret,
            kemCiphertextBase64 = bundle.kemCiphertextBase64,
            pqPrivateKey = kp.privateKey,
            accountId = accountId
        )
        assertArrayEquals(chatBackupKey, restored)

        // Wrong PIN fails
        assertThrows(AEADBadTagException::class.java) {
            HardwareSplitShareCustodyManager.unwrapChatKeyWithPin(
                pin6 = "482914",
                wrappedChatKeyBase64 = bundle.wrappedChatKeyBase64,
                chatSaltBase64 = bundle.chatSaltBase64,
                oprfHardeningSecret = oprfSecret,
                kemCiphertextBase64 = bundle.kemCiphertextBase64,
                pqPrivateKey = kp.privateKey,
                accountId = accountId
            )
        }

        // Wrong OPRF secret fails
        assertThrows(AEADBadTagException::class.java) {
            HardwareSplitShareCustodyManager.unwrapChatKeyWithPin(
                pin6 = "482913",
                wrappedChatKeyBase64 = bundle.wrappedChatKeyBase64,
                chatSaltBase64 = bundle.chatSaltBase64,
                oprfHardeningSecret = ByteArray(32) { 1 },
                kemCiphertextBase64 = bundle.kemCiphertextBase64,
                pqPrivateKey = kp.privateKey,
                accountId = accountId
            )
        }

        // Wrong 24-word ML-KEM-1024 private key fails even with exact PIN + OPRF
        assertThrows(AEADBadTagException::class.java) {
            HardwareSplitShareCustodyManager.unwrapChatKeyWithPin(
                pin6 = "482913",
                wrappedChatKeyBase64 = bundle.wrappedChatKeyBase64,
                chatSaltBase64 = bundle.chatSaltBase64,
                oprfHardeningSecret = oprfSecret,
                kemCiphertextBase64 = bundle.kemCiphertextBase64,
                pqPrivateKey = otherKp.privateKey,
                accountId = accountId
            )
        }

        // Wrong Account ID AAD binding fails
        assertThrows(AEADBadTagException::class.java) {
            HardwareSplitShareCustodyManager.unwrapChatKeyWithPin(
                pin6 = "482913",
                wrappedChatKeyBase64 = bundle.wrappedChatKeyBase64,
                chatSaltBase64 = bundle.chatSaltBase64,
                oprfHardeningSecret = oprfSecret,
                kemCiphertextBase64 = bundle.kemCiphertextBase64,
                pqPrivateKey = kp.privateKey,
                accountId = "AC-DIFFERENT01"
            )
        }

        // Missing ML-KEM-1024 private key fails cleanly with PqBackupIdentityRequiredException
        assertThrows(HardwareSplitShareCustodyManager.PqBackupIdentityRequiredException::class.java) {
            HardwareSplitShareCustodyManager.unwrapChatKeyWithPin(
                pin6 = "482913",
                wrappedChatKeyBase64 = bundle.wrappedChatKeyBase64,
                chatSaltBase64 = bundle.chatSaltBase64,
                oprfHardeningSecret = oprfSecret,
                kemCiphertextBase64 = bundle.kemCiphertextBase64,
                pqPrivateKey = null,
                accountId = accountId
            )
        }
    }
}
