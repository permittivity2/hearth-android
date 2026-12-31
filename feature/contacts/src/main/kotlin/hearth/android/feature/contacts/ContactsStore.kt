package hearth.android.feature.contacts

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import hearth.android.core.api.HearthJson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex

/**
 * A change made on the phone that the suite has not taken yet: made at once on the phone's copy, sent in order by
 * [ContactsSync] (now, or by the background job once there is a network). [uid] is a `local-...` id until the card's
 * create went through.
 */
data class PendingOp(
    val id: Long = 0,
    val kind: String,
    val uid: String,
    /** The [ContactWrite] as JSON, for create and update. */
    val body: String? = null,
    val state: String = QUEUED,
    val attempts: Int = 0,
    val error: String? = null,
    /** The suite refused it as changed elsewhere meanwhile (409): Retry sends it without the etag ("keep mine"). */
    val conflict: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
) {
    val write: ContactWrite? get() = body?.let { runCatching { HearthJson.decodeFromString(ContactWrite.serializer(), it) }.getOrNull() }
    val failed: Boolean get() = state == FAILED

    companion object {
        const val QUEUED = "queued"
        const val FAILED = "failed"
        const val CREATE = "create"
        const val UPDATE = "update"
        const val DELETE = "delete"
        const val STAR = "star"
        const val UNSTAR = "unstar"
        fun bodyOf(w: ContactWrite): String = HearthJson.encodeToString(ContactWrite.serializer(), w)
    }
}

/** The phone's copy of one account's address book and its waiting changes; Room in the app, [InMemoryContactsStore] in tests. */
interface ContactsStore {
    suspend fun contacts(): List<Contact>
    suspend fun fetchedAt(): Long?
    /** The suite's list replaces the copy; a whole card read before is kept while its etag has not moved. */
    suspend fun replaceAll(list: List<Contact>, at: Long = System.currentTimeMillis())
    suspend fun contact(uid: String): Contact?
    suspend fun put(c: Contact)
    suspend fun remove(uid: String)
    suspend fun ops(): List<PendingOp>
    suspend fun addOp(op: PendingOp): Long
    suspend fun updateOp(op: PendingOp)
    suspend fun removeOp(id: Long)
    /** Moves every time the copy or the waiting changes move, so a screen reads again. */
    val version: Flow<Long>
    /** One drain at a time per account, whoever asks (a screen, the background job). */
    val syncLock: Mutex

    // ---- the photos' small copies: one per card, good while the card's etag has not moved ----
    /** The cached photo of [uid] taken at [etag]; an empty array = "the card had no photo then"; null = not cached. */
    suspend fun photo(uid: String, etag: String?): ByteArray?
    suspend fun putPhoto(uid: String, etag: String?, bytes: ByteArray)
    suspend fun removePhoto(uid: String)
}

/** A photo kept on the phone: [bytes] is a small JPEG, or empty when the card had none at [etag]. */
@Entity(tableName = "photos")
data class PhotoRow(@PrimaryKey val uid: String, val etag: String?, val bytes: ByteArray, val at: Long)

// ---- Room ------------------------------------------------------------------------------------------------------------

@Entity(tableName = "contacts")
data class ContactRow(
    @PrimaryKey val uid: String,
    val name: String,
    val json: String,
    val full: Boolean,
    val etag: String?,
)

@Entity(tableName = "meta")
data class MetaRow(@PrimaryKey val key: String, val value: Long)

@Entity(tableName = "ops")
data class OpRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val uid: String,
    val body: String?,
    val state: String,
    val attempts: Int,
    val error: String?,
    val conflict: Boolean,
    val createdAt: Long,
)

@Dao
interface ContactsDao {
    @Query("SELECT * FROM contacts ORDER BY name COLLATE NOCASE") suspend fun all(): List<ContactRow>
    @Query("SELECT * FROM contacts WHERE uid = :uid") suspend fun get(uid: String): ContactRow?
    @Upsert suspend fun upsert(row: ContactRow)
    @Upsert suspend fun upsertAll(rows: List<ContactRow>)
    @Query("DELETE FROM contacts WHERE uid = :uid") suspend fun remove(uid: String)
    @Query("DELETE FROM contacts") suspend fun clear()
    @Transaction suspend fun replace(rows: List<ContactRow>) { clear(); upsertAll(rows) }
    @Query("SELECT value FROM meta WHERE `key` = :key") suspend fun meta(key: String): Long?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putMeta(row: MetaRow)
    @Query("SELECT * FROM ops ORDER BY id") suspend fun ops(): List<OpRow>
    @Insert suspend fun addOp(row: OpRow): Long
    @Upsert suspend fun updateOp(row: OpRow)
    @Query("DELETE FROM ops WHERE id = :id") suspend fun removeOp(id: Long)
    @Query("SELECT * FROM photos WHERE uid = :uid") suspend fun photo(uid: String): PhotoRow?
    @Upsert suspend fun putPhoto(row: PhotoRow)
    @Query("DELETE FROM photos WHERE uid = :uid") suspend fun removePhoto(uid: String)
    /** Photos of cards no longer in the copy. */
    @Query("DELETE FROM photos WHERE uid NOT IN (SELECT uid FROM contacts)") suspend fun prunePhotos()
}

@Database(entities = [ContactRow::class, MetaRow::class, OpRow::class, PhotoRow::class, PhoneContactRow::class, UploadedRow::class, UploadQueueRow::class], version = 3, exportSchema = false)
abstract class ContactsDatabase : RoomDatabase() {
    abstract fun dao(): ContactsDao
    /** The phone's own imports: their own table and DAO, never read by the sync path. */
    abstract fun phoneDao(): PhoneContactsDao
    /** 0.16.0: which phone contact went up as which card, and the upload waiting to go. */
    abstract fun uploadDao(): UploadDao

    companion object {
        /** 0.8.0: the photos' copies and the phone's imports; the copy and its waiting changes are kept. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `photos` (`uid` TEXT NOT NULL, `etag` TEXT, `bytes` BLOB NOT NULL, `at` INTEGER NOT NULL, PRIMARY KEY(`uid`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `phone_contacts` (`key` TEXT NOT NULL, `name` TEXT NOT NULL, `json` TEXT NOT NULL, `at` INTEGER NOT NULL, PRIMARY KEY(`key`))")
            }
        }
        /** 0.16.0: the uploads' memory and queue; everything else kept. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `phone_uploads` (`key` TEXT NOT NULL, `uid` TEXT NOT NULL, `hash` TEXT NOT NULL, `at` INTEGER NOT NULL, PRIMARY KEY(`key`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `upload_queue` (`key` TEXT NOT NULL, `seq` INTEGER NOT NULL, `name` TEXT NOT NULL, `uid` TEXT NOT NULL, `vcard` TEXT NOT NULL, `write` TEXT NOT NULL, `hash` TEXT NOT NULL, `update` INTEGER NOT NULL, `state` TEXT NOT NULL, `error` TEXT, PRIMARY KEY(`key`))")
            }
        }
        fun open(context: Context, name: String): ContactsDatabase =
            Room.databaseBuilder(context.applicationContext, ContactsDatabase::class.java, name).addMigrations(MIGRATION_1_2, MIGRATION_2_3).fallbackToDestructiveMigration(dropAllTables = true).build()
        fun inMemory(context: Context): ContactsDatabase = Room.inMemoryDatabaseBuilder(context.applicationContext, ContactsDatabase::class.java).build()
    }
}

class RoomContactsStore(val db: ContactsDatabase) : ContactsStore {
    private val dao get() = db.dao()
    private val _version = MutableStateFlow(0L)
    override val version: Flow<Long> = _version.asStateFlow()
    override val syncLock = Mutex()
    private fun bump() { _version.value = _version.value + 1 }

    private fun ContactRow.model(): Contact = runCatching { HearthJson.decodeFromString(Contact.serializer(), json) }.getOrElse { Contact(uid = uid, name = name) }
    private fun Contact.row(): ContactRow = ContactRow(uid, shownName, HearthJson.encodeToString(Contact.serializer(), this), isFull, etag)

    override suspend fun contacts(): List<Contact> = dao.all().map { it.model() }
    override suspend fun fetchedAt(): Long? = dao.meta(FETCHED)
    override suspend fun replaceAll(list: List<Contact>, at: Long) {
        val keep = dao.all().filter { it.full }.associateBy { it.uid }
        dao.replace(list.map { c -> keep[c.uid]?.takeIf { !c.isFull && it.etag == c.etag }?.let { old -> mergeFull(old.model(), c).row() } ?: c.row() })
        dao.putMeta(MetaRow(FETCHED, at)); dao.prunePhotos(); bump()
    }
    override suspend fun contact(uid: String): Contact? = dao.get(uid)?.model()
    override suspend fun put(c: Contact) { dao.upsert(c.row()); bump() }
    override suspend fun remove(uid: String) { dao.remove(uid); bump() }
    override suspend fun ops(): List<PendingOp> = dao.ops().map { PendingOp(it.id, it.kind, it.uid, it.body, it.state, it.attempts, it.error, it.conflict, it.createdAt) }
    override suspend fun addOp(op: PendingOp): Long = dao.addOp(op.row().copy(id = 0)).also { bump() }
    override suspend fun updateOp(op: PendingOp) { dao.updateOp(op.row()); bump() }
    override suspend fun removeOp(id: Long) { dao.removeOp(id); bump() }
    private fun PendingOp.row() = OpRow(id, kind, uid, body, state, attempts, error, conflict, createdAt)
    override suspend fun photo(uid: String, etag: String?): ByteArray? = dao.photo(uid)?.takeIf { it.etag == etag }?.bytes
    // the photos' copies move no version: a row reads its own photo, and a card's etag moves with a new one
    override suspend fun putPhoto(uid: String, etag: String?, bytes: ByteArray) { dao.putPhoto(PhotoRow(uid, etag, bytes, System.currentTimeMillis())) }
    override suspend fun removePhoto(uid: String) { dao.removePhoto(uid) }

    companion object { const val FETCHED = "fetched_at" }
}

/** The list's summary over a whole card read before with the same etag: the card's extra fields stay. */
internal fun mergeFull(full: Contact, summary: Contact): Contact = full.copy(
    name = summary.name, email = summary.email, tel = summary.tel, emails = summary.emails, tels = summary.tels, org = summary.org, title = summary.title,
    nickname = summary.nickname, starred = summary.starred, hasPhoto = summary.hasPhoto, labels = summary.labels, birthday = summary.birthday, book = summary.book, updated = summary.updated, etag = summary.etag,
)

class InMemoryContactsStore : ContactsStore {
    private val rows = linkedMapOf<String, Contact>()
    private val opList = mutableListOf<PendingOp>()
    private var fetched: Long? = null
    private var nextId = 1L
    private val _version = MutableStateFlow(0L)
    override val version: Flow<Long> = _version.asStateFlow()
    override val syncLock = Mutex()
    private fun bump() { _version.value = _version.value + 1 }
    override suspend fun contacts() = rows.values.sortedBy { it.shownName.lowercase() }
    override suspend fun fetchedAt() = fetched
    override suspend fun replaceAll(list: List<Contact>, at: Long) {
        val keep = rows.values.filter { it.isFull }.associateBy { it.uid }
        rows.clear(); list.forEach { c -> rows[c.uid] = keep[c.uid]?.takeIf { !c.isFull && it.etag == c.etag }?.let { mergeFull(it, c) } ?: c }
        fetched = at; bump()
    }
    override suspend fun contact(uid: String) = rows[uid]
    override suspend fun put(c: Contact) { rows[c.uid] = c; bump() }
    override suspend fun remove(uid: String) { rows.remove(uid); bump() }
    override suspend fun ops() = opList.toList()
    override suspend fun addOp(op: PendingOp): Long { val id = nextId++; opList += op.copy(id = id); bump(); return id }
    override suspend fun updateOp(op: PendingOp) { val i = opList.indexOfFirst { it.id == op.id }; if (i >= 0) opList[i] = op; bump() }
    override suspend fun removeOp(id: Long) { opList.removeAll { it.id == id }; bump() }
    private val photos = mutableMapOf<String, Pair<String?, ByteArray>>()
    override suspend fun photo(uid: String, etag: String?) = photos[uid]?.takeIf { it.first == etag }?.second
    override suspend fun putPhoto(uid: String, etag: String?, bytes: ByteArray) { photos[uid] = etag to bytes }
    override suspend fun removePhoto(uid: String) { photos.remove(uid) }
}
