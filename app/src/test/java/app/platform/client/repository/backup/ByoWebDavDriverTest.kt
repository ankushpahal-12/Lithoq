package app.platform.client.repository.backup

import app.platform.client.core.crypto.vault.BackupStoragePreferences
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ByoWebDavDriverTest {

    private lateinit var server: MockWebServer
    private lateinit var testDriver: ByoWebDavDriver
    private lateinit var strictProdDriver: ByoWebDavDriver

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        testDriver = ByoWebDavDriver(
            httpClient = OkHttpClient.Builder().build(),
            allowInsecureHttpForTests = true
        )
        strictProdDriver = ByoWebDavDriver(
            httpClient = OkHttpClient.Builder().build(),
            allowInsecureHttpForTests = false
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun normalizeAndValidateServerUrl_blocksCleartextAndEmbeddedCredsInProd() {
        assertThrows(SecurityException::class.java) {
            strictProdDriver.normalizeAndValidateServerUrl("http://cloud.example.com/dav")
        }
        assertThrows(IllegalArgumentException::class.java) {
            strictProdDriver.normalizeAndValidateServerUrl("https://alice:pass@cloud.example.com/dav")
        }
        assertThrows(IllegalArgumentException::class.java) {
            strictProdDriver.normalizeAndValidateServerUrl("https://cloud.example.com/dav?token=abc")
        }
        assertEquals(
            "https://cloud.example.com/remote.php/dav/files/alice/Lithoq",
            strictProdDriver.normalizeAndValidateServerUrl("https://cloud.example.com/remote.php/dav/files/alice/Lithoq/")
        )
    }

    @Test
    fun uploadDownloadAndDelete_webDavRoundTripsWithBasicAuthAndErrorsCleanly() {
        runBlocking {
            val base = server.url("/remote.php/dav/files/alice/Lithoq").toString().trimEnd('/')
            val cfg = BackupStoragePreferences.WebDavConfig(
                serverUrl = base,
                username = "alice",
                appPassword = "app-pw-xyz"
            )
            val payload = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'B'.code.toByte(), '3'.code.toByte()) +
                ByteArray(80) { idx -> idx.toByte() }

            server.enqueue(MockResponse().setResponseCode(201))
            val uploadRes = testDriver.uploadSnapshot(cfg, "AC-DAV-1", 3L, payload)
            assertEquals(84L, uploadRes.sizeBytes)
            assertTrue(uploadRes.objectRef.endsWith("_v3.lqb3"))

            val putReq = server.takeRequest()
            assertEquals("PUT", putReq.method)
            assertTrue(putReq.path!!.endsWith("/${uploadRes.objectRef}"))
            assertTrue(putReq.getHeader("Authorization")!!.startsWith("Basic "))
            assertArrayEquals(payload, putReq.body.readByteArray())

            server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(payload)))
            val downloaded = testDriver.downloadSnapshot(cfg, "AC-DAV-1", uploadRes.objectRef, 3L)
            assertArrayEquals(payload, downloaded)

            server.enqueue(MockResponse().setResponseCode(204))
            assertTrue(testDriver.deleteSnapshot(cfg, uploadRes.objectRef))

            server.enqueue(MockResponse().setResponseCode(401))
            assertThrows(WebDavUnauthorizedException::class.java) {
                runBlocking { testDriver.uploadSnapshot(cfg, "AC-DAV-1", 4L, payload) }
            }

            server.enqueue(MockResponse().setResponseCode(507))
            assertThrows(WebDavQuotaExceededException::class.java) {
                runBlocking { testDriver.uploadSnapshot(cfg, "AC-DAV-1", 4L, payload) }
            }

            server.enqueue(MockResponse().setResponseCode(404))
            assertThrows(WebDavNotFoundException::class.java) {
                runBlocking { testDriver.downloadSnapshot(cfg, "AC-DAV-1", "missing.lqb3", 4L) }
            }
        }
    }

    @Test
    fun uploadAndDownload_emitByteProgressCallbacks() {
        runBlocking {
            val base = server.url("/remote.php/dav/files/alice/Lithoq").toString().trimEnd('/')
            val cfg = BackupStoragePreferences.WebDavConfig(
                serverUrl = base,
                username = "alice",
                appPassword = "app-pw-xyz"
            )
            val payload = ByteArray(38_000) { idx -> (idx % 97).toByte() }
            val uploadEvents = mutableListOf<Pair<Long, Long>>()

            server.enqueue(MockResponse().setResponseCode(201))
            val res = testDriver.uploadSnapshot(cfg, "AC-DAV-P", 6L, payload) { cur, tot ->
                uploadEvents.add(cur to tot)
            }
            assertEquals(38_000L, res.sizeBytes)
            assertTrue("Expected multi-chunk WebDAV upload progress", uploadEvents.size >= 3)
            assertEquals(38_000L to 38_000L, uploadEvents.last())

            val downloadEvents = mutableListOf<Pair<Long, Long>>()
            server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(payload)))
            val downloaded = testDriver.downloadSnapshot(cfg, "AC-DAV-P", res.objectRef, 6L) { cur, tot ->
                downloadEvents.add(cur to tot)
            }
            assertArrayEquals(payload, downloaded)
            assertEquals(38_000L to 38_000L, downloadEvents.last())
        }
    }
}
