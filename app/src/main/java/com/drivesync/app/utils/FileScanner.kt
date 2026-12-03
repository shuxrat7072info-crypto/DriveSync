package com.drivesync.app.utils

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.drivesync.app.network.GoogleDriveUploader
import com.drivesync.app.network.TelegramUploader
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class FileScanner(private val context: Context) {

    private val prefManager = PrefManager(context)
    private val telegramUploader = TelegramUploader()
    private val googleDriveUploader = GoogleDriveUploader()

    private val audioExtensions = setOf(".m4a", ".mp3", ".amr", ".aac", ".3ga", ".ogg", ".wav", ".opus")

    companion object {
        private val scanLock = Any()
        @Volatile
        private var isCancelled = false

        private const val MIN_VALID_TIMESTAMP_MS = 946684800000L // 2000-01-01
        private const val TELEGRAM_MAX_BYTES = 49L * 1024L * 1024L // ~49 MB
        private const val ACTIVE_RECORDING_GRACE_MS = 30_000L // 30 soniya ichida o'zgargan fayl hali yozilayotgan bo'lishi mumkin

        fun cancelCurrentScan() {
            isCancelled = true
        }
    }

    data class AudioItem(
        val uri: Uri?,
        val localFile: File?,
        val name: String,
        val size: Long,
        var lastModified: Long,
        val rawModified: Long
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

    private fun buildDateMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 12,
        minute: Int = 0,
        second: Int = 0
    ): Long {
        val cal = Calendar.getInstance().apply {
            set(year, month - 1, day, hour, minute, second)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    private data class ParsedDateTime(
        val year: Int,
        val month: Int,
        val day: Int,
        val hour: Int? = null,
        val minute: Int? = null,
        val second: Int? = null
    )

    private fun extractDateFromFileName(fileName: String): ParsedDateTime? {
        return try {
            val regexFullWithTime = Regex("""(?<!\d)(202\d)(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])[_\s-]([01]\d|2[0-3])([0-5]\d)([0-5]\d)(?:\D|$)""")
            regexFullWithTime.find(fileName)?.let { m ->
                val (y, mo, d, h, mi, s) = m.destructured
                return ParsedDateTime(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt())
            }

            val regexFull = Regex("""(?<!\d)(202\d)(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])(?!\d)""")
            regexFull.find(fileName)?.let { m ->
                val (y, mo, d) = m.destructured
                return ParsedDateTime(y.toInt(), mo.toInt(), d.toInt())
            }

            val regexIso = Regex("""(?<!\d)(202\d)[-._](0[1-9]|1[0-2])[-._](0[1-9]|[12]\d|3[01])(?!\d)""")
            regexIso.find(fileName)?.let { m ->
                val (y, mo, d) = m.destructured
                return ParsedDateTime(y.toInt(), mo.toInt(), d.toInt())
            }

            val regexDmy = Regex("""(?<!\d)(0[1-9]|[12]\d|3[01])[-._](0[1-9]|1[0-2])[-._](202\d)(?!\d)""")
            regexDmy.find(fileName)?.let { m ->
                val (d, mo, y) = m.destructured
                return ParsedDateTime(y.toInt(), mo.toInt(), d.toInt())
            }

            val regexShortWithTime = Regex("""(?:^|[_\s-])(2\d)(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])[_\s-]([01]\d|2[0-3])([0-5]\d)([0-5]\d)(?:\D|$)""")
            regexShortWithTime.find(fileName)?.let { m ->
                val (y, mo, d, h, mi, s) = m.destructured
                return ParsedDateTime(2000 + y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt())
            }

            val regexShort = Regex("""(?:^|[_\s-])(2\d)(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])(?:[_\s-.]|$)""")
            regexShort.find(fileName)?.let { m ->
                val (y, mo, d) = m.destructured
                return ParsedDateTime(2000 + y.toInt(), mo.toInt(), d.toInt())
            }
            null
        } catch (e: Exception) {
            Log.w("FileScanner", "Nomdan sana olishda xato: $fileName", e)
            null
        }
    }

    private fun resolveTimestamp(fileName: String, rawMetaTime: Long): Long {
        val normalizedMeta = if (rawMetaTime in 1..99999999999L) rawMetaTime * 1000L else rawMetaTime
        val parsed = extractDateFromFileName(fileName)

        if (parsed != null) {
            if (normalizedMeta >= MIN_VALID_TIMESTAMP_MS) {
                val metaCal = Calendar.getInstance().apply { timeInMillis = normalizedMeta }
                if (metaCal.get(Calendar.YEAR) == parsed.year &&
                    metaCal.get(Calendar.MONTH) + 1 == parsed.month &&
                    metaCal.get(Calendar.DAY_OF_MONTH) == parsed.day
                ) {
                    return normalizedMeta
                }
            }
            return buildDateMillis(
                parsed.year,
                parsed.month,
                parsed.day,
                parsed.hour ?: 12,
                parsed.minute ?: 0,
                parsed.second ?: 0
            )
        }

        return normalizedMeta
    }

    private fun resolveTreeUriToLocalDir(treeUri: Uri): File? {
        return try {
            val hasFullAccess = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Environment.isExternalStorageManager()
            } else {
                true
            }
            if (!hasFullAccess) return null

            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            if (docId.startsWith("primary:")) {
                val rel = docId.removePrefix("primary:")
                val target = if (rel.isBlank()) {
                    Environment.getExternalStorageDirectory()
                } else {
                    File(Environment.getExternalStorageDirectory(), rel)
                }
                if (target.exists() && target.isDirectory && target.canRead()) {
                    return target
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun scanLocalDir(dir: File, audioList: MutableList<AudioItem>, depth: Int = 0) {
        if (depth > 3 || isCancelled) return
        val children = dir.listFiles() ?: return
        for (f in children) {
            if (isCancelled) return
            if (f.isDirectory) {
                scanLocalDir(f, audioList, depth + 1)
            } else if (f.isFile && isAudioFileName(f.name)) {
                val rawMod = f.lastModified()
                val mod = resolveTimestamp(f.name, rawMod)
                audioList.add(AudioItem(null, f, f.name, f.length(), mod, rawMod))
            }
        }
    }

    private fun scanTreeCursor(
        treeUri: Uri,
        parentDocId: String,
        audioList: MutableList<AudioItem>,
        depth: Int = 0
    ) {
        if (depth > 3 || isCancelled) return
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
                if (isCancelled) return
                val docId = if (idCol != -1) cursor.getString(idCol) else continue
                val name = if (nameCol != -1) cursor.getString(nameCol) else continue
                val mime = if (mimeCol != -1 && !cursor.isNull(mimeCol)) cursor.getString(mimeCol) else ""

                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    subDirs.add(docId)
                    continue
                }

                if (!isAudioFileName(name)) continue

                val size = if (sizeCol != -1 && !cursor.isNull(sizeCol)) cursor.getLong(sizeCol) else 0L
                val rawMod = if (modCol != -1 && !cursor.isNull(modCol)) cursor.getLong(modCol) else 0L
                val mod = resolveTimestamp(name, rawMod)

                val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                audioList.add(AudioItem(fileUri, null, name, size, mod, rawMod))
            }
        }

        for (subDocId in subDirs) {
            if (isCancelled) return
            scanTreeCursor(treeUri, subDocId, audioList, depth + 1)
        }
    }

    private fun scanDocumentFileFallback(
        directory: DocumentFile,
        audioList: MutableList<AudioItem>,
        depth: Int = 0
    ) {
        if (depth > 3 || isCancelled) return
        val files = directory.listFiles()
        for (doc in files) {
            if (isCancelled) return
            if (doc.isDirectory) {
                scanDocumentFileFallback(doc, audioList, depth + 1)
                continue
            }
            val name = doc.name ?: continue
            if (doc.isFile && isAudioFileName(name)) {
                val rawMod = doc.lastModified()
                val mod = resolveTimestamp(name, rawMod)
                audioList.add(AudioItem(doc.uri, null, name, doc.length(), mod, rawMod))
            }
        }
    }

    private fun runFolderDiagnostics(filterStart: Long, dayFormat: SimpleDateFormat, onProgress: ((String) -> Unit)?) {
        val hasFullAccess = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
        if (!hasFullAccess) {
            onProgress?.invoke("⚠️ Diqqat: 'Barcha fayllarga ruxsat' yoqilmagan! Android SAF 9753 ta faylda cheklanishi mumkin.")
            return
        }

        val root = Environment.getExternalStorageDirectory()
        val candidates = listOf(
            File(root, "Call"),
            File(root, "Recordings/Call"),
            File(root, "Recordings/Voice Recorder"),
            File(root, "Voice Recorder"),
            File(root, "Sounds/Call")
        )

        for (dir in candidates) {
            if (!dir.exists() || !dir.isDirectory) continue
            val temp = ArrayList<AudioItem>()
            scanLocalDir(dir, temp)
            if (temp.isEmpty()) continue
            val newest = temp.maxByOrNull { it.lastModified } ?: continue
            val newerCount = if (filterStart > 0L) temp.count { it.lastModified >= filterStart } else temp.size
            val dateStr = if (newest.lastModified > 0L) dayFormat.format(Date(newest.lastModified)) else "Noma'lum"
            onProgress?.invoke("📂 [${dir.relativeTo(root).path}]: ${temp.size} ta audio, oxirgisi $dateStr, filtrga mos: $newerCount ta")
        }
    }

    private fun isFileFullySyncedForCurrentConfig(name: String, size: Long): Boolean {
        if (prefManager.isFileSynced(name, size)) return true
        val needTg = prefManager.isTelegramConfigured()
        val needDrive = prefManager.isDriveConfigured()
        val tgOk = !needTg || prefManager.isTgSynced(name, size)
        val driveOk = !needDrive || prefManager.isDriveSynced(name, size)
        return tgOk && driveOk
    }

    fun scanAndSync(onProgress: ((String) -> Unit)? = null): ScanResult {
        synchronized(scanLock) {
            isCancelled = false
            return scanAndSyncInternal(onProgress)
        }
    }

    private fun scanAndSyncInternal(onProgress: ((String) -> Unit)? = null): ScanResult {
        return try {
            val folderUriStr = prefManager.folderUri
            if (folderUriStr.isBlank()) {
                val msg = "Ovozli xabarlar papkasi tanlanmagan!"
                onProgress?.invoke("❌ $msg")
                return ScanResult(0, 0, 0, msg)
            }

            if (!prefManager.isTelegramConfigured() && !prefManager.isDriveConfigured()) {
                val msg = "Telegram yoki Google Drive sozlamalari kiritilmagan!"
                onProgress?.invoke("❌ $msg")
                return ScanResult(0, 0, 0, msg)
            }

            val treeUri = Uri.parse(folderUriStr)
            onProgress?.invoke("Papka tekshirilmoqda...")

            val audioList = ArrayList<AudioItem>()

            val localDir = resolveTreeUriToLocalDir(treeUri)
            if (localDir != null) {
                onProgress?.invoke("To'g'ridan-to'g'ri papka: ${localDir.absolutePath}")
                scanLocalDir(localDir, audioList)
            } else {
                var usedFastCursor = false
                try {
                    val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
                    onProgress?.invoke("SAF orqali tekshirilmoqda ($treeDocId)...")
                    scanTreeCursor(treeUri, treeDocId, audioList)
                    usedFastCursor = true
                } catch (e: Exception) {
                    Log.w("FileScanner", "Tezkor kursor xatosi, fallback ishlatiladi", e)
                }

                if (!usedFastCursor) {
                    val directory = DocumentFile.fromTreeUri(context, treeUri)
                    if (directory == null || !directory.exists()) {
                        val msg = "Papka topilmadi yoki ruxsat yo'q!"
                        onProgress?.invoke("❌ $msg")
                        return ScanResult(0, 0, 0, msg)
                    }
                    scanDocumentFileFallback(directory, audioList)
                }
            }

            if (isCancelled) {
                val msg = "Skanerlash to'xtatildi."
                onProgress?.invoke("⏹ $msg")
                return ScanResult(audioList.size, 0, 0, msg)
            }

            onProgress?.invoke("Jami audio fayllar: ${audioList.size} ta.")

            if (audioList.isEmpty()) {
                val msg = "Papkada birorta ham audio (.m4a/.mp3) topilmadi."
                onProgress?.invoke("⚠️ $msg")
                return ScanResult(0, 0, 0, msg)
            }

            audioList.sortBy { it.lastModified }

            val dayFormat = SimpleDateFormat("dd.MM.yyyy", Locale.getDefault())
            val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())

            val newestSample = audioList.lastOrNull()
            if (newestSample != null) {
                val sampleDateStr = if (newestSample.lastModified > 0L) dayFormat.format(Date(newestSample.lastModified)) else "Noma'lum"
                onProgress?.invoke("Eng so'nggi audio: ${newestSample.name} (Sanasi: $sampleDateStr)")
            }

            val filterStart = prefManager.filterStartDateMillis
            val nowMs = System.currentTimeMillis()

            var uploadedCount = 0
            var failedCount = 0
            var skippedOldCount = 0
            var skippedAlreadySynced = 0
            var skippedActiveRecording = 0

            val eligibleFiles = audioList.filter { item ->
                val normRawMod = if (item.rawModified in 1..99999999999L) item.rawModified * 1000L else item.rawModified
                if (filterStart > 0L && item.lastModified < filterStart) {
                    skippedOldCount++
                    false
                } else if (isFileFullySyncedForCurrentConfig(item.name, item.size)) {
                    skippedAlreadySynced++
                    false
                } else if (normRawMod > 0L && (nowMs - normRawMod) in 0L..ACTIVE_RECORDING_GRACE_MS) {
                    // Hozir yozilayotgan qo'ng'iroq bo'lishi mumkin — keyingi skanda to'liq holatda olinadi
                    skippedActiveRecording++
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
            if (skippedActiveRecording > 0) {
                onProgress?.invoke("Hozir yozilayotgan $skippedActiveRecording ta fayl yakunlanishi kutilmoqda.")
            }
            onProgress?.invoke("Yuborilishi kerak bo'lgan yangi fayllar: ${eligibleFiles.size} ta.")

            if (eligibleFiles.isEmpty() && skippedAlreadySynced == 0 && skippedActiveRecording == 0) {
                runFolderDiagnostics(filterStart, dayFormat, onProgress)
            }

            val needTg = prefManager.isTelegramConfigured()
            val needDrive = prefManager.isDriveConfigured()

            for ((index, file) in eligibleFiles.withIndex()) {
                if (isCancelled) {
                    onProgress?.invoke("⏹ Yuklash foydalanuvchi tomonidan to'xtatildi!")
                    break
                }

                if (file.size <= 0L) {
                    onProgress?.invoke("⚠️ Fayl bo'sh (0 KB): ${file.name}")
                    failedCount++
                    continue
                }

                val skipTgForSize = needTg && file.size > TELEGRAM_MAX_BYTES
                if (skipTgForSize) {
                    onProgress?.invoke("⚠️ ${file.name} juda katta (${file.size / (1024 * 1024)} MB). Telegram bot limiti: 50 MB.")
                    if (!needDrive) {
                        failedCount++
                        continue
                    }
                }

                onProgress?.invoke("Yuklanmoqda (${index + 1}/${eligibleFiles.size}): ${file.name} (${file.size / 1024} KB)...")

                val fileBytes = if (file.localFile != null) {
                    file.localFile.readBytes()
                } else if (file.uri != null) {
                    context.contentResolver.openInputStream(file.uri)?.use { it.readBytes() }
                } else {
                    null
                }

                if (fileBytes == null || fileBytes.isEmpty()) {
                    onProgress?.invoke("⚠️ Fayl bo'sh yoki o'qib bo'lmadi: ${file.name}")
                    failedCount++
                    continue
                }

                if (isCancelled) {
                    onProgress?.invoke("⏹ Yuklash to'xtatildi!")
                    break
                }

                var tgOk = !needTg || skipTgForSize || prefManager.isTgSynced(file.name, file.size)
                var driveOk = !needDrive || prefManager.isDriveSynced(file.name, file.size)

                if (needTg && !skipTgForSize && !tgOk) {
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
                        audioBytes = fileBytes,
                        caption = caption,
                        messageThreadId = threadId
                    )
                    if (tgRes.isSuccess) {
                        tgOk = true
                        prefManager.markTgSynced(file.name, file.size)
                    } else {
                        val err = tgRes.exceptionOrNull()?.message ?: "Xatolik"
                        onProgress?.invoke("❌ Telegram xatosi: $err")
                    }
                }

                if (needDrive && !driveOk) {
                    if (isCancelled) {
                        onProgress?.invoke("⏹ Yuklash to'xtatildi!")
                        break
                    }
                    val driveRes = googleDriveUploader.uploadFile(
                        webAppUrl = prefManager.driveUrl,
                        fileName = file.name,
                        fileBytes = fileBytes
                    )
                    if (driveRes.isSuccess) {
                        driveOk = true
                        prefManager.markDriveSynced(file.name, file.size)
                    } else {
                        val err = driveRes.exceptionOrNull()?.message ?: "Drive xatosi"
                        onProgress?.invoke("❌ Drive xatosi: $err")
                    }
                }

                if (tgOk && driveOk && !skipTgForSize) {
                    prefManager.markFileSynced(file.name, file.size)
                    uploadedCount++
                    onProgress?.invoke("✅ Yuklandi: ${file.name}")
                } else if (tgOk || driveOk) {
                    if (skipTgForSize && driveOk) {
                        uploadedCount++
                        onProgress?.invoke("✅ Drivega yuklandi (Telegram 50 MB limit): ${file.name}")
                    } else {
                        failedCount++
                    }
                } else {
                    failedCount++
                }

                if (index < eligibleFiles.size - 1) {
                    var slept = 0L
                    while (slept < 600L && !isCancelled) {
                        Thread.sleep(100L)
                        slept += 100L
                    }
                }
            }

            val nowStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            prefManager.lastSyncTime = "$nowStr ($uploadedCount ta yangi yuklandi)"

            val resultMsg = if (isCancelled) {
                "To'xtatildi [$nowStr]. Yuklangan: $uploadedCount ta."
            } else {
                "Skan yakunlandi [$nowStr]. Yangi: $uploadedCount ta, Xatolar: $failedCount ta."
            }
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
