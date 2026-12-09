package app.platform.client.core.crypto.vault

import app.platform.client.core.crypto.oprf.HashToCurveSecp256r1
import app.platform.client.core.security.antiforensic.SecureZeroizer
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Client-side Enclave EC-OPRF Engine (`secp256r1`) for 6-Digit Backup PIN Vault,
 * Cloud Chat Backup, and Duress PIN verification.
 *
 * Ensures raw 6-digit PINs never cross TLS and cannot be tested offline against PostgreSQL dumps.
 */
object BackupEnclaveOprfClient {

    const val SCOPE_VAULT = "VAULT"
    const val SCOPE_CHAT_BACKUP = "CHAT_BACKUP"
    const val SCOPE_DURESS = "DURESS"

    private val CSPRNG = SecureRandom()

    data class BlindedPinChallenge(
        val scope: String,
        val normalizedAccountId: String,
        val normalizedPin: String,
        val blindingScalar: BigInteger,
        val blindedPointBase64: String
    )

    data class OprfDerivedMaterials(
        val keyWrapSecret: ByteArray,
        val authProofBase64: String
    ) {
        fun wipe() {
            SecureZeroizer.wipe(keyWrapSecret)
        }
    }

    fun blindPin(scope: String, accountId: String, pin: String): BlindedPinChallenge {
        val cleanScope = scope.trim().uppercase()
        val cleanAccount = accountId.trim().uppercase()
        val cleanPin = pin.trim()
        require(cleanPin.isNotEmpty()) { "PIN cannot be blank." }

        val p = HashToCurveSecp256r1.hashToCurve("BACKUP-OPRF-V2:$cleanScope:$cleanAccount:$cleanPin")
        var r: BigInteger
        do {
            r = BigInteger(256, CSPRNG).mod(HashToCurveSecp256r1.CURVE_ORDER)
        } while (r == BigInteger.ZERO)

        val blindedPoint = p.multiply(r).normalize()
        val blindedB64 = Base64.getEncoder().encodeToString(blindedPoint.getEncoded(true))
        return BlindedPinChallenge(
            scope = cleanScope,
            normalizedAccountId = cleanAccount,
            normalizedPin = cleanPin,
            blindingScalar = r,
            blindedPointBase64 = blindedB64
        )
    }

    fun unblindPinChallenge(
        challenge: BlindedPinChallenge,
        evaluatedPointBase64: String
    ): OprfDerivedMaterials {
        val evaluatedBytes = Base64.getDecoder().decode(evaluatedPointBase64.trim())
        val b = HashToCurveSecp256r1.CURVE.decodePoint(evaluatedBytes)
        require(b != null && !b.isInfinity && b.isValid) {
            "Invalid Enclave OPRF point returned by server."
        }

        val rInv = challenge.blindingScalar.modInverse(HashToCurveSecp256r1.CURVE_ORDER)
        val unblinded = b.multiply(rInv).normalize()
        val unblindedCompressed = unblinded.getEncoded(true)

        return try {
            val wrapDigest = MessageDigest.getInstance("SHA-256")
            wrapDigest.update("LITHOQ-OPRF-KEYWRAP-V2|".toByteArray(StandardCharsets.UTF_8))
            wrapDigest.update(challenge.scope.toByteArray(StandardCharsets.UTF_8))
            wrapDigest.update('|'.code.toByte())
            wrapDigest.update(challenge.normalizedAccountId.toByteArray(StandardCharsets.UTF_8))
            wrapDigest.update('|'.code.toByte())
            wrapDigest.update(unblindedCompressed)
            val keyWrapSecret = wrapDigest.digest()

            val authPrefix = if (challenge.scope == SCOPE_DURESS) {
                "LITHOQ-OPRF-DURESS-V2|"
            } else {
                "LITHOQ-OPRF-AUTH-V2|"
            }
            val authDigest = MessageDigest.getInstance("SHA-256")
            authDigest.update(authPrefix.toByteArray(StandardCharsets.UTF_8))
            authDigest.update(challenge.scope.toByteArray(StandardCharsets.UTF_8))
            authDigest.update('|'.code.toByte())
            authDigest.update(challenge.normalizedAccountId.toByteArray(StandardCharsets.UTF_8))
            authDigest.update('|'.code.toByte())
            authDigest.update(unblindedCompressed)
            val authProofB64 = Base64.getEncoder().encodeToString(authDigest.digest())

            OprfDerivedMaterials(
                keyWrapSecret = keyWrapSecret,
                authProofBase64 = authProofB64
            )
        } finally {
            SecureZeroizer.wipe(unblindedCompressed)
        }
    }
}
