package app.platform.client

import app.platform.client.core.network.api.FileVaultCapabilityNegotiator
import app.platform.client.core.network.api.VaultCapabilitiesResponse
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileVaultCapabilityNegotiatorTest {

    private fun caps(
        preferred: String = "v2",
        supported: List<String> = listOf("v1", "v2")
    ) = VaultCapabilitiesResponse(
        preferredApiVersion = preferred,
        supportedApiVersions = supported,
        maxChunkSizeBytes = 524_304,
        maxFileBytes = 104_857_600L,
        maxChunks = 200,
        coarseBuckets = listOf(1, 4, 16, 64, 200),
        enforceCoarseBuckets = true,
        enforceExactChunkSize = true,
        ephemeralDefaultTtlMinutes = 60,
        ephemeralMaxTtlMinutes = 1440,
        avatarDefaultTtlMinutes = 64_800,
        avatarMaxTtlMinutes = 129_600,
        avatarMaxChunks = 1,
        powEnabled = false,
        storageFormatVersion = 2
    )

    @Test
    fun selectApiVersion_prefersV2WhenBothClientAndServerSupportIt() {
        assertEquals("v2", FileVaultCapabilityNegotiator.selectApiVersion(caps(preferred = "v2", supported = listOf("v1", "v2"))))
        assertEquals("v2", FileVaultCapabilityNegotiator.selectApiVersion(caps(preferred = "v3", supported = listOf("v1", "v2", "v3"))))
    }

    @Test
    fun selectApiVersion_fallsBackToV1WhenNullOrUnsupported() {
        assertEquals("v1", FileVaultCapabilityNegotiator.selectApiVersion(null))
        assertEquals("v1", FileVaultCapabilityNegotiator.selectApiVersion(caps(preferred = "v1", supported = listOf("v1"))))
        assertEquals("v1", FileVaultCapabilityNegotiator.selectApiVersion(caps(preferred = "v3", supported = listOf("v3"))))
        assertEquals("v1", FileVaultCapabilityNegotiator.selectApiVersion(caps(preferred = "", supported = emptyList())))
    }

    @Test
    fun buildVersionedPath_normalizesLeadingSlashAndUnknownVersions() {
        assertEquals("/api/v2/files/capabilities", FileVaultCapabilityNegotiator.buildVersionedPath("v2", "capabilities"))
        assertEquals("/api/v2/files/init", FileVaultCapabilityNegotiator.buildVersionedPath("v2", "/init"))
        assertEquals("/api/v1/files/blob-123/chunks/0", FileVaultCapabilityNegotiator.buildVersionedPath("v1", "blob-123/chunks/0"))
        assertEquals("/api/v1/files/pow/challenge", FileVaultCapabilityNegotiator.buildVersionedPath("v99", "/pow/challenge"))
    }

    @Test
    fun capabilitiesResponse_deserializesServerJsonWithUnknownFutureFields() {
        val rawJson = """
            {
              "preferredApiVersion": "v2",
              "supportedApiVersions": ["v1", "v2"],
              "maxChunkSizeBytes": 524304,
              "maxFileBytes": 104857600,
              "maxChunks": 200,
              "coarseBuckets": [1, 4, 16, 64, 200],
              "enforceCoarseBuckets": false,
              "enforceExactChunkSize": false,
              "ephemeralDefaultTtlMinutes": 60,
              "ephemeralMaxTtlMinutes": 1440,
              "avatarDefaultTtlMinutes": 64800,
              "avatarMaxTtlMinutes": 129600,
              "avatarMaxChunks": 1,
              "powEnabled": true,
              "storageFormatVersion": 2,
              "futureExperimentalFeature": true
            }
        """.trimIndent()

        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString(VaultCapabilitiesResponse.serializer(), rawJson)

        assertEquals("v2", decoded.preferredApiVersion)
        assertEquals(listOf("v1", "v2"), decoded.supportedApiVersions)
        assertEquals(524_304, decoded.maxChunkSizeBytes)
        assertEquals(104_857_600L, decoded.maxFileBytes)
        assertEquals(200, decoded.maxChunks)
        assertEquals(listOf(1, 4, 16, 64, 200), decoded.coarseBuckets)
        assertFalse(decoded.enforceCoarseBuckets)
        assertFalse(decoded.enforceExactChunkSize)
        assertEquals(64_800, decoded.avatarDefaultTtlMinutes)
        assertEquals(1, decoded.avatarMaxChunks)
        assertTrue(decoded.powEnabled)
        assertEquals(2, decoded.storageFormatVersion)
        assertEquals("v2", FileVaultCapabilityNegotiator.selectApiVersion(decoded))
    }
}
