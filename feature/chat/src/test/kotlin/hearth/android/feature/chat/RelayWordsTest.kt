package hearth.android.feature.chat

import hearth.android.core.api.ApiError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** hearthd 0.144.0's refusals with the relay's real bodies, in the person's words. */
class RelayWordsTest {
    @Test fun a429SaysHowLongToWait() {
        val e = ApiError.from(429, """{"error":"too many claims of bob@example.com's key packages this hour","retry_after":1500}""")
        val w = RelayWords.refine(e, null)
        assertEquals(429, w.status)
        assertEquals("too many claims of bob@example.com's key packages this hour. Try again in 25 minutes.", w.message)
        assertEquals("Try again in 2 minutes.", RelayWords.wait(RelayWords.retryAfter("120", e)))
        assertEquals("Try again in 30 seconds.", RelayWords.wait(30))
        assertEquals("Try again in 2 hours.", RelayWords.wait(5000))
        // the undelivered-bytes quota: the relay's own sentence kept
        val q = RelayWords.refine(ApiError.from(429, """{"error":"64 MB of your messages wait for their recipients to fetch them"}"""), "60")
        assertTrue(q.message!!.startsWith("64 MB of your messages wait") && q.message!!.endsWith("Try again in 1 minute."))
    }

    @Test fun a413SaysTheLimit() {
        val w = RelayWords.refine(ApiError.from(413, """{"error":"a message is 256 KiB at most"}"""), null)
        assertEquals("Too large for chat: a message may be 256 KiB at most. Send a long text in parts.", w.message)
    }

    @Test fun anIdentityReplacementOnceAnHourAndTheCodeWords() {
        val e = RelayWords.refine(ApiError.from(429, """{"error":"a new chat identity once an hour","retry_after":2400}"""), "2400")
        assertTrue(RelayWords.identityTooSoon(e).endsWith("Try again in 40 minutes."))
        assertTrue(RelayWords.codeWords("missing").contains("authenticator app"))
        assertTrue(RelayWords.codeWords("wrong").startsWith("That code was not right"))
        assertTrue(RelayWords.codeWords("reused").contains("used already"))
        assertTrue(RelayWords.codeWords("expired").contains("expired"))
        val needs = ApiError.from(403, """{"error":"a second factor confirms a new chat identity","reason":"missing","needs":"code"}""")
        assertEquals("code", needs.details!!["needs"].toString().trim('"'))
    }
}
