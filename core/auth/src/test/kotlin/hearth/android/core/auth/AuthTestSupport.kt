package hearth.android.core.auth

import hearth.android.core.api.Suite
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer

fun MockWebServer.suite(): Suite = Suite(baseDomain = "example.test", apiBase = url("/"), loginBase = url("/"), accountBase = url("/"))
fun json(code: Int, body: String): MockResponse = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
fun MockWebServer.metadata(registration: Boolean = true): OAuthMetadata = OAuthMetadata(
    issuer = url("/").toString().removeSuffix("/"),
    authorizationEndpoint = url("/oauth/authorize").toString(),
    tokenEndpoint = url("/oauth/token").toString(),
    registrationEndpoint = if (registration) url("/oauth/register").toString() else null,
    revocationEndpoint = url("/oauth/revoke").toString(),
    codeChallengeMethods = listOf("S256"),
)
fun MockWebServer.metadataJson(): String {
    val i = url("/").toString().removeSuffix("/")
    return """{"issuer": "$i", "authorization_endpoint": "$i/oauth/authorize", "token_endpoint": "$i/oauth/token", "revocation_endpoint": "$i/oauth/revoke", "registration_endpoint": "$i/oauth/register",
        "scopes_supported": ["read", "write", "offline_access"], "response_types_supported": ["code"], "grant_types_supported": ["authorization_code", "refresh_token"],
        "token_endpoint_auth_methods_supported": ["none"], "code_challenge_methods_supported": ["S256"], "authorization_response_iss_parameter_supported": true}"""
}
val http: OkHttpClient = OkHttpClient()
fun session(server: MockWebServer, tokens: TokenSet) = StoredSession("example.test", "you@example.com", "app_1", server.metadata(), tokens, "0.106.0")
