package hearth.android.feature.calendar

import hearth.android.core.api.HearthJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.12.0 (hearthd 0.124.0): save-suggestion takes the calendar picked in the form; an older suite is sent none. */
class SuggestionCalendarTest {
    private val w = EventWrite(calendar = "work", title = "Lunch", start = "2026-12-30T12:00:00-06:00", end = "2026-12-30T13:00:00-06:00")

    @Test fun `the picked calendar goes with the save where the suite takes it`() {
        val body = HearthJson.encodeToString(SuggestionSave.serializer(), SuggestionSave.of(w, withCalendar = true))
        assertTrue(body, body.contains("\"calendar\":\"work\""))
    }

    @Test fun `an older suite gets the fields as before, without a calendar`() {
        val body = HearthJson.encodeToString(SuggestionSave.serializer(), SuggestionSave.of(w))
        assertFalse(body, body.contains("calendar"))
        assertEquals("Lunch", SuggestionSave.of(w).title)
    }
}
