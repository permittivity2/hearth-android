package hearth.android.feature.calendar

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
import hearth.android.core.api.HearthJson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import java.time.LocalDate

/**
 * A change to the calendar the suite has not taken yet: made on the phone's copy at once, sent in order. [file] is a
 * `local-...` name until the event's create went through; [recurrenceId] names one occurrence ("this event only").
 */
data class EventOp(
    val id: Long = 0,
    val kind: String,
    val calendar: String,
    val file: String,
    val recurrenceId: String? = null,
    val body: String? = null,
    val state: String = QUEUED,
    val attempts: Int = 0,
    val error: String? = null,
    val conflict: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
) {
    val write: EventWrite? get() = body?.let { runCatching { HearthJson.decodeFromString(EventWrite.serializer(), it) }.getOrNull() }
    val failed: Boolean get() = state == FAILED

    companion object {
        const val QUEUED = "queued"
        const val FAILED = "failed"
        const val CREATE = "create"
        const val UPDATE = "update"
        const val DELETE = "delete"
        fun bodyOf(w: EventWrite) = HearthJson.encodeToString(EventWrite.serializer(), w)
    }
}

/** The days of the copy and when they were asked. */
data class Covered(val from: LocalDate, val to: LocalDate, val at: Long)

interface CalendarStore {
    suspend fun calendars(): List<CalendarInfo>
    suspend fun putCalendars(list: List<CalendarInfo>)
    suspend fun hidden(): Set<String>
    suspend fun setHidden(slug: String, hidden: Boolean)
    /** The rows touching the suite's days [from]..[to]. */
    suspend fun rows(from: LocalDate, to: LocalDate): List<EventRow>
    /** The suite's answer for [from]..[to] replaces every row of the copy touching those days. */
    suspend fun replaceRange(from: LocalDate, to: LocalDate, rows: List<EventRow>, at: Long = System.currentTimeMillis())
    suspend fun putRow(row: EventRow)
    suspend fun removeRow(key: String)
    suspend fun rowsOfFile(calendar: String, file: String): List<EventRow>
    suspend fun removeFile(calendar: String, file: String)
    suspend fun covered(): Covered?
    /** Every row of a calendar deleted on the suite goes. */
    suspend fun removeCalendarRows(slug: String)
    /** A calendar renamed or recoloured: its rows carry the new name and colour. */
    suspend fun renameCalendarRows(slug: String, name: String?, color: String?)
    /** Every row (for the reminders, which look a week ahead). */
    suspend fun allRows(): List<EventRow>
    suspend fun text(key: String): String?
    suspend fun putText(key: String, value: String?)
    suspend fun ops(): List<EventOp>
    suspend fun addOp(op: EventOp): Long
    suspend fun updateOp(op: EventOp)
    suspend fun removeOp(id: Long)
    val version: Flow<Long>
    val syncLock: Mutex
}

/** Grows the covered days when a new range touches or overlaps them; a range apart replaces them. */
internal fun cover(old: Covered?, from: LocalDate, to: LocalDate, at: Long): Covered =
    if (old != null && !from.isAfter(old.to.plusDays(1)) && !to.isBefore(old.from.minusDays(1))) Covered(minOf(old.from, from), maxOf(old.to, to), at) else Covered(from, to, at)

// ---- Room ------------------------------------------------------------------------------------------------------------

@Entity(tableName = "events")
data class EventEntity(@PrimaryKey val key: String, val calendar: String, val file: String, val rid: String?, val touchFrom: Long, val touchTo: Long, val json: String)

@Entity(tableName = "calendars")
data class CalendarEntity(@PrimaryKey val slug: String, val name: String, val color: String?, val position: Int)

@Entity(tableName = "hidden")
data class HiddenEntity(@PrimaryKey val slug: String)

@Entity(tableName = "kv")
data class KvEntity(@PrimaryKey val key: String, val value: String)

@Entity(tableName = "ops")
data class EventOpEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String, val calendar: String, val file: String, val rid: String?, val body: String?,
    val state: String, val attempts: Int, val error: String?, val conflict: Boolean, val createdAt: Long,
)

@Dao
interface CalendarDao {
    @Query("SELECT * FROM events WHERE touchFrom <= :to AND touchTo >= :from") suspend fun rows(from: Long, to: Long): List<EventEntity>
    @Query("DELETE FROM events WHERE touchFrom <= :to AND touchTo >= :from") suspend fun removeRange(from: Long, to: Long)
    @Upsert suspend fun upsert(rows: List<EventEntity>)
    @Query("DELETE FROM events WHERE `key` = :key") suspend fun remove(key: String)
    @Query("SELECT * FROM events WHERE calendar = :calendar AND file = :file") suspend fun ofFile(calendar: String, file: String): List<EventEntity>
    @Query("DELETE FROM events WHERE calendar = :calendar AND file = :file") suspend fun removeFile(calendar: String, file: String)
    @Query("DELETE FROM events WHERE calendar = :calendar") suspend fun removeCalendar(calendar: String)
    @Query("SELECT * FROM events WHERE calendar = :calendar") suspend fun ofCalendar(calendar: String): List<EventEntity>
    @Query("SELECT * FROM events") suspend fun all(): List<EventEntity>
    @Transaction suspend fun replaceRange(from: Long, to: Long, rows: List<EventEntity>) { removeRange(from, to); upsert(rows) }
    @Query("SELECT * FROM calendars ORDER BY position") suspend fun calendars(): List<CalendarEntity>
    @Query("DELETE FROM calendars") suspend fun clearCalendars()
    @Upsert suspend fun putCalendars(list: List<CalendarEntity>)
    @Transaction suspend fun replaceCalendars(list: List<CalendarEntity>) { clearCalendars(); putCalendars(list) }
    @Query("SELECT slug FROM hidden") suspend fun hidden(): List<String>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun hide(h: HiddenEntity)
    @Query("DELETE FROM hidden WHERE slug = :slug") suspend fun show(slug: String)
    @Query("SELECT value FROM kv WHERE `key` = :key") suspend fun text(key: String): String?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putText(kv: KvEntity)
    @Query("DELETE FROM kv WHERE `key` = :key") suspend fun removeText(key: String)
    @Query("SELECT * FROM ops ORDER BY id") suspend fun ops(): List<EventOpEntity>
    @Insert suspend fun addOp(op: EventOpEntity): Long
    @Upsert suspend fun updateOp(op: EventOpEntity)
    @Query("DELETE FROM ops WHERE id = :id") suspend fun removeOp(id: Long)
}

@Database(entities = [EventEntity::class, CalendarEntity::class, HiddenEntity::class, KvEntity::class, EventOpEntity::class], version = 1, exportSchema = false)
abstract class CalendarDatabase : RoomDatabase() {
    abstract fun dao(): CalendarDao
    companion object {
        fun open(context: Context, name: String): CalendarDatabase =
            Room.databaseBuilder(context.applicationContext, CalendarDatabase::class.java, name).fallbackToDestructiveMigration(dropAllTables = true).build()
        fun inMemory(context: Context): CalendarDatabase = Room.inMemoryDatabaseBuilder(context.applicationContext, CalendarDatabase::class.java).build()
    }
}

private fun EventRow.entity(): EventEntity? {
    val (f, t) = EventTimes.suiteDays(this) ?: return null
    return EventEntity(key, calendar, file, recurrenceId, f.toEpochDay(), t.toEpochDay(), HearthJson.encodeToString(EventRow.serializer(), this))
}
private fun EventEntity.model(): EventRow? = runCatching { HearthJson.decodeFromString(EventRow.serializer(), json) }.getOrNull()

class RoomCalendarStore(val db: CalendarDatabase) : CalendarStore {
    private val dao get() = db.dao()
    private val _version = MutableStateFlow(0L)
    override val version: Flow<Long> = _version.asStateFlow()
    override val syncLock = Mutex()
    private fun bump() { _version.value = _version.value + 1 }

    override suspend fun calendars() = dao.calendars().map { CalendarInfo(it.slug, it.name, it.color) }
    override suspend fun putCalendars(list: List<CalendarInfo>) { dao.replaceCalendars(list.mapIndexed { i, c -> CalendarEntity(c.slug, c.name, c.color, i) }); bump() }
    override suspend fun hidden() = dao.hidden().toSet()
    override suspend fun setHidden(slug: String, hidden: Boolean) { if (hidden) dao.hide(HiddenEntity(slug)) else dao.show(slug); bump() }
    override suspend fun rows(from: LocalDate, to: LocalDate) = dao.rows(from.toEpochDay(), to.toEpochDay()).mapNotNull { it.model() }
    override suspend fun replaceRange(from: LocalDate, to: LocalDate, rows: List<EventRow>, at: Long) {
        dao.replaceRange(from.toEpochDay(), to.toEpochDay(), rows.mapNotNull { it.entity() })
        val c = cover(covered(), from, to, at)
        dao.putText(KvEntity(COVERED, "${c.from}|${c.to}|${c.at}")); bump()
    }
    override suspend fun putRow(row: EventRow) { row.entity()?.let { dao.upsert(listOf(it)) }; bump() }
    override suspend fun removeRow(key: String) { dao.remove(key); bump() }
    override suspend fun rowsOfFile(calendar: String, file: String) = dao.ofFile(calendar, file).mapNotNull { it.model() }
    override suspend fun removeFile(calendar: String, file: String) { dao.removeFile(calendar, file); bump() }
    override suspend fun covered(): Covered? = dao.text(COVERED)?.split('|')?.takeIf { it.size == 3 }?.let { p -> runCatching { Covered(LocalDate.parse(p[0]), LocalDate.parse(p[1]), p[2].toLong()) }.getOrNull() }
    override suspend fun removeCalendarRows(slug: String) { dao.removeCalendar(slug); bump() }
    override suspend fun renameCalendarRows(slug: String, name: String?, color: String?) {
        dao.upsert(dao.ofCalendar(slug).mapNotNull { it.model()?.let { r -> r.copy(calendarName = name ?: r.calendarName, color = color ?: r.color).entity() } }); bump()
    }
    override suspend fun allRows() = dao.all().mapNotNull { it.model() }
    override suspend fun text(key: String) = dao.text(key)
    override suspend fun putText(key: String, value: String?) { if (value == null) dao.removeText(key) else dao.putText(KvEntity(key, value)); bump() }
    override suspend fun ops() = dao.ops().map { EventOp(it.id, it.kind, it.calendar, it.file, it.rid, it.body, it.state, it.attempts, it.error, it.conflict, it.createdAt) }
    override suspend fun addOp(op: EventOp): Long = dao.addOp(op.entity().copy(id = 0)).also { bump() }
    override suspend fun updateOp(op: EventOp) { dao.updateOp(op.entity()); bump() }
    override suspend fun removeOp(id: Long) { dao.removeOp(id); bump() }
    private fun EventOp.entity() = EventOpEntity(id, kind, calendar, file, recurrenceId, body, state, attempts, error, conflict, createdAt)

    companion object { const val COVERED = "covered" }
}

class InMemoryCalendarStore : CalendarStore {
    private var cals = listOf<CalendarInfo>()
    private val hiddenSet = mutableSetOf<String>()
    private val rowMap = linkedMapOf<String, EventRow>()
    private val kv = mutableMapOf<String, String>()
    private var cov: Covered? = null
    private val opList = mutableListOf<EventOp>()
    private var nextId = 1L
    private val _version = MutableStateFlow(0L)
    override val version: Flow<Long> = _version.asStateFlow()
    override val syncLock = Mutex()
    private fun bump() { _version.value = _version.value + 1 }
    private fun touches(r: EventRow, from: LocalDate, to: LocalDate) = EventTimes.suiteDays(r)?.let { (f, t) -> !f.isAfter(to) && !t.isBefore(from) } ?: false

    override suspend fun calendars() = cals
    override suspend fun putCalendars(list: List<CalendarInfo>) { cals = list; bump() }
    override suspend fun hidden() = hiddenSet.toSet()
    override suspend fun setHidden(slug: String, hidden: Boolean) { if (hidden) hiddenSet += slug else hiddenSet -= slug; bump() }
    override suspend fun rows(from: LocalDate, to: LocalDate) = rowMap.values.filter { touches(it, from, to) }
    override suspend fun replaceRange(from: LocalDate, to: LocalDate, rows: List<EventRow>, at: Long) {
        rowMap.values.removeAll { touches(it, from, to) }; rows.forEach { rowMap[it.key] = it }; cov = cover(cov, from, to, at); bump()
    }
    override suspend fun putRow(row: EventRow) { rowMap[row.key] = row; bump() }
    override suspend fun removeRow(key: String) { rowMap.remove(key); bump() }
    override suspend fun rowsOfFile(calendar: String, file: String) = rowMap.values.filter { it.calendar == calendar && it.file == file }
    override suspend fun removeFile(calendar: String, file: String) { rowMap.values.removeAll { it.calendar == calendar && it.file == file }; bump() }
    override suspend fun covered() = cov
    override suspend fun removeCalendarRows(slug: String) { rowMap.values.removeAll { it.calendar == slug }; bump() }
    override suspend fun renameCalendarRows(slug: String, name: String?, color: String?) {
        rowMap.replaceAll { _, r -> if (r.calendar == slug) r.copy(calendarName = name ?: r.calendarName, color = color ?: r.color) else r }; bump()
    }
    override suspend fun allRows() = rowMap.values.toList()
    override suspend fun text(key: String) = kv[key]
    override suspend fun putText(key: String, value: String?) { if (value == null) kv.remove(key) else kv[key] = value; bump() }
    override suspend fun ops() = opList.toList()
    override suspend fun addOp(op: EventOp): Long { val id = nextId++; opList += op.copy(id = id); bump(); return id }
    override suspend fun updateOp(op: EventOp) { val i = opList.indexOfFirst { it.id == op.id }; if (i >= 0) opList[i] = op; bump() }
    override suspend fun removeOp(id: Long) { opList.removeAll { it.id == id }; bump() }
}
