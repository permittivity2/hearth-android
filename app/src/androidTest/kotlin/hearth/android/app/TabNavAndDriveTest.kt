package hearth.android.app

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import hearth.android.app.home.TabNav
import hearth.android.core.api.DriveItem
import hearth.android.core.ui.HearthTheme
import hearth.android.feature.drive.Crumb
import hearth.android.feature.drive.DriveDestinationDialog
import hearth.android.feature.drive.DriveRow
import hearth.android.feature.drive.FolderSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 0.10.0 on the emulator: a bottom tab always lands at its root; the drive's long press, Move to's picker. */
@RunWith(AndroidJUnit4::class)
class TabNavAndDriveTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var nav: NavHostController

    private fun host() {
        compose.setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = "mail") {
                composable("mail") { Text("MAIL LIST") }
                composable("mail/message/{uid}") { Text("A MESSAGE") }
                composable("drive") { Text("DRIVE ROOT") }
                composable("drive/view/{id}") { Text("A FILE") }
                composable("notes") { Text("NOTES LIST") }
                composable("notes/edit/{id}") { Text("NOTE EDITOR") }
            }
        }
        compose.waitForIdle()
    }
    private fun route() = nav.currentBackStackEntry?.destination?.route
    private fun tab(): String? = route()?.substringBefore('/')
    private fun go(t: String) = compose.runOnIdle { TabNav.go(nav, t, tab()) }

    @Test fun messageOpenThenDriveThenMailShowsTheList() {
        host()
        compose.runOnIdle { nav.navigate("mail/message/29") }
        go("drive"); compose.onNodeWithText("DRIVE ROOT").assertIsDisplayed()
        go("mail"); compose.onNodeWithText("MAIL LIST").assertIsDisplayed()
        compose.runOnIdle { assertEquals("mail", route()) }
    }

    @Test fun addToNotesAndEditThenSaveThenMailShowsTheList() {
        host()
        compose.runOnIdle { nav.navigate("mail/message/29"); nav.navigate("notes/edit/26") }
        compose.onNodeWithText("NOTE EDITOR").assertIsDisplayed()
        compose.runOnIdle { nav.popBackStack() }   // Save closes the editor
        go("mail"); compose.onNodeWithText("MAIL LIST").assertIsDisplayed()
        // and straight from the editor too
        compose.runOnIdle { nav.navigate("notes/edit/26") }
        go("mail"); compose.onNodeWithText("MAIL LIST").assertIsDisplayed()
    }

    @Test fun openInDriveIsATabSwitchAndEachTabComesBackAtItsRoot() {
        host()
        compose.runOnIdle { nav.navigate("mail/message/29") }
        go("drive"); compose.runOnIdle { assertEquals("drive", route()); assertEquals("mail", nav.previousBackStackEntry?.destination?.route) }
        compose.runOnIdle { nav.navigate("drive/view/5") }
        go("notes"); go("drive"); compose.onNodeWithText("DRIVE ROOT").assertIsDisplayed()
        // a re-tap of the tab on the screen pops to its root
        compose.runOnIdle { nav.navigate("drive/view/5") }
        val again = compose.runOnIdle { TabNav.go(nav, "drive", tab()) }
        assertTrue(again); compose.onNodeWithText("DRIVE ROOT").assertIsDisplayed()
        go("mail"); go("mail"); compose.onNodeWithText("MAIL LIST").assertIsDisplayed()
    }

    @Test fun aLongPressSelectsADriveRowAndMoveToOffersItsFolders() {
        var selected by mutableStateOf(false)
        var picked: Crumb? = null
        val src = object : FolderSource {
            override suspend fun folders(folderId: Long?) = if (folderId == null) listOf(DriveItem(11, name = "Albums", isDir = true), DriveItem(12, name = "Moving", isDir = true)) else emptyList()
            override suspend fun mkdir(parentId: Long?, name: String): Long? = 99
        }
        var picker by mutableStateOf(false)
        compose.setContent {
            HearthTheme {
                Column {
                    DriveRow(DriveItem(12, name = "Moving", isDir = true), busy = false, onClick = { if (selected) selected = false }, onDownload = {}, onShare = {}, onRename = {}, onTrash = {},
                        selecting = selected, selected = selected, onLongClick = { selected = true }, onMove = { picker = true }, onCopy = {})
                    if (picker) DriveDestinationDialog(src, "Move Moving to", "Move here", listOf(Crumb(null, "Drive")), excluded = setOf(12L), onPick = { picked = it; picker = false }, onDismiss = { picker = false })
                }
            }
        }
        compose.onNodeWithTag("drive-row-Moving").performTouchInput { longClick() }
        compose.runOnIdle { assertTrue(selected) }
        compose.runOnIdle { picker = true }
        compose.waitUntil(5000) { runCatching { compose.onNodeWithText("Albums").assertIsDisplayed() }.isSuccess }
        // the folder being moved is not offered in the picker: one "Moving" on the screen, the row's
        assertEquals(1, compose.onAllNodesWithText("Moving").fetchSemanticsNodes().size)
        compose.onNodeWithText("Albums").performClick()
        compose.waitUntil(5000) { runCatching { compose.onNodeWithText("No folders in Albums").assertIsDisplayed() }.isSuccess }
        compose.onNodeWithTag("dest-here").performClick()
        compose.runOnIdle { assertEquals(Crumb(11, "Albums"), picked) }
    }
}
