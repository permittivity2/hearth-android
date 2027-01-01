package hearth.android.feature.chat

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput

/** Steps of the strict setup for the device tests (the words are read off the screen, as a person would copy them). */
fun AndroidComposeTestRule<*, *>.waitForTag(tag: String, ms: Long = 30_000) = waitUntil(ms) { onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

fun AndroidComposeTestRule<*, *>.shownWords(): String {
    waitForTag("words-block")
    return (0..3).joinToString(" ") { i -> onNodeWithTag("word-$i").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)!!.joinToString("") { it.text } }
}

/** Steps 1 and 2 on screen; leaves the "Chat is ready" screen and opens the chat. Answers the four words. */
fun AndroidComposeTestRule<*, *>.runStrictSetup(openChat: Boolean = true): String {
    val words = shownWords()
    // a relay that already holds this account's identity (a test realm that was not really reset): the plain warning's box
    if (onAllNodesWithTag("ack-existing").fetchSemanticsNodes().isNotEmpty()) onNodeWithTag("ack-existing").performScrollTo().performClick()
    onNodeWithTag("words-saved").performScrollTo().performClick()
    waitForTag("confirm-words")
    onNodeWithTag("confirm-words").performTextInput(words)
    onNodeWithTag("confirm-go").performScrollTo().performClick()
    waitForTag("chat-ready", 60_000)
    if (openChat) onNodeWithTag("ready-open").performClick()
    return words
}
