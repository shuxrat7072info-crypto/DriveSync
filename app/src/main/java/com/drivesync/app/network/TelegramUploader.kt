package com.drivesync.app.network

import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.InputStream
import java.util.concurrent.TimeUnit

class TelegramUploader {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun uploadAudio(
        botToken: String,
        chatId: String,
        fileName: String,
        inputStream: InputStream,
        caption: String? = null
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
