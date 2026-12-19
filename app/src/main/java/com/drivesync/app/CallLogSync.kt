package com.drivesync.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import androidx.core.content.ContextCompat
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Telefon qo'ng'iroqlar jurnalini Telegram guruhidagi bitta umumiy Topic (yoki General) ga matn ko'rinishida yuboradi. */
object CallLogSync {

    @Volatile
    private var cancelRequested = false

    fun stop() {
        cancelRequested = true
    }

    private fun sleepInterruptible(ms: Long) {
        var slept = 0L
        while (slept < ms && !cancelRequested) {
            val step = minOf(200L, ms - slept)
            Thread.sleep(step)
            slept += step
        }
    }

    private data class CallItem(
        val key: String,
        val text: String
    )

    private fun formatDuration(seconds: Long): String {
        if (seconds <= 0L) return "0 sek"
        val hrs = seconds / 3600L
        val mins = (seconds % 3600L) / 60L
        val secs = seconds % 60L
        return buildString {
            if (hrs > 0L) append("$hrs soat ")
            if (mins > 0L) append("$mins daq ")
            if (secs > 0L || (hrs == 0L && mins == 0L)) append("$secs sek")
        }.trim()
    }

    private fun formatCallType(type: Int, duration: Long): String {
        return when (type) {
            CallLog.Calls.INCOMING_TYPE ->
                if (duration > 0L) "📥 Kiruvchi qo'ng'iroq" else "📥 Kiruvchi qo'ng'iroq (0 sek)"
            CallLog.Calls.OUTGOING_TYPE ->
                if (duration > 0L) "📤 Chiquvchi qo'ng'iroq" else "📤❌ Chiquvchi (Bekor qilingan / Javobsiz)"
            CallLog.Calls.MISSED_TYPE -> "📵 Qabul qilinmagan qo'ng'iroq"
            CallLog.Calls.REJECTED_TYPE -> "🚫 Rad etilgan qo'ng'iroq"
            CallLog.Calls.BLOCKED_TYPE -> "⛔ Bloklangan qo'ng'iroq"
            CallLog.Calls.VOICEMAIL_TYPE -> "📩 Ovozli pochta"
            CallLog.Calls.ANSWERED_EXTERNALLY_TYPE -> "📱 Boshqa qurilmada javob berilgan"
            else -> "📞 Boshqa qo'ng'iroq ($type)"
        }
    }

    /** true qaytarsa — WorkManager keyinroq qayta urinadi. */
    @Synchronized
    fun run(ctx: Context): Boolean {
        cancelRequested = false
        val store = Store(ctx)
        if (!store.callLogEnabled) {
            store.lastCallError = ""
            return false
        }

        val token = store.secret("token")?.trim()
        val chat = store.secret("chat_id")?.trim()
        if (token.isNullOrBlank() || chat.isNullOrBlank()) {
            return false
        }

        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALL_LOG)
            != PackageManager.PERMISSION_GRANTED
        ) {
            store.lastCallError = "Qo'ng'iroqlar jurnaliga ruxsat berilmagan"
            return false
        }

        if (store.startMillis <= 0L) {
            return false
        }

        val topicId = store.secret("call_topic_id")?.trim()?.toLongOrNull()?.takeIf { it > 0L }

        val projection = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION,
            CallLog.Calls.GEOCODED_LOCATION
        )

        val dateFmt = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.US)
        val allCalls = ArrayList<CallItem>()

        try {
            ctx.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                "${CallLog.Calls.DATE} >= ?",
                arrayOf(store.startMillis.toString()),
                "${CallLog.Calls.DATE} ASC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(CallLog.Calls._ID)
                val numCol = cursor.getColumnIndex(CallLog.Calls.NUMBER)
                val nameCol = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val typeCol = cursor.getColumnIndex(CallLog.Calls.TYPE)
                val dateCol = cursor.getColumnIndex(CallLog.Calls.DATE)
                val durCol = cursor.getColumnIndex(CallLog.Calls.DURATION)
                val locCol = cursor.getColumnIndex(CallLog.Calls.GEOCODED_LOCATION)

                while (cursor.moveToNext()) {
                    if (cancelRequested) break
                    val id = if (idCol != -1) cursor.getLong(idCol) else 0L
                    val rawNumber = if (numCol != -1 && !cursor.isNull(numCol)) cursor.getString(numCol).orEmpty().trim() else ""
                    val cachedName = if (nameCol != -1 && !cursor.isNull(nameCol)) cursor.getString(nameCol).orEmpty().trim() else ""
                    val type = if (typeCol != -1) cursor.getInt(typeCol) else 0
                    val dateMs = if (dateCol != -1) cursor.getLong(dateCol) else 0L
                    val duration = if (durCol != -1) cursor.getLong(durCol) else 0L
                    val location = if (locCol != -1 && !cursor.isNull(locCol)) cursor.getString(locCol).orEmpty().trim() else ""

                    val numberStr = if (rawNumber.isNotEmpty()) rawNumber else "Yashirin raqam"
                    val contactLine = if (cachedName.isNotEmpty()) "👤 $cachedName ($numberStr)" else "📞 $numberStr"
                    val typeLabel = formatCallType(type, duration)
                    val timeLabel = dateFmt.format(Date(dateMs))

                    val text = buildString {
                        appendLine(typeLabel)
                        appendLine(contactLine)
                        appendLine("📅 $timeLabel")
                        append("⏱ Davomiyligi: ${formatDuration(duration)}")
                        if (location.isNotEmpty()) {
                            append("\n📍 $location")
                        }
                    }

                    val key = "${id}_${dateMs}_${type}_${duration}"
                    allCalls.add(CallItem(key, text))
                }
            }
        } catch (e: SecurityException) {
            store.lastCallError = "Qo'ng'iroqlar jurnalini o'qish ruxsati yo'q"
            return false
        } catch (e: Exception) {
            store.lastCallError = "Jurnal o'qish xatosi: ${e.message}"
            return false
        }

        val sentCalls = store.loadSentCalls()
        val pending = allCalls.filter { it.key !in sentCalls }
        val targetLabel = if (topicId != null) "Topic #$topicId" else "General"
        store.lastCallInfo = "Qo'ng'iroqlar ($targetLabel): jami ${allCalls.size} ta | yangi ${pending.size} ta"
        store.lastCallError = ""

        if (pending.isEmpty()) return false

        // Agar yig'ilib qolgan eski qo'ng'iroqlar ko'p bo'lsa (>10), 5 tadan va 3850 belgidan oshmaydigan qilib birlashtiramiz
        val sep = "\n\n────────────\n\n"
        val batches = ArrayList<List<CallItem>>()
        if (pending.size > 10) {
            var current = ArrayList<CallItem>()
            var currentLen = 0
            for (item in pending) {
                val addLen = if (current.isEmpty()) item.text.length else sep.length + item.text.length
                if (current.isNotEmpty() && (current.size >= 5 || currentLen + addLen > 3850)) {
                    batches.add(current)
                    current = ArrayList()
                    currentLen = 0
                }
                current.add(item)
                currentLen += if (current.size == 1) item.text.length else sep.length + item.text.length
            }
            if (current.isNotEmpty()) batches.add(current)
        } else {
            pending.forEach { batches.add(listOf(it)) }
        }
        var retry = false

        for (batch in batches) {
            if (cancelRequested) break
            val rawText = batch.joinToString(sep) { it.text }
            val messageText = if (rawText.length > 3950) rawText.take(3947) + "..." else rawText

            var sent = false
            var attempts = 0
            while (!sent && !cancelRequested && attempts < 2) {
                attempts++
                try {
                    Telegram.sendMessage(token, chat, messageText, topicId)
                    batch.forEach { sentCalls.add(it.key) }
                    store.saveSentCalls(sentCalls)
                    store.sentCallsTotal = store.sentCallsTotal + batch.size
                    sent = true
                } catch (e: Telegram.ApiException) {
                    if (e.code == 429 && e.retryAfter in 1..20 && attempts < 2) {
                        sleepInterruptible((e.retryAfter + 1) * 1000L)
                    } else {
                        store.lastCallError = "Qo'ng'iroq Telegram xatosi: ${(e.message ?: "Xato").replace(token, "***")}"
                        if (e.code == 429) retry = true
                        break
                    }
                } catch (e: IOException) {
                    if (attempts < 2 && !cancelRequested) {
                        sleepInterruptible(2500L)
                    } else {
                        store.lastCallError = "Qo'ng'iroq internet xatosi: ${(e.message ?: "Xato").replace(token, "***")}"
                        retry = true
                        break
                    }
                }
            }
            if (!sent) break
            if (!cancelRequested) sleepInterruptible(600L)
        }

        return retry
    }
}
