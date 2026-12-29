package hearth.android.app

import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import hearth.android.app.home.AccountSettingsSource
import hearth.android.app.home.AiApprovalsScreen
import hearth.android.app.home.BlockedScreen
import hearth.android.app.home.IdentitiesScreen
import hearth.android.app.home.IdentitiesViewModel
import hearth.android.app.home.IdentityEditScreen
import hearth.android.app.home.IdentityEditViewModel
import hearth.android.app.home.Tab
import hearth.android.app.home.TabButton
import hearth.android.core.api.AiConsent
import hearth.android.core.api.AiConsents
import hearth.android.core.api.BlockResult
import hearth.android.core.api.BlockedAddress
import hearth.android.core.api.BlockedList
import hearth.android.core.api.IdentityList
import hearth.android.core.api.IdentityRow
import hearth.android.core.api.IdentityWrite
import hearth.android.core.api.MailIdentities
import hearth.android.core.ui.HearthTheme
import hearth.android.feature.mail.linkedText
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 0.8.0 on a device: a tab moved by a long press, the block list, the identities (paged, the default kept), the AI approvals, a mail's link tapped. */
@RunWith(AndroidJUnit4::class)
class SettingsScreensTest {
    @get:Rule val compose = createComposeRule()

    private class Fake(var ai: Boolean = true) : AccountSettingsSource {
        val blockedRows = mutableListOf(BlockedAddress("deals@ann.example.com", blocked = true, why = "blocked 2026-12-10 09:30 from a message's link"))
        val ids = (1..250L).map { IdentityRow(id = it, email = "a$it@ann.example.com", name = "Ann", default = it == 1L) }
        var search = AiConsent("search", name = "Ask, in the search", what = "Your question goes to the AI.", notice = "Ask sends your data to an AI service.", sha = "s1", available = true)
        override suspend fun blocked(q: String?) = BlockedList(blockedRows.filter { q.isNullOrBlank() || q in it.address }, blockedRows.size)
        override suspend fun block(address: String): BlockResult { blockedRows.add(BlockedAddress(address, blocked = true, why = "blocked just now through the API")); return BlockResult(address, true, "added") }
        override suspend fun unblock(address: String): BlockResult { blockedRows.removeAll { it.address == address }; return BlockResult(address, false) }
        override suspend fun identities(q: String?, offset: Int, limit: Int): IdentityList {
            val f = ids.filter { q.isNullOrBlank() || q in it.email }
            return IdentityList(f.drop(offset).take(limit), f.size, offset, limit, next = (offset + limit).takeIf { it < f.size })
        }
        override suspend fun createIdentity(w: IdentityWrite) = IdentityRow(id = 999, email = w.email!!)
        override suspend fun updateIdentity(id: Long, w: IdentityWrite) = ids.first { it.id == id }
        override suspend fun deleteIdentity(id: Long) {}
        override suspend fun sendable(): MailIdentities? = null
        override suspend fun consents() = AiConsents(ai = ai, items = listOf(search))
        override suspend fun agree(use: String, sha: String): AiConsent { search = search.copy(agreed = true, agreedAt = "2026-12-29T03:00:00Z"); return search }
        override suspend fun withdraw(use: String): AiConsent { search = search.copy(agreed = false); return search }
    }

    @Test fun aLongPressMovesATab() {
        var moved = 0
        compose.setContent { HearthTheme { Row { TabButton(Tab("mail", "Mail", Icons.Default.Email), selected = true, vertical = false, canLeft = true, canRight = true, onClick = {}, onMove = { moved = it }, onReset = {}) } } }
        compose.onNodeWithTag("tab-mail").performTouchInput { longClick() }
        compose.onNodeWithTag("move-right").performClick()
        assertEquals(1, moved)
        compose.onNodeWithTag("tab-mail").performTouchInput { longClick() }
        compose.onNodeWithTag("move-left").performClick()
        assertEquals(-1, moved)
    }

    @Test fun theBlockListBlocksAndUnblocks() {
        val f = Fake()
        compose.setContent { HearthTheme { BlockedScreen(f, onBack = {}) } }
        compose.onNodeWithText("blocked 2026-12-10 09:30 from a message's link").assertIsDisplayed()
        compose.onNodeWithTag("block-field").performTextInput("shop@ann.example.com")
        compose.onNodeWithTag("block-button").performClick()
        compose.waitUntil(3000) { compose.onAllNodesWithTag("unblock-shop@ann.example.com").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("unblock-deals@ann.example.com").performClick()
        compose.onNodeWithText("Mail to deals@ann.example.com is let through again.").assertIsDisplayed()
    }

    @Test fun identitiesArePagedAndTheDefaultIsKept() {
        val f = Fake()
        val vm = IdentitiesViewModel(f)
        compose.setContent { HearthTheme { IdentitiesScreen(vm, onBack = {}, onOpen = {}, onNew = {}) } }
        compose.waitUntil(3000) { compose.onAllNodesWithText("250 identities, 100 shown").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("a1@ann.example.com").assertIsDisplayed()
        compose.onNodeWithTag("identity-search").performTextInput("a249@")
        compose.waitUntil(3000) { compose.onAllNodesWithText("a249@ann.example.com").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun theDefaultIdentityCannotBeDeleted() {
        val f = Fake()
        compose.setContent { HearthTheme { IdentityEditScreen(f, f.ids[0], onBack = {}, onSaved = {}, onDeleted = {}) } }
        compose.onNodeWithTag("identity-delete").performClick()
        compose.onNodeWithTag("identity-error").assertIsDisplayed()
        compose.onAllNodesWithText(IdentityEditViewModel.DEFAULT_KEPT)[0].assertIsDisplayed()
    }

    @Test fun aiApprovalsAgreeAfterReading() {
        val f = Fake()
        compose.setContent { HearthTheme { AiApprovalsScreen(f, onBack = {}) } }
        compose.onNodeWithTag("ai-agree-search").performClick()          // opens the notice first
        compose.onNodeWithTag("ai-notice-search").assertIsDisplayed()
        compose.onNodeWithTag("ai-agree-search").performClick()          // now agrees to the words shown
        compose.waitUntil(3000) { compose.onAllNodesWithTag("ai-withdraw-search").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(true, f.search.agreed)
    }

    @Test fun aSuiteWithoutAiSaysSo() {
        val f = Fake(ai = false)
        compose.setContent { HearthTheme { AiApprovalsScreen(f, onBack = {}) } }
        compose.onNodeWithText("This suite has no AI service: nothing of yours is sent to an AI from it.", substring = true).assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithTag("ai-agree-search").fetchSemanticsNodes().size)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun aLinkInAMailIsTapped() {
        var tapped: String? = null
        compose.setContent { HearthTheme { Text(linkedText("Block it: https://login.example.com/block/abc. Bye", Color.Blue) { tapped = it }, Modifier.testTag("body")) } }
        compose.onNodeWithTag("body").performFirstLinkClick()
        assertEquals("https://login.example.com/block/abc", tapped)
    }
}
