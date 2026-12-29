package hearth.android.feature.calendar

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import hearth.android.core.api.ApiError
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
class CalendarDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val offline: () -> CalendarApi = { throw ApiError(0, "no connection") }
    private val zone = ZoneId.systemDefault()
    private fun at(d: LocalDate, h: Int) = EventTimes.apiTime(d, LocalTime.of(h, 0), zone)

    @Test fun roomStoreReplacesOnlyTheDaysAsked() = runBlocking {
        val db = CalendarDatabase.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        val store = RoomCalendarStore(db)
        val d = LocalDate.of(2027, 1, 10)
        store.putRow(EventRow(calendar = "c", file = "in.ics", title = "in", start = at(d, 9), end = at(d, 10)))
        store.putRow(EventRow(calendar = "c", file = "out.ics", title = "out", start = at(d.plusDays(30), 9), end = at(d.plusDays(30), 10)))
        store.replaceRange(d.minusDays(1), d.plusDays(1), listOf(EventRow(calendar = "c", file = "new.ics", title = "new", start = at(d, 11), end = at(d, 12))))
        assertEquals(listOf("new"), store.rows(d, d).map { it.title })
        assertEquals(listOf("out"), store.rows(d.plusDays(30), d.plusDays(30)).map { it.title })
        store.setHidden("c", true)
        assertEquals(setOf("c"), store.hidden())
        db.close()
    }

    @Test fun theMonthAndTheDayListShowTheCopyOffline() {
        val store = InMemoryCalendarStore()
        val today = LocalDate.now(zone)
        runBlocking {
            store.putCalendars(listOf(CalendarInfo("c", "Home", "#2E8B57")))
            store.replaceRange(today.minusDays(40), today.plusDays(40), listOf(EventRow(calendar = "c", file = "a.ics", title = "Dentist", color = "#2E8B57", start = at(today, 9), end = at(today, 10))))
        }
        compose.setContent { CalendarScreen(CalendarRepository(offline, store), onOpen = {}, onNew = {}) }
        compose.onNodeWithTag("month-grid").assertIsDisplayed()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Dentist").fetchSemanticsNodes().size >= 2 }
        compose.onNodeWithTag("event-Dentist").assertIsDisplayed()
    }
}
