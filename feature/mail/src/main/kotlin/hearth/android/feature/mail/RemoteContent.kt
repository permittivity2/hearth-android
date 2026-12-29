package hearth.android.feature.mail

/**
 * When a mail's remote content (images, styles, fonts) loads by itself (0.13.0, Roundcube's "Allow remote resources"):
 * never; from my contacts (a sender in the suite's contacts, or a trusted sender); from trusted senders (the phone's
 * list, filled by "Always allow from <sender>"; empty at first, so the same as never); always. The default is
 * [TRUSTED], as Roundcube's. Anything else waits for the person's Allow.
 */
enum class RemotePolicy(val key: String, val label: String) {
    NEVER("never", "Never"),
    CONTACTS("contacts", "From my contacts"),
    TRUSTED("trusted", "From trusted senders"),
    ALWAYS("always", "Always");

    companion object {
        val DEFAULT = TRUSTED
        fun of(key: String?): RemotePolicy = entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

/** How a message is shown by default (Settings > Show messages as): its HTML, or its plain text (0.13.0). */
enum class ShowAs(val key: String, val label: String) {
    HTML("html", "HTML"), TEXT("text", "Plain text");
    companion object { fun of(key: String?): ShowAs = entries.firstOrNull { it.key == key } ?: HTML }
}

object RemoteContent {
    /** Whether the policy lets this sender's remote content load without asking, before asking the contacts. */
    fun allowedWithoutContacts(policy: RemotePolicy, trusted: Boolean): Boolean = when (policy) {
        RemotePolicy.NEVER -> false
        RemotePolicy.ALWAYS -> true
        RemotePolicy.TRUSTED, RemotePolicy.CONTACTS -> trusted
    }

    /** Whether the contacts must be asked: the policy is "from my contacts" and the sender is not trusted already. */
    fun asksContacts(policy: RemotePolicy, trusted: Boolean): Boolean = policy == RemotePolicy.CONTACTS && !trusted

    /** Whether a contact card (its emails) is the sender's. */
    fun matches(sender: String, emails: List<String>): Boolean = emails.any { it.trim().equals(sender.trim(), ignoreCase = true) }
}

/**
 * A link's real destination before it opens in the browser (0.13.0): the host shown in the confirm sheet, and the
 * address with the tracking parameters taken off (`utm_*`, `fbclid`, `gclid`, `mc_eid`, ...). The rest of the address
 * is left as written (no re-encoding), the fragment kept.
 */
object LinkCheck {
    data class Checked(val original: String, val cleaned: String, val host: String, val removed: List<String>, val secure: Boolean)

    private val exact = setOf(
        "fbclid", "gclid", "gclsrc", "dclid", "gbraid", "wbraid", "msclkid", "yclid", "twclid", "ttclid", "li_fat_id", "igshid", "igsh",
        "mc_eid", "mc_cid", "mkt_tok", "_hsenc", "_hsmi", "__hssc", "__hstc", "__hsfp", "hsctatracking", "_ga", "_gl", "_ke",
        "oly_anon_id", "oly_enc_id", "vero_id", "vero_conv", "rb_clickid", "s_cid", "wickedid", "ml_subscriber", "ml_subscriber_hash",
        "ss_source", "ss_campaign_id", "ss_campaign_name", "ss_email_id", "trk", "trkcampaign", "sc_campaign", "sc_channel",
        "sc_content", "sc_medium", "sc_outcome", "sc_geo", "sc_country", "ref_src", "epik", "irclickid",
        "srsltid", "zanpid", "_bta_tid", "_bta_c", "elqtrackid", "elqtrack", "elq", "elqcampaignid",
        "sfmc_id", "sfmc_activityid", "sfmc_journey_id",
    )
    private val prefixes = listOf("utm_", "pk_", "piwik_", "mtm_", "matomo_", "hsa_", "stm_", "_hs", "sb_referer", "ga_", "ns_", "itm_")

    fun isTracking(name: String): Boolean {
        val n = runCatching { java.net.URLDecoder.decode(name, "UTF-8") }.getOrDefault(name).lowercase()
        return n in exact || prefixes.any { n.startsWith(it) }
    }

    fun check(url: String): Checked {
        val u = url.trim()
        val host = runCatching { java.net.URI(u).host }.getOrNull()
            ?: Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://([^/?#:@]*@)?([^/?#:]+)").find(u)?.groupValues?.get(2) ?: ""
        val hashAt = u.indexOf('#')
        val beforeHash = if (hashAt >= 0) u.substring(0, hashAt) else u
        val fragment = if (hashAt >= 0) u.substring(hashAt) else ""
        val q = beforeHash.indexOf('?')
        if (q < 0) return Checked(u, u, host.lowercase(), emptyList(), u.startsWith("https:", true))
        val base = beforeHash.substring(0, q)
        val removed = mutableListOf<String>()
        val kept = beforeHash.substring(q + 1).split('&').filter { it.isNotEmpty() }.filter { p ->
            val name = p.substringBefore('=')
            if (isTracking(name)) { removed += name; false } else true
        }
        val cleaned = base + (if (kept.isEmpty()) "" else "?" + kept.joinToString("&")) + fragment
        return Checked(u, cleaned, host.lowercase(), removed, u.startsWith("https:", true))
    }
}

/** The Headers view's lines when the suite gives no header block (0.13.0): every header field mail-read answers. */
object MailHeaders {
    fun lines(m: hearth.android.core.api.MailMessage): List<Pair<String, String>> = listOfNotNull(
        m.from?.let { "From" to it }, m.to?.let { "To" to it }, m.cc?.let { "Cc" to it }, m.replyTo?.let { "Reply-To" to it },
        m.subject?.let { "Subject" to it }, m.date?.let { "Date" to it }, m.messageId?.let { "Message-ID" to it },
        m.inReplyTo?.let { "In-Reply-To" to it }, m.deliveredTo?.let { "Delivered-To" to it }, m.originalTo?.let { "X-Original-To" to it },
        m.size?.let { "Size" to "$it bytes" },
    ).filter { it.second.isNotBlank() }
}
