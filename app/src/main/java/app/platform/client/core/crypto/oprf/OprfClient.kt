package app.platform.client.core.crypto.oprf

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale

/**
 * Client-Side Verifiable Oblivious Pseudorandom Function (VOPRF secp256r1) Engine.
 *
 * - V2 uses E.164 normalization, RFC 9380 Simplified SWU hash-to-curve, strict point
 *   validation (non-infinity/on-curve), and batched Chaum-Pedersen DLEQ proof verification
 *   against the server's RSA+ML-DSA-44 signed threshold public key K_pub = (k_A + k_B)*G.
 */
object OprfClient {

    data class BlindedContact(
        val normalizedContact: String,
        val blindingScalar: BigInteger,
        val blindedPointBase64: String,
        val oprfVersion: Int = 2
    )

    private fun randomNonZeroScalar(random: SecureRandom): BigInteger {
        val nMinusOne = HashToCurveSecp256r1.CURVE_ORDER.subtract(BigInteger.ONE)
        val buf = ByteArray(32)
        return try {
            random.nextBytes(buf)
            BigInteger(1, buf).mod(nMinusOne).add(BigInteger.ONE)
        } finally {
            buf.fill(0)
        }
    }

    /**
     * Step 1 (V2): Canonicalizes contact, hashes via RFC 9380 SSWU V2, and blinds with ephemeral r.
     */
    fun blindV2(contact: String, random: SecureRandom = SecureRandom()): BlindedContact {
        val normalized = HashToCurveSecp256r1.normalizeContactForV2(contact)
        val p = HashToCurveSecp256r1.hashToCurveV2(normalized)
        val r = randomNonZeroScalar(random)
        val blindedPoint = p.multiply(r).normalize()
        check(!blindedPoint.isInfinity && blindedPoint.isValid) { "Blinded V2 OPRF point is invalid." }
        val blindedPointBase64 = Base64.getEncoder().encodeToString(blindedPoint.getEncoded(true))
        return BlindedContact(normalized, r, blindedPointBase64, oprfVersion = 2)
    }

    fun blindBatchV2(contacts: List<String>, random: SecureRandom = SecureRandom()): List<BlindedContact> {
        return contacts.map { blindV2(it, random) }
    }

    /**
     * Legacy V1 blinding preserved solely for fallback compatibility when V1 is active.
     */
    fun blind(contact: String, random: SecureRandom = SecureRandom()): BlindedContact {
        val normalized = contact.trim().lowercase(Locale.ROOT)
        val p = HashToCurveSecp256r1.hashToCurve(normalized)
        val r = randomNonZeroScalar(random)
        val blindedPoint = p.multiply(r).normalize()
        check(!blindedPoint.isInfinity && blindedPoint.isValid) { "Blinded V1 OPRF point is invalid." }
        val blindedPointBase64 = Base64.getEncoder().encodeToString(blindedPoint.getEncoded(true))
        return BlindedContact(normalized, r, blindedPointBase64, oprfVersion = 1)
    }

    /**
     * Legacy V1 batch blinding.
     */
    fun blindBatch(contacts: List<String>, random: SecureRandom = SecureRandom()): List<BlindedContact> {
        return contacts.map { blind(it, random) }
    }

    /**
     * Verifies batched Chaum-Pedersen DLEQ proof (c, s) over (G, K_pub, A[], B[])
     * matching ContactCryptoService.verifyBatchDleqProof byte-for-byte.
     */
    fun verifyBatchDleqProof(
        contactOprfPublicKeyBase64: String,
        blindedPointsBase64: List<String>,
        evaluatedPointsBase64: List<String>,
        proofCBase64: String,
        proofSBase64: String
    ): Boolean {
        if (contactOprfPublicKeyBase64.isBlank() ||
            blindedPointsBase64.isEmpty() ||
            blindedPointsBase64.size != evaluatedPointsBase64.size ||
            proofCBase64.isBlank() ||
            proofSBase64.isBlank()
        ) {
            return false
        }
        return try {
            val decoder = Base64.getDecoder()
            val kPub = HashToCurveSecp256r1.decodeValidPoint(decoder.decode(contactOprfPublicKeyBase64.trim()))
            val aPts = blindedPointsBase64.map { HashToCurveSecp256r1.decodeValidPoint(decoder.decode(it.trim())) }
            val bPts = evaluatedPointsBase64.map { HashToCurveSecp256r1.decodeValidPoint(decoder.decode(it.trim())) }

            val cBytes = decoder.decode(proofCBase64.trim())
            val sBytes = decoder.decode(proofSBase64.trim())
            if (cBytes.size != 32 || sBytes.size != 32) {
                return false
            }
            val n = HashToCurveSecp256r1.CURVE_ORDER
            val c = BigInteger(1, cBytes)
            val s = BigInteger(1, sBytes)
            if (c.signum() <= 0 || c >= n || s.signum() < 0 || s >= n) {
                return false
            }

            val md = MessageDigest.getInstance("SHA-256")
            md.update("LITHOQ_VOPRF_P256_SEED_V2|".toByteArray(StandardCharsets.UTF_8))
            md.update(kPub.getEncoded(true))
            val bm = md.digest()

            var mAcc = HashToCurveSecp256r1.CURVE.infinity
            var zAcc = HashToCurveSecp256r1.CURVE.infinity
            val idxBytes = ByteArray(4)
            for (i in aPts.indices) {
                val aComp = aPts[i].getEncoded(true)
                val bComp = bPts[i].getEncoded(true)
                ByteBuffer.wrap(idxBytes).putInt(i)

                md.reset()
                md.update("LITHOQ_VOPRF_COMP_V2|".toByteArray(StandardCharsets.UTF_8))
                md.update(bm)
                md.update(idxBytes)
                md.update(aComp)
                md.update(bComp)
                var d = BigInteger(1, md.digest()).mod(n)
                if (d.signum() == 0) {
                    d = BigInteger.ONE
                }
                mAcc = mAcc.add(aPts[i].multiply(d))
                zAcc = zAcc.add(bPts[i].multiply(d))
            }
            val mNorm = mAcc.normalize()
            val zNorm = zAcc.normalize()
            if (mNorm.isInfinity || zNorm.isInfinity) {
                return false
            }

            val r1 = HashToCurveSecp256r1.GENERATOR_G.multiply(s).add(kPub.multiply(c)).normalize()
            val r2 = mNorm.multiply(s).add(zNorm.multiply(c)).normalize()
            if (r1.isInfinity || r2.isInfinity) {
                return false
            }

            md.reset()
            md.update("LITHOQ_VOPRF_DLEQ_V2|".toByteArray(StandardCharsets.UTF_8))
            md.update(HashToCurveSecp256r1.GENERATOR_G.getEncoded(true))
            md.update(kPub.getEncoded(true))
            md.update(mNorm.getEncoded(true))
            md.update(zNorm.getEncoded(true))
            md.update(r1.getEncoded(true))
            md.update(r2.getEncoded(true))
            val expectedC = BigInteger(1, md.digest()).mod(n)

            MessageDigest.isEqual(toFixed32Bytes(c), toFixed32Bytes(expectedC))
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Step 2 (V2): Strictly validates evaluated point, unblinds C = (1/r)*B, and computes SHA-256("OPRF_LOOKUP_V2:" || C || canonical).
     */
    fun unblindAndComputeLookupHashV2(blinded: BlindedContact, evaluatedPointBase64: String): ByteArray {
        val evaluatedBytes = Base64.getDecoder().decode(evaluatedPointBase64.trim())
        val b = HashToCurveSecp256r1.decodeValidPoint(evaluatedBytes)

        val rInv = blinded.blindingScalar.modInverse(HashToCurveSecp256r1.CURVE_ORDER)
        val c = b.multiply(rInv).normalize()
        check(!c.isInfinity && c.isValid) { "Unblinded V2 OPRF point is invalid." }

        val compressed = c.getEncoded(true)
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            md.update("OPRF_LOOKUP_V2:".toByteArray(StandardCharsets.UTF_8))
            md.update(compressed)
            md.update(blinded.normalizedContact.toByteArray(StandardCharsets.UTF_8))
            md.digest()
        } finally {
            compressed.fill(0)
        }
    }

    /**
     * Legacy V1 unblinding (with strict infinity/validity check added).
     */
    fun unblindAndComputeLookupHash(blinded: BlindedContact, evaluatedPointBase64: String): ByteArray {
        if (blinded.oprfVersion >= 2) {
            return unblindAndComputeLookupHashV2(blinded, evaluatedPointBase64)
        }
        val evaluatedBytes = Base64.getDecoder().decode(evaluatedPointBase64.trim())
        val b = HashToCurveSecp256r1.decodeValidPoint(evaluatedBytes)

        val rInv = blinded.blindingScalar.modInverse(HashToCurveSecp256r1.CURVE_ORDER)
        val c = b.multiply(rInv).normalize()
        check(!c.isInfinity && c.isValid) { "Unblinded V1 OPRF point is invalid." }

        val compressed = c.getEncoded(true)
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            md.update("OPRF_LOOKUP_V1:".toByteArray(StandardCharsets.UTF_8))
            md.update(compressed)
            md.update(blinded.normalizedContact.toByteArray(StandardCharsets.UTF_8))
            md.digest()
        } finally {
            compressed.fill(0)
        }
    }

    private fun toFixed32Bytes(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        val out = ByteArray(32)
        if (raw.size == 32) {
            System.arraycopy(raw, 0, out, 0, 32)
        } else if (raw.size > 32) {
            System.arraycopy(raw, raw.size - 32, out, 0, 32)
        } else {
            System.arraycopy(raw, 0, out, 32 - raw.size, raw.size)
        }
        return out
    }
}
