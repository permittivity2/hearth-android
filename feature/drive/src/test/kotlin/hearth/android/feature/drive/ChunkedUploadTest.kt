package hearth.android.feature.drive

import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.ApiError
import hearth.android.core.api.DriveItem
import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.Suite
import hearth.android.core.api.UploadPart
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream

class ChunkedUploadTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }
    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private val chunked = AbilityIndex.parse("""{"abilities": [{"id": "drive-upload-start", "method": "POST", "path": "/api/v1/drive/uploads"}, {"id": "drive-upload-part", "method": "PUT", "path": "/api/v1/drive/uploads/{id}/{n}"}, {"id": "drive-upload-finish", "method": "POST", "path": "/api/v1/drive/uploads/{id}/finish"}, {"id": "drive-upload-cancel", "method": "DELETE", "path": "/api/v1/drive/uploads/{id}"}]}""")
    private fun repo(index: AbilityIndex = AbilityIndex.EMPTY, cache: DriveCache = InMemoryDriveCache()) =
        DriveRepository(HearthClient(Suite("example.test", server.url("/"), server.url("/"), server.url("/")), FixedToken("t"), userAgent = "test"), { index }, cache)
    private fun part(name: String, bytes: ByteArray, size: Long = bytes.size.toLong()) = UploadPart(name, "application/octet-stream", size) { ByteArrayInputStream(bytes) }

    @Test fun `a file over 64 MB needs chunks, and is refused with a sentence where the suite has none`() = runTest {
        val r = repo()
        val big = part("big.bin", ByteArray(0), size = 65L * 1024 * 1024)
        assertTrue(r.needsChunks(big)); assertTrue(!r.needsChunks(part("small.bin", ByteArray(10))))
        val e = runCatching { r.uploadChunked(null, big) }.exceptionOrNull()
        assertTrue(e is ApiError)
        assertEquals("big.bin is 65 MB; this suite's API takes 64 MB in one upload, and bigger files once its hearthd has drive-upload-start.", e!!.message)
        assertEquals(0, server.requestCount)
    }

    @Test fun `with the door the file goes as start, parts of the server's size, finish`() = runTest {
        val bytes = ByteArray(2_500_000) { (it % 251).toByte() }
        server.enqueue(json(200, """{"upload_id": "up_7", "part_size": 1048576, "expires": "2026-12-27T00:00:00Z"}"""))
        repeat(3) { server.enqueue(json(200, """{"ok": true}""")) }
        server.enqueue(json(200, """{"id": 99, "parent_id": 5, "name": "video.mp4", "size": 2500000, "kind": "video"}"""))
        val r = repo(chunked)
        val progress = mutableListOf<Long>()
        val row = r.uploadChunked(5, part("video.mp4", bytes)) { done, _ -> progress += done }
        assertEquals(99L, row.id); assertEquals("video.mp4", row.name)
        val start = server.takeRequest()
        assertEquals("POST", start.method); assertEquals("/api/v1/drive/uploads", start.path)
        val startBody = start.body.readUtf8()
        assertTrue(startBody.contains("\"parent_id\":5")); assertTrue(startBody.contains("\"size\":2500000")); assertTrue(Regex("\"sha256\":\"[0-9a-f]{64}\"").containsMatchIn(startBody))
        val sizes = (1..3).map { n -> val p = server.takeRequest(); assertEquals("/api/v1/drive/uploads/up_7/$n", p.path); assertEquals("PUT", p.method); p.bodySize }
        assertEquals(listOf(1048576L, 1048576L, 402848L), sizes)
        assertEquals("/api/v1/drive/uploads/up_7/finish", server.takeRequest().path)
        assertEquals(listOf(1048576L, 2097152L, 2500000L), progress)
    }

    @Test fun `a failed part cancels the upload and the error is the server's`() = runTest {
        server.enqueue(json(200, """{"upload_id": "up_8", "part_size": 1048576}"""))
        server.enqueue(json(507, """{"error": "the drive is full"}"""))
        server.enqueue(json(200, """{"ok": true}"""))
        val e = runCatching { repo(chunked).uploadChunked(null, part("a.bin", ByteArray(100))) }.exceptionOrNull()
        assertEquals("the drive is full", e?.message)
        server.takeRequest(); server.takeRequest()
        val cancel = server.takeRequest()
        assertEquals("DELETE", cancel.method); assertEquals("/api/v1/drive/uploads/up_8", cancel.path)
    }

    @Test fun `a listing fills the folder's cache and the trash removes from it`() = runTest {
        val r = repo()
        assertNull(r.cachedListing(null))
        server.enqueue(json(200, """{"total": 2, "items": [{"id": 1, "name": "Photos", "is_dir": true}, {"id": 2, "name": "a.txt", "size": 3}]}"""))
        r.list(null)
        assertEquals(listOf("Photos", "a.txt"), r.cachedListing(null)!!.items.map { it.name })
        server.enqueue(json(200, """{"ok": true, "trashed": 1}"""))
        r.trash(null, 2)
        assertEquals(listOf("Photos"), r.cachedListing(null)!!.items.map { it.name })
        assertNull(r.cachedListing(1))
    }

    @Test fun `the chunked row reads as an upload answer`() {
        val res = DriveRepository.asUploadResult(DriveItem(id = 3, name = "x", size = 9))
        assertEquals(1, res.uploaded); assertEquals(3L, res.items.single().id)
    }
}
