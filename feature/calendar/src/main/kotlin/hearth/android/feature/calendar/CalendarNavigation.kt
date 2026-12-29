package hearth.android.feature.calendar

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import java.time.LocalDate

object CalendarRoutes {
    const val HOME = "calendar"
    const val EVENT = "calendar/e/{cal}/{file}?rid={rid}"
    const val EDIT = "calendar/edit?cal={cal}&file={file}&rid={rid}&scope={scope}&day={day}"
    fun event(calendar: String, file: String, rid: String?) = "calendar/e/${Uri.encode(calendar)}/${Uri.encode(file)}?rid=${Uri.encode(rid ?: "")}"
    fun edit(calendar: String? = null, file: String? = null, rid: String? = null, scope: Scope = Scope.ALL, day: LocalDate? = null) =
        "calendar/edit?cal=${Uri.encode(calendar ?: "")}&file=${Uri.encode(file ?: "")}&rid=${Uri.encode(rid ?: "")}&scope=${scope.name}&day=${day ?: ""}"
}

fun NavGraphBuilder.calendarGraph(nav: NavController, repo: () -> CalendarRepository, invites: (@Composable () -> Unit)? = null) {
    composable(CalendarRoutes.HOME) {
        CalendarScreen(repo(), onOpen = { r -> nav.navigate(CalendarRoutes.event(r.calendar, r.file, r.recurrenceId)) }, onNew = { d -> nav.navigate(CalendarRoutes.edit(day = d)) }, invites = invites)
    }
    composable(CalendarRoutes.EVENT, arguments = listOf(navArgument("cal") { type = NavType.StringType }, navArgument("file") { type = NavType.StringType }, navArgument("rid") { type = NavType.StringType; defaultValue = "" })) { e ->
        val a = e.arguments
        EventScreen(repo(), a?.getString("cal") ?: "", a?.getString("file") ?: "", a?.getString("rid")?.ifBlank { null }, onBack = { nav.popBackStack() },
            onEdit = { r, scope -> nav.navigate(CalendarRoutes.edit(r.calendar, r.file, EventTimes.occurrenceKey(r), scope)) })
    }
    composable(CalendarRoutes.EDIT, arguments = listOf("cal", "file", "rid", "scope", "day").map { navArgument(it) { type = NavType.StringType; defaultValue = "" } }) { e ->
        val a = e.arguments
        EventEditScreen(repo(), a?.getString("cal")?.ifBlank { null }, a?.getString("file")?.ifBlank { null }, a?.getString("rid")?.ifBlank { null },
            runCatching { Scope.valueOf(a?.getString("scope") ?: "") }.getOrDefault(Scope.ALL), a?.getString("day")?.ifBlank { null }?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            onDone = { nav.popBackStack() })
    }
}
