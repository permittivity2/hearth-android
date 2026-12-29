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
    const val COMPOSE = "mail/compose?to={to}&cc={cc}&subject={subject}&text={text}&inReplyTo={inReplyTo}&from={from}&draftUid={draftUid}&bcc={bcc}&chosen={chosen}&att={att}"
    /** 0.14.0, View source: the message as stored, or one part of it (`part`: an attached message or a text part). */
    const val SOURCE = "mail/source/{mailbox}/{uid}?part={part}&name={name}&type={type}"
    const val OUTBOX = "mail/outbox"
    /** The key under which a drive picker hands a picked file back to the compose screen: "id|size|name". */
    const val PICKED_DRIVE_FILE = "picked_drive_file"
    fun message(mailbox: String, uid: Long) = "mail/message/${Uri.encode(mailbox)}/$uid"
    fun compose(seed: ComposeSeed = ComposeSeed()) =
        "mail/compose?to=${Uri.encode(seed.to)}&cc=${Uri.encode(seed.cc)}&subject=${Uri.encode(seed.subject)}&text=${Uri.encode(seed.text)}&inReplyTo=${Uri.encode(seed.inReplyTo ?: "")}" +
            "&from=${Uri.encode(seed.from ?: "")}&draftUid=${seed.draftUid ?: ""}&bcc=${Uri.encode(seed.bcc)}&chosen=${if (seed.fromChosen) "1" else ""}" +
            "&att=${Uri.encode(SeedAttachments.encode(seed.attachments))}"
    fun source(mailbox: String, uid: Long, partId: String? = null, name: String = "", type: String = "") =
        "mail/source/${Uri.encode(mailbox)}/$uid?part=${Uri.encode(partId ?: "")}&name=${Uri.encode(name)}&type=${Uri.encode(type)}"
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
    /** A footer's "Add this to your calendar" (0.8.0): the app's new-event form; null: the link opens as a suite page. */
    onAddToCalendar: ((hearth.android.core.api.MailMessage) -> Unit)? = null,
    /** A link to another page of the account's suite: an in-app page; null: the browser. */
    onSuitePage: ((String) -> Unit)? = null,
    /** Settings' block list. */
    onManageBlocked: (() -> Unit)? = null,
    /** Save to Drive (0.9.0); null without a drive. */
    driveSaver: DriveSaver? = null,
    /** A drive folder opened after a save (its id, null the top; its name). */
    onOpenDriveFolder: ((Long?, String) -> Unit)? = null,
    /** The long press's Add to Notes and calendar entry (0.9.0). */
    actions: MessageActions = MessageActions(),
    /** 0.14.0: an image part (by its id, through mail-part) in the app's quick view; null: Open with. */
    onViewPart: ((mailbox: String, uid: Long, part: hearth.android.core.api.MailPart) -> Unit)? = null,
) {
    composable(MailRoutes.LIST) {
        MailListScreen(repo, onOpen = { mailbox, uid -> nav.navigate(MailRoutes.message(mailbox, uid)) }, onCompose = { nav.navigate(MailRoutes.compose()) }, onOutbox = { nav.navigate(MailRoutes.OUTBOX) }, accountControl = accountControl, invites = invites, actions = actions)
    }
    composable(MailRoutes.OUTBOX) { OutboxScreen(repo, onBack = { nav.popBackStack() }, enqueueSend = enqueueSend, onEdit = { seed -> nav.navigate(MailRoutes.compose(seed)) }) }
    composable(MailRoutes.MESSAGE, arguments = listOf(navArgument("mailbox") { type = NavType.StringType }, navArgument("uid") { type = NavType.LongType })) { entry ->
        val mailbox = entry.arguments?.getString("mailbox") ?: "INBOX"
        val uid = entry.arguments?.getLong("uid") ?: 0L
        MessageScreen(repo, downloader, mailbox, uid, onBack = { nav.popBackStack() }, onReply = { seed -> nav.navigate(MailRoutes.compose(seed)) }, onOpenFile = onOpenFile,
            onView = onViewAttachment?.let { v -> { a -> v(mailbox, uid, a) } }, onAddToCalendar = onAddToCalendar, onSuitePage = onSuitePage, onManageBlocked = onManageBlocked,
            driveSaver = driveSaver, onOpenDriveFolder = onOpenDriveFolder,
            onSource = { partId, name, type -> nav.navigate(MailRoutes.source(mailbox, uid, partId, name, type)) },
            onViewPart = onViewPart?.let { v -> { p -> v(mailbox, uid, p) } })
    }
    composable(MailRoutes.SOURCE, arguments = listOf(navArgument("mailbox") { type = NavType.StringType }, navArgument("uid") { type = NavType.LongType }) +
        listOf("part", "name", "type").map { navArgument(it) { type = NavType.StringType; defaultValue = "" } }) { entry ->
        val a = entry.arguments
        val partId = a?.getString("part")?.takeIf { it.isNotBlank() }
        SourceScreen(repo, a?.getString("mailbox") ?: "INBOX", a?.getLong("uid") ?: 0L, partId, a?.getString("name")?.takeIf { it.isNotBlank() } ?: "message.eml",
            a?.getString("type")?.takeIf { it.isNotBlank() }, onBack = { nav.popBackStack() })
    }
    composable(MailRoutes.COMPOSE, arguments = listOf("to", "cc", "subject", "text", "inReplyTo", "from", "draftUid", "bcc", "chosen", "att").map { navArgument(it) { type = NavType.StringType; defaultValue = "" } }) { entry ->
        val a = entry.arguments
        val seed = ComposeSeed(to = a?.getString("to") ?: "", cc = a?.getString("cc") ?: "", subject = a?.getString("subject") ?: "", text = a?.getString("text") ?: "", inReplyTo = a?.getString("inReplyTo")?.takeIf { it.isNotBlank() },
            from = a?.getString("from")?.takeIf { it.isNotBlank() }, draftUid = a?.getString("draftUid")?.toLongOrNull(), bcc = a?.getString("bcc") ?: "",
            fromChosen = a?.getString("chosen") == "1", attachments = SeedAttachments.decode(a?.getString("att")))
        val picked = entry.savedStateHandle.getStateFlow<String?>(MailRoutes.PICKED_DRIVE_FILE, null).collectAsState().value?.let { parsePickedDriveFile(it) }
        ComposeScreen(repo, seed, onDone = { nav.popBackStack() }, onBack = { nav.popBackStack() }, enqueueSend = enqueueSend,
            onPickDriveFile = driveFilePickerRoute?.let { route -> { nav.navigate(route) } },
            pickedDriveFile = picked, onPickedTaken = { entry.savedStateHandle[MailRoutes.PICKED_DRIVE_FILE] = null })
    }
}
