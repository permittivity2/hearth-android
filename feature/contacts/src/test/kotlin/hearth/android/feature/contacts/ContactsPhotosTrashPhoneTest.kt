package hearth.android.feature.contacts

import hearth.android.core.api.Ability
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.Abilities
import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.Suite
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 0.8.0: the card's photo, deleting for good, and the phone's own contacts that never reach the suite. */
class ContactsPhotosTrashPhoneTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }
    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private fun repo(store: ContactsStore = InMemoryContactsStore(), phone: PhoneContactsStore = InMemoryPhoneContactsStore(), abilities: ContactsAbilities = ContactsAbilities.ALL): ContactsRepository {
        val client = HearthClient(Suite("example.test", server.url("/"), server.url("/"), server.url("/")), FixedToken("t"), userAgent = "test")
        val api = ContactsApi.of(client)
        return ContactsRepository({ api }, store, phone, { abilities }, shrink = { it })
    }
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)

    @Test fun `a photo is fetched once per etag and kept on the phone`() = runTest {
        val store = InMemoryContactsStore()
        val r = repo(store)
        val ann = Contact(uid = "a1", name = "Ann", hasPhoto = true, etag = "\"e1\"")
        store.put(ann)
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "image/jpeg").setBody(Buffer().write(jpeg)))
        assertArrayEquals(jpeg, r.photo(ann))
        assertEquals("/api/v1/contacts/a1/photo", server.takeRequest().path)
        assertArrayEquals(jpeg, r.photo(ann))            // the copy: no second request
        assertArrayEquals(jpeg, r.cachedPhoto(ann))
        assertEquals(1, server.requestCount)
        val moved = ann.copy(etag = "\"e2\"")             // the card changed: its photo is asked again
        assertNull(r.cachedPhoto(moved))
        server.enqueue(json(404, """{"error":"This contact has no photo."}"""))
        assertNull(r.photo(moved))
        assertNull(r.photo(moved))                        // "none" is remembered for that etag
        assertEquals(2, server.requestCount)
    }

    @Test fun `no photo is asked for a card without one, a phone import, or a suite without contacts-photo`() = runTest {
        val noAbility = repo(abilities = ContactsAbilities.NONE)
        assertNull(noAbility.photo(Contact(uid = "a1", hasPhoto = true, etag = "1")))
        val r = repo()
        assertNull(r.photo(Contact(uid = "a2", hasPhoto = false, etag = "1")))
        assertNull(r.photo(phoneContact("k1", "Pat Phone").copy(hasPhoto = true)))
        assertNull(r.photo(Contact(uid = Contact.LOCAL_PREFIX + "x", hasPhoto = true)))
        assertEquals(0, server.requestCount)
    }

    @Test fun `the whole card's photo info says whether one is stored`() {
        assertTrue(Contact(uid = "a", photo = PhotoInfo(mime = "image/png", bytes = 10)).photoStored)
        assertFalse(Contact(uid = "a", hasPhoto = true, photo = PhotoInfo(uri = "https://example.com/p.jpg")).photoStored)
        assertTrue(Contact(uid = "a", hasPhoto = true).photoStored)
        val c = hearth.android.core.api.HearthJson.decodeFromString(Contact.serializer(), """{"uid":"a","name":"A","has_photo":1,"photo":{"mime":"image/jpeg","bytes":1234}}""")
        assertEquals(1234L, c.photo?.bytes); assertTrue(c.photoStored)
    }

    @Test fun `set and remove a photo ask the right doors and move the card's etag`() = runTest {
        val store = InMemoryContactsStore()
        val r = repo(store)
        store.put(Contact(uid = "a1", name = "Ann", etag = "\"e1\""))
        server.enqueue(json(200, """{"uid":"a1","photo":{"mime":"image/jpeg","bytes":8},"etag":"\"e2\""}"""))
        val after = r.setPhoto("a1", jpeg)
        val put = server.takeRequest()
        assertEquals("PUT", put.method); assertEquals("/api/v1/contacts/a1/photo", put.path)
        assertTrue(put.getHeader("Content-Type")!!.startsWith("image/jpeg"))
        assertArrayEquals(jpeg, put.body.readByteArray())
        assertEquals("\"e2\"", after.etag); assertTrue(after.photoStored)
        assertEquals("\"e2\"", store.contact("a1")!!.etag)
        assertArrayEquals(jpeg, r.cachedPhoto(store.contact("a1")!!))
        server.enqueue(json(200, """{"uid":"a1","photo":null,"etag":"\"e3\""}"""))
        val gone = r.removePhoto("a1")
        val del = server.takeRequest()
        assertEquals("DELETE", del.method); assertEquals("/api/v1/contacts/a1/photo", del.path)
        assertFalse(gone.photoStored); assertEquals("\"e3\"", store.contact("a1")!!.etag)
        assertNull(r.photo(store.contact("a1")!!))
        assertEquals(2, server.requestCount)
    }

    @Test fun `empty trash and delete for good say confirm`() = runTest {
        val r = repo()
        server.enqueue(json(200, """{"ok":1,"deleted":3,"failed":1}"""))
        val res = r.emptyTrash()
        assertEquals(3, res.deleted); assertEquals(1, res.failed)
        val e = server.takeRequest()
        assertEquals("POST", e.method); assertEquals("/api/v1/contacts/trash/empty", e.path)
        assertEquals("""{"confirm":true}""", e.body.readUtf8())
        server.enqueue(json(200, """{"ok":1,"uid":"t1"}"""))
        r.destroy("t1")
        val d = server.takeRequest()
        assertEquals("DELETE", d.method); assertEquals("/api/v1/contacts/trash/t1?confirm=true", d.path)
    }

    @Test fun `the index decides what shows`() {
        val idx = AbilityIndex(abilities = listOf(Ability(Abilities.Ids.CONTACTS_PHOTO), Ability(Abilities.Ids.CONTACTS_DESTROY)))
        val a = ContactsAbilities.of(idx)
        assertTrue(a.photo); assertTrue(a.destroy)
        assertFalse(a.setPhoto); assertFalse(a.removePhoto); assertFalse(a.emptyTrash)
        assertEquals(ContactsAbilities.NONE, ContactsAbilities.of(AbilityIndex.EMPTY))
    }

    // ---- the phone's own contacts ----

    private val pat = phoneContact("lk-pat", "Pat Phoneonly", tels = listOf(Typed("+1 555 0142", "cell", true)), emails = listOf(Typed("pat@phone.example", "home")))
    private val quinn = phoneContact("lk-quinn", "Quinn Localperson", tels = listOf(Typed("555 0177", "home")))

    @Test fun `phone imports never reach the sync path or any request`() = runTest {
        val store = InMemoryContactsStore()
        val phone = InMemoryPhoneContactsStore()
        val r = repo(store, phone)
        assertEquals(2, r.importFromPhone(listOf(pat, quinn)))
        // everything a screen could ask of a phone import: nothing is queued
        r.setStar(pat.uid, true)
        r.update(pat.uid, ContactWrite(name = "Changed", etag = "x"))
        r.delete(quinn.uid)
        assertTrue(r.pending().isEmpty())
        assertTrue(store.contacts().isEmpty())               // not in the suite's copy either
        // a real change goes, alone
        r.create(ContactWrite(name = "Server Sam"))
        server.enqueue(json(201, """{"uid":"s1","name":"Server Sam","etag":"\"1\""}"""))
        server.enqueue(json(200, """{"items":[{"uid":"s1","name":"Server Sam"}],"total":1,"next":null}"""))
        assertEquals(1, r.sync().sent)
        r.refresh()
        assertEquals(2, server.requestCount)
        val requests = List(server.requestCount) { server.takeRequest() }
        requests.forEach { q -> assertNoPhoneData(q) }
        assertEquals(listOf("POST /api/v1/contacts", "GET /api/v1/contacts?limit=500&offset=0"), requests.map { "${it.method} ${it.path}" })
        // the suite's list replaced the copy; the phone's imports are untouched and still apart
        assertEquals(listOf("s1"), store.contacts().map { it.uid })
        assertEquals(listOf("Pat Phoneonly", "Quinn Localperson"), r.phoneContacts().map { it.name })
        assertEquals("Pat Phoneonly", r.get(pat.uid).name)  // the card opens from the phone, no request
        assertEquals(2, server.requestCount)
    }

    @Test fun `a phone import never gets a photo set on the suite`() = runTest {
        val store = InMemoryContactsStore()
        val r = repo(store)
        val err = runCatching { r.setPhoto(pat.uid, jpeg) }.exceptionOrNull()
        assertTrue(err is IllegalArgumentException)
        assertEquals(0, server.requestCount)
    }

    @Test fun `a re-import refreshes by lookup key and remove takes them all`() = runTest {
        val r = repo()
        r.importFromPhone(listOf(pat, quinn))
        r.importFromPhone(listOf(pat.copy(name = "Pat Renamed"), phoneContact("lk-new", "Nora New")))
        assertEquals(listOf("Nora New", "Pat Renamed"), r.phoneContacts().map { it.name })
        assertEquals(setOf("phone-lk-pat", "phone-lk-new"), r.phoneContacts().map { it.uid }.toSet())
        r.removePhoneImports()
        assertTrue(r.phoneContacts().isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test fun `phone imports are searched and filed with the rest, never in favorites`() {
        val all = listOf(Contact(uid = "s1", name = "Ann Server", starred = true), pat, quinn)
        assertEquals(listOf("Pat Phoneonly"), ContactFilter.apply(all, "0142", null, false).map { it.name })
        assertEquals(listOf("Quinn Localperson"), ContactFilter.apply(all, "quinn", null, false).map { it.name })
        assertEquals(listOf("Ann Server", "Pat Phoneonly", "Quinn Localperson"), ContactFilter.apply(all, "", null, false).map { it.name })
        assertEquals(listOf("Ann Server"), ContactFilter.apply(all, "", null, true).map { it.name })
        assertTrue(pat.isPhoneOnly && !pat.isLocal)
    }

    private fun assertNoPhoneData(q: RecordedRequest) {
        val text = q.path + " " + q.body.clone().readUtf8()
        listOf("Pat", "Quinn", "phone-", "0142", "0177", "pat@phone").forEach { assertFalse("$it in ${q.method} $text", text.contains(it)) }
    }
}
