package hearth.android.feature.chat

import hearth.android.core.api.ApiError
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The relay as the engine sees it: the chat abilities of the realm's API (`/api/v1/chat/...`, docs/chat.md "API").
 * Bodies are JSON strings that go as they are (the core makes them) and answers come back as they came. Errors are
 * [ApiError] with the realm's sentence and its status (0 = no connection). [device] is this phone's chat device id,
 * sent as `X-Hearth-Device` once known. Nothing here logs: a body may carry ciphertext, never text, but it is not
 * written anywhere either.
 */
interface ChatTransport {
    var device: String?
    /** One call; [longPoll] gives it the time `chat-wait` holds a request open (25 s and a margin). */
    suspend fun call(method: String, path: String, body: String? = null, longPoll: Boolean = false): String
}

/** [ChatTransport] over the account's OkHttp client (its bearer token and the refresh on a 401 come with it). */
class HttpChatTransport(
    http: OkHttpClient,
    /** `https://api.<bd>/api/v1/chat` -- no slash at the end. */
    private val base: String,
    /** Sees every answer and refusal for the chat reset (see [ResetWatch]); the background check has none. */
    private val watch: ResetWatch? = null,
) : ChatTransport {
    @Volatile override var device: String? = null
    private val quick = http
    private val held = http.newBuilder().readTimeout(45, TimeUnit.SECONDS).callTimeout(60, TimeUnit.SECONDS).build()

    override suspend fun call(method: String, path: String, body: String?, longPoll: Boolean): String {
        val b = Request.Builder().url(base + path).header("Accept", "application/json")
        device?.let { b.header("X-Hearth-Device", it) }
        val rb = body?.toRequestBody(JSON)
        b.method(method, rb ?: if (method == "POST" || method == "PUT" || method == "PATCH") ByteArray(0).toRequestBody(JSON) else null)
        val call = (if (longPoll) held else quick).newCall(b.build())
        val res = try { call.await() } catch (e: IOException) {
            if (call.isCanceled()) throw kotlinx.coroutines.CancellationException("cancelled")
            throw ApiError(0, OFFLINE)
        }
        res.use {
            val text = it.body.string()
            if (!it.isSuccessful) {
                val err = RelayWords.refine(ApiError.from(it.code, text), it.header("Retry-After"))
                watch?.refused(err)
                throw err
            }
            watch?.answered(text)
            return text
        }
    }

    companion object {
        val JSON = "application/json".toMediaType()
        const val OFFLINE = "The realm could not be reached. Check the connection; nothing was lost."
    }
}

/** An OkHttp call as a coroutine that cancels the call when the coroutine is cancelled (a long poll given up). */
internal suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) { cont.resume(response) }
        override fun onFailure(call: Call, e: IOException) { if (!cont.isCancelled) cont.resumeWithException(e) }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}
