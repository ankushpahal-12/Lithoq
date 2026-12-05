package app.platform.client.core.crypto.oprf

import org.bouncycastle.asn1.x9.X9ECParameters
import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.bouncycastle.math.ec.ECCurve
import org.bouncycastle.math.ec.ECPoint
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Deterministic Hash-To-Curve algorithm over secp256r1.
 * Matches the backend implementation in ContactCryptoService.
 */
object HashToCurveSecp256r1 {

    val EC_PARAMS: X9ECParameters = CustomNamedCurves.getByName("secp256r1")
    val CURVE: ECCurve = EC_PARAMS.curve
    val CURVE_ORDER: BigInteger = EC_PARAMS.n

    fun hashToCurve(contact: String): ECPoint {
        val normalized = contact.trim().lowercase()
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
            } catch (ignored: Exception) {
            }
            x = x.add(BigInteger.ONE).mod(p)
        }
        return EC_PARAMS.g.multiply(BigInteger(1, digest).mod(CURVE_ORDER)).normalize()
    }
}
