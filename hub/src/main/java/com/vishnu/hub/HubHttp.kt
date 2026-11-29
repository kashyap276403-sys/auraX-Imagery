package com.vishnu.hub

import com.vishnu.hubproto.Envelope
import com.vishnu.hubproto.HubReply
import com.vishnu.hubproto.Json
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/** Port 8080 par chhota HTTP server: /ping (khula), /status (signed headers), POST /cmd (signed envelope). */
class HubHttp(private val core: HubCore, private val port: Int = 8080) {
    private var server: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(4)
    @Volatile private var running = false

    fun start(): Boolean = try {
        server = ServerSocket(port)
        running = true
        Thread({
            while (running) {
                val s = try { server?.accept() } catch (e: Exception) { null } ?: break
                pool.execute { handle(s) }
            }
        }, "hub-http").apply { isDaemon = true }.start()
        true
    } catch (e: Exception) { false }

    fun stop() {
        running = false
        try { server?.close() } catch (_: Exception) {}
        pool.shutdownNow()
    }

    private fun handle(s: Socket) {
        s.use {
            try {
                s.soTimeout = 10_000
                val input = s.getInputStream()
                val head = readHead(input) ?: return
                val lines = head.split("\r\n")
                val parts = lines[0].split(' ')
                if (parts.size < 2) return
                val headers = lines.drop(1).filter { ':' in it }.associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
                val len = headers["content-length"]?.toIntOrNull() ?: 0
                if (len > 65_536) { reply(s, 413, "too large"); return }
                val body = if (len > 0) String(readBody(input, len), Charsets.UTF_8) else ""
                val now = System.currentTimeMillis()
                when {
                    parts[0] == "GET" && parts[1] == "/ping" -> reply(s, 200, "vishnu-hub")
                    parts[0] == "GET" && parts[1] == "/status" -> {
                        val ts = headers["x-vishnu-ts"]?.toLongOrNull()
                        val sig = headers["x-vishnu-sig"]
                        if (ts == null || sig == null || !Envelope.verifyStatus(core.cfg.token, ts, sig, now)) reply(s, 401, "unauthorized")
                        else reply(s, 200, Json.write(core.status().toMap()))
                    }
                    parts[0] == "POST" && parts[1] == "/cmd" -> {
                        when (val v = Envelope.verify(core.cfg.token, body, now, core.seenIds)) {
                            is Envelope.Verdict.Rejected -> reply(s, 401, HubReply(false, "Rejected: ${v.reason}").toJson())
                            is Envelope.Verdict.Ok -> reply(s, 200, runBlocking { core.exec(v.cmd, v.args) }.toJson())
                        }
                    }
                    else -> reply(s, 404, "not found")
                }
            } catch (_: Exception) { }
        }
    }

    private fun readHead(i: InputStream): String? {
        val out = ByteArrayOutputStream()
        var last4 = 0
        while (out.size() < 8192) {
            val b = i.read()
            if (b < 0) return null
            out.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) return String(out.toByteArray(), Charsets.ISO_8859_1).removeSuffix("\r\n\r\n")
        }
        return null
    }

    private fun readBody(i: InputStream, len: Int): ByteArray {
        val buf = ByteArray(len)
        var n = 0
        while (n < len) { val r = i.read(buf, n, len - n); if (r < 0) break; n += r }
        return buf.copyOf(n)
    }

    private fun reply(s: Socket, code: Int, text: String) {
        val b = text.toByteArray(Charsets.UTF_8)
        val status = when (code) { 200 -> "OK"; 401 -> "Unauthorized"; 404 -> "Not Found"; 413 -> "Payload Too Large"; else -> "Error" }
        s.getOutputStream().apply {
            write("HTTP/1.1 $code $status\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray())
            write(b); flush()
        }
    }
}
