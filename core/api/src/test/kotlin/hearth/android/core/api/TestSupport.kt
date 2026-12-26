package hearth.android.core.api

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer

/** A Suite whose every address is the mock server. */
fun MockWebServer.suite(): Suite = Suite(baseDomain = "example.test", apiBase = url("/"), loginBase = url("/"), accountBase = url("/"))

fun json(code: Int, body: String): MockResponse = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
fun error(code: Int, sentence: String): MockResponse = json(code, """{"error": "$sentence"}""")

fun MockWebServer.client(token: String? = "tok-1"): HearthClient = HearthClient(suite(), FixedToken(token), userAgent = "test")
