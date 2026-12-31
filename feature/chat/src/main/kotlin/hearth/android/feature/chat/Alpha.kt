package hearth.android.feature.chat

/**
 * The alpha notice (Gardner, 2026-12-30/31: chat goes to a few friendly people as ALPHA). The banner's sentence and
 * the link's words are the core's constants (`alphaNotice()`, `alphaLink()`: one constant reused verbatim by the web
 * client, hearth-cli and both apps); the short page behind the link is the web client's ALPHA_PAGE
 * (hearth: contrib/chat-web/src/alpha.js), word for word ("browser or phone" as there).
 */
object AlphaPage {
    const val TITLE = "What \"alpha\" means for Hearth Chat"
    const val INTRO = "Alpha means a few friendly people use chat early, while it is still being built. Use it for messages you can afford to lose."
    const val RISKS_HEADING = "What may go wrong"
    val RISKS = listOf(
        "Messages can be lost. If you forget your chat passcode, the messages on that browser or phone cannot be read again.",
        "A new version may need a reset: your conversations on a device may have to start over between versions.",
        "Nobody can recover your messages for you. The server never has your passcode or a key to your messages, so the people who run it cannot bring them back.",
        "No outside security review has been done yet. Until one is, treat chat as a preview.",
        "Things can change or break without notice.",
    )
    const val FACTS_HEADING = "What is already true"
    val FACTS = listOf(
        "Chat is end-to-end encrypted: only the people in a conversation can read it.",
        "The server holds only encrypted messages (ciphertext) it has no key for. It never sees what you write, a conversation’s name, or a reaction.",
        "Your messages are also encrypted on each device, under your passcode.",
    )
    /** The fallback words, should the core not answer (they are the core's constants of 0.1.0). */
    const val NOTICE_FALLBACK = "Hearth Chat is alpha software. Use it at your own risk: messages can be lost, and it can change or break without notice."
    const val LINK_FALLBACK = "What does alpha mean?"
}
