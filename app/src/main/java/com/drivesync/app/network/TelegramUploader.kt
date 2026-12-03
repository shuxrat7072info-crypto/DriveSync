package com.drivesync.app.network

import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

class TelegramUploader {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private fun detectAudioMimeType(fileName: String): String {
        return when (fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "mp3" -> "audio/mpeg"
            "amr" -> "audio/amr"
            "ogg", "opus" -> "audio/ogg"
            "wav" -> "audio/wav"
            "aac" -> "audio/aac"
            else -> "audio/mp4"
        }
    }

    private fun isTelegramOk(bodyString: String): Boolean {
        return try {
            JSONObject(bodyString).optBoolean("ok", false)
        } catch (_: Exception) {
            false
        }
    }

    private fun extractRetryAfterSeconds(bodyString: String): Long {
        return try {
            val json = JSONObject(bodyString)
            json.optJSONObject("parameters")?.optLong("retry_after", 5L) ?: 5L
        } catch (_: Exception) {
            5L
        }
    }

    private fun sanitizeError(e: Exception, botToken: String): Exception {
        val msg = (e.message ?: e.javaClass.simpleName).let {
            if (botToken.isNotBlank()) it.replace(botToken, "***") else it
        }
        return Exception(msg)
    }

    /**
     * Guruh ichida kunlik sana bilan Topic (Mavzu) ochish
     */
    fun createDateTopic(
        botToken: String,
        chatId: String,
        topicName: String
    ): Result<Int> {
        val jsonObject = JSONObject().apply {
            put("chat_id", chatId)
            put("name", topicName)
        }

        val mediaType = "application/json; charset=utf-8".toMediaTypeOrNull()
        val requestBody = jsonObject.toString().toRequestBody(mediaType)

        var lastError: Exception = Exception("Topic ochib bo'lmadi")
        for (attempt in 1..3) {
            try {
                val request = Request.Builder()
                    .url("https://api.telegram.org/bot$botToken/createForumTopic")
                    .post(requestBody)
                    .build()

                client.newCall(request).execute().use { response ->
                    val bodyString = response.body?.string().orEmpty()
                    if (response.isSuccessful && isTelegramOk(bodyString)) {
                        val json = JSONObject(bodyString)
                        val threadId = json.getJSONObject("result").getInt("message_thread_id")
                        return Result.success(threadId)
                    }
                    if (response.code == 429 && attempt < 3) {
                        val waitSec = extractRetryAfterSeconds(bodyString).coerceIn(1L, 30L)
                        Thread.sleep(waitSec * 1000L)
                    } else {
                        return Result.failure(Exception("Topic ochib bo'lmadi (${response.code}): $bodyString"))
                    }
                }
            } catch (e: IOException) {
                lastError = sanitizeError(e, botToken)
                if (attempt < 3) {
                    try {
                        Thread.sleep(2000L)
                    } catch (_: InterruptedException) {
                        return Result.failure(lastError)
                    }
                }
            } catch (e: Exception) {
                return Result.failure(sanitizeError(e, botToken))
            }
        }
        return Result.failure(lastError)
    }

    /**
     * Oddiy matnli xabar yuborish (parolni tiklash OTP kodi uchun)
     */
    fun sendMessage(
        botToken: String,
        chatId: String,
        text: String
    ): Result<String> {
        val jsonObject = JSONObject().apply {
            put("chat_id", chatId)
            put("text", text)
        }
        val mediaType = "application/json; charset=utf-8".toMediaTypeOrNull()
        val requestBody = jsonObject.toString().toRequestBody(mediaType)

        var lastError: Exception = Exception("Xabar yuborib bo'lmadi")
        for (attempt in 1..2) {
            try {
                val request = Request.Builder()
                    .url("https://api.telegram.org/bot$botToken/sendMessage")
                    .post(requestBody)
                    .build()

                client.newCall(request).execute().use { response ->
                    val bodyString = response.body?.string().orEmpty()
                    if (response.isSuccessful && isTelegramOk(bodyString)) {
                        return Result.success("Yuborildi")
                    }
                    return Result.failure(Exception("Telegram xatosi (${response.code}): $bodyString"))
                }
            } catch (e: IOException) {
                lastError = sanitizeError(e, botToken)
                if (attempt < 2) {
                    try {
                        Thread.sleep(1500L)
                    } catch (_: InterruptedException) {
                        return Result.failure(lastError)
                    }
                }
            } catch (e: Exception) {
                return Result.failure(sanitizeError(e, botToken))
            }
        }
        return Result.failure(lastError)
    }

    /**
     * Audio faylni yuborish (agar messageThreadId berilsa, o'sha Topic ichiga tushadi)
     */
    fun uploadAudio(
        botToken: String,
        chatId: String,
        fileName: String,
        audioBytes: ByteArray,
        caption: String? = null,
        messageThreadId: Int? = null
    ): Result<String> {
        val mediaType = detectAudioMimeType(fileName).toMediaTypeOrNull()
        val fileBody = audioBytes.toRequestBody(mediaType)

        val multipartBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("chat_id", chatId)
            .addFormDataPart("audio", fileName, fileBody)
            .addFormDataPart("title", fileName)

        if (messageThreadId != null && messageThreadId > 0) {
            multipartBuilder.addFormDataPart("message_thread_id", messageThreadId.toString())
        }

        if (!caption.isNullOrBlank()) {
            multipartBuilder.addFormDataPart("caption", caption)
        }

        val requestBody = multipartBuilder.build()

        var lastError: Exception = Exception("Telegramga yuklab bo'lmadi")
        for (attempt in 1..3) {
            try {
                val request = Request.Builder()
                    .url("https://api.telegram.org/bot$botToken/sendAudio")
                    .post(requestBody)
                    .build()

                client.newCall(request).execute().use { response ->
                    val bodyString = response.body?.string().orEmpty()
                    if (response.isSuccessful && isTelegramOk(bodyString)) {
                        return Result.success("Telegramga muvaffaqiyatli yuklandi: $fileName")
                    }
                    if (response.code == 429 && attempt < 3) {
                        val waitSec = extractRetryAfterSeconds(bodyString).coerceIn(1L, 35L)
                        Thread.sleep(waitSec * 1000L)
                    } else {
                        return Result.failure(Exception("Telegram xatosi (${response.code}): $bodyString"))
                    }
                }
            } catch (e: IOException) {
                lastError = sanitizeError(e, botToken)
                if (attempt < 3) {
                    try {
                        Thread.sleep(2500L)
                    } catch (_: InterruptedException) {
                        return Result.failure(lastError)
                    }
                }
            } catch (e: Exception) {
                return Result.failure(sanitizeError(e, botToken))
            }
        }
        return Result.failure(lastError)
    }
}
