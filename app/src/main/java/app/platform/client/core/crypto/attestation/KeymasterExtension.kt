package app.platform.client.core.crypto.attestation

import org.bouncycastle.asn1.ASN1Boolean
import org.bouncycastle.asn1.ASN1Enumerated
import org.bouncycastle.asn1.ASN1InputStream
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.ASN1OctetString
import org.bouncycastle.asn1.ASN1Sequence
import org.bouncycastle.asn1.ASN1TaggedObject
import java.io.ByteArrayInputStream
import java.security.cert.X509Certificate

/**
 * Android Keymaster / KeyMint Attestation Extension Parser (OID: 1.3.6.1.4.1.11129.2.1.17).
 *
 * ASN.1 Schema:
 * KeyDescription ::= SEQUENCE {
 *   attestationVersion         INTEGER,
 *   attestationSecurityLevel   SecurityLevel, -- ENUMERATED (0=Software, 1=TEE, 2=StrongBox)
 *   keymasterVersion           INTEGER,
 *   keymasterSecurityLevel     SecurityLevel,
 *   attestationChallenge       OCTET STRING,
 *   uniqueId                   OCTET STRING,
 *   softwareEnforced           AuthorizationList,
 *   teeEnforced                AuthorizationList,
 * }
 */
object KeymasterExtension {

    const val KEY_ATTESTATION_OID = "1.3.6.1.4.1.11129.2.1.17"

    enum class SecurityLevel(val code: Int) {
        SOFTWARE(0),
        TEE(1),
        STRONGBOX(2),
        UNKNOWN(-1);

        companion object {
            fun fromCode(code: Int): SecurityLevel =
                entries.firstOrNull { it.code == code } ?: UNKNOWN
        }
    }

    data class AttestationData(
        val attestationVersion: Int,
        val attestationSecurityLevel: SecurityLevel,
        val keymasterVersion: Int,
        val keymasterSecurityLevel: SecurityLevel,
        val challenge: ByteArray,
        val uniqueId: ByteArray?,
        val isDeviceLocked: Boolean = true,
        val verifiedBootState: String = "VERIFIED"
    )

    /**
     * Parses the Keymaster extension from a leaf X.509 certificate.
     */
    fun parse(certificate: X509Certificate): AttestationData? {
        val extensionValue = certificate.getExtensionValue(KEY_ATTESTATION_OID) ?: return null

        return try {
            ASN1InputStream(ByteArrayInputStream(extensionValue)).use { octetIn ->
                val octetString = octetIn.readObject() as? ASN1OctetString ?: return null

                ASN1InputStream(ByteArrayInputStream(octetString.octets)).use { seqIn ->
                    val seq = seqIn.readObject() as? ASN1Sequence ?: return null

                    val attestationVersion = (seq.getObjectAt(0) as ASN1Integer).value.toInt()
                    val attestationSecLevel = SecurityLevel.fromCode(
                        (seq.getObjectAt(1) as ASN1Enumerated).value.toInt()
                    )
                    val keymasterVersion = (seq.getObjectAt(2) as ASN1Integer).value.toInt()
                    val keymasterSecLevel = SecurityLevel.fromCode(
                        (seq.getObjectAt(3) as ASN1Enumerated).value.toInt()
                    )
                    val challenge = (seq.getObjectAt(4) as ASN1OctetString).octets
                    val uniqueId = if (seq.size() > 5 && seq.getObjectAt(5) is ASN1OctetString) {
                        (seq.getObjectAt(5) as ASN1OctetString).octets
                    } else null

                    var isDeviceLocked = true
                    var verifiedBootState = "VERIFIED"

                    for (idx in listOf(7, 6)) {
                        if (seq.size() > idx && seq.getObjectAt(idx) is ASN1Sequence) {
                            val authList = seq.getObjectAt(idx) as ASN1Sequence
                            for (i in 0 until authList.size()) {
                                val enc = authList.getObjectAt(i)
                                if (enc is ASN1TaggedObject && enc.tagNo == 704) {
                                    try {
                                        val rotSeq = ASN1Sequence.getInstance(enc, false)
                                        if (rotSeq.size() > 1 && rotSeq.getObjectAt(1) is ASN1Boolean) {
                                            isDeviceLocked = (rotSeq.getObjectAt(1) as ASN1Boolean).isTrue
                                        }
                                        if (rotSeq.size() > 2 && rotSeq.getObjectAt(2) is ASN1Enumerated) {
                                            verifiedBootState = when ((rotSeq.getObjectAt(2) as ASN1Enumerated).value.toInt()) {
                                                0 -> "VERIFIED"
                                                1 -> "SELF_SIGNED"
                                                2 -> "UNVERIFIED"
                                                3 -> "FAILED"
                                                else -> "UNKNOWN"
                                            }
                                        }
                                    } catch (_: Exception) {}
                                }
                            }
                        }
                    }

                    AttestationData(
                        attestationVersion = attestationVersion,
                        attestationSecurityLevel = attestationSecLevel,
                        keymasterVersion = keymasterVersion,
                        keymasterSecurityLevel = keymasterSecLevel,
                        challenge = challenge,
                        uniqueId = uniqueId,
                        isDeviceLocked = isDeviceLocked,
                        verifiedBootState = verifiedBootState
                    )
                }
            }
        } catch (e: Exception) {
            null
        }
    }
}