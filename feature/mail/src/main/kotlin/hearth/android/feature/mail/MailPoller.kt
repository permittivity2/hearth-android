package hearth.android.feature.mail

import hearth.android.core.api.MailHeader

/** A message the poll found since the last look. */
data class NewMessage(val mailbox: String, val header: MailHeader)

data class PollOutcome(val newMessages: List<NewMessage>, val firstRun: Boolean = false, val how: String)

/**
 * Looks for new mail in the folders asked (INBOX by default). With `mail-changes` on the suite it asks for what
 * changed since the stored cursor and keeps the new cursor; without it, it reads the newest [fallbackLimit] headers
 * with `mail-list` and compares UIDs with the newest it had. The first run of a folder sets the bookmark and reports
 * nothing (an install is not forty notifications). Unseen messages newer than the bookmark are the new ones; the
 * cache gets them so the list shows them before it refreshes.
 */
class MailPoller(private val repo: MailRepository, private val fallbackLimit: Int = 20) {

    suspend fun poll(mailboxes: List<String> = listOf("INBOX")): PollOutcome =
        if (repo.hasChanges) pollChanges(mailboxes) else pollLists(mailboxes)

    private suspend fun pollChanges(mailboxes: List<String>): PollOutcome {
        val states = mailboxes.associateWith { repo.cache.pollState(it) }
        val cursor = states.values.firstNotNullOfOrNull { it?.cursor }
        val firstRun = states.values.all { it == null }
        val answer = repo.changes(since = cursor, mailboxes = mailboxes)
        val found = mutableListOf<NewMessage>()
        for (box in answer.mailboxes) {
            val state = states[box.name]
            val validityChanged = state?.uidvalidity != null && box.uidvalidity != null && state.uidvalidity != box.uidvalidity
            val lastUid = if (validityChanged) 0L else state?.lastUid ?: 0L
            val present = box.changed.filterNot { it.gone }
            // the counts feed the account switcher's unread numbers for accounts not on the screen
            val total = box.total; val unseen = box.unseen
            if (total != null && unseen != null) runCatching { repo.cache.setCounts(box.name, total, unseen) }
            repo.cache.addHeaders(box.name, present.map { it.asHeader() })
            box.changed.filter { it.gone }.forEach { repo.cache.remove(box.name, it.uid) }
            if (state != null && !validityChanged) found += present.filter { it.uid > lastUid && !it.isSeen }.map { NewMessage(box.name, it.asHeader()) }
            val newest = maxOf(lastUid, present.maxOfOrNull { it.uid } ?: 0L, (box.uidnext ?: 1L) - 1)
            repo.cache.putPollState(PollState(box.name, newest, answer.cursor ?: cursor, box.uidvalidity))
        }
        // a folder the answer left out keeps its bookmark but takes the new cursor
        for (name in mailboxes) if (answer.mailboxes.none { it.name == name }) repo.cache.putPollState(PollState(name, states[name]?.lastUid ?: 0L, answer.cursor ?: cursor, states[name]?.uidvalidity))
        return PollOutcome(found, firstRun, how = "mail-changes")
    }

    private suspend fun pollLists(mailboxes: List<String>): PollOutcome {
        val found = mutableListOf<NewMessage>()
        var firstRun = false
        for (name in mailboxes) {
            val state = repo.cache.pollState(name)
            val page = repo.newest(name, limit = fallbackLimit)
            repo.cache.addHeaders(name, page.items)
            val newest = page.items.maxOfOrNull { it.uid } ?: 0L
            if (state == null) { firstRun = true } else found += page.items.filter { it.uid > state.lastUid && !it.flags.seen }.map { NewMessage(name, it) }
            repo.cache.putPollState(PollState(name, maxOf(newest, state?.lastUid ?: 0L)))
        }
        return PollOutcome(found, firstRun, how = "mail-list")
    }
}
