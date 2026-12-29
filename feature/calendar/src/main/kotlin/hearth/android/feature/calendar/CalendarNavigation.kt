package hearth.android.feature.calendar

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import java.time.LocalDate

object CalendarRoutes {
    const val HOME = "calendar"
    const val EVENT = "calendar/e/{cal}/{file}?rid={rid}"
    const val EDIT = "calendar/edit?cal={cal}&file={file}&rid={rid}&scope={scope}&day={day}&title={title}&notes={notes}&time={time}&allday={allday}&loc={loc}&sugg={sugg}"
    const val INVITATIONS = "calendar/invitations"
    fun event(calendar: String, file: String, rid: String?) = "calendar/e/${Uri.encode(calendar)}/${Uri.encode(file)}?rid=${Uri.encode(rid ?: "")}"
    fun edit(calendar: String? = null, file: String? = null, rid: String? = null, scope: Scope = Scope.ALL, day: LocalDate? = null) =
        "calendar/edit?cal=${Uri.encode(calendar ?: "")}&file=${Uri.encode(file ?: "")}&rid=${Uri.encode(rid ?: "")}&scope=${scope.name}&day=${day ?: ""}"

    /**
     * A new event's form filled in: [title], [notes] (the event's description) and its [day] (today when null), for
     * "Add this to your calendar" elsewhere in the app. Nothing is saved until the person presses Save.
     */
    fun newEvent(title: String? = null, notes: String? = null, day: LocalDate? = null, time: java.time.LocalTime? = null, allDay: Boolean = false, location: String? = null, suggestion: String? = null) =
        "calendar/edit?cal=&file=&rid=&scope=${Scope.ALL.name}&day=${day ?: ""}&title=${Uri.encode(title ?: "")}&notes=${Uri.encode(notes?.take(MAX_PREFILL) ?: "")}" +
            "&time=${time?.let { String.format(java.util.Locale.US, "%02d:%02d", it.hour, it.minute) } ?: ""}&allday=${if (allDay) "1" else ""}&loc=${Uri.encode(location ?: "")}&sugg=${Uri.encode(suggestion ?: "")}"

    /** The longest notes a prefilled form takes through the route (the rest is cut). */
    const val MAX_PREFILL = 4000
}

fun NavGraphBuilder.calendarGraph(nav: NavController, repo: () -> CalendarRepository, invites: (@Composable () -> Unit)? = null) {
    composable(CalendarRoutes.HOME) {
        CalendarScreen(repo(), onOpen = { r -> nav.navigate(CalendarRoutes.event(r.calendar, r.file, r.recurrenceId)) }, onNew = { d -> nav.navigate(CalendarRoutes.edit(day = d)) }, invites = invites,
            onInvitations = { nav.navigate(CalendarRoutes.INVITATIONS) })
    }
    composable(CalendarRoutes.EVENT, arguments = listOf(navArgument("cal") { type = NavType.StringType }, navArgument("file") { type = NavType.StringType }, navArgument("rid") { type = NavType.StringType; defaultValue = "" })) { e ->
        val a = e.arguments
        EventScreen(repo(), a?.getString("cal") ?: "", a?.getString("file") ?: "", a?.getString("rid")?.ifBlank { null }, onBack = { nav.popBackStack() },
            onEdit = { r, scope -> nav.navigate(CalendarRoutes.edit(r.calendar, r.file, EventTimes.occurrenceKey(r), scope)) })
    }
    composable(CalendarRoutes.EDIT, arguments = listOf("cal", "file", "rid", "scope", "day", "title", "notes", "time", "allday", "loc", "sugg").map { navArgument(it) { type = NavType.StringType; defaultValue = "" } }) { e ->
        val a = e.arguments
        EventEditScreen(repo(), a?.getString("cal")?.ifBlank { null }, a?.getString("file")?.ifBlank { null }, a?.getString("rid")?.ifBlank { null },
            runCatching { Scope.valueOf(a?.getString("scope") ?: "") }.getOrDefault(Scope.ALL), a?.getString("day")?.ifBlank { null }?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            onDone = { nav.popBackStack() }, title = a?.getString("title")?.ifBlank { null }, notes = a?.getString("notes")?.ifBlank { null },
            time = a?.getString("time")?.ifBlank { null }?.let { runCatching { java.time.LocalTime.parse(it) }.getOrNull() }, allDay = a?.getString("allday") == "1",
            location = a?.getString("loc")?.ifBlank { null }, suggestion = a?.getString("sugg")?.ifBlank { null })
    }
    composable(CalendarRoutes.INVITATIONS) {
        InvitationsScreen(repo(), onBack = { nav.popBackStack() }, onOpen = { cal, file -> nav.navigate(CalendarRoutes.event(cal, file, null)) })
    }
}

/**
 * Follows a tapped reminder ([CalendarLinks.pending], left there by the main activity) to its event, for the account
 * [baseDomain] on the screen. The home screen calls it once inside its NavHost's composition.
 */
@Composable
fun FollowCalendarLinks(nav: NavController, baseDomain: String) {
    val p by CalendarLinks.pending.collectAsState()
    LaunchedEffect(p) {
        val e = p?.takeIf { it.baseDomain == baseDomain } ?: return@LaunchedEffect
        CalendarLinks.pending.value = null
        runCatching { nav.navigate(CalendarRoutes.event(e.calendar, e.file, e.rid)) }
    }
}
