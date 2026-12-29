package hearth.android.feature.contacts

import android.content.ContentResolver
import android.provider.ContactsContract
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import hearth.android.core.api.HearthJson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Contacts imported from this phone's own address book (Google's, a SIM's, ...). They stay on this phone only: their
 * own table and DAO in the account's `pim-contacts-<bd>.db` (so detaching the account deletes them with the rest),
 * never in the copy of the suite's cards, never in the waiting changes, never in any API call. Their uid is
 * `phone-<lookup key>` ([Contact.PHONE_PREFIX]); a re-import replaces them all with what the phone holds now.
 */
interface PhoneContactsStore {
    suspend fun all(): List<Contact>
    suspend fun get(uid: String): Contact?
    /** What the phone holds now replaces every earlier import. */
    suspend fun replaceAll(list: List<Contact>)
    suspend fun clear()
    suspend fun count(): Int
    val version: Flow<Long>
}

/** The words the import says, exactly (Gardner, 2026-12-28): the phone's contacts never reach the suite. */
const val PHONE_ONLY_NOTICE = "Contacts imported here stay on this phone only. They are never sent to the server. Syncing contacts to the server will need an encrypted account."
const val PHONE_ONLY_LABEL = "On this phone only"

@Entity(tableName = "phone_contacts")
data class PhoneContactRow(@PrimaryKey val key: String, val name: String, val json: String, val at: Long)

@Dao
interface PhoneContactsDao {
    @Query("SELECT * FROM phone_contacts ORDER BY name COLLATE NOCASE") suspend fun all(): List<PhoneContactRow>
    @Query("SELECT * FROM phone_contacts WHERE `key` = :key") suspend fun get(key: String): PhoneContactRow?
    @Upsert suspend fun upsertAll(rows: List<PhoneContactRow>)
    @Query("DELETE FROM phone_contacts") suspend fun clear()
    @Query("SELECT COUNT(*) FROM phone_contacts") suspend fun count(): Int
    @Transaction suspend fun replace(rows: List<PhoneContactRow>) { clear(); upsertAll(rows) }
}

class RoomPhoneContactsStore(private val db: ContactsDatabase) : PhoneContactsStore {
    private val dao get() = db.phoneDao()
    private val _version = MutableStateFlow(0L)
    override val version: Flow<Long> = _version.asStateFlow()
    private fun bump() { _version.value = _version.value + 1 }
    private fun PhoneContactRow.model(): Contact = runCatching { HearthJson.decodeFromString(Contact.serializer(), json) }.getOrElse { Contact(uid = Contact.PHONE_PREFIX + key, name = name) }
    override suspend fun all() = dao.all().map { it.model() }
    override suspend fun get(uid: String) = dao.get(uid.removePrefix(Contact.PHONE_PREFIX))?.model()
    override suspend fun replaceAll(list: List<Contact>) {
        val now = System.currentTimeMillis()
        dao.replace(list.filter { it.isPhoneOnly }.map { PhoneContactRow(it.uid.removePrefix(Contact.PHONE_PREFIX), it.shownName, HearthJson.encodeToString(Contact.serializer(), it), now) })
        bump()
    }
    override suspend fun clear() { dao.clear(); bump() }
    override suspend fun count() = dao.count()
}

class InMemoryPhoneContactsStore : PhoneContactsStore {
    private val rows = linkedMapOf<String, Contact>()
    private val _version = MutableStateFlow(0L)
    override val version: Flow<Long> = _version.asStateFlow()
    override suspend fun all() = rows.values.sortedBy { it.shownName.lowercase() }
    override suspend fun get(uid: String) = rows[uid]
    override suspend fun replaceAll(list: List<Contact>) { rows.clear(); list.filter { it.isPhoneOnly }.forEach { rows[it.uid] = it }; _version.value++ }
    override suspend fun clear() { rows.clear(); _version.value++ }
    override suspend fun count() = rows.size
}

/**
 * Reads the phone's address book through ContactsContract (READ_CONTACTS, asked at the moment of the import): one
 * [Contact] per aggregate contact, keyed by its lookup key, with names, phones, emails, addresses, company, nickname,
 * birthday and note. Starred, labels and photos are not taken.
 */
object PhoneContactsReader {
    fun read(resolver: ContentResolver): List<Contact> {
        val byId = LinkedHashMap<Long, PhoneCard>()
        resolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.LOOKUP_KEY, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val key = c.getString(1) ?: continue
                byId[c.getLong(0)] = PhoneCard(key, c.getString(2) ?: "")
            }
        }
        if (byId.isEmpty()) return emptyList()
        resolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data.CONTACT_ID, ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1, ContactsContract.Data.DATA2, ContactsContract.Data.DATA3,
                ContactsContract.Data.DATA4, ContactsContract.Data.DATA5, ContactsContract.Data.DATA7, ContactsContract.Data.DATA8, ContactsContract.Data.DATA9, ContactsContract.Data.DATA10,
                ContactsContract.Data.IS_PRIMARY, ContactsContract.Data.DATA6),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val card = byId[c.getLong(0)] ?: continue
                val mime = c.getString(1) ?: continue
                fun s(i: Int): String? = c.getString(i)?.takeIf { it.isNotBlank() }
                val primary = c.getInt(11) != 0
                when (mime) {
                    ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE ->
                        card.n = NameParts(prefix = s(5) ?: "", given = s(3) ?: "", additional = s(6) ?: "", family = s(4) ?: "", suffix = s(12) ?: "")
                    ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> s(2)?.let { card.tels += Typed(it, telType(c.getInt(3)), primary) }
                    ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> s(2)?.let { card.emails += Typed(it, emailType(c.getInt(3)), primary) }
                    ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE -> card.addresses += PostalAddress(
                        type = postalType(c.getInt(3)), street = s(5),
                        city = s(7), region = s(8), code = s(9), country = s(10), text = s(2),
                    )
                    ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> { card.org = s(2); card.title = s(5) ?: card.title }
                    ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE -> card.nickname = s(2)
                    ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE -> card.note = s(2)
                    ContactsContract.CommonDataKinds.Website.CONTENT_ITEM_TYPE -> s(2)?.let { card.urls += Typed(it) }
                    ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE ->
                        if (c.getInt(3) == ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY) card.birthday = s(2)
                }
            }
        }
        return byId.values.map { it.toContact() }.filter { it.name.isNotBlank() || it.tels.isNotEmpty() || it.emails.isNotEmpty() }
    }

    private class PhoneCard(val key: String, val display: String) {
        var n: NameParts? = null
        val tels = mutableListOf<Typed>()
        val emails = mutableListOf<Typed>()
        val addresses = mutableListOf<PostalAddress>()
        val urls = mutableListOf<Typed>()
        var org: String? = null
        var title: String? = null
        var nickname: String? = null
        var note: String? = null
        var birthday: String? = null
        fun toContact() = phoneContact(key, display, n, tels.distinctBy { it.value }, emails.distinctBy { it.value.lowercase() }, addresses, urls, org, title, nickname, note, birthday)
    }

    private fun telType(t: Int) = when (t) {
        ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE -> "cell"
        ContactsContract.CommonDataKinds.Phone.TYPE_HOME -> "home"
        ContactsContract.CommonDataKinds.Phone.TYPE_WORK, ContactsContract.CommonDataKinds.Phone.TYPE_WORK_MOBILE -> "work"
        ContactsContract.CommonDataKinds.Phone.TYPE_MAIN -> "main"
        ContactsContract.CommonDataKinds.Phone.TYPE_FAX_HOME, ContactsContract.CommonDataKinds.Phone.TYPE_FAX_WORK -> "fax"
        ContactsContract.CommonDataKinds.Phone.TYPE_PAGER -> "pager"
        else -> "other"
    }
    private fun emailType(t: Int) = when (t) {
        ContactsContract.CommonDataKinds.Email.TYPE_HOME -> "home"
        ContactsContract.CommonDataKinds.Email.TYPE_WORK -> "work"
        else -> "other"
    }
    private fun postalType(t: Int) = when (t) {
        ContactsContract.CommonDataKinds.StructuredPostal.TYPE_HOME -> "home"
        ContactsContract.CommonDataKinds.StructuredPostal.TYPE_WORK -> "work"
        else -> "other"
    }
}

/** One phone contact as the app's [Contact]: uid `phone-<lookup key>`, the whole card (nothing more to fetch). */
fun phoneContact(
    key: String, display: String, n: NameParts? = null, tels: List<Typed> = emptyList(), emails: List<Typed> = emptyList(),
    addresses: List<PostalAddress> = emptyList(), urls: List<Typed> = emptyList(), org: String? = null, title: String? = null,
    nickname: String? = null, note: String? = null, birthday: String? = null,
): Contact {
    val name = display.ifBlank { n?.let { listOf(it.prefix, it.given, it.additional, it.family, it.suffix).filter { p -> p.isNotBlank() }.joinToString(" ") } ?: "" }
    return Contact(
        uid = Contact.PHONE_PREFIX + key, name = name, n = n ?: NameParts(given = name),
        tels = tels, tel = (tels.firstOrNull { it.pref } ?: tels.firstOrNull())?.value,
        emails = emails, email = (emails.firstOrNull { it.pref } ?: emails.firstOrNull())?.value,
        addresses = addresses, urls = urls, org = org, title = title, nickname = nickname, note = note, birthday = birthday,
    )
}
