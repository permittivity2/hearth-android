package hearth.android.core.auth

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** RFC 8414, what `login.<bd>/.well-known/oauth-authorization-server` answers (`docs/login.md`, "Apps and AI clients"). */
@Serializable
data class OAuthMetadata(
    val issuer: String,
    @SerialName("authorization_endpoint") val authorizationEndpoint: String,
    @SerialName("token_endpoint") val tokenEndpoint: String,
    @SerialName("registration_endpoint") val registrationEndpoint: String? = null,
    @SerialName("revocation_endpoint") val revocationEndpoint: String? = null,
    @SerialName("scopes_supported") val scopesSupported: List<String> = emptyList(),
    @SerialName("code_challenge_methods_supported") val codeChallengeMethods: List<String> = emptyList(),
    @SerialName("service_documentation") val serviceDocumentation: String? = null,
)

/** RFC 9728, what `api.<bd>/.well-known/oauth-protected-resource` answers: who the authorization server is. */
@Serializable
data class ProtectedResource(
    val resource: String,
    @SerialName("authorization_servers") val authorizationServers: List<String> = emptyList(),
    @SerialName("scopes_supported") val scopesSupported: List<String> = emptyList(),
    @SerialName("resource_name") val resourceName: String? = null,
)

/** RFC 7591: what the app says of itself when it registers with a suite. */
@Serializable
data class ClientRegistrationRequest(
    @SerialName("redirect_uris") val redirectUris: List<String>,
    @SerialName("client_name") val clientName: String,
    @SerialName("software_id") val softwareId: String = "hearth-android",
    @SerialName("software_version") val softwareVersion: String? = null,
    @SerialName("client_uri") val clientUri: String? = null,
    @SerialName("token_endpoint_auth_method") val tokenEndpointAuthMethod: String = "none",
    @SerialName("grant_types") val grantTypes: List<String> = listOf("authorization_code", "refresh_token"),
    @SerialName("response_types") val responseTypes: List<String> = listOf("code"),
    val scope: String = Scopes.ASKED,
)

@Serializable
data class ClientRegistrationResponse(
    @SerialName("client_id") val clientId: String,
    @SerialName("client_name") val clientName: String? = null,
    @SerialName("redirect_uris") val redirectUris: List<String> = emptyList(),
    val scope: String? = null,
)

/** The token endpoint's answer, for the code exchange and the refresh alike. */
@Serializable
data class TokenResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("token_type") val tokenType: String = "Bearer",
    @SerialName("expires_in") val expiresIn: Long = 3600,
    @SerialName("refresh_token") val refreshToken: String? = null,
    val scope: String? = null,
    val recovered: Boolean? = null,
)

/** The RFC's error shape on the token, registration and revocation endpoints. */
@Serializable
data class OAuthErrorBody(val error: String? = null, @SerialName("error_description") val errorDescription: String? = null)

object Scopes {
    const val READ = "read"
    const val WRITE = "write"
    const val OFFLINE = "offline_access"
    /** What the app asks for: read and write as the person, and a refresh token so a phone stays signed in. */
    const val ASKED = "$READ $WRITE $OFFLINE"
}

/** The hearthd release whose login accepts a private-use redirect scheme (RFC 8252 section 7.1) for public clients. */
const val HEARTHD_WITH_APP_REDIRECTS = "0.106.0"
