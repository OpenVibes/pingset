package com.openvibes.pingset.data

/** What an admin can switch on for somebody, as the server calls it. Everything else needs [CHAT]. */
object Feature {
    const val CHAT = "chat"
    const val PEOPLE = "people"
    const val GROUPS = "groups"
    const val AGENTS = "agents"
    const val SUMMARIES = "summaries"
}

/** Nobody asked yet, or a server from before rights: nothing is hidden. */
fun User?.may(feature: String): Boolean = this == null || admin || features == null || feature in features

/** Made an account, but an admin has to let them in first. Anybody else's `status` is the line they show others. */
val User.waits: Boolean get() = !admin && features?.isEmpty() == true && status == "waiting"

fun sameRights(a: User?, b: User?): Boolean =
    a?.admin == b?.admin && a?.features?.toSet() == b?.features?.toSet() && a?.waits == b?.waits

/** Why there are no chats to show, in plain words. */
fun noAccessText(user: User): Pair<String, String> =
    if (user.waits) "Waiting for an admin" to "Your account is made. An admin of this server has to let you in, then your chats open here."
    else "Chats are switched off" to "Your account works, but chats and calls aren't switched on for it. An admin of this server can do that."

/** The web app's page for the accounts here (admins) or for one's own. */
fun accountPage(server: String, admin: Boolean): String = server + if (admin) "/app/#/settings/people" else "/app/#/settings/profile"

// ---- the sign-in screen's small decisions

/** The button stays until the server is known to have no single sign-on. */
fun showsSso(known: ServerInfo?): Boolean = known?.state == null || known.state.sso != null

/** Only a server that is closed to newcomers asks for a code; the very first account never needs one. */
fun needsInvite(known: ServerInfo?): Boolean = known != null && known.status.hasUsers && !known.status.registrationOpen

const val MIN_PASSWORD = 10

/** What is missing before the server can be asked; null when nothing is. Passwords of older accounts may be shorter. */
fun missingForSignIn(making: Boolean, name: String, email: String, password: String): String? = when {
    making && name.isBlank() -> "What should people call you?"
    !email.contains('@') -> "Enter a valid email address."
    password.isEmpty() -> "Type your password."
    making && password.length < MIN_PASSWORD -> "Use at least $MIN_PASSWORD characters for the password."
    else -> null
}
