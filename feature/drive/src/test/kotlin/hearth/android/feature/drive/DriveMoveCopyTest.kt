package hearth.android.feature.drive

import hearth.android.core.api.Abilities
import hearth.android.core.api.Ability
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.ApiError
import hearth.android.core.api.DriveItem
import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.Suite
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 0.10.0: Move to / Copy to over drive-move and drive-copy, the folder picker's walk. */
class DriveMoveCopyTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }
    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private val index = AbilityIndex(abilities = listOf(Ability(Abilities.Ids.DRIVE_MOVE, method = "POST", path = Abilities.Paths.DRIVE_MOVE), Ability(Abilities.Ids.DRIVE_COPY, method = "POST", path = Abilities.Paths.DRIVE_COPY)))
    private fun repo(i: AbilityIndex = index) = DriveRepository(HearthClient(Suite("example.test", server.url("/"), server.url("/"), server.url("/")), FixedToken("t"), userAgent = "test"), { i })

    @Test fun `a move names the folder by id, the top as a slash, and asks to rename only when told`() = runTest {
        server.enqueue(json(200, """{"ok": true, "count": 2, "ids": [1, 2], "notice": "2 items moved to Albums."}"""))
        server.enqueue(json(200, """{"ok": true, "count": 1, "ids": [3]}"""))
        val r = repo()
        assertTrue(r.canMove); assertTrue(r.canCopy)
        assertEquals("2 items moved to Albums.", r.move(listOf(1, 2), 12).notice)
        r.move(listOf(3), null, rename = true)
        val a = server.takeRequest(); assertEquals("/api/v1/drive/move", a.path); assertEquals("""{"ids":[1,2],"to_id":12}""", a.body.readUtf8())
        assertEquals("""{"ids":[3],"to":"/","on_conflict":"rename"}""", server.takeRequest().body.readUtf8())
    }

    @Test fun `a copy over the quota is refused whole in the server's words`() = runTest {
        server.enqueue(json(507, """{"error": "The copy (2.3 MB) would take you over your quota of 1 GB: 1.2 MB left."}"""))
        val e = try { repo().copy(listOf(57), 12); null } catch (e: ApiError) { e }
        assertEquals(507, e!!.status)
        assertEquals("Not copied: The copy (2.3 MB) would take you over your quota of 1 GB: 1.2 MB left.", TransferWords.refused(true, e.message!!))
        assertEquals("/api/v1/drive/copy", server.takeRequest().path)
    }

    @Test fun `a suite without the abilities offers neither`() {
        val r = repo(AbilityIndex.EMPTY)
        assertFalse(r.canMove); assertFalse(r.canCopy)
    }

    @Test fun `a clash is said in words`() {
        assertEquals("There is already something called a.jpg in Albums.", Clash(listOf(1), listOf("a.jpg"), 12, "Albums").sentence)
        assertEquals("2 names are already in Albums: a.jpg, b.jpg.", Clash(listOf(1, 2), listOf("a.jpg", "b.jpg"), 12, "Albums").sentence)
        assertEquals("1 item moved to Albums.", TransferWords.done(false, 1, "Albums"))
    }

    @Test fun `the picker walks folders, makes one and opens it`() = runTest {
        val made = mutableListOf<Pair<Long?, String>>()
        val src = object : FolderSource {
            override suspend fun folders(folderId: Long?) = when (folderId) {
                null -> listOf(DriveItem(12, name = "Zed", isDir = true), DriveItem(11, name = "albums", isDir = true))
                else -> emptyList()
            }
            override suspend fun mkdir(parentId: Long?, name: String): Long? { made += parentId to name; return 99 }
        }
        val b = FolderBrowser(src, this)
        b.load(); advanceUntilIdle()
        assertEquals(listOf("albums", "Zed"), b.folders.map { it.name })
        b.open(Crumb(11, "albums")); advanceUntilIdle()
        b.mkdir("2026"); advanceUntilIdle()
        assertEquals(listOf(11L to "2026"), made)
        assertEquals(listOf("Drive", "albums", "2026"), b.crumbs.map { it.name })
        assertTrue(b.up()); assertTrue(b.up()); assertFalse(b.up())
    }
}
