package hearth.android.feature.contacts

import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.Suite
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ContactsRepositoryTest {
    private lateinit var server: MockWebServer
    private var queued = 0
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }
    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private fun repo(store: ContactsStore = InMemoryContactsStore()): ContactsRepository {
        val client = HearthClient(Suite("example.test", server.url("/"), server.url("/"), server.url("/")), FixedToken("t"), userAgent = "test")
        val api = ContactsApi.of(client)
        return ContactsRepository({ api }, store) { queued++ }
    }
    private val ann = """{"uid":"a1","name":"Ann Other","email":"ann@example.com","emails":[{"value":"ann@example.com","type":"work","pref":1}],"tels":[{"value":"+1 555 0100","type":"cell","pref":true}],"starred":false,"labels":["Friends"],"etag":"\"e1\"","book":"contacts"}"""

    @Test fun `refresh walks every page and replaces the copy`() = runTest {
        server.enqueue(json(200, """{"items":[$ann],"total":2,"offset":0,"limit":500,"next":1}"""))
        server.enqueue(json(200, """{"items":[{"uid":"b2","name":"Bob"}],"total":2,"offset":1,"limit":500,"next":null}"""))
        val r = repo()
        val list = r.refresh()
        assertEquals(listOf("Ann Other", "Bob"), list.map { it.name })
        assertEquals("/api/v1/contacts?limit=500&offset=0", server.takeRequest().path)
        assertEquals("/api/v1/contacts?limit=500&offset=1", server.takeRequest().path)
        assertTrue(list.first().emails.first().pref)
        assertTrue(r.cached().fetchedAt != null)
    }

    @Test fun `a new contact shows at once and goes out with only the keys given`() = runTest {
        val r = repo()
        val made = r.create(ContactForm(given = "Cy", family = "New", tels = listOf("555 0199" to "cell"), emails = listOf("" to "home")).toWrite())
        assertTrue(made.isLocal)
        assertEquals("Cy New", r.cached().contacts.single().name)
        assertEquals(1, queued)
        server.enqueue(json(201, """{"uid":"srv1","name":"Cy New","n":{"given":"Cy","family":"New"},"etag":"\"x\""}"""))
        val run = r.sync()
        assertEquals(1, run.sent)
        val req = server.takeRequest()
        assertEquals("POST", req.method); assertEquals("/api/v1/contacts", req.path)
        val body = req.body.readUtf8()
        assertTrue(body, body.contains("\"given\":\"Cy\"") && body.contains("\"tels\":[{\"value\":\"555 0199\",\"type\":\"cell\",\"pref\":true}]"))
        assertFalse(body, body.contains("etag") || body.contains("null"))
        assertEquals(listOf("srv1"), r.cached().contacts.map { it.uid })
        assertTrue(r.pending().isEmpty())
    }

    @Test fun `a change to a card made offline follows the card's new uid once its create went through`() = runTest {
        val r = repo()
        val local = r.create(ContactWrite(name = "Dee"))
        r.update(local.uid, ContactWrite(org = "Acme"))
        r.setStar(local.uid, true)
        assertEquals("Acme", r.cached().contacts.single().org)
        assertTrue(r.cached().contacts.single().starred)
        server.enqueue(json(201, """{"uid":"d9","name":"Dee"}"""))
        server.enqueue(json(200, """{"uid":"d9","name":"Dee","org":"Acme","etag":"\"2\""}"""))
        server.enqueue(json(200, """{"uid":"d9","starred":true}"""))
        assertEquals(3, r.sync().sent)
        server.takeRequest()
        assertEquals("/api/v1/contacts/d9", server.takeRequest().path)
        assertEquals("/api/v1/contacts/d9/star", server.takeRequest().path)
        val c = r.cached().contacts.single()
        assertEquals("d9", c.uid); assertEquals("Acme", c.org); assertTrue(c.starred)
    }

    @Test fun `no connection keeps the change waiting, a refusal keeps its sentence`() = runTest {
        val r = repo()
        r.delete("a1")
        server.enqueue(json(503, """{"error":"The contacts server did not answer: x"}"""))
        val run = r.sync()
        assertTrue(run.shouldRetry)
        assertFalse(r.pending().single().failed)
        server.enqueue(json(400, """{"error":"birthday is not a date"}"""))
        r.sync()
        val op = r.pending().single()
        assertTrue(op.failed); assertEquals("birthday is not a date", op.error)
    }

    @Test fun `a change refused as made elsewhere can be sent again over it, without the etag`() = runTest {
        val store = InMemoryContactsStore()
        store.replaceAll(listOf(Contact(uid = "a1", name = "Ann", etag = "\"e1\"")))
        val r = repo(store)
        r.update("a1", ContactWrite(note = "mine", etag = "\"e1\""))
        server.enqueue(json(409, """{"error":"changed meanwhile","current":{"uid":"a1"}}"""))
        r.sync()
        val op = r.pending().single()
        assertTrue(op.conflict)
        assertEquals("\"e1\"", op.write?.etag)
        r.retry(op.id, force = true)
        assertNull(r.pending().single().write?.etag)
        server.takeRequest()
        server.enqueue(json(200, """{"uid":"a1","name":"Ann","note":"mine","etag":"\"e2\""}"""))
        assertEquals(1, r.sync().sent)
        assertFalse(server.takeRequest().body.readUtf8().contains("etag"))
    }

    @Test fun `the suite's list keeps the waiting changes on top`() = runTest {
        val r = repo()
        server.enqueue(json(200, """{"items":[$ann,{"uid":"b2","name":"Bob"}],"next":null}"""))
        r.refresh()
        r.delete("b2"); r.update("a1", ContactWrite(org = "Acme")); r.create(ContactWrite(name = "Zed"))
        server.enqueue(json(200, """{"items":[$ann,{"uid":"b2","name":"Bob"}],"next":null}"""))
        val again = r.refresh()
        assertEquals(listOf("Ann Other", "Zed"), again.map { it.name })
        assertEquals("Acme", again.first().org)
    }

    @Test fun `deleting a card never sent forgets it and its changes`() = runTest {
        val r = repo()
        val local = r.create(ContactWrite(name = "Gone"))
        r.update(local.uid, ContactWrite(org = "x"))
        r.delete(local.uid)
        assertTrue(r.pending().isEmpty()); assertTrue(r.cached().contacts.isEmpty())
        assertEquals(0, r.sync().sent)
    }

    @Test fun `trash, restore, labels and import ask the right doors`() = runTest {
        val r = repo()
        server.enqueue(json(200, """{"items":[{"uid":"t1","name":"Old","trashed":"2026-12-29T02:58:22Z"}],"days":30}"""))
        server.enqueue(json(200, """{"uid":"t1","name":"Old"}"""))
        server.enqueue(json(200, """{"items":[{"name":"Friends","count":2}],"total":1}"""))
        server.enqueue(json(200, """{"ok":true,"cards":3,"added":2,"existed":1,"failed":0}"""))
        assertEquals("Old", r.trash().single().name)
        r.restore("t1")
        assertEquals(2, r.labels().single().count)
        val imp = r.import("BEGIN:VCARD\nEND:VCARD", "a.vcf")
        assertEquals(2, imp.added)
        assertEquals("/api/v1/contacts/trash", server.takeRequest().path)
        assertEquals("/api/v1/contacts/t1/restore", server.takeRequest().path)
        assertEquals("/api/v1/contacts/labels", server.takeRequest().path)
        val i = server.takeRequest(); assertEquals("/api/v1/contacts/import", i.path); assertTrue(i.body.readUtf8().contains("\"name\":\"a.vcf\""))
    }

    @Test fun `a send cut off by a closed screen stays waiting, never refused`() = runTest {
        val store = InMemoryContactsStore()
        val r = repo(store)
        r.create(ContactForm(given = "Slow", family = "Card").toWrite())
        server.enqueue(json(201, ann).setHeadersDelay(3, java.util.concurrent.TimeUnit.SECONDS))
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { r.sync() }
        server.takeRequest()
        job.cancel(); job.join()
        val op = store.ops().single()
        assertFalse(op.failed)
    }
}
