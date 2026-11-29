package com.vishnu.hub

import com.vishnu.hubproto.Cmd
import com.vishnu.hubproto.Envelope
import com.vishnu.hubproto.HubReply
import com.vishnu.hubproto.Json
import com.vishnu.hubproto.TelegramGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** Door ka raasta: Firebase RTDB (SSE, signed commands) aur Telegram (sirf owner chat). Dono bounded backoff ke saath. */
class Remote(private val core: HubCore) {
    private val json = "application/json".toMediaType()
    private val cfg get() = core.cfg

    // ---------------- Telegram ----------------

    suspend fun telegramLoop(scope: CoroutineScope) {
        var offset = 0L
        var backoff = 3_000L
        while (scope.isActive && core.telegram.configured()) {
            val p = withContext(Dispatchers.IO) { core.telegram.poll(offset) }
            when {
                p.code == 200 -> {
                    backoff = 3_000L
                    for (u in p.updates) {
                        offset = u.id + 1
                        // Strict: owner ke alawa kisi ki baat nahi suni jaati, jawab bhi nahi diya jaata.
                        if (!TelegramGuard.isOwner(cfg.tgOwner, u.chatId)) continue
                        val parsed = TelegramGuard.parseCommand(u.text)
                        val reply = if (parsed == null) HubReply(true, HELP) else core.exec(parsed.first, parsed.second)
                        withContext(Dispatchers.IO) { core.telegram.sendText((if (reply.ok) "✓ " else "✗ ") + reply.msg) }
                    }
                }
                p.code == 401 || p.code == 404 -> { delay(10 * 60_000L) }        // galat token: dheere se
                p.code == 409 -> { delay(5 * 60_000L) }                           // koi aur getUpdates/webhook
                else -> { delay(backoff); backoff = (backoff * 2).coerceAtMost(60_000L) }
            }
        }
    }

    // ---------------- Firebase ----------------

    private val sseClient get() = core.http.newBuilder().readTimeout(90, TimeUnit.SECONDS).build()

    suspend fun firebaseLoop(scope: CoroutineScope) {
        var backoff = 2_000L
        while (scope.isActive && cfg.firebase.isNotBlank()) {
            val gotData = try { withContext(Dispatchers.IO) { listen(scope) } } catch (e: Exception) { false }
            if (gotData) backoff = 2_000L
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(60_000L)
        }
    }

    /** Ek SSE connection; tootne par lautta hai. */
    private suspend fun listen(scope: CoroutineScope): Boolean {
        val base = cfg.firebase
        val req = Request.Builder().url("$base/hub/cmd.json").header("Accept", "text/event-stream").build()
        var got = false
        sseClient.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return false
            val src = r.body?.source() ?: return false
            var event = ""
            while (scope.isActive) {
                val line = src.readUtf8Line() ?: break
                when {
                    line.startsWith("event:") -> event = line.substringAfter(':').trim()
                    line.startsWith("data:") && (event == "put" || event == "patch") -> {
                        got = true
                        handleData(base, line.substringAfter(':').trim())
                    }
                }
            }
        }
        return got
    }

    private suspend fun handleData(base: String, data: String) {
        val m = Json.parseObject(data) ?: return
        val path = (m["path"] as? String).orEmpty()
        val payload = m["data"] ?: return
        val envelopes = mutableMapOf<String, Map<String, Any?>>()
        @Suppress("UNCHECKED_CAST")
        if (path == "/" && payload is Map<*, *>) {
            payload.forEach { (k, v) -> if (v is Map<*, *>) envelopes[k.toString()] = v as Map<String, Any?> }
        } else if (path.count { it == '/' } == 1 && payload is Map<*, *>) {
            envelopes[path.trimStart('/')] = payload as Map<String, Any?>
        }
        for ((key, env) in envelopes) {
            val verdict = Envelope.verify(cfg.token, Json.write(env), System.currentTimeMillis(), core.seenIds)
            val reply = when (verdict) {
                is Envelope.Verdict.Ok -> core.exec(verdict.cmd, verdict.args)
                is Envelope.Verdict.Rejected -> HubReply(false, "Rejected: ${verdict.reason}")
            }
            withContext(Dispatchers.IO) {
                try {
                    val id = (env["id"] as? String) ?: key
                    // Jawab sirf tab jab asli id ho; command entry hamesha saaf.
                    if (verdict is Envelope.Verdict.Ok) core.http.newCall(Request.Builder().url("$base/hub/res/$id.json").put(reply.toJson().toRequestBody(json)).build()).execute().close()
                    core.http.newCall(Request.Builder().url("$base/hub/cmd/$key.json").delete().build()).execute().close()
                } catch (_: Exception) { }
            }
        }
    }

    /** Status Firebase par (har 60 s) taaki door se Online/Battery dikhe. */
    suspend fun statusLoop(scope: CoroutineScope) {
        while (scope.isActive && cfg.firebase.isNotBlank()) {
            withContext(Dispatchers.IO) {
                try {
                    val body = Json.write(core.status().toMap()).toRequestBody(json)
                    core.http.newCall(Request.Builder().url("${cfg.firebase}/hub/status.json").put(body).build()).execute().close()
                } catch (_: Exception) { }
            }
            delay(60_000L)
        }
    }

    companion object {
        const val HELP = "Commands: /status /siren on|off /photo front|rear /torch on|off /say text /on|/off light|fan|night|cooler /guard off|silent|siren /files [path] /get path"
    }
}
