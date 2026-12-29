package hearth.android.feature.calendar

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import hearth.android.core.api.Abilities
import hearth.android.core.api.Ability
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.ApiError
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
class CalendarInvitesDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val offline: () -> CalendarApi = { throw ApiError(0, "no connection") }
    private val all = AbilityIndex(abilities = Abilities.ALL.map { Ability(it.id) })
    private val zone = ZoneId.systemDefault()
    private fun at(d: LocalDate, h: Int) = EventTimes.apiTime(d, LocalTime.of(h, 0), zone)
    private fun repo(store: CalendarStore = InMemoryCalendarStore(), index: AbilityIndex = all, api: () -> CalendarApi = offline) =
        CalendarRepository(api, store, abilities = { index }, me = { "app-m1@mailmasker.dev" })

    @Test fun theFormTakesRemindersAndGuestsAndQueuesThem() {
        val r = repo()
        runBlocking { r.store.putCalendars(listOf(CalendarInfo("calendar", "Calendar"))) }
        var done = false
        compose.setContent { EventEditScreen(r, null, null, null, Scope.ALL, LocalDate.now(zone).plusDays(2), onDone = { done = true }, title = "Lunch with Ann", notes = "From the mail") }
        compose.onNodeWithTag("field-title").assert(hasText("Lunch with Ann"))
        compose.onNodeWithTag("field-description").assert(hasText("From the mail"))
        compose.onNodeWithTag("alarm-add").performScrollTo().performClick()
        compose.onNodeWithTag("alarm-choice-15").performClick()
        compose.onNodeWithText("15 minutes before").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("guest-field").performScrollTo().performTextInput("not an address")
        compose.onNodeWithTag("guest-add").performClick()
        compose.onNodeWithText("'not an address' is not an email address.").performScrollTo().assertIsDisplayed()
        // the field still holds the refused text: a good one over it
        compose.onNodeWithTag("guest-field").performTextReplacement("Ann <ann@example.org>")
        compose.onNodeWithTag("guest-add").performClick()
        compose.onNodeWithText("Ann (ann@example.org)").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("guest-role-ann@example.org").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Save").performClick()
        compose.waitUntil(5_000) { done }
        val op = runBlocking { r.pending() }.single()
        assertEquals(EventOp.CREATE, op.kind)
        assertEquals(listOf(15), op.write!!.alarms!!.map { it.minutesBefore })
        assertEquals(listOf(AttendeeWrite("ann@example.org", "Ann", Attendee.OPTIONAL)), op.write!!.attendees)
        assertEquals("From the mail", op.write!!.description)
    }

    @Test fun anOlderSuiteShowsNeitherRemindersNorGuests() {
        val r = repo(index = AbilityIndex(abilities = listOf(Abilities.Ids.CALENDARS, Abilities.Ids.CALENDAR_EVENTS).map { Ability(it) }))
        compose.setContent { EventEditScreen(r, null, null, null, Scope.ALL, LocalDate.now(zone), onDone = {}) }
        compose.onNodeWithTag("event-form").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithTag("alarms").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithTag("guests").fetchSemanticsNodes().size)
    }

    @Test fun aGuestSeesTheAnswersAndAnswersYesMaybeNo() {
        val store = InMemoryCalendarStore()
        val d = LocalDate.now(zone).plusDays(3)
        runBlocking {
            store.putRow(EventRow(calendar = "c", file = "party.ics", title = "Party", start = at(d, 18), end = at(d, 20), isOrganizer = false, organizer = Person("host@mailmasker.dev", "Host"),
                attendees = listOf(Attendee("ann@example.org", rsvpStatus = Attendee.ACCEPTED), Attendee("party-7@app-m1.mailmasker.dev")), alarms = listOf(Alarm(30))))
        }
        compose.setContent { EventScreen(repo(store), "c", "party.ics", null, onBack = {}, onEdit = { _, _ -> }) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Party").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Host <host@mailmasker.dev>").assertIsDisplayed()
        compose.onNodeWithText("30 minutes before").assertIsDisplayed()
        compose.onNodeWithTag("guest-list").assertIsDisplayed()
        compose.onNodeWithText("Going").assertIsDisplayed()
        compose.onNodeWithText("Going? (as party-7@app-m1.mailmasker.dev)").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("answer-accepted").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithTag("invite-again").fetchSemanticsNodes().size)
    }

    @Test fun theOrganizerSendsTheInvitationAgain() {
        val store = InMemoryCalendarStore()
        val d = LocalDate.now(zone).plusDays(3)
        runBlocking { store.putRow(EventRow(calendar = "c", file = "mine.ics", title = "Review", start = at(d, 9), end = at(d, 10), organizer = Person("app-m1@mailmasker.dev"), attendees = listOf(Attendee("bob@x.org")))) }
        val api = FakeApi()
        compose.setContent { EventScreen(repo(store, api = { api }), "c", "mine.ics", null, onBack = {}, onEdit = { _, _ -> }) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("invite-again").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("invite-again").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Invitation sent to bob@x.org.").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, api.resent)
    }

    @Test fun invitationsAreAnsweredInTheList() {
        val api = FakeApi()
        compose.setContent { InvitationsScreen(repo(api = { api }), onBack = {}, onOpen = { _, _ -> }) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Board meeting").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Not answered yet").assertIsDisplayed()
        compose.onNodeWithTag("invitation-7-accepted").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("You said yes").fetchSemanticsNodes().isNotEmpty() }
        assertEquals("accepted", api.answered)
    }

    @Test fun theNewEventRouteOpensTheFormFilledIn() {
        val r = repo()
        val day = LocalDate.now(zone).plusDays(5)
        compose.setContent {
            val nav = rememberNavController()
            NavHost(nav, startDestination = "start") {
                composable("start") {}
                calendarGraph(nav, { r })
            }
            LaunchedEffect(Unit) { nav.navigate(CalendarRoutes.newEvent("Lunch & talk? 50% off", "Line one\nhttps://x.org/a?b=c&d=e#f", day)) }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("field-title").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("field-title").assert(hasText("Lunch & talk? 50% off"))
        compose.onNodeWithTag("field-description").assert(hasText("Line one\nhttps://x.org/a?b=c&d=e#f"))
        compose.onNodeWithTag("field-start-date").assert(hasText(day.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM yyyy", java.util.Locale.getDefault()))))
    }

    @Test fun deletingACalendarSaysEveryEventGoesForGood() {
        val store = InMemoryCalendarStore()
        runBlocking { store.putCalendars(listOf(CalendarInfo("work", "Work", "#2E8B57"), CalendarInfo("home", "Home", "#C0392B"))) }
        compose.setContent { CalendarScreen(repo(store), onOpen = {}, onNew = {}) }
        compose.onNodeWithContentDescription("Calendars").performClick()
        compose.onNodeWithTag("calendar-edit-home").performClick()
        compose.onNodeWithTag("calendar-name").assert(hasText("Home"))
        compose.onNodeWithTag("calendar-delete").performClick()
        compose.onNodeWithText("Every event in it goes too", substring = true).assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Delete “Home”?").fetchSemanticsNodes().isNotEmpty())
    }
}

/** A suite that answers the invitations and the invitation again. */
private class FakeApi : CalendarApi {
    var resent = 0
    var answered: String? = null
    private fun no(): Nothing = throw ApiError(0, "no connection")
    override suspend fun calendars() = CalendarsAnswer(listOf(CalendarInfo("calendar", "Calendar")))
    override suspend fun makeCalendar(body: NewCalendar) = CalendarInfo("calendar", body.name)
    override suspend fun events(from: String, to: String, calendar: String?) = no()
    override suspend fun event(calendar: String, file: String, recurrenceId: String?) = no()
    override suspend fun add(body: EventWrite) = no()
    override suspend fun saveSuggestion(token: String, body: SuggestionSave) = no()
    override suspend fun update(calendar: String, file: String, recurrenceId: String?, body: EventWrite) = no()
    override suspend fun delete(calendar: String, file: String, recurrenceId: String?, etag: String?) = no()
    override suspend fun settings() = CalendarSettings()
    override suspend fun changeCalendar(calendar: String, body: CalendarChange) = no()
    override suspend fun removeCalendar(calendar: String, confirm: Boolean) = no()
    override suspend fun inviteAgain(calendar: String, file: String, body: InviteAgain): InviteAgainAnswer { resent++; return InviteAgainAnswer(true, Invitations(sent = listOf("bob@x.org"))) }
    override suspend fun attendeeStatus(calendar: String, file: String, body: AttendeeStatus) = no()
    override suspend fun invitations(all: Boolean?) = InvitationsAnswer(listOf(inv), 1, 1)
    override suspend fun answerInvitation(id: Long, body: InvitationAnswer): Invitation { answered = body.answer; return inv.copy(state = body.answer, calendar = "calendar", file = "x.ics") }
    private val inv = Invitation(id = 7, state = "new", title = "Board meeting", organizer = Person("boss@mailmasker.dev"), start = "2027-03-01T10:00:00-06:00", end = "2027-03-01T11:00:00-06:00")
}
