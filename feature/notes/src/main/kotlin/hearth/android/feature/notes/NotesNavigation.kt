package hearth.android.feature.notes

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument

object NotesRoutes {
    const val LIST = "notes"
    const val NOTE = "notes/{id}"
    const val NEW = "notes/new"
    fun note(id: Long) = "notes/$id"
}

fun NavGraphBuilder.notesGraph(nav: NavController, repo: NotesRepository, invites: hearth.android.core.ui.InviteBoxModel? = null) {
    composable(NotesRoutes.LIST) { NotesListScreen(repo, onOpen = { nav.navigate(NotesRoutes.note(it)) }, onNew = { nav.navigate(NotesRoutes.NEW) }, invites = invites) }
    composable(NotesRoutes.NEW) { NoteScreen(repo, null, onBack = { nav.popBackStack() }) }
    composable(NotesRoutes.NOTE, arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
        NoteScreen(repo, entry.arguments?.getLong("id"), onBack = { nav.popBackStack() })
    }
}
