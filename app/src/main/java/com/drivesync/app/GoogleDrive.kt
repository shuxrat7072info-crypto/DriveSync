package com.drivesync.app

import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** Ixtiyoriy Google Drive Web App (Apps Script) yuklovchi. */
object GoogleDrive {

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

    fun uploadFile(webAppUrl: String, file: File) {
        val cleanUrl = webAppUrl.trim()
        if (!cleanUrl.startsWith("https://", ignoreCase = true)) {
            throw IllegalArgumentException("Drive URL https:// bilan boshlanishi shart")
        }
        if (file.length() > 35L * 1024L * 1024L) {
            throw IllegalArgumentException("Fayl 35 MB dan katta (Apps Script limiti)")
        }

        val bytes = file.readBytes()
        val payload = JSONObject().apply {
            put("filename", file.name)
            put("mimeType", mimeFor(file.name))
            put("base64", Base64.encodeToString(bytes, Base64.NO_WRAP))
        }.toString().toByteArray(Charsets.UTF_8)

        val conn = URL(cleanUrl).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 30_000
            conn.readTimeout = 120_000
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setFixedLengthStreamingMode(payload.size)
            conn.outputStream.use { it.write(payload) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val body = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()

            if (code !in 200..299) {
                throw Exception("Drive HTTP $code")
            }
            if (body.startsWith("{")) {
                val json = JSONObject(body)
                if (json.optString("status") == "success" || json.has("fileId")) return
                throw Exception("Drive xato: ${json.optString("message", body)}")
            } else if (body.contains("<html", ignoreCase = true)) {
                throw Exception("Drive ruxsati 'Anyone' qilib deploy qilinmagan")
            } else {
                throw Exception("Drive kutilmagan javob (HTTP $code)")
            }
        } finally {
            conn.disconnect()
        }
    }
}
