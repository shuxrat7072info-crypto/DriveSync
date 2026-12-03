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
import java.util.Calendar
import java.util.Date
import java.util.Locale

class FileScanner(private val context: Context) {

    private val prefManager = PrefManager(context)
    private val telegramUploader = TelegramUploader()
    private val googleDriveUploader = GoogleDriveUploader()

    private val audioExtensions = setOf(".m4a", ".mp3", ".amr", ".aac", ".3ga", ".ogg", ".wav", ".opus")

    data class AudioItem(
        val uri: Uri,
        val name: String,
        val size: Long,
        var lastModified: Long
    )

    data class ScanResult(
        val totalFound: Int,
        val newUploaded: Int,
        val failedCount: Int,
        val message: String
    )

    private fun isAudioFileName(name: String): Boolean {
        val dotIndex = name.lastIndexOf('.')
        if (dotIndex == -1) return false
        return audioExtensions.contains(name.substring(dotIndex).lowercase(Locale.ROOT))
    }

    private fun buildDateMillis(year: Int, month: Int, day: Int): Long {
        val cal = Calendar.getInstance().apply {
            set(year, month - 1, day, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    /**
     * Samsung qo'ng'iroq yozuvlari nomidan yoki metadata'sidan aniq sanani aniqlash.
     * Masalan: "Ali_+998901234567_261130_142015.m4a", "Call_20261130.m4a", "30.11.2026.m4a"
     */
    private fun resolveTimestamp(fileName: String, metaTime: Long): Long {
        try {
            // 1. YYYYMMDD (masalan: 20261130)
            val regexFull = Regex("""(?<!\d)(202\d)(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])(?!\d)""")
            regexFull.find(fileName)?.let { match ->
                val (y, m, d) = match.destructured
                return buildDateMillis(y.toInt(), m.toInt(), d.toInt())
            }

            // 2. YYYY-MM-DD yoki YYYY.MM.DD yoki YYYY_MM_DD
            val regexIso = Regex("""(?<!\d)(202\d)[-._](0[1-9]|1[0-2])[-._](0[1-9]|[12]\d|3[01])(?!\d)""")
            regexIso.find(fileName)?.let { match ->
                val (y, m, d) = match.destructured
                return buildDateMillis(y.toInt(), m.toInt(), d.toInt())
            }

            // 3. DD.MM.YYYY yoki DD-MM-YYYY
            val regexDmy = Regex("""(?<!\d)(0[1-9]|[12]\d|3[01])[-._](0[1-9]|1[0-2])[-._](202\d)(?!\d)""")
            regexDmy.find(fileName)?.let { match ->
                val (d, m, y) = match.destructured
                return buildDateMillis(y.toInt(), m.toInt(), d.toInt())
            }

            // 4. YYMMDD (Samsung standart: _261130_ yoki 261130_142015)
            val regexShort = Regex("""(?:^|[_\s-])(2\d)(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])(?:[_\s-.]|$)""")
            regexShort.find(fileName)?.let { match ->
                val (y, m, d) = match.destructured
                return buildDateMillis(2000 + y.toInt(), m.toInt(), d.toInt())
            }
        } catch (e: Exception) {
            Log.w("FileScanner", "Nomdan sana olishda xato: $fileName", e)
        }

        // 5. Agar nomda topilmasa, metadata vaqtidan foydalanish
        if (metaTime in 1..99999999999L) {
            return metaTime * 1000L
        }
        return metaTime
    }

    private fun scanTreeCursor(
        treeUri: Uri,
        parentDocId: String,
        audioList: MutableList<AudioItem>,
        depth: Int = 0
    ) {
        if (depth > 3) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )

        val subDirs = ArrayList<String>()
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            val modCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

            while (cursor.moveToNext()) {
                val docId = if (idCol != -1) cursor.getString(idCol) else continue
                val name = if (nameCol != -1) cursor.getString(nameCol) else continue
                val mime = if (mimeCol != -1) cursor.getString(mimeCol) else ""

                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    subDirs.add(docId)
                    continue
                }

                if (!isAudioFileName(name)) continue

                val size = if (sizeCol != -1 && !cursor.isNull(sizeCol)) cursor.getLong(sizeCol) else 0L
                val rawMod = if (modCol != -1 && !cursor.isNull(modCol)) cursor.getLong(modCol) else 0L
                val mod = resolveTimestamp(name, rawMod)

                val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                audioList.add(AudioItem(fileUri, name, size, mod))
            }
        }

        for (subDocId in subDirs) {
            scanTreeCursor(treeUri, subDocId, audioList, depth + 1)
        }
    }

    private fun scanDocumentFileFallback(
        directory: DocumentFile,
        audioList: MutableList<AudioItem>,
        depth: Int = 0
    ) {
        if (depth > 3) return
        val files = directory.listFiles()
        for (doc in files) {
            if (doc.isDirectory) {
                scanDocumentFileFallback(doc, audioList, depth + 1)
                continue
            }
            val name = doc.name ?: continue
            if (doc.isFile && isAudioFileName(name)) {
                val mod = resolveTimestamp(name, doc.lastModified())
                audioList.add(AudioItem(doc.uri, name, doc.length(), mod))
            }
        }
    }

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
            var usedFastCursor = false

            try {
                val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
                onProgress?.invoke("Fayllar tezkor indekslanmoqda...")
                scanTreeCursor(treeUri, treeDocId, audioList)
                usedFastCursor = true
            } catch (e: Exception) {
                Log.w("FileScanner", "Tezkor kursor xatosi, fallback ishlatiladi", e)
            }

            if (!usedFastCursor) {
                val directory = DocumentFile.fromTreeUri(context, treeUri)
                if (directory == null || !directory.exists()) {
                    val msg = "Papka topilmadi!"
                    onProgress?.invoke("❌ $msg")
                    return ScanResult(0, 0, 0, msg)
                }
                scanDocumentFileFallback(directory, audioList)
            }

            onProgress?.invoke("Jami audio fayllar: ${audioList.size} ta.")

            if (audioList.isEmpty()) {
                val msg = "Papkada birorta ham audio (.m4a/.mp3) topilmadi."
                onProgress?.invoke("⚠️ $msg")
                return ScanResult(0, 0, 0, msg)
            }

            // Sanasi bo'yicha eskilaridan yangilariga qarab tartiblash
            audioList.sortBy { it.lastModified }

            val dayFormat = SimpleDateFormat("dd.MM.yyyy", Locale.getDefault())
            val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())

            // Eng oxirgi faylning aniqlangan sanasini jurnalda ko'rsatish
            val newestSample = audioList.lastOrNull()
            if (newestSample != null) {
                val sampleDateStr = if (newestSample.lastModified > 0L) dayFormat.format(Date(newestSample.lastModified)) else "Noma'lum"
                onProgress?.invoke("Eng so'nggi audio: ${newestSample.name} (Sanasi: $sampleDateStr)")
            }

            val filterStart = prefManager.filterStartDateMillis

            var uploadedCount = 0
            var failedCount = 0
            var skippedOldCount = 0
            var skippedAlreadySynced = 0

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

            if (skippedOldCount > 0) {
                onProgress?.invoke("Eski sanadagi $skippedOldCount ta fayl o'tkazib yuborildi.")
            }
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
                    val fileDate = if (file.lastModified > 0L) Date(file.lastModified) else Date()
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
