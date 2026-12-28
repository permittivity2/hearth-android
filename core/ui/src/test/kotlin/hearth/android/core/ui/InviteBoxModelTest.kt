package hearth.android.core.ui

import hearth.android.core.api.ApiError
import hearth.android.core.api.InviteSendResult
import hearth.android.core.api.InvitesAnswer
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The invite box's words and its model against a fake suite (the open state cannot be had live: app-m1 is new). */
class InviteBoxModelTest {
    private class FakeSuite(var answer: InvitesAnswer, val sendResult: (String) -> InviteSendResult) : InviteSource {
        var asked = 0; val sent = mutableListOf<String>()
        override suspend fun state(): InvitesAnswer { asked++; return answer }
        override suspend fun send(address: String): InviteSendResult { sent += address; return sendResult(address) }
    }

    @Test fun `words - open with a count, one, frozen for days`() {
        assertEquals("You have 5 invites left", InviteBoxState.of(InvitesAnswer(open = true, left = 5)).words)
        assertEquals("You have 1 invite left", InviteBoxState.of(InvitesAnswer(open = true, left = 1)).words)
        val frozen = InviteBoxState.of(InvitesAnswer(open = false, left = 5, opensInDays = 12.0, reason = "Invites open in 12 days."))
        assertEquals("Invites open in 12 days", frozen.words)
        assertNull("the sentence says no more than the words", frozen.detail)
        assertEquals("Invites open in 1 day", InviteBoxState.of(InvitesAnswer(open = false, opensInDays = 1.0, reason = "Invites open in 1 day.")).words)
    }

    @Test fun `words - the other reasons in a few words, the sentence under the box`() {
        assertEquals("No invites left", InviteBoxState.frozenWords("You have no invites left.", null, 0))
        assertEquals("Invites are paused", InviteBoxState.frozenWords("Your account is limited: no invites while it lasts.", null, 5))
        assertEquals("Invites are paused", InviteBoxState.frozenWords("Your account is banned: it cannot invite anyone.", null, 5))
        assertEquals("Invites are off", InviteBoxState.frozenWords("Invites are off on this suite.", null, 5))
        assertEquals("Invites open again in 3 days", InviteBoxState.frozenWords("Invites open again in 3 days (after your account was limited).", 3, 5))
        val limited = InviteBoxState.of(InvitesAnswer(open = false, left = 5, reason = "Your account is limited: no invites while it lasts."))
        assertEquals("Your account is limited: no invites while it lasts.", limited.detail)
        assertEquals("Checking invites", InviteBoxState().words)
    }

    @Test fun `model - loads, sends, and the count follows`() = runTest {
        val suite = FakeSuite(InvitesAnswer(open = true, left = 5)) { InviteSendResult(address = it, mailed = true, left = 4) }
        val m = InviteBoxModel(suite, this)
        m.refresh(); advanceUntilIdle()
        assertEquals("You have 5 invites left", m.state.value.words)
        suite.answer = InvitesAnswer(open = true, left = 4)
        assertTrue(m.send("  friend@example.org "))
        assertEquals(listOf("friend@example.org"), suite.sent)
        assertEquals("Invite sent to friend@example.org. You have 4 invites left.", m.state.value.message)
        assertFalse(m.state.value.messageIsError)
        assertEquals("You have 4 invites left", m.state.value.words)
        assertEquals("asked again after the send", 2, suite.asked)
    }

    @Test fun `model - a refusal in the suite's words, and the box freezes when the suite says so`() = runTest {
        val suite = FakeSuite(InvitesAnswer(open = true, left = 1)) { throw ApiError(409, "That person has an invite already.") }
        val m = InviteBoxModel(suite, this)
        m.load()
        suite.answer = InvitesAnswer(open = false, left = 0, reason = "You have no invites left.")
        assertFalse(m.send("a@example.org"))
        assertEquals("That person has an invite already.", m.state.value.message)
        assertTrue(m.state.value.messageIsError)
        assertFalse(m.state.value.open)
        assertEquals("No invites left", m.state.value.words)
    }

    @Test fun `model - an empty address is not sent`() = runTest {
        val suite = FakeSuite(InvitesAnswer(open = true, left = 5)) { error("not sent") }
        val m = InviteBoxModel(suite, this)
        assertFalse(m.send("   "))
        assertTrue(suite.sent.isEmpty())
        assertEquals("Type the person's email address.", m.state.value.message)
    }

    @Test fun `model - a mail that did not go out hands over the link`() = runTest {
        val suite = FakeSuite(InvitesAnswer(open = true, left = 5)) { InviteSendResult(address = it, mailed = false, left = 4, mailError = "the relay refused", link = "https://login.example.com/invite/t") }
        val m = InviteBoxModel(suite, this)
        assertTrue(m.send("b@example.org"))
        assertTrue(m.state.value.message!!.contains("https://login.example.com/invite/t"))
        assertTrue(m.state.value.messageIsError)
    }

    @Test fun `model - no connection before the first answer says so, a later failure keeps the last answer`() = runTest {
        var fail = true
        val src = object : InviteSource {
            override suspend fun state(): InvitesAnswer { if (fail) throw ApiError(0, "no connection"); return InvitesAnswer(open = true, left = 2) }
            override suspend fun send(address: String) = InviteSendResult()
        }
        val m = InviteBoxModel(src, this)
        m.load(); assertEquals("Invites: no connection", m.state.value.words)
        fail = false; m.load(); assertEquals("You have 2 invites left", m.state.value.words)
        fail = true; m.load(); assertEquals("You have 2 invites left", m.state.value.words)
    }

    @Test fun `model - refresh asks once a minute at most`() = runTest {
        var t = 1_000L
        val suite = FakeSuite(InvitesAnswer(open = true, left = 5)) { InviteSendResult() }
        val m = InviteBoxModel(suite, this, now = { t })
        m.refresh(); advanceUntilIdle(); m.refresh(); advanceUntilIdle()
        assertEquals(1, suite.asked)
        t += 61_000; m.refresh(); advanceUntilIdle()
        assertEquals(2, suite.asked)
    }
}
