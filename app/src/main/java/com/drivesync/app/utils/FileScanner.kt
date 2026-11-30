package com.drivesync.app.utils

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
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

    data class AudioItem(
        val uri: Uri,
        val name: String,
        val size: Long,
        val lastModified: Long
    )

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

            val audioList = ArrayList<AudioItem>()

            // 1. TURBO TEZLIK: 10,000+ fayllarni ContentResolver orqali bir necha millisoniyada o'qish
            var usedFastCursor = false
            try {
                val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
                val projection = arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
                )

                onProgress?.invoke("Fayllar tezkor indekslanmoqda...")
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                    val modCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                    while (cursor.moveToNext()) {
                        val docId = if (idCol != -1) cursor.getString(idCol) else continue
                        val name = if (nameCol != -1) cursor.getString(nameCol) else continue
                        val lower = name.lowercase()
                        if (!lower.endsWith(".m4a") && !lower.endsWith(".mp3") && !lower.endsWith(".amr") && !lower.endsWith(".aac")) {
                            continue
                        }

                        val size = if (sizeCol != -1) cursor.getLong(sizeCol) else 0L
                        val mod = if (modCol != -1) cursor.getLong(modCol) else 0L
                        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)

                        audioList.add(AudioItem(fileUri, name, size, mod))
                    }
                    usedFastCursor = true
                }
            } catch (e: Exception) {
                Log.w("FileScanner", "Tezkor kursor xatosi, fallback ishlatiladi", e)
            }

            // Fallback: agar tezkor kursor ishlamasa DocumentFile ishlatiladi
            if (!usedFastCursor) {
                val directory = DocumentFile.fromTreeUri(context, treeUri)
                if (directory == null || !directory.exists()) {
                    val msg = "Papka topilmadi!"
                    onProgress?.invoke("❌ $msg")
                    return ScanResult(0, 0, 0, msg)
                }
                val files = directory.listFiles() ?: emptyArray()
                for (doc in files) {
                    val name = doc.name ?: continue
                    val lower = name.lowercase()
                    if (doc.isFile && (lower.endsWith(".m4a") || lower.endsWith(".mp3") || lower.endsWith(".amr"))) {
                        audioList.add(AudioItem(doc.uri, name, doc.length(), doc.lastModified()))
                    }
                }
            }

            onProgress?.invoke("Jami audio fayllar: ${audioList.size} ta.")

            if (audioList.isEmpty()) {
                val msg = "Papkada birorta ham audio (.m4a/.mp3) topilmadi."
                onProgress?.invoke("⚠️ $msg")
                return ScanResult(0, 0, 0, msg)
            }

            // Sanasi bo'yicha eskilaridan boshlab xotirada tezkor tartiblash
            audioList.sortBy { it.lastModified }

            val filterStart = prefManager.filterStartDateMillis
            val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            val dayFormat = SimpleDateFormat("dd.MM.yyyy", Locale.getDefault())

            var uploadedCount = 0
            var failedCount = 0
            var skippedOldCount = 0
            var skippedAlreadySynced = 0

            // Tanlangan sanadan keyingi fayllar sonini bilish
            val eligibleFiles = audioList.filter {
                if (filterStart > 0L && it.lastModified < filterStart) {
                    skippedOldCount++
                    false
                } else if (prefManager.isFileSynced(it.name, it.size)) {
                    skippedAlreadySynced++
                    false
                } else {
                    true
                }
            }

            onProgress?.invoke("Eski sanadagi $skippedOldCount ta fayl o'tkazib yuborildi.")
            if (skippedAlreadySynced > 0) {
                onProgress?.invoke("Oldin yuklangan $skippedAlreadySynced ta fayl o'tkazildi.")
            }
            onProgress?.invoke("Yuborilishi kerak bo'lgan yangi fayllar: ${eligibleFiles.size} ta.")

            for (file in eligibleFiles) {
                onProgress?.invoke("Yuklanmoqda: ${file.name} (${file.size / 1024} KB)...")

                val fileBytes = context.contentResolver.openInputStream(file.uri)?.use {
                    it.readBytes()
                }

                if (fileBytes == null || fileBytes.isEmpty()) {
                    onProgress?.invoke("⚠️ Fayl bo'sh: ${file.name}")
                    failedCount++
                    continue
                }

                var tgSuccess = true
                var driveSuccess = true

                // Telegramga yuborish
                if (prefManager.botToken.isNotBlank() && prefManager.chatId.isNotBlank()) {
                    val fileDate = Date(file.lastModified)
                    val dateDayStr = dayFormat.format(fileDate)
                    var threadId: Int? = null

                    if (prefManager.enableTopics) {
                        var cachedId = prefManager.getTopicIdForDate(dateDayStr)
                        if (cachedId <= 0) {
                            onProgress?.invoke("Guruhda '$dateDayStr' mavzusi ochilmoqda...")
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

                    val caption = "🎙 Ovozli xabar: ${file.name}\n" +
                            "📅 Sana: ${dateFormat.format(fileDate)}\n" +
                            "📁 Hajmi: ${file.size / 1024} KB"

                    val tgRes = telegramUploader.uploadAudio(
                        botToken = prefManager.botToken,
                        chatId = prefManager.chatId,
                        fileName = file.name,
                        inputStream = ByteArrayInputStream(fileBytes),
                        caption = caption,
                        messageThreadId = threadId
                    )
                    if (tgRes.isFailure) {
                        val err = tgRes.exceptionOrNull()?.message ?: "Xatolik"
                        onProgress?.invoke("❌ Telegram xatosi: $err")
                        tgSuccess = false
                    }
                }

                // Google Drive
                if (prefManager.driveUrl.isNotBlank()) {
                    val driveRes = googleDriveUploader.uploadFile(
                        webAppUrl = prefManager.driveUrl,
                        fileName = file.name,
                        inputStream = ByteArrayInputStream(fileBytes)
                    )
                    if (driveRes.isFailure) {
                        val err = driveRes.exceptionOrNull()?.message ?: "Drive xatosi"
                        onProgress?.invoke("❌ Drive xatosi: $err")
                        driveSuccess = false
                    }
                }

                if (tgSuccess && driveSuccess) {
                    prefManager.markFileSynced(file.name, file.size)
                    uploadedCount++
                    onProgress?.invoke("✅ Guruhga jo'natildi: ${file.name}")
                } else {
                    failedCount++
                }
            }

            val nowStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            prefManager.lastSyncTime = "$nowStr ($uploadedCount ta yangi yuklandi)"

            val resultMsg = "Skan yakunlandi [$nowStr]. Yangi: $uploadedCount ta, Xatolar: $failedCount ta."
            onProgress?.invoke("🎉 $resultMsg")
            ScanResult(audioList.size, uploadedCount, failedCount, resultMsg)
        } catch (t: Throwable) {
            val err = "Xatolik: ${t.localizedMessage ?: t.javaClass.simpleName}"
            Log.e("FileScanner", "Scan error", t)
            onProgress?.invoke("❌ $err")
            ScanResult(0, 0, 1, err)
        }
    }
}
