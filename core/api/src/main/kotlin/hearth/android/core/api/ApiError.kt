package hearth.android.core.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Response
import retrofit2.HttpException
import java.io.IOException

/**
 * The API's own words: every error is `{"error": "plain words"}` with the status that says what went wrong
 * (`docs/api.md`). The UI shows [message] as it is; [details] keeps the rest of the body (a stale note's `current`,
 * a sign-in's `how`).
 */
class ApiError(val status: Int, message: String, val details: JsonObject? = null) : Exception(message) {
    val isNotSignedIn: Boolean get() = status == 401
    val isForbidden: Boolean get() = status == 403
    val isNotFound: Boolean get() = status == 404
    val isConflict: Boolean get() = status == 409

    companion object {
        private val lenient = Json { ignoreUnknownKeys = true; isLenient = true }

        /** The sentence in an error body, or a plain line for a body that is not the API's. */
        fun sentence(status: Int, body: String?): String {
            val parsed = parse(body)
            val error = parsed?.get("error")?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
            if (!error.isNullOrBlank()) return error
            return when (status) {
                401 -> "not signed in"
                403 -> "not allowed"
                404 -> "not found"
                429 -> "too many requests: try again in a moment"
                502, 503, 504 -> "the suite did not answer ($status)"
                else -> "the server answered $status"
            }
        }

        fun parse(body: String?): JsonObject? {
            if (body.isNullOrBlank()) return null
            return runCatching { lenient.parseToJsonElement(body).jsonObject }.getOrNull()
        }

        fun from(status: Int, body: String?): ApiError = ApiError(status, sentence(status, body), parse(body))

        fun from(response: Response): ApiError {
            val body = runCatching { response.peekBody(64 * 1024).string() }.getOrNull()
            return from(response.code, body)
        }

        fun from(e: HttpException): ApiError {
            val body = runCatching { e.response()?.errorBody()?.string() }.getOrNull()
            return from(e.code(), body)
        }
    }
}

/** Runs one API call and turns Retrofit's exception and a dropped connection into the API's words. */
suspend fun <T> apiCall(block: suspend () -> T): T =
    try {
        block()
    } catch (e: ApiError) {
        throw e
    } catch (e: HttpException) {
        throw ApiError.from(e)
    } catch (e: IOException) {
        throw ApiError(0, e.message?.takeIf { it.isNotBlank() }?.let { "no connection: $it" } ?: "no connection")
    }

/** A readable line for any failure the UI shows: the API's sentence, or the exception's. */
fun Throwable.userMessage(): String = when (this) {
    is ApiError -> message ?: "something went wrong"
    is HttpException -> ApiError.from(this).message ?: "the server answered ${code()}"
    is IOException -> message?.let { "no connection: $it" } ?: "no connection"
    else -> message ?: toString()
}
