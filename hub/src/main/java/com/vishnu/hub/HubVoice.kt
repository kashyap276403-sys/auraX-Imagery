package com.vishnu.hub

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * Room ka voice assistant: mic hamesha sunta hai (SpeechRecognizer), wake word ("Vishnu"/"Hub") ke baad command samajhta hai,
 * HubCore se chalata hai aur TTS se jawab deta hai. Apni hi awaaz na sune isliye bolte waqt sunna rokta hai.
 */
class HubVoice(private val context: Context, private val core: HubCore) {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var rec: SpeechRecognizer? = null
    @Volatile private var running = false
    private var failures = 0
    private var awakeUntil = 0L
    private var lastText = ""
    private var lastAt = 0L
    @Volatile var state: String = "band"; private set
    @Volatile private var lastReady = System.currentTimeMillis()

    /** Screen on/off par ya atakne par recognizer naya banao (kai phones screen off par use maar dete hain). */
    fun restart() { if (running) main.post { stopRec(); later(300) } }

    private val watchdog = object : Runnable {
        override fun run() {
            if (!running) return
            // 45 s se mic taiyar hi nahi hua to dobara banao.
            if (!core.speaking && System.currentTimeMillis() - lastReady > 45_000L) { lastReady = System.currentTimeMillis(); stopRec(); listen() }
            main.postDelayed(this, 15_000L)
        }
    }

    companion object {
        fun available(c: Context) = SpeechRecognizer.isRecognitionAvailable(c)
        private const val FOLLOW_UP_MS = 15_000L
    }

    fun start() {
        if (running) return
        if (!available(context)) { state = "Speech service nahi mili (Google app / Speech Services chahiye)"; return }
        running = true
        failures = 0
        core.onSpeakStart = { main.post { stopRec() } }
        main.post { listen() }
        main.postDelayed(watchdog, 15_000L)
    }

    fun stop() {
        running = false
        core.onSpeakStart = null
        main.removeCallbacksAndMessages(null)
        main.post { stopRec(); state = "band" }
        scope.cancel()
    }

    private fun stopRec() {
        try { rec?.cancel(); rec?.destroy() } catch (_: Exception) {}
        rec = null
    }

    private fun later(ms: Long) { if (running) main.postDelayed({ listen() }, ms) }

    private fun listen() {
        if (!running) return
        if (core.speaking) { later(400); return } // pehle hub ka bolna khatam ho
        if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            state = "Mic permission nahi mili"; running = false; return
        }
        stopRec()
        val r = try { SpeechRecognizer.createSpeechRecognizer(context) } catch (e: Exception) { null }
        if (r == null) { state = "Recognizer nahi bana"; later(5_000); return }
        rec = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: android.os.Bundle?) { state = "sun raha hai"; failures = 0; lastReady = System.currentTimeMillis() }
            override fun onResults(b: android.os.Bundle?) {
                val list = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: arrayListOf()
                handle(list)
                later(300)
            }
            override fun onError(code: Int) {
                when (code) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> later(250)
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> { state = "Mic permission nahi mili"; running = false }
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> later(1_500)
                    else -> { failures++; state = "mic error $code"; later(minOf(30_000L, 1_000L * (1 shl minOf(failures, 5)))) }
                }
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(b: android.os.Bundle?) {}
            override fun onEvent(t: Int, b: android.os.Bundle?) {}
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, core.cfg.voiceLang)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, core.cfg.voiceLang)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }
        try { r.startListening(i) } catch (e: Exception) { failures++; later(2_000) }
    }

    /** Sabse behtar hypothesis chuno: jo wake word wali / samajh aane wali ho. */
    private fun handle(heard: List<String>) {
        if (heard.isEmpty() || core.speaking) return
        val now = System.currentTimeMillis()
        val awake = now < awakeUntil
        val needWake = core.cfg.wakeRequired && !awake
        var best: Pair<String, VoiceIntent>? = null
        var wokeAny = false
        for (h in heard) {
            val woke = VoiceParse.stripWake(VoiceParse.tokens(h)).first
            if (needWake && !woke) continue
            wokeAny = wokeAny || woke
            val intent = VoiceParse.parse(h)
            if (intent != VoiceIntent.Unknown || best == null) { best = h to intent; if (intent != VoiceIntent.Unknown) break }
        }
        val (text, intent) = best ?: return
        // Wake word ke bina aur samajh na aaye (TV/baatcheet) to chup raho.
        if (intent == VoiceIntent.Unknown && !wokeAny && !awake) return
        if (text == lastText && now - lastAt < 2_500) return // wahi vaakya do baar
        lastText = text; lastAt = now
        core.lastHeard = text
        if (intent is VoiceIntent.NeedState || intent is VoiceIntent.WakeOnly) awakeUntil = now + FOLLOW_UP_MS
        else if (intent != VoiceIntent.Unknown) awakeUntil = 0L
        scope.launch {
            val reply = core.runVoice(intent)
            core.speak(reply)
        }
    }
}
