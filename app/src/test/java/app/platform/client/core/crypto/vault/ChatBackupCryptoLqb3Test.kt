package app.platform.client.core.crypto.vault

import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.crypto.pqc.MlKemEngine
import app.platform.client.core.crypto.transparency.ContinuityAndGossipCodec
import app.platform.client.core.database.dao.ContactRecord
import app.platform.client.core.database.dao.ConversationRecord
import app.platform.client.core.database.dao.MessageRecord
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class ChatBackupCryptoLqb3Test {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun sampleConversations() = listOf(
        ConversationRecord(
            conversationId = "conv-1",
            peerAccountId = "AC-PEER-1",
            peerUsername = "bob",
            peerDisplayName = "Bob",
            lastMessage = "Hello",
            lastTimestamp = 1_700_000_000_000L,
            unreadCount = 0,
            isPinned = false,
            isMuted = false,
            safetyNumber = "1234567890",
            isVerified = true
        )
    )

    private fun sampleMessages() = listOf(
        MessageRecord(
            messageId = "msg-1",
            conversationId = "conv-1",
            senderAccountId = "AC-LQB3-OWNER",
            recipientAccountId = "AC-PEER-1",
            content = "Post-quantum forward backup check",
            timestamp = 1_700_000_000_000L,
            status = "READ",
            isOutgoing = true,
            sequenceNumber = 1L
        )
    )

    private fun sampleContacts() = listOf(
        ContactRecord(
            lookupHash = ByteArray(32) { 0x01 },
            encryptedPayload = ByteArray(48) { 0x02 },
            recipientAccountId = "AC-PEER-1",
            safetyNumber = "1234567890",
            isVerified = true,
            updatedAt = 1_700_000_000_000L
        )
    )

    @Test
    fun encryptAndDecrypt_lqb3DerivesDistinctEpochKeysAndEnforcesSha3IntegrityAndAntiRollback() {
        val accountId = "AC-LQB3-OWNER"
        val masterKdk = ByteArray(32) { idx -> (idx + 17).toByte() }
        val conversations = sampleConversations()
        val messages = sampleMessages()
        val contacts = sampleContacts()

        val encV1 = ChatBackupCrypto.encryptChatArchive(
            accountId = accountId,
            conversations = conversations,
            messages = messages,
            contacts = contacts,
            chatBackupKey = masterKdk,
            backupVersion = 1L
        )
        val encV2 = ChatBackupCrypto.encryptChatArchive(
            accountId = accountId,
            conversations = conversations,
            messages = messages,
            contacts = contacts,
            chatBackupKey = masterKdk,
            backupVersion = 2L
        )

        assertEquals(ChatBackupCrypto.FORMAT_VERSION_V3, encV1.formatVersion)
        assertEquals(1L, encV1.backupVersion)
        assertEquals(128, encV1.blobSha3_512.length)
        assertNotEquals(encV1.epochNonceBase64, encV2.epochNonceBase64)
        assertNotEquals(encV1.encryptedChatBlobBase64, encV2.encryptedChatBlobBase64)

        val cek1 = ChatBackupCrypto.deriveEpochContentKey(
            masterKdk, accountId, 1L, Base64.getDecoder().decode(encV1.epochNonceBase64)
        )
        val cek2 = ChatBackupCrypto.deriveEpochContentKey(
            masterKdk, accountId, 2L, Base64.getDecoder().decode(encV2.epochNonceBase64)
        )
        assertFalse(cek1.contentEquals(cek2))

        val restored = ChatBackupCrypto.decryptChatArchive(
            accountId = accountId,
            encryptedChatBlobBase64 = encV1.encryptedChatBlobBase64,
            expectedSha256 = encV1.blobSha256,
            chatBackupKey = masterKdk,
            formatVersion = encV1.formatVersion,
            expectedBackupVersion = encV1.backupVersion,
            epochNonceBase64 = encV1.epochNonceBase64,
            expectedSha3_512 = encV1.blobSha3_512
        )
        assertEquals(3, restored.formatVersion)
        assertEquals(1, restored.messages.size)
        assertEquals("Post-quantum forward backup check", restored.messages[0].content)

        // Reject SHA3-512 tampering
        assertThrows(SecurityException::class.java) {
            ChatBackupCrypto.decryptChatArchive(
                accountId = accountId,
                encryptedChatBlobBase64 = encV1.encryptedChatBlobBase64,
                expectedSha256 = encV1.blobSha256,
                chatBackupKey = masterKdk,
                formatVersion = 3,
                expectedBackupVersion = 1L,
                epochNonceBase64 = encV1.epochNonceBase64,
                expectedSha3_512 = "0".repeat(128)
            )
        }

        // Reject version mismatch / rollback attempt (claiming encV1 blob is version 2)
        assertThrows(SecurityException::class.java) {
            ChatBackupCrypto.decryptChatArchive(
                accountId = accountId,
                encryptedChatBlobBase64 = encV1.encryptedChatBlobBase64,
                expectedSha256 = encV1.blobSha256,
                chatBackupKey = masterKdk,
                formatVersion = 3,
                expectedBackupVersion = 2L,
                epochNonceBase64 = encV1.epochNonceBase64,
                expectedSha3_512 = encV1.blobSha3_512
            )
        }

        // Reject downgrade of LQB3 blob onto legacy formatVersion=2 decoder path
        assertThrows(SecurityException::class.java) {
            ChatBackupCrypto.decryptChatArchive(
                accountId = accountId,
                encryptedChatBlobBase64 = encV1.encryptedChatBlobBase64,
                expectedSha256 = encV1.blobSha256,
                chatBackupKey = masterKdk,
                formatVersion = 2,
                expectedBackupVersion = 1L,
                epochNonceBase64 = null,
                expectedSha3_512 = null
            )
        }

        // Reject wrong accountId via AAD + CEK derivation
        assertThrows(AEADBadTagException::class.java) {
            ChatBackupCrypto.decryptChatArchive(
                accountId = "AC-OTHER-USER",
                encryptedChatBlobBase64 = encV1.encryptedChatBlobBase64,
                expectedSha256 = encV1.blobSha256,
                chatBackupKey = masterKdk,
                formatVersion = 3,
                expectedBackupVersion = 1L,
                epochNonceBase64 = encV1.epochNonceBase64,
                expectedSha3_512 = encV1.blobSha3_512
            )
        }
    }

    @Test
    fun decryptChatArchive_stillSupportsLegacyLqb2FormatForExistingBackups() {
        val accountId = "AC-LEGACY-V2"
        val key = ByteArray(32) { idx -> (idx + 55).toByte() }
        val b64 = Base64.getEncoder()
        val archive = ChatBackupCrypto.ChatBackupArchive(
            formatVersion = 2,
            accountId = accountId,
            exportedAtMillis = 1_700_000_000_000L,
            conversations = sampleConversations().map { c ->
                ChatBackupCrypto.BackupConversationDto(
                    conversationId = c.conversationId,
                    peerAccountId = c.peerAccountId,
                    peerUsername = c.peerUsername,
                    peerDisplayName = c.peerDisplayName,
                    lastMessage = c.lastMessage,
                    lastTimestamp = c.lastTimestamp,
                    unreadCount = c.unreadCount,
                    isPinned = c.isPinned,
                    isMuted = c.isMuted,
                    safetyNumber = c.safetyNumber,
                    isVerified = c.isVerified
                )
            },
            messages = sampleMessages().map { m ->
                ChatBackupCrypto.BackupMessageDto(
                    messageId = m.messageId,
                    conversationId = m.conversationId,
                    senderAccountId = m.senderAccountId,
                    recipientAccountId = m.recipientAccountId,
                    content = m.content,
                    timestamp = m.timestamp,
                    status = m.status,
                    isOutgoing = m.isOutgoing,
                    sequenceNumber = m.sequenceNumber
                )
            },
            contacts = sampleContacts().map { ct ->
                ChatBackupCrypto.BackupContactDto(
                    lookupHashBase64 = b64.encodeToString(ct.lookupHash),
                    encryptedPayloadBase64 = b64.encodeToString(ct.encryptedPayload),
                    recipientAccountId = ct.recipientAccountId,
                    safetyNumber = ct.safetyNumber,
                    isVerified = ct.isVerified,
                    updatedAt = ct.updatedAt
                )
            }
        )
        val rawJson = json.encodeToString(archive).toByteArray(StandardCharsets.UTF_8)
        val paddedLen = ChatBackupCrypto.computePaddedContainerSize(rawJson.size)
        val padded = ByteArray(paddedLen)
        val pbb = ByteBuffer.wrap(padded)
        pbb.put(byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'B'.code.toByte(), '2'.code.toByte()))
        pbb.putInt(rawJson.size)
        pbb.put(rawJson)
        pbb.put(0x80.toByte())

        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD("LITHOQ_CHAT_BACKUP_V2:$accountId".toByteArray(StandardCharsets.UTF_8))
        val ct = cipher.doFinal(padded)
        val blob = ByteBuffer.allocate(iv.size + ct.size).put(iv).put(ct).array()

        val decoded = ChatBackupCrypto.decryptChatArchive(
            accountId = accountId,
            encryptedChatBlobBase64 = Base64.getEncoder().encodeToString(blob),
            expectedSha256 = ChatBackupCrypto.sha256Hex(blob),
            chatBackupKey = key,
            formatVersion = 2
        )
        assertEquals(accountId, decoded.accountId)
        assertEquals(1, decoded.messages.size)
    }

    @Test
    fun signAndVerifyManifestV3_verifiesMlDsa44AndContinuityChainAndRejectsTampering() {
        val accountId = "AC-LQB3-SIG1"
        val deviceId = "device-mldsa-01"
        val b64 = Base64.getEncoder()

        val masterKp = MlDsaEngine.generateKeyPair()
        val deviceEdKp = Curve25519Engine.generateEd25519KeyPair()
        val deviceKyberKp = MlKemEngine.generateKeyPair()
        val deviceMldsaKp = MlDsaEngine.generateKeyPair()
        val continuitySigB64 = ContinuityAndGossipCodec.signDeviceContinuity(
            accountId = accountId,
            deviceId = deviceId,
            identityKeyPublic = deviceEdKp.publicKey,
            kyberIdentityKeyPublic = deviceKyberKp.publicKey,
            mlDsaPrivateKey = masterKp.privateKey,
            mlDsaPublicKey = masterKp.publicKey,
            pqcIdentityKeyPublic = deviceMldsaKp.publicKey
        )

        val masterKdk = ByteArray(32) { idx -> (idx + 71).toByte() }
        val enc = ChatBackupCrypto.encryptChatArchive(
            accountId = accountId,
            conversations = sampleConversations(),
            messages = sampleMessages(),
            contacts = sampleContacts(),
            chatBackupKey = masterKdk,
            backupVersion = 4L
        )
        val manifestTs = System.currentTimeMillis()
        val sigB64 = ChatBackupCrypto.signManifestV3(
            accountId = accountId,
            backupVersion = enc.backupVersion,
            formatVersion = enc.formatVersion,
            epochNonceBase64 = enc.epochNonceBase64,
            blobSha3_512Hex = enc.blobSha3_512,
            conversationCount = enc.conversationCount,
            messageCount = enc.messageCount,
            signerDeviceId = deviceId,
            manifestTimestampMs = manifestTs,
            mldsaPrivateKey = deviceMldsaKp.privateKey,
            mldsaPublicKey = deviceMldsaKp.publicKey
        )

        // Valid signature + continuity chain passes
        ChatBackupCrypto.verifyManifestV3(
            accountId = accountId,
            backupVersion = enc.backupVersion,
            formatVersion = enc.formatVersion,
            epochNonceBase64 = enc.epochNonceBase64,
            blobSha3_512Hex = enc.blobSha3_512,
            conversationCount = enc.conversationCount,
            messageCount = enc.messageCount,
            signerDeviceId = deviceId,
            manifestTimestampMs = manifestTs,
            manifestMldsaSigBase64 = sigB64,
            signerPqcIdentityKeyPublicBase64 = b64.encodeToString(deviceMldsaKp.publicKey),
            signerContinuitySignatureBase64 = continuitySigB64,
            signerIdentityKeyPublicBase64 = b64.encodeToString(deviceEdKp.publicKey),
            signerKyberIdentityKeyPublicBase64 = b64.encodeToString(deviceKyberKp.publicKey),
            localMasterRecoveryPublicKey = masterKp.publicKey
        )

        // Reject tampered SHA3-512
        assertThrows(SecurityException::class.java) {
            ChatBackupCrypto.verifyManifestV3(
                accountId = accountId,
                backupVersion = enc.backupVersion,
                formatVersion = enc.formatVersion,
                epochNonceBase64 = enc.epochNonceBase64,
                blobSha3_512Hex = "f".repeat(128),
                conversationCount = enc.conversationCount,
                messageCount = enc.messageCount,
                signerDeviceId = deviceId,
                manifestTimestampMs = manifestTs,
                manifestMldsaSigBase64 = sigB64,
                signerPqcIdentityKeyPublicBase64 = b64.encodeToString(deviceMldsaKp.publicKey)
            )
        }

        // Reject spoofed device key failing continuity chain against MasterRecoveryPublicKey
        val attackerKp = MlDsaEngine.generateKeyPair()
        val attackerSigB64 = ChatBackupCrypto.signManifestV3(
            accountId = accountId,
            backupVersion = enc.backupVersion,
            formatVersion = enc.formatVersion,
            epochNonceBase64 = enc.epochNonceBase64,
            blobSha3_512Hex = enc.blobSha3_512,
            conversationCount = enc.conversationCount,
            messageCount = enc.messageCount,
            signerDeviceId = deviceId,
            manifestTimestampMs = manifestTs,
            mldsaPrivateKey = attackerKp.privateKey,
            mldsaPublicKey = attackerKp.publicKey
        )
        assertThrows(SecurityException::class.java) {
            ChatBackupCrypto.verifyManifestV3(
                accountId = accountId,
                backupVersion = enc.backupVersion,
                formatVersion = enc.formatVersion,
                epochNonceBase64 = enc.epochNonceBase64,
                blobSha3_512Hex = enc.blobSha3_512,
                conversationCount = enc.conversationCount,
                messageCount = enc.messageCount,
                signerDeviceId = deviceId,
                manifestTimestampMs = manifestTs,
                manifestMldsaSigBase64 = attackerSigB64,
                signerPqcIdentityKeyPublicBase64 = b64.encodeToString(attackerKp.publicKey),
                signerContinuitySignatureBase64 = continuitySigB64,
                signerIdentityKeyPublicBase64 = b64.encodeToString(deviceEdKp.publicKey),
                signerKyberIdentityKeyPublicBase64 = b64.encodeToString(deviceKyberKp.publicKey),
                localMasterRecoveryPublicKey = masterKp.publicKey
            )
        }
    }

    @Test
    fun preVerifyExternalLqb3Blob_validatesRawBytesSha3HeaderAndMldsaBeforePinCheck() {
        val accountId = "AC-EXT-PREVERIFY"
        val masterKdk = ByteArray(32) { 0x33 }
        val deviceMldsaKp = MlDsaEngine.generateKeyPair()
        val encBytes = ChatBackupCrypto.encryptChatArchiveBytes(
            accountId = accountId,
            conversations = sampleConversations(),
            messages = sampleMessages(),
            contacts = sampleContacts(),
            chatBackupKey = masterKdk,
            backupVersion = 5L
        )
        val ts = 1_710_000_999_000L
        val sigB64 = ChatBackupCrypto.signManifestV3(
            accountId = accountId,
            backupVersion = encBytes.backupVersion,
            formatVersion = encBytes.formatVersion,
            epochNonceBase64 = encBytes.epochNonceBase64,
            blobSha3_512Hex = encBytes.blobSha3_512,
            conversationCount = encBytes.conversationCount,
            messageCount = encBytes.messageCount,
            signerDeviceId = "dev-ext-1",
            manifestTimestampMs = ts,
            mldsaPrivateKey = deviceMldsaKp.privateKey,
            mldsaPublicKey = deviceMldsaKp.publicKey
        )
        val pqcPubB64 = Base64.getEncoder().encodeToString(deviceMldsaKp.publicKey)

        // Valid external blob passes offline pre-verification & decrypts cleanly
        ChatBackupCrypto.preVerifyExternalLqb3Blob(
            accountId = accountId,
            blobBytes = encBytes.blobBytes,
            expectedBackupVersion = 5L,
            expectedFormatVersion = 3,
            epochNonceBase64 = encBytes.epochNonceBase64,
            expectedSha3_512 = encBytes.blobSha3_512,
            conversationCount = encBytes.conversationCount,
            messageCount = encBytes.messageCount,
            signerDeviceId = "dev-ext-1",
            manifestTimestampMs = ts,
            manifestMldsaSigBase64 = sigB64,
            signerPqcIdentityKeyPublicBase64 = pqcPubB64
        )
        val decoded = ChatBackupCrypto.decryptChatArchiveBytes(
            accountId = accountId,
            blobBytes = encBytes.blobBytes,
            expectedSha256 = encBytes.blobSha256,
            chatBackupKey = masterKdk,
            formatVersion = 3,
            expectedBackupVersion = 5L,
            epochNonceBase64 = encBytes.epochNonceBase64,
            expectedSha3_512 = encBytes.blobSha3_512
        )
        assertEquals(1, decoded.messages.size)

        // Corrupted external byte rejects via SHA3-512 before spending PIN attempt
        val corrupted = encBytes.blobBytes.copyOf()
        corrupted[corrupted.size - 1] = (corrupted[corrupted.size - 1].toInt() xor 0xFF).toByte()
        assertThrows(SecurityException::class.java) {
            ChatBackupCrypto.preVerifyExternalLqb3Blob(
                accountId = accountId,
                blobBytes = corrupted,
                expectedBackupVersion = 5L,
                expectedFormatVersion = 3,
                epochNonceBase64 = encBytes.epochNonceBase64,
                expectedSha3_512 = encBytes.blobSha3_512,
                conversationCount = encBytes.conversationCount,
                messageCount = encBytes.messageCount,
                signerDeviceId = "dev-ext-1",
                manifestTimestampMs = ts,
                manifestMldsaSigBase64 = sigB64,
                signerPqcIdentityKeyPublicBase64 = pqcPubB64
            )
        }

        // Anti-rollback: claiming older version 4 fails header check offline
        assertThrows(SecurityException::class.java) {
            ChatBackupCrypto.preVerifyExternalLqb3Blob(
                accountId = accountId,
                blobBytes = encBytes.blobBytes,
                expectedBackupVersion = 4L,
                expectedFormatVersion = 3,
                epochNonceBase64 = encBytes.epochNonceBase64,
                expectedSha3_512 = encBytes.blobSha3_512,
                conversationCount = encBytes.conversationCount,
                messageCount = encBytes.messageCount,
                signerDeviceId = "dev-ext-1",
                manifestTimestampMs = ts,
                manifestMldsaSigBase64 = sigB64,
                signerPqcIdentityKeyPublicBase64 = pqcPubB64
            )
        }
    }

    @Test
    fun scheduleIntervalsAndDateRangeBounds_computeAccurateWindows() {
        assertEquals(
            Long.MAX_VALUE,
            BackupStoragePreferences.scheduleIntervalMillis(
                BackupStoragePreferences.BackupScheduleConfig(scheduleOption = "MANUAL")
            )
        )
        assertEquals(
            24L * 60L * 60L * 1000L,
            BackupStoragePreferences.scheduleIntervalMillis(
                BackupStoragePreferences.BackupScheduleConfig(scheduleOption = "DAILY")
            )
        )
        assertEquals(
            7L * 24L * 60L * 60L * 1000L,
            BackupStoragePreferences.scheduleIntervalMillis(
                BackupStoragePreferences.BackupScheduleConfig(scheduleOption = "WEEKLY")
            )
        )
        assertEquals(
            12L * 60L * 60L * 1000L,
            BackupStoragePreferences.scheduleIntervalMillis(
                BackupStoragePreferences.BackupScheduleConfig("CUSTOM", 12, "HOURS", true)
            )
        )
        assertEquals(
            3L * 24L * 60L * 60L * 1000L,
            BackupStoragePreferences.scheduleIntervalMillis(
                BackupStoragePreferences.BackupScheduleConfig("CUSTOM", 3, "DAYS", false)
            )
        )

        val fixedNow = 1_796_000_000_000L
        val zone = java.time.ZoneOffset.UTC
        val allBounds = BackupStoragePreferences.computeTimestampBounds(
            BackupStoragePreferences.BackupDateRangeConfig(rangeOption = "ALL"),
            BackupStorageTarget.GOOGLE_DRIVE_APPDATA,
            nowMs = fixedNow,
            zoneId = zone
        )
        assertEquals(null to null, allBounds)

        val bounds30 = BackupStoragePreferences.computeTimestampBounds(
            BackupStoragePreferences.BackupDateRangeConfig(rangeOption = "DAYS_30"),
            BackupStorageTarget.GOOGLE_DRIVE_APPDATA,
            nowMs = fixedNow,
            zoneId = zone
        )
        assertEquals((fixedNow - 30L * 24L * 60L * 60L * 1000L) to null, bounds30)

        val localCustom = BackupStoragePreferences.computeTimestampBounds(
            BackupStoragePreferences.BackupDateRangeConfig(
                rangeOption = "SINCE",
                localFromDate = "2026-10-01",
                localToDate = "2026-10-02"
            ),
            BackupStorageTarget.LOCAL_FILE,
            nowMs = fixedNow,
            zoneId = zone
        )
        val expectedFrom = java.time.LocalDate.of(2026, 10, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val expectedTo = java.time.LocalDate.of(2026, 10, 3).atStartOfDay(zone).toInstant().toEpochMilli() - 1L
        assertEquals(expectedFrom to expectedTo, localCustom)

        val cloudSince = BackupStoragePreferences.computeTimestampBounds(
            BackupStoragePreferences.BackupDateRangeConfig(rangeOption = "SINCE", sinceDate = "2026-09-01"),
            BackupStorageTarget.GOOGLE_DRIVE_APPDATA,
            nowMs = fixedNow,
            zoneId = zone
        )
        val expectedSince = java.time.LocalDate.of(2026, 9, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        assertEquals(expectedSince to null, cloudSince)
    }
}
