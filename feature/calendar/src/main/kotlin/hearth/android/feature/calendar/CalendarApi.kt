package hearth.android.feature.calendar

import hearth.android.core.api.Abilities
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.HearthClient
import hearth.android.core.api.HearthJson
import hearth.android.core.api.LooseBoolean
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/** The suite runs the calendar (`calendar-*`, hearthd 0.97.0): the tab shows. */
val AbilityIndex.hasCalendar: Boolean get() = hasAll(Abilities.Ids.CALENDARS, Abilities.Ids.CALENDAR_EVENTS)

/** Guests, reminders and the organizer on every event (hearthd 0.120.0, the release that brought calendar-invite-resend). */
val AbilityIndex.hasEventGuests: Boolean get() = hasAll(Abilities.Ids.CALENDAR_INVITE_RESEND, Abilities.Ids.CALENDAR_SET_ATTENDEE_STATUS)
/** Reminders (`alarms`) ride on the same release. */
val AbilityIndex.hasEventAlarms: Boolean get() = has(Abilities.Ids.CALENDAR_INVITE_RESEND)
/** Invitations received from accounts of the suite, answered in the app. */
val AbilityIndex.hasInvitations: Boolean get() = hasAll(Abilities.Ids.CALENDAR_INVITATIONS, Abilities.Ids.CALENDAR_INVITATION_ANSWER)
/** A calendar renamed or recoloured; an event moved to another calendar (`to_calendar`, the same release). */
val AbilityIndex.canChangeCalendars: Boolean get() = has(Abilities.Ids.CALENDAR_CHANGE)
val AbilityIndex.canRemoveCalendars: Boolean get() = has(Abilities.Ids.CALENDAR_REMOVE)
val AbilityIndex.canMakeCalendars: Boolean get() = has(Abilities.Ids.CALENDAR_CREATE)

@Serializable data class CalendarInfo(val slug: String = "", val name: String = "", val color: String? = null)
@Serializable data class CalendarsAnswer(val items: List<CalendarInfo> = emptyList(), val total: Int = 0, val timezone: String? = null)
@Serializable data class NewCalendar(val name: String, val color: String? = null)
/** calendar-change: a key left null is not sent (kept). */
@Serializable data class CalendarChange(val name: String? = null, val color: String? = null)

/**
 * A reminder (a VALARM): [minutesBefore] the start (negative: after it), [action] display or email. One a client set at a
 * fixed time or before the end comes as `{minutes_before: null, trigger, related}` and goes back exactly as it came.
 */
@Serializable
data class Alarm(
    @SerialName("minutes_before") val minutesBefore: Int? = null,
    val action: String = DISPLAY,
    val trigger: String? = null,
    val related: String? = null,
) {
    val isPlain: Boolean get() = minutesBefore != null
    companion object { const val DISPLAY = "display"; const val EMAIL = "email" }
}

@Serializable data class Person(val email: String = "", val name: String? = null)

/** A guest: any address; [rsvpStatus] needs-action, accepted, declined or tentative; [role] required or optional. */
@Serializable
data class Attendee(
    val email: String = "",
    val name: String? = null,
    val role: String = REQUIRED,
    @SerialName("rsvp_status") val rsvpStatus: String = NEEDS_ACTION,
) {
    companion object {
        const val REQUIRED = "required"; const val OPTIONAL = "optional"
        const val NEEDS_ACTION = "needs-action"; const val ACCEPTED = "accepted"; const val DECLINED = "declined"; const val TENTATIVE = "tentative"
    }
}

/** A guest as a write names one: the answer is never sent (the suite keeps each guest's answer by address). */
@Serializable data class AttendeeWrite(val email: String, val name: String? = null, val role: String = Attendee.REQUIRED)

/** What a save mailed: the addresses invited, told of a change, told of a cancellation; [error] when the mail server refused. */
@Serializable
data class Invitations(val sent: List<String> = emptyList(), val updated: List<String> = emptyList(), val cancelled: List<String> = emptyList(), val error: String? = null) {
    val isEmpty: Boolean get() = sent.isEmpty() && updated.isEmpty() && cancelled.isEmpty() && error == null
}

/**
 * One occurrence of `calendar-events` (one row a day of a series), or one event of `calendar-event` (every field).
 * Times are ISO 8601 with the suite's offset; a whole-day event has dates, the end exclusive. [recurrenceId] names
 * an occurrence of a series (null on the series' first, which is the series itself).
 */
@Serializable
data class EventRow(
    val calendar: String = "",
    @SerialName("calendar_name") val calendarName: String? = null,
    val color: String? = null,
    val file: String = "",
    val uid: String? = null,
    val etag: String? = null,
    val title: String = "",
    val location: String? = null,
    val description: String? = null,
    val start: String = "",
    val end: String? = null,
    @SerialName("all_day") @Serializable(with = LooseBoolean::class) val allDay: Boolean = false,
    @Serializable(with = LooseBoolean::class) val recurring: Boolean = false,
    @SerialName("recurrence_id") val recurrenceId: String? = null,
    @Serializable(with = LooseBoolean::class) val changed: Boolean = false,
    /** calendar-event only: none, daily, weekly, monthly, yearly or custom (a rule of a client's own, kept). */
    val repeat: String? = null,
    val rrule: String? = null,
    @SerialName("changed_occurrences") val changedOccurrences: Int = 0,
    @SerialName("excluded_occurrences") val excludedOccurrences: Int = 0,
    /** The key of this occurrence of a series (its first one too), as `recurrence_id` takes it (hearthd 0.120.0). */
    @SerialName("occurrence_key") val occurrenceKey: String? = null,
    /** Null from a suite before 0.120.0 (nothing known), else the event's reminders. */
    val alarms: List<Alarm>? = null,
    val organizer: Person? = null,
    val attendees: List<Attendee> = emptyList(),
    /** The account organizes it (or nobody does): it may change the guests and send the invitations. */
    @SerialName("is_organizer") @Serializable(with = LooseBoolean::class) val isOrganizer: Boolean = true,
    /** A save's answer only: what was mailed. */
    val invitations: Invitations? = null,
    /** calendar-set-attendee-status only: how the organizer was told (updated, mailed, not mailed ...). */
    @SerialName("organizer_told") val organizerTold: String? = null,
    val error: String? = null,
) {
    /** The occurrence's key in the cache: calendar, file and the occurrence's own key. */
    val key: String get() = "$calendar/$file#${recurrenceId ?: ""}"
    val isLocal: Boolean get() = file.startsWith(LOCAL_PREFIX)

    companion object { const val LOCAL_PREFIX = "local-" }
}

@Serializable
data class EventsAnswer(
    val items: List<EventRow> = emptyList(),
    val total: Int = 0,
    val from: String? = null,
    val to: String? = null,
    val timezone: String? = null,
    val errors: List<JsonElement> = emptyList(),
)

/** The body of calendar-add and calendar-update: a key left null is not sent (kept); [etag] refuses a change over another's with 409. */
@Serializable
data class EventWrite(
    val calendar: String? = null,
    val title: String? = null,
    val start: String? = null,
    val end: String? = null,
    @SerialName("all_day") val allDay: Boolean? = null,
    val location: String? = null,
    val description: String? = null,
    val repeat: String? = null,
    val etag: String? = null,
    /** The whole list ([] removes them all); null keeps what is there. */
    val alarms: List<Alarm>? = null,
    /** The whole guest list ([] removes every guest, who is told); null keeps it. */
    val attendees: List<AttendeeWrite>? = null,
    /** false: nobody is mailed. */
    val notify: Boolean? = null,
    /** Another calendar's slug: the whole event moves there (never one occurrence). */
    @SerialName("to_calendar") val toCalendar: String? = null,
)

/** One invitation received from an account of the suite ([state] new, accepted, tentative, declined or cancelled). */
@Serializable
data class Invitation(
    @SerialName("invitation_id") val id: Long = 0,
    val state: String = "new",
    @SerialName("rsvp_status") val rsvpStatus: String? = null,
    val uid: String? = null,
    val address: String? = null,
    val organizer: Person? = null,
    val title: String = "",
    val location: String? = null,
    val description: String? = null,
    val start: String? = null,
    val end: String? = null,
    @SerialName("all_day") @Serializable(with = LooseBoolean::class) val allDay: Boolean = false,
    @Serializable(with = LooseBoolean::class) val recurring: Boolean = false,
    val attendees: List<Attendee> = emptyList(),
    val calendar: String? = null,
    val file: String? = null,
    @SerialName("received_at") val receivedAt: String? = null,
    @SerialName("answered_at") val answeredAt: String? = null,
)

@Serializable data class InvitationsAnswer(val items: List<Invitation> = emptyList(), val total: Int = 0, val waiting: Int = 0)
@Serializable data class InvitationAnswer(val answer: String, val calendar: String? = null)
@Serializable data class AttendeeStatus(val email: String, val status: String)
@Serializable data class InviteAgain(val to: List<String>? = null)
@Serializable data class InviteAgainAnswer(@Serializable(with = LooseBoolean::class) val ok: Boolean = false, val invitations: Invitations? = null)
@Serializable data class DeleteAnswer(val deleted: String? = null, val invitations: Invitations? = null)
@Serializable data class CalendarRemoved(val deleted: String? = null, val name: String? = null, val events: Int = 0, val cancelled: List<String> = emptyList(), val error: String? = null)

@Serializable
data class CalendarSettings(
    val timezone: String? = null,
    @SerialName("week_start") val weekStart: String? = null,
    @Serializable(with = LooseBoolean::class) val ai: Boolean = false,
)

/**
 * save-suggestion's body (hearthd 0.122.0): the fields "Edit calendar entry" changed, read as calendar-add reads them;
 * any other key is refused, so this is not an [EventWrite].
 */
@Serializable
data class SuggestionSave(
    /** hearthd 0.124.0: the calendar (slug) to save into; null: the suite's first, as before. */
    val calendar: String? = null,
    val title: String? = null,
    val start: String? = null,
    val end: String? = null,
    val location: String? = null,
    @SerialName("all_day") val allDay: Boolean? = null,
    val description: String? = null,
) {
    companion object {
        fun of(w: EventWrite, withCalendar: Boolean = false) = SuggestionSave(calendar = w.calendar?.takeIf { withCalendar && it.isNotBlank() }, title = w.title, start = w.start, end = w.end, location = w.location?.takeIf { it.isNotBlank() }, allDay = w.allDay, description = w.description?.takeIf { it.isNotBlank() })
    }
}

interface CalendarApi {
    @GET(Abilities.Paths.CALENDARS) suspend fun calendars(): CalendarsAnswer
    @POST(Abilities.Paths.CALENDAR_CREATE) suspend fun makeCalendar(@Body body: NewCalendar): CalendarInfo
    @GET(Abilities.Paths.CALENDAR_EVENTS) suspend fun events(@Query("from") from: String, @Query("to") to: String, @Query("calendar") calendar: String? = null): EventsAnswer
    @GET(Abilities.Paths.CALENDAR_EVENT) suspend fun event(@Path("calendar") calendar: String, @Path("file") file: String, @Query("recurrence_id") recurrenceId: String? = null): EventRow
    @POST(Abilities.Paths.CALENDAR_ADD) suspend fun add(@Body body: EventWrite): EventRow
    /** The AI's proposal saved as the person edited it; it leaves the pending list. */
    @POST(Abilities.Paths.SAVE_SUGGESTION) suspend fun saveSuggestion(@Path("token") token: String, @Body body: SuggestionSave): kotlinx.serialization.json.JsonElement
    @PATCH(Abilities.Paths.CALENDAR_UPDATE) suspend fun update(@Path("calendar") calendar: String, @Path("file") file: String, @Query("recurrence_id") recurrenceId: String?, @Body body: EventWrite): EventRow
    @DELETE(Abilities.Paths.CALENDAR_DELETE) suspend fun delete(@Path("calendar") calendar: String, @Path("file") file: String, @Query("recurrence_id") recurrenceId: String? = null, @Query("etag") etag: String? = null): DeleteAnswer
    @GET(Abilities.Paths.CALENDAR_SETTINGS) suspend fun settings(): CalendarSettings
    @PATCH(Abilities.Paths.CALENDAR_CHANGE) suspend fun changeCalendar(@Path("calendar") calendar: String, @Body body: CalendarChange): CalendarInfo
    @DELETE(Abilities.Paths.CALENDAR_REMOVE) suspend fun removeCalendar(@Path("calendar") calendar: String, @Query("confirm") confirm: Boolean = true): CalendarRemoved
    @POST(Abilities.Paths.CALENDAR_INVITE_RESEND) suspend fun inviteAgain(@Path("calendar") calendar: String, @Path("file") file: String, @Body body: InviteAgain): InviteAgainAnswer
    @POST(Abilities.Paths.CALENDAR_SET_ATTENDEE_STATUS) suspend fun attendeeStatus(@Path("calendar") calendar: String, @Path("file") file: String, @Body body: AttendeeStatus): EventRow
    @GET(Abilities.Paths.CALENDAR_INVITATIONS) suspend fun invitations(@Query("all") all: Boolean? = null): InvitationsAnswer
    @POST(Abilities.Paths.CALENDAR_INVITATION_ANSWER) suspend fun answerInvitation(@Path("invitation_id") id: Long, @Body body: InvitationAnswer): Invitation

    companion object {
        fun of(client: HearthClient): CalendarApi = Retrofit.Builder()
            .baseUrl(client.suite.apiBase)
            .client(client.http)
            .addConverterFactory(HearthJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(CalendarApi::class.java)
    }
}
