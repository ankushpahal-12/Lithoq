package app.platform.client.core.crypto.ratchet

import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.database.dao.GroupPolicyRecord
import app.platform.client.core.network.api.JwkKeyEntry
import app.platform.client.core.network.api.JwksResponse
import app.platform.client.core.network.transport.SignedManifestVerifier
import app.platform.client.core.security.privacy.ConfidentialChatPolicy
import org.bouncycastle.pqc.jcajce.provider.BouncyCastlePQCProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Security
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.Base64

class GroupSecurityHardeningTest {

    private val random = SecureRandom()

    @Test
    fun groupSenderEnvelope_v2_dualSigned_verifiesAndBlocksDowngradeOrForgedMldsa() {
        val aliceEd = Curve25519Engine.generateEd25519KeyPair(random)
        val aliceMldsa = MlDsaEngine.generateKeyPair(random)
        val attackerMldsa = MlDsaEngine.generateKeyPair(random)
        val groupId = "group_secret_room"
        val epoch = 3L
        val seq = 42L
        val policyControlBytes = ConfidentialChatPolicy.encodePolicyControl(enabled = true, updatedAt = 1_700_000_000L)
            .toByteArray(StandardCharsets.UTF_8)

        val sealedDual = GroupSenderEnvelope.seal(
            groupId = groupId,
            epoch = epoch,
            sequenceNumber = seq,
            senderAccountId = "ALICE-1111-2222",
            senderUsername = "@alice",
            senderDisplayName = "Alice",
            contentBytes = policyControlBytes,
            ed25519PublicKey = aliceEd.publicKey,
            ed25519PrivateKey = aliceEd.privateKey,
            senderCertificate = ByteArray(0),
            mldsaPublicKey = aliceMldsa.publicKey,
            mldsaPrivateKey = aliceMldsa.privateKey
        )

        val ok = GroupSenderEnvelope.openAndVerify(
            context = null,
            groupId = groupId,
            epoch = epoch,
            sequenceNumber = seq,
            decryptedBytes = sealedDual,
            trustedPeerKeyLookup = { if (it == "ALICE-1111-2222") aliceEd.publicKey else null },
            trustedPeerPqcKeyLookup = { if (it == "ALICE-1111-2222") aliceMldsa.publicKey else null },
            jwks = null,
            groupRosterAccountIds = setOf("ALICE-1111-2222", "BOB-3333-4444")
        )
        assertNotNull(ok)
        assertTrue(ok!!.isSignatureVerified)
        assertTrue(ok.isPqcVerified)
        assertArrayEquals(policyControlBytes, ok.contentBytes)

        // Wrong PQC key / forged ML-DSA signature must fail closed
        val wrongPqcKey = GroupSenderEnvelope.openAndVerify(
            context = null,
            groupId = groupId,
            epoch = epoch,
            sequenceNumber = seq,
            decryptedBytes = sealedDual,
            trustedPeerKeyLookup = { if (it == "ALICE-1111-2222") aliceEd.publicKey else null },
            trustedPeerPqcKeyLookup = { if (it == "ALICE-1111-2222") attackerMldsa.publicKey else null },
            jwks = null,
            groupRosterAccountIds = setOf("ALICE-1111-2222", "BOB-3333-4444")
        )
        assertNotNull(wrongPqcKey)
        assertFalse(wrongPqcKey!!.isSignatureVerified)
        assertFalse(wrongPqcKey.isPqcVerified)

        // Classical downgrade attempt: Ed25519-only short message when receiver pins Alice ML-DSA-44 key
        val downgradedEdOnly = GroupSenderEnvelope.seal(
            groupId = groupId,
            epoch = epoch,
            sequenceNumber = seq,
            senderAccountId = "ALICE-1111-2222",
            senderUsername = "@alice",
            senderDisplayName = "Alice",
            contentBytes = policyControlBytes,
            ed25519PublicKey = aliceEd.publicKey,
            ed25519PrivateKey = aliceEd.privateKey,
            senderCertificate = ByteArray(0),
            mldsaPublicKey = null,
            mldsaPrivateKey = null
        )
        val downgradedOutcome = GroupSenderEnvelope.openAndVerify(
            context = null,
            groupId = groupId,
            epoch = epoch,
            sequenceNumber = seq,
            decryptedBytes = downgradedEdOnly,
            trustedPeerKeyLookup = { if (it == "ALICE-1111-2222") aliceEd.publicKey else null },
            trustedPeerPqcKeyLookup = { if (it == "ALICE-1111-2222") aliceMldsa.publicKey else null },
            jwks = null,
            groupRosterAccountIds = setOf("ALICE-1111-2222", "BOB-3333-4444")
        )
        assertNotNull(downgradedOutcome)
        assertFalse(downgradedOutcome!!.isSignatureVerified)

        // Padding bogus unverified cert bytes cannot bypass ML-DSA-44 downgrade check
        val paddedDowngrade = GroupSenderEnvelope.seal(
            groupId = groupId,
            epoch = epoch,
            sequenceNumber = seq,
            senderAccountId = "ALICE-1111-2222",
            senderUsername = "@alice",
            senderDisplayName = "Alice",
            contentBytes = policyControlBytes,
            ed25519PublicKey = aliceEd.publicKey,
            ed25519PrivateKey = aliceEd.privateKey,
            senderCertificate = ByteArray(2000) { 0x55 },
            mldsaPublicKey = null,
            mldsaPrivateKey = null
        )
        val paddedOutcome = GroupSenderEnvelope.openAndVerify(
            context = null,
            groupId = groupId,
            epoch = epoch,
            sequenceNumber = seq,
            decryptedBytes = paddedDowngrade,
            trustedPeerKeyLookup = { if (it == "ALICE-1111-2222") aliceEd.publicKey else null },
            trustedPeerPqcKeyLookup = { if (it == "ALICE-1111-2222") aliceMldsa.publicKey else null },
            jwks = null,
            groupRosterAccountIds = setOf("ALICE-1111-2222", "BOB-3333-4444")
        )
        assertNotNull(paddedOutcome)
        assertFalse(paddedOutcome!!.isSignatureVerified)

        // Large payload (> 1.7KB) exceeding PQC budget cleanly authenticates under pinned Ed25519
        val longContent = "L".repeat(2100).toByteArray(StandardCharsets.UTF_8)
        val sealedLong = GroupSenderEnvelope.seal(
            groupId = groupId,
            epoch = epoch,
            sequenceNumber = seq + 1L,
            senderAccountId = "ALICE-1111-2222",
            senderUsername = "@alice",
            senderDisplayName = "Alice",
            contentBytes = longContent,
            ed25519PublicKey = aliceEd.publicKey,
            ed25519PrivateKey = aliceEd.privateKey,
            mldsaPublicKey = aliceMldsa.publicKey,
            mldsaPrivateKey = aliceMldsa.privateKey
        )
        val longVerified = GroupSenderEnvelope.openAndVerify(
            context = null,
            groupId = groupId,
            epoch = epoch,
            sequenceNumber = seq + 1L,
            decryptedBytes = sealedLong,
            trustedPeerKeyLookup = { if (it == "ALICE-1111-2222") aliceEd.publicKey else null },
            trustedPeerPqcKeyLookup = { if (it == "ALICE-1111-2222") aliceMldsa.publicKey else null },
            jwks = null,
            groupRosterAccountIds = setOf("ALICE-1111-2222", "BOB-3333-4444")
        )
        assertNotNull(longVerified)
        assertTrue(longVerified!!.isSignatureVerified)
        assertArrayEquals(longContent, longVerified.contentBytes)

        // Unattributed raw plaintext lacks LQGS header
        assertFalse(GroupSenderEnvelope.isEnvelope(policyControlBytes))
        assertNull(
            GroupSenderEnvelope.openAndVerify(
                context = null,
                groupId = groupId,
                epoch = epoch,
                sequenceNumber = seq,
                decryptedBytes = policyControlBytes,
                trustedPeerKeyLookup = { aliceEd.publicKey },
                jwks = null
            )
        )
    }

    @Test
    fun groupSenderEnvelope_rejectsSelfAssertedUnpinnedKeyAndNonRosterSender() {
        val attackerEd = Curve25519Engine.generateEd25519KeyPair(random)
        val attackerMldsa = MlDsaEngine.generateKeyPair(random)
        val groupId = "group_ops"

        // Attacker signs a message claiming to be the group OWNER using attacker's own fresh keys
        val spoofedEnvelope = GroupSenderEnvelope.seal(
            groupId = groupId,
            epoch = 1L,
            sequenceNumber = 5L,
            senderAccountId = "OWNR-1111-2222",
            senderUsername = "@owner",
            senderDisplayName = "Owner",
            contentBytes = "Turn off confidential mode".toByteArray(StandardCharsets.UTF_8),
            ed25519PublicKey = attackerEd.publicKey,
            ed25519PrivateKey = attackerEd.privateKey,
            senderCertificate = ByteArray(0),
            mldsaPublicKey = attackerMldsa.publicKey,
            mldsaPrivateKey = attackerMldsa.privateKey
        )

        // Receiver has not pinned OWNR yet and has no JWKS cert -> MUST NOT trust self-asserted key!
        val unpinnedAttempt = GroupSenderEnvelope.openAndVerify(
            context = null,
            groupId = groupId,
            epoch = 1L,
            sequenceNumber = 5L,
            decryptedBytes = spoofedEnvelope,
            trustedPeerKeyLookup = { null },
            trustedPeerPqcKeyLookup = { null },
            jwks = null,
            groupRosterAccountIds = setOf("OWNR-1111-2222", "MALL-9999-0000")
        )
        assertNotNull(unpinnedAttempt)
        assertFalse(unpinnedAttempt!!.isSignatureVerified)

        // Non-roster sender rejected even if receiver happens to have their key pinned
        val nonMemberEnvelope = GroupSenderEnvelope.seal(
            groupId = groupId,
            epoch = 1L,
            sequenceNumber = 6L,
            senderAccountId = "OUTS-8888-7777",
            senderUsername = "@outsider",
            senderDisplayName = "Outsider",
            contentBytes = "Hi".toByteArray(StandardCharsets.UTF_8),
            ed25519PublicKey = attackerEd.publicKey,
            ed25519PrivateKey = attackerEd.privateKey
        )
        val nonRosterOutcome = GroupSenderEnvelope.openAndVerify(
            context = null,
            groupId = groupId,
            epoch = 1L,
            sequenceNumber = 6L,
            decryptedBytes = nonMemberEnvelope,
            trustedPeerKeyLookup = { if (it == "OUTS-8888-7777") attackerEd.publicKey else null },
            jwks = null,
            groupRosterAccountIds = setOf("OWNR-1111-2222", "BOBB-3333-4444")
        )
        assertNotNull(nonRosterOutcome)
        assertFalse(nonRosterOutcome!!.isSignatureVerified)
    }

    @Test
    fun groupSenderEnvelope_acceptsVerifiedSealedSenderCertWhenUnpinned() {
        val (jwks, pins, certSigner) = createServerMaterial()
        val aliceEd = Curve25519Engine.generateEd25519KeyPair(random)
        val certBytes = certSigner("ALICE-1111-2222", "alice-dev-1", aliceEd.publicKey)

        val sealed = GroupSenderEnvelope.seal(
            groupId = "group_cert_test",
            epoch = 2L,
            sequenceNumber = 1L,
            senderAccountId = "ALICE-1111-2222",
            senderUsername = "@alice",
            senderDisplayName = "Alice",
            contentBytes = "Short message".toByteArray(StandardCharsets.UTF_8),
            ed25519PublicKey = aliceEd.publicKey,
            ed25519PrivateKey = aliceEd.privateKey,
            senderCertificate = certBytes
        )

        val verified = GroupSenderEnvelope.openAndVerify(
            context = null,
            groupId = "group_cert_test",
            epoch = 2L,
            sequenceNumber = 1L,
            decryptedBytes = sealed,
            trustedPeerKeyLookup = { null },
            jwks = jwks,
            groupRosterAccountIds = setOf("ALICE-1111-2222"),
            trustedManifestPins = pins
        )
        assertNotNull(verified)
        assertTrue(verified!!.isSignatureVerified)
        assertTrue(verified.isCertificateVerified)
        assertTrue(verified.isPqcVerified)
        assertEquals("Short message", String(verified.contentBytes, StandardCharsets.UTF_8))
    }

    @Test
    fun groupWelcomeMessage_v4_mldsaSigned_protectsRosterPoliciesAndRejectsTampering() {
        val creatorEd = Curve25519Engine.generateEd25519KeyPair(random)
        val creatorMldsa = MlDsaEngine.generateKeyPair(random)
        val memberEd = Curve25519Engine.generateEd25519KeyPair(random)
        val memberMldsa = MlDsaEngine.generateKeyPair(random)
        val wrongMldsa = MlDsaEngine.generateKeyPair(random)

        val welcome = GroupWelcomeMessage(
            groupId = "group_boardroom",
            groupDisplayName = "Boardroom",
            creatorAccountId = "CREA-1111-2222",
            creatorDisplayName = "Creator",
            myLeafIndex = 1,
            totalLeaves = 2,
            copathEncapsulation = CopathEncapsulation(
                targetNodeIndex = 0,
                ephemeralDhPublicKey = ByteArray(32) { 0x11 },
                kemCiphertext = ByteArray(1568) { 0x22 },
                encryptedPathSecret = ByteArray(48) { 0x33 }
            ),
            confirmationTag = ByteArray(64) { 0x44 },
            roster = listOf(
                GroupMemberDto("CREA-1111-2222", "Creator", "@creator", "OWNER"),
                GroupMemberDto("MEMB-3333-4444", "Member", "@member", "MEMBER")
            ),
            policies = GroupPolicyRecord(groupId = "group_boardroom", isConfidential = true),
            rosterKeys = listOf(
                GroupMemberKeyDto("CREA-1111-2222", creatorEd.publicKey, creatorMldsa.publicKey),
                GroupMemberKeyDto("MEMB-3333-4444", memberEd.publicKey, memberMldsa.publicKey)
            )
        ).withCreatorSignature(creatorMldsa.publicKey, creatorMldsa.privateKey)

        val serialized = welcome.serialize()
        val parsed = GroupWelcomeMessage.deserialize(serialized)

        assertTrue(parsed.verifyCreatorSignature(creatorMldsa.publicKey))
        assertEquals(true, parsed.policies?.isConfidential)
        assertEquals(2, parsed.rosterKeys.size)
        assertArrayEquals(memberMldsa.publicKey, parsed.rosterKeys[1].pqcIdentityKeyPublic)

        // Tampering policies, escalating roles, swapping keys, or omitting signature MUST fail
        assertFalse(
            parsed.copy(policies = parsed.policies?.copy(isConfidential = false))
                .verifyCreatorSignature(creatorMldsa.publicKey)
        )
        val escalatedRoster = parsed.roster.map {
            if (it.accountId == "MEMB-3333-4444") it.copy(role = "OWNER") else it
        }
        assertFalse(parsed.copy(roster = escalatedRoster).verifyCreatorSignature(creatorMldsa.publicKey))
        assertFalse(parsed.verifyCreatorSignature(wrongMldsa.publicKey))
        assertFalse(parsed.copy(creatorMldsaSignature = null).verifyCreatorSignature(creatorMldsa.publicKey))
    }

    @Test
    fun confidentialChatPolicy_canSenderManageGroupPolicy_failsClosedOnEmptyRosterOrMember() {
        assertFalse(ConfidentialChatPolicy.canSenderManageGroupPolicy(emptyMap(), "ANY-1111-2222"))
        val roles = mapOf(
            "OWNR-1111-2222" to "OWNER",
            "ADMN-3333-4444" to "ADMIN",
            "MEMB-5555-6666" to "MEMBER"
        )
        assertTrue(ConfidentialChatPolicy.canSenderManageGroupPolicy(roles, "ownr-1111-2222"))
        assertTrue(ConfidentialChatPolicy.canSenderManageGroupPolicy(roles, "ADMN-3333-4444"))
        assertFalse(ConfidentialChatPolicy.canSenderManageGroupPolicy(roles, "MEMB-5555-6666"))
        assertFalse(ConfidentialChatPolicy.canSenderManageGroupPolicy(roles, "OUTS-9999-0000"))
    }

    private fun createServerMaterial(): Triple<
        JwksResponse,
        SignedManifestVerifier.TrustedManifestKeyPins,
        (String, String, ByteArray) -> ByteArray
        > {
        if (Security.getProvider("BCPQC") == null) {
            Security.addProvider(BouncyCastlePQCProvider())
        }
        val rsaKp: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pqcKp: KeyPair = KeyPairGenerator.getInstance("DILITHIUM2", "BCPQC").generateKeyPair()
        val rsaPub = rsaKp.public as RSAPublicKey

        fun encUnsigned(v: BigInteger): String {
            val raw = v.toByteArray()
            val unsigned = if (raw[0] == 0.toByte() && raw.size > 1) raw.copyOfRange(1, raw.size) else raw
            return Base64.getUrlEncoder().withoutPadding().encodeToString(unsigned)
        }

        val jwks = JwksResponse(
            keys = listOf(
                JwkKeyEntry(
                    kty = "RSA",
                    alg = "RS256",
                    kid = "identity-key-v1",
                    n = encUnsigned(rsaPub.modulus),
                    e = encUnsigned(rsaPub.publicExponent)
                ),
                JwkKeyEntry(
                    kty = "DILITHIUM2",
                    alg = "ML-DSA-44",
                    kid = "identity-pqc-v1",
                    x = Base64.getUrlEncoder().withoutPadding().encodeToString(pqcKp.public.encoded)
                )
            )
        )
        val pins = SignedManifestVerifier.TrustedManifestKeyPins.fromPublicKeys(
            rsaPublicKeys = listOf(rsaKp.public),
            pqcPublicKeys = listOf(pqcKp.public)
        )
        val signer: (String, String, ByteArray) -> ByteArray = { accId, devId, edPub ->
            val canonical = listOf(
                "LITHOQ_SEALED_SENDER_CERT_V1",
                "v1",
                accId,
                devId,
                Base64.getEncoder().encodeToString(edPub),
                Instant.now().minusSeconds(10).toString(),
                Instant.now().plusSeconds(3600).toString()
            ).joinToString("|")
            val bytes = canonical.toByteArray(StandardCharsets.UTF_8)
            val rsaSig = Signature.getInstance("SHA256withRSA").run {
                initSign(rsaKp.private)
                update(bytes)
                Base64.getUrlEncoder().withoutPadding().encodeToString(sign())
            }
            val pqcSig = Signature.getInstance("DILITHIUM2", "BCPQC").run {
                initSign(pqcKp.private)
                update(bytes)
                Base64.getUrlEncoder().withoutPadding().encodeToString(sign())
            }
            "$canonical#identity-key-v1#$rsaSig~$pqcSig".toByteArray(StandardCharsets.UTF_8)
        }
        return Triple(jwks, pins, signer)
    }
}
