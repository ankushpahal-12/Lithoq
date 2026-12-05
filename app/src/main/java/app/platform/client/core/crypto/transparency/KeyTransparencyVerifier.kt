package app.platform.client.core.crypto.transparency

import app.platform.client.core.network.api.AuditStepResponse
import java.security.MessageDigest
import java.util.Base64

/**
 * RFC 6962 Compliant Client-Side Merkle Tree Cryptographic Verifier.
 *
 * Implements strict domain separation to prevent second preimage attacks:
 * - 0x00 prefix for Leaf Hashing
 * - 0x01 prefix for Internal Node Hashing
 *
 * Provides cryptographic proofs hardened against malicious server direction/bounds tampering:
 * 1. Inclusion Proof: Enforces SHA-256 32-byte digest lengths, `leafIndex in 0 until treeSize`,
 *    exact expected audit-path step count with odd-node promotion tracking, and exact
 *    `isRightChild` orientation parity at every tree level.
 * 2. Consistency Proof: Enforces `0 < m <= n`, SHA-256 32-byte digest lengths, and tight
 *    logarithmic path bounds bounded at [MAX_CONSISTENCY_PROOF_STEPS].
 */
object KeyTransparencyVerifier {

    private const val LEAF_PREFIX: Byte = 0x00
    private const val NODE_PREFIX: Byte = 0x01
    internal const val SHA256_BYTES = 32
    internal const val MAX_TREE_DEPTH = 64
    internal const val MAX_CONSISTENCY_PROOF_STEPS = 128

    /**
     * Hashes raw leaf data with RFC 6962 domain separation prefix: SHA-256(0x00 || data)
     */
    fun hashLeaf(leafData: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(LEAF_PREFIX)
        digest.update(leafData)
        return digest.digest()
    }

    /**
     * Hashes two child nodes with RFC 6962 domain separation prefix: SHA-256(0x01 || left || right)
     */
    fun hashChildren(leftChild: ByteArray, rightChild: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(NODE_PREFIX)
        digest.update(leftChild)
        digest.update(rightChild)
        return digest.digest()
    }

    /**
     * Verifies an RFC 6962 Merkle Inclusion Proof with Base64-encoded API steps.
     *
     * @param expectedRoot The 32-byte root hash from the Signed Tree Head (STH).
     * @param leafHash The 32-byte hash of the target leaf.
     * @param leafIndex The 0-based leaf position in the tree.
     * @param auditPath List of sibling hashes and server-supplied direction flags.
     * @param treeSize The declared tree size from the STH. When > 0, enforces exact
     *   bounds (`leafIndex < treeSize`), exact step count with odd-node promotion, and
     *   exact `isRightChild` direction parity at every level. Negative values fail closed.
     * @return True iff all direction/bounds invariants and root reconstruction succeed.
     */
    fun verifyInclusion(
        expectedRoot: ByteArray,
        leafHash: ByteArray,
        leafIndex: Long,
        auditPath: List<AuditStepResponse>,
        treeSize: Long = 0L
    ): Boolean {
        if (auditPath.size > MAX_TREE_DEPTH) return false
        val b64Decoder = Base64.getDecoder()
        val decodedSteps = ArrayList<Pair<ByteArray, Boolean>>(auditPath.size)
        for (step in auditPath) {
            val siblingHash = try {
                b64Decoder.decode(step.siblingHashBase64.trim())
            } catch (_: Exception) {
                return false
            }
            decodedSteps.add(siblingHash to step.isRightChild)
        }
        return verifyInclusionRaw(
            expectedRoot = expectedRoot,
            leafHash = leafHash,
            leafIndex = leafIndex,
            steps = decodedSteps,
            treeSize = treeSize
        )
    }

    /**
     * Core decoded inclusion verifier shared with [app.platform.client.core.crypto.merkle.MerkleTreeAuditor].
     */
    internal fun verifyInclusionRaw(
        expectedRoot: ByteArray,
        leafHash: ByteArray,
        leafIndex: Long,
        steps: List<Pair<ByteArray, Boolean>>,
        treeSize: Long = 0L
    ): Boolean {
        if (expectedRoot.size != SHA256_BYTES || leafHash.size != SHA256_BYTES) return false
        if (leafIndex < 0L || treeSize < 0L) return false
        if (steps.size > MAX_TREE_DEPTH) return false

        for ((siblingHash, _) in steps) {
            if (siblingHash.size != SHA256_BYTES) return false
        }

        if (treeSize > 0L) {
            if (leafIndex >= treeSize) return false

            var currentHash = leafHash
            var currentIndex = leafIndex
            var levelSize = treeSize
            var stepCursor = 0

            while (levelSize > 1L) {
                val expectedRightChild = (currentIndex and 1L) != 0L
                val hasSiblingAtLevel = expectedRightChild || (currentIndex + 1L < levelSize)
                if (hasSiblingAtLevel) {
                    if (stepCursor >= steps.size) return false
                    val (siblingHash, isRightChild) = steps[stepCursor++]
                    if (isRightChild != expectedRightChild) return false
                    currentHash = if (expectedRightChild) {
                        hashChildren(siblingHash, currentHash)
                    } else {
                        hashChildren(currentHash, siblingHash)
                    }
                }
                currentIndex = currentIndex ushr 1
                levelSize = (levelSize ushr 1) + (levelSize and 1L)
            }

            if (stepCursor != steps.size) return false
            return MessageDigest.isEqual(expectedRoot, currentHash)
        }

        // Legacy fallback when caller did not provide treeSize (treeSize == 0L):
        // Still reject provably impossible directions (index 0 as right child, or odd index as left child).
        var currentHash = leafHash
        var currentIndex = leafIndex
        var levelShifts = 0
        for ((siblingHash, isRightChild) in steps) {
            if ((currentIndex and 1L) != 0L) {
                if (!isRightChild) return false
            } else if (isRightChild) {
                if (currentIndex == 0L) return false
                while ((currentIndex and 1L) == 0L) {
                    if (levelShifts >= MAX_TREE_DEPTH) return false
                    currentIndex = currentIndex ushr 1
                    levelShifts++
                }
            }
            currentHash = if (isRightChild) {
                hashChildren(siblingHash, currentHash)
            } else {
                hashChildren(currentHash, siblingHash)
            }
            if (levelShifts >= MAX_TREE_DEPTH) return false
            currentIndex = currentIndex ushr 1
            levelShifts++
        }

        return MessageDigest.isEqual(expectedRoot, currentHash)
    }

    /**
     * Verifies an RFC 6962 Section 2.1.2 Merkle Consistency Proof between tree size m and n (0 < m <= n).
     *
     * @param firstRoot 32-byte root hash of historical tree of size m.
     * @param secondRoot 32-byte root hash of current tree of size n.
     * @param m Size of the historical tree (> 0).
     * @param n Size of the current tree (>= m).
     * @param proofList List of 32-byte intermediate consistency hashes.
     * @return True if consistency proof cryptographically connects firstRoot to secondRoot.
     */
    fun verifyConsistency(
        firstRoot: ByteArray,
        secondRoot: ByteArray,
        m: Long,
        n: Long,
        proofList: List<ByteArray>
    ): Boolean {
        if (firstRoot.size != SHA256_BYTES || secondRoot.size != SHA256_BYTES) return false
        if (m <= 0L || m > n) return false
        if (m == n) {
            return proofList.isEmpty() && MessageDigest.isEqual(firstRoot, secondRoot)
        }
        if (proofList.isEmpty() || proofList.size > MAX_CONSISTENCY_PROOF_STEPS) {
            return false
        }

        // Tight RFC 6962 consistency proof bound relative to n: at most ceil(log2(n)) + 2 nodes.
        val maxStepsForN = if (n <= 1L) 0 else (64 - java.lang.Long.numberOfLeadingZeros(n - 1)) + 2
        if (proofList.size > maxStepsForN) return false

        for (stepHash in proofList) {
            if (stepHash.size != SHA256_BYTES) return false
        }

        val proof = ArrayList(proofList)
        var fn: ByteArray
        var sn: ByteArray

        // 1. If m is a power of 2, firstRoot is an exact subtree of tree n
        if ((m and (m - 1)) == 0L) {
            fn = firstRoot
            sn = firstRoot
        } else {
            if (proof.isEmpty()) return false
            fn = proof.removeAt(0)
            sn = fn
        }

        // 2. Let node = m - 1 and lastNode = n - 1
        var node = m - 1
        var lastNode = n - 1

        // 3. While node is odd, walk up right children
        while ((node and 1L) != 0L) {
            node = node ushr 1
            lastNode = lastNode ushr 1
        }

        // 4. Walk up until reaching the root of tree n
        while (lastNode != 0L) {
            if ((node and 1L) != 0L || node == lastNode) {
                if (proof.isEmpty()) return false
                val sibling = proof.removeAt(0)
                fn = hashChildren(sibling, fn)
                sn = hashChildren(sibling, sn)
                while (node != 0L && (node and 1L) == 0L) {
                    node = node ushr 1
                    lastNode = lastNode ushr 1
                }
            } else {
                if (proof.isEmpty()) return false
                val sibling = proof.removeAt(0)
                sn = hashChildren(sn, sibling)
            }
            node = node ushr 1
            lastNode = lastNode ushr 1
        }

        // 6. Verification succeeds if all proof elements were consumed and roots match
        return proof.isEmpty() && MessageDigest.isEqual(firstRoot, fn) && MessageDigest.isEqual(secondRoot, sn)
    }
}
