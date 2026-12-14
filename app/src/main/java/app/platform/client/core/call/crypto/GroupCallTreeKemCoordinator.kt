package app.platform.client.core.call.crypto

import android.content.Context
import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.crypto.pqc.MlKemEngine
import app.platform.client.core.crypto.ratchet.CopathEncapsulation
import app.platform.client.core.crypto.ratchet.GroupCommit
import app.platform.client.core.crypto.ratchet.GroupEpochState
import app.platform.client.core.crypto.ratchet.PqTreeKemEngine
import app.platform.client.core.crypto.ratchet.TreeKemMemberKeys
import app.platform.client.core.crypto.ratchet.TreeKemNode
import app.platform.client.core.crypto.ratchet.TreeKemTree
import app.platform.client.core.call.service.CallPrivacyPreferencesManager
import app.platform.client.core.database.dao.GroupTreeKemDao
import app.platform.client.core.database.dao.PeerIdentityTrustDao
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.database.security.DatabaseAuthRequiredException
import app.platform.client.core.security.antiforensic.SecureZeroizer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Post-Quantum TreeKEM Group Key Schedule for Encrypted Multi-Party Calls (`GROUP_SFU_TREEKEM`).
 *
 * Security Invariants:
 * 1. Derives per-epoch 256-bit SFrame media root keys, 32-byte HKDF ratchet salts, and 256-bit
 *    signaling keys directly from `PqTreeKemEngine` (`GroupEpochState.groupAppKey`).
 * 2. Authenticates every joiner's ephemeral `(X25519, ML-KEM-1024)` leaf keys via `ML-DSA-44`
 *    signatures cross-checked against pinned SQLCipher `PeerIdentityTrustDao` keys.
 * 3. On member leave/eviction, invokes `PqTreeKemEngine.evict` + advances `epoch + 1`, issuing a
 *    signed `GroupCommitWire` excluding the removed leaf so departed members cannot decrypt
 *    subsequent SFrame audio/video frames (Post-Compromise Security & Forward Secrecy).
 */
class GroupCallTreeKemCoordinator(
    private val callId: String,
    private val groupId: String,
    private val localSlot: String,
    private val localAccountId: String,
    private val localDisplayName: String,
    private val localMlDsaPrivateKey: ByteArray,
    private val localMlDsaPublicKey: ByteArray
) {

    companion object {
        private val CSPRNG = SecureRandom()
        private const val INVITE_MAGIC = "LQGI"
        private const val INVITE_VERSION_V1: Byte = 1
        private const val INVITE_VERSION_V2: Byte = 2
        private const val INVITE_MAX_SKEW_MS = 180_000L
        private const val INVITE_MAX_B64_CHARS = 3680
        private val INVITE_V2_SIG_DOMAIN = "LITHOQ_GROUP_INVITE_V2|".toByteArray(StandardCharsets.UTF_8)

        private val JSON = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
        }

        /**
         * Creates an Ed25519 + ML-DSA-44 dual-signed Group Call Invite `"LQGI"` v2 (~3,510 Base64URL chars,
         * fitting under FCM's 4,096-byte JSON cap with tight 32-byte UTF-8 groupTitle cap).
         * Falls back to v1 only when no ML-DSA-44 private key is provided.
         */
        fun buildSignedCompactGroupInvite(
            callId: String,
            groupId: String,
            hostAccountId: String,
            groupTitle: String,
            isVideo: Boolean,
            ed25519PrivateKey: ByteArray,
            issuedAtMs: Long = System.currentTimeMillis(),
            mldsaPrivateKey: ByteArray? = null,
            mldsaPublicKey: ByteArray? = null
        ): String {
            val useV2 = mldsaPrivateKey != null && mldsaPrivateKey.isNotEmpty()
            val version = if (useV2) INVITE_VERSION_V2 else INVITE_VERSION_V1
            val safeTitle = SealedCallInviteCrypto.truncateUtf8(groupTitle, 32)
            val baos = ByteArrayOutputStream()
            val dos = DataOutputStream(baos)
            dos.writeByte(version.toInt())
            dos.writeUTF(callId.trim().take(64))
            dos.writeUTF(groupId.trim().take(64))
            dos.writeUTF(hostAccountId.trim().take(64))
            dos.writeUTF(safeTitle)
            dos.writeBoolean(isVideo)
            dos.writeLong(issuedAtMs)
            dos.flush()
            val body = baos.toByteArray()

            val sigInput = if (useV2) {
                ByteArray(INVITE_V2_SIG_DOMAIN.size + body.size).also {
                    System.arraycopy(INVITE_V2_SIG_DOMAIN, 0, it, 0, INVITE_V2_SIG_DOMAIN.size)
                    System.arraycopy(body, 0, it, INVITE_V2_SIG_DOMAIN.size, body.size)
                }
            } else {
                ByteArray(INVITE_MAGIC.length + body.size).also {
                    System.arraycopy(INVITE_MAGIC.toByteArray(StandardCharsets.UTF_8), 0, it, 0, INVITE_MAGIC.length)
                    System.arraycopy(body, 0, it, INVITE_MAGIC.length, body.size)
                }
            }

            val edSig = try {
                Curve25519Engine.signEd25519(sigInput, ed25519PrivateKey)
            } catch (e: Exception) {
                SecureZeroizer.wipe(sigInput)
                throw e
            }
            val mldsaSig = try {
                if (useV2) {
                    MlDsaEngine.sign(sigInput, mldsaPrivateKey!!, mldsaPublicKey)
                } else null
            } finally {
                SecureZeroizer.wipe(sigInput)
            }

            val out = ByteArrayOutputStream()
            val outDos = DataOutputStream(out)
            outDos.writeBytes(INVITE_MAGIC)
            outDos.writeInt(body.size)
            outDos.write(body)
            outDos.writeInt(edSig.size)
            outDos.write(edSig)
            if (mldsaSig != null) {
                outDos.writeInt(mldsaSig.size)
                outDos.write(mldsaSig)
            }
            outDos.flush()
            val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
            check(encoded.length <= INVITE_MAX_B64_CHARS) {
                "Group invite exceeds safe FCM 4 KB transport budget (${encoded.length} chars)."
            }
            return encoded
        }

        data class VerifiedGroupInvite(
            val callId: String,
            val groupId: String,
            val hostAccountId: String,
            val groupTitle: String,
            val isVideo: Boolean,
            val issuedAtEpochMs: Long
        )

        data class GroupInviteResolution(
            val invite: VerifiedGroupInvite? = null,
            val lockedUntilUnlock: Boolean = false
        )

        fun verifyCompactGroupInvite(context: Context, sealedInviteB64: String?): GroupInviteResolution {
            if (sealedInviteB64.isNullOrBlank()) return GroupInviteResolution()
            return try {
                val raw = Base64.getUrlDecoder().decode(sealedInviteB64.trim())
                val dis = DataInputStream(ByteArrayInputStream(raw))
                val magic = ByteArray(4)
                dis.readFully(magic)
                if (String(magic, StandardCharsets.UTF_8) != INVITE_MAGIC) {
                    return GroupInviteResolution()
                }
                val bodyLen = dis.readInt()
                if (bodyLen <= 0 || bodyLen > 2048) return GroupInviteResolution()
                val body = ByteArray(bodyLen)
                dis.readFully(body)
                val edSigLen = dis.readInt()
                if (edSigLen != 64) return GroupInviteResolution()
                val edSig = ByteArray(edSigLen)
                dis.readFully(edSig)

                val inner = DataInputStream(ByteArrayInputStream(body))
                val ver = inner.readByte()
                if (ver != INVITE_VERSION_V1 && ver != INVITE_VERSION_V2) return GroupInviteResolution()
                val callId = inner.readUTF()
                val groupId = inner.readUTF()
                val hostAccountId = inner.readUTF()
                val groupTitle = inner.readUTF()
                val isVideo = inner.readBoolean()
                val issuedAtMs = inner.readLong()
                if (inner.available() != 0) return GroupInviteResolution()
                if (kotlin.math.abs(System.currentTimeMillis() - issuedAtMs) > INVITE_MAX_SKEW_MS) {
                    return GroupInviteResolution()
                }

                val mldsaSig = if (ver == INVITE_VERSION_V2) {
                    val mldsaLen = dis.readInt()
                    if (mldsaLen <= 0 || mldsaLen > 8192) return GroupInviteResolution()
                    ByteArray(mldsaLen).also { dis.readFully(it) }
                } else null
                if (dis.available() != 0) return GroupInviteResolution()

                val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                val peerTrust = PeerIdentityTrustDao(db).getPeerTrust(hostAccountId)
                    ?: return GroupInviteResolution()
                val peerEd25519 = peerTrust.identityKeyPublic.takeIf { it.size == 32 }
                    ?: return GroupInviteResolution()

                if (ver == INVITE_VERSION_V2) {
                    val peerMldsa = peerTrust.pqcIdentityKeyPublic?.takeIf { it.isNotEmpty() }
                        ?: return GroupInviteResolution()
                    val sigInput = ByteArray(INVITE_V2_SIG_DOMAIN.size + body.size)
                    System.arraycopy(INVITE_V2_SIG_DOMAIN, 0, sigInput, 0, INVITE_V2_SIG_DOMAIN.size)
                    System.arraycopy(body, 0, sigInput, INVITE_V2_SIG_DOMAIN.size, body.size)
                    val edOk = Curve25519Engine.verifyEd25519(sigInput, edSig, peerEd25519)
                    val pqcOk = edOk && mldsaSig != null && MlDsaEngine.verify(sigInput, mldsaSig, peerMldsa)
                    SecureZeroizer.wipe(sigInput)
                    if (!pqcOk) return GroupInviteResolution()
                    CallPrivacyPreferencesManager.markPeerV2GroupHostPinned(context, hostAccountId)
                } else {
                    // Reject V1 downgrade once this host has sent a verified ML-DSA-44 LQGI v2 invite
                    if (CallPrivacyPreferencesManager.isPeerV2GroupHostPinned(context, hostAccountId)) {
                        return GroupInviteResolution()
                    }
                    val sigInput = ByteArray(INVITE_MAGIC.length + body.size)
                    System.arraycopy(INVITE_MAGIC.toByteArray(StandardCharsets.UTF_8), 0, sigInput, 0, INVITE_MAGIC.length)
                    System.arraycopy(body, 0, sigInput, INVITE_MAGIC.length, body.size)
                    val sigOk = Curve25519Engine.verifyEd25519(sigInput, edSig, peerEd25519)
                    SecureZeroizer.wipe(sigInput)
                    if (!sigOk) return GroupInviteResolution()
                }

                GroupInviteResolution(
                    invite = VerifiedGroupInvite(
                        callId = callId,
                        groupId = groupId,
                        hostAccountId = hostAccountId,
                        groupTitle = groupTitle,
                        isVideo = isVideo,
                        issuedAtEpochMs = issuedAtMs
                    )
                )
            } catch (_: DatabaseAuthRequiredException) {
                GroupInviteResolution(lockedUntilUnlock = true)
            } catch (_: Exception) {
                GroupInviteResolution()
            }
        }
    }

    @Serializable
    data class GroupJoinHelloPayload(
        val callId: String,
        val slot: String,
        val accountId: String,
        val displayName: String,
        val x25519PubB64: String,
        val mlKemPubB64: String,
        val mlDsaPubB64: String,
        val signatureB64: String
    )

    @Serializable
    data class SlotLeafDescriptor(
        val leafIndex: Int,
        val slot: String,
        val accountId: String,
        val displayName: String,
        val x25519PubB64: String,
        val mlKemPubB64: String
    )

    @Serializable
    data class CopathEncapWire(
        val targetNodeIndex: Int,
        val ephemeralDhPubB64: String,
        val kemCiphertextB64: String,
        val encryptedPathSecretB64: String
    )

    @Serializable
    data class GroupCommitWire(
        val groupId: String,
        val callId: String,
        val leaderSlot: String,
        val targetEpoch: Long,
        val senderLeafIndex: Int,
        val evictedSlot: String? = null,
        val evictedLeafIndex: Int? = null,
        val roster: List<SlotLeafDescriptor>,
        val copathEncapsulations: List<CopathEncapWire>,
        val confirmationTagB64: String,
        val leaderMlDsaPubB64: String,
        val signatureB64: String
    )

    @Serializable
    data class GroupWelcomePlain(
        val callId: String,
        val groupId: String,
        val assignedLeafIndex: Int,
        val epochStateB64: String,
        val serializedTreeNodesB64: List<TreeNodeWire>,
        val roster: List<SlotLeafDescriptor>
    )

    @Serializable
    data class TreeNodeWire(
        val nodeIndex: Int,
        val isBlank: Boolean,
        val dhPubB64: String? = null,
        val kemPubB64: String? = null,
        val nodeHashB64: String? = null
    )

    @Serializable
    data class GroupWelcomeEnvelope(
        val callId: String,
        val targetSlot: String,
        val targetEpoch: Long,
        val ephemeralX25519PubB64: String,
        val kemCiphertextB64: String,
        val encryptedWelcomeB64: String,
        val leaderMlDsaPubB64: String,
        val signatureB64: String
    )

    data class DerivedGroupMediaSecrets(
        val epoch: Long,
        val mediaSFrameRootKey: ByteArray,
        val mediaRatchetSalt: ByteArray,
        val signalingKey: ByteArray,
        val activeSlots: List<String>
    ) {
        fun wipe() {
            SecureZeroizer.wipe(mediaSFrameRootKey)
            SecureZeroizer.wipe(mediaRatchetSalt)
            SecureZeroizer.wipe(signalingKey)
        }
    }

    private data class MemberLeafEntry(
        val leafIndex: Int,
        val slot: String,
        val accountId: String,
        val displayName: String,
        val x25519Pub: ByteArray,
        val mlKemPub: ByteArray,
        val localDhPriv: ByteArray? = null,
        val localKemPriv: ByteArray? = null
    )

    private val engine = PqTreeKemEngine()
    private val stateLock = Any()

    private val localDhPair = Curve25519Engine.generateX25519KeyPair(CSPRNG)
    private val localKemPair = MlKemEngine.generateKeyPair(CSPRNG)

    private var activeTree: TreeKemTree? = null
    private var currentEpochState: GroupEpochState? = null
    private val memberRoster = LinkedHashMap<String, MemberLeafEntry>() // slot -> entry
    private data class CachedWelcome(
        val epoch: Long,
        val dhPubB64: String,
        val kemPubB64: String,
        val envelope: GroupWelcomeEnvelope
    )
    private val lastWelcomeBySlot = HashMap<String, CachedWelcome>()
    private var nextLeafSeq = 0

    fun isLeader(): Boolean {
        synchronized(stateLock) {
            if (localSlot == "HOST" && memberRoster.containsKey("HOST")) return true
            val minSlot = memberRoster.values.minByOrNull { it.leafIndex }?.slot
            return minSlot == localSlot
        }
    }

    fun isLeaderOrSuccessionAfter(departedSlot: String): Boolean {
        synchronized(stateLock) {
            if (localSlot == departedSlot) return false
            val remainingMinSlot = memberRoster.values
                .asSequence()
                .filter { it.slot != departedSlot }
                .minByOrNull { it.leafIndex }
                ?.slot
            return remainingMinSlot == localSlot
        }
    }

    fun getCurrentEpoch(): Long = synchronized(stateLock) { currentEpochState?.epoch ?: 0L }

    fun getRosterSlots(): List<String> = synchronized(stateLock) { memberRoster.keys.toList() }

    fun getSlotDisplayName(slot: String): String? = synchronized(stateLock) { memberRoster[slot]?.displayName }

    fun getSlotAccountId(slot: String): String? = synchronized(stateLock) { memberRoster[slot]?.accountId }

    fun initAsHost(context: Context): DerivedGroupMediaSecrets {
        synchronized(stateLock) {
            val genesisSalt = loadOptionalGroupRendezvousSeed(context) ?: ByteArray(32).also { CSPRNG.nextBytes(it) }
            val selfEntry = MemberLeafEntry(
                leafIndex = 0,
                slot = localSlot,
                accountId = localAccountId,
                displayName = localDisplayName,
                x25519Pub = localDhPair.publicKey,
                mlKemPub = localKemPair.publicKey,
                localDhPriv = localDhPair.privateKey,
                localKemPriv = localKemPair.privateKey
            )
            memberRoster[localSlot] = selfEntry
            nextLeafSeq = 1

            val initResult = createTreeAndEpochFromRosterLocked(seedOverride = genesisSalt)
            activeTree = initResult.tree
            currentEpochState = initResult.epochState
            return deriveEpochSecretsLocked(initResult.epochState)
        }
    }

    fun buildSignedJoinHello(): GroupJoinHelloPayload {
        val transcript = "$callId|$localSlot|$localAccountId|".toByteArray(StandardCharsets.UTF_8) +
            localDhPair.publicKey + localKemPair.publicKey
        val sig = MlDsaEngine.sign(transcript, localMlDsaPrivateKey, localMlDsaPublicKey)
        val b64 = Base64.getEncoder()
        return GroupJoinHelloPayload(
            callId = callId,
            slot = localSlot,
            accountId = localAccountId,
            displayName = localDisplayName,
            x25519PubB64 = b64.encodeToString(localDhPair.publicKey),
            mlKemPubB64 = b64.encodeToString(localKemPair.publicKey),
            mlDsaPubB64 = b64.encodeToString(localMlDsaPublicKey),
            signatureB64 = b64.encodeToString(sig)
        )
    }

    /**
     * Leader handles a new participant joining: verifies ML-DSA-44 identity signature, adds their
     * leaf to the TreeKEM roster, advances epoch + 1, and emits:
     * - Encrypted pairwise `GroupWelcomeEnvelope` for the new participant
     * - Signed broadcast `GroupCommitWire` for existing participants + updated local media secrets
     */
    fun handleLeaderJoinMember(
        context: Context,
        hello: GroupJoinHelloPayload
    ): Triple<GroupWelcomeEnvelope, GroupCommitWire?, DerivedGroupMediaSecrets> {
        verifyJoinHelloSignature(context, hello)
        val b64d = Base64.getDecoder()
        val peerDhPub = b64d.decode(hello.x25519PubB64.trim())
        val peerKemPub = b64d.decode(hello.mlKemPubB64.trim())

        synchronized(stateLock) {
            val prevEpoch = currentEpochState
            val existingEntry = memberRoster[hello.slot]
            val cached = lastWelcomeBySlot[hello.slot]
            if (prevEpoch != null && existingEntry != null && cached != null &&
                cached.epoch == prevEpoch.epoch &&
                existingEntry.accountId == hello.accountId &&
                cached.dhPubB64 == hello.x25519PubB64.trim() &&
                cached.kemPubB64 == hello.mlKemPubB64.trim()
            ) {
                return Triple(cached.envelope, null, deriveEpochSecretsLocked(prevEpoch))
            }

            lastWelcomeBySlot.clear()
            val previouslyActiveSlots = memberRoster.keys.filter { it != localSlot && it != hello.slot }
            val assignedLeaf = memberRoster[hello.slot]?.leafIndex ?: nextLeafSeq++
            memberRoster[hello.slot] = MemberLeafEntry(
                leafIndex = assignedLeaf,
                slot = hello.slot,
                accountId = hello.accountId,
                displayName = hello.displayName.ifBlank { hello.slot },
                x25519Pub = peerDhPub,
                mlKemPub = peerKemPub
            )

            val tree = rebuildTreeFromRosterLocked()
            val newEpochState: GroupEpochState
            val commitWire: GroupCommitWire?

            if (prevEpoch == null) {
                val base = PqTreeKemEngine.createGenesisEpoch("$groupId:$callId")
                val myLeaf = memberRoster[localSlot]!!.leafIndex
                val commit = engine.update(tree, myLeaf, base)
                newEpochState = engine.applyCommit(tree, commit, myLeaf, base)
                commitWire = if (previouslyActiveSlots.isNotEmpty()) buildCommitWireLocked(commit, null) else null
            } else {
                val myLeaf = memberRoster[localSlot]!!.leafIndex
                val commit = engine.update(tree, myLeaf, prevEpoch)
                newEpochState = engine.applyCommit(tree, commit, myLeaf, prevEpoch)
                commitWire = if (previouslyActiveSlots.isNotEmpty()) buildCommitWireLocked(commit, null) else null
            }

            activeTree = tree
            currentEpochState = newEpochState

            val welcome = buildEncryptedWelcomeLocked(
                targetSlot = hello.slot,
                targetDhPub = peerDhPub,
                targetKemPub = peerKemPub,
                assignedLeaf = assignedLeaf,
                epochState = newEpochState,
                tree = tree
            )
            lastWelcomeBySlot[hello.slot] = CachedWelcome(
                epoch = newEpochState.epoch,
                dhPubB64 = hello.x25519PubB64.trim(),
                kemPubB64 = hello.mlKemPubB64.trim(),
                envelope = welcome
            )
            return Triple(welcome, commitWire, deriveEpochSecretsLocked(newEpochState))
        }
    }

    /**
     * Joiner decrypts Leader's PQ-sealed `GroupWelcomeEnvelope`, verifies Leader's ML-DSA-44 signature
     * against the pinned host identity key, hydrates `TreeKemTree` + `GroupEpochState` + member roster,
     * and derives initial SFrame keys.
     */
    fun applyWelcomeEnvelope(
        context: Context,
        envelope: GroupWelcomeEnvelope,
        expectedHostAccountId: String? = null
    ): DerivedGroupMediaSecrets {
        require(envelope.callId == callId && envelope.targetSlot == localSlot) {
            "Welcome envelope mismatch for slot=$localSlot"
        }
        val b64d = Base64.getDecoder()
        val ephDhPub = b64d.decode(envelope.ephemeralX25519PubB64.trim())
        val kemCt = b64d.decode(envelope.kemCiphertextB64.trim())
        val encryptedWelcome = b64d.decode(envelope.encryptedWelcomeB64.trim())
        val leaderDsaPub = b64d.decode(envelope.leaderMlDsaPubB64.trim())
        val sig = b64d.decode(envelope.signatureB64.trim())

        val sigTranscript = buildWelcomeTranscript(
            envelope.callId,
            envelope.targetSlot,
            envelope.targetEpoch,
            ephDhPub,
            kemCt,
            encryptedWelcome
        )
        require(MlDsaEngine.verify(sigTranscript, sig, leaderDsaPub)) {
            "Forged GroupWelcomeEnvelope ML-DSA-44 signature rejected."
        }

        val dhSecret = Curve25519Engine.computeSharedSecret(localDhPair.privateKey, ephDhPub)
        val kemSecret = MlKemEngine.decapsulate(kemCt, localKemPair.privateKey)
        val wrapKey = PqTreeKemEngine.hkdfSha3_512(dhSecret, kemSecret, "LITHOQ-GROUP-CALL-WELCOME-V1", 32)
        val plainBytes = try {
            val bb = ByteBuffer.wrap(encryptedWelcome)
            val iv = ByteArray(12).also { bb.get(it) }
            val ct = ByteArray(bb.remaining()).also { bb.get(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(wrapKey, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD("$callId|$localSlot|${envelope.targetEpoch}".toByteArray(StandardCharsets.UTF_8))
            cipher.doFinal(ct)
        } finally {
            SecureZeroizer.wipe(dhSecret)
            SecureZeroizer.wipe(kemSecret)
            SecureZeroizer.wipe(wrapKey)
        }

        val plain = JSON.decodeFromString<GroupWelcomePlain>(String(plainBytes, StandardCharsets.UTF_8))
        val hostEntry = plain.roster.minByOrNull { it.leafIndex }
        if (!expectedHostAccountId.isNullOrBlank() && hostEntry != null) {
            require(hostEntry.accountId.equals(expectedHostAccountId.trim(), ignoreCase = true)) {
                "Group Welcome host identity mismatch."
            }
        }
        verifyPinnedAccountMlDsaKey(context, expectedHostAccountId ?: hostEntry?.accountId, leaderDsaPub)
        val epochState = GroupEpochState.deserialize(b64d.decode(plain.epochStateB64))

        synchronized(stateLock) {
            memberRoster.clear()
            nextLeafSeq = (plain.roster.maxOfOrNull { it.leafIndex } ?: 0) + 1
            for (item in plain.roster) {
                val isSelf = item.slot == localSlot
                memberRoster[item.slot] = MemberLeafEntry(
                    leafIndex = item.leafIndex,
                    slot = item.slot,
                    accountId = item.accountId,
                    displayName = item.displayName,
                    x25519Pub = b64d.decode(item.x25519PubB64),
                    mlKemPub = b64d.decode(item.mlKemPubB64),
                    localDhPriv = if (isSelf) localDhPair.privateKey else null,
                    localKemPriv = if (isSelf) localKemPair.privateKey else null
                )
            }

            val tree = rebuildTreeFromRosterLocked()
            for (n in plain.serializedTreeNodesB64) {
                if (n.nodeIndex in 0 until tree.treeSize && n.nodeIndex % 2 == 1) {
                    if (n.isBlank) {
                        tree.blankNode(n.nodeIndex)
                    } else if (n.dhPubB64 != null && n.kemPubB64 != null) {
                        tree.getNode(n.nodeIndex).update(
                            dhPub = b64d.decode(n.dhPubB64),
                            dhPriv = null,
                            kemPub = b64d.decode(n.kemPubB64),
                            kemPriv = null,
                            hash = n.nodeHashB64?.let { b64d.decode(it) }
                        )
                    }
                }
            }
            activeTree = tree
            currentEpochState = epochState
            return deriveEpochSecretsLocked(epochState)
        }
    }

    /**
     * Leader evicts a departed or kicked participant via `PqTreeKemEngine.evict` + advances epoch.
     */
    fun leaderEvictParticipant(leftSlot: String): Pair<GroupCommitWire, DerivedGroupMediaSecrets>? {
        synchronized(stateLock) {
            lastWelcomeBySlot.clear()
            val prevEpoch = currentEpochState ?: return null
            val targetEntry = memberRoster.remove(leftSlot) ?: return null
            val tree = activeTree ?: rebuildTreeFromRosterLocked()
            val myLeaf = memberRoster[localSlot]?.leafIndex ?: return null

            val commit = if (memberRoster.isNotEmpty() && targetEntry.leafIndex < tree.numLeaves) {
                engine.evict(tree, myLeaf, targetEntry.leafIndex, prevEpoch)
            } else {
                engine.update(tree, myLeaf, prevEpoch)
            }
            val nextEpochState = engine.applyCommit(tree, commit, myLeaf, prevEpoch)
            currentEpochState = nextEpochState
            val wire = buildCommitWireLocked(
                commit = commit,
                evictedSlot = leftSlot,
                evictedLeafIndex = targetEntry.leafIndex
            )
            return wire to deriveEpochSecretsLocked(nextEpochState)
        }
    }

    /**
     * Applies an incoming signed `GroupCommitWire` from the group epoch leader (member join or eviction)
     * and rotates local SFrame keys immediately.
     */
    fun applyCommitWire(context: Context, commitWire: GroupCommitWire): DerivedGroupMediaSecrets {
        val b64d = Base64.getDecoder()
        val leaderDsaPub = b64d.decode(commitWire.leaderMlDsaPubB64.trim())
        val sig = b64d.decode(commitWire.signatureB64.trim())
        val transcript = buildCommitTranscript(commitWire)
        require(MlDsaEngine.verify(transcript, sig, leaderDsaPub)) {
            "Forged GroupCommitWire ML-DSA-44 signature rejected."
        }

        synchronized(stateLock) {
            val prevEpoch = currentEpochState ?: error("Cannot apply commit before Welcome.")
            if (commitWire.targetEpoch <= prevEpoch.epoch) {
                return deriveEpochSecretsLocked(prevEpoch)
            }

            val expectedLeaderSlot = if (!commitWire.evictedSlot.isNullOrBlank()) {
                memberRoster.values
                    .asSequence()
                    .filter { it.slot != commitWire.evictedSlot }
                    .minByOrNull { it.leafIndex }
                    ?.slot
            } else {
                if (memberRoster.containsKey("HOST")) "HOST"
                else memberRoster.values.minByOrNull { it.leafIndex }?.slot
            }
            if (expectedLeaderSlot != null) {
                require(commitWire.leaderSlot == expectedLeaderSlot) {
                    "Unauthorized TreeKEM commit leader ${commitWire.leaderSlot}; expected $expectedLeaderSlot."
                }
            }
            val leaderAccountId = memberRoster[commitWire.leaderSlot]?.accountId
                ?: commitWire.roster.firstOrNull { it.slot == commitWire.leaderSlot }?.accountId
            verifyPinnedAccountMlDsaKey(context, leaderAccountId, leaderDsaPub)

            if (!commitWire.evictedSlot.isNullOrBlank()) {
                memberRoster.remove(commitWire.evictedSlot)
            } else {
                for (desc in commitWire.roster) {
                    memberRoster[desc.slot] = MemberLeafEntry(
                        leafIndex = desc.leafIndex,
                        slot = desc.slot,
                        accountId = desc.accountId,
                        displayName = desc.displayName,
                        x25519Pub = b64d.decode(desc.x25519PubB64),
                        mlKemPub = b64d.decode(desc.mlKemPubB64),
                        localDhPriv = if (desc.slot == localSlot) localDhPair.privateKey else null,
                        localKemPriv = if (desc.slot == localSlot) localKemPair.privateKey else null
                    )
                }
            }

            var tree = activeTree
            if (commitWire.evictedSlot.isNullOrBlank() || tree == null) {
                tree = rebuildTreeFromRosterLocked()
                activeTree = tree
            } else {
                val maxLeaf = (commitWire.roster.maxOfOrNull { it.leafIndex } ?: 0)
                    .coerceAtLeast(memberRoster.values.maxOfOrNull { it.leafIndex } ?: 0)
                if (maxLeaf + 1 > tree.numLeaves) {
                    tree = rebuildTreeFromRosterLocked()
                    activeTree = tree
                }
                val evictedIdx = commitWire.evictedLeafIndex
                if (evictedIdx != null && evictedIdx < tree.numLeaves) {
                    val targetNodeIdx = TreeKemTree.leafToNodeIndex(evictedIdx)
                    tree.blankNode(targetNodeIdx)
                    var curr = targetNodeIdx
                    while (curr != tree.rootIndex) {
                        val p = tree.parent(curr)
                        tree.blankNode(p)
                        curr = p
                    }
                }
            }

            val domainCommit = GroupCommit(
                groupId = commitWire.groupId,
                targetEpoch = commitWire.targetEpoch,
                senderLeafIndex = commitWire.senderLeafIndex,
                copathEncapsulations = commitWire.copathEncapsulations.map {
                    CopathEncapsulation(
                        targetNodeIndex = it.targetNodeIndex,
                        ephemeralDhPublicKey = b64d.decode(it.ephemeralDhPubB64),
                        kemCiphertext = b64d.decode(it.kemCiphertextB64),
                        encryptedPathSecret = b64d.decode(it.encryptedPathSecretB64)
                    )
                },
                confirmationTag = b64d.decode(commitWire.confirmationTagB64)
            )
            val myLeaf = memberRoster[localSlot]?.leafIndex
                ?: error("Local slot $localSlot evicted from group call.")
            val nextEpochState = engine.applyCommit(tree, domainCommit, myLeaf, prevEpoch)
            currentEpochState = nextEpochState
            return deriveEpochSecretsLocked(nextEpochState)
        }
    }

    fun wipe() {
        synchronized(stateLock) {
            currentEpochState?.zeroize()
            currentEpochState = null
            memberRoster.clear()
            lastWelcomeBySlot.clear()
            SecureZeroizer.wipe(localDhPair.privateKey)
            SecureZeroizer.wipe(localKemPair.privateKey)
        }
    }

    private fun loadOptionalGroupRendezvousSeed(context: Context): ByteArray? {
        return try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            GroupTreeKemDao(db).getEpochSession(groupId)?.groupRendezvousSeed?.takeIf { it.size == 32 }
        } catch (_: Exception) {
            null
        }
    }

    private fun verifyJoinHelloSignature(context: Context, hello: GroupJoinHelloPayload) {
        val b64d = Base64.getDecoder()
        val dhPub = b64d.decode(hello.x25519PubB64.trim())
        val kemPub = b64d.decode(hello.mlKemPubB64.trim())
        val dsaPub = b64d.decode(hello.mlDsaPubB64.trim())
        val sig = b64d.decode(hello.signatureB64.trim())

        val transcript = "$callId|${hello.slot}|${hello.accountId}|".toByteArray(StandardCharsets.UTF_8) + dhPub + kemPub
        require(MlDsaEngine.verify(transcript, sig, dsaPub)) {
            "Invalid ML-DSA-44 signature on group call join from ${hello.slot}."
        }
        verifyPinnedAccountMlDsaKey(context, hello.accountId, dsaPub)
    }

    private fun verifyPinnedAccountMlDsaKey(context: Context, accountId: String?, candidateDsaPub: ByteArray) {
        if (accountId.isNullOrBlank()) return
        try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val pinned = PeerIdentityTrustDao(db).getPeerTrust(accountId.trim())?.pqcIdentityKeyPublic
            if (pinned != null && pinned.isNotEmpty()) {
                require(pinned.contentEquals(candidateDsaPub)) {
                    "Key pinning mismatch for group call participant $accountId."
                }
            }
        } catch (_: DatabaseAuthRequiredException) {
        }
    }

    private fun rebuildTreeFromRosterLocked(): TreeKemTree {
        val maxLeaf = memberRoster.values.maxOfOrNull { it.leafIndex } ?: 0
        val tree = TreeKemTree((maxLeaf + 1).coerceAtLeast(1))
        for (entry in memberRoster.values) {
            val nodeIdx = TreeKemTree.leafToNodeIndex(entry.leafIndex)
            val nodeHash = PqTreeKemEngine.computeNodeHash(entry.x25519Pub, entry.mlKemPub)
            tree.setNode(
                nodeIdx,
                TreeKemNode(
                    nodeIndex = nodeIdx,
                    isBlank = false,
                    dhPublicKey = entry.x25519Pub,
                    dhPrivateKey = entry.localDhPriv,
                    kemPublicKey = entry.mlKemPub,
                    kemPrivateKey = entry.localKemPriv,
                    nodeHash = nodeHash
                )
            )
        }
        return tree
    }

    private fun createTreeAndEpochFromRosterLocked(seedOverride: ByteArray): app.platform.client.core.crypto.ratchet.GroupInitResult {
        val tree = rebuildTreeFromRosterLocked()
        val base = PqTreeKemEngine.createGenesisEpoch("$groupId:$callId", seedOverride)
        val commit = engine.update(tree, 0, base)
        val epoch1 = engine.applyCommit(tree, commit, 0, base)
        return app.platform.client.core.crypto.ratchet.GroupInitResult(tree, epoch1, commit)
    }

    private fun buildEncryptedWelcomeLocked(
        targetSlot: String,
        targetDhPub: ByteArray,
        targetKemPub: ByteArray,
        assignedLeaf: Int,
        epochState: GroupEpochState,
        tree: TreeKemTree
    ): GroupWelcomeEnvelope {
        val b64 = Base64.getEncoder()
        val treeNodesWire = (0 until tree.treeSize)
            .filter { idx -> idx % 2 == 1 && !tree.getNode(idx).isBlank }
            .map { idx ->
                val n = tree.getNode(idx)
                TreeNodeWire(
                    nodeIndex = idx,
                    isBlank = n.isBlank,
                    dhPubB64 = n.dhPublicKey?.let { b64.encodeToString(it) },
                    kemPubB64 = n.kemPublicKey?.let { b64.encodeToString(it) },
                    nodeHashB64 = n.nodeHash?.let { b64.encodeToString(it) }
                )
            }
        val plain = GroupWelcomePlain(
            callId = callId,
            groupId = groupId,
            assignedLeafIndex = assignedLeaf,
            epochStateB64 = b64.encodeToString(epochState.serialize()),
            serializedTreeNodesB64 = treeNodesWire,
            roster = buildRosterWireLocked()
        )
        val plainBytes = JSON.encodeToString(plain).toByteArray(StandardCharsets.UTF_8)

        val ephDh = Curve25519Engine.generateX25519KeyPair(CSPRNG)
        val dhSecret = Curve25519Engine.computeSharedSecret(ephDh.privateKey, targetDhPub)
        val kemEncap = MlKemEngine.encapsulate(targetKemPub, CSPRNG)
        val wrapKey = PqTreeKemEngine.hkdfSha3_512(dhSecret, kemEncap.sharedSecret, "LITHOQ-GROUP-CALL-WELCOME-V1", 32)
        val iv = ByteArray(12).also { CSPRNG.nextBytes(it) }
        val sealedPayload = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(wrapKey, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD("$callId|$targetSlot|${epochState.epoch}".toByteArray(StandardCharsets.UTF_8))
            val ct = cipher.doFinal(plainBytes)
            ByteBuffer.allocate(iv.size + ct.size).put(iv).put(ct).array()
        } finally {
            SecureZeroizer.wipe(ephDh.privateKey)
            SecureZeroizer.wipe(dhSecret)
            SecureZeroizer.wipe(kemEncap.sharedSecret)
            SecureZeroizer.wipe(wrapKey)
            SecureZeroizer.wipe(plainBytes)
        }

        val transcript = buildWelcomeTranscript(callId, targetSlot, epochState.epoch, ephDh.publicKey, kemEncap.cipherText, sealedPayload)
        val sig = MlDsaEngine.sign(transcript, localMlDsaPrivateKey, localMlDsaPublicKey)

        return GroupWelcomeEnvelope(
            callId = callId,
            targetSlot = targetSlot,
            targetEpoch = epochState.epoch,
            ephemeralX25519PubB64 = b64.encodeToString(ephDh.publicKey),
            kemCiphertextB64 = b64.encodeToString(kemEncap.cipherText),
            encryptedWelcomeB64 = b64.encodeToString(sealedPayload),
            leaderMlDsaPubB64 = b64.encodeToString(localMlDsaPublicKey),
            signatureB64 = b64.encodeToString(sig)
        )
    }

    private fun buildCommitWireLocked(
        commit: GroupCommit,
        evictedSlot: String?,
        evictedLeafIndex: Int? = null
    ): GroupCommitWire {
        val b64 = Base64.getEncoder()
        val encaps = commit.copathEncapsulations.map {
            CopathEncapWire(
                targetNodeIndex = it.targetNodeIndex,
                ephemeralDhPubB64 = b64.encodeToString(it.ephemeralDhPublicKey),
                kemCiphertextB64 = b64.encodeToString(it.kemCiphertext),
                encryptedPathSecretB64 = b64.encodeToString(it.encryptedPathSecret)
            )
        }
        val unsigned = GroupCommitWire(
            groupId = commit.groupId,
            callId = callId,
            leaderSlot = localSlot,
            targetEpoch = commit.targetEpoch,
            senderLeafIndex = commit.senderLeafIndex,
            evictedSlot = evictedSlot,
            evictedLeafIndex = evictedLeafIndex,
            roster = buildRosterWireLocked(),
            copathEncapsulations = encaps,
            confirmationTagB64 = b64.encodeToString(commit.confirmationTag),
            leaderMlDsaPubB64 = b64.encodeToString(localMlDsaPublicKey),
            signatureB64 = ""
        )
        val sig = MlDsaEngine.sign(buildCommitTranscript(unsigned), localMlDsaPrivateKey, localMlDsaPublicKey)
        return unsigned.copy(signatureB64 = b64.encodeToString(sig))
    }

    private fun buildRosterWireLocked(): List<SlotLeafDescriptor> {
        val b64 = Base64.getEncoder()
        return memberRoster.values.sortedBy { it.leafIndex }.map { e ->
            SlotLeafDescriptor(
                leafIndex = e.leafIndex,
                slot = e.slot,
                accountId = e.accountId,
                displayName = e.displayName,
                x25519PubB64 = b64.encodeToString(e.x25519Pub),
                mlKemPubB64 = b64.encodeToString(e.mlKemPub)
            )
        }
    }

    private fun deriveEpochSecretsLocked(epochState: GroupEpochState): DerivedGroupMediaSecrets {
        val mediaRoot = PqTreeKemEngine.hkdfSha3_512(
            epochState.groupAppKey,
            "$callId|${epochState.epoch}".toByteArray(StandardCharsets.UTF_8),
            "CALL-SFRAME-MEDIA-V1",
            32
        )
        val ratchetSalt = PqTreeKemEngine.hkdfSha3_512(
            epochState.groupAppKey,
            "$callId|${epochState.epoch}".toByteArray(StandardCharsets.UTF_8),
            "CALL-SFRAME-SALT-V1",
            32
        )
        val sigKey = PqTreeKemEngine.hkdfSha3_512(
            epochState.groupAppKey,
            "$callId|${epochState.epoch}".toByteArray(StandardCharsets.UTF_8),
            "CALL-SIGNALING-V1",
            32
        )
        return DerivedGroupMediaSecrets(
            epoch = epochState.epoch,
            mediaSFrameRootKey = mediaRoot,
            mediaRatchetSalt = ratchetSalt,
            signalingKey = sigKey,
            activeSlots = memberRoster.keys.toList()
        )
    }

    private fun buildWelcomeTranscript(
        callId: String,
        targetSlot: String,
        epoch: Long,
        ephDh: ByteArray,
        kemCt: ByteArray,
        sealedPayload: ByteArray
    ): ByteArray {
        return "$callId|$targetSlot|$epoch|".toByteArray(StandardCharsets.UTF_8) + ephDh + kemCt + sealedPayload
    }

    private fun buildCommitTranscript(commit: GroupCommitWire): ByteArray {
        return "${commit.callId}|${commit.groupId}|${commit.leaderSlot}|${commit.targetEpoch}|${commit.evictedSlot.orEmpty()}|${commit.confirmationTagB64}".toByteArray(StandardCharsets.UTF_8)
    }
}
