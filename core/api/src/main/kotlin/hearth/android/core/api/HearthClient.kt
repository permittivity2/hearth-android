package hearth.android.core.api

import okhttp3.Authenticator
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit

/**
 * The API client of one suite: OkHttp with the bearer interceptor and the refreshing authenticator, Retrofit with
 * kotlinx.serialization, and [files] for bytes. One per signed-in session; tests build one against a MockWebServer.
 */
class HearthClient(
    val suite: Suite,
    private val tokens: AccessTokenProvider,
    baseClient: OkHttpClient = defaultOkHttp(),
    val userAgent: String = "Hearth-Android",
) {
    val http: OkHttpClient = baseClient.newBuilder()
        .addInterceptor(BearerInterceptor(tokens, userAgent))
        .authenticator(RefreshingAuthenticator(tokens))
        .build()

    private val retrofit: Retrofit = Retrofit.Builder()
        .baseUrl(suite.apiBase)
        .client(http)
        .addConverterFactory(HearthJson.asConverterFactory("application/json".toMediaType()))
        .build()

    val api: HearthApi = retrofit.create(HearthApi::class.java)
    val files: HearthFiles = HearthFiles(suite, http)

    companion object {
        fun defaultOkHttp(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.MINUTES)   // a download or an upload may take a while; the API allows ten minutes
            .build()
    }
}

/** `Authorization: Bearer <token>` on every call, `Accept: application/json` where nothing else was asked. */
class BearerInterceptor(private val tokens: AccessTokenProvider, private val userAgent: String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val b = original.newBuilder().header("User-Agent", userAgent)
        if (original.header("Accept") == null) b.header("Accept", "application/json")
        if (original.header("Authorization") == null) tokens.currentAccessToken()?.let { b.header("Authorization", "Bearer $it") }
        return chain.proceed(b.build())
    }
}

/**
 * On a 401, refresh once and retry with the new token; a second 401 in the same chain gives up (the person signed
 * the app out, or the token is dead for good) and the ApiError reaches the UI.
 */
class RefreshingAuthenticator(private val tokens: AccessTokenProvider) : Authenticator {
    override fun authenticate(route: Route?, response: Response): Request? {
        if (response.priorResponse?.code == 401) return null
        val failed = response.request.header("Authorization")?.removePrefix("Bearer ")?.trim()
        val fresh = tokens.refreshAfter401(failed) ?: return null
        if (fresh == failed) return null
        return response.request.newBuilder().header("Authorization", "Bearer $fresh").build()
    }
}
