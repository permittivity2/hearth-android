package hearth.android.feature.notes

import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.Suite
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NotesRepositoryTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }
    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private fun repo() = NotesRepository(HearthClient(Suite("example.test", server.url("/"), server.url("/"), server.url("/")), FixedToken("t"), userAgent = "test"))

    @Test fun `list with and without a search, the trash`() = runTest {
        repeat(3) { server.enqueue(json(200, """{"notes": []}""")) }
        val r = repo()
        r.list(); r.list(query = "tax"); r.list(trash = true)
        assertEquals("/api/v1/notes", server.takeRequest().path)
        assertEquals("/api/v1/notes?q=tax", server.takeRequest().path)
        assertEquals("/api/v1/notes?trash=1", server.takeRequest().path)
    }

    @Test fun `a save on an old revision becomes StaleRevision with the current note`() = runTest {
        server.enqueue(json(409, """{"error": "stale revision", "current": {"note_id": 12, "title": "Plans", "revision": 5, "body": "Changed elsewhere"}}"""))
        val e = try { repo().save(12, 3, "Plans", "mine"); null } catch (e: StaleRevision) { e }
        assertEquals(5L, e!!.current!!.revision)
        assertEquals("Changed elsewhere", e.current!!.body)
    }

    @Test fun `create leaves a blank title to the server`() = runTest {
        server.enqueue(json(201, """{"note_id": 1, "revision": 1}"""))
        repo().create("", "First line\nmore")
        assertEquals("""{"body":"First line\nmore","format":"markdown"}""", server.takeRequest().body.readUtf8())
    }

    @Test fun `markdown renders headings, lists and inline marks to text`() {
        val s = Markdown.render("# Title\n\n- one\n- **two**\n\n1. first\n\n> a quote\n\n`code` and *it* and [a link](https://x.example)\n```\nraw **not bold**\n```").text
        assertTrue(s, s.contains("Title"))
        assertTrue(s, s.contains("• one\n• two") && !s.contains("**two**"))
        assertTrue(s, s.contains("1. first"))
        assertTrue(s, s.contains("▎ a quote"))
        assertTrue(s, s.contains("code and it and a link"))
        assertTrue(s, s.contains("raw **not bold**"))
        assertTrue(Markdown.isRule("---") && Markdown.isRule(" * * * ") && !Markdown.isRule("- item") && !Markdown.isRule(""))
    }
}
