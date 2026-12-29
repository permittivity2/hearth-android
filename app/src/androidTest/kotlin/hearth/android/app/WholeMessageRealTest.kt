package hearth.android.app

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertTextContains
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import hearth.android.core.api.Ability
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.AbilityParam
import hearth.android.core.api.DownloadInfo
import hearth.android.core.api.Downloader
import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.Progress
import hearth.android.core.api.SavedFile
import hearth.android.core.api.Suite
import hearth.android.core.ui.HearthTheme
import hearth.android.feature.mail.ComposeSeed
import hearth.android.feature.mail.InMemoryMailCache
import hearth.android.feature.mail.InMemoryMailPrefs
import hearth.android.feature.mail.MailLive
import hearth.android.feature.mail.MailRepository
import hearth.android.feature.mail.MessageScreen
import hearth.android.feature.mail.SourceScreen
import hearth.android.feature.mail.WholeMessage
import hearth.android.feature.mail.WholeMessageFiles
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.OutputStream
import java.util.Collections

/**
 * 0.14.0, the whole message on the real screens over a fake suite: the raw Headers with Find, View source with the
 * .eml byte for byte (checked against X-Hearth-Sha256), All parts with an attached message, Forward as attachment, and
 * an older suite (no fields, no abilities) falling back.
 */
@RunWith(AndroidJUnit4::class)
class WholeMessageRealTest {
    @get:Rule val compose = createComposeRule()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** A message of ~150 KB: header lines, a text part, an attached message (part 2) with its own text. */
    private val eml: ByteArray = buildString {
        append("Return-Path: <ann@example.com>\r\nReceived: from mx.example.com\r\n\tby mail.example.test; Tue, 29 Dec 2026 10:00:00 +0000\r\n")
        append("DKIM-Signature: v=1; a=rsa-sha256; d=example.com;\r\n s=sel; b=abc\r\nFrom: Ann <ann@example.com>\r\nTo: app@example.test\r\nSubject: Fwd: report\r\n")
        append("MIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=\"b1\"\r\n\r\n--b1\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n")
        repeat(2500) { append("line $it of the report, café and more words to fill the message up\r\n") }
        append("--b1\r\nContent-Type: message/rfc822\r\n\r\nFrom: Bob <bob@example.com>\r\nSubject: =?utf-8?B?SW5uZXIgcmVwb3J0?=\r\nDate: Mon, 28 Dec 2026 09:00:00 +0000\r\n\r\ninner text\r\n--b1--\r\n")
    }.toByteArray(Charsets.UTF_8)
    private val inner = "From: Bob <bob@example.com>\r\nSubject: =?utf-8?B?SW5uZXIgcmVwb3J0?=\r\nDate: Mon, 28 Dec 2026 09:00:00 +0000\r\n\r\ninner text\r\n".toByteArray()
    private val headerBlock = "Return-Path: <ann@example.com>\nReceived: from mx.example.com\n\tby mail.example.test; Tue, 29 Dec 2026 10:00:00 +0000\nDKIM-Signature: v=1; a=rsa-sha256; d=example.com;\n s=sel; b=abc\nFrom: Ann <ann@example.com>\nTo: app@example.test\nSubject: Fwd: report\n"

    private val asked: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** [new]: a hearthd 0.126.0 suite; false: an older one (mail-read without the fields; mail-raw/part/headers 404). */
    private inner class FakeSuite(val new: Boolean, val readHasHeaders: Boolean = true) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            val path = req.url.encodedPath
            asked += req.url.encodedPath + (req.url.encodedQuery?.let { "?$it" } ?: "")
            fun json(code: Int, s: String) = Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x").body(s.toResponseBody("application/json".toMediaType())).build()
            return when {
                path == "/api/v1/mail/mailboxes" -> json(200, JSONObject().put("items", JSONArray().put(JSONObject().put("name", "INBOX").put("role", "inbox"))).put("total", 1).toString())
                path == "/api/v1/mail/messages/7" -> {
                    val m = JSONObject().put("uid", 7).put("mailbox", "INBOX").put("from", "Ann <ann@example.com>").put("from_address", "ann@example.com").put("to", "app@example.test")
                        .put("subject", "Fwd: report").put("date", "2026-12-29T10:00:00Z").put("message_id", "<r@x>").put("flags", JSONObject().put("seen", true))
                        .put("text", "line 0 of the report").put("text_from", "plain").put("html", JSONObject.NULL)
                        .put("attachments", JSONArray().put(JSONObject().put("index", 1).put("name", "report.eml").put("type", "message/rfc822").put("size", inner.size)))
                    if (new) {
                        if (readHasHeaders) m.put("headers", headerBlock)
                        m.put("headers_list", JSONArray().put(JSONObject().put("name", "Received").put("value", "from mx.example.com by mail.example.test; Tue, 29 Dec 2026 10:00:00 +0000")))
                        m.put("parts", JSONArray()
                            .put(JSONObject().put("id", "1").put("parent", JSONObject.NULL).put("type", "text/plain").put("charset", "utf-8").put("size", 150000).put("role", "text"))
                            .put(JSONObject().put("id", "2").put("parent", JSONObject.NULL).put("type", "message/rfc822").put("size", inner.size).put("role", "attachment").put("attachment", 1)))
                    }
                    json(200, m.toString())
                }
                !new -> json(404, """{"error": "not here"}""")
                path == "/api/v1/mail/messages/7/headers" -> json(200, JSONObject().put("uid", 7).put("mailbox", "INBOX").put("headers", headerBlock).toString())
                path == "/api/v1/mail/messages/7/raw" -> Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .header("Content-Disposition", "attachment; filename=\"Fwd_ report.eml\"").header("X-Hearth-Sha256", WholeMessage.sha256(eml))
                    .body(eml.toResponseBody("message/rfc822".toMediaType())).build()
                path == "/api/v1/mail/messages/7/parts/2" -> Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(inner.toResponseBody("message/rfc822".toMediaType())).build()
                else -> json(404, """{"error": "not here"}""")
            }
        }
    }

    private val index0126 = AbilityIndex(abilities = listOf(
        Ability("mailboxes", path = "/api/v1/mail/mailboxes"), Ability("mail-list", path = "/api/v1/mail/messages"), Ability("mail-read", path = "/api/v1/mail/messages/{uid}"),
        Ability("mail-raw", path = "/api/v1/mail/messages/{uid}/raw"), Ability("mail-part", path = "/api/v1/mail/messages/{uid}/parts/{id}"),
        Ability("mail-headers", path = "/api/v1/mail/messages/{uid}/headers"),
        Ability("mail-send", method = "POST", path = "/api/v1/mail/send", params = listOf(AbilityParam("file", "body"))),
    ))
    private val indexOld = AbilityIndex(abilities = index0126.abilities.filter { it.id in setOf("mailboxes", "mail-list", "mail-read") })

    private val noDownloads = object : Downloader {
        override suspend fun save(suggestedName: String, mimeType: String?, expectedSize: Long?, fetch: suspend (into: OutputStream, progress: Progress) -> DownloadInfo): SavedFile = throw UnsupportedOperationException()
    }

    private fun repo(new: Boolean, readHasHeaders: Boolean = true): MailRepository {
        val base = "https://api.example.test/".toHttpUrl()
        val client = HearthClient(Suite("example.test", base, base, base), FixedToken("t"), OkHttpClient.Builder().addInterceptor(FakeSuite(new, readHasHeaders)).build(), "test")
        return MailRepository(client, { if (new) index0126 else indexOld }, InMemoryMailCache(), MailLive(), prefs = InMemoryMailPrefs())
    }

    private fun shows(tag: String) = runCatching { compose.onNodeWithTag(tag, useUnmergedTree = true).assertExists() }.isSuccess
    private fun showsText(t: String) = compose.onAllNodes(hasText(t, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun message(repo: MailRepository, onReply: (ComposeSeed) -> Unit = {}, onSource: ((String?, String, String) -> Unit)? = null) {
        compose.setContent { HearthTheme { MessageScreen(repo, noDownloads, "INBOX", 7, onBack = {}, onReply = onReply, onOpenFile = { _, _ -> }, onSource = onSource) } }
        compose.waitUntil(10_000) { shows("message-body") }
    }

    @Test fun headersShowTheRawBlockWithFindAndDecoded() {
        message(repo(new = true))
        compose.onNodeWithTag("header-headers").performClick()
        compose.waitUntil(5_000) { showsText("by mail.example.test") }
        assertTrue(showsText("DKIM-Signature: v=1"))
        compose.onNodeWithTag("headers-text-find").performTextInput("dkim")
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag("headers-text-count").assertTextContains("1 of 1") }.isSuccess }
        compose.onNodeWithTag("headers-decoded").performClick()
        compose.waitUntil(5_000) { showsText("from mx.example.com by mail.example.test") }
        assertTrue(!shows("headers-fallback-note"))
    }

    @Test fun headersAskMailHeadersWhenMailReadLeftThemOut() {
        message(repo(new = true, readHasHeaders = false))
        compose.onNodeWithTag("header-headers").performClick()
        compose.waitUntil(5_000) { showsText("DKIM-Signature: v=1") }
        assertTrue(asked.any { it.startsWith("/api/v1/mail/messages/7/headers") })
    }

    @Test fun anOlderSuiteFallsBackToTheFieldsAndOffersNoSourceOrParts() {
        message(repo(new = false), onSource = { _, _, _ -> })
        compose.onNodeWithTag("header-headers").performClick()
        compose.waitUntil(5_000) { shows("headers-fallback-note") }
        assertTrue(showsText("Subject: Fwd: report"))
        compose.onNodeWithTag("headers-close").performClick()
        compose.onNodeWithTag("header-details").performClick()
        compose.waitUntil(3_000) { shows("header-details-box") }
        assertTrue(!shows("parts-list"))
        compose.onNode(androidx.compose.ui.test.hasContentDescription("More")).performClick()
        compose.waitForIdle()
        assertTrue(!shows("menu-view-source") && !shows("menu-forward-attachment"))
        assertTrue(asked.none { it.contains("/raw") || it.contains("/parts/") || it.contains("/headers") })
    }

    @Test fun allPartsListsTheAttachedMessageAndOpensIt() {
        var source: Triple<String?, String, String>? = null
        message(repo(new = true), onSource = { p, n, t -> source = Triple(p, n, t) })
        compose.onNodeWithTag("header-details").performClick()
        compose.waitUntil(3_000) { shows("parts-list") }
        compose.onNodeWithTag("part-2").performClick()
        compose.waitUntil(3_000) { shows("part-sheet") }
        compose.onNodeWithTag("part-view").performClick()
        compose.waitUntil(3_000) { source != null }
        assertEquals(Triple<String?, String, String>("2", "part-2.eml", "message/rfc822"), source)
    }

    @Test fun viewSourceIsTheEmlByteForByteAndShowAllWorks() {
        val r = repo(new = true)
        WholeMessageFiles.source(ctx.cacheDir, "INBOX", 7, null, "Fwd_ report.eml").parentFile?.deleteRecursively()
        compose.setContent { HearthTheme { SourceScreen(r, "INBOX", 7, null, "Fwd_ report.eml", "message/rfc822", onBack = {}) } }
        compose.waitUntil(10_000) { shows("source-meta") }
        compose.onNodeWithTag("source-meta").assertTextContains("SHA-256 matches", substring = true)
        val f = WholeMessageFiles.source(ctx.cacheDir, "INBOX", 7, null, "Fwd_ report.eml")
        assertArrayEquals(eml, f.readBytes())
        assertEquals(WholeMessage.sha256(eml), WholeMessage.sha256(f))
        assertTrue(shows("source-partial"))
        assertTrue(!showsText("inner text"))
        compose.onNodeWithTag("source-show-all").performClick()
        compose.waitUntil(5_000) { !shows("source-partial") }
        compose.onNodeWithTag("source-text-find").performTextInput("inner text")
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag("source-text-count").assertTextContains("1 of 1") }.isSuccess }
    }

    @Test fun anAttachedMessageOpensWithItsOwnSummary() {
        val r = repo(new = true)
        compose.setContent { HearthTheme { SourceScreen(r, "INBOX", 7, "2", "part-2.eml", "message/rfc822", onBack = {}) } }
        compose.waitUntil(10_000) { shows("attached-summary") }
        assertTrue(showsText("Inner report"))
        compose.waitUntil(3_000) { shows("attached-text") }
        compose.onNodeWithTag("attached-text", useUnmergedTree = true).assertTextContains("inner text", substring = true)
        compose.onNodeWithTag("attached-as-source").performClick()
        compose.waitUntil(3_000) { shows("source-text") }
        assertTrue(showsText("Bob <bob@example.com>"))
        assertArrayEquals(inner, WholeMessageFiles.source(ctx.cacheDir, "INBOX", 7, "2", "part-2.eml").readBytes())
    }

    @Test fun forwardAsAttachmentStartsAMessageWithTheEml() {
        var seed: ComposeSeed? = null
        message(repo(new = true), onReply = { seed = it })
        compose.onNode(androidx.compose.ui.test.hasContentDescription("More")).performClick()
        compose.waitUntil(3_000) { shows("menu-forward-attachment") }
        compose.onNodeWithTag("menu-forward-attachment").performClick()
        compose.waitUntil(10_000) { seed != null }
        val s = seed!!
        assertEquals("Fwd: report", s.subject)
        assertEquals(1, s.attachments.size)
        val a = s.attachments[0]
        assertEquals("message/rfc822", a.type)
        assertEquals("Fwd_ report.eml", a.name)
        assertEquals(eml.size.toLong(), a.size)
        val bytes = ctx.contentResolver.openInputStream(android.net.Uri.parse(a.uri))!!.use { it.readBytes() }
        assertArrayEquals(eml, bytes)
        assertNotNull(a.uri.takeIf { it.startsWith("content://") })
    }
}
