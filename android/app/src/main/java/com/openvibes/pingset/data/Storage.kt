package com.openvibes.pingset.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keeps the session token encrypted with an AES-GCM key that lives in the Android Keystore. */
class TokenStore(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("pingset_session", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun save(token: String?) {
        if (token.isNullOrEmpty()) {
            prefs.edit().remove(KEY_TOKEN).apply()
            return
        }
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val ct = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
            val packed = Base64.encodeToString(cipher.iv + ct, Base64.NO_WRAP)
            prefs.edit().putString(KEY_TOKEN, packed).apply()
        } catch (_: Exception) {
            prefs.edit().remove(KEY_TOKEN).apply()
        }
    }

    fun load(): String? {
        val packed = prefs.getString(KEY_TOKEN, null) ?: return null
        return try {
            val raw = Base64.decode(packed, Base64.NO_WRAP)
            val iv = raw.copyOfRange(0, 12)
            val ct = raw.copyOfRange(12, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    fun serverUrl(): String? = prefs.getString(KEY_SERVER, null)
    fun saveServerUrl(url: String?) = prefs.edit().putString(KEY_SERVER, url).apply()
    fun savedEmail(): String? = prefs.getString(KEY_EMAIL, null)
    fun saveEmail(email: String?) = prefs.edit().putString(KEY_EMAIL, email).apply()

    private companion object {
        const val ALIAS = "pingset_token_key"
        const val KEY_TOKEN = "token_enc"
        const val KEY_SERVER = "server_url"
        const val KEY_EMAIL = "last_email"
    }
}

enum class ThemeChoice(val label: String) { Dark("Dark"), Midnight("Midnight"), Dim("Dim") }
enum class Density(val label: String) { Comfortable("Comfortable"), Compact("Compact") }
enum class TextSize(val label: String, val scale: Float) { Small("S", 0.92f), Medium("M", 1f), Large("L", 1.12f) }

data class LocalPrefs(
    val theme: ThemeChoice = ThemeChoice.Dark,
    val density: Density = Density.Comfortable,
    val textSize: TextSize = TextSize.Medium,
    val stayConnected: Boolean = true,
    val notifyMessages: Boolean = true,
    val notifyCalls: Boolean = true,
    val notifyPreview: Boolean = true,
    val askedNotifications: Boolean = false,
)

/** Device-only preferences (theme, density, text size, notification switches). */
class PrefsStore(context: Context) {
    private val sp = context.getSharedPreferences("pingset_prefs", Context.MODE_PRIVATE)
    private val _prefs = MutableStateFlow(read())
    val prefs: StateFlow<LocalPrefs> = _prefs

    private fun <E : Enum<E>> enumOf(key: String, values: Array<E>, def: E): E =
        values.firstOrNull { it.name == sp.getString(key, null) } ?: def

    private fun read() = LocalPrefs(
        theme = enumOf("theme", ThemeChoice.entries.toTypedArray(), ThemeChoice.Dark),
        density = enumOf("density", Density.entries.toTypedArray(), Density.Comfortable),
        textSize = enumOf("text_size", TextSize.entries.toTypedArray(), TextSize.Medium),
        stayConnected = sp.getBoolean("stay_connected", true),
        notifyMessages = sp.getBoolean("notify_messages", true),
        notifyCalls = sp.getBoolean("notify_calls", true),
        notifyPreview = sp.getBoolean("notify_preview", true),
        askedNotifications = sp.getBoolean("asked_notifications", false),
    )

    fun update(f: (LocalPrefs) -> LocalPrefs) {
        val n = f(_prefs.value)
        _prefs.value = n
        sp.edit()
            .putString("theme", n.theme.name)
            .putString("density", n.density.name)
            .putString("text_size", n.textSize.name)
            .putBoolean("stay_connected", n.stayConnected)
            .putBoolean("notify_messages", n.notifyMessages)
            .putBoolean("notify_calls", n.notifyCalls)
            .putBoolean("notify_preview", n.notifyPreview)
            .putBoolean("asked_notifications", n.askedNotifications)
            .apply()
    }
}

/** Small non-secret cache so the app can show the signed-in user instantly on start. */
fun TokenStore.cachedMe(context: Context): User? = try {
    context.getSharedPreferences("pingset_session", Context.MODE_PRIVATE).getString("me_json", null)
        ?.let { PingsetJson.decodeFromString(User.serializer(), it) }
} catch (_: Exception) {
    null
}

fun TokenStore.cacheMe(context: Context, user: User?) {
    context.getSharedPreferences("pingset_session", Context.MODE_PRIVATE).edit().apply {
        if (user == null) remove("me_json") else putString("me_json", PingsetJson.encodeToString(User.serializer(), user.copy(settings = null)))
    }.apply()
}
