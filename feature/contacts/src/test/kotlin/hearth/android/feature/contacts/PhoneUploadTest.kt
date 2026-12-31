package hearth.android.feature.contacts

import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.HearthJson
import hearth.android.core.api.Suite
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 0.16.0: the phone's contacts into the Hearth address book -- the preview, the mapping that makes it update not duplicate, the batches. */
class PhoneUploadTest {
    private lateinit var server: MockWebServer

    /** A fake address book: the UIDs it holds, what each import / update carried, refusals and a dropped line on demand. */
    private inner class Fake : Dispatcher() {
        val cards = linkedMapOf<String, String>()                 // uid -> the card's text (import) or the update's JSON
        val imports = mutableListOf<List<String>>()                // the UIDs of each import request
        val patches = mutableListOf<String>()
        var refuse: Set<String> = emptySet()                       // UIDs the server will not take
        var gone: Set<String> = emptySet()                         // UIDs deleted on the server (PATCH 404)
        var dropAfterImports = Int.MAX_VALUE                       // the connection drops at the (n+1)th import
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.requestUrl!!.encodedPath
            val body = request.body.readUtf8()
            return when {
                request.method == "POST" && path == "/api/v1/contacts/import" -> {
                    if (imports.size >= dropAfterImports) return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                    val text = HearthJson.parseToJsonElement(body).jsonObject["text"]!!.jsonPrimitive.content
                    val cardsIn = text.split("END:VCARD").filter { "BEGIN:VCARD" in it }
                    val uids = cardsIn.map { Regex("UID:([^\\r\\n]+)").find(it)!!.groupValues[1] }
                    imports += uids
                    var added = 0; var existed = 0; var failed = 0
                    cardsIn.zip(uids).forEach { (c, u) -> when { u in refuse -> failed++; u in cards || u in gone -> existed++; else -> { cards[u] = c; added++ } } }
                    json(200, """{"ok":true,"cards":${uids.size},"added":$added,"existed":$existed,"failed":$failed,"book":{"slug":"contacts","name":"Contacts"}}""")
                }
                request.method == "PATCH" && path.startsWith("/api/v1/contacts/") -> {
                    val uid = path.removePrefix("/api/v1/contacts/")
                    patches += uid
                    if (uid in gone || uid !in cards) json(404, """{"error":"No such contact."}""")
                    else { cards[uid] = body; json(200, """{"uid":"$uid","name":"x"}""") }
                }
                request.method == "GET" && path == "/api/v1/contacts" -> json(200, """{"items":[],"total":0,"offset":0,"limit":500,"next":null}""")
                else -> json(404, """{"error":"not here"}""")
            }
        }
    }
    private lateinit var fake: Fake
    @Before fun up() { server = MockWebServer(); fake = Fake(); server.dispatcher = fake; server.start() }
    @After fun down() { server.shutdown() }
    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private fun api() = ContactsApi.of(HearthClient(Suite("example.test", server.url("/"), server.url("/"), server.url("/")), FixedToken("t"), userAgent = "test"))

    private fun entry(key: String, name: String, email: String? = "${key.lowercase()}@x.org", accounts: Set<String> = setOf(google.key)) =
        PhoneEntry(key, phoneContact(key, name, emails = listOfNotNull(email).map { Typed(it, "home") }), accounts)
    private val google = PhoneAccount("com.google", "ann@gmail.com", 2)
    private val samsung = PhoneAccount("com.osp.app.signin", "Samsung account", 1)

    // ---- the cards ---------------------------------------------------------------------------------------------------

    @Test fun `the UID comes from the lookup key, the card is a vCard 3_0 with escapes and folding`() {
        assertEquals(PhoneUid.of("0r1-ABC"), PhoneUid.of("0r1-ABC"))
        assertNotEquals(PhoneUid.of("0r1-ABC"), PhoneUid.of("0r2-ABC"))
        assertTrue(PhoneUid.of("k").startsWith("android-") && PhoneUid.of("k").length == 8 + 32)
        val c = phoneContact("k", "Smith, Ann; Jr", NameParts(given = "Ann", family = "Smith"), emails = listOf(Typed("ann@x.org", "work", true)),
            tels = listOf(Typed("+1 555 0100", "cell")), note = "line one\nline two " + "x".repeat(120))
        val v = VCardWriter.card("android-1", c)
        assertTrue(v.startsWith("BEGIN:VCARD\r\nVERSION:3.0\r\nUID:android-1\r\nFN:Smith\\, Ann\\; Jr\r\nN:Smith;Ann;;;\r\n"))
        assertTrue(v.contains("EMAIL;TYPE=INTERNET,WORK,PREF:ann@x.org\r\n"))
        assertTrue(v.contains("TEL;TYPE=CELL:+1 555 0100\r\n"))
        assertTrue(v.contains("NOTE:line one\\nline two"))
        assertTrue("long lines are folded", v.split("\r\n").all { it.toByteArray().size <= 75 })
        assertTrue(v.endsWith("END:VCARD\r\n"))
        assertFalse(v.contains("PHOTO"))
        assertTrue(VCardWriter.card("u", c, byteArrayOf(1, 2, 3)).contains("PHOTO;ENCODING=b;TYPE=JPEG:AQID"))
    }

    // ---- the preview -------------------------------------------------------------------------------------------------

    @Test fun `everything is ticked by default, accounts, search and select all narrow it`() {
        val book = PhoneBook(listOf(entry("A", "Ann"), entry("B", "Bob"), entry("C", "Cid", accounts = setOf(samsung.key)), entry("D", "Dee", accounts = emptySet())), listOf(google, samsung))
        var s = PhoneSelection(book)
        assertEquals(listOf("A", "B", "C", "D"), s.chosen.map { it.key })
        s = s.toggle("B")
        assertEquals(listOf("A", "C", "D"), s.chosen.map { it.key })
        s = s.toggleAccount(samsung.key)
        assertEquals("an account left out leaves its contacts out (one without an account stays)", listOf("A", "D"), s.chosen.map { it.key })
        s = s.search("ann")
        assertEquals(listOf("A"), s.shown.map { it.key })
        s = s.setAllShown(false)
        assertEquals(listOf("D"), s.chosen.map { it.key })
        s = s.search("").setAllShown(true)
        assertEquals(listOf("A", "B", "D"), s.chosen.map { it.key })
        assertEquals(3, s.news); assertEquals(0, s.updates)
        assertEquals("Google · ann@gmail.com", google.label)
        assertEquals("Samsung · Samsung account", samsung.label)
        assertEquals("This phone", PhoneAccount("", "").label)
    }

    @Test fun `what was uploaded before is the same, changed or new by its content`() {
        val a = entry("A", "Ann"); val b = entry("B", "Bob")
        val up = mapOf("A" to UploadedRow("A", PhoneUid.of("A"), VCardWriter.hash(a.contact, null), 1), "B" to UploadedRow("B", PhoneUid.of("B"), "old", 1))
        val k = PhoneSelection.kinds(listOf(a, b, entry("C", "Cid")), up, photos = false)
        assertEquals(mapOf("A" to UploadKind.SAME, "B" to UploadKind.CHANGED, "C" to UploadKind.NEW), k)
        val s = PhoneSelection(PhoneBook(listOf(a, b, entry("C", "Cid")), emptyList()), k)
        assertEquals(listOf("B", "C"), s.chosen.map { it.key })
        assertEquals(1, s.unchanged); assertEquals(1, s.updates); assertEquals(1, s.news)
        assertFalse(s.ticked("A"))
        // a photo makes a card differ
        val withPhoto = a.copy(photo = byteArrayOf(9))
        assertEquals(UploadKind.CHANGED, PhoneSelection.kinds(listOf(withPhoto), up, photos = true)["A"])
        assertEquals(UploadKind.SAME, PhoneSelection.kinds(listOf(withPhoto), up, photos = false)["A"])
    }

    // ---- the upload --------------------------------------------------------------------------------------------------

    private suspend fun queue(store: PhoneUploadStore, entries: List<PhoneEntry>) {
        val up = store.uploaded()
        val sel = PhoneSelection(PhoneBook(entries, emptyList()), PhoneSelection.kinds(entries, up, false))
        store.replaceQueue(PhoneUploader.queueRows(sel.chosen, sel.kinds, up, false))
    }

    @Test fun `thousands go in batches of a hundred, and running it again adds nothing`() = runTest {
        val store = InMemoryPhoneUploadStore()
        val entries = (1..250).map { entry("k$it", "Person $it") }
        queue(store, entries)
        val out = PhoneUploader({ api() }, store).run()
        assertEquals(PhoneUploader.Outcome(250, 0, 0), out)
        assertEquals(listOf(100, 100, 50), fake.imports.map { it.size })
        assertEquals(PhoneUid.of("k1"), fake.imports[0][0])
        assertEquals(250, fake.cards.size)
        assertEquals(250, store.mapping.size)
        assertEquals(PhoneUid.of("k7"), store.mapping["k7"]!!.uid)
        // again, unchanged: nothing is chosen, nothing is sent
        queue(store, entries)
        assertTrue(store.queue().isEmpty())
        // one changed on the phone: an update of the same card, never a second card
        queue(store, entries.map { if (it.key == "k5") entry("k5", "Person Five") else it })
        assertEquals(1, store.queue().size)
        PhoneUploader({ api() }, store).run()
        assertEquals(listOf(PhoneUid.of("k5")), fake.patches)
        assertEquals(3, fake.imports.size)
        assertEquals(250, fake.cards.size)
        assertTrue(fake.cards[PhoneUid.of("k5")]!!.contains("Person Five"))
    }

    @Test fun `a refused card is found by sending its batch card by card`() = runTest {
        val store = InMemoryPhoneUploadStore()
        fake.refuse = setOf(PhoneUid.of("k3"))
        queue(store, (1..5).map { entry("k$it", "P$it") })
        val out = PhoneUploader({ api() }, store, batch = 5).run()
        assertEquals(4, out.done); assertEquals(1, out.failed)
        assertEquals(listOf(5, 1, 1, 1, 1, 1), fake.imports.map { it.size })
        assertEquals(setOf("k1", "k2", "k4", "k5"), store.mapping.keys)
        assertEquals("P3: the server refused this card", UploadProgress.of(store.queue()).errors.single())
    }

    @Test fun `cards the server had already (the phone forgot) are brought up to date, deleted ones added again`() = runTest {
        val store = InMemoryPhoneUploadStore()
        fake.cards[PhoneUid.of("k1")] = "old card"
        queue(store, listOf(entry("k1", "One"), entry("k2", "Two")))
        PhoneUploader({ api() }, store).run()
        assertTrue("an existing card was updated", PhoneUid.of("k1") in fake.patches)
        assertTrue(fake.cards[PhoneUid.of("k1")]!!.contains("One"))
        assertEquals(setOf("k1", "k2"), store.mapping.keys)
        // k2 deleted on the server, then changed on the phone: the update finds it gone and imports it again
        fake.cards.remove(PhoneUid.of("k2"))
        queue(store, listOf(entry("k2", "Two again")))
        PhoneUploader({ api() }, store).run()
        assertTrue(fake.cards[PhoneUid.of("k2")]!!.contains("Two again"))
        assertTrue(UploadProgress.of(store.queue()).finished)
    }

    @Test fun `a lost connection keeps what went up and the next run resumes with the rest`() = runTest {
        val store = InMemoryPhoneUploadStore()
        fake.dropAfterImports = 1
        queue(store, (1..30).map { entry("k$it", "P$it") })
        val first = PhoneUploader({ api() }, store, batch = 10).run()
        assertTrue(first.offline)
        assertEquals(10, first.done); assertEquals(20, first.left)
        fake.dropAfterImports = Int.MAX_VALUE
        val second = PhoneUploader({ api() }, store, batch = 10).run()
        assertEquals(PhoneUploader.Outcome(30, 0, 0), second)
        assertEquals("no card was sent twice", 30, fake.imports.flatten().toSet().size)
        assertEquals(30, fake.imports.flatten().size)
    }

    @Test fun `cancel stops between batches`() = runTest {
        val store = InMemoryPhoneUploadStore()
        queue(store, (1..30).map { entry("k$it", "P$it") })
        var batches = 0
        val out = PhoneUploader({ api() }, store, batch = 10).run(stop = { batches >= 1 }, onBatch = { batches++ })
        assertTrue(out.stopped)
        assertEquals(10, out.done); assertEquals(20, out.left)
    }

    @Test fun `the old on-this-phone contacts are offered, uploaded with their own keys, then removed from the phone`() = runTest {
        val phone = InMemoryPhoneContactsStore()
        val uploads = InMemoryPhoneUploadStore()
        val a = api()
        val repo = ContactsRepository({ a }, InMemoryContactsStore(), phone, uploads = uploads)
        repo.importFromPhone(listOf(phoneContact("lk-pat", "Pat Phoneonly", emails = listOf(Typed("pat@x.org"))), phoneContact("lk-quinn", "Quinn")))
        assertEquals("You have 2 contacts saved only on this phone. Upload them to Hearth?", legacyOffer(repo.phoneContacts().size))
        val sel = repo.preview(repo.legacyBook()).toggle("lk-quinn")
        assertEquals(1, repo.queueUpload(sel))
        assertFalse("nothing is sent before the run", fake.imports.isNotEmpty())
        repo.runUpload()
        assertEquals(listOf(listOf(PhoneUid.of("lk-pat"))), fake.imports)
        assertEquals("the uploaded one left the phone, the unticked one stays", listOf("Quinn"), repo.phoneContacts().map { it.name })
        assertTrue(repo.everUploaded())
        // the same contact read later from the phone's own address book is the same card: an update at most
        val again = repo.preview(PhoneBook(listOf(PhoneEntry("lk-pat", phoneContact("lk-pat", "Pat Phoneonly", emails = listOf(Typed("pat@x.org"))))), emptyList()))
        assertEquals(UploadKind.SAME, again.kinds["lk-pat"])
    }
}
