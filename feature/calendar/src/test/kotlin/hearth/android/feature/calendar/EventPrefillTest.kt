package hearth.android.feature.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

/** The new-event form filled from a mail (0.9.0): a time moves it there an hour long, a whole day takes the day. */
class EventPrefillTest {
    private val day = LocalDate.of(2027, 1, 1)
    private val base = EventForm(startDate = day, startTime = LocalTime.of(9, 0), endDate = day, endTime = LocalTime.of(10, 0))

    @Test fun `a time`() {
        val f = EventForm.at(base, LocalTime.of(15, 0), false)
        assertEquals(LocalTime.of(15, 0), f.startTime); assertEquals(LocalTime.of(16, 0), f.endTime); assertEquals(day, f.endDate)
        val late = EventForm.at(base, LocalTime.of(23, 30), false)
        assertEquals(day.plusDays(1), late.endDate)
    }
    @Test fun `a whole day, and nothing`() {
        assertTrue(EventForm.at(base, null, true).allDay)
        assertEquals(base, EventForm.at(base, null, false))
    }
}
