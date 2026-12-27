package hearth.android.app

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.longClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import hearth.android.core.api.MailFlags
import hearth.android.core.api.MailHeader
import hearth.android.core.ui.HearthTheme
import hearth.android.feature.mail.MailRow
import hearth.android.feature.mail.SelectionBar
import hearth.android.feature.mail.SwipeToArchive
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The mail list's gestures on the emulator: the unread dot, a long press that selects, a swipe that asks "Archive?". */
@RunWith(AndroidJUnit4::class)
class MailRowGesturesTest {
    @get:Rule val compose = createComposeRule()

    private val unread = MailHeader(uid = 2, from = "Ann <ann@example.com>", subject = "Lunch", flags = MailFlags(seen = false))
    private val read = MailHeader(uid = 1, from = "Bob <bob@example.com>", subject = "Plans", flags = MailFlags(seen = true))

    @Test fun anUnreadRowCarriesTheDotAndAReadOneDoesNot() {
        compose.setContent { HearthTheme { Column { MailRow(unread, onClick = {}, onStar = {}); MailRow(read, onClick = {}, onStar = {}) } } }
        compose.onNodeWithTag("row-unread").assertIsDisplayed()
        compose.onNodeWithTag("row-read").assertIsDisplayed()
        assertEquals(1, compose.onAllNodesWithContentDescription("Unread").fetchSemanticsNodes().size)
    }

    @Test fun aLongPressSelectsAndTheBarActsOnTheSelection() {
        var selected by mutableStateOf(setOf<Long>())
        var marked = 0
        compose.setContent {
            HearthTheme {
                Column {
                    if (selected.isNotEmpty()) SelectionBar(selected.size, onClose = { selected = emptySet() }, onRead = { marked++ }, onUnread = {}, onArchive = {}, onDelete = {})
                    listOf(unread, read).forEach { h ->
                        MailRow(h, selecting = selected.isNotEmpty(), selected = h.uid in selected,
                            onClick = { if (selected.isNotEmpty()) selected = if (h.uid in selected) selected - h.uid else selected + h.uid },
                            onLongClick = { selected = selected + h.uid }, onStar = {})
                    }
                }
            }
        }
        compose.onNodeWithText("Lunch").performTouchInput { longClick() }
        compose.onNodeWithText("1 selected").assertIsDisplayed()
        compose.onNodeWithText("Plans").performClick()
        compose.onNodeWithText("2 selected").assertIsDisplayed()
        compose.onNodeWithContentDescription("Mark read").performClick()
        assertEquals(1, marked)
        compose.onNodeWithContentDescription("Stop selecting").performClick()
        assertEquals(emptySet<Long>(), selected)
    }

    @Test fun aSwipeRightOpensArchiveAndATapThereArchives() {
        var archived = 0
        compose.setContent {
            HearthTheme {
                var revealed by remember { mutableStateOf(false) }
                SwipeToArchive(revealed = revealed, enabled = true, onReveal = { revealed = true }, onHide = { revealed = false }, onArchive = { archived++; revealed = false }) {
                    MailRow(unread, onClick = {}, onStar = {})
                }
            }
        }
        compose.onNodeWithText("Lunch").performTouchInput { swipeRight(startX = left + 10f, endX = left + width * 0.6f) }
        compose.waitForIdle()
        compose.onNodeWithText("Archive?").assertIsDisplayed()
        compose.onNodeWithTag("archive-confirm").performClick()
        assertEquals(1, archived)
    }
}
