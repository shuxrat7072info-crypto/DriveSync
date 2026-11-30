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
        return try {
            val folderUriStr = prefManager.folderUri
            if (folderUriStr.isBlank()) {
                val msg = "Ovozli xabarlar papkasi tanlanmagan!"
                onProgress?.invoke("❌ $msg")
                return ScanResult(0, 0, 0, msg)
            }

            val treeUri = Uri.parse(folderUriStr)
            onProgress?.invoke("Papka tekshirilmoqda...")

            val directory = DocumentFile.fromTreeUri(context, treeUri)
            if (directory == null || !directory.exists() || !directory.isDirectory) {
                val msg = "Papka topilmadi yoki unga kirish huquqi yo'q!"
                onProgress?.invoke("❌ $msg")
                return ScanResult(0, 0, 0, msg)
            }

            onProgress?.invoke("Fayllar ro'yxati olinmoqda...")
            val allFiles = directory.listFiles() ?: emptyArray()
            onProgress?.invoke("Papkada jami ${allFiles.size} ta fayl topildi.")

            // .m4a, .mp3, .amr audio fayllarini tekshirish
            val audioFiles = allFiles.filter { docFile ->
                if (!docFile.isFile) return@filter false
                val name = docFile.name?.lowercase() ?: return@filter false
                name.endsWith(".m4a") || name.endsWith(".mp3") || name.endsWith(".amr")
            }.sortedBy { it.lastModified() }

            if (audioFiles.isEmpty()) {
                val msg = "Papkada birorta ham audio (.m4a) fayl topilmadi!"
                onProgress?.invoke("⚠️ $msg")
                return ScanResult(0, 0, 0, msg)
            }

            onProgress?.invoke("Audio fayllar soni: ${audioFiles.size} ta.")

            val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            val dayFormat = SimpleDateFormat("dd.MM.yyyy", Locale.getDefault())
            val filterStart = prefManager.filterStartDateMillis

            var uploadedCount = 0
            var failedCount = 0
            var skippedOldCount = 0
            var skippedAlreadySynced = 0

            for (file in audioFiles) {
                val fileName = file.name ?: continue
                val fileSize = file.length()
                val fileModified = file.lastModified()

                // 1. Sana filtri
                if (filterStart > 0L && fileModified < filterStart) {
                    skippedOldCount++
                    continue
                }

                // 2. Avval yuklanganmi?
                if (prefManager.isFileSynced(fileName, fileSize)) {
                    skippedAlreadySynced++
                    continue
                }

                onProgress?.invoke("Yangi fayl: $fileName (${fileSize / 1024} KB). Yuklanmoqda...")

                val fileBytes = context.contentResolver.openInputStream(file.uri)?.use {
                    it.readBytes()
                }

                if (fileBytes == null || fileBytes.isEmpty()) {
                    onProgress?.invoke("⚠️ Fayl bo'sh: $fileName")
                    failedCount++
                    continue
                }

                var tgSuccess = true
                var driveSuccess = true

                // Telegram
                if (prefManager.botToken.isNotBlank() && prefManager.chatId.isNotBlank()) {
                    val fileDate = Date(fileModified)
                    val dateDayStr = dayFormat.format(fileDate)
                    var threadId: Int? = null

                    if (prefManager.enableTopics) {
                        var cachedId = prefManager.getTopicIdForDate(dateDayStr)
                        if (cachedId <= 0) {
                            onProgress?.invoke("Guruhda '$dateDayStr' mavzusi (Topic) ochilmoqda...")
                            val topicRes = telegramUploader.createDateTopic(
                                botToken = prefManager.botToken,
                                chatId = prefManager.chatId,
                                topicName = "📅 $dateDayStr"
                            )
                            if (topicRes.isSuccess) {
                                cachedId = topicRes.getOrThrow()
                                prefManager.saveTopicIdForDate(dateDayStr, cachedId)
                                onProgress?.invoke("Topic ochildi (ID: $cachedId)")
                            } else {
                                onProgress?.invoke("⚠️ Topic ochib bo'lmadi: ${topicRes.exceptionOrNull()?.message}")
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
                        val err = tgRes.exceptionOrNull()?.message ?: "Noma'lum xato"
                        onProgress?.invoke("❌ Telegram xatosi: $err")
                        tgSuccess = false
                    }
                }

                // Google Drive
                if (prefManager.driveUrl.isNotBlank()) {
                    val driveRes = googleDriveUploader.uploadFile(
                        webAppUrl = prefManager.driveUrl,
                        fileName = fileName,
                        inputStream = ByteArrayInputStream(fileBytes)
                    )
                    if (driveRes.isFailure) {
                        val err = driveRes.exceptionOrNull()?.message ?: "Drive xatosi"
                        onProgress?.invoke("❌ Google Drive xatosi: $err")
                        driveSuccess = false
                    }
                }

                if (tgSuccess && driveSuccess) {
                    prefManager.markFileSynced(fileName, fileSize)
                    uploadedCount++
                    onProgress?.invoke("✅ Muvaffaqiyatli yuklandi: $fileName")
                } else {
                    failedCount++
                }
            }

            if (skippedOldCount > 0) {
                onProgress?.invoke("Eski sanadagi $skippedOldCount ta fayl o'tkazib yuborildi.")
            }
            if (skippedAlreadySynced > 0) {
                onProgress?.invoke("Oldin yuklangan $skippedAlreadySynced ta fayl o'tkazib yuborildi.")
            }

            val nowStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            prefManager.lastSyncTime = "$nowStr ($uploadedCount ta yangi yuklandi)"

            val resultMsg = "Skan yakunlandi [$nowStr]. Yangi: $uploadedCount ta, Xatolar: $failedCount ta."
            ScanResult(audioFiles.size, uploadedCount, failedCount, resultMsg)
        } catch (t: Throwable) {
            val err = "Skanerlashda xatolik: ${t.localizedMessage ?: t.javaClass.simpleName}"
            Log.e("FileScanner", "Scan error", t)
            onProgress?.invoke("❌ $err")
            ScanResult(0, 0, 1, err)
        }
    }
}
