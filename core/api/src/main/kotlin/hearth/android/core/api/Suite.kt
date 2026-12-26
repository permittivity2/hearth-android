package hearth.android.core.api

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * One Hearth suite, named by its base domain: every address the app talks to is derived from it
 * (`docs/web.md`: the sites are `<app>.<base_domain>`). Tests substitute any URL for the derived ones.
 */
data class Suite(
    val baseDomain: String,
    /** `https://api.<bd>/` -- the API and its reference. */
    val apiBase: HttpUrl,
    /** `https://login.<bd>/` -- the OAuth 2.1 authorization server. */
    val loginBase: HttpUrl,
    /** `https://account.<bd>/` -- the account page (connected apps, the second factor, the connect link). */
    val accountBase: HttpUrl,
) {
    /** The reference's browser view: `https://api.<bd>/`. */
    val referenceUrl: String get() = apiBase.toString()

    /** An absolute URL for an ability path from the index (`/api/v1/...`). */
    fun api(path: String): HttpUrl = apiBase.resolve(path.removePrefix("/")) ?: error("not a path: $path")

    companion object {
        /** The suite behind a base domain, as typed or scanned: lower-cased, a stray scheme or path stripped. */
        fun of(baseDomain: String): Suite {
            val bd = normalizeBaseDomain(baseDomain)
            return Suite(
                baseDomain = bd,
                apiBase = "https://api.$bd/".toHttpUrl(),
                loginBase = "https://login.$bd/".toHttpUrl(),
                accountBase = "https://account.$bd/".toHttpUrl(),
            )
        }

        /** What a person types: `Example.com`, `https://example.com/`, `account.example.com` -> `example.com`. */
        fun normalizeBaseDomain(raw: String): String {
            var s = raw.trim().lowercase()
            s = s.removePrefix("https://").removePrefix("http://").substringBefore('/').substringBefore('?')
            // the hosts a person is likely to copy from the address bar; what is left must still be a domain of two labels
            for (prefix in listOf("account.", "login.", "api.", "www."))
                if (s.startsWith(prefix) && s.removePrefix(prefix).count { it == '.' } >= 1) s = s.removePrefix(prefix)
            require(looksLikeDomain(s)) { "'$raw' is not a domain name" }
            return s
        }

        fun looksLikeDomain(s: String): Boolean =
            s.isNotEmpty() && s.length <= 253 && s.contains('.') && !s.endsWith('.') &&
                s.split('.').all { label -> label.isNotEmpty() && label.length <= 63 && label.all { it.isLetterOrDigit() || it == '-' } && !label.startsWith('-') && !label.endsWith('-') }
    }
}
