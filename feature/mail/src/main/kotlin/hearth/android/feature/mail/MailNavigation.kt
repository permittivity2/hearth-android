package hearth.android.feature.mail

import android.net.Uri
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import hearth.android.core.api.Downloader

/** The mail tab's routes inside the home graph. */
object MailRoutes {
    const val LIST = "mail"
    const val MESSAGE = "mail/message/{mailbox}/{uid}"
    const val COMPOSE = "mail/compose?to={to}&cc={cc}&subject={subject}&text={text}&inReplyTo={inReplyTo}"
    fun message(mailbox: String, uid: Long) = "mail/message/${Uri.encode(mailbox)}/$uid"
    fun compose(seed: ComposeSeed = ComposeSeed()) =
        "mail/compose?to=${Uri.encode(seed.to)}&cc=${Uri.encode(seed.cc)}&subject=${Uri.encode(seed.subject)}&text=${Uri.encode(seed.text)}&inReplyTo=${Uri.encode(seed.inReplyTo ?: "")}"
}

fun NavGraphBuilder.mailGraph(nav: NavController, repo: MailRepository, downloader: Downloader, onOpenFile: (String, String?) -> Unit) {
    composable(MailRoutes.LIST) {
        MailListScreen(repo, onOpen = { mailbox, uid -> nav.navigate(MailRoutes.message(mailbox, uid)) }, onCompose = { nav.navigate(MailRoutes.compose()) })
    }
    composable(MailRoutes.MESSAGE, arguments = listOf(navArgument("mailbox") { type = NavType.StringType }, navArgument("uid") { type = NavType.LongType })) { entry ->
        val mailbox = entry.arguments?.getString("mailbox") ?: "INBOX"
        val uid = entry.arguments?.getLong("uid") ?: 0L
        MessageScreen(repo, downloader, mailbox, uid, onBack = { nav.popBackStack() }, onReply = { seed -> nav.navigate(MailRoutes.compose(seed)) }, onOpenFile = onOpenFile)
    }
    composable(MailRoutes.COMPOSE, arguments = listOf("to", "cc", "subject", "text", "inReplyTo").map { navArgument(it) { type = NavType.StringType; defaultValue = "" } }) { entry ->
        val a = entry.arguments
        val seed = ComposeSeed(to = a?.getString("to") ?: "", cc = a?.getString("cc") ?: "", subject = a?.getString("subject") ?: "", text = a?.getString("text") ?: "", inReplyTo = a?.getString("inReplyTo")?.takeIf { it.isNotBlank() })
        ComposeScreen(repo, seed, onDone = { nav.popBackStack() }, onBack = { nav.popBackStack() })
    }
}
