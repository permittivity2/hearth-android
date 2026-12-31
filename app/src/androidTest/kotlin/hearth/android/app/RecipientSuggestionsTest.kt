package hearth.android.app

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import hearth.android.core.api.Ability
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.Suite
import hearth.android.core.api.apiCall
import hearth.android.core.ui.HearthTheme
import hearth.android.feature.mail.ApiRecipientSource
import hearth.android.feature.mail.ComposeScreen
import hearth.android.feature.mail.ComposeSeed
import hearth.android.feature.mail.DeviceRecipientSource
import hearth.android.feature.mail.FromRules
import hearth.android.feature.mail.IdentityBook
import hearth.android.feature.mail.InMemoryMailCache
import hearth.android.feature.mail.MailLive
import hearth.android.feature.mail.MailRepository
import hearth.android.feature.mail.RecipientCandidate
import hearth.android.feature.mail.RecipientOrigin
import hearth.android.feature.mail.RecipientRanking
import hearth.android.feature.mail.RecipientSuggester
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.Collections

/**
 * 0.15.0: the compose screen's recipient dropdown on a device, over a fake suite (an OkHttp interceptor answering
 * mail-recipients and mail-identities) and a fake phone source: the rows with their icons and TalkBack words, a tap and
 * the hardware keyboard accepting, the account's masked address never offered, only the typed text sent, offline.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class RecipientSuggestionsTest {
    @get:Rule val compose = createComposeRule()

    /** Every request the fake suite saw: method + path + query. */
    private val seen: MutableList<String> = Collections.synchronizedList(mutableListOf())
    @Volatile private var offline = false

    private inner class FakeSuite : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            seen += req.method + " " + req.url.encodedPath + "?" + (req.url.encodedQuery ?: "")
            if (offline) throw IOException("no network (test)")
            val q = req.url.queryParameter("q").orEmpty().lowercase()
            val (code, body) = when (req.url.encodedPath) {
                "/api/v1/mail/identities" -> 200 to """{"default":"ann@example.com","own_domain":"*@ann.example.com","total":2,
                    "items":[{"address":"ann@example.com","kind":"own","default":true},{"address":"*@ann.example.com","kind":"own-domain-pattern"}]}"""
                "/api/v1/mail/recipients" -> 200 to ("""{"items":[
                    {"name":"Annie Book","address":"annie@book.org","source":"contact","last_used":null,"contact_id":"c1","starred":true},
                    {"name":"","address":"anders@recent.org","source":"recent","last_used":"2026-12-29T10:00:00Z","contact_id":null},
                    {"name":"Shop mask","address":"shop@ann.example.com","source":"recent","last_used":"2026-12-30T10:00:00Z","contact_id":null}
                  ],"total":3,"q":"$q"}""".takeIf { q.startsWith("an") } ?: """{"items":[],"total":0,"q":"$q"}""")
                else -> 404 to """{"error": "not here"}"""
            }
            return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x").body(body.toResponseBody("application/json".toMediaType())).build()
        }
    }

    private val index = AbilityIndex(abilities = listOf(
        Ability("mail-identities", path = "/api/v1/mail/identities"),
        Ability("mail-recipients", path = "/api/v1/mail/recipients"),
        Ability("mail-send", method = "POST", path = "/api/v1/mail/send"),
    ))

    /** The phone's own contact: matched on the device, never in a request. */
    private val phone = DeviceRecipientSource { q, _ ->
        listOf(RecipientCandidate("andrea@phone-only.example", "Andrea Phone", RecipientOrigin.PHONE)).filter { RecipientRanking.matchTier(q, it) != null }
    }

    private fun show(dark: Boolean = false): MailRepository {
        val base = "https://api.example.test/".toHttpUrl()
        val client = HearthClient(Suite("example.test", base, base, base), FixedToken("t"), OkHttpClient.Builder().addInterceptor(FakeSuite()).build(), "test")
        val book = IdentityBook { apiCall { client.api.mailIdentities() } }
        val suggester = RecipientSuggester(ApiRecipientSource(client) { index }, listOf(phone),
            isOwn = { MailRepository.ownAddressFilter(FromRules.of(book.get(false), "ann@example.com")) })
        val repo = MailRepository(client, { index }, InMemoryMailCache(), MailLive(), account = { "ann@example.com" }, book = book, recipients = suggester)
        compose.setContent { HearthTheme(darkTheme = dark) { ComposeScreen(repo, ComposeSeed(), onDone = {}, onBack = {}) } }
        compose.waitForIdle()
        return repo
    }

    private fun waitForRows(n: Int) = compose.waitUntil(10_000) { compose.onAllNodesWithTag("recipient-suggestion-${n - 1}").fetchSemanticsNodes().isNotEmpty() }
    private fun field(tag: String) = compose.onNodeWithTag("recipient-$tag")

    @Test fun typingShowsMergedRankedRowsAndATapTakesOne() {
        show()
        field("to").performTextInput("an")
        waitForRows(3)
        // the starred contact first, then the recent one, the phone's last; the masked address of the account never
        compose.onNodeWithTag("recipient-count").assertTextContains("3 suggestions")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        compose.onNodeWithTag("recipient-suggestion-0").assert(hasContentDescription("Annie Book, annie@book.org, from your address book, starred"))
        compose.onNodeWithTag("recipient-suggestion-1").assert(hasContentDescription("anders@recent.org, recently written to"))
        compose.onNodeWithTag("recipient-suggestion-2").assert(hasContentDescription("Andrea Phone, andrea@phone-only.example, from this phone"))
        assertEquals(0, compose.onAllNodesWithTag("recipient-suggestion-3").fetchSemanticsNodes().size)
        compose.onNodeWithTag("recipient-origin-contact", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("recipient-origin-recent", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("recipient-origin-phone", useUnmergedTree = true).assertExists()

        compose.onNodeWithTag("recipient-suggestion-0").performClick()
        compose.waitForIdle()
        field("to").assertTextContains("Annie Book <annie@book.org>, ")
        compose.onNodeWithTag("recipient-suggestions").assertDoesNotExist()

        // only the typed text went to the suite, never a phone contact
        val asked = seen.filter { it.contains("/mail/recipients") }
        assertTrue("asked: $asked", asked.isNotEmpty() && asked.all { it.matches(Regex("GET /api/v1/mail/recipients\\?q=an?&limit=\\d+")) })
        assertTrue("a phone contact reached the suite: $seen", seen.none { it.contains("phone-only") || it.contains("andrea") })
    }

    @Test fun theHardwareKeyboardMovesAndTakesARowInCc() {
        show(dark = true)
        compose.onNodeWithTag("recipient-to").performTextInput("bob@x.org, ")
        // Cc/Bcc open from the To field's button
        compose.onNode(androidx.compose.ui.test.hasText("Cc/Bcc")).performClick()
        field("cc").performTextInput("an")
        waitForRows(3)
        field("cc").performKeyInput { pressKey(Key.DirectionDown); pressKey(Key.DirectionDown) }
        compose.onNodeWithTag("recipient-suggestion-2").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        field("cc").performKeyInput { pressKey(Key.DirectionDown) } // wraps to the first
        field("cc").performKeyInput { pressKey(Key.DirectionDown); pressKey(Key.Enter) }
        compose.waitForIdle()
        field("cc").assertTextContains("anders@recent.org, ")
        field("to").assertTextContains("bob@x.org, ")
        // Escape closes the list without taking anything
        field("cc").performTextInput("an")
        waitForRows(3)
        field("cc").performKeyInput { pressKey(Key.Escape) }
        compose.onNodeWithTag("recipient-suggestions").assertDoesNotExist()
    }

    @Test fun aPastedListStaysAsItIs() {
        show()
        field("to").performTextInput("x1@example.org, Y Two <y2@example.org>; z3@example.org")
        compose.waitForIdle()
        Thread.sleep(400); compose.waitForIdle()
        field("to").assertTextContains("x1@example.org, Y Two <y2@example.org>; z3@example.org")
        assertEquals(listOf("x1@example.org", "Y Two <y2@example.org>", "z3@example.org"),
            MailRepository.splitAddresses("x1@example.org, Y Two <y2@example.org>; z3@example.org"))
    }

    @Test fun offlineThePhoneStillAnswers() {
        offline = true
        show()
        field("to").performTextInput("andr")
        waitForRows(1)
        compose.onNodeWithTag("recipient-count").assertTextContains("1 suggestion (offline: this phone and recent mail only)")
        compose.onNodeWithTag("recipient-suggestion-0").assert(hasContentDescription("Andrea Phone, andrea@phone-only.example, from this phone"))
        field("to").performTextClearance()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("recipient-suggestions").fetchSemanticsNodes().isEmpty() }
    }
}
