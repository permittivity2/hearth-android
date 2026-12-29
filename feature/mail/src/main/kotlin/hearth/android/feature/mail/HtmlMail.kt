package hearth.android.feature.mail

import hearth.android.core.api.MailAttachment
import hearth.android.core.api.MailMessage

/**
 * An HTML mail made safe to show (0.9.0) in a WebView with JavaScript off: scripts, frames, forms' doors, event
 * handlers, `javascript:` links, meta refreshes and remote style sheets taken out; tracking pixels (1x1 or hidden
 * images) dropped; remote images left out until the person loads them; `cid:` images pointed at the app's own address
 * for the message's inline parts; a style that fits the width, and dark colours where the mail sets none of its own.
 * Plain string work, no parser: the WebView never runs a script and never fetches what the app does not hand it.
 */
object HtmlMail {
    /** The base the document is loaded under; requests to it are answered by the app (the inline parts), never the network. */
    const val BASE = "https://hearth-mail.invalid/"
    const val CID_PREFIX = BASE + "cid/"

    /** What the WebView does with one request of a mail's page (0.10.0, the fix of 0.9.0's "Webpage not available"). */
    enum class Intercept { PASS, CID, EMPTY }

    /**
     * The main document (the mail itself, loaded under [BASE] as a data: URL) is never intercepted -- 0.9.0 answered it
     * 404 as an unknown part and every HTML mail showed Chromium's error page. A `cid:` part under [CID_PREFIX] is the
     * app's; an http(s) sub-resource is an empty 200 until the images are loaded (no error status: an error on a
     * resource is harmless, but never on the page); anything else (data:, about:) passes.
     */
    fun intercept(url: String, mainFrame: Boolean, imagesOn: Boolean): Intercept = when {
        mainFrame -> Intercept.PASS
        url.startsWith(CID_PREFIX) -> Intercept.CID
        url.startsWith(BASE) -> Intercept.EMPTY
        url.startsWith("http:", ignoreCase = true) || url.startsWith("https:", ignoreCase = true) -> if (imagesOn) Intercept.PASS else Intercept.EMPTY
        else -> Intercept.PASS
    }

    data class Colours(val background: String, val text: String, val link: String, val quote: String)

    data class Prepared(
        val html: String,
        /** Remote images in the mail (left out unless [Options.loadImages]). */
        val remoteImages: Int,
        /** Tracking pixels dropped. */
        val pixels: Int,
        /** The mail sets colours of its own: shown on a light page even in dark mode. */
        val ownColours: Boolean,
        /** The Content-IDs the HTML names. */
        val cids: Set<String>,
    )

    data class Options(val loadImages: Boolean = false, val dark: Colours? = null)

    /** Which part to show: the HTML when the suite gave it, else the text (multipart/alternative: HTML first). */
    fun showsHtml(m: MailMessage): Boolean = !m.html.isNullOrBlank()

    private val opt = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    private val dropWhole = Regex("<(script|style\\b[^>]*\\bsrc|iframe|object|embed|applet|frameset|noembed|template)\\b[^>]*>.*?</\\1\\s*>", opt)
    private val dropTag = Regex("</?(script|iframe|object|embed|applet|frame|frameset|form|base|link|meta\\s+http-equiv)\\b[^>]*>", opt)
    private val handlers = Regex("\\s+on[a-z]+\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)", setOf(RegexOption.IGNORE_CASE))
    private val jsUrl = Regex("(href|src|action|background)\\s*=\\s*([\"']?)\\s*(javascript|vbscript|data:text/html)[^\"'>\\s]*\\2", setOf(RegexOption.IGNORE_CASE))
    private val img = Regex("<img\\b[^>]*>", setOf(RegexOption.IGNORE_CASE))
    private val srcAttr = Regex("\\bsrc\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s>]+))", setOf(RegexOption.IGNORE_CASE))
    private val cssUrl = Regex("url\\(\\s*(['\"]?)(https?:[^)'\"]*)\\1\\s*\\)", setOf(RegexOption.IGNORE_CASE))
    private val bgAttr = Regex("\\bbackground\\s*=\\s*([\"'])(https?:[^\"']*)\\1", setOf(RegexOption.IGNORE_CASE))
    private val cidRef = Regex("cid:([^\"'\\s)>]+)", setOf(RegexOption.IGNORE_CASE))
    private val colourMarks = Regex("(?i)(\\bbgcolor\\s*=|\\bbackground(-color)?\\s*:|(?<![-\\w])color\\s*:|<font[^>]*\\bcolor\\s*=|\\btext\\s*=\\s*[\"']?#)")

    fun prepare(source: String, options: Options = Options()): Prepared {
        var h = source
        h = dropWhole.replace(h, "")
        h = dropTag.replace(h, "")
        h = handlers.replace(h, "")
        h = jsUrl.replace(h) { m -> "${m.groupValues[1]}=\"#\"" }
        val cids = cidRef.findAll(h).map { decodeCid(it.groupValues[1]) }.toSet()
        h = cidRef.replace(h) { m -> CID_PREFIX + java.net.URLEncoder.encode(decodeCid(m.groupValues[1]), "UTF-8") }
        var pixels = 0
        var remote = 0
        h = img.replace(h) { m ->
            val tag = m.value
            if (isPixel(tag)) { pixels++; return@replace "" }
            val src = srcAttr.find(tag)?.let { s -> s.groupValues.drop(2).firstOrNull { it.isNotEmpty() } }.orEmpty()
            if (!src.startsWith(BASE) && (src.startsWith("http:", true) || src.startsWith("https:", true) || src.startsWith("//"))) {
                remote++
                if (!options.loadImages) return@replace srcAttr.replace(tag, "data-hearth-blocked=\"1\"").let { blocked(it) }
            }
            tag
        }
        remote += cssUrl.findAll(h).count { !it.groupValues[2].startsWith(BASE) } + bgAttr.findAll(h).count { !it.groupValues[2].startsWith(BASE) }
        if (!options.loadImages) {
            h = cssUrl.replace(h) { m -> if (m.groupValues[2].startsWith(BASE)) m.value else "none" }
            h = bgAttr.replace(h) { m -> if (m.groupValues[2].startsWith(BASE)) m.value else "" }
        }
        val own = colourMarks.containsMatchIn(h)
        val style = style(if (own) null else options.dark)
        val head = "<meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><style>$style</style>"
        val headTag = Regex("<head\\b[^>]*>", RegexOption.IGNORE_CASE).find(h)
        val htmlTag = Regex("<html\\b[^>]*>", RegexOption.IGNORE_CASE).find(h)
        val doc = when {
            headTag != null -> h.substring(0, headTag.range.last + 1) + head + h.substring(headTag.range.last + 1)
            htmlTag != null -> h.substring(0, htmlTag.range.last + 1) + "<head>$head</head>" + h.substring(htmlTag.range.last + 1)
            else -> "<!doctype html><html><head>$head</head><body>$h</body></html>"
        }
        return Prepared(doc, remote, pixels, own, cids)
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

    private fun blocked(tag: String): String = tag.replaceFirst(Regex("^<img", RegexOption.IGNORE_CASE), "<img class=\"hearth-blocked\"")

    private fun decodeCid(s: String): String = runCatching { java.net.URLDecoder.decode(s, "UTF-8") }.getOrDefault(s).trim('<', '>')

    fun style(dark: Colours?): String = buildString {
        append("html,body{margin:0;padding:0}body{padding:2px;font-family:sans-serif;font-size:15px;line-height:1.45;word-wrap:break-word;overflow-wrap:anywhere}")
        append("img{max-width:100%!important;height:auto!important}table{max-width:100%!important}td,th{word-break:break-word}pre{white-space:pre-wrap}")
        append("blockquote{margin:0 0 0 4px;padding-left:10px;border-left:3px solid rgba(128,128,128,.5)}")
        append("img.hearth-blocked{display:inline-block;min-width:24px;min-height:24px;border:1px dashed rgba(128,128,128,.6)}")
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
