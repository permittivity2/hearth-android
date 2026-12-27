package hearth.android.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import hearth.android.app.home.AccountSwitcher
import hearth.android.app.home.ModifyDomainsScreen
import hearth.android.core.ui.HearthTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The account switcher in the mail list's bar and the Modify Hearth Domains screen (connectedDebugAndroidTest). */
@RunWith(AndroidJUnit4::class)
class AccountSwitcherTest {
    @get:Rule val compose = createComposeRule()

    private val accounts = listOf("example.net" to "me@example.net", "example.org" to "someone@example.org")
    private fun rows(active: String, unread: Map<String, Long> = mapOf("example.net" to 2L, "example.org" to 5L)) = UnreadSummary.rows(accounts, unread, active)

    @Test fun showsTheActiveAccountAndTheOthersUnreadInRed() {
        compose.setContent { HearthTheme { AccountSwitcher(rows("example.net"), onSwitch = {}, onModify = {}) } }
        compose.onNodeWithTag("account-label", useUnmergedTree = true).assertTextEquals("me@example.net")
        compose.onNodeWithTag("others-unread", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("5", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun theMenuListsEveryAccountWithItsUnreadAndModifyLast() {
        compose.setContent { HearthTheme { AccountSwitcher(rows("example.net"), onSwitch = {}, onModify = {}) } }
        compose.onNodeWithTag("account-switcher").performClick()
        compose.onNodeWithTag("account-example.net").assertIsDisplayed()
        compose.onNodeWithTag("account-example.org").assertIsDisplayed()
        compose.onNodeWithText("someone@example.org", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("2", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Active", useUnmergedTree = true).assertIsDisplayed()
        val modify = compose.onNodeWithTag("modify-domains").fetchSemanticsNode().boundsInRoot
        val last = compose.onNodeWithTag("account-example.org").fetchSemanticsNode().boundsInRoot
        assertTrue("Modify Hearth Domains is the last item", modify.top >= last.bottom)
    }

    @Test fun pickingAnotherAccountSwitchesAndMovesTheRedNumber() {
        var switched: String? = null
        compose.setContent {
            var active by remember { mutableStateOf("example.net") }
            HearthTheme { AccountSwitcher(rows(active), onSwitch = { switched = it; active = it }, onModify = {}) }
        }
        compose.onNodeWithTag("account-switcher").performClick()
        compose.onNodeWithTag("account-example.org").performClick()
        assertEquals("example.org", switched)
        compose.onNodeWithTag("account-label", useUnmergedTree = true).assertTextEquals("someone@example.org")
        compose.onNodeWithTag("others-unread", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("2", useUnmergedTree = true).assertIsDisplayed()   // now the other account's count
    }

    @Test fun oneAccountShowsNoRedNumberAndStillOffersModify() {
        var modify = 0
        compose.setContent { HearthTheme { AccountSwitcher(UnreadSummary.rows(listOf("example.net" to "me@example.net"), mapOf("example.net" to 3L), "example.net"), onSwitch = {}, onModify = { modify++ }) } }
        assertEquals(0, compose.onAllNodesWithTag("others-unread", useUnmergedTree = true).fetchSemanticsNodes().size)
        compose.onNodeWithTag("account-switcher").performClick()
        compose.onNodeWithTag("modify-domains").performClick()
        assertEquals(1, modify)
    }

    @Test fun aNarrowBarShortensTheAddress() {
        compose.setContent { HearthTheme { Box(Modifier.fillMaxSize()) { Box(Modifier.width(130.dp)) { AccountSwitcher(rows("example.org"), onSwitch = {}, onModify = {}) } } } }
        val shown = compose.onNodeWithTag("account-label", useUnmergedTree = true).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("") { it.text }
        assertTrue("shortened: $shown", shown.startsWith("som..@") && shown.endsWith("..org"))
    }

    @Test fun detachAsksFirstThenDetaches() {
        var detached: String? = null
        var attach = 0
        compose.setContent { HearthTheme { ModifyDomainsScreen(rows("example.net"), onBack = {}, onAttach = { attach++ }, onSwitch = {}, onDetach = { detached = it }) } }
        compose.onNodeWithTag("attached-example.net").assertIsDisplayed()
        compose.onNodeWithTag("attached-example.org").assertIsDisplayed()
        compose.onNodeWithTag("detach-example.org").performClick()
        compose.onNodeWithText("Detach example.org?").assertIsDisplayed()
        assertEquals(null, detached)
        compose.onNode(hasText("Detach") and hasAnyAncestor(isDialog())).performClick()
        assertEquals("example.org", detached)
        compose.onNodeWithTag("attach").performClick()
        assertEquals(1, attach)
    }
}
