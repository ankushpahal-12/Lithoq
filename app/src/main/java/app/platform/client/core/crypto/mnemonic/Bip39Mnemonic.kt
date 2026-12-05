package app.platform.client.core.crypto.mnemonic

import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.params.KeyParameter
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * BIP-39 24-Word Sovereign Mnemonic Seed Generator.
 * 256-bit entropy -> 8-bit checksum -> 264 bits -> 24 words (11 bits each).
 */
object Bip39Mnemonic {

    /**
     * Generates a 24-word Sovereign mnemonic phrase from 256-bit secure entropy.
     */
    fun generateMnemonic(random: SecureRandom = SecureRandom()): List<String> {
        val entropy = ByteArray(32) // 256 bits
        random.nextBytes(entropy)

        // SHA-256 checksum: 256 / 32 = 8 bits
        val hash = MessageDigest.getInstance("SHA-256").digest(entropy)
        val checksumByte = hash[0]

        // Combine entropy + 8-bit checksum = 264 bits
        val combinedBits = BooleanArray(264)
        for (i in 0 until 256) {
            val byteIndex = i / 8
            val bitIndex = 7 - (i % 8)
            combinedBits[i] = ((entropy[byteIndex].toInt() ushr bitIndex) and 1) == 1
        }
        for (i in 0 until 8) {
            val bitIndex = 7 - i
            combinedBits[256 + i] = ((checksumByte.toInt() ushr bitIndex) and 1) == 1
        }

        // Split into 24 chunks of 11 bits
        val words = mutableListOf<String>()
        for (chunk in 0 until 24) {
            var index = 0
            for (bit in 0 until 11) {
                index = index shl 1
                if (combinedBits[chunk * 11 + bit]) {
                    index = index or 1
                }
            }
            words.add(Bip39EnglishWordList.WORDS[index])
        }
        return words
    }

    /**
     * Converts a 24-word mnemonic into a 64-byte binary seed via PBKDF2-HMAC-SHA512 (2048 iterations).
     */
    fun toSeed(mnemonicWords: List<String>, passphrase: String = ""): ByteArray {
        val mnemonicStr = mnemonicWords.joinToString(" ")
        val salt = ("mnemonic$passphrase").toByteArray(StandardCharsets.UTF_8)

        val gen = PKCS5S2ParametersGenerator(SHA512Digest())
        gen.init(mnemonicStr.toByteArray(StandardCharsets.UTF_8), salt, 2048)
        return (gen.generateDerivedParameters(512) as KeyParameter).key
    }
}
