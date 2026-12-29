package hearth.android.feature.mail

import hearth.android.core.api.MailHeader
import hearth.android.core.api.Mailbox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * What the phone just did to the mail, said at once so every screen shows it before the suite answers: a message read
 * or unread, flagged, moved, archived, trashed. The list applies each event to what it shows ([applyEvent]); the
 * repository then asks the suite and says [MailEvent.Confirmed], or puts things back with [MailEvent.RolledBack] and the
 * suite's sentence.
 */
sealed interface MailEvent {
    /** Seen or flagged changed on [uids]; [unseenDelta] moves the folder's unread count (-1 per message read). */
    data class Flags(val mailbox: String, val uids: Set<Long>, val seen: Boolean? = null, val flagged: Boolean? = null, val unseenDelta: Int = 0) : MailEvent
    /** [uids] left [mailbox] for [to] (null: deleted for good); [unseen] of them were unread. [op] names the change. */
    data class Removed(val op: Long, val mailbox: String, val uids: Set<Long>, val to: String?, val unseen: Int) : MailEvent
    /** The suite did what [op] said; [undo] when the change can be taken back (a move whose new uids the suite told). */
    data class Confirmed(val op: Long, val notice: String? = null, val undo: UndoMove? = null) : MailEvent
    /** Messages are back in [mailbox] (an Undo): [headers] carry the uids they have there now. */
    data class Restored(val mailbox: String, val headers: List<MailHeader>, val from: String?) : MailEvent
    /** The suite refused [op] for [uids] (all or some): they come back, with the reason. */
    data class RolledBack(val op: Long, val uids: Set<Long>, val reason: String) : MailEvent
    /** A sentence for the person (a flag change the suite refused). */
    data class Failed(val reason: String) : MailEvent
}

/** A removal the suite has not confirmed: the rows it took off the list, to put back if it is refused. */
data class PendingRemoval(val mailbox: String, val to: String?, val headers: List<MailHeader>, val unseen: Int, val uids: Set<Long> = headers.map { it.uid }.toSet())

/** A move the suite confirmed, said so it can be taken back: [moved] = the uid each message had in [from] -> its uid in [to]. */
data class UndoMove(val from: String, val to: String, val moved: Map<Long, Long>)

/** The snackbar's offer after a move (0.11.0): [text] ("Archived") with Undo; [headers] are the rows as they were. */
data class UndoOffer(val op: Long, val text: String, val undo: UndoMove, val headers: List<MailHeader>)

/**
 * The bus the mail screens share, and a scope that outlives them: a message moved from its own screen is confirmed
 * after that screen has closed. One per app (the graph holds it).
 */
class MailLive(val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)) {
    private val _events = MutableSharedFlow<MailEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<MailEvent> = _events.asSharedFlow()
    private val ops = AtomicLong(0)

    fun nextOp(): Long = ops.incrementAndGet()
    fun emit(event: MailEvent) { _events.tryEmit(event) }
    fun launch(block: suspend CoroutineScope.() -> Unit): Job = scope.launch(block = block)
}

/** A swipe's read/unread or star change (0.12.0), offered back: [seen]/[flagged] are the values Undo puts back. */
data class FlipUndo(val op: Long, val text: String, val uid: Long, val seen: Boolean? = null, val flagged: Boolean? = null)

/** The Trash by its role, else a folder named Trash; null when the account has none yet (the suite makes it on the first trash). */
fun trashFolder(mailboxes: List<Mailbox>): String? =
    mailboxes.firstOrNull { it.role.equals("trash", ignoreCase = true) }?.name ?: mailboxes.firstOrNull { it.name.equals("Trash", ignoreCase = true) }?.name

/** Where Archive goes: the folder the server flags as the archive, else one named Archive (the suite makes it on the first move). */
fun archiveFolder(mailboxes: List<Mailbox>): String =
    mailboxes.firstOrNull { it.role.equals("archive", ignoreCase = true) }?.name
        ?: mailboxes.firstOrNull { it.name.equals("Archive", ignoreCase = true) }?.name
        ?: "Archive"

private fun List<Mailbox>.adjust(name: String?, messages: Long, unseen: Long): List<Mailbox> =
    if (name == null) this else map { b -> if (b.name == name) b.copy(messages = (b.messages + messages).coerceAtLeast(0), unseen = (b.unseen + unseen).coerceAtLeast(0)) else b }

/** The list's view after [e]: rows, counts and the removals still waiting for the suite. */
fun MailListState.applyEvent(e: MailEvent): MailListState = when (e) {
    is MailEvent.Flags -> copy(
        items = if (e.mailbox != mailbox) items else items.map { h ->
            if (h.uid in e.uids) h.copy(flags = h.flags.copy(seen = e.seen ?: h.flags.seen, flagged = e.flagged ?: h.flags.flagged)) else h
        },
        mailboxes = mailboxes.adjust(e.mailbox, 0, e.unseenDelta.toLong()),
    )
    is MailEvent.Removed -> {
        val here = e.mailbox == mailbox
        val gone = if (here) items.filter { it.uid in e.uids } else emptyList()
        val n = e.uids.size.toLong()
        copy(
            items = if (here) items.filterNot { it.uid in e.uids } else items,
            total = if (here) (total - gone.size).coerceAtLeast(0) else total,
            selected = selected - e.uids,
            mailboxes = mailboxes.adjust(e.mailbox, -n, -e.unseen.toLong()).adjust(e.to, n, e.unseen.toLong()),
            pending = pending + (e.op to PendingRemoval(e.mailbox, e.to, gone, e.unseen, e.uids)),
        )
    }
    is MailEvent.Confirmed -> {
        val p = pending[e.op]
        // the uids gone for good from their folder: an answer of the suite asked before the move never brings them back
        val goneNow = if (p == null) gone else gone + (p.mailbox to (gone[p.mailbox].orEmpty() + p.uids))
        val offer = if (e.undo != null && p != null && p.headers.isNotEmpty()) UndoOffer(e.op, e.notice ?: "Moved to ${e.undo.to}", e.undo, p.headers) else null
        copy(pending = pending - e.op, gone = goneNow, undo = offer ?: undo, notice = if (offer != null) notice else e.notice ?: notice)
    }
    is MailEvent.Restored -> {
        val here = e.mailbox == mailbox
        val n = e.headers.size.toLong()
        val unseenBack = e.headers.count { !it.flags.seen }.toLong()
        copy(
            items = if (here) (items + e.headers.filter { b -> items.none { it.uid == b.uid } }).sortedByDescending { it.uid } else items,
            total = if (here) total + e.headers.size else total,
            mailboxes = mailboxes.adjust(e.mailbox, n, unseenBack).adjust(e.from, -n, -unseenBack),
            // the list keeps its place by row, so a row put back above the first one shown would stay out of sight
            restored = if (here) e.headers.maxOfOrNull { it.uid } ?: restored else restored,
        )
    }
    is MailEvent.RolledBack -> {
        val p = pending[e.op]
        if (p == null) copy(error = e.reason)
        else {
            val back = p.headers.filter { it.uid in e.uids }
            val n = e.uids.size.toLong()
            // rows the list never showed (a message moved from its own screen): the count the change carried
            val unseenBack = if (p.headers.isEmpty()) p.unseen else back.count { !it.flags.seen }
            copy(
                items = if (p.mailbox == mailbox) (items + back.filter { b -> items.none { it.uid == b.uid } }).sortedByDescending { it.uid } else items,
                total = if (p.mailbox == mailbox) total + back.size else total,
                mailboxes = mailboxes.adjust(p.mailbox, n, unseenBack.toLong()).adjust(p.to, -n, -unseenBack.toLong()),
                pending = pending - e.op,
                notice = e.reason,
            )
        }
    }
    is MailEvent.Failed -> copy(notice = e.reason)
}

/** A fresh answer of the suite, without the rows the phone has moved away and the suite not yet confirmed. */
fun MailListState.withoutPending(headers: List<MailHeader>): List<MailHeader> {
    val away = pending.values.filter { it.mailbox == mailbox }.flatMap { p -> p.uids }.toSet() + gone[mailbox].orEmpty()
    return if (away.isEmpty()) headers else headers.filterNot { it.uid in away }
}

// ---- selection (a long press starts it, taps add and take away) ----

fun MailListState.toggleSelected(uid: Long): MailListState = copy(selected = if (uid in selected) selected - uid else selected + uid)
fun MailListState.clearSelection(): MailListState = copy(selected = emptySet())
/** The selected rows as the list shows them (a row gone from the list is out of the selection). */
fun MailListState.selectedHeaders(): List<MailHeader> = items.filter { it.uid in selected }
