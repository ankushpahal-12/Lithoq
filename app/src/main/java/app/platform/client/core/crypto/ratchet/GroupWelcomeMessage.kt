package app.platform.client.core.crypto.ratchet

import app.platform.client.core.crypto.SovereignAvatarCrypto
import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.database.dao.GroupPolicyRecord
import app.platform.client.core.security.antiforensic.SecureZeroizer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

data class GroupMemberDto(
    val accountId: String,
    val displayName: String,
    val username: String,
    val role: String,
    val initials: String = "",
    val avatarBgColor: Long = 0xFF1E758CL,
    val avatarTextColor: Long = 0xFFFFFFFFL
)

data class GroupMemberKeyDto(
    val accountId: String,
    val ed25519PublicKey: ByteArray,
    val pqcIdentityKeyPublic: ByteArray? = null
)

/**
 * Sovereign TreeKEM MLS Group Welcome Envelope.
 * Transmitted securely as an anonymous frame (FrameType.GROUP_WELCOME) to a new member's
 * blind dead-drop mailbox, encapsulating the path secret required to derive Genesis Root and Epoch 1,
 * plus verified roster keys and the Creator's Post-Quantum ML-DSA-44 signature (V4).
 */
data class GroupWelcomeMessage(
    val groupId: String,
    val groupDisplayName: String,
    val creatorAccountId: String,
    val creatorDisplayName: String,
    val myLeafIndex: Int,
    val totalLeaves: Int,
    val copathEncapsulation: CopathEncapsulation,
    val confirmationTag: ByteArray,
    val roster: List<GroupMemberDto>,
    val policies: GroupPolicyRecord? = null,
    val groupAvatarDescriptor: SovereignAvatarCrypto.AvatarDescriptor? = null,
    val rosterKeys: List<GroupMemberKeyDto> = emptyList(),
    val creatorPqcIdentityKeyPublic: ByteArray? = null,
    val creatorMldsaSignature: ByteArray? = null
) {
    fun buildSignatureTranscript(): ByteArray {
        return ByteArrayOutputStream(512).use { baos ->
            DataOutputStream(baos).use { dos ->
                dos.write("LITHOQ_GROUP_WELCOME_V4:".toByteArray(StandardCharsets.UTF_8))
                dos.writeUTF(groupId)
                dos.writeUTF(groupDisplayName)
                dos.writeUTF(creatorAccountId)
                dos.writeUTF(creatorDisplayName)
                dos.writeInt(myLeafIndex)
                dos.writeInt(totalLeaves)

                dos.writeInt(copathEncapsulation.targetNodeIndex)
                dos.writeInt(copathEncapsulation.ephemeralDhPublicKey.size)
                dos.write(copathEncapsulation.ephemeralDhPublicKey)
                dos.writeInt(copathEncapsulation.kemCiphertext.size)
                dos.write(copathEncapsulation.kemCiphertext)
                dos.writeInt(copathEncapsulation.encryptedPathSecret.size)
                dos.write(copathEncapsulation.encryptedPathSecret)

                dos.writeInt(confirmationTag.size)
                dos.write(confirmationTag)

                dos.writeInt(roster.size)
                for (m in roster) {
                    dos.writeUTF(m.accountId)
                    dos.writeUTF(m.displayName)
                    dos.writeUTF(m.username)
                    dos.writeUTF(m.role)
                }

                if (policies != null) {
                    dos.writeBoolean(true)
                    dos.writeUTF(policies.addMemberRole)
                    dos.writeBoolean(policies.requireAdminApproval)
                    dos.writeUTF(policies.sendMessagesRole)
                    dos.writeUTF(policies.sendHistoryRole)
                    dos.writeUTF(policies.editSettingsRole)
                    dos.writeBoolean(policies.isConfidential)
                } else {
                    dos.writeBoolean(false)
                }

                if (groupAvatarDescriptor != null) {
                    val descBytes = groupAvatarDescriptor.serialize()
                    dos.writeBoolean(true)
                    dos.writeInt(descBytes.size)
                    dos.write(descBytes)
                } else {
                    dos.writeBoolean(false)
                }

                dos.writeInt(rosterKeys.size)
                for (k in rosterKeys) {
                    dos.writeUTF(k.accountId)
                    dos.writeInt(k.ed25519PublicKey.size)
                    dos.write(k.ed25519PublicKey)
                    val pqc = k.pqcIdentityKeyPublic ?: ByteArray(0)
                    dos.writeInt(pqc.size)
                    if (pqc.isNotEmpty()) dos.write(pqc)
                }

                dos.flush()
                baos.toByteArray()
            }
        }
    }

    fun withCreatorSignature(
        creatorPqcPublicKey: ByteArray,
        creatorMldsaPrivateKey: ByteArray
    ): GroupWelcomeMessage {
        require(creatorPqcPublicKey.isNotEmpty() && creatorMldsaPrivateKey.isNotEmpty()) {
            "Creator ML-DSA-44 keys are required to sign GroupWelcomeMessage."
        }
        val transcript = buildSignatureTranscript()
        val sig = try {
            MlDsaEngine.sign(
                message = transcript,
                privateKeyBytes = creatorMldsaPrivateKey,
                publicKeyBytes = creatorPqcPublicKey
            )
        } finally {
            SecureZeroizer.zeroize(transcript)
        }
        return copy(
            creatorPqcIdentityKeyPublic = creatorPqcPublicKey.copyOf(),
            creatorMldsaSignature = sig
        )
    }

    fun verifyCreatorSignature(expectedCreatorPqcPublicKey: ByteArray?): Boolean {
        val sig = creatorMldsaSignature?.takeIf { it.isNotEmpty() } ?: return false
        val trustedKey = expectedCreatorPqcPublicKey?.takeIf { it.isNotEmpty() } ?: return false
        val attachedKey = creatorPqcIdentityKeyPublic
        if (attachedKey != null && attachedKey.isNotEmpty() && !MessageDigest.isEqual(attachedKey, trustedKey)) {
            return false
        }
        val transcript = buildSignatureTranscript()
        return try {
            MlDsaEngine.verify(
                message = transcript,
                signature = sig,
                publicKeyBytes = trustedKey
            )
        } finally {
            SecureZeroizer.zeroize(transcript)
        }
    }

    fun serialize(): ByteArray {
        ByteArrayOutputStream().use { baos ->
            DataOutputStream(baos).use { dos ->
                val hasV4Fields = creatorMldsaSignature != null ||
                    creatorPqcIdentityKeyPublic != null ||
                    rosterKeys.isNotEmpty()
                val formatVersion = when {
                    hasV4Fields -> 0x04
                    policies?.isConfidential == true -> 0x03
                    groupAvatarDescriptor != null -> 0x02
                    else -> 0x01
                }
                dos.writeByte(formatVersion)
                dos.writeUTF(groupId)
                dos.writeUTF(groupDisplayName)
                dos.writeUTF(creatorAccountId)
                dos.writeUTF(creatorDisplayName)
                dos.writeInt(myLeafIndex)
                dos.writeInt(totalLeaves)

                // CopathEncapsulation
                dos.writeInt(copathEncapsulation.targetNodeIndex)
                dos.writeShort(copathEncapsulation.ephemeralDhPublicKey.size)
                dos.write(copathEncapsulation.ephemeralDhPublicKey)
                dos.writeShort(copathEncapsulation.kemCiphertext.size)
                dos.write(copathEncapsulation.kemCiphertext)
                dos.writeShort(copathEncapsulation.encryptedPathSecret.size)
                dos.write(copathEncapsulation.encryptedPathSecret)

                // Confirmation Tag (64 bytes)
                dos.writeShort(confirmationTag.size)
                dos.write(confirmationTag)

                // Squad Roster
                dos.writeInt(roster.size)
                for (m in roster) {
                    dos.writeUTF(m.accountId)
                    dos.writeUTF(m.displayName)
                    dos.writeUTF(m.username)
                    dos.writeUTF(m.role)
                    dos.writeUTF(m.initials)
                    dos.writeLong(m.avatarBgColor)
                    dos.writeLong(m.avatarTextColor)
                }

                // Group Policies
                if (policies != null) {
                    dos.writeBoolean(true)
                    dos.writeUTF(policies.addMemberRole)
                    dos.writeBoolean(policies.requireAdminApproval)
                    dos.writeUTF(policies.sendMessagesRole)
                    dos.writeUTF(policies.sendHistoryRole)
                    dos.writeUTF(policies.editSettingsRole)
                } else {
                    dos.writeBoolean(false)
                }

                if (formatVersion >= 0x02) {
                    if (groupAvatarDescriptor != null) {
                        val descBytes = groupAvatarDescriptor.serialize()
                        dos.writeBoolean(true)
                        dos.writeInt(descBytes.size)
                        dos.write(descBytes)
                    } else {
                        dos.writeBoolean(false)
                    }
                }
                if (formatVersion >= 0x03) {
                    dos.writeBoolean(policies?.isConfidential == true)
                }
                if (formatVersion >= 0x04) {
                    dos.writeInt(rosterKeys.size)
                    for (entry in rosterKeys) {
                        dos.writeUTF(entry.accountId)
                        dos.writeShort(entry.ed25519PublicKey.size)
                        if (entry.ed25519PublicKey.isNotEmpty()) {
                            dos.write(entry.ed25519PublicKey)
                        }
                        val pqcPub = entry.pqcIdentityKeyPublic ?: ByteArray(0)
                        dos.writeShort(pqcPub.size)
                        if (pqcPub.isNotEmpty()) {
                            dos.write(pqcPub)
                        }
                    }
                    val cPqc = creatorPqcIdentityKeyPublic ?: ByteArray(0)
                    dos.writeShort(cPqc.size)
                    if (cPqc.isNotEmpty()) dos.write(cPqc)
                    val cSig = creatorMldsaSignature ?: ByteArray(0)
                    dos.writeShort(cSig.size)
                    if (cSig.isNotEmpty()) dos.write(cSig)
                }

                dos.flush()
                return baos.toByteArray()
            }
        }
    }

    companion object {
        fun deserialize(bytes: ByteArray): GroupWelcomeMessage {
            ByteArrayInputStream(bytes).use { bais ->
                DataInputStream(bais).use { dis ->
                    val version = dis.readByte()
                    if (version !in 0x01..0x04) {
                        throw IllegalArgumentException("Unsupported GroupWelcome version: $version")
                    }
                    val groupId = dis.readUTF()
                    val groupDisplayName = dis.readUTF()
                    val creatorAccountId = dis.readUTF()
                    val creatorDisplayName = dis.readUTF()
                    val myLeafIndex = dis.readInt()
                    val totalLeaves = dis.readInt()

                    val targetNodeIndex = dis.readInt()
                    val dhPubLen = dis.readShort().toInt() and 0xFFFF
                    val dhPub = ByteArray(dhPubLen).also { dis.readFully(it) }
                    val kemCipherLen = dis.readShort().toInt() and 0xFFFF
                    val kemCipher = ByteArray(kemCipherLen).also { dis.readFully(it) }
                    val encPathLen = dis.readShort().toInt() and 0xFFFF
                    val encPath = ByteArray(encPathLen).also { dis.readFully(it) }
                    val copathEnc = CopathEncapsulation(targetNodeIndex, dhPub, kemCipher, encPath)

                    val tagLen = dis.readShort().toInt() and 0xFFFF
                    val tag = ByteArray(tagLen).also { dis.readFully(it) }

                    val rosterSize = dis.readInt()
                    require(rosterSize in 0..4096) { "Invalid GroupWelcome roster size: $rosterSize" }
                    val roster = mutableListOf<GroupMemberDto>()
                    for (i in 0 until rosterSize) {
                        roster.add(
                            GroupMemberDto(
                                accountId = dis.readUTF(),
                                displayName = dis.readUTF(),
                                username = dis.readUTF(),
                                role = dis.readUTF(),
                                initials = dis.readUTF(),
                                avatarBgColor = dis.readLong(),
                                avatarTextColor = dis.readLong()
                            )
                        )
                    }

                    val hasPolicies = dis.readBoolean()
                    val basePolicies = if (hasPolicies) {
                        GroupPolicyRecord(
                            groupId = groupId,
                            addMemberRole = dis.readUTF(),
                            requireAdminApproval = dis.readBoolean(),
                            sendMessagesRole = dis.readUTF(),
                            sendHistoryRole = dis.readUTF(),
                            editSettingsRole = dis.readUTF(),
                            updatedAt = System.currentTimeMillis()
                        )
                    } else null

                    val groupAvatarDescriptor = if (version >= 0x02.toByte() && dis.available() > 0 && dis.readBoolean()) {
                        val len = dis.readInt()
                        if (len in 1..65536) {
                            val descBytes = ByteArray(len).also { dis.readFully(it) }
                            SovereignAvatarCrypto.AvatarDescriptor.deserialize(descBytes)
                        } else null
                    } else null

                    val isConfidentialGroup = if (version >= 0x03.toByte() && dis.available() > 0) {
                        dis.readBoolean()
                    } else {
                        false
                    }
                    val policies = basePolicies?.copy(isConfidential = isConfidentialGroup)
                        ?: if (isConfidentialGroup) GroupPolicyRecord(groupId = groupId, isConfidential = true) else null

                    val rosterKeys = mutableListOf<GroupMemberKeyDto>()
                    var creatorPqcPub: ByteArray? = null
                    var creatorSig: ByteArray? = null
                    if (version >= 0x04.toByte() && dis.available() > 0) {
                        val keyCount = dis.readInt()
                        require(keyCount in 0..4096) { "Invalid GroupWelcome roster key count: $keyCount" }
                        for (i in 0 until keyCount) {
                            val memberId = dis.readUTF()
                            val edLen = dis.readShort().toInt() and 0xFFFF
                            require(edLen in 0..128) { "Invalid member Ed25519 key length: $edLen" }
                            val edBytes = ByteArray(edLen).also { if (edLen > 0) dis.readFully(it) }
                            val pqcLen = dis.readShort().toInt() and 0xFFFF
                            require(pqcLen in 0..4096) { "Invalid member PQC key length: $pqcLen" }
                            val pqcBytes = if (pqcLen > 0) ByteArray(pqcLen).also { dis.readFully(it) } else null
                            rosterKeys.add(GroupMemberKeyDto(memberId, edBytes, pqcBytes))
                        }
                        val creatorPqcLen = dis.readShort().toInt() and 0xFFFF
                        require(creatorPqcLen in 0..4096) { "Invalid creator PQC key length: $creatorPqcLen" }
                        creatorPqcPub = if (creatorPqcLen > 0) ByteArray(creatorPqcLen).also { dis.readFully(it) } else null

                        val creatorSigLen = dis.readShort().toInt() and 0xFFFF
                        require(creatorSigLen in 0..8192) { "Invalid creator signature length: $creatorSigLen" }
                        creatorSig = if (creatorSigLen > 0) ByteArray(creatorSigLen).also { dis.readFully(it) } else null
                    }

                    return GroupWelcomeMessage(
                        groupId = groupId,
                        groupDisplayName = groupDisplayName,
                        creatorAccountId = creatorAccountId,
                        creatorDisplayName = creatorDisplayName,
                        myLeafIndex = myLeafIndex,
                        totalLeaves = totalLeaves,
                        copathEncapsulation = copathEnc,
                        confirmationTag = tag,
                        roster = roster,
                        policies = policies,
                        groupAvatarDescriptor = groupAvatarDescriptor,
                        rosterKeys = rosterKeys,
                        creatorPqcIdentityKeyPublic = creatorPqcPub,
                        creatorMldsaSignature = creatorSig
                    )
                }
            }
        }
    }
}
