package hearth.android.feature.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** Dates and times found by plain rules for "Create calendar entry" (0.9.0); "now" is Tuesday 29 Dec 2026, 10:15. */
class DateGuessTest {
    private val now = LocalDateTime.of(2026, 12, 29, 10, 15)
    private fun f(s: String) = DateGuess.find(s, now)
    private fun d(y: Int, m: Int, day: Int) = LocalDate.of(y, m, day)

    @Test fun `tomorrow at a time`() = assertEquals(DateGuess.Found(d(2026, 12, 30), LocalTime.of(15, 0)), f("Lunch tomorrow 3pm?"))
    @Test fun `today with a 24 hour clock`() = assertEquals(DateGuess.Found(d(2026, 12, 29), LocalTime.of(16, 30)), f("Call today at 16:30"))
    @Test fun `tonight without a time is the evening`() = assertEquals(DateGuess.Found(d(2026, 12, 29), LocalTime.of(19, 0)), f("Drinks tonight"))
    @Test fun `a weekday with a time`() = assertEquals(DateGuess.Found(d(2027, 1, 1), LocalTime.of(14, 0)), f("See you Friday 2 p.m."))
    @Test fun `next weekday`() = assertEquals(DateGuess.Found(d(2027, 1, 5), null), f("next Tuesday works"))
    @Test fun `month first numbers, past dates go to next year`() {
        assertEquals(DateGuess.Found(d(2026, 12, 31), LocalTime.of(20, 0)), f("Party 12/31 at 8pm"))
        assertEquals(DateGuess.Found(d(2027, 3, 4), null), f("Due 3/4"))
        assertEquals(DateGuess.Found(d(2027, 1, 15), null), f("on 1/15/27"))
    }
    @Test fun `day month year in words`() = assertEquals(DateGuess.Found(d(2026, 12, 31), LocalTime.of(9, 30)), f("Meeting on 31 Dec 2026, 9:30 am"))
    @Test fun `month day in words`() = assertEquals(DateGuess.Found(d(2027, 1, 6), LocalTime.NOON), f("The review is January 6th at noon"))
    @Test fun `iso date`() = assertEquals(DateGuess.Found(d(2027, 2, 1), LocalTime.of(15, 0)), f("starts 2027-02-01 15:00"))
    @Test fun `a time alone is today, tomorrow once past`() {
        assertEquals(DateGuess.Found(d(2026, 12, 29), LocalTime.of(17, 0)), f("ring me at 5pm"))
        assertEquals(DateGuess.Found(d(2026, 12, 30), LocalTime.of(8, 0)), f("ring me at 8am"))
    }
    @Test fun `nothing found`() { assertNull(f("Thanks for the update")); assertNull(f("")) }
    @Test fun `quoted history is not read`() = assertEquals("Sounds good\n", DateGuess.ownText("Sounds good\n\nOn Mon, Dec 28, 2026 at 3:00 PM Ann wrote:\n> Friday 4pm?"))
}
