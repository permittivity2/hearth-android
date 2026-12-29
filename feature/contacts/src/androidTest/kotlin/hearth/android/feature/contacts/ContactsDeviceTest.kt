package hearth.android.feature.contacts

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import hearth.android.core.api.ApiError
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContactsDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val offline: () -> ContactsApi = { throw ApiError(0, "no connection") }

    @Test fun roomStoreKeepsWholeCardsAndWaitingChanges() = runBlocking {
        val db = ContactsDatabase.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        val store = RoomContactsStore(db)
        store.put(Contact(uid = "a", name = "Ann", etag = "1", n = NameParts(given = "Ann"), note = "kept"))
        store.replaceAll(listOf(Contact(uid = "a", name = "Ann", etag = "1"), Contact(uid = "b", name = "Bob")))
        assertEquals("kept", store.contact("a")!!.note)
        val id = store.addOp(PendingOp(kind = PendingOp.DELETE, uid = "b"))
        store.updateOp(store.ops().single().copy(state = PendingOp.FAILED, error = "no"))
        assertTrue(store.ops().single { it.id == id }.failed)
        assertEquals(listOf("Ann", "Bob"), store.contacts().map { it.name })
        db.close()
    }

    @Test fun theListShowsTheCopyOfflineWithSectionsAndSearch() {
        val store = InMemoryContactsStore()
        runBlocking { store.replaceAll(listOf(Contact(uid = "1", name = "Ann Other", starred = true, tel = "555 0100"), Contact(uid = "2", name = "Bob Builder"), Contact(uid = "3", name = "Zoe Zed"))) }
        val repo = ContactsRepository(offline, store)
        compose.setContent { ContactsListScreen(repo, onOpen = {}, onNew = {}, onTrash = {}) }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Bob Builder").assertIsDisplayed() }.isSuccess }
        assertEquals(2, compose.onAllNodesWithText("Ann Other").fetchSemanticsNodes().size)   // in Favorites and under A
        compose.onNodeWithTag("alphabet-bar").assertIsDisplayed()
        compose.onNodeWithText("Bob Builder").assertIsDisplayed()
        compose.onNodeWithTag("contacts-search").performTextInput("zoe")
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Bob Builder").assertIsDisplayed() }.isFailure }
        compose.onNodeWithText("Zoe Zed").assertIsDisplayed()
    }

    @Test fun aNewContactWaitsInTheBannerWhileOffline() {
        val store = InMemoryContactsStore()
        val repo = ContactsRepository(offline, store)
        runBlocking { repo.create(ContactWrite(name = "Waiting Wendy")); repo.sync() }
        compose.setContent { ContactsListScreen(repo, onOpen = {}, onNew = {}, onTrash = {}) }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Waiting Wendy").assertIsDisplayed() }.isSuccess }
        compose.onNodeWithText("1 change waiting to be sent").assertIsDisplayed()
    }
}
