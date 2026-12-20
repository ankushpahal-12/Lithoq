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
        return try {
            random.nextBytes(entropy)
            entropyToMnemonic(entropy)
        } finally {
            entropy.fill(0)
        }
    }

    /**
     * Encodes 32-byte (256-bit) BIP-39 entropy into its exact 24 English recovery words.
     */
    fun entropyToMnemonic(entropy: ByteArray): List<String> {
        require(entropy.size == 32) { "Expected 32 bytes (256 bits) of BIP-39 entropy." }
        val hash = MessageDigest.getInstance("SHA-256").digest(entropy)
        val checksumByte = hash[0]

        val combinedBits = BooleanArray(264)
        return try {
            for (i in 0 until 256) {
                val byteIndex = i / 8
                val bitIndex = 7 - (i % 8)
                combinedBits[i] = ((entropy[byteIndex].toInt() ushr bitIndex) and 1) == 1
            }
            for (i in 0 until 8) {
                val bitIndex = 7 - i
                combinedBits[256 + i] = ((checksumByte.toInt() ushr bitIndex) and 1) == 1
            }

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
            words
        } finally {
            combinedBits.fill(false)
            hash.fill(0)
        }
    }

    /**
     * Decodes 24 BIP-39 English recovery words back to verified 32-byte entropy.
     */
    fun mnemonicToEntropy(mnemonicWords: List<String>): ByteArray {
        val normalized = mnemonicWords.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        require(normalized.size == 24) { "Expected exactly 24 BIP-39 recovery words." }

        val combinedBits = BooleanArray(264)
        val entropy = ByteArray(32)
        return try {
            val wordIndexMap = Bip39EnglishWordList.WORDS.withIndex().associate { it.value to it.index }
            for ((chunk, word) in normalized.withIndex()) {
                val index = wordIndexMap[word]
                    ?: throw IllegalArgumentException("Invalid BIP-39 word at position ${chunk + 1}.")
                for (bit in 0 until 11) {
                    val shift = 10 - bit
                    combinedBits[chunk * 11 + bit] = ((index ushr shift) and 1) == 1
                }
            }
            for (i in 0 until 256) {
                if (combinedBits[i]) {
                    val byteIndex = i / 8
                    val bitIndex = 7 - (i % 8)
                    entropy[byteIndex] = (entropy[byteIndex].toInt() or (1 shl bitIndex)).toByte()
                }
            }
            val expectedHash = MessageDigest.getInstance("SHA-256").digest(entropy)
            var actualChecksum = 0
            for (i in 0 until 8) {
                actualChecksum = (actualChecksum shl 1) or (if (combinedBits[256 + i]) 1 else 0)
            }
            expectedHash.let { hash ->
                val expectedChecksum = hash[0].toInt() and 0xFF
                hash.fill(0)
                require(actualChecksum == expectedChecksum) {
                    "24-word recovery phrase checksum verification failed."
                }
            }
            entropy
        } catch (t: Throwable) {
            entropy.fill(0)
            throw t
        } finally {
            combinedBits.fill(false)
        }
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
