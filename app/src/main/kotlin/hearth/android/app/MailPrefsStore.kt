package hearth.android.app

import android.content.SharedPreferences
import hearth.android.core.api.Progress
import hearth.android.feature.drive.DriveFolderSaver
import hearth.android.feature.drive.DriveRepository
import hearth.android.feature.mail.DriveSaver
import hearth.android.feature.mail.MailPrefs
import hearth.android.feature.mail.SavedToDrive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream

/**
 * The mail screens' memory on this phone (0.9.0), one account's keys under its base domain: the All/Unread choice per
 * folder, the senders whose images load, the attachment folder. Detaching the account forgets them ([forget]).
 */
class MailPrefsStore(private val prefs: SharedPreferences, private val baseDomain: String) : MailPrefs {
    private fun k(what: String) = "$baseDomain|$what"
    override fun unreadOnly(mailbox: String) = prefs.getBoolean(k("unread|$mailbox"), false)
    // written at once (commit): the choice outlives an app killed right after the tap
    override fun setUnreadOnly(mailbox: String, on: Boolean) { prefs.edit().putBoolean(k("unread|$mailbox"), on).commit() }
    override fun imagesAllowed(sender: String?) = sender != null && sender.lowercase() in prefs.getStringSet(k("images"), emptySet()).orEmpty()
    override fun allowImages(sender: String) { prefs.edit().putStringSet(k("images"), prefs.getStringSet(k("images"), emptySet()).orEmpty() + sender.lowercase()).apply() }
    override fun forgetImages(sender: String) { prefs.edit().putStringSet(k("images"), prefs.getStringSet(k("images"), emptySet()).orEmpty() - sender.lowercase()).apply() }
    override fun attachmentFolder() = MailPrefs.cleanFolder(prefs.getString(k("attfolder"), null))
    override fun setAttachmentFolder(path: String) { prefs.edit().putString(k("attfolder"), MailPrefs.cleanFolder(path)).apply() }

    // the swipe actions are the phone's (one hand, one habit): kept without the base domain, so every account has them
    override fun swipeRight() = hearth.android.feature.mail.SwipeKind.of(prefs.getString("swipe|right", null), hearth.android.feature.mail.SwipeKind.ARCHIVE)
    override fun swipeLeft() = hearth.android.feature.mail.SwipeKind.of(prefs.getString("swipe|left", null), hearth.android.feature.mail.SwipeKind.TRASH)
    override fun setSwipe(right: hearth.android.feature.mail.SwipeKind, left: hearth.android.feature.mail.SwipeKind) { prefs.edit().putString("swipe|right", right.key).putString("swipe|left", left.key).commit() }

    override fun remotePolicy() = hearth.android.feature.mail.RemotePolicy.of(prefs.getString(k("remote"), null))
    override fun setRemotePolicy(p: hearth.android.feature.mail.RemotePolicy) { prefs.edit().putString(k("remote"), p.key).commit() }
    override fun trustedSenders(): List<String> = imageSenders()
    override fun showAs() = hearth.android.feature.mail.ShowAs.of(prefs.getString(k("showas"), null))
    override fun setShowAs(v: hearth.android.feature.mail.ShowAs) { prefs.edit().putString(k("showas"), v.key).commit() }

    /** The trusted senders: their remote content loads (Settings lists them). */
    fun imageSenders(): List<String> = prefs.getStringSet(k("images"), emptySet()).orEmpty().sorted()

    fun forget() { prefs.edit().apply { prefs.all.keys.filter { it.startsWith("$baseDomain|") }.forEach { remove(it) } }.apply() }
}

/**
 * Save to Drive (0.9.0): the attachment's bytes into a file in the app's cache, then into the drive folder (made when
 * missing, the name numbered when taken, big files in parts); the cache file goes either way. The progress is the
 * fetch's first half and the upload's second.
 */
class AppDriveSaver(private val drive: () -> DriveRepository, private val cacheDir: File) : DriveSaver {
    override suspend fun save(folder: String, name: String, type: String?, size: Long?, fill: suspend (OutputStream, Progress?) -> Unit, progress: Progress?): SavedToDrive {
        val dir = File(cacheDir, "to-drive").apply { mkdirs() }
        val tmp = withContext(Dispatchers.IO) { File.createTempFile("attachment", ".part", dir) }
        try {
            withContext(Dispatchers.IO) { tmp.outputStream().use { out -> fill(out) { d, t -> val total = if (t > 0) t else (size ?: 0); if (total > 0) progress?.invoke(d, total * 2) } } }
            val total = tmp.length().coerceAtLeast(1)
            val s = DriveFolderSaver(drive()).save(folder, name, type, tmp) { d, t -> val all = if (t > 0) t else total; progress?.invoke(all + d, all * 2) }
            return SavedToDrive(s.id, s.name, s.folderId, s.folder)
        } finally {
            withContext(Dispatchers.IO) { tmp.delete() }
        }
    }
}
