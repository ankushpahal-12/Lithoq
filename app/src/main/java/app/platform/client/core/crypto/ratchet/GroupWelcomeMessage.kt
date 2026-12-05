package app.platform.client.core.crypto.ratchet

import app.platform.client.core.crypto.SovereignAvatarCrypto
import app.platform.client.core.database.dao.GroupPolicyRecord
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

data class GroupMemberDto(
    val accountId: String,
    val displayName: String,
    val username: String,
    val role: String,
    val initials: String = "",
    val avatarBgColor: Long = 0xFF1E758CL,
    val avatarTextColor: Long = 0xFFFFFFFFL
)

/**
 * Sovereign TreeKEM MLS Group Welcome Envelope.
 * Transmitted securely as an anonymous 4KB frame (FrameType.GROUP_WELCOME) to a new member's
 * blind dead-drop mailbox, encapsulating the path secret required to derive Genesis Root and Epoch 1.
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
    val groupAvatarDescriptor: SovereignAvatarCrypto.AvatarDescriptor? = null
) {
    fun serialize(): ByteArray {
        ByteArrayOutputStream().use { baos ->
            DataOutputStream(baos).use { dos ->
                val formatVersion = if (groupAvatarDescriptor != null) 0x02 else 0x01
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

                if (groupAvatarDescriptor != null) {
                    val descBytes = groupAvatarDescriptor.serialize()
                    dos.writeBoolean(true)
                    dos.writeInt(descBytes.size)
                    dos.write(descBytes)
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
                    if (version != 0x01.toByte() && version != 0x02.toByte()) {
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
                    val policies = if (hasPolicies) {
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

                    val groupAvatarDescriptor = if (version == 0x02.toByte() && dis.available() > 0 && dis.readBoolean()) {
                        val len = dis.readInt()
                        if (len in 1..65536) {
                            val descBytes = ByteArray(len).also { dis.readFully(it) }
                            SovereignAvatarCrypto.AvatarDescriptor.deserialize(descBytes)
                        } else null
                    } else null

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
                        groupAvatarDescriptor = groupAvatarDescriptor
                    )
                }
            }
        }
    }
}
