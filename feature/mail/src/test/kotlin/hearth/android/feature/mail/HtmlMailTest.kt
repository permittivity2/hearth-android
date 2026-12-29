package hearth.android.feature.mail

import hearth.android.core.api.MailAttachment
import hearth.android.core.api.MailMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** HTML mail made safe to show (0.9.0). */
class HtmlMailTest {
    private val dark = HtmlMail.Colours("#111111", "#eeeeee", "#88aaff", "#999999")

    @Test fun `scripts, frames, handlers and javascript links are taken out`() {
        val p = HtmlMail.prepare("""<p onclick="steal()">Hi</p><script>alert(1)</script><iframe src="https://x.example/"></iframe><a href="javascript:alert(2)">x</a><form action="https://x"><input></form><meta http-equiv="refresh" content="0;url=https://x">""")
        assertFalse(p.html.contains("<script", true)); assertFalse(p.html.contains("alert(1)"))
        assertFalse(p.html.contains("<iframe", true)); assertFalse(p.html.contains("onclick", true))
        assertFalse(p.html.contains("javascript:", true)); assertFalse(p.html.contains("<form", true)); assertFalse(p.html.contains("http-equiv", true))
        assertTrue(p.html.contains("<p>Hi</p>"))
    }

    @Test fun `remote images are left out until loaded, tracking pixels always`() {
        val src = """<img src="https://cdn.example/logo.png" width="200"><img src="https://t.example/open.gif" width="1" height="1"><div style="background-image:url('https://cdn.example/bg.png')">x</div>"""
        val held = HtmlMail.prepare(src)
        assertEquals(2, held.remoteImages); assertEquals(1, held.pixels)
        assertFalse(held.html.contains("cdn.example/logo.png")); assertFalse(held.html.contains("t.example")); assertFalse(held.html.contains("bg.png"))
        assertTrue(held.html.contains("hearth-blocked"))
        val shown = HtmlMail.prepare(src, HtmlMail.Options(loadImages = true))
        assertTrue(shown.html.contains("https://cdn.example/logo.png")); assertTrue(shown.html.contains("bg.png")); assertFalse(shown.html.contains("t.example"))
        assertTrue(HtmlMail.isPixel("""<img src="x" style="display:none">"""))
        assertFalse(HtmlMail.isPixel("""<img src="x" width="300" height="2">"""))
    }

    @Test fun `cid images point at the app's address and are found by Content-ID`() {
        val p = HtmlMail.prepare("""<html><head><title>t</title></head><body><img src="cid:logo@x.example"></body></html>""")
        assertTrue(p.html.contains(HtmlMail.CID_PREFIX + "logo%40x.example"))
        assertEquals(0, p.remoteImages); assertEquals(setOf("logo@x.example"), p.cids)
        assertTrue(p.html.indexOf("<style>") in p.html.indexOf("<head>")..p.html.indexOf("<title>"))
        val atts = listOf(MailAttachment(1, "a.pdf"), MailAttachment(2, "part-3", "image/png", contentId = "<logo@x.example>"))
        assertEquals(2, HtmlMail.partFor(HtmlMail.CID_PREFIX + "logo%40x.example", atts)?.index)
        assertNull(HtmlMail.partFor("https://elsewhere/x", atts))
        assertEquals(setOf(2), HtmlMail.shownInline(p, atts))
    }

    @Test fun `dark colours only where the mail sets none, and the page fits the width`() {
        val plain = HtmlMail.prepare("<p>Hello</p>", HtmlMail.Options(dark = dark))
        assertFalse(plain.ownColours); assertTrue(plain.html.contains("background:#111111")); assertTrue(plain.html.contains("width=device-width"))
        assertTrue(plain.html.contains("max-width:100%"))
        val coloured = HtmlMail.prepare("""<table bgcolor="#ffffff"><tr><td style="color:#333">Hi</td></tr></table>""", HtmlMail.Options(dark = dark))
        assertTrue(coloured.ownColours); assertFalse(coloured.html.contains("background:#111111"))
    }

    @Test fun `html first, else text, and inline images of a text answer are the unnamed image parts`() {
        val m = MailMessage(uid = 1, text = "t", attachments = listOf(MailAttachment(1, "part-2", "image/png", 100), MailAttachment(2, "photo.jpg", "image/jpeg", 100), MailAttachment(3, "part-4", "application/pdf", 10)))
        assertFalse(HtmlMail.showsHtml(m)); assertTrue(HtmlMail.showsHtml(m.copy(html = "<p>x</p>")))
        assertEquals(listOf(1), HtmlMail.inlineImages(m).map { it.index })
        assertEquals(emptyList<Int>(), HtmlMail.inlineImages(m.copy(html = "<p>x</p>")).map { it.index })
    }
}
