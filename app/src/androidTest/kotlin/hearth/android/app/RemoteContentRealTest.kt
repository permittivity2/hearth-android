package hearth.android.app

import android.webkit.WebResourceResponse
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.DownloadInfo
import hearth.android.core.api.Downloader
import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.Progress
import hearth.android.core.api.SavedFile
import hearth.android.core.api.Suite
import hearth.android.core.ui.HearthTheme
import hearth.android.feature.mail.ExternalLinkSheet
import hearth.android.feature.mail.HtmlMail
import hearth.android.feature.mail.HtmlMailProbe
import hearth.android.feature.mail.HtmlMailView
import hearth.android.feature.mail.InMemoryMailCache
import hearth.android.feature.mail.InMemoryMailPrefs
import hearth.android.feature.mail.LinkCheck
import hearth.android.feature.mail.MailLive
import hearth.android.feature.mail.MailRepository
import hearth.android.feature.mail.MessageScreen
import hearth.android.feature.mail.RemotePolicy
import hearth.android.feature.mail.ShowAs
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.OutputStream
import java.util.Collections

/**
 * 0.13.0, Gardner's directive: HTML mail the way Roundcube shows it. The real message screen over a fake mail server
 * answering the scrubbed copy of a real Amazon "Shipped 1 item" mail (13 images incl. two 1x1 tracking pixels, 10
 * remote web fonts, CSS url()s, its own dark-mode CSS): NOTHING may leave the WebView before Allow -- counted at the
 * request filter, where a request that would go to the network is answered by the test instead.
 */
@RunWith(AndroidJUnit4::class)
class RemoteContentRealTest {
    @get:Rule val compose = createComposeRule()
    private val amazon: String = InstrumentationRegistry.getInstrumentation().context.assets.open("amazon-shipped.html").bufferedReader().readText()
    private val seen: MutableList<Pair<String, HtmlMail.Intercept>> = Collections.synchronizedList(mutableListOf())
    private val png: ByteArray by lazy {
        val b = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(255, 153, 0)) }
        java.io.ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    @Before fun probe() {
        seen.clear()
        HtmlMailProbe.observer = { url, verdict ->
            seen += url to verdict
            // what would have gone to the network is answered here: the test never depends on (or reaches) the internet
            if (HtmlMail.leaves(url, verdict)) WebResourceResponse("image/png", null, ByteArrayInputStream(png)) else null
        }
    }
    @After fun unprobe() { HtmlMailProbe.observer = null }

    private fun remote() = seen.filter { (u, _) -> !u.startsWith("data:") && !u.startsWith(HtmlMail.BASE) }
    private fun leaving() = seen.filter { (u, v) -> HtmlMail.leaves(u, v) }

    private class FakeMail(val html: String) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            val path = req.url.encodedPath
            val (code, body) = when {
                path == "/api/v1/mail/mailboxes" -> 200 to JSONObject().put("items", JSONArray().put(JSONObject().put("name", "INBOX").put("role", "inbox").put("messages", 1).put("unseen", 0))).put("total", 1).toString()
                path == "/api/v1/mail/messages/54" -> 200 to JSONObject().put("uid", 54).put("mailbox", "INBOX").put("from", "Amazon.com <shipment-tracking@amazon.example>")
                    .put("from_address", "shipment-tracking@amazon.example").put("to", "app-m1@mailmasker.dev").put("reply_to", "no-reply@amazon.example")
                    .put("subject", "Shipped 1 item: Snacks & Sweets (scrubbed test copy)").put("date", "2026-12-29T17:08:00Z").put("message_id", "<amazon-0130@test.local>")
                    .put("flags", JSONObject().put("seen", true)).put("text", "Lorem ipsum dolor sit amet (test copy).").put("text_from", "plain")
                    .put("html", html).put("attachments", JSONArray()).toString()
                else -> 404 to """{"error": "not here"}"""
            }
            return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x").body(body.toResponseBody("application/json".toMediaType())).build()
        }
    }

    private val noDownloads = object : Downloader {
        override suspend fun save(suggestedName: String, mimeType: String?, expectedSize: Long?, fetch: suspend (into: OutputStream, progress: Progress) -> DownloadInfo): SavedFile = throw UnsupportedOperationException()
    }

    private fun show(prefs: InMemoryMailPrefs = InMemoryMailPrefs(), contacts: suspend (String) -> Boolean = { false }, dark: Boolean = false) {
        val base = "https://api.example.test/".toHttpUrl()
        val client = HearthClient(Suite("example.test", base, base, base), FixedToken("t"), OkHttpClient.Builder().addInterceptor(FakeMail(amazon)).build(), "test")
        val repo = MailRepository(client, { AbilityIndex.EMPTY }, InMemoryMailCache(), MailLive(), prefs = prefs, contactLookup = contacts)
        compose.setContent { HearthTheme(darkTheme = dark) { MessageScreen(repo, noDownloads, "INBOX", 54, onBack = {}, onReply = {}, onOpenFile = { _, _ -> }) } }
        compose.waitUntil(15_000) { runCatching { compose.onNodeWithTag("html-mail").assertExists() }.isSuccess }
    }

    /** The page has finished loading [n] times (each Allow loads it again). */
    private fun pages(atLeast: Int) = compose.waitUntil(20_000) { HtmlMailProbe.shown.get() >= atLeast }

    @Test fun theAmazonMailFetchesNothingBeforeAllowAndItsImagesAfter() {
        val before = HtmlMailProbe.shown.get()
        show()
        pages(before + 1); Thread.sleep(1500); compose.waitForIdle()
        compose.onNodeWithText("To protect your privacy remote content has been blocked.").assertExists()
        assertEquals("requests that left the WebView before Allow: ${leaving()}", 0, leaving().size)
        assertEquals("no remote address was even asked for (CSP + rewriting): ${remote().take(5)}", 0, remote().size)
        compose.onNodeWithTag("allow-remote").performClick()
        pages(before + 2)
        compose.waitUntil(15_000) { leaving().count { it.first.contains("m.media-amazon.com/images") && !it.first.endsWith(".WOFF") } >= 5 }
        compose.onNodeWithTag("remote-banner").assertDoesNotExist()
        val images = leaving().map { it.first }.filter { !it.endsWith(".WOFF") }
        android.util.Log.i("RemoteContentRealTest", "after Allow: ${images.size} images, ${leaving().count { it.first.endsWith(".WOFF") }} fonts")
        // the two 1x1 tracking pixels (www.amazon.com/gp/r.html) are never fetched, not even after Allow
        assertTrue("a tracking pixel was fetched: $images", images.none { it.contains("www.amazon.com/gp/r.html") })
    }

    @Test fun theTrackingPixelNeverLoadsWithoutAllowEvenInPlainText() {
        val before = HtmlMailProbe.shown.get()
        show()
        pages(before + 1); Thread.sleep(1000)
        compose.onNodeWithTag("header-astext").performClick()
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag("message-body").assertExists() }.isSuccess }
        compose.onNodeWithTag("remote-banner").assertDoesNotExist()
        compose.onNodeWithText("HTML").assertExists()
        assertTrue(seen.none { it.first.contains("amazon.com") })
        compose.onNodeWithTag("header-details").performClick()
        compose.onNodeWithText("no-reply@amazon.example").assertExists()
        compose.onNodeWithTag("header-headers").performClick()
        compose.onNodeWithText("Message-ID: <amazon-0130@test.local>", substring = true).assertExists()
    }

    @Test fun alwaysAllowFromTheSenderTrustsItAndLoads() {
        val prefs = InMemoryMailPrefs()
        val before = HtmlMailProbe.shown.get()
        show(prefs)
        pages(before + 1)
        compose.onNodeWithTag("allow-menu").performClick()
        compose.onNodeWithText("Always allow from shipment-tracking@amazon.example").performClick()
        compose.waitUntil(15_000) { leaving().isNotEmpty() }
        assertEquals(listOf("shipment-tracking@amazon.example"), prefs.trustedSenders())
        compose.onNodeWithTag("remote-banner").assertDoesNotExist()
    }

    @Test fun neverAsksEvenForATrustedSender() {
        val never = InMemoryMailPrefs().apply { allowImages("shipment-tracking@amazon.example"); setRemotePolicy(RemotePolicy.NEVER) }
        val before = HtmlMailProbe.shown.get()
        show(never); pages(before + 1); Thread.sleep(800)
        compose.onNodeWithTag("remote-banner").assertExists(); assertEquals(0, leaving().size)
    }

    @Test fun fromMyContactsLoadsForAContact() {
        show(InMemoryMailPrefs().apply { setRemotePolicy(RemotePolicy.CONTACTS) }, contacts = { it == "shipment-tracking@amazon.example" })
        compose.waitUntil(20_000) { leaving().isNotEmpty() }
        compose.onNodeWithTag("remote-banner").assertDoesNotExist()
    }

    @Test fun fromTrustedSendersAsksAStranger() {
        val before = HtmlMailProbe.shown.get()
        show(InMemoryMailPrefs().apply { setRemotePolicy(RemotePolicy.TRUSTED) }, contacts = { true })
        pages(before + 1); Thread.sleep(800)
        compose.onNodeWithTag("remote-banner").assertExists(); assertEquals(0, leaving().size)
    }

    @Test fun showMessagesAsPlainTextShowsTheTextAndNoWebView() {
        val base = "https://api.example.test/".toHttpUrl()
        val prefs = InMemoryMailPrefs().apply { setShowAs(ShowAs.TEXT) }
        val client = HearthClient(Suite("example.test", base, base, base), FixedToken("t"), OkHttpClient.Builder().addInterceptor(FakeMail(amazon)).build(), "test")
        val repo = MailRepository(client, { AbilityIndex.EMPTY }, InMemoryMailCache(), MailLive(), prefs = prefs)
        compose.setContent { HearthTheme { MessageScreen(repo, noDownloads, "INBOX", 54, onBack = {}, onReply = {}, onOpenFile = { _, _ -> }) } }
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithText("Lorem ipsum dolor sit amet (test copy).").assertExists() }.isSuccess }
        compose.onNodeWithTag("html-mail").assertDoesNotExist()
        assertEquals(0, seen.size)
    }

    @Test fun theLinkSheetShowsTheHostAndOpensWithoutTracking() {
        var opened: String? = null
        val c = LinkCheck.check("https://shop.example/item?id=7&utm_source=mail&fbclid=abc")
        compose.setContent { HearthTheme { ExternalLinkSheet(c, onOpen = { opened = it }, onDismiss = {}) } }
        compose.onNodeWithTag("link-host").assertExists()
        compose.onNodeWithText("shop.example").assertExists()
        compose.onNodeWithText("Tracking taken off: utm_source, fbclid").assertExists()
        compose.onNodeWithTag("link-open").performClick()
        assertEquals("https://shop.example/item?id=7", opened)
    }

    // ---- contrast: the mail's own dark-mode CSS must not paint white on the light card -------------------------------

    /** The share of near-white and of dark pixels of the mail's WebView as drawn. */
    private fun lightAndDark(html: String, dark: Boolean): Pair<Double, Double> {
        val p = HtmlMail.prepare(html, HtmlMail.Options(dark = HtmlMail.Colours("#1b1f23", "#e6e6e6", "#8ab4f8", "#9aa0a6")))
        val before = HtmlMailProbe.shown.get()
        // the WebView takes prefers-color-scheme from its context's theme (isLightTheme), as in the app (DayNight):
        // a dark platform theme here makes the mail's own dark-mode CSS live unless the app turns it off
        compose.setContent {
            val base = androidx.compose.ui.platform.LocalContext.current
            val themed = android.view.ContextThemeWrapper(base, if (dark) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalContext provides themed) {
                HearthTheme(darkTheme = dark) { Column { HtmlMailView(p, loadImages = false, onLink = {}, part = { null }, modifier = Modifier.height(600.dp)) } }
            }
        }
        compose.waitUntil(20_000) { HtmlMailProbe.shown.get() > before }
        Thread.sleep(1500); compose.waitForIdle()
        val map = compose.onNodeWithTag("html-mail").captureToImage().toPixelMap()
        var light = 0; var darkPx = 0; var all = 0
        for (y in 0 until map.height step 2) for (x in 0 until map.width step 2) {
            val c = map[x, y]; val l = 0.2126 * c.red + 0.7152 * c.green + 0.0722 * c.blue
            all++; if (l > 0.85) light++; if (l < 0.35) darkPx++
        }
        return light.toDouble() / all to darkPx.toDouble() / all
    }

    private fun amazonContrast(dark: Boolean) {
        val (light, darkPx) = lightAndDark(amazon, dark)
        android.util.Log.i("RemoteContentRealTest", "theme dark=$dark: light ${"%.3f".format(light)}, dark ${"%.4f".format(darkPx)}")
        assertTrue("dark=$dark: the card is not light ($light)", light > 0.5)
        assertTrue("dark=$dark: no dark text on it ($darkPx)", darkPx > 0.003)
    }
    @Test fun theAmazonMailKeepsDarkTextOnALightCardInTheLightTheme() = amazonContrast(dark = false)
    @Test fun theAmazonMailKeepsDarkTextOnALightCardInTheDarkTheme() = amazonContrast(dark = true)

    private fun ownDarkRule(dark: Boolean) {
        val html = """<html><head><style>@media (prefers-color-scheme: dark){ .t, .t * { color:#ffffff !important } }</style></head>
            <body style="background:#ffffff;color:#111111"><div class="t" style="color:#111111;font-size:48px;font-weight:bold">HEARTH HEARTH HEARTH<br>HEARTH HEARTH</div></body></html>"""
        val (_, darkPx) = lightAndDark(html, dark)
        assertTrue("dark=$dark: the text went white ($darkPx)", darkPx > 0.01)
    }
    @Test fun aMailsOwnDarkModeRuleDoesNotTurnItsTextWhiteInTheLightTheme() = ownDarkRule(dark = false)
    @Test fun aMailsOwnDarkModeRuleDoesNotTurnItsTextWhiteInTheDarkTheme() = ownDarkRule(dark = true)
}
