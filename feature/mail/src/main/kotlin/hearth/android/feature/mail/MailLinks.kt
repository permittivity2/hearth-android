package hearth.android.feature.mail

import hearth.android.core.api.MailMessage

/**
 * A link in a mail's text, as the app handles a tap on it (0.8.0). The suite's own footer links -- the click-to-block
 * link `https://login.<bd>/block/<token>` and "Add this to your calendar" `https://calendar.<bd>/app/m/<token>`
 * (`docs/mail.md`, `docs/calendar.md`) -- are handled in the app over the API; any other address of the CURRENT
 * account's suite (its base domain or a name under it) opens in an in-app page; everything else in the browser.
 * The base domain is the account's own, never a fixed one.
 */
sealed interface MailLink {
    val url: String
    data class Block(override val url: String, val token: String) : MailLink
    data class AddToCalendar(override val url: String, val token: String) : MailLink
    /** Another page of the suite: shown in the app, never handed to the browser. */
    data class Suite(override val url: String) : MailLink
    data class External(override val url: String) : MailLink

    companion object {
        /** Where [url] leads for an account of [baseDomain]. */
        fun classify(url: String, baseDomain: String?): MailLink {
            val u = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return External(url)
            val host = u.host?.lowercase()?.trimEnd('.') ?: return External(url)
            val scheme = u.scheme?.lowercase()
            val bd = baseDomain?.lowercase()?.trim()?.takeIf { it.isNotEmpty() } ?: return External(url)
            if (scheme != "https" && scheme != "http") return External(url)
            if (host != bd && !host.endsWith(".$bd")) return External(url)
            val path = u.rawPath.orEmpty()
            Regex("^/block/([A-Za-z0-9_-]+)/?$").find(path)?.let { if (host == "login.$bd") return Block(url, it.groupValues[1]) }
            Regex("^/app/m/([A-Za-z0-9_-]+)/?$").find(path)?.let { if (host == "calendar.$bd") return AddToCalendar(url, it.groupValues[1]) }
            return Suite(url)
        }

        /** The web addresses in a mail's text, each with its place: `https://...` up to a space or a closing bracket, trailing punctuation left out. */
        fun find(text: String): List<IntRange> {
            val out = mutableListOf<IntRange>()
            for (m in Regex("""(?i)\bhttps?://[^\s<>"'\[\]{}|\\^`]+""").findAll(text)) {
                var end = m.range.last
                while (end > m.range.first && text[end] in ".,;:!?)'\"*" ) {
                    // a closing bracket that closes one opened inside the link stays (Wikipedia's links)
                    if (text[end] == ')' && text.substring(m.range.first, end).count { it == '(' } > text.substring(m.range.first, end).count { it == ')' }) break
                    end--
                }
                out += m.range.first..end
            }
            return out
        }

        /**
         * The addresses a click-to-block link may block for this message: its recipients (To, Cc, the envelope's lines,
         * the suite's `reply_from`) that are the account's but not its own address -- the masked ones. The suite's page
         * does the same with the message's record; the app knows the message itself.
         */
        fun blockable(m: MailMessage, rules: FromRules): List<String> {
            val seen = LinkedHashSet<String>()
            for (h in listOf(m.to, m.cc, m.deliveredTo, m.originalTo, m.replyFrom)) for (e in ReplyFrom.parse(h)) {
                val a = e.address.lowercase()
                if (a != rules.own && rules.allows(a)) seen += a
            }
            return seen.toList()
        }

        /** "Add this to your calendar": the event's title from the subject without Re:/Fwd:, its notes the start of the text. */
        fun eventTitle(subject: String?): String =
            subject.orEmpty().trim().replace(Regex("^((re|fwd?|aw|wg)\\s*:\\s*)+", RegexOption.IGNORE_CASE), "").trim().ifEmpty { "Event" }

        fun eventNotes(m: MailMessage, max: Int = 600): String {
            // the text above the suite's footer (its lines start "Add this to your calendar" / the block link)
            val text = m.text.orEmpty().lines().takeWhile { l -> !l.trim().startsWith("Add this to your calendar") && !l.contains("/block/") }.joinToString("\n").trim()
            val head = listOfNotNull(m.from?.let { "From: $it" }, m.date?.let { "Date: $it" }).joinToString("\n")
            val body = if (text.length > max) text.take(max).trimEnd() + "..." else text
            return listOf(head, body).filter { it.isNotBlank() }.joinToString("\n\n")
        }
    }
}

/** Small text helpers of the message screen (0.9.0). */
object MailLinks {
    /** `mailto:ann@example.com?subject=Hi` -> "ann@example.com" (several, comma separated, stay so). */
    fun mailtoAddress(url: String): String =
        java.net.URLDecoder.decode(url.substringAfter(':').substringBefore('?').replace("+", "%2B"), "UTF-8").trim()

    fun mailtoSubject(url: String): String? =
        url.substringAfter('?', "").split('&').firstOrNull { it.startsWith("subject=", ignoreCase = true) }?.substringAfter('=')?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrNull() }

    /** The ranges of the quoted lines of a text ("> ..."), each a whole line. */
    fun quotedLines(text: String): List<IntRange> {
        val out = mutableListOf<IntRange>()
        var start = 0
        for (line in text.split('\n')) {
            if (line.trimStart().startsWith(">") && line.isNotEmpty()) out += start until start + line.length
            start += line.length + 1
        }
        return out
    }
}
