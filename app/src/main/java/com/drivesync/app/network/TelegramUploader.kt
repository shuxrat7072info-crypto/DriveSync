package com.drivesync.app.network

import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.InputStream
import java.util.concurrent.TimeUnit

class TelegramUploader {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /**
     * Guruh ichida kunlik sana bilan Topic (Mavzu) ochish
     */
    fun createDateTopic(
        botToken: String,
        chatId: String,
        topicName: String
    ): Result<Int> {
        return try {
            val jsonObject = JSONObject().apply {
                put("chat_id", chatId)
                put("name", topicName)
            }

            val mediaType = "application/json; charset=utf-8".toMediaTypeOrNull()
            val requestBody = jsonObject.toString().toRequestBody(mediaType)

            val request = Request.Builder()
                .url("https://api.telegram.org/bot$botToken/createForumTopic")
                .post(requestBody)
                .build()

            client.newCall(request).execute().use { response ->
                val bodyString = response.body?.string().orEmpty()
                if (response.isSuccessful && bodyString.contains("\"ok\":true")) {
                    val json = JSONObject(bodyString)
                    val threadId = json.getJSONObject("result").getInt("message_thread_id")
                    Result.success(threadId)
                } else {
                    Result.failure(Exception("Topic ochib bo'lmadi: $bodyString"))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Audio faylni yuborish (agar messageThreadId berilsa, o'sha Topic ichiga tushadi)
     */
    fun uploadAudio(
        botToken: String,
        chatId: String,
        fileName: String,
        inputStream: InputStream,
        caption: String? = null,
        messageThreadId: Int? = null
    ): Result<String> {
        return try {
            val audioBytes = inputStream.readBytes()
            val mediaType = "audio/m4a".toMediaTypeOrNull()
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
            val request = Request.Builder()
                .url("https://api.telegram.org/bot$botToken/sendAudio")
                .post(requestBody)
                .build()

            client.newCall(request).execute().use { response ->
                val bodyString = response.body?.string().orEmpty()
                if (response.isSuccessful && bodyString.contains("\"ok\":true")) {
                    Result.success("Telegramga muvaffaqiyatli yuklandi: $fileName")
                } else {
                    Result.failure(Exception("Telegram xatosi (${response.code}): $bodyString"))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
