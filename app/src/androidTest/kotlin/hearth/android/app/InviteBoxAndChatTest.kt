package hearth.android.app

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import hearth.android.core.api.ApiError
import hearth.android.core.api.InviteSendResult
import hearth.android.core.api.InvitesAnswer
import hearth.android.core.ui.HearthTheme
import hearth.android.core.ui.InviteAction
import hearth.android.core.ui.InviteBox
import hearth.android.core.ui.InviteBoxContent
import hearth.android.core.ui.InviteBoxModel
import hearth.android.core.ui.InviteBoxState
import hearth.android.core.ui.InviteSource
import hearth.android.feature.chat.AlphaPage
import hearth.android.feature.chat.ChatRoot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The invite box (open against a fake suite, frozen, a refusal in words), its folded form in a bar, and the Chat page. */
@RunWith(AndroidJUnit4::class)
class InviteBoxAndChatTest {
    @get:Rule val compose = createComposeRule()

    private class Fake(var answer: InvitesAnswer, val onSend: (String) -> InviteSendResult) : InviteSource {
        val sent = mutableListOf<String>()
        override suspend fun state() = answer
        override suspend fun send(address: String): InviteSendResult { sent += address; return onSend(address) }
    }
    private fun model(src: InviteSource) = InviteBoxModel(src, CoroutineScope(SupervisorJob() + Dispatchers.Main))

    @Test fun anOpenBoxSaysHowManyAreLeftAndSends() {
        val sent = mutableListOf<String>()
        compose.setContent { HearthTheme { InviteBoxContent(InviteBoxState.of(InvitesAnswer(open = true, left = 5)), onSend = { sent += it; true }) } }
        compose.onNodeWithText("You have 5 invites left", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("invite-button").assertIsNotEnabled()   // nothing typed yet
        compose.onNodeWithTag("invite-field").performTextInput("friend@example.org")
        compose.onNodeWithTag("invite-button").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(listOf("friend@example.org"), sent)
        compose.onNodeWithText("You have 5 invites left", useUnmergedTree = true).assertIsDisplayed()   // the field is empty again
    }

    @Test fun aFrozenBoxIsDisabledAndSaysWhy() {
        compose.setContent { HearthTheme { InviteBoxContent(InviteBoxState.of(InvitesAnswer(open = false, left = 5, opensInDays = 12.0, reason = "Invites open in 12 days.")), onSend = { true }) } }
        compose.onNodeWithText("Invites open in 12 days", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("invite-field").assertIsNotEnabled()
        compose.onNodeWithTag("invite-button").assertIsNotEnabled()
    }

    @Test fun aRefusalIsShownInTheSuitesWords() {
        val fake = Fake(InvitesAnswer(open = true, left = 2)) { a -> if (a.startsWith("dup")) throw ApiError(409, "That person has an invite already.") else InviteSendResult(address = a, mailed = true, left = 1) }
        val m = model(fake)
        compose.setContent { HearthTheme { InviteBox(m) } }
        compose.waitUntil(5_000) { m.state.value.known }
        compose.onNodeWithTag("invite-field").performTextInput("dup@example.org")
        compose.onNodeWithTag("invite-button").performClick()
        compose.waitUntil(5_000) { m.state.value.message != null }
        compose.onNodeWithTag("invite-message", useUnmergedTree = true).assertTextContains("That person has an invite already.")
        compose.onNodeWithTag("invite-message", useUnmergedTree = true).assertIsDisplayed()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test fun theFoldedBoxRightOfATitleUnfoldsAndSends() {
        val fake = Fake(InvitesAnswer(open = true, left = 3)) { a -> InviteSendResult(address = a, mailed = true, left = 2) }
        val m = model(fake)
        compose.setContent { HearthTheme { TopAppBar(title = { Text("Drive") }, actions = { InviteAction(m) }) } }
        compose.waitUntil(5_000) { m.state.value.known }
        compose.onNodeWithContentDescription("Invite: You have 3 invites left").assertIsDisplayed()
        fake.answer = InvitesAnswer(open = true, left = 2)
        compose.onNodeWithTag("invite-compact").performClick()
        compose.onNodeWithTag("invite-field").performTextInput("friend@example.org")
        compose.onNodeWithTag("invite-button").performClick()
        compose.waitUntil(5_000) { m.state.value.message != null && !m.state.value.sending && m.state.value.left == 2 }
        assertEquals(listOf("friend@example.org"), fake.sent)
        compose.onNodeWithTag("invite-message", useUnmergedTree = true).assertTextContains("Invite sent to friend@example.org. You have 2 invites left.")
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test fun theFoldedBoxIsGreyAndSaysWhyWhenFrozen() {
        val m = model(Fake(InvitesAnswer(open = false, left = 5, opensInDays = 12.0, reason = "Invites open in 12 days.")) { InviteSendResult() })
        compose.setContent { HearthTheme { TopAppBar(title = { Text("Notes") }, actions = { InviteAction(m) }) } }
        compose.waitUntil(5_000) { m.state.value.known }
        compose.onNodeWithContentDescription("Invite: Invites open in 12 days").assertIsDisplayed().performClick()
        compose.onNodeWithTag("invite-field").assertIsNotEnabled()
        compose.onNodeWithTag("invite-button").assertIsNotEnabled()
    }

    /** 0.17.0: the Chat tab is Hearth Chat; without a session it still shows the alpha banner, verbatim. */
    @Test fun theChatTabShowsTheAlphaBanner() {
        compose.setContent { HearthTheme { ChatRoot(session = null) } }
        compose.onNodeWithTag("alpha-banner").assertIsDisplayed()
        compose.onNodeWithText("Alpha. " + AlphaPage.NOTICE_FALLBACK).assertIsDisplayed()
        assertEquals("Hearth Chat is alpha software. Use it at your own risk: messages can be lost, and it can change or break without notice.", AlphaPage.NOTICE_FALLBACK)
    }
}
