package hearth.android.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import hearth.android.feature.contacts.PhoneContactsStore
import hearth.android.feature.mail.DeviceRecipientSource
import hearth.android.feature.mail.RecipientCandidate
import hearth.android.feature.mail.RecipientOrigin
import hearth.android.feature.mail.RecipientRanking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 0.15.0: the contacts imported into the app ("On this phone only") as recipient suggestions. Matched here, on the
 * phone, against what was typed; nothing of them goes to the suite, into a request or into a log.
 */
class ImportedPhoneRecipients(private val store: suspend () -> PhoneContactsStore) : DeviceRecipientSource {
    override suspend fun find(query: String, limit: Int): List<RecipientCandidate> {
        val all = store().all()
        return all.flatMap { c ->
            (c.emails.map { it.value } + listOfNotNull(c.email)).map { it.trim() }.filter { '@' in it }.distinctBy { it.lowercase() }
                .map { a -> RecipientCandidate(address = a, name = c.name.ifBlank { c.nickname.orEmpty() }, origin = RecipientOrigin.PHONE) }
        }.filter { RecipientRanking.matchTier(query, it) != null }.take(limit * 3)
    }
}

/**
 * 0.15.0: the phone's own live address book (ContactsContract merges Google, Samsung and the SIM's accounts) as recipient
 * suggestions, only while Settings' "Suggest from my phone's contacts" is on and READ_CONTACTS is granted. The phone's
 * contacts provider answers the typed text on the phone; nothing leaves it.
 */
class OsContactsRecipients(private val context: Context, private val enabled: () -> Boolean) : DeviceRecipientSource {
    override suspend fun find(query: String, limit: Int): List<RecipientCandidate> {
        if (!enabled() || !granted(context)) return emptyList()
        val q = query.trim().takeIf { it.isNotEmpty() } ?: return emptyList()
        return withContext(Dispatchers.IO) {
            val out = mutableListOf<RecipientCandidate>()
            runCatching {
                val uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Email.CONTENT_FILTER_URI, Uri.encode(q))
                context.contentResolver.query(
                    uri,
                    arrayOf(ContactsContract.CommonDataKinds.Email.ADDRESS, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
                    null, null, null,
                )?.use { c ->
                    while (c.moveToNext() && out.size < limit * 3) {
                        val a = c.getString(0)?.trim()?.takeIf { '@' in it } ?: continue
                        out += RecipientCandidate(address = a, name = c.getString(1).orEmpty(), origin = RecipientOrigin.PHONE, matchedBySource = true)
                    }
                }
            }
            out
        }
    }

    companion object {
        fun granted(context: Context): Boolean = context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
    }
}
