package hearth.android.feature.notes

import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.Note
import hearth.android.core.api.Suite
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NotesCacheTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }
    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private fun repo(cache: NotesCache = InMemoryNotesCache()) = NotesRepository(HearthClient(Suite("example.test", server.url("/"), server.url("/"), server.url("/")), FixedToken("t"), userAgent = "test"), cache)

    @Test fun `the whole list is cached, a search is not, and a note's body is kept once read`() = runTest {
        val r = repo()
        assertNull(r.cachedList())
        server.enqueue(json(200, """{"notes": [{"note_id": 1, "title": "Groceries", "preview": "milk", "revision": 2}, {"note_id": 2, "title": "Plan", "preview": "steps", "revision": 1}]}"""))
        r.list()
        assertEquals(listOf("Groceries", "Plan"), r.cachedList()!!.notes.map { it.title })
        server.enqueue(json(200, """{"notes": [{"note_id": 2, "title": "Plan", "revision": 1}]}"""))
        r.list(query = "plan")
        assertEquals(2, r.cachedList()!!.notes.size)
        assertNull(r.cachedNote(1))
        server.enqueue(json(200, """{"note_id": 1, "title": "Groceries", "body": "- milk\n- bread", "revision": 2}"""))
        r.get(1)
        assertEquals("- milk\n- bread", r.cachedNote(1)!!.note.body)
        server.enqueue(json(200, """{"note_id": 1, "title": "Groceries", "body": "- milk", "revision": 3}"""))
        r.save(1, 2, "Groceries", "- milk")
        assertEquals(3L, r.cachedNote(1)!!.note.revision)
        server.enqueue(json(200, """{"note_id": 1, "deleted": true}"""))
        r.trash(1)
        assertNull(r.cachedNote(1))
    }

    @Test fun `the cached list is searched on the phone when the suite is away`() = runTest {
        val r = repo()
        val notes = listOf(Note(noteId = 1, title = "Groceries", preview = "milk and bread"), Note(noteId = 2, title = "Plan", preview = "the steps", notebook = "Work"))
        assertEquals(listOf(1L), r.searchCached(notes, "bread").map { it.noteId })
        assertEquals(listOf(2L), r.searchCached(notes, "work steps").map { it.noteId })
        assertEquals(2, r.searchCached(notes, "  ").size)
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        assertTrue(runCatching { r.list() }.isFailure)
    }
}
