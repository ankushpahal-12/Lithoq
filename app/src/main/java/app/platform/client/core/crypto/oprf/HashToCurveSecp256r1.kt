package app.platform.client.core.crypto.oprf

import org.bouncycastle.asn1.x9.X9ECParameters
import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.bouncycastle.math.ec.ECCurve
import org.bouncycastle.math.ec.ECPoint
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/**
 * Deterministic Hash-To-Curve & Canonical Normalization over secp256r1.
 * Matches backend implementation in ContactCryptoService.java & ContactNormalizer.java bit-for-bit.
 */
object HashToCurveSecp256r1 {

    val EC_PARAMS: X9ECParameters = CustomNamedCurves.getByName("secp256r1")
    val CURVE: ECCurve = EC_PARAMS.curve
    val CURVE_ORDER: BigInteger = EC_PARAMS.n
    val GENERATOR_G: ECPoint = EC_PARAMS.g.normalize()

    private val FIELD_P: BigInteger = CURVE.field.characteristic
    private val CURVE_A: BigInteger = CURVE.a.toBigInteger()
    private val CURVE_B: BigInteger = CURVE.b.toBigInteger()
    // RFC 9380 Section 8.2 (P256_XMD:SHA-256_SSWU_RO_): Z = -10 mod p, (p + 1) / 4 since p == 3 mod 4
    private val SWU_Z: BigInteger = FIELD_P.subtract(BigInteger.TEN)
    private val SQRT_EXP: BigInteger = FIELD_P.add(BigInteger.ONE).shiftRight(2)
    private val V2_H2C_DST: ByteArray =
        "LITHOQ-CONTACT-OPRF-V2-P256_XMD:SHA-256_SSWU_RO_".toByteArray(StandardCharsets.US_ASCII)

    private val EMAIL_PATTERN = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")
    private val INDIA_MOBILE_NATIONAL_PATTERN = Regex("^[6-9]\\d{9}$")
    private val GLOBAL_E164_PATTERN = Regex("^\\+[1-9]\\d{6,14}$")
    private val PHONE_STRIP_REGEX = Regex("[\\s\\-\\(\\)\\.]")

    /**
     * Canonical contact normalization matching backend ContactNormalizer.normalize(raw, "91").
     * Returns null when the phonebook entry is not a valid email or E.164/India phone number.
     */
    fun normalizeStrictContactOrNull(rawContact: String?, defaultCountryCode: String = "91"): String? {
        if (rawContact.isNullOrBlank()) return null
        val cleaned = rawContact.trim()

        if (cleaned.contains("@")) {
            val email = cleaned.lowercase(Locale.ROOT)
            return if (EMAIL_PATTERN.matches(email)) email else null
        }

        var digitsOnly = cleaned.replace(PHONE_STRIP_REGEX, "")
        if (digitsOnly.startsWith("+")) {
            if (digitsOnly.startsWith("+91")) {
                return if (INDIA_MOBILE_NATIONAL_PATTERN.matches(digitsOnly.substring(3))) digitsOnly else null
            }
            return if (GLOBAL_E164_PATTERN.matches(digitsOnly)) digitsOnly else null
        }

        if (digitsOnly.startsWith("0") && digitsOnly.length == 11) {
            digitsOnly = digitsOnly.substring(1)
        }
        if (defaultCountryCode == "91" && digitsOnly.length == 10) {
            return if (INDIA_MOBILE_NATIONAL_PATTERN.matches(digitsOnly)) "+91$digitsOnly" else null
        }
        if (digitsOnly.startsWith("91") && digitsOnly.length == 12) {
            val tenDigits = digitsOnly.substring(2)
            return if (INDIA_MOBILE_NATIONAL_PATTERN.matches(tenDigits)) "+$digitsOnly" else null
        }

        val assembled = "+${defaultCountryCode.replace("+", "")}$digitsOnly"
        return if (GLOBAL_E164_PATTERN.matches(assembled)) assembled else null
    }

    /**
     * Mirrors backend ContactCryptoService.normalizeForV2(rawContact).
     */
    fun normalizeContactForV2(rawContact: String): String {
        require(rawContact.isNotBlank()) { "Contact identifier cannot be blank." }
        return normalizeStrictContactOrNull(rawContact) ?: rawContact.trim().lowercase(Locale.ROOT)
    }

    /**
     * Legacy V1 hash-to-curve (still used by BackupEnclaveOprfClient for "BACKUP-OPRF-V2:..." PIN OPRF).
     */
    fun hashToCurve(contact: String): ECPoint {
        val normalized = contact.trim().lowercase(Locale.ROOT)
        val md = MessageDigest.getInstance("SHA-256")
        val input = ("OPRF_P256_V1:$normalized").toByteArray(StandardCharsets.UTF_8)
        val digest = md.digest(input)

        val p = CURVE.field.characteristic
        var x = BigInteger(1, digest).mod(p)

        for (counter in 0 until 256) {
            try {
                val xBytes = x.toByteArray()
                val compressed = ByteArray(33)
                compressed[0] = if (counter % 2 == 0) 0x02.toByte() else 0x03.toByte()
                val copyLen = minOf(xBytes.size, 32)
                System.arraycopy(xBytes, xBytes.size - copyLen, compressed, 33 - copyLen, copyLen)
                val point = CURVE.decodePoint(compressed)
                if (point.isValid && !point.isInfinity) {
                    return point.multiply(CURVE.cofactor).normalize()
                }
            } catch (_: Exception) {
            }
            x = x.add(BigInteger.ONE).mod(p)
        }
        return EC_PARAMS.g.multiply(BigInteger(1, digest).mod(CURVE_ORDER)).normalize()
    }

    /**
     * V2 RFC 9380 P256_XMD:SHA-256_SSWU_RO_ constant-iteration hash-to-curve with domain separation.
     * Matches backend ContactCryptoService.hashToCurveV2 byte-for-byte.
     */
    fun hashToCurveV2(contact: String): ECPoint {
        val msg = normalizeContactForV2(contact).toByteArray(StandardCharsets.UTF_8)
        val uniform = expandMessageXmdSha256(msg, V2_H2C_DST, 96)
        val u0 = BigInteger(1, uniform.copyOfRange(0, 48)).mod(FIELD_P)
        val u1 = BigInteger(1, uniform.copyOfRange(48, 96)).mod(FIELD_P)
        val q0 = mapToCurveSimpleSwu(u0)
        val q1 = mapToCurveSimpleSwu(u1)
        val r = q0.add(q1).normalize()
        check(!r.isInfinity && r.isValid) { "HashToCurveV2 produced invalid curve point." }
        return r
    }

    fun decodeValidPoint(encoded: ByteArray): ECPoint {
        require(encoded.isNotEmpty()) { "Empty EC point." }
        val pt = CURVE.decodePoint(encoded)
        require(pt != null && !pt.isInfinity && pt.isValid) {
            "Invalid secp256r1 EC point for OPRF."
        }
        return pt.normalize()
    }

    private fun mapToCurveSimpleSwu(u: BigInteger): ECPoint {
        val tv1 = SWU_Z.multiply(u.multiply(u).mod(FIELD_P)).mod(FIELD_P)
        val tv2 = tv1.multiply(tv1).mod(FIELD_P).add(tv1).mod(FIELD_P)
        val tv3 = CURVE_B.multiply(tv2.add(BigInteger.ONE).mod(FIELD_P)).mod(FIELD_P)
        val tv4 = if (tv2.signum() == 0) SWU_Z else FIELD_P.subtract(tv2)

        val denomInv = CURVE_A.multiply(tv4).mod(FIELD_P).modInverse(FIELD_P)
        val x1 = tv3.multiply(denomInv).mod(FIELD_P)
        val x2 = tv1.multiply(x1).mod(FIELD_P)

        val gx1 = evalWeierstrassRhs(x1)
        val gx2 = evalWeierstrassRhs(x2)

        val y1 = gx1.modPow(SQRT_EXP, FIELD_P)
        val x: BigInteger
        var y: BigInteger
        if (y1.multiply(y1).mod(FIELD_P) == gx1) {
            x = x1
            y = y1
        } else {
            x = x2
            y = gx2.modPow(SQRT_EXP, FIELD_P)
            check(y.multiply(y).mod(FIELD_P) == gx2) { "Simplified SWU square root invariant violated." }
        }
        if (u.testBit(0) != y.testBit(0)) {
            y = FIELD_P.subtract(y).mod(FIELD_P)
        }
        val pt = CURVE.createPoint(x, y).normalize()
        check(!pt.isInfinity && pt.isValid) { "Simplified SWU produced invalid secp256r1 point." }
        return pt
    }

    private fun evalWeierstrassRhs(x: BigInteger): BigInteger {
        val x2 = x.multiply(x).mod(FIELD_P)
        val x3 = x2.multiply(x).mod(FIELD_P)
        return x3.add(CURVE_A.multiply(x)).add(CURVE_B).mod(FIELD_P)
    }

    private fun expandMessageXmdSha256(msg: ByteArray, dst: ByteArray, lenInBytes: Int): ByteArray {
        require(dst.size <= 255) { "DST exceeds 255 bytes." }
        val ell = (lenInBytes + 31) / 32
        val dstPrime = ByteArray(dst.size + 1)
        System.arraycopy(dst, 0, dstPrime, 0, dst.size)
        dstPrime[dst.size] = dst.size.toByte()

        val zPad = ByteArray(64)
        val libStr = byteArrayOf(((lenInBytes shr 8) and 0xFF).toByte(), (lenInBytes and 0xFF).toByte())

        val md = MessageDigest.getInstance("SHA-256")
        md.update(zPad)
        md.update(msg)
        md.update(libStr)
        md.update(0.toByte())
        md.update(dstPrime)
        val b0 = md.digest()

        val out = ByteArray(ell * 32)
        md.reset()
        md.update(b0)
        md.update(1.toByte())
        md.update(dstPrime)
        var prev = md.digest()
        System.arraycopy(prev, 0, out, 0, 32)

        for (i in 2..ell) {
            val xored = ByteArray(32)
            for (j in 0 until 32) {
                xored[j] = (b0[j].toInt() xor prev[j].toInt()).toByte()
            }
            md.reset()
            md.update(xored)
            md.update(i.toByte())
            md.update(dstPrime)
            prev = md.digest()
            System.arraycopy(prev, 0, out, (i - 1) * 32, 32)
        }
        return out.copyOf(lenInBytes)
    }
}
