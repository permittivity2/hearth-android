package hearth.android.feature.mail

import hearth.android.core.api.MailAttachment
import hearth.android.core.api.MailMessage

/**
 * An HTML mail made safe to show in a WebView with JavaScript off (0.9.0; 0.13.0: Roundcube's way with remote content).
 * Scripts, frames, objects, forms' doors, event handlers, `javascript:` links, `<base>`, every `<meta>` of the mail and
 * prefetch/preconnect links are taken out; tracking pixels (1x1 or hidden images) dropped. Until the person allows
 * remote content NOTHING remote is fetched: remote images become neutral placeholder boxes of their declared size (the
 * layout holds), `srcset`/`poster`/remote `href`s on non-links go, remote style sheets (`<link>`, `@import`), CSS
 * `url()`s (backgrounds, web fonts) and `background=` attributes are taken out, and a Content-Security-Policy in the
 * page's head plus the WebView's request filter ([intercept]) refuse whatever slipped past the rewriting. `cid:` images
 * point at the app's own address for the message's inline parts. The mail's own dark-mode CSS
 * (`prefers-color-scheme`) is turned off: a mail with colours of its own is shown on a light card, one without in the
 * app's colours. Plain string work, no parser: the WebView never runs a script and never fetches what the app does not
 * hand it.
 */
object HtmlMail {
    /** The base the document is loaded under; requests to it are answered by the app (the inline parts), never the network. */
    const val BASE = "https://hearth-mail.invalid/"
    const val CID_PREFIX = BASE + "cid/"
    /** A blocked image's source: a transparent pixel (never a broken-image icon); its box comes from [placeholderStyle]. */
    const val BLOCKED_SRC = "data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7"

    /** What the WebView does with one request of a mail's page (0.10.0, the fix of 0.9.0's "Webpage not available"). */
    enum class Intercept { PASS, CID, EMPTY }

    /**
     * The main document (the mail itself, loaded under [BASE] as a data: URL) is never intercepted -- 0.9.0 answered it
     * 404 as an unknown part and every HTML mail showed Chromium's error page. A `cid:` part under [CID_PREFIX] is the
     * app's; an http(s) sub-resource is an empty 200 until remote content is allowed (no error status: an error on a
     * resource is harmless, but never on the page); any other scheme that could reach the network (ftp:, ws:, ...)
     * is empty always; data:/about:/blob: pass (they never leave the phone).
     */
    fun intercept(url: String, mainFrame: Boolean, imagesOn: Boolean): Intercept = when {
        mainFrame -> Intercept.PASS
        url.startsWith(CID_PREFIX) -> Intercept.CID
        url.startsWith(BASE) -> Intercept.EMPTY
        url.startsWith("http:", ignoreCase = true) || url.startsWith("https:", ignoreCase = true) -> if (imagesOn) Intercept.PASS else Intercept.EMPTY
        url.startsWith("data:", ignoreCase = true) || url.startsWith("about:", ignoreCase = true) || url.startsWith("blob:", ignoreCase = true) -> Intercept.PASS
        else -> Intercept.EMPTY
    }

    /** Whether a request of the page would reach the network ([Intercept.PASS] on an http(s) address): what the tests count. */
    fun leaves(url: String, verdict: Intercept): Boolean = verdict == Intercept.PASS && (url.startsWith("http:", true) || url.startsWith("https:", true))

    data class Colours(val background: String, val text: String, val link: String, val quote: String)

    /** What the rewriting held back (or, with remote content allowed, what will be fetched): by kind. */
    data class Remote(val images: Int = 0, val styles: Int = 0, val fonts: Int = 0, val backgrounds: Int = 0, val other: Int = 0) {
        val total: Int get() = images + styles + fonts + backgrounds + other
    }

    data class Prepared(
        val html: String,
        /** Remote resources in the mail (images, style sheets, fonts, backgrounds, ...): held back unless [Options.loadImages]. */
        val remoteImages: Int,
        /** Tracking pixels dropped (always: they show nothing, they only tell). */
        val pixels: Int,
        /** The mail sets colours of its own: shown on a light page even in dark mode. */
        val ownColours: Boolean,
        /** The Content-IDs the HTML names. */
        val cids: Set<String>,
        /** [remoteImages] by kind. */
        val remote: Remote = Remote(),
        /** Whether remote content was blocked in this rendering: the banner shows exactly then. */
        val blocked: Boolean = false,
    )

    /** [loadImages]: remote content allowed (images, styles, fonts) -- Roundcube's "Allow". */
    data class Options(val loadImages: Boolean = false, val dark: Colours? = null)

    /** Which part to show: the HTML when the suite gave it, else the text (multipart/alternative: HTML first). */
    fun showsHtml(m: MailMessage): Boolean = !m.html.isNullOrBlank()

    private val opt = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    private val ic = setOf(RegexOption.IGNORE_CASE)
    private val dropWhole = Regex("<(script|iframe|object|embed|applet|frameset|noembed|template|video|audio)\\b[^>]*>.*?</\\1\\s*>", opt)
    private val dropTag = Regex("</?(script|iframe|object|embed|applet|frame|frameset|form|base|meta|video|audio|track|portal)\\b[^>]*>", ic)
    private val linkTag = Regex("<link\\b[^>]*>", ic)
    private val handlers = Regex("\\s+on[a-z]+\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)", ic)
    private val jsUrl = Regex("(href|src|action|background|formaction|xlink:href)\\s*=\\s*([\"']?)\\s*(javascript|vbscript|data:text/html)[^\"'>\\s]*\\2", ic)
    private val anyTag = Regex("<([a-zA-Z][a-zA-Z0-9:-]*)\\b([^>]*)>")
    private val srcAttr = Regex("\\bsrc\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s>]+))", ic)
    private val remoteAttr = Regex("\\s(srcset|poster|lowsrc|dynsrc|background|href|xlink:href|data|src|longdesc|action|cite|profile|manifest|icon|ping)\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s>]+))", ic)
    private val styleAttr = Regex("\\bstyle\\s*=\\s*(\"([^\"]*)\"|'([^']*)')", ic)
    private val styleBlock = Regex("(<style\\b[^>]*>)(.*?)(</style\\s*>)", opt)
    private val importRule = Regex("@import\\s+(url\\(\\s*)?(['\"]?)([^'\")\\s;]*)\\2\\s*\\)?[^;]*;?", ic)
    private val cssUrl = Regex("url\\(\\s*(['\"]?)([^)'\"]*)\\1\\s*\\)", ic)
    private val fontFace = Regex("@font-face\\s*\\{[^}]*\\}", ic)
    private val darkQuery = Regex("prefers-color-scheme\\s*:\\s*dark", ic)
    private val lightQuery = Regex("\\(\\s*prefers-color-scheme\\s*:\\s*light\\s*\\)", ic)
    private val cidRef = Regex("cid:([^\"'\\s)>]+)", ic)
    private val colourMarks = Regex("(?i)(\\bbgcolor\\s*=|\\bbackground(-color)?\\s*:|(?<![-\\w])color\\s*:|<font[^>]*\\bcolor\\s*=|\\btext\\s*=\\s*[\"']?#)")

    /** An address that would leave the phone: http(s) or protocol-relative (the page's base is https). */
    fun isRemote(url: String): Boolean {
        val u = url.trim().replace(Regex("[\\u0000-\\u0020]"), "")
        if (u.startsWith(BASE, true)) return false
        return u.startsWith("http:", true) || u.startsWith("https:", true) || u.startsWith("//") || u.startsWith("\\\\") ||
            Regex("^(ftp|ws|wss|gopher|file):", ic).containsMatchIn(u)
    }

    private fun attrValue(m: MatchResult): String = m.groupValues.drop(3).firstOrNull { it.isNotEmpty() }.orEmpty()

    fun prepare(source: String, options: Options = Options()): Prepared {
        val allow = options.loadImages
        var h = source
        h = dropWhole.replace(h, "")
        h = dropTag.replace(h, "")
        h = handlers.replace(h, "")
        h = jsUrl.replace(h) { m -> "${m.groupValues[1]}=\"#\"" }
        val cids = cidRef.findAll(h).map { decodeCid(it.groupValues[1]) }.toSet()
        h = cidRef.replace(h) { m -> CID_PREFIX + java.net.URLEncoder.encode(decodeCid(m.groupValues[1]), "UTF-8") }
        var images = 0; var styles = 0; var fonts = 0; var backgrounds = 0; var other = 0; var pixels = 0

        // <link>: a remote style sheet is kept only when allowed; every other kind (prefetch, preconnect, dns-prefetch, icon, ...) goes
        h = linkTag.replace(h) { m ->
            val tag = m.value
            val rel = Regex("\\brel\\s*=\\s*[\"']?([^\"'>]*)", ic).find(tag)?.groupValues?.get(1)?.lowercase().orEmpty()
            val href = Regex("\\bhref\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s>]+))", ic).find(tag)?.let { it.groupValues.drop(2).firstOrNull { v -> v.isNotEmpty() } }.orEmpty()
            if (rel.split(' ').contains("stylesheet") && isRemote(href)) { styles++; if (allow) tag else "" } else ""
        }

        // CSS, in <style> blocks and style="" attributes: @import, url() (backgrounds, fonts), the mail's own dark mode off
        fun css(text: String, inBlock: Boolean): String {
            var c = text
            c = importRule.replace(c) { m -> if (isRemote(m.groupValues[3])) { styles++; if (allow) m.value else "" } else if (m.groupValues[3].startsWith(BASE)) m.value else "" }
            c = fontFace.replace(c) { m ->
                if (cssUrl.findAll(m.value).any { isRemote(it.groupValues[2]) }) { fonts++; if (allow) m.value else "" } else m.value
            }
            c = cssUrl.replace(c) { m ->
                val u = m.groupValues[2]
                when {
                    u.startsWith("data:", true) && !u.startsWith("data:text/html", true) -> m.value
                    u.startsWith(BASE) -> m.value
                    isRemote(u) -> { backgrounds++; if (allow) m.value else "none" }
                    else -> "none" // a relative address resolves under the page's base: nothing to show
                }
            }
            if (inBlock) { c = darkQuery.replace(c, "hearth-never-dark:1"); c = lightQuery.replace(c, "(min-width:0px)") }
            return c
        }
        h = styleBlock.replace(h) { m -> m.groupValues[1] + css(m.groupValues[2], true) + m.groupValues[3] }

        // every tag: images to placeholders, remote attributes off, style attributes through css()
        h = anyTag.replace(h) { m ->
            val name = m.groupValues[1].lowercase()
            var tag = m.value
            if (name == "img") {
                if (isPixel(tag)) { pixels++; return@replace "" }
                val src = srcAttr.find(tag)?.let { s -> s.groupValues.drop(2).firstOrNull { it.isNotEmpty() } }.orEmpty()
                val hasRemoteSet = Regex("\\bsrcset\\s*=\\s*[\"']?[^\"'>]*(https?:|//)", ic).containsMatchIn(tag)
                if (isRemote(src) || hasRemoteSet) {
                    images++
                    if (!allow) return@replace placeholder(tag)
                }
            }
            tag = styleAttr.replace(tag) { s ->
                val q = s.groupValues[1].take(1)
                val v = s.groupValues[2].ifEmpty { s.groupValues[3] }
                "style=$q${css(v, false).replace(q, "")}$q"
            }
            if (name == "a" || name == "area") return@replace tag
            if ((name == "img" || name == "link") && allow) return@replace tag
            remoteAttr.replace(tag) { a ->
                val attr = a.groupValues[1].lowercase()
                val v = attrValue(a)
                val remote = if (attr == "srcset") Regex("(https?:|//)", ic).containsMatchIn(v) else isRemote(v)
                if (!remote) a.value
                else {
                    if (attr == "background") backgrounds++ else if (name != "img") other++
                    if (allow && (attr == "background" || attr == "srcset" || attr == "src" || attr == "poster")) a.value else ""
                }
            }
        }
        val own = colourMarks.containsMatchIn(h)
        val remote = Remote(images, styles, fonts, backgrounds, other)
        val style = style(if (own) null else options.dark)
        val csp = if (allow) "default-src 'none'; img-src * data: blob:; style-src * 'unsafe-inline'; font-src * data:; media-src 'none'; frame-src 'none'; form-action 'none'"
                  else "default-src 'none'; img-src data: $BASE; style-src 'unsafe-inline' $BASE; font-src data:; media-src 'none'; frame-src 'none'; form-action 'none'"
        val head = "<meta http-equiv=\"Content-Security-Policy\" content=\"$csp\"><meta http-equiv=\"x-dns-prefetch-control\" content=\"off\">" +
            "<meta name=\"referrer\" content=\"no-referrer\"><meta name=\"color-scheme\" content=\"light\">" +
            "<meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><style>$style</style>"
        val headTag = Regex("<head\\b[^>]*>", ic).find(h)
        val htmlTag = Regex("<html\\b[^>]*>", ic).find(h)
        val doc = when {
            headTag != null && headTag.range.first < (Regex("<(style|body|link|img)\\b", ic).find(h)?.range?.first ?: Int.MAX_VALUE) ->
                h.substring(0, headTag.range.last + 1) + head + h.substring(headTag.range.last + 1)
            htmlTag != null && htmlTag.range.first < (Regex("<(style|body|link|img)\\b", ic).find(h)?.range?.first ?: Int.MAX_VALUE) ->
                h.substring(0, htmlTag.range.last + 1) + "<head>$head</head>" + h.substring(htmlTag.range.last + 1)
            else -> "<!doctype html><html><head>$head</head><body>$h</body></html>"
        }
        return Prepared(doc, remote.total, pixels, own, cids, remote, blocked = !allow && remote.total > 0)
    }

    /** A number of CSS pixels from "120", "120px" or " 120.5px"; null for "auto", "%" and the rest. */
    private fun px(v: String?): Int? = v?.trim()?.let { Regex("^(\\d+(?:\\.\\d+)?)(px)?$", ic).find(it)?.groupValues?.get(1)?.toDoubleOrNull()?.toInt() }

    /**
     * A remote image as a neutral box of the size it declared (attributes or its style), so the layout holds: the
     * source a transparent pixel, srcset gone, the class `hearth-blocked`. A width alone keeps it and takes a 2:1 box
     * (as Roundcube's placeholder), a height alone a box twice as wide, neither a 64 px square; a width in % stays.
     */
    fun placeholder(tag: String): String {
        val style = styleAttr.find(tag)?.let { it.groupValues[2].ifEmpty { it.groupValues[3] } }.orEmpty()
        fun cssDim(n: String): String? = Regex("(?<![-\\w])$n\\s*:\\s*([^;]+)", ic).find(style)?.groupValues?.get(1)?.trim()?.removeSuffix("!important")?.trim()
        fun attrDim(n: String): String? = Regex("\\s$n\\s*=\\s*[\"']?([^\"'\\s>]+)", ic).find(tag)?.groupValues?.get(1)
        val wCss = cssDim("width"); val hCss = cssDim("height")
        val wPct = wCss?.takeIf { it.endsWith("%") }
        val w = px(wCss) ?: px(attrDim("width"))
        val h = px(hCss) ?: px(attrDim("height"))
        val box = placeholderStyle(w, h, wPct)
        var t = tag
        t = srcAttr.replace(t, "src=\"$BLOCKED_SRC\"")
        if (!srcAttr.containsMatchIn(tag)) t = t.replaceFirst(Regex("^<img", ic), "<img src=\"$BLOCKED_SRC\"")
        t = Regex("\\s(srcset|sizes)\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)", ic).replace(t, "")
        t = styleAttr.replace(t, "")
        t = Regex("\\sclass\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)", ic).replace(t, "")
        return t.replaceFirst(Regex("^<img", ic), "<img class=\"hearth-blocked\" data-hearth-blocked=\"1\" style=\"$box\"")
    }

    /** The inline style of a placeholder box: its width, its proportions, never wider than the page. */
    fun placeholderStyle(w: Int?, h: Int?, widthPercent: String? = null): String {
        val (width, ratio) = when {
            widthPercent != null -> widthPercent to (if (w != null && h != null && h > 0) "$w/$h" else "2/1")
            w != null && h != null && w > 0 && h > 0 -> "${w}px" to "$w/$h"
            w != null && w > 0 -> "${w}px" to "2/1"
            h != null && h > 0 -> "${h * 2}px" to "2/1"
            else -> "64px" to "1/1"
        }
        // a small box keeps its size: max-width:100% inside a shrink-to-fit table cell lets the cell squeeze it to
        // nothing (Amazon's 72x36 logo became a 16 px square); only a wide one is held to the page's width
        val wide = widthPercent != null || (width.removeSuffix("px").toIntOrNull() ?: 0) > 320
        return "width:$width!important;${if (wide) "max-width:100%!important;" else "min-width:$width!important;"}height:auto!important;aspect-ratio:$ratio!important;display:inline-block"
    }

    /** An image of 1 or 2 pixels, or a hidden one: a tracking pixel. */
    fun isPixel(tag: String): Boolean {
        fun dim(name: String): Int? = Regex("\\b$name\\s*=\\s*[\"']?(\\d+)", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("$name\\s*:\\s*(\\d+)px", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.get(1)?.toIntOrNull()
        val w = dim("width"); val ht = dim("height")
        if ((w != null && w <= 2 && (ht == null || ht <= 2)) || (ht != null && ht <= 2 && w != null && w <= 2)) return true
        if (w == 0 || ht == 0) return true
        return Regex("display\\s*:\\s*none|visibility\\s*:\\s*hidden", RegexOption.IGNORE_CASE).containsMatchIn(tag)
    }

    private fun decodeCid(s: String): String = runCatching { java.net.URLDecoder.decode(s, "UTF-8") }.getOrDefault(s).trim('<', '>')

    /** The picture mark in a placeholder box (an inline SVG: a data: address, nothing fetched). */
    const val PLACEHOLDER_MARK = "data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24'%3E%3Cpath fill='%23a4aab0' d='M21 19V5a2 2 0 0 0-2-2H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2zM8.5 13.5l2.5 3 3.5-4.5 4.5 6H5l3.5-4.5z'/%3E%3C/svg%3E"

    fun style(dark: Colours?): String = buildString {
        append("html,body{margin:0;padding:0}body{padding:2px;font-family:sans-serif;font-size:15px;line-height:1.45;word-wrap:break-word;overflow-wrap:anywhere}")
        append("img:not(.hearth-blocked){max-width:100%!important;height:auto!important}table{max-width:100%!important}td,th{word-break:break-word}pre{white-space:pre-wrap}")
        append("blockquote{margin:0 0 0 4px;padding-left:10px;border-left:3px solid rgba(128,128,128,.5)}")
        // a blocked image: a neutral box with a small picture mark, never a broken-image icon
        append("img.hearth-blocked{box-sizing:border-box;min-width:16px;min-height:16px;background:#e4e6e8 url(\"$PLACEHOLDER_MARK\") center/18px 18px no-repeat;border:1px solid #cfd3d6;vertical-align:middle}")
        if (dark != null) append("html,body{background:${dark.background}!important;color:${dark.text}!important}a{color:${dark.link}!important}blockquote{color:${dark.quote}}")
    }

    /** The inline part an app address names (`.../cid/<id>`): its attachment by Content-ID. */
    fun partFor(url: String, attachments: List<MailAttachment>): MailAttachment? {
        if (!url.startsWith(CID_PREFIX)) return null
        val id = runCatching { java.net.URLDecoder.decode(url.removePrefix(CID_PREFIX), "UTF-8") }.getOrNull() ?: return null
        return attachments.firstOrNull { a -> a.contentId?.trim('<', '>')?.equals(id, ignoreCase = true) == true }
    }

    /**
     * Whether the suite says itself which parts are inline (hearthd 0.124.0: `inline` on every attachment, true for a
     * part marked inline, one inside multipart/related with a Content-ID, or one the HTML names by `cid:`).
     */
    fun serverMarksInline(attachments: List<MailAttachment>): Boolean = attachments.any { it.inline != null }

    /** The suite's single rule (0.12.0): a part is shown in place, never listed, when it is `inline` and has a `content_id`. */
    fun isInlinePart(a: MailAttachment): Boolean = a.inline == true && !a.contentId.isNullOrBlank()

    /**
     * Attachments the HTML shows in place: left out of the list under the message. Since hearthd 0.124.0 the suite's
     * `inline` + `content_id` say it; an older suite's answer is read by the app's own look for `cid:` in the HTML.
     */
    fun shownInline(prepared: Prepared?, attachments: List<MailAttachment>): Set<Int> = when {
        prepared == null -> emptySet()
        serverMarksInline(attachments) -> attachments.filter { isInlinePart(it) }.map { it.index }.toSet()
        else -> attachments.filter { a -> a.contentId?.trim('<', '>')?.let { id -> prepared.cids.any { it.equals(id, true) } } == true }.map { it.index }.toSet()
    }

    /**
     * The image parts drawn under the text when the message shows as text (no HTML, or the HTML could not be shown):
     * the suite's inline parts (0.124.0), or on an older suite an image without a file name (`part-N`) or marked
     * inline. They are left out of the list too ([shownUnderText]).
     */
    fun inlineImages(m: MailMessage, maxBytes: Long = 8L * 1024 * 1024, htmlShown: Boolean = showsHtml(m)): List<MailAttachment> =
        if (htmlShown) emptyList() else m.attachments.filter { a ->
            a.type?.startsWith("image/", ignoreCase = true) == true && (a.size ?: 0) <= maxBytes &&
                (if (serverMarksInline(m.attachments)) isInlinePart(a) else (a.inline == true || a.name.isNullOrBlank() || Regex("^part-\\d+$").matches(a.name.orEmpty())))
        }

    /** The inline images drawn under the text: with the suite's rule they are not listed again (an older suite's stay listed, as before). */
    fun shownUnderText(m: MailMessage, htmlShown: Boolean): Set<Int> =
        if (!serverMarksInline(m.attachments)) emptySet() else inlineImages(m, htmlShown = htmlShown).map { it.index }.toSet()
}
