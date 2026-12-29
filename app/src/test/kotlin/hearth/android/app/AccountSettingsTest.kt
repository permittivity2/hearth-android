package hearth.android.app

import hearth.android.app.home.AccountSettingsSource
import hearth.android.app.home.AiApprovalsViewModel
import hearth.android.app.home.AskAvailability
import hearth.android.app.home.BlockedViewModel
import hearth.android.app.home.IdentitiesViewModel
import hearth.android.app.home.IdentityEditViewModel
import hearth.android.app.home.SearchViewModel
import hearth.android.core.api.AiConsent
import hearth.android.core.api.AiConsents
import hearth.android.core.api.ApiError
import hearth.android.core.api.BlockResult
import hearth.android.core.api.BlockedAddress
import hearth.android.core.api.BlockedList
import hearth.android.core.api.HearthJson
import hearth.android.core.api.IdentityList
import hearth.android.core.api.IdentityRow
import hearth.android.core.api.IdentityWrite
import hearth.android.core.api.MailIdentities
import hearth.android.core.api.SearchAnswer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The Settings screens of 0.8.0 (blocked addresses, identities, AI approvals) and Search's "Use AI", against a fake suite. */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountSettingsTest {
    @Before fun main() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @After fun reset() { Dispatchers.resetMain() }

    private open class Fake : AccountSettingsSource {
        val calls = mutableListOf<String>()
        var blockedRows = mutableListOf(BlockedAddress("deals@ann.example.com", blocked = true, why = "blocked 2026-12-10 09:30 from a message's link"))
        val ids = (1..250L).map { IdentityRow(id = it, email = "a$it@ann.example.com", name = "Ann", default = it == 1L) }
        var consentList = AiConsents(ai = true, items = listOf(AiConsent("search", name = "Ask, in the search", sha = "s1", available = true), AiConsent("contacts", name = "Merge", sha = "c1", agreed = true, stale = true, available = true)))
        override suspend fun blocked(q: String?): BlockedList { calls += "blocked:$q"; return BlockedList(blockedRows.filter { q == null || q in it.address }, blockedRows.size) }
        override suspend fun block(address: String): BlockResult {
            calls += "block:$address"
            if (address == "ann@example.com") throw ApiError(400, "your own address cannot be blocked")
            blockedRows.add(BlockedAddress(address, blocked = true)); return BlockResult(address, true, "added")
        }
        override suspend fun unblock(address: String): BlockResult { calls += "unblock:$address"; blockedRows.removeAll { it.address == address }; return BlockResult(address, false) }
        override suspend fun identities(q: String?, offset: Int, limit: Int): IdentityList {
            calls += "ids:$q:$offset"
            val f = ids.filter { q.isNullOrBlank() || q in it.email }
            val page = f.drop(offset).take(limit)
            return IdentityList(page, f.size, offset, limit, next = (offset + limit).takeIf { it < f.size })
        }
        override suspend fun createIdentity(w: IdentityWrite): IdentityRow {
            calls += "create:${w.email}"
            if (w.email == "x@elsewhere.example") throw ApiError(400, "'x@elsewhere.example' is not one of your addresses: you may send only from ann@example.com or any address at ann.example.com")
            return IdentityRow(id = 999, email = w.email!!, name = w.name)
        }
        override suspend fun updateIdentity(id: Long, w: IdentityWrite): IdentityRow { calls += "update:$id:" + HearthJson.encodeToString(IdentityWrite.serializer(), w); return ids.first { it.id == id }.copy(name = w.name ?: "Ann") }
        override suspend fun deleteIdentity(id: Long) { calls += "delete:$id" }
        override suspend fun sendable(): MailIdentities? = MailIdentities(default = "ann@example.com", rule = "you may send from ann@example.com or any address at ann.example.com")
        override suspend fun consents(): AiConsents { calls += "consents"; return consentList }
        override suspend fun agree(use: String, sha: String): AiConsent { calls += "agree:$use:$sha"; return consentList.items.first { it.use == use }.copy(agreed = true, stale = false, agreedAt = "2026-12-29T03:00:00Z") }
        override suspend fun withdraw(use: String): AiConsent { calls += "withdraw:$use"; return consentList.items.first { it.use == use }.copy(agreed = false, stale = false) }
    }

    // ---- blocked addresses ----
    @Test fun `the block list with why, block and unblock, a refusal in the suite words`() {
        val f = Fake(); val vm = BlockedViewModel(f)
        assertEquals("blocked 2026-12-10 09:30 from a message's link", vm.state.value.items.single().why)
        vm.block("shop@ann.example.com")
        assertTrue(vm.state.value.notice!!.startsWith("Blocked shop@ann.example.com"))
        assertEquals(2, vm.state.value.items.size)
        vm.block("ann@example.com")
        assertEquals("your own address cannot be blocked", vm.state.value.error)
        vm.unblock("deals@ann.example.com")
        assertEquals(listOf("shop@ann.example.com"), vm.state.value.items.map { it.address })
        vm.load("shop")
        assertTrue("blocked:shop" in f.calls)
    }

    // ---- identities ----
    @Test fun `identities page a hundred at a time and search`() {
        val f = Fake(); val vm = IdentitiesViewModel(f)
        assertEquals(100, vm.state.value.items.size); assertEquals(250, vm.state.value.total)
        vm.more(); vm.more()
        assertEquals(250, vm.state.value.items.size); assertNull(vm.state.value.next)
        vm.more() // the end: nothing more asked
        assertEquals(3, f.calls.count { it.startsWith("ids:") })
        vm.load("a17")
        assertTrue(vm.state.value.items.all { "a17" in it.email })
    }

    @Test fun `an edit sends only what changed and the default cannot be deleted`() {
        val f = Fake()
        val row = f.ids[4]
        assertEquals(IdentityWrite(name = "Ann at the shop"), IdentityEditViewModel.changes(row, "Ann at the shop", "", "", "", "", false))
        assertEquals(IdentityWrite(), IdentityEditViewModel.changes(row, "Ann", "", "", "", "", false))
        assertEquals(IdentityWrite(default = true, signature = "-- \nAnn"), IdentityEditViewModel.changes(row, "Ann", "", "", "", "-- \nAnn", true))
        val vm = IdentityEditViewModel(f, row)
        vm.save(row.email, "Ann at the shop", "", "", "", "", false)
        assertEquals("Ann at the shop", vm.state.value.done?.name)
        assertTrue(f.calls.last().startsWith("update:5:"))
        val def = IdentityEditViewModel(f, f.ids[0]); def.delete()
        assertEquals(IdentityEditViewModel.DEFAULT_KEPT, def.state.value.error)
        assertFalse(f.calls.any { it == "delete:1" })
        val other = IdentityEditViewModel(f, row); other.delete()
        assertEquals(5L, other.state.value.deleted)
    }

    @Test fun `a new identity gets suggestions and a refusal in the suite words`() {
        val f = Fake(); val vm = IdentityEditViewModel(f, null)
        assertTrue(vm.state.value.rule!!.startsWith("you may send from"))
        vm.save("x@elsewhere.example", "Ann", "", "", "", "", false)
        assertTrue(vm.state.value.error!!.contains("is not one of your addresses"))
        vm.save("new@ann.example.com", "Ann", "", "", "", "", false)
        assertEquals(999L, vm.state.value.done?.id)
    }

    // ---- AI approvals ----
    @Test fun `agree sends the sha of the notice, withdraw, and the states in words`() {
        val f = Fake(); val vm = AiApprovalsViewModel(f)
        val search = vm.state.value.consents!!.items.first { it.use == "search" }
        vm.agree(search)
        assertTrue("agree:search:s1" in f.calls)
        assertTrue(vm.state.value.consents!!.items.first { it.use == "search" }.inForce)
        vm.withdraw(vm.state.value.consents!!.items.first { it.use == "search" })
        assertFalse(vm.state.value.consents!!.items.first { it.use == "search" }.agreed)
        val stale = f.consentList.items[1]
        assertTrue(AiApprovalsViewModel.status(stale, true).contains("notice changed"))
        assertTrue(AiApprovalsViewModel.status(stale, false).contains("no AI service"))
        assertTrue(AiApprovalsViewModel.status(AiConsent("calendar", available = false), true).contains("Not set up"))
    }

    // ---- search's Use AI ----
    @Test fun `Use AI is offered only when agreed and available`() {
        val agreed = AiConsents(ai = true, items = listOf(AiConsent("search", agreed = true, available = true)))
        assertEquals(AskAvailability.READY, AskAvailability.of(agreed, true))
        assertEquals(AskAvailability.NONE, AskAvailability.of(agreed, false))
        assertEquals(AskAvailability.NEEDS_AGREEMENT, AskAvailability.of(AiConsents(ai = true, items = listOf(AiConsent("search", available = true))), true))
        assertEquals(AskAvailability.NEEDS_AGREEMENT, AskAvailability.of(AiConsents(ai = true, items = listOf(AiConsent("search", agreed = true, stale = true, available = true))), true))
        assertEquals(AskAvailability.NONE, AskAvailability.of(AiConsents(ai = false, items = listOf(AiConsent("search", agreed = true, available = true))), true))
        assertEquals(AskAvailability.NONE, AskAvailability.of(AiConsents(ai = true, items = listOf(AiConsent("search", agreed = true, available = false))), true))
    }

    @Test fun `the search asks with ai only when the box is ticked and a consent refusal brings the pointer back`() {
        val asked = mutableListOf<Boolean>()
        var refuse = false
        val vm = SearchViewModel(ask = { _, ai -> asked += ai; if (refuse) throw ApiError(409, "Ask needs your agreement", buildJsonObject { put("consent_required", JsonPrimitive(true)) }); SearchAnswer() },
            consents = { AiConsents(ai = true, items = listOf(AiConsent("search", agreed = true, available = true))) }, searchTakesAi = true)
        assertEquals(AskAvailability.READY, vm.state.value.ask)
        vm.search("lunch"); vm.setUseAi(true); vm.search("lunch")
        assertEquals(listOf(false, true), asked)
        refuse = true; vm.search("lunch")
        assertEquals(AskAvailability.NEEDS_AGREEMENT, vm.state.value.ask)
        assertFalse(vm.state.value.useAi)
    }

    @Test fun `an Ask answer with its cited sources parses`() {
        val a = HearthJson.decodeFromString(SearchAnswer.serializer(), """{"q": "lunch", "results": {"notes": {"total": 1, "hits": [{"title": "Lunch", "id": 12}]},
            "contacts": {"total": 1, "hits": [{"title": "Ann", "id": "abc-1", "uid": "abc-1", "book_id": "contacts"}]},
            "calendar": {"total": 1, "hits": [{"title": "Lunch", "id": "u1", "uid": "u1", "calendar_id": "personal", "file": "u1.ics"}]},
            "mail": {"total": 1, "hits": [{"title": "Re: lunch", "uid": 4120, "folder": "INBOX"}]}},
            "answer": {"state": "answered", "answer": "Lunch is on Friday [1].", "cited": [{"title": "Lunch", "id": 12, "source": "notes", "n": 1}], "queries": ["lunch"], "sources": ["notes"]}}""")
        assertEquals("Lunch is on Friday [1].", a.answer?.answer)
        assertEquals(hearth.android.app.home.SearchTarget.Note(12), hearth.android.app.home.SearchTarget.of(a.answer!!.cited[0].source!!, a.answer!!.cited[0]))
        assertEquals(hearth.android.app.home.SearchTarget.Contact("abc-1", null), hearth.android.app.home.SearchTarget.of("contacts", a.results["contacts"]!!.hits[0]))
        assertEquals(hearth.android.app.home.SearchTarget.Event("personal", "u1.ics", null), hearth.android.app.home.SearchTarget.of("calendar", a.results["calendar"]!!.hits[0]))
        assertEquals(hearth.android.app.home.SearchTarget.Message("INBOX", 4120), hearth.android.app.home.SearchTarget.of("mail", a.results["mail"]!!.hits[0]))
    }
}
