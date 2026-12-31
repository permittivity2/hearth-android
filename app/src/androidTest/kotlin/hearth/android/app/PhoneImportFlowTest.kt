package hearth.android.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import hearth.android.core.api.Ability
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.Suite
import hearth.android.core.ui.HearthTheme
import hearth.android.feature.contacts.ContactsApi
import hearth.android.feature.contacts.ContactsRepository
import hearth.android.feature.contacts.InMemoryContactsStore
import hearth.android.feature.contacts.InMemoryPhoneContactsStore
import hearth.android.feature.contacts.InMemoryPhoneUploadStore
import hearth.android.feature.contacts.PhoneAccount
import hearth.android.feature.contacts.PhoneBook
import hearth.android.feature.contacts.PhoneEntry
import hearth.android.feature.contacts.PhoneImportScreen
import hearth.android.feature.contacts.PhoneUid
import hearth.android.feature.contacts.SERVER_NOTICE
import hearth.android.feature.contacts.Typed
import hearth.android.feature.contacts.phoneContact
import hearth.android.feature.mail.ComposeScreen
import hearth.android.feature.mail.ComposeSeed
import hearth.android.feature.mail.InMemoryMailCache
import hearth.android.feature.mail.MailLive
import hearth.android.feature.mail.MailRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections

/**
 * 0.16.0 on a device, over a fake suite: the phone's contacts previewed (the plain sentence that they go to the server,
 * the accounts, everything ticked, a search, untick), nothing sent before Upload, the upload with its progress, then the
 * compose screen suggesting an imported contact from the suite's mail-recipients.
 */
@RunWith(AndroidJUnit4::class)
class PhoneImportFlowTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @After fun end() = scope.cancel()

    /** The fake address book: the cards imported (by UID) with their name and email. */
    private val book: MutableMap<String, Pair<String, String>> = Collections.synchronizedMap(linkedMapOf())
    private val seen: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private inner class FakeSuite : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            val path = req.url.encodedPath
            seen += req.method + " " + path
            val body = req.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            val (code, json) = when {
                req.method == "POST" && path == "/api/v1/contacts/import" -> {
                    val text = JSONObject(body).getString("text")
                    var added = 0
                    text.split("END:VCARD").filter { "BEGIN:VCARD" in it }.forEach { c ->
                        val uid = Regex("UID:([^\\r\\n]+)").find(c)!!.groupValues[1]
                        val fn = Regex("FN:([^\\r\\n]+)").find(c)!!.groupValues[1]
                        val email = Regex("EMAIL[^:]*:([^\\r\\n]+)").find(c)?.groupValues?.get(1).orEmpty()
                        if (book.put(uid, fn to email) == null) added++
                    }
                    200 to """{"ok":true,"cards":$added,"added":$added,"existed":0,"failed":0,"book":{"slug":"contacts","name":"Contacts"}}"""
                }
                path == "/api/v1/contacts" -> 200 to """{"items":[],"total":0,"offset":0,"limit":500,"next":null}"""
                path == "/api/v1/mail/identities" -> 200 to """{"default":"ann@example.com","own_domain":"*@ann.example.com","items":[]}"""
                path == "/api/v1/mail/recipients" -> {
                    val q = req.url.queryParameter("q").orEmpty().lowercase()
                    val items = JSONArray()
                    synchronized(book) { book.forEach { (uid, v) -> if (v.first.lowercase().startsWith(q) || v.second.startsWith(q)) items.put(JSONObject().put("name", v.first).put("address", v.second).put("source", "contact").put("contact_id", uid).put("favorite", false)) } }
                    200 to JSONObject().put("items", items).put("total", items.length()).put("q", q).toString()
                }
                else -> 404 to """{"error":"not here"}"""
            }
            return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x").body(json.toResponseBody("application/json".toMediaType())).build()
        }
    }

    private val google = PhoneAccount("com.google", "ann@gmail.com", 2)
    private val samsung = PhoneAccount("com.osp.app.signin", "Samsung account", 1)
    private val phoneBook = PhoneBook(listOf(
        PhoneEntry("lk-bea", phoneContact("lk-bea", "Beatrix Phonebook", emails = listOf(Typed("beatrix@phone.example"))), setOf(google.key)),
        PhoneEntry("lk-carl", phoneContact("lk-carl", "Carl Samsung", emails = listOf(Typed("carl@phone.example"))), setOf(samsung.key)),
        PhoneEntry("lk-dora", phoneContact("lk-dora", "Dora Skip", emails = listOf(Typed("dora@phone.example"))), setOf(google.key)),
    ), listOf(google, samsung))

    @Test fun previewThenUploadThenTheImportedContactIsSuggested() {
        val base = "https://api.example.test/".toHttpUrl()
        val client = HearthClient(Suite("example.test", base, base, base), FixedToken("t"), OkHttpClient.Builder().addInterceptor(FakeSuite()).build(), "test")
        val api = ContactsApi.of(client)
        val contacts = ContactsRepository({ api }, InMemoryContactsStore(), InMemoryPhoneContactsStore(), uploads = InMemoryPhoneUploadStore())
        val index = AbilityIndex(abilities = listOf(Ability("mail-recipients", path = "/api/v1/mail/recipients"), Ability("mail-identities", path = "/api/v1/mail/identities"),
            Ability("contacts-list", path = "/api/v1/contacts"), Ability("contacts-import", method = "POST", path = "/api/v1/contacts/import")))
        val mail = MailRepository(client, { index }, InMemoryMailCache(), MailLive(), account = { "ann@example.com" })
        var stage by mutableIntStateOf(0)
        compose.setContent {
            HearthTheme {
                if (stage == 0) PhoneImportScreen(contacts, onBack = {}, startUpload = { scope.launch { contacts.runUpload() } }, reader = { phoneBook })
                else ComposeScreen(mail, ComposeSeed(), onDone = {}, onBack = {})
            }
        }
        // the preview: the sentence first, every contact ticked, the accounts listed
        compose.onNodeWithTag("server-notice").assertTextContains(SERVER_NOTICE)
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("import-row").fetchSemanticsNodes().size == 3 }
        compose.onNodeWithTag("import-count").assertTextContains("3 of 3 selected")
        compose.onNodeWithText("Google · ann@gmail.com").assertIsDisplayed()
        compose.onNodeWithText("Samsung · Samsung account").assertIsDisplayed()
        // a search narrows the list; untick Dora
        compose.onNodeWithTag("import-search").performTextInput("dora")
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("import-row").fetchSemanticsNodes().size == 1 }
        compose.onNode(hasContentDescription("Dora Skip, new, selected")).performClick()
        compose.onNodeWithTag("import-count").assertTextContains("2 of 3 selected")
        assertTrue("nothing goes to the server before Upload: $seen", seen.none { it.contains("/contacts/import") })
        compose.onNodeWithTag("import-upload").assertIsEnabled().assertTextContains("Upload 2 contacts to Hearth (2 new)")
        compose.onNodeWithTag("import-upload").performClick()
        compose.waitUntil(15_000) { runCatching { compose.onNodeWithTag("import-progress-text").assertTextContains("Uploaded 2 of 2 contacts to Hearth.") }.isSuccess }
        compose.onNodeWithTag("import-done").assertIsDisplayed()
        assertEquals(setOf(PhoneUid.of("lk-bea"), PhoneUid.of("lk-carl")), book.keys.toSet())
        assertEquals(1, seen.count { it == "POST /api/v1/contacts/import" })

        // the compose screen now suggests Beatrix from the Hearth address book
        compose.runOnIdle { stage = 1 }
        compose.waitForIdle()
        compose.onNodeWithTag("recipient-to").performTextInput("bea")
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("recipient-suggestion-0").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("recipient-suggestion-0").assert(hasContentDescription("Beatrix Phonebook, beatrix@phone.example, from your address book"))
        compose.onNodeWithTag("recipient-suggestion-0").performClick()
        compose.onNodeWithTag("recipient-to").assertTextContains("Beatrix Phonebook <beatrix@phone.example>, ")
    }

    @Test fun anAccountLeftOutAndNothingTickedMeansNothingToUpload() {
        val base = "https://api.example.test/".toHttpUrl()
        val client = HearthClient(Suite("example.test", base, base, base), FixedToken("t"), OkHttpClient.Builder().addInterceptor(FakeSuite()).build(), "test")
        val contacts = ContactsRepository({ ContactsApi.of(client) }, InMemoryContactsStore(), InMemoryPhoneContactsStore(), uploads = InMemoryPhoneUploadStore())
        compose.setContent { HearthTheme { PhoneImportScreen(contacts, onBack = {}, startUpload = { scope.launch { contacts.runUpload() } }, reader = { phoneBook }) } }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("import-row").fetchSemanticsNodes().size == 3 }
        compose.onNodeWithText("Samsung · Samsung account").performClick()
        compose.onNodeWithTag("import-count").assertTextContains("2 of 2 selected")
        compose.onNodeWithTag("import-none").performClick()
        compose.onNodeWithTag("import-upload").assertTextContains("Nothing to upload")
        compose.onNodeWithTag("import-upload").performClick()
        Thread.sleep(500)
        assertTrue(seen.none { it.contains("/contacts/import") })
    }
}
