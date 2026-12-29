package hearth.android.feature.mail

/**
 * What the mail screens remember on this phone for one account (0.9.0): the list's All/Unread choice per folder, the
 * senders whose remote images load without asking, the drive folder attachments are saved to. The app keeps them in
 * its preferences per base domain; tests use [InMemoryMailPrefs].
 */
interface MailPrefs {
    fun unreadOnly(mailbox: String): Boolean
    fun setUnreadOnly(mailbox: String, on: Boolean)
    /** Remote images of mail from [sender] (an address) load without asking. */
    fun imagesAllowed(sender: String?): Boolean
    fun allowImages(sender: String)
    fun forgetImages(sender: String)
    /** The drive folder "Save to Drive" stores attachments in: a path under the top folder, "Email Attachments" unless set. */
    fun attachmentFolder(): String
    fun setAttachmentFolder(path: String)
    /** What a swipe to the right / to the left does on a row of the mail list (0.12.0; the phone's choice, every account). */
    fun swipeRight(): SwipeKind = SwipeKind.ARCHIVE
    fun swipeLeft(): SwipeKind = SwipeKind.TRASH
    fun setSwipe(right: SwipeKind, left: SwipeKind) {}

    companion object {
        const val DEFAULT_ATTACHMENT_FOLDER = "Email Attachments"

        /** "  /A//B/ " -> "A/B"; blank -> the default. Names with only dots are dropped (no climbing out of the drive). */
        fun cleanFolder(path: String?): String =
            path.orEmpty().split('/').map { it.trim() }.filter { it.isNotEmpty() && it != "." && it != ".." }.joinToString("/").ifEmpty { DEFAULT_ATTACHMENT_FOLDER }
    }
}

class InMemoryMailPrefs : MailPrefs {
    private val unread = mutableSetOf<String>()
    private val senders = mutableSetOf<String>()
    private var folder = MailPrefs.DEFAULT_ATTACHMENT_FOLDER
    override fun unreadOnly(mailbox: String) = mailbox in unread
    override fun setUnreadOnly(mailbox: String, on: Boolean) { if (on) unread += mailbox else unread -= mailbox }
    override fun imagesAllowed(sender: String?) = sender != null && sender.lowercase() in senders
    override fun allowImages(sender: String) { senders += sender.lowercase() }
    override fun forgetImages(sender: String) { senders -= sender.lowercase() }
    override fun attachmentFolder() = folder
    override fun setAttachmentFolder(path: String) { folder = MailPrefs.cleanFolder(path) }
    private var right = SwipeKind.ARCHIVE
    private var left = SwipeKind.TRASH
    override fun swipeRight() = right
    override fun swipeLeft() = left
    override fun setSwipe(right: SwipeKind, left: SwipeKind) { this.right = right; this.left = left }
}

/**
 * What a swipe on a mail row does (0.12.0, Settings > Mail on this phone > Swipe actions): defaults right = Archive,
 * left = Trash, as on iOS.
 */
enum class SwipeKind(val key: String, val label: String) {
    ARCHIVE("archive", "Archive"), TRASH("trash", "Trash"), READ("read", "Read / unread"), FLAG("flag", "Star / unstar"), NONE("none", "Nothing");
    companion object { fun of(key: String?, default: SwipeKind): SwipeKind = entries.firstOrNull { it.key == key } ?: default }
}
