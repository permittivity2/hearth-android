package hearth.android.core.cache

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface StampDao {
    @Query("SELECT fetchedAt FROM stamps WHERE `key` = :key") suspend fun fetchedAt(key: String): Long?
    @Upsert suspend fun put(stamp: StampEntity)
    @Query("DELETE FROM stamps WHERE `key` = :key") suspend fun clear(key: String)
    @Query("DELETE FROM stamps WHERE `key` LIKE :prefix || '%'") suspend fun clearPrefix(prefix: String)
}

@Dao
interface MailDao {
    @Query("SELECT * FROM mailboxes ORDER BY position") suspend fun mailboxes(): List<MailboxEntity>
    /** A folder's unread count as it changes (null: the folder is not on the phone yet). */
    @Query("SELECT unseen FROM mailboxes WHERE name = :mailbox") fun watchUnseen(mailbox: String): Flow<Long?>
    /** The counts the poll learnt (`mail-changes` answers them per folder). */
    @Query("UPDATE mailboxes SET messages = :messages, unseen = :unseen WHERE name = :mailbox") suspend fun setCounts(mailbox: String, messages: Long, unseen: Long): Int
    @Query("DELETE FROM mailboxes") suspend fun clearMailboxes()
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertMailboxes(rows: List<MailboxEntity>)

    @Transaction
    suspend fun replaceMailboxes(rows: List<MailboxEntity>) { clearMailboxes(); insertMailboxes(rows) }

    @Query("SELECT * FROM mail_headers WHERE mailbox = :mailbox ORDER BY uid DESC") suspend fun headers(mailbox: String): List<MailHeaderEntity>
    @Query("SELECT * FROM mail_headers WHERE mailbox = :mailbox ORDER BY uid DESC LIMIT :limit") suspend fun newest(mailbox: String, limit: Int): List<MailHeaderEntity>
    @Query("SELECT MAX(uid) FROM mail_headers WHERE mailbox = :mailbox") suspend fun newestUid(mailbox: String): Long?
    @Query("DELETE FROM mail_headers WHERE mailbox = :mailbox") suspend fun clearHeaders(mailbox: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertHeaders(rows: List<MailHeaderEntity>)

    /** The newest page replaces what the folder had. */
    @Transaction
    suspend fun replaceHeaders(mailbox: String, rows: List<MailHeaderEntity>) { clearHeaders(mailbox); insertHeaders(rows) }

    @Query("UPDATE mail_headers SET seen = COALESCE(:seen, seen), flagged = COALESCE(:flagged, flagged) WHERE mailbox = :mailbox AND uid = :uid")
    suspend fun updateFlags(mailbox: String, uid: Long, seen: Boolean?, flagged: Boolean?)
    @Query("DELETE FROM mail_headers WHERE mailbox = :mailbox AND uid = :uid") suspend fun remove(mailbox: String, uid: Long)
    /** A folder's counts moved by what the phone just did (read, moved, archived) before the suite's next answer. */
    @Query("UPDATE mailboxes SET messages = MAX(0, messages + :messages), unseen = MAX(0, unseen + :unseen) WHERE name = :mailbox")
    suspend fun adjustCounts(mailbox: String, messages: Long, unseen: Long)
    @Query("DELETE FROM mail_headers WHERE mailbox = :mailbox AND uid NOT IN (SELECT uid FROM mail_headers WHERE mailbox = :mailbox ORDER BY uid DESC LIMIT :keep)")
    suspend fun trimTo(mailbox: String, keep: Int)
}

@Dao
interface NotesDao {
    @Query("SELECT * FROM notes ORDER BY pinned DESC, updatedAt DESC") suspend fun list(): List<NoteEntity>
    @Query("SELECT * FROM notes WHERE noteId = :id") suspend fun get(id: Long): NoteEntity?
    @Query("SELECT noteId, body, bodyFetchedAt FROM notes WHERE noteId IN (:ids)") suspend fun bodies(ids: List<Long>): List<NoteBody>
    @Query("DELETE FROM notes WHERE noteId NOT IN (:keep)") suspend fun removeOthers(keep: List<Long>)
    @Query("DELETE FROM notes") suspend fun clear()
    @Upsert suspend fun upsert(rows: List<NoteEntity>)
    @Upsert suspend fun upsert(row: NoteEntity)
    @Query("DELETE FROM notes WHERE noteId = :id") suspend fun remove(id: Long)

    /** The list answer replaces the rows but keeps the bodies already read. */
    @Transaction
    suspend fun replaceList(rows: List<NoteEntity>) {
        if (rows.isEmpty()) { clear(); return }
        val kept = bodies(rows.map { it.noteId }).associateBy { it.noteId }
        removeOthers(rows.map { it.noteId })
        upsert(rows.map { r -> kept[r.noteId]?.let { b -> if (b.body != null && r.body == null) r.copy(body = b.body, bodyFetchedAt = b.bodyFetchedAt) else r } ?: r })
    }
}

data class NoteBody(val noteId: Long, val body: String?, val bodyFetchedAt: Long?)

@Dao
interface DriveDao {
    @Query("SELECT * FROM drive_items WHERE folderKey = :folderKey ORDER BY position") suspend fun listing(folderKey: String): List<DriveItemEntity>
    @Query("DELETE FROM drive_items WHERE folderKey = :folderKey") suspend fun clearFolder(folderKey: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insert(rows: List<DriveItemEntity>)
    @Transaction
    suspend fun replaceFolder(folderKey: String, rows: List<DriveItemEntity>) { clearFolder(folderKey); insert(rows) }
    @Query("DELETE FROM drive_items") suspend fun clear()
}

@Dao
interface OutboxDao {
    @Query("SELECT * FROM outbox ORDER BY createdAt DESC") fun watch(): Flow<List<OutboxEntity>>
    @Query("SELECT * FROM outbox ORDER BY createdAt DESC") suspend fun all(): List<OutboxEntity>
    @Query("SELECT * FROM outbox WHERE state IN ('queued', 'sending') ORDER BY createdAt") suspend fun pending(): List<OutboxEntity>
    @Query("SELECT COUNT(*) FROM outbox WHERE state IN ('queued', 'sending', 'failed')") fun watchPendingCount(): Flow<Int>
    @Query("SELECT * FROM outbox WHERE id = :id") suspend fun get(id: Long): OutboxEntity?
    @Insert suspend fun insert(row: OutboxEntity): Long
    @Query("UPDATE outbox SET state = :state, error = :error, attempts = attempts + :attemptsAdded, lastTriedAt = :at WHERE id = :id")
    suspend fun setState(id: Long, state: String, error: String?, attemptsAdded: Int, at: Long?)
    @Query("UPDATE outbox SET state = 'sent', error = NULL, messageId = :messageId, savedTo = :savedTo, lastTriedAt = :at WHERE id = :id")
    suspend fun markSent(id: Long, messageId: String?, savedTo: String?, at: Long)
    @Query("DELETE FROM outbox WHERE id = :id") suspend fun remove(id: Long)
    @Query("DELETE FROM outbox WHERE state = 'sent' AND lastTriedAt < :before") suspend fun forgetSentBefore(before: Long)
}

@Dao
interface PollDao {
    @Query("SELECT * FROM poll_state WHERE mailbox = :mailbox") suspend fun get(mailbox: String): PollStateEntity?
    @Upsert suspend fun put(row: PollStateEntity)
    @Query("DELETE FROM poll_state") suspend fun clear()
}
