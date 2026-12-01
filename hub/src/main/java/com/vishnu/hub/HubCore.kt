package com.vishnu.hub

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import com.vishnu.hubproto.Cmd
import com.vishnu.hubproto.GuardMode
import com.vishnu.hubproto.HubReply
import com.vishnu.hubproto.HubStatus
import com.vishnu.hubproto.Json
import com.vishnu.hubproto.Seal
import com.vishnu.hubproto.SwitchNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.Inet4Address
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Hub ka dimaag: har command (local HTTP, Firebase, Telegram) yahin se chalti hai. */
class HubCore(private val context: Context, val cfg: HubConfig) {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
    val telegram = Telegram(cfg, http)
    val siren = Siren(context)
    val seenIds: MutableSet<String> = java.util.Collections.synchronizedSet(LinkedHashSet())
    private val switches = ConcurrentHashMap<String, Boolean>()

    @Volatile var cam: Cam? = null
    /** Config badli (Telegram/Firebase) to service ko batao taaki loops dobara chalein. */
    @Volatile var onConfigChanged: (() -> Unit)? = null
    @Volatile var onGuardChanged: ((String) -> Unit)? = null
    @Volatile var guard: String = cfg.guard

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var ttsReady = false
    @Volatile var speaking = false
    /** Hub bolna shuru kare to awaaz-sunne wala band ho (apni hi awaaz na sune). */
    @Volatile var onSpeakStart: (() -> Unit)? = null
    @Volatile var voiceState: () -> String = { "band" }
    @Volatile var lastHeard: String = ""
    @Volatile var lastVoiceReply: String = ""
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        if (status == TextToSpeech.SUCCESS) ttsReady = true
    }.also { t ->
        t.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(id: String?) { speaking = true; onSpeakStart?.invoke() }
            override fun onDone(id: String?) { speaking = false }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { speaking = false }
        })
    }

    fun shutdown() {
        siren.stop()
        try { tts.stop(); tts.shutdown() } catch (_: Exception) {}
    }

    // ---------------- Status ----------------

    fun localIp(): String = try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val lp = cm.getLinkProperties(cm.activeNetwork)
        lp?.linkAddresses?.map { it.address }?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress.orEmpty()
    } catch (_: Exception) { "" }

    fun online(): Boolean = try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    } catch (_: Exception) { false }

    fun status(): HubStatus {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val plug = i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        return HubStatus(
            battery = if (level < 0) 0 else level * 100 / scale, charging = plug != 0, guard = guard, siren = siren.isOn,
            switches = SwitchNames.all.associateWith { switches[it] == true }, ip = localIp(), version = "1.0.0", ts = System.currentTimeMillis(),
        )
    }

    // ---------------- Commands ----------------

    /** [fromOwnerTelegram] true ho to Telegram par bhi jawab nahi chahiye (wo khud bhejta hai). */
    suspend fun exec(cmd: Cmd, args: Map<String, Any?>): HubReply = withContext(Dispatchers.IO) {
        try {
            when (cmd) {
                Cmd.STATUS -> HubReply(true, "Battery ${status().battery}%", status().toMap())
                Cmd.SWITCH -> doSwitch(args["name"] as? String, args["on"] == true)
                Cmd.GUARD -> {
                    val m = args["mode"] as? String
                    if (m == null || m !in GuardMode.all) HubReply(false, "Guard mode galat") else {
                        guard = m; cfg.guard = m
                        onGuardChanged?.invoke(m)
                        HubReply(true, "Guard: $m")
                    }
                }
                Cmd.SIREN -> if (args["on"] == true) { siren.start(); HubReply(true, "Siren ON") } else { siren.stop(); HubReply(true, "Siren OFF") }
                Cmd.CAMERA -> doCamera(args["which"] == "front")
                Cmd.TORCH -> doTorch(args["on"] == true)
                Cmd.SAY -> doSay((args["text"] as? String).orEmpty())
                Cmd.FILES -> doFiles((args["path"] as? String).orEmpty())
                Cmd.FILE_SEND -> doFileSend((args["path"] as? String).orEmpty(), args["delete"] == true)
                Cmd.CONFIG -> doConfig(args["sealed"] as? String)
            }
        } catch (e: Exception) {
            HubReply(false, "Hub error: ${e.javaClass.simpleName}")
        }
    }

    private fun doSwitch(name: String?, on: Boolean): HubReply {
        if (name == null || name !in SwitchNames.all) return HubReply(false, "Switch ka naam galat")
        val url = cfg.switchUrl(name, on)
        if (url.isBlank()) return HubReply(false, "'$name' ka driver URL set nahi. Hub app mein Switch URLs daalein (Shelly/Tasmota/ESP).")
        if (!url.startsWith("http://") && !url.startsWith("https://")) return HubReply(false, "Switch URL http:// se shuru hona chahiye")
        return try {
            http.newCall(Request.Builder().url(url).build()).execute().use {
                if (it.isSuccessful) { switches[name] = on; HubReply(true, "$name ${if (on) "ON" else "OFF"}") }
                else HubReply(false, "$name driver ne ${it.code} diya")
            }
        } catch (e: Exception) { HubReply(false, "$name driver tak pahunch nahi paya") }
    }

    private suspend fun doCamera(front: Boolean): HubReply {
        val c = cam ?: return HubReply(false, "Camera abhi taiyar nahi")
        val f = c.capture(front) ?: return HubReply(false, "Photo nahi khichi (camera permission / hub app kholkar service chalu karein)")
        val sent = telegram.sendFile(f, true, "${if (front) "Front" else "Rear"} camera")
        return HubReply(true, if (sent) "Photo Telegram par bheji" else "Photo hub par save hui (Telegram set nahi / fail)", mapOf("file" to f.name))
    }

    /** Hub phone ki flashlight (peeche wala flash). */
    private fun doTorch(on: Boolean): HubReply {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = try {
            cm.cameraIdList.firstOrNull {
                val c = cm.getCameraCharacteristics(it)
                c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true && c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            }
        } catch (e: Exception) { null } ?: return HubReply(false, "Hub phone mein torch (flash) nahi mila")
        return try {
            cm.setTorchMode(id, on)
            HubReply(true, "Torch ${if (on) "ON" else "OFF"}")
        } catch (e: Exception) {
            HubReply(false, "Torch nahi chali (camera abhi busy ho sakta hai)")
        }
    }

    private fun doSay(text: String): HubReply {
        if (text.isBlank()) return HubReply(false, "Kya bolna hai?")
        if (!ttsReady) return HubReply(false, "Hub ki awaaz abhi taiyar nahi")
        speak(text)
        return HubReply(true, "Hub speaker par bol raha hai")
    }

    /** Hub ke speaker par bolo. Devanagari ho to hi-IN, warna Hinglish ke liye en-IN. */
    fun speak(text: String) {
        if (!ttsReady || text.isBlank()) return
        lastVoiceReply = text
        speaking = true
        main.post {
            val hindi = text.any { it in 'ऀ'..'ॿ' }
            tts.language = if (hindi) Locale("hi", "IN") else Locale("en", "IN")
            tts.speak(text.take(500), TextToSpeech.QUEUE_ADD, null, "say${System.nanoTime()}")
        }
    }

    // ---------------- Voice commands ----------------

    /** Awaaz se aayi intent chalao; jawab ka Hindi text lautao (HubVoice use bolta hai). */
    suspend fun runVoice(i: VoiceIntent): String {
        suspend fun sw(name: String, on: Boolean) = exec(Cmd.SWITCH, mapOf("name" to name, "on" to on))
        return when (i) {
            is VoiceIntent.Switch -> {
                val r = i.names.map { it to sw(it, i.on) }
                val bad = r.firstOrNull { !it.second.ok }
                if (bad == null) VoiceParse.spokenOk(i) else "${VoiceParse.label(bad.first)} nahi chala. ${shortErr(bad.second.msg)}"
            }
            is VoiceIntent.AllSwitches -> {
                val configured = SwitchNames.all.filter { cfg.switchUrl(it, i.on).isNotBlank() }
                if (configured.isEmpty()) "Koi switch set nahi hai" else {
                    val bad = configured.count { !sw(it, i.on).ok }
                    if (bad == 0) VoiceParse.spokenOk(i) else "$bad switch nahi chale"
                }
            }
            is VoiceIntent.GoodNight -> {
                val a = listOf("light", "fan", "cooler").filter { cfg.switchUrl(it, false).isNotBlank() }.count { !sw(it, false).ok }
                if (cfg.switchUrl("night", true).isNotBlank()) sw("night", true)
                if (a == 0) "Shubh ratri. Light aur pankha band" else "Shubh ratri. $a switch nahi chale"
            }
            is VoiceIntent.Siren -> exec(Cmd.SIREN, mapOf("on" to i.on)).let { if (it.ok) VoiceParse.spokenOk(i) else it.msg }
            is VoiceIntent.Torch -> exec(Cmd.TORCH, mapOf("on" to i.on)).let { if (it.ok) VoiceParse.spokenOk(i) else shortErr(it.msg) }
            is VoiceIntent.Photo -> exec(Cmd.CAMERA, mapOf("which" to if (i.front) "front" else "rear")).let { if (it.ok) VoiceParse.spokenOk(i) else shortErr(it.msg) }
            is VoiceIntent.Guard -> exec(Cmd.GUARD, mapOf("mode" to i.mode)).let { if (it.ok) VoiceParse.spokenOk(i) else it.msg }
            is VoiceIntent.Status -> {
                val s = status()
                val on = s.switches.filterValues { it }.keys.map { VoiceParse.label(it) }
                "Battery ${s.battery} percent${if (s.charging) ", charging" else ""}. " + if (on.isEmpty()) "Koi switch chalu nahi" else on.joinToString(" aur ") + " chalu hai"
            }
            is VoiceIntent.NeedState -> "${i.names.joinToString(" aur ") { VoiceParse.label(it) }} chalu karun ya band?"
            is VoiceIntent.WakeOnly -> "Ji, boliye"
            is VoiceIntent.Unknown -> "Samajh nahi aaya. Jaise bolein: light on karo, ya pankha band karo"
        }
    }

    private fun shortErr(m: String) = m.substringBefore('.').take(80)

    // ---- Files ----

    fun allFiles(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()

    fun root(): File = if (allFiles()) Environment.getExternalStorageDirectory()
    else (context.getExternalFilesDir(null) ?: context.filesDir)

    /** Root ke bahar jaane wala path (../) mana. */
    private fun resolve(rel: String): File? {
        val root = root().canonicalFile
        val f = File(root, rel.trimStart('/')).canonicalFile
        return if (f == root || f.path.startsWith(root.path + File.separator)) f else null
    }

    private fun doFiles(rel: String): HubReply {
        val dir = resolve(rel) ?: return HubReply(false, "Path galat")
        if (!dir.isDirectory) return HubReply(false, "Folder nahi mila")
        val rootPath = root().canonicalPath
        val items = (dir.listFiles() ?: emptyArray())
            .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() }).take(200)
            .map { mapOf("name" to it.name, "path" to it.canonicalPath.removePrefix(rootPath).trimStart('/'), "dir" to it.isDirectory, "size" to (if (it.isFile) it.length() else 0L)) }
        val note = if (allFiles()) "" else " (sirf hub ka apna folder; poori storage ke liye 'All files access' dein)"
        return HubReply(true, "${items.size} items$note", mapOf("items" to items))
    }

    private fun doFileSend(rel: String, delete: Boolean): HubReply {
        val f = resolve(rel)?.takeIf { it.isFile } ?: return HubReply(false, "File nahi mili")
        if (f.length() > 49_000_000L) return HubReply(false, "File 50 MB se badi hai (Telegram limit)")
        val photo = f.extension.lowercase() in setOf("jpg", "jpeg", "png")
        if (!telegram.configured()) return HubReply(false, "Telegram token/owner set nahi")
        val ok = telegram.sendFile(f, photo, f.name)
        if (!ok) return HubReply(false, "Telegram par upload fail; file hub par hi hai")
        if (delete) {
            val gone = f.delete()
            return HubReply(true, if (gone) "Telegram par gayi aur hub se delete" else "Telegram par gayi (hub se delete nahi ho payi)")
        }
        return HubReply(true, "Telegram par bhej di")
    }

    private fun doConfig(sealed: String?): HubReply {
        val plain = sealed?.let { Seal.open(cfg.token, it) } ?: return HubReply(false, "Config khul nahi paya (token galat?)")
        val m = Json.parseObject(plain) ?: return HubReply(false, "Config kharab")
        cfg.tgToken = (m["tg_token"] as? String).orEmpty()
        cfg.tgOwner = (m["tg_owner"] as? String).orEmpty()
        cfg.firebase = (m["firebase"] as? String).orEmpty()
        onConfigChanged?.invoke()
        return HubReply(true, "Settings hub par save ho gayi")
    }

    // ---------------- Guard alert ----------------

    /** Guard trigger: Telegram alert + photos (+ siren agar Guard+Siren). */
    suspend fun intruderAlert(reason: String) {
        if (guard == GuardMode.OFF) return
        telegram.sendText("⚠️ Room Hub guard: $reason")
        if (guard == GuardMode.SIREN) siren.start()
        for (front in listOf(false, true)) {
            val f = cam?.capture(front) ?: continue
            telegram.sendFile(f, true, "${if (front) "Front" else "Rear"} — $reason")
        }
    }
}
