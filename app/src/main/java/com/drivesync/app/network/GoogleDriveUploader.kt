package com.drivesync.app.network

import android.util.Base64
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

class GoogleDriveUploader {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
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

    /**
     * Google Drive Web App (Google Apps Script) orqali faylni Google Drive papkaga yuklash
     */
    fun uploadFile(
        webAppUrl: String,
        fileName: String,
        fileBytes: ByteArray
    ): Result<String> {
        val cleanUrl = webAppUrl.trim()
        if (cleanUrl.isBlank()) {
            return Result.failure(Exception("Google Drive Web App URL kiritilmagan!"))
        }

        if (!cleanUrl.startsWith("https://", ignoreCase = true)) {
            return Result.failure(Exception("Xavfsizlik xatosi: Google Drive URL faqat https:// bilan boshlanishi shart!"))
        }

        if (fileBytes.size > 35 * 1024 * 1024) {
            return Result.failure(Exception("Fayl Google Apps Script limiti (35 MB) dan katta: $fileName"))
        }

        val base64Data = Base64.encodeToString(fileBytes, Base64.NO_WRAP)
        val jsonObject = JSONObject().apply {
            put("filename", fileName)
            put("mimeType", detectAudioMimeType(fileName))
            put("base64", base64Data)
        }

        val mediaType = "application/json; charset=utf-8".toMediaTypeOrNull()
        val requestBody = jsonObject.toString().toRequestBody(mediaType)

        var lastError: Exception = Exception("Google Drivega yuklab bo'lmadi")
        for (attempt in 1..2) {
            try {
                val request = Request.Builder()
                    .url(cleanUrl)
                    .post(requestBody)
                    .build()

                client.newCall(request).execute().use { response ->
                    val bodyString = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return Result.failure(Exception("Google Drive HTTP xatosi (${response.code}): $bodyString"))
                    }

                    val trimmed = bodyString.trim()
                    return if (trimmed.startsWith("{")) {
                        val json = JSONObject(trimmed)
                        val status = json.optString("status", "")
                        if (status == "success" || json.has("fileId")) {
                            Result.success("Google Drivega muvaffaqiyatli yuklandi: $fileName")
                        } else {
                            val errMsg = json.optString("message", trimmed)
                            Result.failure(Exception("Google Drive xatosi: $errMsg"))
                        }
                    } else if (trimmed.contains("<html", ignoreCase = true)) {
                        Result.failure(Exception("Google Drive ruxsat xatosi: Apps Script 'Who has access: Anyone' qilib deploy qilinmagan"))
                    } else {
                        Result.failure(Exception("Google Drive kutilmagan javob (${response.code}): ${trimmed.take(200)}"))
                    }
                }
            } catch (e: IOException) {
                lastError = Exception((e.message ?: "Tarmoq xatosi").replace(cleanUrl, "***"))
                if (attempt < 2) {
                    try {
                        Thread.sleep(2500L)
                    } catch (_: InterruptedException) {
                        return Result.failure(lastError)
                    }
                }
            } catch (e: Exception) {
                return Result.failure(Exception((e.message ?: "Xatolik").replace(cleanUrl, "***")))
            }
        }
        return Result.failure(lastError)
    }
}
