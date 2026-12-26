package hearth.android.feature.drive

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
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream

class DriveRepositoryTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }
    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private fun repo() = DriveRepository(HearthClient(Suite("example.test", server.url("/"), server.url("/"), server.url("/")), FixedToken("t"), userAgent = "test"))

    @Test fun `the top folder is listed with no id, a sub-folder by its id`() = runTest {
        server.enqueue(json(200, """{"total": 1, "items": [{"id": 12, "name": "Photos", "kind": "folder", "is_dir": true}]}"""))
        server.enqueue(json(200, """{"total": 0, "items": []}"""))
        val r = repo()
        assertEquals("Photos", r.list(null).items.single().name)
        r.list(12)
        assertEquals("/api/v1/drive/list", server.takeRequest().path)
        assertEquals("/api/v1/drive/list?id=12", server.takeRequest().path)
    }

    @Test fun `mkdir at the top sends dir empty, below sends the id`() = runTest {
        server.enqueue(json(200, """{"ok": true, "id": 1}""")); server.enqueue(json(200, """{"ok": true, "id": 2}"""))
        val r = repo()
        r.mkdir(null, "New"); r.mkdir(12, "New")
        assertEquals("""{"dir":"","name":"New"}""", server.takeRequest().body.readUtf8())
        assertEquals("""{"id":12,"name":"New"}""", server.takeRequest().body.readUtf8())
    }

    @Test fun `a share link comes back as the URL, a refusal as the sentence`() = runTest {
        server.enqueue(json(200, """{"ok": true, "url": "https://drive.example.test/s/abc"}"""))
        assertEquals("https://drive.example.test/s/abc", repo().shareLink(57))
        server.enqueue(json(400, """{"error": "an expiry other than 0, 1, 7 or 30 will not do"}"""))
        val e = try { repo().shareLink(57, 5); null } catch (e: ApiError) { e }
        assertEquals("an expiry other than 0, 1, 7 or 30 will not do", e!!.message)
    }

    @Test fun `uploads are cut into batches the API takes`() {
        val mb = 1024L * 1024
        val parts = listOf(30, 30, 30, 70, 5).map { n -> UploadPart("f$n", null, n * mb) { ByteArrayInputStream(ByteArray(0)) } }
        val batches = DriveRepository.batches(parts, limitBytes = 60 * mb)
        assertEquals(listOf(listOf("f30", "f30"), listOf("f30"), listOf("f70"), listOf("f5")), batches.map { b -> b.map { it.fileName } })
    }

    @Test fun `a mime type from the name`() {
        assertEquals("image/jpeg", DriveRepository.mimeOf(DriveItem(1, name = "A.JPG")))
        assertEquals("application/pdf", DriveRepository.mimeOf(DriveItem(1, name = "x.pdf")))
        assertNull(DriveRepository.mimeOf(DriveItem(1, name = "noext")))
    }
}
