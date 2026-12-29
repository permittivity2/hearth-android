package hearth.android.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import hearth.android.core.api.MailIdentities
import hearth.android.core.api.MailIdentity
import hearth.android.core.ui.HearthTheme
import hearth.android.feature.mail.FromChoice
import hearth.android.feature.mail.FromPicker
import hearth.android.feature.mail.FromRow
import hearth.android.feature.mail.FromRules
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The compose screen's From row and its picker: pick a listed address, start one at the own domain, a refusal in words, 1,600 rows searched. */
@RunWith(AndroidJUnit4::class)
class FromPickerTest {
    @get:Rule val compose = createComposeRule()

    private val ids = MailIdentities(
        default = "ann@example.com", ownDomain = "*@ann.example.com", total = 4,
        rule = "you may send from ann@example.com, any address at ann.example.com, sales@example.net or any address at example.org",
        items = listOf(
            MailIdentity("ann@example.com", MailIdentity.OWN, "Ann", true, "your address", "ann@example.com"),
            MailIdentity("*@ann.example.com", MailIdentity.OWN_DOMAIN, "Ann", false, "your masked addresses", null),
            MailIdentity("sales@example.net", MailIdentity.ALIAS, "Ann", false, "an alias of yours", "sales@example.net"),
            MailIdentity("*@example.org", MailIdentity.CATCH_ALL, "Ann", false, "its catch-all is yours", "ann@example.org"),
        ) + (1..1600).map { MailIdentity("a$it@example.net", MailIdentity.ALIAS, "Ann", false, "an alias of yours", "a$it@example.net") },
    )

    private fun host(initial: String?): () -> String? {
        var from by mutableStateOf(initial)
        val rules = FromRules.of(ids, "ann@example.com")
        compose.setContent {
            HearthTheme {
                var open by androidx.compose.runtime.remember { mutableStateOf(false) }
                FromRow(from, onClick = { open = true })
                if (open) FromPicker(
                    current = from, choices = FromChoice.of(ids, "ann@example.com", initial), loading = false, error = null, rule = null,
                    onPick = { from = it; open = false },
                    onType = { a -> if (rules.allows(a)) { from = a; open = false; null } else rules.refusal(a) },
                    onRetry = {}, onDismiss = { open = false },
                )
            }
        }
        return { from }
    }

    @Test fun theRowShowsTheReplyAddressAndAListedOneCanBePicked() {
        val from = host("shop@ann.example.com")
        compose.onNodeWithTag("from-value", useUnmergedTree = true).assertTextContains("shop@ann.example.com")
        compose.onNodeWithTag("from-row").performClick()
        compose.onNodeWithTag("from-picker").assertIsDisplayed()
        compose.onNodeWithText("sales@example.net").performClick()
        compose.waitForIdle()
        assertEquals("sales@example.net", from())
        compose.onNodeWithTag("from-value", useUnmergedTree = true).assertTextContains("sales@example.net")
    }

    @Test fun aTypedAddressAtTheOwnDomainIsTaken() {
        val from = host("ann@example.com")
        compose.onNodeWithTag("from-row").performClick()
        compose.onNodeWithText("Any address at ann.example.com").performClick()
        compose.onNodeWithTag("from-typed").performTextInput("newsletter-x")
        compose.onNodeWithTag("from-use").performClick()
        compose.waitForIdle()
        // the pattern row started the field at "@ann.example.com" with the cursor in front
        assertEquals("newsletter-x@ann.example.com", from())
    }

    @Test fun aTypedAddressNotAllowedIsRefusedInWords() {
        val from = host("ann@example.com")
        compose.onNodeWithTag("from-row").performClick()
        compose.onNodeWithTag("from-typed").performTextInput("someone@gmail.com")
        compose.onNodeWithTag("from-use").performClick()
        compose.onNodeWithTag("from-refusal").assertTextContains("'someone@gmail.com' is not one of your addresses", substring = true)
        assertEquals("ann@example.com", from())
    }

    @Test fun sixteenHundredAddressesAreSearched() {
        val from = host("ann@example.com")
        compose.onNodeWithTag("from-row").performClick()
        compose.onNodeWithTag("from-search").performTextInput("a1234@")
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithTag("from-choice").fetchSemanticsNodes().size)
        compose.onNodeWithText("a1234@example.net").performClick()
        compose.waitForIdle()
        assertEquals("a1234@example.net", from())
    }
}
