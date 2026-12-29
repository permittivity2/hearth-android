package hearth.android.app

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import hearth.android.core.ui.HearthTheme
import hearth.android.feature.mail.HtmlMail
import hearth.android.feature.mail.HtmlMailView
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * 0.10.0: real HTML through the app's own path (HtmlMail.prepare, then HtmlMailView's WebView and its request filter),
 * failing on Chromium's error page -- 0.9.0 answered the page itself 404 and every HTML mail showed "Webpage not available".
 */
@RunWith(AndroidJUnit4::class)
class HtmlMailRealTest {
    @get:Rule val compose = createComposeRule()
    private var lastTitle: String? = null

    private fun show(html: String, images: Boolean = false, part: suspend (String) -> Pair<String, ByteArray>? = { null }): Pair<String?, Int> {
        val failed = AtomicReference<String?>(null)
        val height = AtomicInteger(-1)
        val title = AtomicReference<String?>(null)
        val p = HtmlMail.prepare(html, HtmlMail.Options(loadImages = images))
        compose.setContent { HearthTheme { Column { HtmlMailView(p, loadImages = images, onLink = {}, part = part, onFailed = { failed.set(it) }, onShown = { h, t -> title.set(t); height.set(h) }) } } }
        compose.waitUntil(20_000) { height.get() >= 0 || failed.get() != null }
        android.util.Log.i("HtmlMailRealTest", "failed=${failed.get()} height=${height.get()} title=${title.get()}")
        lastTitle = title.get()
        return failed.get() to height.get()
    }

    private val proxmox = """<html><head><meta http-equiv="Content-Type" content="text/html; charset=utf-8"><title>Updates</title>
        <style>table { border-collapse: collapse } td, th { border: 1px solid #ccc; padding: 4px }</style></head><body>
        <p>The following updates are available:</p>
        <table><thead><tr><th>Package</th><th>Old</th><th>New</th></tr></thead><tbody>
        <tr><td>pve-manager</td><td>9.1.1</td><td>9.1.2</td></tr><tr><td>proxmox-kernel</td><td>6.17.2</td><td>6.17.4</td></tr></tbody></table>
        <p><a href="https://proxmox2.forge.name:8006/">Open the web interface</a></p><img src="https://example.org/logo.png" width="120" height="40">
        <img src="cid:logo@proxmox" width="40" height="40"></body></html>"""

    @Test fun aProxmoxLikeTableMailRendersWithoutTheErrorPage() {
        val (failed, h) = show(proxmox)
        assertNull("the page failed: $failed", failed)
        // Chromium's error page is titled "Webpage not available"; the mail's own title is "Updates"
        assertTrue("title $lastTitle", lastTitle == "Updates")
        assertTrue("the page has no height: $h, title $lastTitle", h > 50)
    }

    @Test fun anInlineCidImageIsAnsweredAndRemoteImagesLoadWhenAsked() {
        val png = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888).let { b -> java.io.ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
        val asked = AtomicReference<String?>(null)
        val (failed, h) = show(proxmox, images = true) { url -> asked.set(url); "image/png" to png }
        assertNull(failed); assertTrue(h > 50)
        assertTrue("cid not asked: ${asked.get()}, title $lastTitle, height $h", asked.get()?.startsWith(HtmlMail.CID_PREFIX) == true)
    }

    @Test fun anHtmlOnlyMailRenders() {
        val (f1, h1) = show("<title>Only HTML</title><p>Only HTML here, with a <a href=\"mailto:a@example.com\">mailto link</a> &amp; ümlauts # 100% done</p>")
        assertNull(f1); assertTrue("h1 $h1 $lastTitle", h1 > 0); assertTrue(lastTitle == "Only HTML")
    }

    @Test fun aMegabyteOfHtmlRenders() {
        val row = "<tr><td>row</td><td>${"x".repeat(80)}</td></tr>\n"
        val big = "<title>Big</title><table>" + row.repeat(1_000_000 / row.length) + "</table>"
        val (f2, h2) = show(big)
        assertNull(f2); assertTrue("a megabyte rendered no height: $h2", h2 > 1000); assertTrue(lastTitle == "Big")
    }
}
