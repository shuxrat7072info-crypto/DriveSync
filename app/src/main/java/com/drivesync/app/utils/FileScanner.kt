package com.drivesync.app.utils

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.drivesync.app.network.GoogleDriveUploader
import com.drivesync.app.network.TelegramUploader
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FileScanner(private val context: Context) {

    private val prefManager = PrefManager(context)
    private val telegramUploader = TelegramUploader()
    private val googleDriveUploader = GoogleDriveUploader()

    data class ScanResult(
        val totalFound: Int,
        val newUploaded: Int,
        val failedCount: Int,
        val message: String
    )

    fun scanAndSync(onProgress: ((String) -> Unit)? = null): ScanResult {
        val folderUriStr = prefManager.folderUri
        if (folderUriStr.isBlank()) {
            return ScanResult(0, 0, 0, "Ovozli xabarlar papkasi tanlanmagan!")
        }

        val treeUri = Uri.parse(folderUriStr)
        val directory = DocumentFile.fromTreeUri(context, treeUri)

        if (directory == null || !directory.exists() || !directory.isDirectory) {
            return ScanResult(0, 0, 0, "Papka topilmadi yoki unga kirish huquqi yo'q!")
        }

        val allFiles = directory.listFiles()
        val m4aFiles = allFiles.filter { docFile ->
            docFile.isFile && (docFile.name?.endsWith(".m4a", ignoreCase = true) == true)
        }.sortedBy { it.lastModified() } // eskilaridan boshlab tartiblash

        var uploadedCount = 0
        var failedCount = 0

        onProgress?.invoke("Jami topilgan .m4a fayllar: ${m4aFiles.size}")

        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val dayFormat = SimpleDateFormat("dd.MM.yyyy", Locale.getDefault())
        val filterStart = prefManager.filterStartDateMillis

        for (file in m4aFiles) {
            val fileName = file.name ?: continue
            val fileSize = file.length()
            val fileModified = file.lastModified()

            // 1. Agar foydalanuvchi ma'lum sanadan boshlashni tanlagan bo'lsa, undan oldingilarini o'tkazib yuboramiz
            if (filterStart > 0L && fileModified < filterStart) {
                continue
            }

            // 2. Agar bu fayl avval muvaffaqiyatli yuklangan bo'lsa, o'tkazib yuboramiz
            if (prefManager.isFileSynced(fileName, fileSize)) {
                continue
            }

            onProgress?.invoke("Yangi fayl: $fileName. Yuklanmoqda...")

            try {
                val fileBytes = context.contentResolver.openInputStream(file.uri)?.use {
                    it.readBytes()
                }

                if (fileBytes == null || fileBytes.isEmpty()) {
                    Log.e("FileScanner", "Fayl bo'sh: $fileName")
                    failedCount++
                    continue
                }

                var tgSuccess = true
                var driveSuccess = true

                // 1. Telegram Botga yuborish
                if (prefManager.botToken.isNotBlank() && prefManager.chatId.isNotBlank()) {
                    val fileDate = Date(fileModified)
                    val dateDayStr = dayFormat.format(fileDate)

                    var threadId: Int? = null

                    // Agar guruh ichida kunlik Topic ochish yoqilgan bo'lsa:
                    if (prefManager.enableTopics) {
                        var cachedId = prefManager.getTopicIdForDate(dateDayStr)
                        if (cachedId <= 0) {
                            onProgress?.invoke("Guruhda '$dateDayStr' nomli yangi mavzu (Topic) ochilmoqda...")
                            val topicRes = telegramUploader.createDateTopic(
                                botToken = prefManager.botToken,
                                chatId = prefManager.chatId,
                                topicName = "📅 $dateDayStr"
                            )
                            if (topicRes.isSuccess) {
                                cachedId = topicRes.getOrThrow()
                                prefManager.saveTopicIdForDate(dateDayStr, cachedId)
                                onProgress?.invoke("Mavzu ochildi (ID: $cachedId)")
                            } else {
                                Log.w("FileScanner", "Topic ochishda xato: ${topicRes.exceptionOrNull()?.message}")
                            }
                        }
                        if (cachedId > 0) {
                            threadId = cachedId
                        }
                    }

                    val caption = "🎙 Yangi ovozli xabar: $fileName\n" +
                            "📅 Sana: ${dateFormat.format(fileDate)}\n" +
                            "📁 Hajmi: ${fileSize / 1024} KB"

                    val tgRes = telegramUploader.uploadAudio(
                        botToken = prefManager.botToken,
                        chatId = prefManager.chatId,
                        fileName = fileName,
                        inputStream = ByteArrayInputStream(fileBytes),
                        caption = caption,
                        messageThreadId = threadId
                    )
                    if (tgRes.isFailure) {
                        Log.e("FileScanner", "Telegram xatoligi: ${tgRes.exceptionOrNull()?.message}")
                        tgSuccess = false
                    }
                }

                // 2. Google Drivega yuborish
                if (prefManager.driveUrl.isNotBlank()) {
                    val driveRes = googleDriveUploader.uploadFile(
                        webAppUrl = prefManager.driveUrl,
                        fileName = fileName,
                        inputStream = ByteArrayInputStream(fileBytes)
                    )
                    if (driveRes.isFailure) {
                        Log.e("FileScanner", "Drive xatoligi: ${driveRes.exceptionOrNull()?.message}")
                        driveSuccess = false
                    }
                }

                // Agar ikkalasiga ham muvaffaqiyatli yuklansa
                if (tgSuccess && driveSuccess) {
                    prefManager.markFileSynced(fileName, fileSize)
                    uploadedCount++
                    onProgress?.invoke("✅ Yuklandi: $fileName")
                } else {
                    failedCount++
                    onProgress?.invoke("❌ Xatolik yuz berdi: $fileName")
                }

            } catch (e: Exception) {
                Log.e("FileScanner", "Faylni o'qishda xatolik: $fileName", e)
                failedCount++
                onProgress?.invoke("❌ Xato ($fileName): ${e.localizedMessage}")
            }
        }

        val nowStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        prefManager.lastSyncTime = "$nowStr ($uploadedCount ta yangi yuklandi)"

        val resultMsg = "Skan yakunlandi [$nowStr]. Yangi: $uploadedCount ta, Xatolar: $failedCount ta."
        return ScanResult(m4aFiles.size, uploadedCount, failedCount, resultMsg)
    }
}
