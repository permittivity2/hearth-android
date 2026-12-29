package hearth.android.feature.mail

import hearth.android.core.api.Ability
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.AbilityParam
import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.HearthJson
import hearth.android.core.api.MailMessage
import hearth.android.core.api.MailPart
import hearth.android.core.api.Suite
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/** 0.14.0: the whole message -- mail-read's headers/headers_list/parts, mail-raw, mail-part, mail-headers, and an older suite. */
class Mail014Test {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }

    private val full = AbilityIndex(abilities = listOf(
        Ability("mail-read", path = "/api/v1/mail/messages/{uid}"), Ability("mail-raw", path = "/api/v1/mail/messages/{uid}/raw"),
        Ability("mail-part", path = "/api/v1/mail/messages/{uid}/parts/{id}"), Ability("mail-headers", path = "/api/v1/mail/messages/{uid}/headers"),
        Ability("mail-send", method = "POST", path = "/api/v1/mail/send", params = listOf(AbilityParam("file", "body"))),
    ))
    private fun repo(index: AbilityIndex = full): MailRepository {
        val suite = Suite("example.test", server.url("/"), server.url("/"), server.url("/"))
        return MailRepository(HearthClient(suite, FixedToken("t"), userAgent = "test"), { index })
    }

    /** A mail-read answer of hearthd 0.126.0 for a mixed message: alternative text+html, an image, an attached message with its own text. */
    private val read0126 = """{"uid": 7, "mailbox": "INBOX", "subject": "Fwd: report", "from": "Ann <ann@example.com>",
        "headers": "Return-Path: <ann@example.com>\nReceived: from mx.example.com\n\tby mail.example.test; Tue, 29 Dec 2026 10:00:00 +0000\nDKIM-Signature: v=1; a=rsa-sha256;\n d=example.com\nSubject: =?utf-8?B?RndkOiByZXBvcnQ=?=\n",
        "headers_list": [{"name": "Return-Path", "value": "<ann@example.com>"}, {"name": "Received", "value": "from mx.example.com by mail.example.test; Tue, 29 Dec 2026 10:00:00 +0000"}, {"name": "Subject", "value": "Fwd: report"}],
        "parts": [
          {"id": "1", "parent": null, "type": "multipart/alternative", "size": null, "role": "multipart", "inline": false, "alternative": false},
          {"id": "1.1", "parent": "1", "type": "text/plain", "charset": "utf-8", "encoding": "quoted-printable", "size": 120, "role": "text", "inline": false, "alternative": true},
          {"id": "1.2", "parent": "1", "type": "text/html", "charset": "utf-8", "encoding": "base64", "size": 2048, "role": "html", "inline": false, "alternative": true},
          {"id": "2", "parent": null, "type": "image/png", "size": 4000, "disposition": "attachment", "filename": "chart.png", "content_id": null, "role": "attachment", "attachment": 1, "inline": false, "alternative": false},
          {"id": "3", "parent": null, "type": "message/rfc822", "size": 900, "disposition": "attachment", "filename": null, "role": "attachment", "attachment": 2, "inline": false, "alternative": false},
          {"id": "10", "parent": null, "type": "application/pdf", "size": 10, "role": "attachment", "attachment": 3, "inline": false, "alternative": false}
        ],
        "attachments": [{"index": 1, "name": "chart.png", "type": "image/png", "size": 4000, "content_id": null, "inline": false}, {"index": 2, "name": "report.eml", "type": "message/rfc822", "size": 900}]}"""

    @Test fun `mail-read of 0_126_0 gives the raw headers, the list and every part`() {
        val m = HearthJson.decodeFromString(MailMessage.serializer(), read0126)
        assertTrue(WholeMessage.rawHeaders(m)!!.contains("Received: from mx.example.com\n\tby mail.example.test"))
        assertEquals(3, m.headersList.size)
        assertEquals("Fwd: report", m.headersList.last().value)
        assertEquals(6, m.parts.size)
        assertTrue(m.parts[0].isContainer)
        assertEquals("1", m.parts[1].parent)
        assertTrue(m.parts[2].alternative)
        assertTrue(m.parts[4].isMessage)
        assertEquals(1, m.parts[1].depth)
    }

    @Test fun `an older suite's answer has none of it and still reads`() {
        val m = HearthJson.decodeFromString(MailMessage.serializer(), """{"uid": 3, "subject": "old", "from": "a@b", "text": "hi"}""")
        assertNull(WholeMessage.rawHeaders(m))
        assertTrue(m.headersList.isEmpty() && m.parts.isEmpty())
        assertNull(WholeMessage.decodedHeaders(m.headersList))
        assertTrue(WholeMessage.rows(m.parts).isEmpty())
        val r = repo(AbilityIndex(abilities = listOf(Ability("mail-read", path = "/api/v1/mail/messages/{uid}"))))
        assertFalse(r.hasRaw); assertFalse(r.hasParts); assertFalse(r.hasHeaders); assertFalse(r.canForwardAsAttachment)
        assertTrue(repo().canForwardAsAttachment)
    }

    @Test fun `parts are listed in section order with depth and words, a nested message openable`() {
        val m = HearthJson.decodeFromString(MailMessage.serializer(), read0126)
        val shuffled = m.parts.reversed()
        val rows = WholeMessage.rows(shuffled)
        assertEquals(listOf("1", "1.1", "1.2", "2", "3", "10"), rows.map { it.part.id })
        assertEquals(listOf(0, 1, 1, 0, 0, 0), rows.map { it.depth })
        assertEquals("Attached message", rows[4].title)
        assertEquals("chart.png", rows[3].title)
        assertTrue(rows[1].detail.contains("text/plain") && rows[1].detail.contains("alternative"))
        assertEquals(WholeMessage.PartAction.NONE, WholeMessage.actionFor(rows[0].part))
        assertEquals(WholeMessage.PartAction.VIEW_TEXT, WholeMessage.actionFor(rows[1].part))
        assertEquals(WholeMessage.PartAction.OPEN, WholeMessage.actionFor(rows[2].part)) // HTML: never rendered from a part, opened or saved
        assertEquals(WholeMessage.PartAction.VIEW_IMAGE, WholeMessage.actionFor(rows[3].part))
        assertEquals(WholeMessage.PartAction.VIEW_MESSAGE, WholeMessage.actionFor(rows[4].part))
        assertEquals("part-3.eml", WholeMessage.partFileName(rows[4].part))
        assertEquals("part-1.2.html", WholeMessage.partFileName(rows[2].part))
        assertTrue(WholeMessage.compareIds("1.10", "1.9") > 0)
    }

    @Test fun `names of an eml`() {
        assertEquals("Fwd_ report.eml", WholeMessage.emlName("Fwd: report"))
        assertEquals("message.eml", WholeMessage.emlName("  "))
        assertEquals("message.eml", WholeMessage.emlName(null))
        assertEquals("a_b.eml", WholeMessage.emlName("a/b"))
        assertTrue(WholeMessage.emlName("x".repeat(300)).length <= 124)
    }

    @Test fun `find in text marks every match ignoring case`() {
        val t = "DKIM-Signature: a\nReceived: x\nreceived: y"
        assertEquals(2, WholeMessage.matches(t, "received").size)
        assertEquals(18 until 26, WholeMessage.matches(t, "RECEIVED")[0])
        assertEquals(3, WholeMessage.matches(t, ": ").size)
        assertTrue(WholeMessage.matches(t, "").isEmpty())
    }

    @Test fun `the source preview cuts at the limit without breaking a character`() {
        val f = File.createTempFile("src", ".eml"); f.deleteOnExit()
        f.writeBytes("Subject: été\r\n\r\nbody\r\n".toByteArray())
        val (all, more) = WholeMessage.preview(f, 1000)
        assertEquals("Subject: été\n\nbody\n", all); assertFalse(more)
        val (cut, more2) = WholeMessage.preview(f, 10) // "Subject: " + the first byte of é
        assertEquals("Subject: ", cut); assertTrue(more2)
        assertFalse(WholeMessage.decode(byteArrayOf(0x41, 0xFF.toByte())).isEmpty())
    }

    @Test fun `encoded words and folded lines of an attached message`() {
        val src = "From: =?utf-8?Q?J=C3=BCrgen?= <j@example.com>\r\nSubject: =?utf-8?B?SGVsbG8=?=\r\n =?utf-8?B?IHdvcmxk?=\r\nTo: a@b\r\nDate: Tue, 29 Dec 2026 10:00:00 +0000\r\n\r\nBody: not a header\r\n"
        val s = WholeMessage.summary(src).toMap()
        assertEquals("Jürgen <j@example.com>", s["From"])
        assertEquals("Hello world", s["Subject"])
        assertEquals("a@b", s["To"])
        assertNull(s["Body"])
        assertEquals("a_b c", WholeMessage.decodeWords("a_b c"))
        assertEquals("x y", WholeMessage.decodeWords("=?iso-8859-1?Q?x_y?="))
    }

    @Test fun `mail-raw streams the eml, its bytes match X-Hearth-Sha256, and it is asked by mailbox`() = runTest {
        val eml = "Return-Path: <a@b>\r\nSubject: t\r\nContent-Type: text/plain; charset=iso-8859-1\r\n\r\ncafé ÿ\r\n".toByteArray(Charsets.ISO_8859_1)
        val sha = WholeMessage.sha256(eml)
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "message/rfc822").setHeader("Content-Disposition", "attachment; filename=\"t.eml\"")
            .setHeader("X-Hearth-Sha256", sha.uppercase()).setBody(Buffer().write(eml)))
        val out = ByteArrayOutputStream()
        val hashing = WholeMessage.Sha256Stream(out)
        val info = repo().rawMessage("Archive/2026", 7, hashing)
        assertArrayEquals(eml, out.toByteArray())
        assertEquals(sha, info.sha256)
        assertEquals(true, WholeMessage.verified(info.sha256, hashing.hex()))
        assertEquals(false, WholeMessage.verified(info.sha256, WholeMessage.sha256(byteArrayOf(1))))
        assertNull(WholeMessage.verified(null, hashing.hex()))
        assertEquals("t.eml", info.fileName)
        assertEquals("/api/v1/mail/messages/7/raw?mailbox=Archive%2F2026", server.takeRequest().path)
    }

    @Test fun `mail-part by its id, as UTF-8 for a text and as an attachment for Save`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "text/plain; charset=utf-8").setBody("hello"))
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "message/rfc822").setBody("Subject: inner\r\n\r\nx"))
        val r = repo()
        val out = ByteArrayOutputStream()
        r.partBytes("INBOX", 7, "1.1", out, utf8 = true)
        assertEquals("hello", out.toString("UTF-8"))
        r.partBytes("INBOX", 7, "3", ByteArrayOutputStream(), download = true)
        assertEquals("/api/v1/mail/messages/7/parts/1.1?mailbox=INBOX&charset=utf-8", server.takeRequest().path)
        assertEquals("/api/v1/mail/messages/7/parts/3?mailbox=INBOX&download=1", server.takeRequest().path)
    }

    @Test fun `mail-headers gives the section for a suite whose mail-read left it out, and refusals keep their sentence`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("""{"uid": 7, "mailbox": "INBOX", "headers": "Received: x\n", "headers_list": [{"name": "Received", "value": "x"}]}"""))
        server.enqueue(MockResponse().setResponseCode(413).setHeader("Content-Type", "application/json").setBody("""{"error": "the message is 80 MB; the API serves at most 64 MB of one message"}"""))
        val r = repo()
        val h = r.headers("INBOX", 7)
        assertEquals("Received: x\n", h.headers)
        assertEquals("Received: x", WholeMessage.decodedHeaders(h.headersList))
        assertEquals("/api/v1/mail/messages/7/headers?mailbox=INBOX", server.takeRequest().path)
        val e = runCatching { r.rawMessage("INBOX", 8, ByteArrayOutputStream()) }.exceptionOrNull()
        assertTrue(e!!.message!!.contains("64 MB"))
    }

    @Test fun `the HTML viewer finds a cid among the parts and reads the whole HTML when it was cut`() {
        val parts = listOf(MailPart("1", type = "multipart/related", role = "multipart"), MailPart("1.1", parent = "1", type = "text/html", role = "html"),
            MailPart("1.2", parent = "1", type = "image/png", contentId = "<logo@x>", inline = true))
        assertEquals("1.2", WholeMessage.partForCid("logo@x", parts)?.id)
        assertEquals("1.2", WholeMessage.partForCid("cid:<LOGO@x>", parts)?.id)
        assertNull(WholeMessage.partForCid("nothing", parts))
        val cut = MailMessage(uid = 1, html = "<p>", htmlTruncated = true, parts = parts)
        assertEquals("1.1", WholeMessage.fullHtmlPart(cut)?.id)
        assertNull(WholeMessage.fullHtmlPart(cut.copy(htmlTruncated = false)))
    }

    @Test fun `forward as attachment's eml rides the compose route and the outbox`() {
        val a = listOf(OutboxAttachment("content://com.x.files/forward/1/Fwd_ a.eml", "Fwd_ a\t.eml", "message/rfc822", 1234), OutboxAttachment("content://y/2", "b.pdf", null, -1))
        val back = SeedAttachments.decode(SeedAttachments.encode(a))
        assertEquals(2, back.size)
        assertEquals("Fwd_ a .eml", back[0].name)
        assertEquals("message/rfc822", back[0].type)
        assertEquals(1234L, back[0].size)
        assertNull(back[1].type)
        assertTrue(SeedAttachments.decode("").isEmpty())
        assertTrue(SeedAttachments.decode(null).isEmpty())
    }

    @Test fun `forwarded copies older than two weeks are pruned`() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val old = WholeMessageFiles.forward(dir, "INBOX", 1, "a.eml", now = 0).also { it.parentFile!!.mkdirs(); it.writeText("x") }
        old.parentFile!!.setLastModified(1000)
        val fresh = WholeMessageFiles.forward(dir, "INBOX", 2, "b.eml").also { it.parentFile!!.mkdirs(); it.writeText("y") }
        WholeMessageFiles.prune(dir)
        assertFalse(old.exists()); assertTrue(fresh.exists())
        dir.deleteRecursively()
    }

    @Test fun `an attached message is read by the app - its text and its own parts`() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)
        val b64 = java.util.Base64.getMimeEncoder().encodeToString(png)
        val inner = ("From: =?utf-8?q?J=C3=BCrgen?= <j@example.com>\r\nSubject: Inner\r\nMIME-Version: 1.0\r\n" +
            "Content-Type: multipart/mixed; boundary=\"==b==\"\r\n\r\npreamble\r\n--==b==\r\nContent-Type: text/plain; charset=\"utf-8\"\r\n" +
            "Content-Transfer-Encoding: quoted-printable\r\n\r\nCaf=C3=A9 line one,=\r\n still one\r\n--==b==\r\nContent-Type: image/png\r\n" +
            "Content-Transfer-Encoding: base64\r\nContent-Disposition: attachment; filename=\"square.png\"\r\n\r\n$b64\r\n--==b==--\r\nepilogue\r\n").toByteArray(Charsets.ISO_8859_1)
        val root = MiniMime.parse(inner)
        assertTrue(root.isMultipart)
        assertEquals(2, root.children.size)
        val (node, text) = MiniMime.bodyText(root)!!
        assertEquals("1", node.path)
        assertEquals("2", MiniMime.leaves(root)[1].path)
        assertEquals("Caf\u00e9 line one, still one", text.trim())
        val rest = MiniMime.leaves(root).filter { it !== node }
        assertEquals(1, rest.size)
        assertEquals("square.png", MiniMime.fileName(rest[0]))
        assertArrayEquals(png, rest[0].decoded())
        // a message that is one text part, no Content-Type
        val plain = MiniMime.parse("Subject: x\r\n\r\nhello\r\n".toByteArray())
        assertEquals("hello", MiniMime.bodyText(plain)!!.second.trim())
        assertEquals("image/png" to mapOf("name" to "a b.png"), MiniMime.parseValue("image/PNG; name=\"a b.png\""))
    }
}
