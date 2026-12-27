package hearth.android.core.ui

import android.content.Context
import android.content.Intent

/** The text the share sheet carries for a link or a note: the subject line apart, the text itself. */
fun shareTextIntent(text: String, subject: String? = null): Intent =
    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).apply { if (!subject.isNullOrBlank()) putExtra(Intent.EXTRA_SUBJECT, subject) }

/** Opens Android's share sheet with [text] (a link, a note); [title] heads the sheet. */
fun shareText(context: Context, text: String, subject: String? = null, title: String = "Share") {
    context.startActivity(Intent.createChooser(shareTextIntent(text, subject), title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
