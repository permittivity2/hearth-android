package hearth.android.feature.mail

import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.MailMessage
import hearth.android.core.api.Suite
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.13.0: HTML mail the way Roundcube shows it -- remote content blocked until allowed, placeholders, the policy, links. */
class Mail013Test {
    private val amazon: String = javaClass.classLoader!!.getResource("amazon-shipped.html")!!.readText()

    /** Every address in the page that is not an anchor's href or area's (links are tapped, never fetched). */
    private fun fetchable(html: String): List<String> {
        val noLinks = Regex("<(a|area)\\b[^>]*>", RegexOption.IGNORE_CASE).replace(html) { "<${it.groupValues[1]}>" }
        return Regex("(https?:)?//[A-Za-z0-9.-]+\\.[A-Za-z]{2,}[^\\s\"')>]*", RegexOption.IGNORE_CASE).findAll(noLinks).map { it.value }
            .filter { !it.contains("hearth-mail.invalid") && !it.startsWith("http://www.w3.org") && !it.contains("schemas-microsoft-com") }.toList()
    }

    @Test fun `the Amazon shipping mail leaves nothing fetchable until allowed`() {
        val p = HtmlMail.prepare(amazon)
        assertTrue(p.blocked)
        assertEquals("nothing remote may stay: ${fetchable(p.html).take(5)}", emptyList<String>(), fetchable(p.html))
        assertFalse(p.html.contains("m.media-amazon.com"))
        // its 13 images: 2 tracking pixels 1x1 + 2 hidden dark-mode variants dropped, 9 placeholders
        assertEquals(4, p.pixels); assertEquals(9, p.remote.images)
        assertEquals(9, Regex("class=\"hearth-blocked\"").findAll(p.html).count())
        assertEquals("the remote web fonts", 10, p.remote.fonts)
        assertFalse(Regex("@font-face", RegexOption.IGNORE_CASE).containsMatchIn(p.html))
        // the mail's own dark mode is off (it would paint white text on the light card)
        assertFalse(Regex("prefers-color-scheme\\s*:\\s*dark", RegexOption.IGNORE_CASE).containsMatchIn(p.html))
        assertTrue(p.ownColours)
        // the links stay links (tapped, not fetched), the suite's own footer links too
        assertTrue(p.html.contains("href=\"https://www.amazon.com/gp/r.html?x=1\""))
        assertTrue(p.html.contains("https://login.mailmasker.org/block/token"))
        // a Content-Security-Policy that allows nothing remote, first in the head
        assertTrue(p.html.indexOf("Content-Security-Policy") in 0 until p.html.indexOf("<style"))
        assertTrue(p.html.contains("img-src data: ${HtmlMail.BASE};"))
    }

    @Test fun `allowed, the images and fonts come back but the pixels never do`() {
        val p = HtmlMail.prepare(amazon, HtmlMail.Options(loadImages = true))
        assertFalse(p.blocked)
        assertTrue(p.html.contains("m.media-amazon.com/images/G/01/token/T2_Shipped_Animated.gif"))
        assertTrue(p.html.contains("AmazonEmber_Rg"))
        assertFalse(p.html.contains("src=\"https://www.amazon.com/gp/r.html"))
        assertTrue(p.html.contains("img-src * data:"))
    }

    @Test fun `placeholders keep the declared size`() {
        // the hero: width="584" height="auto", style width:100%
        val hero = HtmlMail.placeholder("""<img alt="a" src="https://x.example/h.gif" style="border:0;display:block;height:auto;width:100%;" width="584" height="auto">""")
        assertTrue(hero, hero.contains("width:100%!important") && hero.contains("aspect-ratio:2/1"))
        assertTrue(hero.contains("src=\"${HtmlMail.BLOCKED_SRC}\"")); assertFalse(hero.contains("x.example"))
        // a logo with a height only
        val logo = HtmlMail.placeholder("""<img src="https://x.example/l.png" height="36" style="height:36px;border:0;display:block">""")
        assertTrue(logo, logo.contains("width:72px!important") && logo.contains("aspect-ratio:2/1"))
        // CSS beats the attributes (19 declared, 18 in the style)
        val icon = HtmlMail.placeholder("""<img src="https://x.example/i.png" width="19" height="19" style="width:18px;height:18px;display:block;">""")
        assertTrue(icon, icon.contains("width:18px!important") && icon.contains("aspect-ratio:18/18"))
        // nothing declared: a 64 px square
        assertTrue(HtmlMail.placeholder("""<img src="https://x.example/n.png">""").contains("width:64px!important"))
        // srcset goes too
        assertFalse(HtmlMail.placeholder("""<img src="https://x/a.png" srcset="https://x/a2.png 2x" width="10" height="10">""").contains("srcset"))
    }

    @Test fun `remote styles, imports, fonts, srcset, posters and backgrounds are all held back`() {
        val src = """<html><head><link rel="stylesheet" href="https://css.example/a.css"><link rel="dns-prefetch" href="//t.example"><link rel="preconnect" href="https://t2.example">
            <style>@import url("https://css.example/b.css"); @import 'https://css.example/c.css'; @font-face{font-family:F;src:url(https://f.example/f.woff2) format('woff2')}
            .bg{background:url(//img.example/bg.png) no-repeat}</style></head><body background="https://img.example/body.png">
            <table><tr><td background="https://img.example/td.png" style="background-image:url('https://img.example/s.png')">x</td></tr></table>
            <picture><source srcset="https://img.example/p.webp"><img src="cid:p1" alt="p"></picture>
            <svg><image href="https://img.example/svg.png"/></svg><input type="image" src="https://img.example/btn.png">
            <video poster="https://img.example/poster.png"><source src="https://v.example/v.mp4"></video>
            <img src="//img.example/proto.png" width="50" height="20"><a href="https://shop.example/?utm_source=x">shop</a></body></html>"""
        val p = HtmlMail.prepare(src)
        assertEquals(emptyList<String>(), fetchable(p.html))
        assertTrue(p.blocked); assertTrue("${p.remote}", p.remote.styles >= 3); assertEquals(1, p.remote.fonts); assertEquals(1, p.remote.images)
        assertTrue(p.html, p.html.contains("https://shop.example/?utm_source=x"))
        val allowed = HtmlMail.prepare(src, HtmlMail.Options(loadImages = true))
        assertTrue(allowed.html, allowed.html.contains("https://css.example/a.css")); assertFalse(allowed.html.contains("rel=\"dns-prefetch")); assertFalse(allowed.html.contains("t2.example"))
        assertFalse(allowed.html.contains("v.example")) // video is never shown
    }

    @Test fun `a mail with only a tracking pixel shows no banner`() {
        val p = HtmlMail.prepare("""<p>Hi</p><img src="https://t.example/o.gif" width="1" height="1">""")
        assertFalse(p.blocked); assertEquals(1, p.pixels); assertEquals(0, p.remoteImages)
        assertFalse(HtmlMail.prepare("<p>plain</p>").blocked)
    }

    @Test fun `the request filter lets nothing out before Allow`() {
        assertEquals(HtmlMail.Intercept.EMPTY, HtmlMail.intercept("https://m.media-amazon.com/x.WOFF", false, false))
        assertEquals(HtmlMail.Intercept.EMPTY, HtmlMail.intercept("ftp://x.example/a", false, true))
        assertEquals(HtmlMail.Intercept.EMPTY, HtmlMail.intercept("ws://x.example/a", false, true))
        assertFalse(HtmlMail.leaves("https://x.example/a", HtmlMail.Intercept.EMPTY))
        assertTrue(HtmlMail.leaves("https://x.example/a", HtmlMail.Intercept.PASS))
        assertTrue(HtmlMail.isRemote("//x.example/a")); assertTrue(HtmlMail.isRemote(" https://x")); assertFalse(HtmlMail.isRemote(HtmlMail.CID_PREFIX + "a"))
    }

    @Test fun `the four levels decide as Roundcube's`() {
        assertFalse(RemoteContent.allowedWithoutContacts(RemotePolicy.NEVER, trusted = true))
        assertTrue(RemoteContent.allowedWithoutContacts(RemotePolicy.ALWAYS, trusted = false))
        assertTrue(RemoteContent.allowedWithoutContacts(RemotePolicy.TRUSTED, trusted = true))
        assertFalse(RemoteContent.allowedWithoutContacts(RemotePolicy.TRUSTED, trusted = false))
        assertTrue(RemoteContent.allowedWithoutContacts(RemotePolicy.CONTACTS, trusted = true))
        assertTrue(RemoteContent.asksContacts(RemotePolicy.CONTACTS, trusted = false))
        assertFalse(RemoteContent.asksContacts(RemotePolicy.TRUSTED, trusted = false))
        assertEquals(RemotePolicy.TRUSTED, RemotePolicy.DEFAULT); assertEquals(RemotePolicy.TRUSTED, RemotePolicy.of("bogus"))
        assertTrue(RemoteContent.matches("Ann@Example.com", listOf("x@y", "ann@example.com ")))
        val prefs = InMemoryMailPrefs()
        assertEquals(RemotePolicy.TRUSTED, prefs.remotePolicy()); assertEquals(ShowAs.HTML, prefs.showAs())
        prefs.allowImages("Shipment-Tracking@amazon.example"); assertEquals(listOf("shipment-tracking@amazon.example"), prefs.trustedSenders())
        prefs.forgetImages("shipment-tracking@amazon.example"); assertTrue(prefs.trustedSenders().isEmpty())
    }

    @Test fun `the contacts are asked once per address`() = runBlocking {
        var asked = 0
        val repo = MailRepository(HearthClient(Suite("example.test", okhttp3.HttpUrl.Builder().scheme("https").host("api.example.test").build(),
            okhttp3.HttpUrl.Builder().scheme("https").host("login.example.test").build(), okhttp3.HttpUrl.Builder().scheme("https").host("account.example.test").build()), FixedToken("t"), userAgent = "t"),
            { hearth.android.core.api.AbilityIndex.EMPTY }, contactLookup = { a -> asked++; a == "ann@example.com" })
        assertTrue(repo.isContact("Ann@example.com")); assertTrue(repo.isContact("ann@example.com")); assertEquals(1, asked)
        assertFalse(repo.isContact("bob@example.com")); assertEquals(2, asked)
    }

    @Test fun `outside links show their host and lose their tracking`() {
        val c = LinkCheck.check("https://shop.example/item/1?id=7&utm_source=mail&utm_medium=email&fbclid=abc&gclid=x&mc_eid=9&color=red#top")
        assertEquals("shop.example", c.host)
        assertEquals("https://shop.example/item/1?id=7&color=red#top", c.cleaned)
        assertEquals(listOf("utm_source", "utm_medium", "fbclid", "gclid", "mc_eid"), c.removed)
        assertEquals("https://a.example/x", LinkCheck.check("https://a.example/x?utm_campaign=z").cleaned)
        val none = LinkCheck.check("https://www.amazon.com/gp/r.html?x=1")
        assertEquals("www.amazon.com", none.host); assertTrue(none.removed.isEmpty()); assertEquals(none.original, none.cleaned)
        assertFalse(LinkCheck.check("http://plain.example/").secure)
    }

    @Test fun `the Headers view lists what mail-read answers`() {
        val m = MailMessage(uid = 1, from = "Amazon.com <shipment-tracking@amazon.example>", to = "app-m1@mailmasker.dev", subject = "Shipped", date = "2026-12-29T17:08:00Z", messageId = "<a@b>", replyTo = "r@x")
        val lines = MailHeaders.lines(m).toMap()
        assertEquals("<a@b>", lines["Message-ID"]); assertEquals("r@x", lines["Reply-To"]); assertFalse("Cc" in lines)
    }
}
