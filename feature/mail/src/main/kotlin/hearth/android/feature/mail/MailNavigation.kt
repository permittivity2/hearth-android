package hearth.android.feature.mail

import android.net.Uri
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import androidx.compose.runtime.collectAsState
import hearth.android.core.api.Downloader
import hearth.android.core.api.MailAttachment

/** "id|size|name" -> a DriveAttachment (the name may hold a '|'). */
fun parsePickedDriveFile(s: String): DriveAttachment? {
    val parts = s.split('|', limit = 3)
    val id = parts.getOrNull(0)?.toLongOrNull() ?: return null
    return DriveAttachment(id, parts.getOrNull(2) ?: "file", parts.getOrNull(1)?.toLongOrNull())
}

/** The mail tab's routes inside the home graph. */
object MailRoutes {
    const val LIST = "mail"
    const val MESSAGE = "mail/message/{mailbox}/{uid}"
    const val COMPOSE = "mail/compose?to={to}&cc={cc}&subject={subject}&text={text}&inReplyTo={inReplyTo}&from={from}&draftUid={draftUid}&bcc={bcc}"
    const val OUTBOX = "mail/outbox"
    /** The key under which a drive picker hands a picked file back to the compose screen: "id|size|name". */
    const val PICKED_DRIVE_FILE = "picked_drive_file"
    fun message(mailbox: String, uid: Long) = "mail/message/${Uri.encode(mailbox)}/$uid"
    fun compose(seed: ComposeSeed = ComposeSeed()) =
        "mail/compose?to=${Uri.encode(seed.to)}&cc=${Uri.encode(seed.cc)}&subject=${Uri.encode(seed.subject)}&text=${Uri.encode(seed.text)}&inReplyTo=${Uri.encode(seed.inReplyTo ?: "")}" +
            "&from=${Uri.encode(seed.from ?: "")}&draftUid=${seed.draftUid ?: ""}&bcc=${Uri.encode(seed.bcc)}"
}

fun NavGraphBuilder.mailGraph(
    nav: NavController,
    repo: MailRepository,
    downloader: Downloader,
    onOpenFile: (String, String?) -> Unit,
    /** Asks the app to run the outbox now (a WorkManager job). */
    enqueueSend: () -> Unit = {},
    /** The route of a drive file picker that answers through [MailRoutes.PICKED_DRIVE_FILE]; null without a drive. */
    driveFilePickerRoute: String? = null,
    /** Opens an image or PDF attachment in the app's quick view; null: every attachment is saved. */
    onViewAttachment: ((mailbox: String, uid: Long, attachment: MailAttachment) -> Unit)? = null,
    /** The app's account switcher, shown right of the folder's name in the list's bar; null: none. */
    accountControl: (@androidx.compose.runtime.Composable (androidx.compose.ui.Modifier) -> Unit)? = null,
    /** The active account's invite box, shown under the list's title; null: none (a suite without invites). */
    invites: hearth.android.core.ui.InviteBoxModel? = null,
) {
    composable(MailRoutes.LIST) {
        MailListScreen(repo, onOpen = { mailbox, uid -> nav.navigate(MailRoutes.message(mailbox, uid)) }, onCompose = { nav.navigate(MailRoutes.compose()) }, onOutbox = { nav.navigate(MailRoutes.OUTBOX) }, accountControl = accountControl, invites = invites)
    }
    composable(MailRoutes.OUTBOX) { OutboxScreen(repo, onBack = { nav.popBackStack() }, enqueueSend = enqueueSend, onEdit = { seed -> nav.navigate(MailRoutes.compose(seed)) }) }
    composable(MailRoutes.MESSAGE, arguments = listOf(navArgument("mailbox") { type = NavType.StringType }, navArgument("uid") { type = NavType.LongType })) { entry ->
        val mailbox = entry.arguments?.getString("mailbox") ?: "INBOX"
        val uid = entry.arguments?.getLong("uid") ?: 0L
        MessageScreen(repo, downloader, mailbox, uid, onBack = { nav.popBackStack() }, onReply = { seed -> nav.navigate(MailRoutes.compose(seed)) }, onOpenFile = onOpenFile,
            onView = onViewAttachment?.let { v -> { a -> v(mailbox, uid, a) } })
    }
    composable(MailRoutes.COMPOSE, arguments = listOf("to", "cc", "subject", "text", "inReplyTo", "from", "draftUid", "bcc").map { navArgument(it) { type = NavType.StringType; defaultValue = "" } }) { entry ->
        val a = entry.arguments
        val seed = ComposeSeed(to = a?.getString("to") ?: "", cc = a?.getString("cc") ?: "", subject = a?.getString("subject") ?: "", text = a?.getString("text") ?: "", inReplyTo = a?.getString("inReplyTo")?.takeIf { it.isNotBlank() },
            from = a?.getString("from")?.takeIf { it.isNotBlank() }, draftUid = a?.getString("draftUid")?.toLongOrNull(), bcc = a?.getString("bcc") ?: "")
        val picked = entry.savedStateHandle.getStateFlow<String?>(MailRoutes.PICKED_DRIVE_FILE, null).collectAsState().value?.let { parsePickedDriveFile(it) }
        ComposeScreen(repo, seed, onDone = { nav.popBackStack() }, onBack = { nav.popBackStack() }, enqueueSend = enqueueSend,
            onPickDriveFile = driveFilePickerRoute?.let { route -> { nav.navigate(route) } },
            pickedDriveFile = picked, onPickedTaken = { entry.savedStateHandle[MailRoutes.PICKED_DRIVE_FILE] = null })
    }
}
