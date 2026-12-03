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

    private fun readBody(conn: HttpURLConnection): Pair<Int, String> {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
        val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }?.trim() ?: ""
        return code to body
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

        var code: Int
        var body: String
        var redirectLocation: String? = null

        val conn = URL(cleanUrl).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 30_000
            conn.readTimeout = 120_000
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setFixedLengthStreamingMode(payload.size)
            conn.outputStream.use { it.write(payload) }

            code = conn.responseCode
            if (code in 301..303 || code == 307 || code == 308) {
                redirectLocation = conn.getHeaderField("Location")
                body = ""
            } else {
                val res = readBody(conn)
                code = res.first
                body = res.second
            }
        } finally {
            conn.disconnect()
        }

        // Apps Script 302 redirect javobini xavfsiz GET bilan o'qish
        if (!redirectLocation.isNullOrBlank()) {
            if (!redirectLocation.startsWith("https://", ignoreCase = true)) {
                throw Exception("Drive xavfsiz bo'lmagan redirect qaytardi")
            }
            val getConn = URL(redirectLocation).openConnection() as HttpURLConnection
            try {
                getConn.requestMethod = "GET"
                getConn.connectTimeout = 30_000
                getConn.readTimeout = 60_000
                val res = readBody(getConn)
                code = res.first
                body = res.second
            } finally {
                getConn.disconnect()
            }
        }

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
    }
}
