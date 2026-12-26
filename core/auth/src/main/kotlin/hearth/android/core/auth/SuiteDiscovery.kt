package hearth.android.core.auth

import hearth.android.core.api.ApiError
import hearth.android.core.api.HearthJson
import hearth.android.core.api.Suite
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** What the app learned of a suite before signing in. */
data class DiscoveredSuite(val suite: Suite, val hearthdHint: String?, val resource: ProtectedResource, val oauth: OAuthMetadata)

/**
 * Finds the suite behind a base domain (`docs/api.md`, "Apps and AI clients"): `GET https://api.<bd>/api/v1` answers
 * 401 as JSON with `WWW-Authenticate: Bearer` (the proof it is a Hearth API), the protected-resource document names
 * the authorization server, whose metadata names the endpoints. Nothing here needs a token.
 */
class SuiteDiscovery(private val http: OkHttpClient) {

    suspend fun discover(suite: Suite): DiscoveredSuite = withContext(Dispatchers.IO) {
        val bd = suite.baseDomain
        // 1. the API answers like a Hearth API: 401 {"error": "..."} (or 200 for a public index)
        val index = fetch(suite.api("/api/v1").toString(), accept = "application/json", allow = setOf(200, 401))
            ?: throw NotAHearthSuite(bd, "api.$bd could not be reached")
        if (index.code == 401 && ApiError.parse(index.body)?.get("error") == null && !index.wwwAuthenticate.startsWith("Bearer", ignoreCase = true))
            throw NotAHearthSuite(bd, "api.$bd answered 401 without the API's words")
        val hearthd = index.body?.let { runCatching { HearthJson.decodeFromString(hearth.android.core.api.AbilityIndex.serializer(), it).hearthd }.getOrNull() }
        // 2. who the authorization server is
        val resourceDoc = fetch(suite.apiBase.resolve(".well-known/oauth-protected-resource").toString(), accept = "application/json", allow = setOf(200))
            ?: throw NotAHearthSuite(bd, "api.$bd has no oauth-protected-resource document (hearthd 0.99 or newer serves it)")
        val resource = runCatching { HearthJson.decodeFromString(ProtectedResource.serializer(), resourceDoc.body ?: "") }.getOrElse { throw NotAHearthSuite(bd, "the protected-resource document is not what RFC 9728 describes") }
        val issuer = resource.authorizationServers.firstOrNull() ?: suite.loginBase.toString().removeSuffix("/")
        // 3. the authorization server's endpoints
        val metaDoc = fetch("$issuer/.well-known/oauth-authorization-server", accept = "application/json", allow = setOf(200))
            ?: throw NotAHearthSuite(bd, "$issuer has no oauth-authorization-server document")
        val oauth = runCatching { HearthJson.decodeFromString(OAuthMetadata.serializer(), metaDoc.body ?: "") }.getOrElse { throw NotAHearthSuite(bd, "the authorization server's metadata is not what RFC 8414 describes") }
        if ("S256" !in oauth.codeChallengeMethods && oauth.codeChallengeMethods.isNotEmpty()) throw NotAHearthSuite(bd, "the login does not offer PKCE S256")
        DiscoveredSuite(suite, hearthd, resource, oauth)
    }

    private class Answer(val code: Int, val body: String?, val wwwAuthenticate: String)

    private fun fetch(url: String, accept: String, allow: Set<Int>): Answer? {
        val request = Request.Builder().url(url).header("Accept", accept).header("User-Agent", "Hearth-Android").build()
        return try {
            http.newCall(request).execute().use { r ->
                if (r.code !in allow) return null
                Answer(r.code, runCatching { r.body.string() }.getOrNull(), r.header("WWW-Authenticate") ?: "")
            }
        } catch (e: IOException) {
            null
        }
    }
}
