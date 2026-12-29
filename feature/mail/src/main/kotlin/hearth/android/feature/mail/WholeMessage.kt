package hearth.android.feature.mail

import hearth.android.core.api.HeaderField
import hearth.android.core.api.MailMessage
import hearth.android.core.api.MailPart
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/**
 * 0.14.0, the whole message (hearthd 0.126.0: mail-read's `headers`/`headers_list`/`parts`, mail-raw, mail-part,
 * mail-headers): the pure rules the screens use -- names, the parts list, the header text, search in text, the
 * checksum, the source preview, an attached message's summary. Nothing here talks to the suite.
 */
object WholeMessage {

    // ---- names ----

    private val unsafe = Regex("[\\\\/:*?\"<>|\\p{Cntrl}\\t]")

    /** `<subject>.eml` as the suite names it (unsafe characters out, at most 120 characters), `message.eml` without a subject. */
    fun emlName(subject: String?): String {
        val s = subject?.replace(unsafe, "_")?.replace(Regex("\\s+"), " ")?.trim()?.trim('.')?.take(120).orEmpty()
        return if (s.isEmpty()) "message.eml" else "$s.eml"
    }

    private val extensions = mapOf(
        "message/rfc822" to "eml", "message/global" to "eml", "text/plain" to "txt", "text/html" to "html", "text/calendar" to "ics",
        "text/vcard" to "vcf", "text/x-vcard" to "vcf", "text/csv" to "csv", "application/pdf" to "pdf", "image/png" to "png",
        "image/jpeg" to "jpg", "image/gif" to "gif", "image/webp" to "webp", "image/svg+xml" to "svg", "application/zip" to "zip",
        "application/json" to "json", "application/pgp-signature" to "asc", "application/pkcs7-signature" to "p7s",
        "message/delivery-status" to "txt", "text/rfc822-headers" to "txt", "application/ics" to "ics",
    )

    /** A part's file name: its own, else `part-<id>.<ext>` by its type (an attached message `.eml`). */
    fun partFileName(p: MailPart): String {
        p.filename?.replace(unsafe, "_")?.trim()?.takeIf { it.isNotEmpty() }?.let { return it.take(160) }
        val ext = extensions[p.mime] ?: "bin"
        return "part-${p.id}.$ext"
    }

    // ---- the parts list ----

    /** One row of the All parts list: the part, how deep it sits, and what the row says. */
    data class PartRow(val part: MailPart, val depth: Int, val title: String, val detail: String)

    /** The parts in section order (1, 1.1, 1.2, 1.2.1, 2), each with its depth and words; empty from an older suite. */
    fun rows(parts: List<MailPart>, formatSize: (Long?) -> String = ::bytes): List<PartRow> =
        parts.sortedWith { a, b -> compareIds(a.id, b.id) }.map { p ->
            val title = p.filename?.takeIf { it.isNotBlank() } ?: when {
                p.isContainer -> p.mime
                p.isMessage -> "Attached message"
                p.role == "text" -> "Text of the message"
                p.role == "html" -> "HTML of the message"
                else -> partFileName(p)
            }
            val detail = listOfNotNull(
                p.id, p.mime, formatSize(p.size).takeIf { it.isNotEmpty() },
                p.charset?.takeIf { it.isNotBlank() && p.mime.startsWith("text/") },
                "inline".takeIf { p.inline && p.role == "attachment" }, "alternative".takeIf { p.alternative },
            ).joinToString(" · ")
            PartRow(p, p.depth, title, detail)
        }

    /** Section ids compared number by number: 1.10 after 1.9. */
    fun compareIds(a: String, b: String): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until minOf(x.size, y.size)) if (x[i] != y[i]) return x[i].compareTo(y[i])
        return x.size.compareTo(y.size)
    }

    /** What a tap on a part does. */
    enum class PartAction { VIEW_IMAGE, VIEW_TEXT, VIEW_MESSAGE, OPEN, NONE }

    fun actionFor(p: MailPart): PartAction = when {
        p.isContainer -> PartAction.NONE
        p.isMessage -> PartAction.VIEW_MESSAGE
        p.isImage -> PartAction.VIEW_IMAGE
        p.isText || p.mime == "message/delivery-status" -> PartAction.VIEW_TEXT
        else -> PartAction.OPEN
    }

    fun bytes(n: Long?): String = when {
        n == null || n < 0 -> ""
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> "%.1f KB".format(n / 1024.0)
        else -> "%.1f MB".format(n / (1024.0 * 1024.0))
    }

    // ---- the header text ----

    /** The header block as received when the suite gives it, else null (the caller then asks mail-headers or shows the fields). */
    fun rawHeaders(m: MailMessage): String? = m.headers?.takeIf { it.isNotBlank() }

    /** The decoded lines (`headers_list`) as text, one `Name: value` a line; null when the suite gives none. */
    fun decodedHeaders(list: List<HeaderField>): String? = list.takeIf { it.isNotEmpty() }?.joinToString("\n") { "${it.name}: ${it.value}" }

    // ---- search in a text ----

    /** Where [query] occurs in [text], ignoring case; empty for a blank query. */
    fun matches(text: String, query: String): List<IntRange> {
        if (query.isBlank()) return emptyList()
        val out = mutableListOf<IntRange>()
        var i = text.indexOf(query, 0, ignoreCase = true)
        while (i >= 0) {
            out += i until i + query.length
            i = text.indexOf(query, i + query.length.coerceAtLeast(1), ignoreCase = true)
        }
        return out
    }

    // ---- the checksum ----

    /** Writes through to [out] and counts the SHA-256 of what went by. */
    class Sha256Stream(out: OutputStream) : FilterOutputStream(out) {
        private val md = MessageDigest.getInstance("SHA-256")
        var count = 0L; private set
        override fun write(b: Int) { md.update(b.toByte()); count++; out.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) { md.update(b, off, len); count += len; out.write(b, off, len) }
        fun hex(): String = md.digest().joinToString("") { "%02x".format(it) }
    }

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input -> val b = ByteArray(256 * 1024); while (true) { val n = input.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Null: nothing to compare (an older suite, a part); true/false: the bytes are what the suite says it sent. */
    fun verified(expected: String?, actual: String): Boolean? = expected?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { it == actual.lowercase() }

    // ---- the source preview ----

    /** The first [limit] bytes of [f] as text (UTF-8, anything else shown as the replacement character); whether there is more. */
    fun preview(f: File, limit: Int): Pair<String, Boolean> {
        val size = f.length()
        val n = minOf(size, limit.toLong()).toInt()
        val buf = ByteArray(n)
        f.inputStream().use { input -> var off = 0; while (off < n) { val r = input.read(buf, off, n - off); if (r < 0) break; off += r } }
        return decode(buf) to (size > n)
    }

    /** Bytes as text: UTF-8 where they are, the rest replaced; a sequence cut at the end dropped; CRLF shown as LF. */
    fun decode(bytes: ByteArray): String {
        val d = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)
        var end = bytes.size
        // a multi-byte sequence cut by the limit: drop its first bytes rather than show a replacement at the end
        var back = 0
        while (back < 3 && end - back - 1 >= 0 && (bytes[end - back - 1].toInt() and 0xC0) == 0x80) back++
        if (end - back - 1 >= 0 && (bytes[end - back - 1].toInt() and 0xC0) == 0xC0) {
            val lead = bytes[end - back - 1].toInt() and 0xFF
            val need = when { lead >= 0xF0 -> 3; lead >= 0xE0 -> 2; else -> 1 }
            if (back < need) end -= back + 1
        }
        return d.decode(ByteBuffer.wrap(bytes, 0, end)).toString().replace("\r\n", "\n")
    }

    // ---- an attached message ----

    /** The header section of a message's text (up to the first empty line). */
    fun headerSection(source: String): String {
        val t = source.replace("\r\n", "\n")
        val i = t.indexOf("\n\n")
        return if (i >= 0) t.substring(0, i) else t
    }

    /** The header lines of [section] unfolded, names as written, values decoded (RFC 2047 encoded words). */
    fun parseHeaders(section: String): List<HeaderField> {
        val out = mutableListOf<HeaderField>()
        for (line in section.replace("\r\n", "\n").split('\n')) {
            if (line.isEmpty()) break
            if ((line[0] == ' ' || line[0] == '\t') && out.isNotEmpty()) {
                val last = out.removeAt(out.size - 1)
                out += last.copy(value = last.value + " " + line.trim())
            } else {
                val c = line.indexOf(':')
                if (c > 0) out += HeaderField(line.substring(0, c).trim(), line.substring(c + 1).trim())
            }
        }
        return out.map { it.copy(value = decodeWords(it.value)) }
    }

    /** What an attached message says of itself: From, To, Cc, Subject, Date, in that order, the ones it has. */
    fun summary(source: String): List<Pair<String, String>> {
        val h = parseHeaders(headerSection(source))
        return listOf("From", "To", "Cc", "Subject", "Date").mapNotNull { k -> h.firstOrNull { it.name.equals(k, true) }?.let { k to it.value } }
    }

    private val encodedWord = Regex("=\\?([^?]+)\\?([BbQq])\\?([^?]*)\\?=")

    /** RFC 2047 encoded words decoded (`=?utf-8?B?...?=`, `=?iso-8859-1?Q?...?=`); whitespace between two words dropped. */
    fun decodeWords(value: String): String {
        if (!value.contains("=?")) return value
        val joined = value.replace(Regex("(\\?=)\\s+(=\\?)"), "$1$2")
        return encodedWord.replace(joined) { m ->
            val cs = runCatching { Charset.forName(m.groupValues[1].substringBefore('*')) }.getOrNull() ?: return@replace m.value
            val text = m.groupValues[3]
            val bytes = if (m.groupValues[2].equals("B", true)) runCatching { java.util.Base64.getMimeDecoder().decode(text) }.getOrNull() ?: return@replace m.value
            else qDecode(text)
            String(bytes, cs)
        }
    }

    private fun qDecode(s: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '_' -> { out.write(0x20); i++ }
                c == '=' && i + 2 < s.length -> {
                    val h = s.substring(i + 1, i + 3).toIntOrNull(16)
                    if (h != null) { out.write(h); i += 3 } else { out.write('='.code); i++ }
                }
                else -> { out.write(c.code and 0xFF); i++ }
            }
        }
        return out.toByteArray()
    }

    // ---- the HTML viewer's parts ----

    /** The part a `cid:` names, from `parts` (hearthd 0.126.0): for a part the attachments list does not carry. */
    fun partForCid(cid: String, parts: List<MailPart>): MailPart? {
        val id = cid.trim().removePrefix("cid:").trim('<', '>')
        if (id.isEmpty()) return null
        return parts.firstOrNull { p -> !p.isContainer && p.contentId?.trim('<', '>')?.equals(id, ignoreCase = true) == true }
    }

    /** The HTML part to read whole when mail-read cut `html` at 1 MiB (`html_truncated`); null otherwise. */
    fun fullHtmlPart(m: MailMessage): MailPart? = if (m.htmlTruncated == true) m.parts.firstOrNull { it.role == "html" } else null
}

/** Where the whole message's files live in the app: the source cache (shared from), and the forwarded .eml (kept until sent). */
object WholeMessageFiles {
    /** cacheDir/source/<mailbox>-<uid>[-p<part>]/<name>. */
    fun source(cacheDir: File, mailbox: String, uid: Long, partId: String?, name: String): File =
        File(File(File(cacheDir, "source"), AttachmentFiles.safe(mailbox) + "-" + uid + (partId?.let { "-p$it" } ?: "")), name)

    /** filesDir/forward/<stamp>-<uid>/<name>: outlives a restart while the outbox holds it. */
    fun forward(filesDir: File, mailbox: String, uid: Long, name: String, now: Long = System.currentTimeMillis()): File =
        File(File(File(filesDir, "forward"), "$now-${AttachmentFiles.safe(mailbox)}-$uid"), name)

    /** The forwarded copies older than [days] go (the outbox has long sent them or given up). */
    fun prune(filesDir: File, days: Int = 14, now: Long = System.currentTimeMillis()) {
        val dir = File(filesDir, "forward")
        dir.listFiles()?.forEach { d -> if (now - d.lastModified() > days * 86_400_000L) d.deleteRecursively() }
    }
}

/**
 * A small MIME reader for an attached message (0.14.0): the suite serves a message/rfc822 part as one part (its bytes
 * are the message), so the app reads that message itself -- its text to show, its own parts to open or save -- and
 * nothing inside an attached message stays out of reach. Bytes are handled as ISO-8859-1 text (one char per byte), so
 * every slice maps back to the exact bytes.
 */
object MiniMime {
    data class Node(
        val headers: List<HeaderField>,
        /** The media type, lower case, without parameters (text/plain when the part says none). */
        val type: String,
        val params: Map<String, String>,
        /** The body as stored (transfer encoding not yet undone). */
        val raw: ByteArray,
        val children: List<Node>,
        /** Where it sits: "1", "1.2" (the attached message's own numbering). */
        val path: String,
    ) {
        fun header(name: String): String? = headers.firstOrNull { it.name.equals(name, ignoreCase = true) }?.value
        private val disposition: Pair<String, Map<String, String>>? get() = header("Content-Disposition")?.let { parseValue(it) }
        val filename: String? get() = (disposition?.second?.get("filename") ?: params["name"])?.let { WholeMessage.decodeWords(it) }?.takeIf { it.isNotBlank() }
        val isAttachment: Boolean get() = disposition?.first == "attachment"
        val isMultipart: Boolean get() = type.startsWith("multipart/")
        val encoding: String get() = header("Content-Transfer-Encoding")?.trim()?.lowercase().orEmpty()

        /** The body with its transfer encoding undone. */
        fun decoded(): ByteArray = when (encoding) {
            "base64" -> runCatching { java.util.Base64.getMimeDecoder().decode(raw) }.getOrDefault(raw)
            "quoted-printable" -> qp(raw)
            else -> raw
        }

        /** A text part's characters in its charset (UTF-8 when it names none or one the phone lacks). */
        fun text(): String {
            val cs = params["charset"]?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
            return String(decoded(), cs).replace("\r\n", "\n")
        }

        override fun equals(other: Any?): Boolean = other is Node && other.path == path && other.type == type && other.raw.contentEquals(raw)
        override fun hashCode(): Int = path.hashCode() * 31 + raw.size
    }

    /** IMAP's numbering: the top multipart has none, its parts are 1, 2, their parts 1.1, ...; a message that is one part is 1. */
    fun parse(bytes: ByteArray, path: String = ""): Node {
        val s = String(bytes, Charsets.ISO_8859_1)
        val split = Regex("\r?\n\r?\n").find(s)
        val head = if (split != null) s.substring(0, split.range.first) else s
        val body = if (split != null) s.substring(split.range.last + 1) else ""
        val headers = WholeMessage.parseHeaders(head)
        val (type, params) = headers.firstOrNull { it.name.equals("Content-Type", true) }?.value?.let { parseValue(it) } ?: ("text/plain" to emptyMap())
        val children = if (type.startsWith("multipart/") && params["boundary"] != null) {
            splitParts(body, params["boundary"]!!).mapIndexed { i, p -> parse(p.toByteArray(Charsets.ISO_8859_1), if (path.isEmpty()) "${i + 1}" else "$path.${i + 1}") }
        } else emptyList()
        return Node(headers, type, params, body.toByteArray(Charsets.ISO_8859_1), children, path.ifEmpty { "1" })
    }

    private fun splitParts(body: String, boundary: String): List<String> {
        val delim = "--$boundary"
        val out = mutableListOf<String>()
        var at = body.indexOf(delim)
        while (at >= 0) {
            val lineEnd = body.indexOf('\n', at).let { if (it < 0) body.length else it + 1 }
            if (body.startsWith("$delim--", at)) break
            val next = body.indexOf("\n$delim", lineEnd)
            val end = if (next < 0) body.length else next
            var part = body.substring(lineEnd, end)
            if (part.endsWith("\r")) part = part.dropLast(1)
            out += part
            at = if (next < 0) -1 else next + 1
        }
        return out
    }

    /** `type/sub; a=b; c="d"` -> ("type/sub", {a: b, c: d}), names lower case. */
    fun parseValue(v: String): Pair<String, Map<String, String>> {
        val bits = mutableListOf<String>(); val cur = StringBuilder(); var quoted = false
        for (c in v) { when { c == '"' -> { quoted = !quoted; cur.append(c) }; c == ';' && !quoted -> { bits += cur.toString(); cur.clear() }; else -> cur.append(c) } }
        bits += cur.toString()
        val params = bits.drop(1).mapNotNull { b -> val i = b.indexOf('='); if (i <= 0) null else b.substring(0, i).trim().lowercase().removeSuffix("*") to b.substring(i + 1).trim().trim('"') }.toMap()
        return bits.first().trim().lowercase() to params
    }

    private fun qp(b: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(); var i = 0
        while (i < b.size) {
            val c = b[i].toInt() and 0xFF
            if (c == '='.code) {
                if (i + 1 < b.size && (b[i + 1] == '\n'.code.toByte())) { i += 2; continue }
                if (i + 2 < b.size && b[i + 1] == '\r'.code.toByte() && b[i + 2] == '\n'.code.toByte()) { i += 3; continue }
                val h = if (i + 2 < b.size) String(byteArrayOf(b[i + 1], b[i + 2]), Charsets.ISO_8859_1).toIntOrNull(16) else null
                if (h != null) { out.write(h); i += 3; continue }
            }
            out.write(c); i++
        }
        return out.toByteArray()
    }

    /** The parts that hold something (not containers), depth first; an attached message inside stays one part. */
    fun leaves(n: Node): List<Node> = if (n.isMultipart) n.children.flatMap { leaves(it) } else listOf(n)

    /** The text to show: the first text/plain that is not an attachment, else the first text/html's text with tags out. */
    fun bodyText(n: Node): Pair<Node, String>? {
        val l = leaves(n)
        l.firstOrNull { it.type == "text/plain" && !it.isAttachment }?.let { return it to it.text() }
        l.firstOrNull { it.type == "text/html" && !it.isAttachment }?.let { return it to it.text().replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), "").replace(Regex("<[^>]+>"), " ").replace(Regex("[ \\t]+"), " ").trim() }
        return null
    }

    /** A leaf's file name: its own, else part-<path>.<ext>. */
    fun fileName(n: Node): String = n.filename?.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")?.take(160)
        ?: WholeMessage.partFileName(MailPart(id = n.path, type = n.type))
}
