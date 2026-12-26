package hearth.android.core.auth

/** A failure of the sign-in machinery, in words the onboarding shows as they are. */
open class AuthException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** `api.<bd>` or `login.<bd>` did not answer like a Hearth suite. */
class NotAHearthSuite(baseDomain: String, detail: String) : AuthException("$baseDomain does not answer like a Hearth suite: $detail")

/** The suite refused the registration; [code] is the RFC's error. */
class RegistrationRefused(val code: String, description: String) : AuthException(description)

/** The refresh token is dead: the person disconnected the app on the account page, or it expired. The app signs out. */
class SignedOutByServer(message: String) : AuthException(message)
