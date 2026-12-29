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

@Serializable data class CalendarInfo(val slug: String = "", val name: String = "", val color: String? = null)
@Serializable data class CalendarsAnswer(val items: List<CalendarInfo> = emptyList(), val total: Int = 0, val timezone: String? = null)
@Serializable data class NewCalendar(val name: String)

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
)

@Serializable
data class CalendarSettings(
    val timezone: String? = null,
    @SerialName("week_start") val weekStart: String? = null,
    @Serializable(with = LooseBoolean::class) val ai: Boolean = false,
)

interface CalendarApi {
    @GET(Abilities.Paths.CALENDARS) suspend fun calendars(): CalendarsAnswer
    @POST(Abilities.Paths.CALENDAR_CREATE) suspend fun makeCalendar(@Body body: NewCalendar): CalendarInfo
    @GET(Abilities.Paths.CALENDAR_EVENTS) suspend fun events(@Query("from") from: String, @Query("to") to: String, @Query("calendar") calendar: String? = null): EventsAnswer
    @GET(Abilities.Paths.CALENDAR_EVENT) suspend fun event(@Path("calendar") calendar: String, @Path("file") file: String, @Query("recurrence_id") recurrenceId: String? = null): EventRow
    @POST(Abilities.Paths.CALENDAR_ADD) suspend fun add(@Body body: EventWrite): EventRow
    @PATCH(Abilities.Paths.CALENDAR_UPDATE) suspend fun update(@Path("calendar") calendar: String, @Path("file") file: String, @Query("recurrence_id") recurrenceId: String?, @Body body: EventWrite): EventRow
    @DELETE(Abilities.Paths.CALENDAR_DELETE) suspend fun delete(@Path("calendar") calendar: String, @Path("file") file: String, @Query("recurrence_id") recurrenceId: String? = null, @Query("etag") etag: String? = null): JsonElement
    @GET(Abilities.Paths.CALENDAR_SETTINGS) suspend fun settings(): CalendarSettings

    companion object {
        fun of(client: HearthClient): CalendarApi = Retrofit.Builder()
            .baseUrl(client.suite.apiBase)
            .client(client.http)
            .addConverterFactory(HearthJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(CalendarApi::class.java)
    }
}
