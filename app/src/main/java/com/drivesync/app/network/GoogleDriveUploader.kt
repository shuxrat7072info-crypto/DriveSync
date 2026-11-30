package com.drivesync.app.network

import android.util.Base64
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.InputStream
import java.util.concurrent.TimeUnit

class GoogleDriveUploader {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /**
     * Google Drive Web App (Google Apps Script) orqali faylni Google Drive papkaga yuklash
     */
    fun uploadFile(
        webAppUrl: String,
        fileName: String,
        inputStream: InputStream
    ): Result<String> {
        if (webAppUrl.isBlank()) {
            return Result.failure(Exception("Google Drive Web App URL kiritilmagan!"))
        }

        return try {
            val fileBytes = inputStream.readBytes()
            val base64Data = Base64.encodeToString(fileBytes, Base64.NO_WRAP)

            val jsonObject = JSONObject().apply {
                put("filename", fileName)
                put("mimeType", "audio/m4a")
                put("base64", base64Data)
            }

            val mediaType = "application/json; charset=utf-8".toMediaTypeOrNull()
            val requestBody = jsonObject.toString().toRequestBody(mediaType)

            val request = Request.Builder()
                .url(webAppUrl)
                .post(requestBody)
                .build()

            client.newCall(request).execute().use { response ->
                val bodyString = response.body?.string().orEmpty()
                if (response.isSuccessful && (bodyString.contains("success") || bodyString.contains("fileId") || response.code in 200..299)) {
                    Result.success("Google Drivega muvaffaqiyatli yuklandi: $fileName")
                } else {
                    Result.failure(Exception("Google Drive xatosi (${response.code}): $bodyString"))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
