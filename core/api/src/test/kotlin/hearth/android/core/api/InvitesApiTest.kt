package hearth.android.core.api

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** The invite abilities of hearthd 0.113.0 against a fake suite: the open state, a send, the refusals in words. */
class InvitesApiTest {
    private lateinit var server: MockWebServer

    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }

    private suspend fun <T> expectError(status: Int, sentence: String, block: suspend () -> T) {
        try { block(); fail("expected an ApiError") } catch (e: ApiError) { assertEquals(status, e.status); assertEquals(sentence, e.message) }
    }

    @Test fun `invites - the open state as the reference shows it`() = runTest {
        server.enqueue(json(200, """{"open": true, "left": 4, "quota": 5, "used": 1, "opens_in_days": null, "reason": null, "items": [{"invite_id": 3, "address": "friend@example.org", "status": "accepted", "created_at": "2026-12-27T10:00:00Z", "expires_at": "2027-01-10T10:00:00Z", "accepted_at": "2026-12-27T12:00:00Z", "account": "friend@example.com"}], "total": 1}"""))
        val a = apiCall { server.client().api.invites() }
        assertTrue(a.open); assertEquals(4, a.left); assertEquals(5, a.quota); assertNull(a.opensInDays); assertNull(a.reason)
        assertEquals("accepted", a.items.single().status); assertEquals("friend@example.com", a.items.single().account)
        val req = server.takeRequest()
        assertEquals("GET", req.method); assertEquals("/api/v1/invites", req.path); assertEquals("Bearer tok-1", req.getHeader("Authorization"))
    }

    @Test fun `invites - frozen for a new account, the flag as a Perl integer`() = runTest {
        server.enqueue(json(200, """{"open": 0, "left": 5, "quota": 5, "used": 0, "opens_in_days": 12, "reason": "Invites open in 12 days.", "items": [], "total": 0}"""))
        val a = apiCall { server.client().api.invites() }
        assertFalse(a.open); assertEquals(12.0, a.opensInDays!!, 0.0); assertEquals("Invites open in 12 days.", a.reason)
    }

    @Test fun `invite-send - 201 with the count that is left`() = runTest {
        server.enqueue(json(201, """{"invite_id": 4, "address": "friend@example.org", "mailed": true, "left": 3, "expires_at": "2027-01-10T10:00:00Z"}"""))
        val r = apiCall { server.client().api.inviteSend(InviteSendRequest("friend@example.org")) }
        assertEquals("4", r.inviteId); assertTrue(r.mailed); assertEquals(3, r.left); assertNull(r.mailError)
        val req = server.takeRequest()
        assertEquals("POST", req.method); assertEquals("/api/v1/invites", req.path)
        assertEquals("""{"address":"friend@example.org"}""", req.body.readUtf8())
    }

    @Test fun `invite-send - an id in quotes and a mail that did not go out`() = runTest {
        server.enqueue(json(201, """{"invite_id": "5", "address": "x@example.org", "mailed": 0, "left": 2, "expires_at": "2027-01-10T10:00:00Z", "mail_error": "the relay refused", "link": "https://login.example.com/invite/abc"}"""))
        val r = apiCall { server.client().api.inviteSend(InviteSendRequest("x@example.org")) }
        assertEquals("5", r.inviteId); assertFalse(r.mailed); assertEquals("the relay refused", r.mailError); assertEquals("https://login.example.com/invite/abc", r.link)
    }

    @Test fun `invite-send - the refusals come back in the suite's words`() = runTest {
        server.enqueue(error(403, "Invites open in 12 days."))
        expectError(403, "Invites open in 12 days.") { apiCall { server.client().api.inviteSend(InviteSendRequest("a@example.org")) } }
        server.enqueue(error(409, "That person has an invite already."))
        expectError(409, "That person has an invite already.") { apiCall { server.client().api.inviteSend(InviteSendRequest("a@example.org")) } }
        server.enqueue(error(400, "That address is part of this suite."))
        expectError(400, "That address is part of this suite.") { apiCall { server.client().api.inviteSend(InviteSendRequest("me@example.com")) } }
    }

    @Test fun `invite-revoke - by id`() = runTest {
        server.enqueue(json(200, """{"invite_id": 4, "withdrawn": true}"""))
        val r = apiCall { server.client().api.inviteRevoke(4) }
        assertTrue(r.withdrawn)
        val req = server.takeRequest()
        assertEquals("DELETE", req.method); assertEquals("/api/v1/invites/4", req.path)
    }

    @Test fun `the index says whether a suite has invites`() {
        val old = AbilityIndex(abilities = listOf(Ability(Abilities.Ids.ACCOUNT, path = "/api/v1/account")))
        assertFalse(old.hasInvites)
        val new = AbilityIndex(abilities = listOf(Ability(Abilities.Ids.INVITES, path = Abilities.Paths.INVITES), Ability(Abilities.Ids.INVITE_SEND, method = "POST", path = Abilities.Paths.INVITE_SEND)))
        assertTrue(new.hasInvites)
    }
}
