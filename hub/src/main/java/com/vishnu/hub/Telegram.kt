package com.vishnu.hub

import com.vishnu.hubproto.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.util.concurrent.TimeUnit

/** Telegram Bot API: sirf owner chat ko bhejna, sirf owner chat se sunna. */
class Telegram(private val cfg: HubConfig, base: OkHttpClient) {
    private val http = base.newBuilder().readTimeout(40, TimeUnit.SECONDS).build()

    fun configured() = cfg.tgToken.isNotBlank() && cfg.tgOwner.isNotBlank()
    private fun url(method: String) = "https://api.telegram.org/bot${cfg.tgToken}/$method"

    fun sendText(text: String): Boolean = try {
        if (!configured()) false else {
            val body = okhttp3.FormBody.Builder().add("chat_id", cfg.tgOwner).add("text", text.take(3500)).build()
            http.newCall(Request.Builder().url(url("sendMessage")).post(body).build()).execute().use { it.isSuccessful }
        }
    } catch (e: Exception) { false }

    fun sendFile(file: File, photo: Boolean, caption: String): Boolean = try {
        if (!configured() || !file.isFile) false else {
            val field = if (photo) "photo" else "document"
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("chat_id", cfg.tgOwner)
                .addFormDataPart("caption", caption.take(900))
                .addFormDataPart(field, file.name, file.asRequestBody("application/octet-stream".toMediaType()))
                .build()
            http.newCall(Request.Builder().url(url(if (photo) "sendPhoto" else "sendDocument")).post(body).build()).execute().use { it.isSuccessful }
        }
    } catch (e: Exception) { false }

    data class Update(val id: Long, val chatId: Long?, val text: String)
    class Poll(val code: Int, val updates: List<Update>)

    /** Long polling (25 s). Network chhodne par 'code' 0. */
    fun poll(offset: Long): Poll = try {
        val u = url("getUpdates") + "?timeout=25&offset=$offset&allowed_updates=%5B%22message%22%5D"
        http.newCall(Request.Builder().url(u).build()).execute().use { r ->
            if (!r.isSuccessful) Poll(r.code, emptyList()) else {
                val m = Json.parseObject(r.body?.string().orEmpty())
                val list = (m?.get("result") as? List<*>).orEmpty().mapNotNull { row ->
                    val up = row as? Map<*, *> ?: return@mapNotNull null
                    val id = (up["update_id"] as? Number)?.toLong() ?: return@mapNotNull null
                    val msg = up["message"] as? Map<*, *>
                    val chat = (msg?.get("chat") as? Map<*, *>)?.get("id") as? Number
                    Update(id, chat?.toLong(), (msg?.get("text") as? String).orEmpty())
                }
                Poll(200, list)
            }
        }
    } catch (e: Exception) { Poll(0, emptyList()) }
}
