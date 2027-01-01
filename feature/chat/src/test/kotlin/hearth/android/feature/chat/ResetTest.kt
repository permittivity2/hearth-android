package hearth.android.feature.chat

import hearth.android.core.api.ApiError
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The reset rules (hearthd 0.147.0) against a mock relay: the epoch in answers, the 409, the device-add with `setup_epoch`. */
class ResetTest {
    private val server = MockWebServer().also { it.start() }
    @After fun stop() { server.shutdown() }
    private fun api(recorded: Int?, onReset: () -> Unit) = HttpChatTransport(OkHttpClient(), server.url("/api/v1/chat").toString().trimEnd('/'), ResetWatch({ recorded }, onReset))
    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    @Test fun epochIsReadFromAnyAnswer() {
        assertEquals(3, ResetRule.epochIn("""{"devices":[],"reset_epoch":3}"""))
        assertEquals(1, ResetRule.epochIn("""{"reset_epoch": 1,"error":"x"}"""))
        assertNull(ResetRule.epochIn("""{"devices":[]}"""))
        assertNull(ResetRule.epochIn(null))
    }

    @Test fun onlyAGreaterEpochOnASetUpDeviceIsAReset() {
        assertTrue(ResetRule.behind(1, 2)); assertFalse(ResetRule.behind(2, 2)); assertFalse(ResetRule.behind(2, 1))
        assertFalse("not set up: nothing to reset", ResetRule.behind(null, 5)); assertFalse(ResetRule.behind(1, null))
    }

    @Test fun aStoreWithNoEpochIsTheOldAlphaFormat() {
        assertTrue(ResetRule.oldFormat(storeExists = true, recorded = null))
        assertFalse(ResetRule.oldFormat(storeExists = true, recorded = 1)); assertFalse(ResetRule.oldFormat(storeExists = false, recorded = null))
        assertFalse("epoch 0 = a realm without the epoch, set up strictly", ResetRule.oldFormat(storeExists = true, recorded = 0))
    }

    @Test fun aNewerEpochInAnAnswerTriggersTheReset() = runBlocking {
        var resets = 0
        server.enqueue(json(200, """{"devices":[],"reset_epoch":1}"""))
        api(1) { resets++ }.call("GET", "/devices")
        assertEquals("same epoch: quiet", 0, resets)
        server.enqueue(json(200, """{"count":3,"reset_epoch":2}"""))
        api(1) { resets++ }.call("GET", "/keypackages")
        assertEquals(1, resets)
    }

    @Test fun a409ResetRequiredTriggersItAndStaysAnError() = runBlocking {
        var resets = 0
        server.enqueue(json(409, """{"error":"Chat has been reset. Set it up again.","code":"chat_reset_required","reset_epoch":2}"""))
        val e = runCatching { api(1) { resets++ }.call("GET", "/changes?since=x") }.exceptionOrNull()
        assertTrue(e is ApiError && ResetRule.isResetRequired(e) && ResetRule.epochOf(e) == 2)
        assertEquals(1, resets)
        // another 409 (no code) is not a reset; a device that is not set up never resets
        server.enqueue(json(409, """{"error":"conflict"}"""))
        runCatching { api(1) { resets++ }.call("POST", "/x", "{}") }
        server.enqueue(json(409, """{"error":"x","code":"chat_reset_required","reset_epoch":2}"""))
        runCatching { api(null) { resets++ }.call("POST", "/devices", "{}") }
        assertEquals(1, resets)
    }

    @Test fun deviceAddSendsTheEpochItReadAsSetupEpoch() = runBlocking {
        server.enqueue(json(200, """{"devices":[],"reset_epoch":4}"""))
        server.enqueue(json(201, """{"device_id":"dev-1","reset_epoch":4}"""))
        val (id, epoch) = DeviceAdd.add(api(null) {}, "Android phone", "android")
        assertEquals("dev-1", id); assertEquals(4, epoch)
        assertEquals("GET", server.takeRequest().method)
        val post = server.takeRequest()
        assertEquals("POST", post.method)
        val body = post.body.readUtf8()
        assertTrue(body, body.contains("\"setup_epoch\":4") && body.contains("\"label\":\"Android phone\"") && body.contains("\"kind\":\"android\""))
    }

    @Test fun aSecondResetMidSetupIsReadAgainOnce() = runBlocking {
        server.enqueue(json(200, """{"devices":[],"reset_epoch":1}"""))
        server.enqueue(json(409, """{"error":"This version of chat is out of date: update the app, then set chat up again.","code":"chat_reset_required","reset_epoch":2}"""))
        server.enqueue(json(200, """{"devices":[],"reset_epoch":2}"""))
        server.enqueue(json(201, """{"device_id":"dev-2","reset_epoch":2}"""))
        val (id, epoch) = DeviceAdd.add(api(null) {}, "p", "android")
        assertEquals("dev-2", id); assertEquals(2, epoch)
        assertEquals(4, server.requestCount)
    }

    @Test fun aRealmWithoutTheEpochGetsNoSetupEpochAndRecordsZero() = runBlocking {
        server.enqueue(json(200, """{"devices":[]}"""))
        server.enqueue(json(201, """{"device_id":"dev-3"}"""))
        val (_, epoch) = DeviceAdd.add(api(null) {}, "p", "android")
        assertEquals(0, epoch)
        server.takeRequest()
        assertFalse(server.takeRequest().body.readUtf8().contains("setup_epoch"))
    }

    @Test fun aRefusedAddAfterTheRetryIsSaidInTheRelaysWords() {
        repeat(2) {
            server.enqueue(json(200, """{"devices":[],"reset_epoch":1}"""))
            server.enqueue(json(409, """{"error":"This version of chat is out of date: update the app, then set chat up again.","code":"chat_reset_required","reset_epoch":2}"""))
        }
        val e = runCatching { runBlocking { DeviceAdd.add(api(null) {}, "p", "android") } }.exceptionOrNull()
        assertTrue(e is ChatProblem)
        assertEquals("This version of chat is out of date: update the app, then set chat up again.", e!!.message)
    }

    @Test fun otherErrorsOfTheAddPassThrough() {
        server.enqueue(json(200, """{"devices":[]}"""))
        server.enqueue(json(403, """{"error":"not allowed"}"""))
        val e = runCatching { runBlocking { DeviceAdd.add(api(null) {}, "p", "android") } }.exceptionOrNull()
        assertTrue(e is ApiError && e.status == 403)
    }
}
