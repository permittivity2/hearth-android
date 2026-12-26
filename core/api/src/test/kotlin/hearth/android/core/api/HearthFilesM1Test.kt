package hearth.android.core.api

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream

/** The byte-carrying additions of M1: mail-send as multipart with files and drive ids, a chunked part, sha256. */
class HearthFilesM1Test {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }

    private fun part(name: String, bytes: ByteArray, type: String? = "text/plain") = UploadPart(name, type, bytes.size.toLong()) { ByteArrayInputStream(bytes) }

    @Test fun `mail-send with attachments goes as multipart with file parts and drive_id fields`() = runTest {
        server.enqueue(json(202, """{"message_id": "<m1@example.com>", "to": ["ann@example.com"], "saved_to": "Sent"}"""))
        val client = server.client()
        var seen = 0L
        val r = client.files.sendMailMultipart(SendMailRequest(to = listOf("ann@example.com", "bob@example.com"), cc = listOf("cc@example.com"), subject = "Photos", text = "Here", inReplyTo = "<a@x>"),
            files = listOf(part("a.txt", "hello".toByteArray()), part("b.txt", "world!".toByteArray())), driveIds = listOf(12, 13)) { done, _ -> seen = done }
        assertEquals("Sent", r.savedTo)
        assertEquals(11L, seen)
        val req = server.takeRequest()
        assertEquals("/api/v1/mail/send", req.path)
        assertTrue(req.getHeader("Content-Type")!!.startsWith("multipart/form-data"))
        val body = req.body.readUtf8()
        assertEquals(2, Regex("""name="to"""").findAll(body).count())
        assertEquals(1, Regex("""name="cc"""").findAll(body).count())
        assertTrue(body.contains("name=\"in_reply_to\"\r\n\r\n<a@x>"))
        assertEquals(2, Regex("""name="file"; filename=""").findAll(body).count())
        assertTrue(body.contains("filename=\"a.txt\"")); assertTrue(body.contains("world!"))
        assertEquals(listOf("12", "13"), Regex("""name="drive_id"\r\n\r\n(\d+)""").findAll(body).map { it.groupValues[1] }.toList())
    }

    @Test fun `a refused multipart send carries the server's sentence`() = runTest {
        server.enqueue(error(400, "bob@invalid is not an address"))
        val e = runCatching { server.client().files.sendMailMultipart(SendMailRequest(to = listOf("bob@invalid")), files = listOf(part("a.txt", "x".toByteArray()))) }.exceptionOrNull()
        assertTrue(e is ApiError); assertEquals(400, (e as ApiError).status); assertEquals("bob@invalid is not an address", e.message)
    }

    @Test fun `a chunked part is PUT as raw bytes at its number`() = runTest {
        server.enqueue(json(200, """{"ok": true, "part": 3, "received": 5}"""))
        val r = server.client().files.uploadPart("up_1", 3, "hello world".toByteArray(), length = 5)
        assertEquals(3, r.part); assertEquals(5L, r.received)
        val req = server.takeRequest()
        assertEquals("PUT", req.method)
        assertEquals("/api/v1/drive/uploads/up_1/3", req.path)
        assertEquals("application/octet-stream", req.getHeader("Content-Type"))
        assertEquals("hello", req.body.readUtf8())
    }

    @Test fun `sha256 of a part streams the file`() = runTest {
        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", server.client().files.sha256Of(part("a", "hello".toByteArray())))
    }
}
