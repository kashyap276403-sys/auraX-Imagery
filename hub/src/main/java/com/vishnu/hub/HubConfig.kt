package com.vishnu.hub

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.SecureRandom

/** Hub ki settings (Telegram, Firebase, token, switch URLs): Android Keystore se encrypted. */
class HubConfig(context: Context) {
    private val appContext = context.applicationContext

    private val prefs: SharedPreferences = try {
        val master = MasterKey.Builder(appContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            appContext, "hub_vault", master,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (e: Exception) {
        appContext.getSharedPreferences("hub_vault_fallback", Context.MODE_PRIVATE)
    }

    fun get(k: String): String = try { prefs.getString(k, "").orEmpty() } catch (e: Exception) { "" }
    fun set(k: String, v: String) { prefs.edit().putString(k, v.trim()).apply() }

    /** Security token: pehli baar apne aap banta hai; Commander ke Vault mein yahi daalna hai. */
    val token: String
        get() {
            var t = get("token")
            if (t.isBlank()) {
                val chars = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
                val r = SecureRandom()
                t = (1..24).map { chars[r.nextInt(chars.length)] }.joinToString("")
                set("token", t)
            }
            return t
        }

    var tgToken: String get() = get("tg_token"); set(v) = set("tg_token", v)
    var tgOwner: String get() = get("tg_owner"); set(v) = set("tg_owner", v)
    var firebase: String get() = get("firebase").trimEnd('/'); set(v) = set("firebase", v)
    var guard: String get() = get("guard").ifBlank { "off" }; set(v) = set("guard", v)

    /** Awaaz se control (Hub ka apna mic). Default band: user mic permission dekar khud chalu kare. */
    var voice: Boolean get() = get("voice") == "1"; set(v) = set("voice", if (v) "1" else "0")
    /** true: har command se pehle "Vishnu"/"Hub" bolna padega (TV ki awaaz se galti kam). */
    var wakeRequired: Boolean get() = get("wake_req") != "0"; set(v) = set("wake_req", if (v) "1" else "0")
    var voiceLang: String get() = get("voice_lang").ifBlank { "hi-IN" }; set(v) = set("voice_lang", v)

    /** START dabane par true, STOP par false: restart ke baad wahi haal. */
    var autoStart: Boolean get() = get("autostart") == "1"; set(v) = set("autostart", if (v) "1" else "0")

    fun switchUrl(name: String, on: Boolean) = get("sw_${name}_${if (on) "on" else "off"}")
    fun setSwitchUrl(name: String, on: Boolean, url: String) = set("sw_${name}_${if (on) "on" else "off"}", url)
}
