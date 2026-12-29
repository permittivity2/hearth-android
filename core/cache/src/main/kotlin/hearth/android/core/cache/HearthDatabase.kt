package hearth.android.core.cache

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Database(
    entities = [MailboxEntity::class, MailHeaderEntity::class, StampEntity::class, NoteEntity::class, DriveItemEntity::class, OutboxEntity::class, PollStateEntity::class],
    version = 2,
    exportSchema = false,
)
abstract class HearthDatabase : RoomDatabase() {
    abstract fun stamps(): StampDao
    abstract fun mail(): MailDao
    abstract fun notes(): NotesDao
    abstract fun drive(): DriveDao
    abstract fun outbox(): OutboxDao
    abstract fun poll(): PollDao

    companion object {
        const val NAME = "hearth-cache.db"

        /** 0.8.0: the outbox remembers whether the From was picked (`from_chosen`). */
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) { db.execSQL("ALTER TABLE outbox ADD COLUMN fromChosen INTEGER") }
        }

        fun open(context: Context, name: String = NAME): HearthDatabase =
            Room.databaseBuilder(context.applicationContext, HearthDatabase::class.java, name)
                // the cache is a copy of the suite's answers: a schema change throws it away and refetches
                // ... but the outbox holds unsent mail: a column added to it is a real migration
                .addMigrations(MIGRATION_1_2)
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()

        fun inMemory(context: Context): HearthDatabase = Room.inMemoryDatabaseBuilder(context.applicationContext, HearthDatabase::class.java).build()
    }
}

/** One account's cache (one database file per attached account) as the repositories see it: the DAOs, the stamps, and one `clear()` for a sign-out. */
class HearthCache(val db: HearthDatabase, private val context: Context? = null, val name: String = HearthDatabase.NAME) {
    val stamps: StampDao get() = db.stamps()
    val mail: MailDao get() = db.mail()
    val notes: NotesDao get() = db.notes()
    val drive: DriveDao get() = db.drive()
    val outbox: OutboxDao get() = db.outbox()
    val poll: PollDao get() = db.poll()

    suspend fun stamp(key: String, at: Long = System.currentTimeMillis()) = stamps.put(StampEntity(key, at))
    suspend fun fetchedAt(key: String): Long? = stamps.fetchedAt(key)

    /** Everything of the signed-out session goes, the outbox too (its messages were that person's). */
    suspend fun clear() = withContext(Dispatchers.IO) { db.clearAllTables() }

    /** A detached account: the database closed and its file gone (the -wal and -shm with it). */
    fun delete() {
        runCatching { db.close() }
        context?.deleteDatabase(name)
    }

    /** The database file's size on disk, for Settings; 0 when in memory. */
    fun sizeBytes(): Long {
        val c = context ?: return 0
        val f = c.getDatabasePath(name)
        return listOf(f, java.io.File(f.path + "-wal"), java.io.File(f.path + "-shm")).sumOf { if (it.exists()) it.length() else 0L }
    }

    companion object {
        fun open(context: Context, name: String = HearthDatabase.NAME): HearthCache = HearthCache(HearthDatabase.open(context, name), context.applicationContext, name)
        fun inMemory(context: Context): HearthCache = HearthCache(HearthDatabase.inMemory(context))

        fun mailKey(mailbox: String) = "mail:$mailbox"
        const val MAILBOXES_KEY = "mailboxes"
        const val NOTES_KEY = "notes"
        fun driveKey(folderId: Long?) = "drive:${folderId ?: "top"}"
        fun driveFolderKey(folderId: Long?) = folderId?.toString() ?: "top"
    }
}
