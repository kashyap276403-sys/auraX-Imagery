package com.vishnu.hub

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.vishnu.hubproto.SwitchNames

/** Hub ki setup screen: token dikhao, permissions lo, service chalu karo, optional settings bharo. */
class HubActivity : Activity() {
    private lateinit var cfg: HubConfig
    private val fields = linkedMapOf<String, EditText>()

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = HubConfig(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 80, 16, 80); setBackgroundColor(Color.BLACK) }
        fun text(t: String, size: Float = 14f, color: Int = Color.WHITE) = TextView(this).apply { this.text = t; textSize = size; setTextColor(color); setPadding(0, 12, 0, 6) }
        fun button(t: String, onClick: () -> Unit) = Button(this).apply { text = t; setOnClickListener { onClick() } }
        fun field(key: String, hint: String, value: String, secret: Boolean = false) = EditText(this).apply {
            this.hint = hint; setText(value); setTextColor(Color.WHITE); setHintTextColor(Color.GRAY); textSize = 13f; setSingleLine()
            inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            fields[key] = this
        }

        col.addView(text("Vishnu Room Hub", 26f, Color.parseColor("#22E5FF")))
        col.addView(text("Is phone ko charger par rakhein. Niche ka Security Token Commander app ke Vault mein 'Room Hub Security Token' mein daalein.", 13f, Color.LTGRAY))
        col.addView(text("Security Token (dabakar copy):", 12f, Color.GRAY))
        col.addView(TextView(this).apply {
            text = cfg.token; textSize = 20f; setTextColor(Color.parseColor("#00E58A")); setTextIsSelectable(true); gravity = Gravity.CENTER; setPadding(0, 16, 0, 16)
            setOnClickListener {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("hub token", cfg.token))
                android.widget.Toast.makeText(this@HubActivity, "Copy ho gaya", android.widget.Toast.LENGTH_SHORT).show()
            }
        })
        val state = text("", 13f, Color.LTGRAY)
        col.addView(state)

        col.addView(button("1. Permissions do (camera + mic + notification)") {
            requestPermissions(
                if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
                else arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 1,
            )
        })
        col.addView(button("2. Poori storage ka access (File Browser, Android 11+)") {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        })
        col.addView(button("3. Battery restriction hatao") {
            val pm = getSystemService(PowerManager::class.java)
            if (!pm.isIgnoringBatteryOptimizations(packageName)) startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        })
        col.addView(button("4. Screen off par bhi sunne ke liye: 'Autostart / Background' allow karo") {
            try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) } catch (_: Exception) {}
        })
        col.addView(button("START Hub") { saveFields(); cfg.autoStart = true; HubService.start(this); state.text = "Hub chalu. Phone restart ke baad ye app ek baar kholna zaroori hai (Android camera ka niyam)." })
        col.addView(button("STOP Hub") { cfg.autoStart = false; HubService.stop(this); state.text = "Hub band." })

        col.addView(text("Awaaz se control (room mein bolkar light/pankha chalao)", 13f, Color.LTGRAY))
        val voiceState = text("", 12f, Color.GRAY)
        col.addView(android.widget.CheckBox(this).apply {
            text = "Voice assistant chalu (mic hamesha sunega)"; setTextColor(Color.WHITE); isChecked = cfg.voice
            setOnCheckedChangeListener { _, v -> cfg.voice = v; HubService.core?.onConfigChanged?.invoke() }
        })
        col.addView(android.widget.CheckBox(this).apply {
            text = "Pehle 'Vishnu' ya 'Hub' bolna zaroori (TV se galti kam)"; setTextColor(Color.WHITE); isChecked = cfg.wakeRequired
            setOnCheckedChangeListener { _, v -> cfg.wakeRequired = v }
        })
        val langBtn = button("") {}
        fun langLabel() { langBtn.text = "Bhasha: ${cfg.voiceLang} (badalne ke liye dabayein)" }
        langBtn.setOnClickListener {
            cfg.voiceLang = if (cfg.voiceLang == "hi-IN") "en-IN" else "hi-IN"
            langLabel(); HubService.core?.onConfigChanged?.invoke()
        }
        langLabel()
        col.addView(langBtn)
        col.addView(text("Misaal: 'Vishnu light on karo', 'pankha band', 'sab band', 'good night', 'battery status', 'siren bajao'", 12f, Color.GRAY))
        col.addView(voiceState)
        col.addView(button("Voice test: Hub se bulwao") { HubService.core?.speak("Namaste, main Vishnu hub hoon. Boliye.") ?: run { state.text = "Pehle START Hub dabayein" } })

        col.addView(text("Telegram / Firebase (ya Commander se 'Hub ko settings bhejo')", 13f, Color.LTGRAY))
        col.addView(field("tg_token", "Telegram Bot Token", cfg.tgToken, true))
        col.addView(field("tg_owner", "Owner Chat ID", cfg.tgOwner))
        col.addView(field("firebase", "Firebase Realtime DB URL", cfg.firebase))

        col.addView(text("Switch drivers (HTTP URL, jo relay/plug ko chalaye: Shelly, Tasmota, ESP...)", 13f, Color.LTGRAY))
        SwitchNames.all.forEach { n ->
            col.addView(field("sw_${n}_on", "$n ON URL  http://192.168.x.x/...", cfg.switchUrl(n, true)))
            col.addView(field("sw_${n}_off", "$n OFF URL", cfg.switchUrl(n, false)))
        }
        col.addView(text("Switch test (pehle URL Save karein):", 12f, Color.GRAY))
        SwitchNames.all.forEach { n ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            listOf(true, false).forEach { on ->
                row.addView(button("$n ${if (on) "ON" else "OFF"}") {
                    saveFields()
                    val c = HubService.core
                    if (c == null) state.text = "Pehle START Hub dabayein" else Thread {
                        val r = kotlinx.coroutines.runBlocking { c.exec(com.vishnu.hubproto.Cmd.SWITCH, mapOf("name" to n, "on" to on)) }
                        runOnUiThread { state.text = (if (r.ok) "✓ " else "✗ ") + r.msg }
                    }.start()
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            col.addView(row)
        }
        col.addView(button("Save settings") { saveFields(); state.text = "Saved." })

        // Saare controls screen ke left 60% hisse mein; baaki 40% khaali.
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.BLACK); isFillViewport = true; addView(col) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.BLACK); weightSum = 10f }
        root.addView(scroll, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 6f))
        root.addView(android.view.View(this), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 4f))
        setContentView(root)
        state.text = if (HubService.core != null) "Hub chal raha hai." else "Hub abhi band hai."
        val tick = object : Runnable {
            override fun run() {
                val c = HubService.core
                voiceState.text = if (c == null) "Voice: Hub band" else
                    "Voice: ${c.voiceState()}" + (if (c.lastHeard.isNotBlank()) "\nSuna: ${c.lastHeard}" else "") + (if (c.lastVoiceReply.isNotBlank()) "\nJawab: ${c.lastVoiceReply}" else "")
                voiceState.postDelayed(this, 1500)
            }
        }
        voiceState.post(tick)
    }

    /** Camera permission baad mein mili to chalti service ko dobara shuru karo (camera type ke saath). */
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (HubService.core != null) { HubService.stop(this); HubService.start(this) }
    }

    private fun saveFields() {
        fields["tg_token"]?.let { cfg.tgToken = it.text.toString().trim() }
        fields["tg_owner"]?.let { cfg.tgOwner = it.text.toString().trim() }
        fields["firebase"]?.let { cfg.firebase = it.text.toString().trim() }
        SwitchNames.all.forEach { n ->
            fields["sw_${n}_on"]?.let { cfg.setSwitchUrl(n, true, it.text.toString().trim()) }
            fields["sw_${n}_off"]?.let { cfg.setSwitchUrl(n, false, it.text.toString().trim()) }
        }
        HubService.core?.onConfigChanged?.invoke()
    }
}
