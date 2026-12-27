package hearth.android.feature.mail

/** One attached account as the background check sees it: [key] its base domain, [address] what a notification names. */
data class PolledAccount(val key: String, val address: String, val repo: MailRepository)

/** What the check found for one account: the outcome, or the reason it could not ask. */
data class AccountPoll(val account: PolledAccount, val outcome: PollOutcome? = null, val error: Throwable? = null) {
    val newMessages: List<NewMessage> get() = outcome?.newMessages ?: emptyList()
}

/**
 * The background check over every attached account, not only the one on the screen: each account is asked on its own
 * (its own suite, its own bookmarks), one that cannot be reached does not stop the others. [prepare] runs first for
 * each (the app loads the account's ability index there when it has none yet).
 */
object PollAll {
    suspend fun run(accounts: List<PolledAccount>, prepare: suspend (PolledAccount) -> Unit = {}): List<AccountPoll> =
        accounts.map { a ->
            try {
                prepare(a)
                AccountPoll(a, outcome = MailPoller(a.repo).poll())
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                AccountPoll(a, error = e)
            }
        }

    /** Retry the whole run later only when no account answered (one suite down is not a reason to ask the others again). */
    fun shouldRetry(results: List<AccountPoll>): Boolean = results.isNotEmpty() && results.all { it.error != null }
}
