package hearth.android.core.api

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class HearthFilesTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }

    @Test fun `a download carries the drive's name and type and reports progress`() = runTest {
        val bytes = ByteArray(100_000) { (it % 251).toByte() }
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "image/jpeg").setHeader("Content-Disposition", "attachment; filename=\"a.jpg\"; filename*=UTF-8''%C3%A5.jpg").setBody(Buffer().write(bytes)))
        val out = ByteArrayOutputStream()
        var last = 0L to 0L
        val info = server.client().files.downloadDriveFile(57, out) { d, t -> last = d to t }
        assertEquals("å.jpg", info.fileName)
        assertEquals("image/jpeg", info.contentType)
        assertEquals(100_000L, info.length)
        assertTrue(bytes.contentEquals(out.toByteArray()))
        assertEquals(100_000L to 100_000L, last)
        assertEquals("/api/v1/drive/file?id=57", server.takeRequest().path)
    }

    @Test fun `a broken download resumes with a Range request`() = runTest {
        val bytes = ByteArray(50_000) { (it % 13).toByte() }
        // the first answer promises 50,000 bytes and the socket dies after half of them; the second serves the rest as 206
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/octet-stream").setBody(Buffer().write(bytes)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 25000-49999/50000").setBody(Buffer().write(bytes, 25_000, 25_000)))
        val out = ByteArrayOutputStream()
        val info = server.client().files.download(server.url("/api/v1/drive/file?id=1").toString(), out)
        assertEquals(50_000, out.size())
        assertTrue(bytes.contentEquals(out.toByteArray()))
        assertEquals(50_000L, info.length)
        assertNull(server.takeRequest().getHeader("Range"))
        assertEquals("bytes=25000-", server.takeRequest().getHeader("Range"))
    }

    @Test fun `a download of a missing file is the API's sentence`() = runTest {
        server.enqueue(error(404, "no such file"))
        val e = try { server.client().files.downloadDriveFile(9, ByteArrayOutputStream()); null } catch (e: ApiError) { e }
        assertEquals("no such file", e!!.message)
    }

    @Test fun `an upload is multipart with the folder id and one file part each`() = runTest {
        server.enqueue(json(200, """{"ok": true, "uploaded": 2, "folders": 0, "skipped": [], "notice": "2 files uploaded.", "items": [{"id": 57, "path": "Photos/a.txt", "name": "a.txt", "size": 5}, {"id": 58, "path": "Photos/b.txt", "name": "b.txt", "size": 3}]}"""))
        val parts = listOf(UploadPart("a.txt", "text/plain", 5) { ByteArrayInputStream("hello".toByteArray()) }, UploadPart("b.txt", "text/plain", 3) { ByteArrayInputStream("hey".toByteArray()) })
        var progressed = 0L
        val r = server.client().files.uploadToDrive(12, parts) { d, _ -> progressed = d }
        assertEquals(2, r.uploaded)
        assertEquals(8L, progressed)
        val req = server.takeRequest()
        assertEquals("/api/v1/drive/upload", req.path)
        val body = req.body.readUtf8()
        assertTrue(body.contains("name=\"id\"") && body.contains("\r\n12\r\n"))
        assertEquals(2, Regex("name=\"file\"; filename=\"").findAll(body).count())
        assertTrue(body.contains("hello") && body.contains("hey"))
    }

    @Test fun `the filename of a Content-Disposition`() {
        assertEquals("a.jpg", HearthFiles.fileNameOf("attachment; filename=a.jpg"))
        assertEquals("my file.pdf", HearthFiles.fileNameOf("attachment; filename=\"my file.pdf\""))
        assertEquals("ü.txt", HearthFiles.fileNameOf("attachment; filename=\"u.txt\"; filename*=UTF-8''%C3%BC.txt"))
        assertNull(HearthFiles.fileNameOf(null))
        assertNull(HearthFiles.fileNameOf("inline"))
    }
}
