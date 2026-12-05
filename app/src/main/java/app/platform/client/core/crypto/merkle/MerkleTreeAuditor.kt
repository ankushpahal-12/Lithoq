package app.platform.client.core.crypto.merkle

import app.platform.client.core.crypto.transparency.KeyTransparencyVerifier
import java.util.Base64

/**
 * Client-Side RFC 6962 / CONIKS Merkle Key Transparency Auditor.
 *
 * Delegates all hashing, inclusion direction/bounds verification, and consistency
 * verification to [KeyTransparencyVerifier] so both auditors enforce identical invariants.
 */
object MerkleTreeAuditor {

    data class AuditStep(
        val siblingHash: ByteArray,
        val isRightChild: Boolean
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is AuditStep) return false
            return siblingHash.contentEquals(other.siblingHash) && isRightChild == other.isRightChild
        }

        override fun hashCode(): Int {
            return 31 * siblingHash.contentHashCode() + isRightChild.hashCode()
        }
    }

    fun hashLeaf(leafData: ByteArray): ByteArray = KeyTransparencyVerifier.hashLeaf(leafData)

    fun hashChildren(left: ByteArray, right: ByteArray): ByteArray =
        KeyTransparencyVerifier.hashChildren(left, right)

    /**
     * Verifies that a leaf is included in the Merkle Tree of the given expected root hash.
     *
     * @param treeSize Declared tree size from the STH (> 0 enables full direction and
     *   exact step-count verification with odd-node promotion). Negative values fail closed.
     */
    fun verifyInclusion(
        expectedRoot: ByteArray,
        leafHash: ByteArray,
        leafIndex: Long,
        auditPath: List<AuditStep>,
        treeSize: Long = 0L
    ): Boolean {
        val rawSteps = auditPath.map { it.siblingHash to it.isRightChild }
        return KeyTransparencyVerifier.verifyInclusionRaw(
            expectedRoot = expectedRoot,
            leafHash = leafHash,
            leafIndex = leafIndex,
            steps = rawSteps,
            treeSize = treeSize
        )
    }

    /**
     * RFC 6962 Section 2.1.2: Verifies Merkle Consistency Proof between tree size m and n (0 < m <= n).
     */
    fun verifyConsistency(
        firstRoot: ByteArray,
        secondRoot: ByteArray,
        m: Long,
        n: Long,
        proofList: List<ByteArray>
    ): Boolean = KeyTransparencyVerifier.verifyConsistency(
        firstRoot = firstRoot,
        secondRoot = secondRoot,
        m = m,
        n = n,
        proofList = proofList
    )

    /**
     * Helper to decode Base64 strings from backend API responses.
     */
    fun decodeBase64(base64: String): ByteArray = Base64.getDecoder().decode(base64.trim())
}
