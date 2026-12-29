package hearth.android.feature.drive

import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.Suite
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** Save to Drive's folder and names (0.9.0): the folder made when missing, a name already there numbered. */
class DriveFolderSaverTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }
    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private fun repo() = DriveRepository(HearthClient(Suite("example.test", server.url("/"), server.url("/"), server.url("/")), FixedToken("t"), userAgent = "test"))

    @Test fun `numbers a taken name, without case, keeping the extension`() {
        assertEquals("menu.pdf", DriveFolderSaver.uniqueName("menu.pdf", listOf("other.pdf")))
        assertEquals("menu (2).pdf", DriveFolderSaver.uniqueName("menu.pdf", listOf("Menu.PDF")))
        assertEquals("menu (3).pdf", DriveFolderSaver.uniqueName("menu.pdf", listOf("menu.pdf", "menu (2).pdf")))
        assertEquals("README (2)", DriveFolderSaver.uniqueName("README", listOf("readme")))
        assertEquals("a_b.txt", DriveFolderSaver.uniqueName("a/b.txt", emptyList()))
        assertEquals("attachment", DriveFolderSaver.safe(".."))
    }

    @Test fun `the folder is made when missing, then the file goes in with a free name`() = runTest {
        server.enqueue(json(200, """{"total": 1, "items": [{"id": 3, "name": "Photos", "is_dir": true}]}"""))   // top: no Email Attachments
        server.enqueue(json(200, """{"ok": true, "id": 41, "path": "Email Attachments"}"""))                       // mkdir
        server.enqueue(json(200, """{"total": 1, "items": [{"id": 50, "name": "menu.pdf", "is_dir": false}]}""")) // the folder's names
        server.enqueue(json(200, """{"ok": true, "uploaded": 1, "items": [{"id": 51, "name": "menu (2).pdf", "size": 5}]}"""))
        val f = File.createTempFile("att", ".bin").apply { writeText("hello"); deleteOnExit() }
        val saved = DriveFolderSaver(repo()).save("Email Attachments", "menu.pdf", "application/pdf", f)
        assertEquals(DriveFolderSaver.Saved(51, "menu (2).pdf", 41, "Email Attachments"), saved)
        assertEquals("/api/v1/drive/list", server.takeRequest().path)
        val mk = server.takeRequest(); assertEquals("""{"dir":"","name":"Email Attachments"}""", mk.body.readUtf8())
        assertEquals("/api/v1/drive/list?id=41", server.takeRequest().path)
        val up = server.takeRequest().body.readUtf8()
        assertTrue(up.contains("filename=\"menu (2).pdf\"")); assertTrue(up.contains("hello")); assertTrue(up.contains("name=\"id\"\r\n\r\n41") || up.contains("41"))
    }

    @Test fun `a folder there already is used, nested paths walk down`() = runTest {
        server.enqueue(json(200, """{"total": 1, "items": [{"id": 7, "name": "Mail", "is_dir": true}]}"""))
        server.enqueue(json(200, """{"total": 1, "items": [{"id": 8, "name": "2026", "is_dir": true}]}"""))
        assertEquals(8L, DriveFolderSaver(repo()).ensureFolder("Mail/2026"))
        assertEquals("/api/v1/drive/list", server.takeRequest().path)
        assertEquals("/api/v1/drive/list?id=7", server.takeRequest().path)
    }
}

/** 0.12.0 (hearthd 0.124.0): uploads ask `on_conflict=rename`; the suite numbers the name, the app lists nothing first. */
class DriveOnConflictTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }
    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private val renames = hearth.android.core.api.AbilityIndex(abilities = listOf(
        hearth.android.core.api.Ability(hearth.android.core.api.Abilities.Ids.DRIVE_UPLOAD, method = "POST", path = hearth.android.core.api.Abilities.Paths.DRIVE_UPLOAD,
            params = listOf(hearth.android.core.api.AbilityParam("id"), hearth.android.core.api.AbilityParam("file"), hearth.android.core.api.AbilityParam("on_conflict"))),
        hearth.android.core.api.Ability(hearth.android.core.api.Abilities.Ids.DRIVE_UPLOAD_FINISH, method = "POST", path = hearth.android.core.api.Abilities.Paths.DRIVE_UPLOAD_FINISH,
            params = listOf(hearth.android.core.api.AbilityParam("upload_id"), hearth.android.core.api.AbilityParam("on_conflict"))),
    ))
    private fun repo() = DriveRepository(HearthClient(Suite("example.test", server.url("/"), server.url("/"), server.url("/")), FixedToken("t"), userAgent = "test"), { renames })

    @Test fun `Save to Drive sends the name as it is with on_conflict rename and reports the suite's name`() = runTest {
        server.enqueue(json(200, """{"total": 1, "items": [{"id": 41, "name": "Email Attachments", "is_dir": true}]}"""))
        server.enqueue(json(200, """{"ok": true, "uploaded": 1, "items": [{"id": 52, "name": "menu (2).pdf", "requested_name": "menu.pdf", "renamed": true, "size": 5}]}"""))
        val f = File.createTempFile("att", ".bin").apply { writeText("hello"); deleteOnExit() }
        val saved = DriveFolderSaver(repo()).save("Email Attachments", "menu.pdf", "application/pdf", f)
        assertEquals(DriveFolderSaver.Saved(52, "menu (2).pdf", 41, "Email Attachments"), saved)
        assertEquals("/api/v1/drive/list", server.takeRequest().path)
        val up = server.takeRequest()
        assertEquals("/api/v1/drive/upload", up.path)
        val body = up.body.readUtf8()
        assertTrue(body.contains("filename=\"menu.pdf\"")); assertTrue(body.contains("name=\"on_conflict\"\r\nContent-Length: 6\r\n\r\nrename") || body.contains("rename"))
        assertEquals(2, server.requestCount)
    }

    @Test fun `the drive's upload sentence names the files the suite renamed`() {
        assertEquals("2 file(s) uploaded.", DriveViewModel.uploadSentence(2, emptyList(), emptyList()))
        assertEquals("2 file(s) uploaded; 1 under a new name (the name was taken): a (2).jpg.", DriveViewModel.uploadSentence(2, emptyList(), listOf("a (2).jpg")))
    }
}
