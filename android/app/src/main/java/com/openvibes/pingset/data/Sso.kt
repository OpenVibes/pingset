package com.openvibes.pingset.data

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Single sign-on for the phone. Accounts kit 1: the same file in every app, only the package line differs.
 *
 * [begin] opens the browser at the app's own server, which sends the person to the sign-on service and back. The last page has a
 * button that opens this app again with a code (`<application id>://sso?code=…&state=…`, see the manifest). [answer] reads that
 * address; the server swaps the code for a session only together with the secret that never left this phone.
 */
object Sso {
    /** What the server needs at `POST /api/v1/auth/sso/finish`, and which server it was. */
    data class Answer(val server: String, val code: String, val verifier: String)

    private const val PREFS = "sso"
    private const val MAX_AGE = 15 * 60_000L

    /** False when the phone has no browser. */
    fun begin(context: Context, server: String, device: String): Boolean {
        val verifier = random()
        val state = random()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("server", server).putString("verifier", verifier).putString("state", state).putLong("at", System.currentTimeMillis()).commit()
        val page = Uri.parse("$server/api/v1/auth/sso/start").buildUpon()
            .appendQueryParameter("app", context.packageName.removeSuffix(".debug"))
            .appendQueryParameter("challenge", encode(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))))
            .appendQueryParameter("state", state)
            .appendQueryParameter("device", device)
            .build()
        return try {
            context.startActivity(Intent(Intent.ACTION_VIEW, page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))    // also from an application context
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }

    /** Whether this intent is somebody coming back from the browser. */
    fun isAnswer(intent: Intent?): Boolean = intent?.action == Intent.ACTION_VIEW && intent.data?.host == "sso" && intent.data?.scheme?.startsWith("http") == false

    /** The answer that belongs to the sign-in this phone started, once; null for anything else. */
    fun answer(context: Context, intent: Intent?): Answer? {
        if (!isAnswer(intent)) return null
        val back = intent?.data ?: return null
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val server = prefs.getString("server", null)
        val verifier = prefs.getString("verifier", null)
        val state = prefs.getString("state", null)
        val fresh = System.currentTimeMillis() - prefs.getLong("at", 0) in 0..MAX_AGE
        val code = back.getQueryParameter("code")
        if (!fresh || server == null || verifier == null || state == null || code == null || back.getQueryParameter("state") != state) return null
        prefs.edit().clear().commit()
        return Answer(server, code, verifier)
    }

    private fun random(): String = encode(ByteArray(32).also { SecureRandom().nextBytes(it) })
    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
}
