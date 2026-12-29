package hearth.android.app

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import hearth.android.app.home.SpaceSection
import hearth.android.core.api.MailAttachment
import hearth.android.core.api.MailFlags
import hearth.android.core.api.MailHeader
import hearth.android.core.api.Space
import hearth.android.core.api.SpaceUse
import hearth.android.core.ui.HearthTheme
import hearth.android.feature.mail.HtmlMail
import hearth.android.feature.mail.HtmlMailView
import hearth.android.feature.mail.InlineImages
import hearth.android.feature.mail.MailRow
import hearth.android.feature.mail.MessageMenu
import hearth.android.feature.mail.RemoteContentBanner
import hearth.android.feature.mail.SelectionBar
import hearth.android.feature.mail.UnreadFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/** 0.9.0 on the emulator: All | Unread, the long press's menu, HTML mail and its images bar, inline images, the space bars. */
@RunWith(AndroidJUnit4::class)
class MailEnhancementsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theFilterSwitchesBetweenAllAndUnread() {
        var unread by mutableStateOf(false)
        compose.setContent { HearthTheme { UnreadFilter(unread, onChange = { unread = it }) } }
        compose.onNodeWithTag("filter-All").assertIsSelected()
        compose.onNodeWithTag("filter-Unread").performClick()
        assertTrue(unread)
        compose.onNodeWithTag("filter-Unread").assertIsSelected()
        compose.onNodeWithTag("filter-All").assertIsNotSelected()
    }

    @Test fun aLongPressSelectsAndOffersNotesAndTheCalendarAndSelectingGoesOn() {
        val h1 = MailHeader(uid = 1, from = "Ann <ann@example.com>", subject = "Lunch Friday", flags = MailFlags())
        val h2 = MailHeader(uid = 2, from = "Bob <bob@example.com>", subject = "Plans", flags = MailFlags(seen = true))
        var selected by mutableStateOf(setOf<Long>())
        var menu by mutableStateOf<Long?>(null)
        val noted = mutableListOf<Boolean>()
        var calendar = 0
        compose.setContent {
            HearthTheme {
                Column {
                    if (selected.isNotEmpty()) SelectionBar(selected.size, onClose = { selected = emptySet() }, onRead = {}, onUnread = {}, onArchive = {}, onDelete = {})
                    listOf(h1, h2).forEach { h ->
                        androidx.compose.foundation.layout.Box {
                            MailRow(h, selecting = selected.isNotEmpty(), selected = h.uid in selected,
                                onClick = { if (selected.isNotEmpty()) selected = if (h.uid in selected) selected - h.uid else selected + h.uid },
                                onLongClick = { if (selected.isNotEmpty()) selected = selected + h.uid else { selected = selected + h.uid; menu = h.uid } }, onStar = {})
                            MessageMenu(menu == h.uid, canNote = true, canCalendar = true, suggested = h.uid == 2L, onDismiss = { menu = null },
                                onNote = { e -> noted += e; menu = null; selected = emptySet() }, onCalendar = { calendar++; menu = null; selected = emptySet() })
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("Lunch Friday").performTouchInput { longClick() }
        compose.onNodeWithText("1 selected").assertIsDisplayed()
        compose.onNodeWithText("Add to Notes").assertIsDisplayed()
        compose.onNodeWithText("Add to Notes and edit").assertIsDisplayed()
        compose.onNodeWithText("Create calendar entry").assertIsDisplayed()
        // "Select more": the menu goes, the row stays selected, a tap adds another (as before 0.9.0)
        compose.onNodeWithTag("menu-select").performClick()
        compose.onNodeWithText("Plans").performClick()
        compose.onNodeWithText("2 selected").assertIsDisplayed()
        compose.onNodeWithContentDescription("Stop selecting").performClick()
        compose.onNodeWithText("Plans").performTouchInput { longClick() }
        compose.onNodeWithText("Edit calendar entry").performClick()
        assertEquals(1, calendar)
        compose.onNodeWithText("Lunch Friday").performTouchInput { longClick() }
        compose.onNodeWithText("Add to Notes and edit").performClick()
        assertEquals(listOf(true), noted)
    }

    @Test fun anHtmlMailShowsInAWebViewWithItsImagesHeldBack() {
        val p = HtmlMail.prepare("""<h1>Menu</h1><p>Soup <a href="https://example.org/">here</a></p><img src="https://cdn.example/x.png" width="200">""")
        var loaded by mutableStateOf(false)
        compose.setContent {
            HearthTheme {
                Column {
                    if (!loaded && p.blocked) RemoteContentBanner("ann@example.com", onAllowOnce = { loaded = true }, onAlways = { loaded = true })
                    HtmlMailView(p, loadImages = loaded, onLink = {}, part = { null })
                }
            }
        }
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag("html-mail").assertIsDisplayed() }.isSuccess }
        compose.onNodeWithText("To protect your privacy remote content has been blocked.").assertIsDisplayed()
        compose.onNodeWithTag("allow-menu").performClick()
        compose.onNodeWithText("Always allow from ann@example.com").assertIsDisplayed()
        compose.onNodeWithTag("allow-once").performClick()
        assertTrue(loaded)
        compose.onNodeWithTag("remote-banner").assertDoesNotExist()
    }

    @Test fun anInlineImageOfATextAnswerIsDrawnUnderTheText() {
        val bmp = android.graphics.Bitmap.createBitmap(40, 20, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.RED) }
        val png = ByteArrayOutputStream().also { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        compose.setContent { HearthTheme { Column { InlineImages(listOf(MailAttachment(1, "part-2", "image/png", png.size.toLong())), bytes = { png }, onOpen = {}) } } }
        compose.waitUntil(5000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("inline-image")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("inline-image").assertIsDisplayed()
    }

    @Test fun theSpaceBarsSayUseAndLimitInWords() {
        val space = Space(mail = SpaceUse(usedBytes = 7500800, limitMb = 1048576, ownLimit = true, messages = 53), drive = SpaceUse(usedBytes = 440401920, unlimited = true, limitMb = 0, files = 9))
        compose.setContent { HearthTheme { Column { SpaceSection(space) } } }
        compose.onNodeWithText("7.2 MB of 1 TB").assertIsDisplayed()
        compose.onNodeWithText("420 MB · No limit").assertIsDisplayed()
        compose.onNodeWithText("53 messages · your own limit").assertIsDisplayed()
    }
}
