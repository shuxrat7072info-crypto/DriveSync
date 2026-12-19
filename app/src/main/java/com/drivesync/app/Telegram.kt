package com.drivesync.app

import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Telegram Bot API bilan oqimli (streaming) ishlash — xotira to'lib qolmaydi. */
object Telegram {

    class ApiException(val code: Int, message: String, val retryAfter: Int = 0) : Exception(message)

    private fun url(token: String, method: String) = URL("https://api.telegram.org/bot$token/$method")

    private fun mimeFor(fileName: String): String {
        return when (fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "mp3" -> "audio/mpeg"
            "amr" -> "audio/amr"
            "ogg", "opus" -> "audio/ogg"
            "wav" -> "audio/wav"
            "aac" -> "audio/aac"
            else -> "audio/mp4"
        }
    }

    private fun readResponse(conn: HttpURLConnection, token: String): JSONObject {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        if (text.isBlank()) {
            throw ApiException(code, "Bo'sh javob (HTTP $code)")
        }
        val json = try {
            JSONObject(text)
        } catch (_: Exception) {
            throw ApiException(code, "Noto'g'ri javob (HTTP $code)".replace(token, "***"))
        }
        if (!json.optBoolean("ok", false)) {
            val retry = json.optJSONObject("parameters")?.optInt("retry_after", 0) ?: 0
            val desc = json.optString("description", "Xato").replace(token, "***")
            throw ApiException(json.optInt("error_code", code), desc, retry)
        }
        return json
    }

    private fun postForm(token: String, method: String, params: Map<String, String>): JSONObject {
        val body = params.entries
            .joinToString("&") { URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8") }
            .toByteArray(Charsets.UTF_8)
        val conn = url(token, method).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 25_000
            conn.readTimeout = 35_000
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use { it.write(body) }
            return readResponse(conn, token)
        } finally {
            conn.disconnect()
        }
    }

    fun sendMessage(token: String, chatId: String, text: String, threadId: Long? = null) {
        val params = mutableMapOf("chat_id" to chatId, "text" to text)
        if (threadId != null && threadId > 0L) {
            params["message_thread_id"] = threadId.toString()
        }
        postForm(token, "sendMessage", params)
    }

    /** Yangi forum topic ochadi va uning ID'sini qaytaradi. */
    fun createTopic(token: String, chatId: String, name: String): Long {
        val json = postForm(token, "createForumTopic", mapOf("chat_id" to chatId, "name" to name))
        return json.getJSONObject("result").getLong("message_thread_id")
    }

    /** Xabarni bir guruhdan ikkinchi guruhga trafiksiz (server ichida) nusxa qiladi. */
    fun copyMessage(
        token: String,
        chatId: String,
        fromChatId: String,
        messageId: Long,
        threadId: Long? = null
    ): Long {
        val params = mutableMapOf(
            "chat_id" to chatId,
            "from_chat_id" to fromChatId,
            "message_id" to messageId.toString()
        )
        if (threadId != null && threadId > 0L) {
            params["message_thread_id"] = threadId.toString()
        }
        val json = postForm(token, "copyMessage", params)
        return json.getJSONObject("result").getLong("message_id")
    }

    /** Audio faylni to'g'ridan-to'g'ri oqim bilan yuboradi va message_id qaytaradi. */
    fun sendAudio(token: String, chatId: String, threadId: Long?, file: File, fileTimeMs: Long): Long {
        val boundary = "----ovoz" + System.currentTimeMillis()
        val conn = url(token, "sendAudio").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 25_000
            conn.readTimeout = 180_000
            conn.setChunkedStreamingMode(64 * 1024)
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")

            val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(fileTimeMs))
            val caption = "🎙 ${file.name}\n📅 $dateStr\n📁 ${file.length() / 1024} KB"
            val mime = mimeFor(file.name)

            BufferedOutputStream(conn.outputStream).use { out ->
                fun w(s: String) = out.write(s.toByteArray(Charsets.UTF_8))
                fun field(name: String, value: String) {
                    w("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
                }
                field("chat_id", chatId)
                if (threadId != null && threadId > 0L) {
                    field("message_thread_id", threadId.toString())
                }
                field("title", file.nameWithoutExtension)
                field("caption", caption)
                val safeName = file.name.replace("\"", "'").replace("\\", "_").replace("\r", "").replace("\n", "")
                w("--$boundary\r\nContent-Disposition: form-data; name=\"audio\"; filename=\"$safeName\"\r\nContent-Type: $mime\r\n\r\n")
                FileInputStream(file).use { it.copyTo(out) }
                w("\r\n--$boundary--\r\n")
            }
            val json = readResponse(conn, token)
            return json.getJSONObject("result").getLong("message_id")
        } finally {
            conn.disconnect()
        }
    }
}
