package hearth.android.app

import hearth.android.feature.contacts.Contact
import hearth.android.feature.mail.DeviceRecipientSource
import hearth.android.feature.mail.RecipientCandidate
import hearth.android.feature.mail.RecipientOrigin
import hearth.android.feature.mail.RecipientRanking

/**
 * 0.16.0: the app's copy of the Hearth address book (the contacts tab's Room copy, the server's cards) as recipient
 * suggestions when the suite cannot be asked. Server data kept on the phone, never anything of the phone's own.
 */
class CachedBookRecipients(private val cards: suspend () -> List<Contact>) : DeviceRecipientSource {
    override suspend fun find(query: String, limit: Int): List<RecipientCandidate> =
        cards().filterNot { it.isPhoneOnly || it.trashed != null }.flatMap { c ->
            (c.emails.map { it.value } + listOfNotNull(c.email)).map { it.trim() }.filter { '@' in it }.distinctBy { it.lowercase() }
                .map { a -> RecipientCandidate(address = a, name = c.name, origin = RecipientOrigin.CONTACT, starred = c.starred) }
        }.filter { RecipientRanking.matchTier(query, it) != null }.take(limit * 3)
}
