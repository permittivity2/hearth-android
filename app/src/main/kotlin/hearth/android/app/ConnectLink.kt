package hearth.android.app

import hearth.android.core.api.Suite
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/** Where a connect link points: the suite, and the address when the link carried one (`docs/connect-link.md`). */
data class ConnectTarget(val baseDomain: String, val email: String?)

/**
 * The two shapes of the connect link the account page and the welcome mail carry:
 *   https://account.<bd>/app/connect?u=<email>   (an Android App Link; opens the app when installed, the page otherwise)
 *   hearth://connect?bd=<bd>&u=<email>           (the scheme fallback the in-app QR scanner reads too)
 * A QR code holds one of the two. Anything else is not a connect link. Pure JVM (java.net.URI), so the unit tests run.
 */
object ConnectLink {
    fun parse(text: String?): ConnectTarget? {
        val s = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val uri = runCatching { URI(s) }.getOrNull() ?: return null
        val query = queryOf(uri.rawQuery)
        return when (uri.scheme?.lowercase()) {
            "hearth" -> {
                if ((uri.host ?: uri.authority)?.lowercase() != "connect") return null
                val bd = query["bd"]?.trim()?.lowercase() ?: return null
                if (!Suite.looksLikeDomain(bd)) return null
                ConnectTarget(bd, query["u"]?.trim()?.takeIf { it.contains('@') })
            }
            "https", "http" -> {
                val host = uri.host?.lowercase() ?: return null
                if (uri.path?.trimEnd('/') != "/app/connect") return null
                val bd = host.removePrefix("account.").removePrefix("login.")
                if (bd == host || !Suite.looksLikeDomain(bd)) return null
                ConnectTarget(bd, query["u"]?.trim()?.takeIf { it.contains('@') })
            }
            else -> null
        }
    }

    private fun queryOf(raw: String?): Map<String, String> =
        raw?.split('&')?.filter { it.isNotEmpty() }?.associate { pair ->
            val k = pair.substringBefore('=')
            val v = pair.substringAfter('=', "")
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v.replace("+", "%2B"), "UTF-8")
        } ?: emptyMap()

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** The https link for a suite and an address, as the account page shows it. */
    fun https(baseDomain: String, email: String?): String = "https://account.$baseDomain/app/connect" + (email?.let { "?u=" + enc(it) } ?: "")

    fun scheme(baseDomain: String, email: String?): String = "hearth://connect?bd=" + enc(baseDomain) + (email?.let { "&u=" + enc(it) } ?: "")
}
