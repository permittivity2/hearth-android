package hearth.android.feature.contacts

import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import hearth.android.core.api.ApiError
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.RequestBody
import okhttp3.ResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class ContactsPhotosPhoneDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** A suite that answers only the trash; anything else is "no connection". */
    private class TrashOnly(val items: MutableList<Contact>) : ContactsApi {
        var emptied = 0; val destroyed = mutableListOf<String>()
        private fun off(): Nothing = throw ApiError(0, "no connection")
        override suspend fun list(q: String?, label: String?, starred: Int?, limit: Int?, offset: Int?) = off()
        override suspend fun get(uid: String) = off()
        override suspend fun create(body: ContactWrite) = off()
        override suspend fun update(uid: String, body: ContactWrite) = off()
        override suspend fun delete(uid: String): JsonElement = off()
        override suspend fun trash() = ContactsTrash(items.toList(), 30)
        override suspend fun restore(uid: String) = off()
        override suspend fun labels() = off()
        override suspend fun books() = off()
        override suspend fun star(uid: String) = off()
        override suspend fun unstar(uid: String) = off()
        override suspend fun import(body: ImportRequest) = off()
        override suspend fun emptyTrash(body: ConfirmBody): EmptyTrashResult { emptied++; val n = items.size; items.clear(); return EmptyTrashResult(true, n, 0) }
        override suspend fun destroy(uid: String, confirm: Boolean): JsonElement { destroyed += uid; items.removeAll { it.uid == uid }; return JsonObject(emptyMap()) }
        override suspend fun photo(uid: String): ResponseBody = off()
        override suspend fun setPhoto(uid: String, image: RequestBody) = off()
        override suspend fun removePhoto(uid: String) = off()
    }

    @Test fun upgradeFromVersion1KeepsTheCopyAndTheWaitingChanges() = runBlocking {
        val name = "pim-contacts-migration-test.db"
        context.deleteDatabase(name)
        val path = context.getDatabasePath(name).also { it.parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS `contacts` (`uid` TEXT NOT NULL, `name` TEXT NOT NULL, `json` TEXT NOT NULL, `full` INTEGER NOT NULL, `etag` TEXT, PRIMARY KEY(`uid`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `meta` (`key` TEXT NOT NULL, `value` INTEGER NOT NULL, PRIMARY KEY(`key`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `ops` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `kind` TEXT NOT NULL, `uid` TEXT NOT NULL, `body` TEXT, `state` TEXT NOT NULL, `attempts` INTEGER NOT NULL, `error` TEXT, `conflict` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)")
            db.execSQL("INSERT INTO contacts VALUES ('a1', 'Ann', '{\"uid\":\"a1\",\"name\":\"Ann\"}', 0, 'e1')")
            db.execSQL("INSERT INTO ops (kind, uid, body, state, attempts, error, conflict, createdAt) VALUES ('star', 'a1', NULL, 'queued', 0, NULL, 0, 1)")
            db.version = 1
        }
        val room = ContactsDatabase.open(context, name)
        val store = RoomContactsStore(room)
        assertEquals(listOf("Ann"), store.contacts().map { it.name })
        assertEquals(listOf("star"), store.ops().map { it.kind })
        val phone = RoomPhoneContactsStore(room)
        phone.replaceAll(listOf(phoneContact("k1", "Pat Phone")))
        assertEquals(1, phone.count())
        // 0.16.0's tables came with the migrations 1 -> 2 -> 3
        val uploads = RoomPhoneUploadStore(room)
        uploads.markUploaded(listOf(UploadedRow("k1", PhoneUid.of("k1"), "h", 1)))
        uploads.replaceQueue(listOf(UploadQueueRow("k2", 0, "Two", PhoneUid.of("k2"), "BEGIN:VCARD", "{}", "h2", update = false)))
        assertEquals(PhoneUid.of("k1"), uploads.uploaded()["k1"]!!.uid)
        assertEquals(listOf("k2"), uploads.queue().map { it.key })
        assertFalse(uploads.legacyOfferDismissed()); uploads.dismissLegacyOffer(); assertTrue(uploads.legacyOfferDismissed())
        room.close()
        context.deleteDatabase(name)
        Unit
    }

    @Test fun roomKeepsPhotosPerEtagAndPhoneImportsApart() = runBlocking {
        val db = ContactsDatabase.inMemory(context)
        val store = RoomContactsStore(db)
        val phone = RoomPhoneContactsStore(db)
        store.put(Contact(uid = "a", name = "Ann", etag = "1"))
        store.putPhoto("a", "1", byteArrayOf(1, 2, 3))
        assertEquals(3, store.photo("a", "1")!!.size)
        assertEquals(null, store.photo("a", "2"))
        phone.replaceAll(listOf(phoneContact("k1", "Pat Phone", tels = listOf(Typed("555", "cell")))))
        store.replaceAll(listOf(Contact(uid = "b", name = "Bob")))      // the suite's list: Ann gone, her photo too
        assertEquals(null, store.photo("a", "1"))
        assertEquals(listOf("Bob"), store.contacts().map { it.name })
        assertEquals("555", phone.get("phone-k1")!!.firstTel)
        db.close()
    }

    @Test fun phoneImportsShowMarkedInTheListAndOnTheirCard() {
        val store = InMemoryContactsStore()
        val phone = InMemoryPhoneContactsStore()
        runBlocking {
            store.replaceAll(listOf(Contact(uid = "1", name = "Ann Server"), Contact(uid = "2", name = "Zed Server")))
            phone.replaceAll(listOf(phoneContact("k1", "Mia Phone", tels = listOf(Typed("+1 555 0142", "cell")))))
        }
        val repo = ContactsRepository({ throw ApiError(0, "no connection") }, store, phone)
        var opened: String? = null
        compose.setContent { ContactsListScreen(repo, onOpen = { opened = it }, onNew = {}, onTrash = {}) }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Mia Phone").assertIsDisplayed() }.isSuccess }
        assertEquals(1, compose.onAllNodesWithTag("phone-only", useUnmergedTree = true).fetchSemanticsNodes().size)
        compose.onNodeWithTag("contacts-search").performTextInput("0142")
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Ann Server").assertIsDisplayed() }.isFailure }
        compose.onNodeWithText("Mia Phone").performClick()
        assertEquals("phone-k1", opened)
    }

    @Test fun aPhoneImportsCardSaysSoAndOffersNoEdit() {
        val phone = InMemoryPhoneContactsStore()
        runBlocking { phone.replaceAll(listOf(phoneContact("k1", "Mia Phone", tels = listOf(Typed("+1 555 0142", "cell"))))) }
        val repo = ContactsRepository({ throw ApiError(0, "no connection") }, InMemoryContactsStore(), phone)
        compose.setContent { ContactScreen(repo, "phone-k1", onBack = {}, onEdit = {}, onMail = {}) }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText(PHONE_ONLY_DETAIL).assertIsDisplayed() }.isSuccess }
        compose.onNodeWithText(PHONE_ONLY_LABEL).assertIsDisplayed()
        compose.onNodeWithText("Call").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Add photo").fetchSemanticsNodes().isEmpty())
        assertTrue(runCatching { compose.onNodeWithContentDescription("Edit").assertIsDisplayed() }.isFailure)
        assertTrue(runCatching { compose.onNodeWithContentDescription("Make a favorite").assertIsDisplayed() }.isFailure)
    }

    @Test fun theMenuOffersTheImportIntoHearthAndTheOldPhoneOnlyContactsAreOfferedOnce() {
        val phone = InMemoryPhoneContactsStore()
        runBlocking { phone.replaceAll(listOf(phoneContact("k1", "Mia Phone"), phoneContact("k2", "Max Phone"))) }
        val repo = ContactsRepository({ throw ApiError(0, "no connection") }, InMemoryContactsStore(), phone)
        val asked = mutableListOf<Boolean>()
        compose.setContent { ContactsListScreen(repo, onOpen = {}, onNew = {}, onTrash = {}, onPhoneImport = { asked += it }) }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("You have 2 contacts saved only on this phone. Upload them to Hearth?").assertIsDisplayed() }.isSuccess }
        compose.onNodeWithTag("legacy-upload").performClick()
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Import my phone's contacts into Hearth").performClick()
        assertEquals(listOf(true, false), asked)
        assertTrue(compose.onAllNodesWithText("Contacts imported here stay on this phone only", substring = true).fetchSemanticsNodes().isEmpty())
        // Not now: the offer does not come back
        compose.onNodeWithText("Not now").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("legacy-offer").fetchSemanticsNodes().isEmpty() }
        assertTrue(runBlocking { repo.uploads.legacyOfferDismissed() })
    }

    @Test fun aCachedPhotoShowsOnTheCardWithChangeAndRemove() {
        val store = InMemoryContactsStore()
        val bmp = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.BLUE) }
        val jpeg = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
        val ann = Contact(uid = "a1", name = "Ann Photo", hasPhoto = true, etag = "e1", n = NameParts(given = "Ann"))
        runBlocking { store.put(ann); store.putPhoto("a1", "e1", jpeg) }
        val repo = ContactsRepository({ throw ApiError(0, "no connection") }, store)
        compose.setContent { ContactScreen(repo, "a1", onBack = {}, onEdit = {}, onMail = {}) }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag("contact-photo").assertIsDisplayed() }.isSuccess }
        compose.onNodeWithText("Change photo").assertIsDisplayed()
        compose.onNodeWithText("Remove photo").performClick()
        compose.onNodeWithText("Remove the photo?").assertIsDisplayed()
    }

    @Test fun anOlderSuiteShowsNoPhotoButtonsAndNoEmptyTrash() {
        val store = InMemoryContactsStore()
        runBlocking { store.put(Contact(uid = "a1", name = "Ann Old", etag = "e1", n = NameParts(given = "Ann"))) }
        val api = TrashOnly(mutableListOf(Contact(uid = "t1", name = "Trashed Tom")))
        val repo = ContactsRepository({ api }, store, abilitiesOf = { ContactsAbilities.NONE })
        compose.setContent { ContactsTrashScreen(repo, onBack = {}) }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Trashed Tom").assertIsDisplayed() }.isSuccess }
        assertTrue(compose.onAllNodesWithText("Empty trash").fetchSemanticsNodes().isEmpty())
        assertTrue(runCatching { compose.onNodeWithContentDescription("Delete Trashed Tom for good").assertIsDisplayed() }.isFailure)
    }

    @Test fun deleteForGoodAndEmptyTrashAskFirst() {
        val api = TrashOnly(mutableListOf(Contact(uid = "t1", name = "Trashed Tom"), Contact(uid = "t2", name = "Trashed Tina")))
        val repo = ContactsRepository({ api }, InMemoryContactsStore())
        compose.setContent { ContactsTrashScreen(repo, onBack = {}) }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Trashed Tom").assertIsDisplayed() }.isSuccess }
        compose.onNodeWithContentDescription("Delete Trashed Tom for good").performClick()
        compose.onNodeWithText("Delete for good?").assertIsDisplayed()
        compose.onNodeWithText("Delete for good").performClick()
        compose.waitUntil(5_000) { api.destroyed == listOf("t1") }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Trashed Tom").assertIsDisplayed() }.isFailure }
        compose.onNodeWithText("Empty trash").performClick()
        compose.onNodeWithText("Empty the trash?").assertIsDisplayed()
        compose.onNodeWithText("Delete for good").performClick()
        compose.waitUntil(5_000) { api.emptied == 1 }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("The trash is empty").assertIsDisplayed() }.isSuccess }
        assertNotNull(compose.onNodeWithText("Deleted for good: 1"))
    }
}
