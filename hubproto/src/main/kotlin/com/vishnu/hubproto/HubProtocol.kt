package com.vishnu.hubproto

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Room Hub ko bheje jaane wale kaam. Naam wire par jaata hai (badalna mat). */
enum class Cmd(val wire: String) {
    STATUS("status"),
    SWITCH("switch"),       // args: name, on
    GUARD("guard"),         // args: mode = off | silent | siren
    SIREN("siren"),         // args: on
    CAMERA("camera"),       // args: which = rear | front
    TORCH("torch"),         // args: on (hub phone ki flashlight)
    SAY("say"),             // args: text
    FILES("files"),         // args: path
    FILE_SEND("file_send"), // args: path, delete (bool)
    CONFIG("config");       // args: sealed = Seal.seal(token, json) (Telegram/Firebase settings)

    companion object {
        fun fromWire(s: String?): Cmd? = values().firstOrNull { it.wire == s }
    }
}

object GuardMode {
    const val OFF = "off"
    const val SILENT = "silent"
    const val SIREN = "siren"
    val all = listOf(OFF, SILENT, SIREN)
}

/** Jis switch ko app se chalaya ja sakta hai. */
object SwitchNames {
    val all = listOf("light", "fan", "night", "cooler")
}

/** Hub ka haal (status). */
data class HubStatus(
    val battery: Int,
    val charging: Boolean,
    val guard: String,
    val siren: Boolean,
    val switches: Map<String, Boolean>,
    val ip: String,
    val version: String,
    /** Hub ne ye status kab banaya (ms). Isse "online/offline" tay hota hai. */
    val ts: Long,
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "battery" to battery, "charging" to charging, "guard" to guard, "siren" to siren,
        "switches" to switches, "ip" to ip, "version" to version, "ts" to ts,
    )

    fun isOnline(now: Long, maxAgeMs: Long = 150_000L): Boolean = now - ts in -60_000L..maxAgeMs

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromMap(m: Map<String, Any?>): HubStatus? = try {
            HubStatus(
                battery = (m["battery"] as Number).toInt(),
                charging = m["charging"] as? Boolean ?: false,
                guard = m["guard"] as? String ?: GuardMode.OFF,
                siren = m["siren"] as? Boolean ?: false,
                switches = (m["switches"] as? Map<String, Any?>)?.mapValues { it.value == true } ?: emptyMap(),
                ip = m["ip"] as? String ?: "",
                version = m["version"] as? String ?: "",
                ts = (m["ts"] as Number).toLong(),
            )
        } catch (e: Exception) { null }
    }
}

/** Hub ka jawab. */
data class HubReply(val ok: Boolean, val msg: String, val data: Map<String, Any?> = emptyMap()) {
    fun toJson(): String = Json.write(mapOf("ok" to ok, "msg" to msg, "data" to data))

    companion object {
        fun fromJson(text: String): HubReply? {
            val m = Json.parseObject(text) ?: return null
            @Suppress("UNCHECKED_CAST")
            return HubReply(m["ok"] == true, m["msg"] as? String ?: "", (m["data"] as? Map<String, Any?>) ?: emptyMap())
        }
    }
}

/**
 * Har command par HMAC-SHA256 signature: id + samay + command + args. Shared token ke bina koi command nahi bana sakta.
 * Hub purani/doharayi hui command (replay) aur 60 second se purane samay ko mana kar deta hai.
 */
object Envelope {
    const val VERSION = 1
    const val MAX_SKEW_MS = 60_000L

    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    fun hmac(token: String, message: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return hex(mac.doFinal(message.toByteArray(Charsets.UTF_8)))
    }

    fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var r = 0
        for (i in a.indices) r = r or (a[i].code xor b[i].code)
        return r == 0
    }

    private fun signedText(id: String, ts: Long, cmd: String, args: Map<String, Any?>) = "$id|$ts|$cmd|${Json.write(args)}"

    fun build(token: String, cmd: Cmd, args: Map<String, Any?> = emptyMap(), now: Long, id: String): String =
        Json.write(
            mapOf(
                "v" to VERSION, "id" to id, "ts" to now, "cmd" to cmd.wire, "args" to args,
                "sig" to hmac(token, signedText(id, now, cmd.wire, args)),
            )
        )

    /** Status maangne ke liye chhota signature (GET /status ke headers). */
    fun statusSig(token: String, ts: Long): String = hmac(token, "status|$ts")

    sealed class Verdict {
        data class Ok(val id: String, val cmd: Cmd, val args: Map<String, Any?>) : Verdict()
        data class Rejected(val reason: String) : Verdict()
    }

    /**
     * Hub ki taraf: envelope check karo. [seenIds] mein pehle dekhe id hote hain (replay rokne ke liye);
     * Ok par id usme jud jaata hai.
     */
    fun verify(token: String, json: String, now: Long, seenIds: MutableSet<String>): Verdict {
        if (token.isBlank()) return Verdict.Rejected("hub token set nahi")
        val m = Json.parseObject(json) ?: return Verdict.Rejected("bad json")
        val id = m["id"] as? String ?: return Verdict.Rejected("no id")
        val ts = (m["ts"] as? Number)?.toLong() ?: return Verdict.Rejected("no ts")
        val cmdName = m["cmd"] as? String ?: return Verdict.Rejected("no cmd")
        @Suppress("UNCHECKED_CAST")
        val args = (m["args"] as? Map<String, Any?>) ?: emptyMap()
        val sig = m["sig"] as? String ?: return Verdict.Rejected("no sig")
        if (!constantTimeEquals(sig, hmac(token, signedText(id, ts, cmdName, args)))) return Verdict.Rejected("bad signature")
        if (Math.abs(now - ts) > MAX_SKEW_MS) return Verdict.Rejected("stale")
        if (seenIds.contains(id)) return Verdict.Rejected("replay")
        val cmd = Cmd.fromWire(cmdName) ?: return Verdict.Rejected("unknown cmd")
        seenIds.add(id)
        if (seenIds.size > 500 && seenIds is MutableCollection<String>) {
            val it = seenIds.iterator()
            var drop = 100
            while (it.hasNext() && drop-- > 0) { it.next(); it.remove() }
        }
        return Verdict.Ok(id, cmd, args)
    }

    fun verifyStatus(token: String, ts: Long, sig: String, now: Long): Boolean =
        token.isNotBlank() && Math.abs(now - ts) <= MAX_SKEW_MS && constantTimeEquals(sig, statusSig(token, ts))
}

/** Telegram se aaye message ko tabhi maano jab chat id malik ki ho. */
object TelegramGuard {
    fun isOwner(ownerChatId: String, fromChatId: Long?): Boolean =
        ownerChatId.isNotBlank() && fromChatId != null && ownerChatId.trim() == fromChatId.toString()

    /** "/siren on", "/say hello", "/photo front" ... ko Cmd + args mein badalta hai. */
    fun parseCommand(text: String): Pair<Cmd, Map<String, Any?>>? {
        val t = text.trim()
        if (!t.startsWith("/")) return null
        val parts = t.drop(1).substringBefore('@').split(' ', limit = 2)
        val name = parts[0].lowercase()
        val rest = t.drop(1).substringAfter(' ', "").trim()
        return when (name) {
            "status" -> Cmd.STATUS to emptyMap()
            "siren" -> Cmd.SIREN to mapOf("on" to (rest.lowercase() != "off"))
            "photo" -> Cmd.CAMERA to mapOf("which" to if (rest.lowercase().startsWith("f")) "front" else "rear")
            "torch" -> Cmd.TORCH to mapOf("on" to (rest.lowercase() != "off"))
            "say" -> if (rest.isEmpty()) null else Cmd.SAY to mapOf("text" to rest)
            "guard" -> Cmd.GUARD to mapOf("mode" to when (rest.lowercase()) { "siren" -> GuardMode.SIREN; "silent" -> GuardMode.SILENT; else -> GuardMode.OFF })
            "files" -> Cmd.FILES to mapOf("path" to rest)
            "get" -> if (rest.isEmpty()) null else Cmd.FILE_SEND to mapOf("path" to rest, "delete" to false)
            "on", "off" -> {
                val sw = rest.substringBefore('@').trim().lowercase()
                if (sw in SwitchNames.all) Cmd.SWITCH to mapOf("name" to sw, "on" to (name == "on")) else null
            }
            else -> null
        }
    }
}

/**
 * Settings (Telegram token, owner chat id, Firebase URL) hub ko bhejte waqt chhupane ke liye: AES-GCM, key = SHA-256 se
 * hub token se bani. Token ke bina na padha ja sakta, na badla ja sakta.
 */
object Seal {
    private fun key(token: String) = SecretKeySpecFor(MessageDigest.getInstance("SHA-256").digest(("vishnu-hub|" + token).toByteArray(Charsets.UTF_8)))

    @Suppress("FunctionName")
    private fun SecretKeySpecFor(b: ByteArray) = javax.crypto.spec.SecretKeySpec(b, "AES")

    fun seal(token: String, plain: String): String {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(token), GCMParameterSpec(128, iv))
        return Base64.getEncoder().encodeToString(iv + c.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }

    /** Galat token ya chheda hua data ho to null. */
    fun open(token: String, sealed: String): String? = try {
        val all = Base64.getDecoder().decode(sealed)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(token), GCMParameterSpec(128, all.copyOfRange(0, 12)))
        String(c.doFinal(all.copyOfRange(12, all.size)), Charsets.UTF_8)
    } catch (e: Exception) { null }
}
