package app.platform.client.repository.backup

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GoogleDriveAppDataDriverTest {

    private lateinit var server: MockWebServer
    private lateinit var driver: GoogleDriveAppDataDriver

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val base = server.url("/").toString().trimEnd('/')
        driver = GoogleDriveAppDataDriver(
            httpClient = OkHttpClient.Builder().build(),
            driveApiBaseUrl = base,
            driveUploadBaseUrl = base
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun uploadSnapshot_executesResumableTwoPhaseAndRejectsUntrustedRedirect() {
        runBlocking {
            val base = server.url("/").toString().trimEnd('/')
            val payload = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'B'.code.toByte(), '3'.code.toByte()) +
                ByteArray(96) { idx -> idx.toByte() }

            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Location", "$base/upload/session-xyz")
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"id":"drive-file-99","name":"lithoq_chat_v4.lqb3","size":"100"}""")
            )

            val res = driver.uploadSnapshot("tok-123", "AC-DRV-1", 4L, payload)
            assertEquals("drive-file-99", res.fileId)
            assertEquals(100L, res.sizeBytes)

            val initReq = server.takeRequest()
            assertEquals("POST", initReq.method)
            assertTrue(initReq.path!!.startsWith("/upload/drive/v3/files?uploadType=resumable"))
            assertEquals("Bearer tok-123", initReq.getHeader("Authorization"))
            val initBody = initReq.body.readUtf8()
            assertTrue(initBody.contains("appDataFolder"))
            assertTrue(initBody.contains(GoogleDriveAppDataDriver.accountTagHash("AC-DRV-1")))

            val putReq = server.takeRequest()
            assertEquals("PUT", putReq.method)
            assertEquals("/upload/session-xyz", putReq.path)
            assertEquals("Bearer tok-123", putReq.getHeader("Authorization"))
            assertArrayEquals(payload, putReq.body.readByteArray())

            // Untrusted cross-host Location redirect must be blocked before sending OAuth Bearer token
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Location", "https://evil-collector.example/upload")
            )
            assertThrows(SecurityException::class.java) {
                runBlocking {
                    driver.uploadSnapshot("tok-123", "AC-DRV-1", 5L, payload)
                }
            }
        }
    }

    @Test
    fun downloadSnapshot_fallsBackToAccountQueryWhenFileIdMissingAndFailsCleanlyOnWrongAccount() {
        runBlocking {
            val expectedBytes = ByteArray(110) { 0x5A }

            // Direct fileId returns 404 -> searches appDataFolder by account tag -> downloads matching version
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{"files":[{"id":"fallback-v7","name":"lithoq_chat_v7.lqb3","appProperties":{"lithoqVersion":"7"}}]}"""
                    )
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(okio.Buffer().write(expectedBytes))
            )

            val downloaded = driver.downloadSnapshot("tok-abc", "AC-DRV-2", "stale-id", 7L)
            assertArrayEquals(expectedBytes, downloaded)

            // Wrong Google account has empty files list -> throws DriveBackupNotFoundForAccountException
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[]}"""))
            assertThrows(DriveBackupNotFoundForAccountException::class.java) {
                runBlocking {
                    driver.downloadSnapshot("tok-wrong", "AC-DRV-2", null, 7L)
                }
            }
        }
    }

    @Test
    fun deleteSnapshotsExcept_andErrorResponses_behaveCorrectly() {
        runBlocking {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{"files":[{"id":"old-v1"},{"id":"keep-v2"},{"id":"old-v3"}]}"""
                    )
            )
            server.enqueue(MockResponse().setResponseCode(204))
            server.enqueue(MockResponse().setResponseCode(204))

            val deletedCount = driver.deleteSnapshotsExcept("tok-1", "AC-DRV-3", keepFileId = "keep-v2")
            assertEquals(2, deletedCount)

            val listReq = server.takeRequest()
            assertEquals("GET", listReq.method)
            val del1 = server.takeRequest()
            val del2 = server.takeRequest()
            assertEquals("DELETE", del1.method)
            assertEquals("DELETE", del2.method)
            assertTrue(del1.path!!.contains("old-v1"))
            assertTrue(del2.path!!.contains("old-v3"))

            // Complete wipe during Shred/Duress (`keepFileId = null`)
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"files":[{"id":"keep-v2"}]}""")
            )
            server.enqueue(MockResponse().setResponseCode(204))
            assertEquals(1, driver.deleteSnapshotsExcept("tok-1", "AC-DRV-3", keepFileId = null))

            // 401 -> DriveUnauthorizedException, 403 quota -> DriveQuotaExceededException
            server.enqueue(MockResponse().setResponseCode(401).setBody("Invalid Credentials"))
            assertThrows(DriveUnauthorizedException::class.java) {
                runBlocking { driver.downloadSnapshot("expired", "AC-DRV-3", "id-1", 1L) }
            }
            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"errors":[{"reason":"storageQuotaExceeded"}]}}"""))
            assertThrows(DriveQuotaExceededException::class.java) {
                runBlocking { driver.uploadSnapshot("tok-1", "AC-DRV-3", 1L, ByteArray(80)) }
            }
        }
    }

    @Test
    fun uploadAndDownloadSnapshot_emitMultiChunkByteProgress() {
        runBlocking {
            val base = server.url("/").toString().trimEnd('/')
            val payload = ByteArray(40_000) { idx -> (idx % 127).toByte() }

            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Location", "$base/upload/session-prog")
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"id":"drive-prog-1","name":"lithoq_chat_v9.lqb3","size":"40000"}""")
            )
            val uploadEvents = mutableListOf<Pair<Long, Long>>()
            val res = driver.uploadSnapshot("tok-prog", "AC-DRV-P", 9L, payload) { written, total ->
                uploadEvents.add(written to total)
            }
            assertEquals(40_000L, res.sizeBytes)
            assertTrue("Expected multi-chunk upload callbacks", uploadEvents.size >= 3)
            assertEquals(40_000L to 40_000L, uploadEvents.last())

            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(okio.Buffer().write(payload))
            )
            val downloadEvents = mutableListOf<Pair<Long, Long>>()
            val downloaded = driver.downloadSnapshot("tok-prog", "AC-DRV-P", "drive-prog-1", 9L) { read, total ->
                downloadEvents.add(read to total)
            }
            assertArrayEquals(payload, downloaded)
            assertTrue(downloadEvents.isNotEmpty())
            assertEquals(40_000L to 40_000L, downloadEvents.last())
        }
    }

    @Test
    fun fetchMaskedAccountEmailHint_masksRawGoogleEmailOnDeviceAndHandlesErrorsSafely() {
        assertEquals("an***@gmail.com", GoogleDriveAppDataDriver.maskEmailAddress("  Ankush.Sharma@Gmail.com "))
        assertEquals("a***@ex.org", GoogleDriveAppDataDriver.maskEmailAddress("a@ex.org"))
        assertEquals("a***@ex.org", GoogleDriveAppDataDriver.maskEmailAddress("ab@ex.org"))
        assertNull(GoogleDriveAppDataDriver.maskEmailAddress("not-an-email"))
        assertNull(GoogleDriveAppDataDriver.maskEmailAddress("bad@invalid"))
        assertNull(GoogleDriveAppDataDriver.maskEmailAddress(null))

        runBlocking {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"user":{"emailAddress":"User.Tester@gmail.com"}}""")
            )

            val hint = driver.fetchMaskedAccountEmailHint("tok-about-1")
            assertEquals("us***@gmail.com", hint)
            val recorded = server.takeRequest()
            assertEquals("GET", recorded.method)
            assertEquals("/drive/v3/about?fields=user(emailAddress)", recorded.path)
            assertEquals("Bearer tok-about-1", recorded.getHeader("Authorization"))

            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":"forbidden"}"""))
            assertNull(driver.fetchMaskedAccountEmailHint("tok-about-1"))
        }
    }
}
