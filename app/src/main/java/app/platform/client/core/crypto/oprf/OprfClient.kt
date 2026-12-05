package app.platform.client.core.crypto.oprf

import org.bouncycastle.math.ec.ECPoint
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Client-Side Oblivious Pseudorandom Function (EC-OPRF on secp256r1) Engine.
 *
 * Prevents offline rainbow table precomputation (10^9 phone numbers).
 * Server evaluates blinded points without ever learning contacts.
 */
object OprfClient {

    data class BlindedContact(
        val normalizedContact: String,
        val blindingScalar: BigInteger,
        val blindedPointBase64: String
    )

    /**
     * Step 1: Blinds a contact phone number using an ephemeral scalar r.
     * P = HashToCurve(contact)
     * A = r * P
     */
    fun blind(contact: String, random: SecureRandom = SecureRandom()): BlindedContact {
        val normalized = contact.trim().lowercase()
        val p = HashToCurveSecp256r1.hashToCurve(normalized)

        // Generate non-zero random scalar r mod curve order
        var r: BigInteger
        do {
            r = BigInteger(256, random).mod(HashToCurveSecp256r1.CURVE_ORDER)
        } while (r == BigInteger.ZERO)

        val blindedPoint = p.multiply(r).normalize()
        val blindedPointBase64 = Base64.getEncoder().encodeToString(blindedPoint.getEncoded(true))

        return BlindedContact(normalized, r, blindedPointBase64)
    }

    /**
     * Batch blinding for address book.
     */
    fun blindBatch(contacts: List<String>, random: SecureRandom = SecureRandom()): List<BlindedContact> {
        return contacts.map { blind(it, random) }
    }

    /**
     * Step 2: Unblinds the evaluated point B = k * A received from the server.
     * C = (1/r) * B = k * P
     * Final Lookup Hash = SHA-256("OPRF_LOOKUP_V1:" || C || contact)
     */
    fun unblindAndComputeLookupHash(blinded: BlindedContact, evaluatedPointBase64: String): ByteArray {
        val evaluatedBytes = Base64.getDecoder().decode(evaluatedPointBase64.trim())
        val b = HashToCurveSecp256r1.CURVE.decodePoint(evaluatedBytes)

        val rInv = blinded.blindingScalar.modInverse(HashToCurveSecp256r1.CURVE_ORDER)
        val c = b.multiply(rInv).normalize()

        val md = MessageDigest.getInstance("SHA-256")
        md.update("OPRF_LOOKUP_V1:".toByteArray(StandardCharsets.UTF_8))
        md.update(c.getEncoded(true))
        md.update(blinded.normalizedContact.toByteArray(StandardCharsets.UTF_8))
        return md.digest()
    }
}
