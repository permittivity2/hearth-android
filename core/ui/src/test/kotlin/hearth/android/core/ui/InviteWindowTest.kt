package hearth.android.core.ui

import hearth.android.core.api.HearthJson
import hearth.android.core.api.InviteSendResult
import hearth.android.core.api.InvitesAnswer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** hearthd 0.117.0's invite fields: unlimited, the rolling window, the next free invite; older answers still read. */
class InviteWindowTest {
    private fun parse(json: String) = HearthJson.decodeFromString(InvitesAnswer.serializer(), json)

    @Test fun `unlimited reads unlimited, never 999`() {
        val a = parse("""{"open": true, "left": 999, "unlimited": true, "limit": null, "window_days": 30, "items": [], "total": 0}""")
        val s = InviteBoxState.of(a)
        assertTrue(s.unlimited)
        assertEquals("Invites: unlimited", s.words)
        assertFalse(s.words.contains("999"))
    }

    @Test fun `open with a count and a window`() {
        val a = parse("""{"open": true, "left": 3, "unlimited": false, "limit": 5, "window_days": 30, "used": 2, "next_free_in_days": null, "next_free_at": null}""")
        assertEquals(5, a.limit); assertEquals(30, a.windowDays)
        assertEquals("You have 3 invites left", InviteBoxState.of(a).words)
    }

    @Test fun `none left - next invite in N days`() {
        val a = parse("""{"open": false, "left": 0, "unlimited": false, "limit": 5, "window_days": 30, "used": 5, "next_free_in_days": 3, "next_free_at": "2027-01-01T10:00:00Z", "reason": "You have no invites left. Next invite in 3 days."}""")
        assertEquals("2027-01-01T10:00:00Z", a.nextFreeAt)
        val s = InviteBoxState.of(a)
        assertEquals("Next invite in 3 days", s.words)
        assertEquals("Next invite in 1 day", InviteBoxState.of(a.copy(nextFreeInDays = 0.4)).words)
    }

    @Test fun `older suite - fields absent, the sentence still read`() {
        val a = parse("""{"open": false, "left": 0, "reason": "You have no invites left. Next invite in 4 days."}""")
        assertFalse(a.unlimited); assertNull(a.limit); assertNull(a.nextFreeInDays)
        assertEquals("Next invite in 4 days", InviteBoxState.of(a).words)
        assertEquals("No invites left", InviteBoxState.of(parse("""{"open": false, "left": 0, "reason": "You have no invites left."}""")).words)
        assertEquals("You have 2 invites left", InviteBoxState.of(parse("""{"open": true, "left": 2}""")).words)
    }

    @Test fun `a new account still waits - the opening wins over the window`() {
        val a = InvitesAnswer(open = false, left = 5, opensInDays = 12.0, nextFreeInDays = 2.0, reason = "Invites open in 12 days.")
        assertEquals("Invites open in 12 days", InviteBoxState.of(a).words)
        assertEquals("Invites are paused", InviteBoxState.frozenWords("Your account is limited: no invites while it lasts.", null, 0, 3))
    }

    @Test fun `sending as an unlimited account says no count and stays open`() = runTest {
        val suite = object : InviteSource {
            var answer = InvitesAnswer(open = true, left = 999, unlimited = true)
            override suspend fun state() = answer
            override suspend fun send(address: String) = InviteSendResult(address = address, mailed = true, left = 999, unlimited = true)
        }
        val m = InviteBoxModel(suite, this)
        m.load()
        assertTrue(m.send("friend@example.net"))
        assertEquals("Invite sent to friend@example.net.", m.state.value.message)
        assertTrue(m.state.value.open)
        assertEquals("Invites: unlimited", m.state.value.words)
    }
}
