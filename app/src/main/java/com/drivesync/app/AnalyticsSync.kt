package com.drivesync.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Environment
import android.provider.CallLog
import androidx.core.content.ContextCompat
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 2-guruhdagi "📊 Tahlil" Topic'ga kunlik, haftalik va oylik tahlil xabarlarini yuboradi. */
object AnalyticsSync {

    const val TOPIC_TITLE = "📊 Tahlil"
    private const val MAX_TEXT_LEN = 3950

    enum class ReportType {
        TODAY,
        YESTERDAY,
        THIS_WEEK,
        LAST_WEEK,
        THIS_MONTH,
        LAST_MONTH
    }

    private data class Period(
        val title: String,
        val rangeLabel: String,
        val startMs: Long,
        val endMs: Long,
        val key: String,
        val multiDay: Boolean
    )

    private data class AutoCheck(
        val type: ReportType,
        val lastSentKey: String,
        val saveKey: (String) -> Unit
    )

    private data class ContactStat(
        var displayName: String,
        var phoneDisplay: String,
        var calls: Int = 0,
        var talkSec: Long = 0L
    ) {
        fun label(): String = when {
            displayName.isNotEmpty() && phoneDisplay.isNotEmpty() -> "$displayName $phoneDisplay"
            displayName.isNotEmpty() -> displayName
            phoneDisplay.isNotEmpty() -> phoneDisplay
            else -> "Yashirin raqam"
        }
    }

    private data class Stats(
        val hasCallPermission: Boolean,
        val callReadError: String?,
        val totalCalls: Int,
        val incomingCount: Int,
        val incomingSec: Long,
        val outgoingAnsweredCount: Int,
        val outgoingSec: Long,
        val outgoingCanceledCount: Int,
        val missedCount: Int,
        val rejectedCount: Int,
        val blockedCount: Int,
        val otherCount: Int,
        val totalTalkSec: Long,
        val answeredCount: Int,
        val longestLabel: String?,
        val longestSec: Long,
        val longestTimeMs: Long,
        val uniqueContacts: Int,
        val topContacts: List<ContactStat>,
        val busiestHour: Pair<Int, Int>?,
        val busiestDay: Pair<String, Int>?,
        val hasStoragePermission: Boolean,
        val audioCount: Int,
        val audioBytes: Long
    ) {
        fun isEmpty(): Boolean = totalCalls == 0 && audioCount == 0
    }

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

    private val UZ_MONTHS = arrayOf(
        "Yanvar", "Fevral", "Mart", "Aprel", "May", "Iyun",
        "Iyul", "Avgust", "Sentabr", "Oktabr", "Noyabr", "Dekabr"
    )

    private fun startOfDay(cal: Calendar) {
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
    }

    private fun endOfDay(cal: Calendar) {
        cal.set(Calendar.HOUR_OF_DAY, 23)
        cal.set(Calendar.MINUTE, 59)
        cal.set(Calendar.SECOND, 59)
        cal.set(Calendar.MILLISECOND, 999)
    }

    private fun moveToMonday(cal: Calendar) {
        val dow = cal.get(Calendar.DAY_OF_WEEK) // Sun=1, Mon=2, ..., Sat=7
        val daysFromMonday = (dow + 5) % 7
        cal.add(Calendar.DAY_OF_YEAR, -daysFromMonday)
        startOfDay(cal)
    }

    private fun buildPeriod(type: ReportType, nowMs: Long = System.currentTimeMillis()): Period {
        val dayFmt = SimpleDateFormat("dd.MM.yyyy", Locale.US)
        val keyFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val monthKeyFmt = SimpleDateFormat("yyyy-MM", Locale.US)

        return when (type) {
            ReportType.TODAY -> {
                val start = Calendar.getInstance().apply { timeInMillis = nowMs; startOfDay(this) }
                val label = "${dayFmt.format(Date(start.timeInMillis))} (hozirgacha)"
                Period("Bugungi tahlil", label, start.timeInMillis, nowMs, keyFmt.format(Date(start.timeInMillis)), false)
            }
            ReportType.YESTERDAY -> {
                val start = Calendar.getInstance().apply {
                    timeInMillis = nowMs
                    add(Calendar.DAY_OF_YEAR, -1)
                    startOfDay(this)
                }
                val end = (start.clone() as Calendar).apply { endOfDay(this) }
                val label = dayFmt.format(Date(start.timeInMillis))
                Period("Kunlik tahlil", label, start.timeInMillis, end.timeInMillis, keyFmt.format(Date(start.timeInMillis)), false)
            }
            ReportType.THIS_WEEK -> {
                val start = Calendar.getInstance().apply { timeInMillis = nowMs; moveToMonday(this) }
                val label = "${dayFmt.format(Date(start.timeInMillis))} – ${dayFmt.format(Date(nowMs))} (hozirgacha)"
                Period("Shu haftalik tahlil", label, start.timeInMillis, nowMs, "W_${keyFmt.format(Date(start.timeInMillis))}", true)
            }
            ReportType.LAST_WEEK -> {
                val start = Calendar.getInstance().apply {
                    timeInMillis = nowMs
                    moveToMonday(this)
                    add(Calendar.DAY_OF_YEAR, -7)
                    startOfDay(this)
                }
                val end = (start.clone() as Calendar).apply {
                    add(Calendar.DAY_OF_YEAR, 6)
                    endOfDay(this)
                }
                val label = "${dayFmt.format(Date(start.timeInMillis))} – ${dayFmt.format(Date(end.timeInMillis))}"
                Period("Haftalik tahlil", label, start.timeInMillis, end.timeInMillis, "W_${keyFmt.format(Date(start.timeInMillis))}", true)
            }
            ReportType.THIS_MONTH -> {
                val start = Calendar.getInstance().apply {
                    timeInMillis = nowMs
                    set(Calendar.DAY_OF_MONTH, 1)
                    startOfDay(this)
                }
                val mName = UZ_MONTHS[start.get(Calendar.MONTH)]
                val year = start.get(Calendar.YEAR)
                Period("Shu oylik tahlil", "$mName $year (hozirgacha)", start.timeInMillis, nowMs, monthKeyFmt.format(Date(start.timeInMillis)), true)
            }
            ReportType.LAST_MONTH -> {
                val start = Calendar.getInstance().apply {
                    timeInMillis = nowMs
                    set(Calendar.DAY_OF_MONTH, 1)
                    add(Calendar.MONTH, -1)
                    startOfDay(this)
                }
                val end = (start.clone() as Calendar).apply {
                    set(Calendar.DAY_OF_MONTH, getActualMaximum(Calendar.DAY_OF_MONTH))
                    endOfDay(this)
                }
                val mName = UZ_MONTHS[start.get(Calendar.MONTH)]
                val year = start.get(Calendar.YEAR)
                Period("Oylik tahlil", "$mName $year", start.timeInMillis, end.timeInMillis, monthKeyFmt.format(Date(start.timeInMillis)), true)
            }
        }
    }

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

    private fun formatSizeMb(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        val kb = bytes / 1024.0
        return if (kb < 1024.0) {
            String.format(Locale.US, "%.0f KB", kb)
        } else {
            String.format(Locale.US, "%.1f MB", kb / 1024.0)
        }
    }

    private fun collectStats(ctx: Context, store: Store, period: Period): Stats {
        val hasCallPerm = ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALL_LOG) ==
            PackageManager.PERMISSION_GRANTED
        var callReadError: String? = null

        var totalCalls = 0
        var incomingCount = 0
        var incomingSec = 0L
        var outgoingAnsweredCount = 0
        var outgoingSec = 0L
        var outgoingCanceledCount = 0
        var missedCount = 0
        var rejectedCount = 0
        var blockedCount = 0
        var otherCount = 0
        var totalTalkSec = 0L
        var answeredCount = 0

        var longestLabel: String? = null
        var longestSec = 0L
        var longestTimeMs = 0L

        val contacts = HashMap<String, ContactStat>()
        val hourCounts = IntArray(24)
        val dayCounts = HashMap<String, Int>()
        val dayFmt = SimpleDateFormat("dd.MM.yyyy", Locale.US)

        if (hasCallPerm) {
            val projection = arrayOf(
                CallLog.Calls.NUMBER,
                CallLog.Calls.CACHED_NAME,
                CallLog.Calls.TYPE,
                CallLog.Calls.DATE,
                CallLog.Calls.DURATION
            )
            try {
                ctx.contentResolver.query(
                    CallLog.Calls.CONTENT_URI,
                    projection,
                    "${CallLog.Calls.DATE} >= ? AND ${CallLog.Calls.DATE} <= ?",
                    arrayOf(period.startMs.toString(), period.endMs.toString()),
                    "${CallLog.Calls.DATE} ASC"
                )?.use { cursor ->
                    val numCol = cursor.getColumnIndex(CallLog.Calls.NUMBER)
                    val nameCol = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME)
                    val typeCol = cursor.getColumnIndex(CallLog.Calls.TYPE)
                    val dateCol = cursor.getColumnIndex(CallLog.Calls.DATE)
                    val durCol = cursor.getColumnIndex(CallLog.Calls.DURATION)
                    val tmpCal = Calendar.getInstance()

                    while (cursor.moveToNext()) {
                        val rawNum = if (numCol != -1 && !cursor.isNull(numCol)) cursor.getString(numCol).orEmpty().trim() else ""
                        val rawName = if (nameCol != -1 && !cursor.isNull(nameCol)) cursor.getString(nameCol).orEmpty().trim() else ""
                        val type = if (typeCol != -1) cursor.getInt(typeCol) else 0
                        val dateMs = if (dateCol != -1) cursor.getLong(dateCol) else 0L
                        val dur = if (durCol != -1) cursor.getLong(durCol).coerceAtLeast(0L) else 0L

                        totalCalls++
                        totalTalkSec += dur
                        if (dur > 0L) answeredCount++

                        when (type) {
                            CallLog.Calls.INCOMING_TYPE -> {
                                incomingCount++
                                incomingSec += dur
                            }
                            CallLog.Calls.OUTGOING_TYPE -> {
                                if (dur > 0L) {
                                    outgoingAnsweredCount++
                                    outgoingSec += dur
                                } else {
                                    outgoingCanceledCount++
                                }
                            }
                            CallLog.Calls.MISSED_TYPE -> missedCount++
                            CallLog.Calls.REJECTED_TYPE -> rejectedCount++
                            CallLog.Calls.BLOCKED_TYPE -> blockedCount++
                            else -> otherCount++
                        }

                        val norm = ContactResolver.normalizePhone(rawNum)
                        val cKey = when {
                            norm != null -> "num:${norm.key}"
                            rawNum.isNotEmpty() -> "raw:${rawNum.lowercase(Locale.ROOT)}"
                            rawName.isNotEmpty() -> "name:${rawName.lowercase(Locale.ROOT)}"
                            else -> "hidden"
                        }
                        val cPhoneDisp = norm?.display ?: rawNum
                        val stat = contacts.getOrPut(cKey) {
                            ContactStat(rawName, cPhoneDisp)
                        }
                        if (stat.displayName.isEmpty() && rawName.isNotEmpty()) {
                            stat.displayName = rawName
                        }
                        if (stat.phoneDisplay.isEmpty() && cPhoneDisp.isNotEmpty()) {
                            stat.phoneDisplay = cPhoneDisp
                        }
                        stat.calls++
                        stat.talkSec += dur

                        if (dur > longestSec) {
                            longestSec = dur
                            longestLabel = stat.label()
                            longestTimeMs = dateMs
                        }

                        if (dateMs > 0L) {
                            tmpCal.timeInMillis = dateMs
                            hourCounts[tmpCal.get(Calendar.HOUR_OF_DAY)]++
                            if (period.multiDay) {
                                val dKey = dayFmt.format(Date(dateMs))
                                dayCounts[dKey] = (dayCounts[dKey] ?: 0) + 1
                            }
                        }
                    }
                }
            } catch (e: SecurityException) {
                callReadError = "Qo'ng'iroqlar jurnalini o'qish ruxsati yo'q"
            } catch (e: Exception) {
                callReadError = "Jurnal o'qish xatosi: ${e.message}"
            }
        }

        val topContacts = contacts.values
            .sortedWith(compareByDescending<ContactStat> { it.calls }.thenByDescending { it.talkSec })
            .take(5)

        var bestHour = -1
        var bestHourCount = 0
        for (h in 0..23) {
            if (hourCounts[h] > bestHourCount) {
                bestHourCount = hourCounts[h]
                bestHour = h
            }
        }
        val busiestHour = if (bestHour >= 0 && bestHourCount > 0) bestHour to bestHourCount else null

        val busiestDay = dayCounts.entries.maxByOrNull { it.value }?.let { it.key to it.value }

        val hasStorage = Environment.isExternalStorageManager()
        var audioCount = 0
        var audioBytes = 0L
        if (hasStorage) {
            try {
                val dir = File(Environment.getExternalStorageDirectory(), store.folder.trim('/'))
                if (dir.isDirectory) {
                    dir.walkTopDown().maxDepth(3)
                        .filter { f -> f.isFile && FileSync.EXTENSIONS.contains(f.extension.lowercase(Locale.ROOT)) }
                        .forEach { f ->
                            val t = FileSync.resolveTimeMs(f)
                            if (t in period.startMs..period.endMs) {
                                audioCount++
                                audioBytes += f.length().coerceAtLeast(0L)
                            }
                        }
                }
            } catch (_: Exception) {
            }
        }

        return Stats(
            hasCallPermission = hasCallPerm,
            callReadError = callReadError,
            totalCalls = totalCalls,
            incomingCount = incomingCount,
            incomingSec = incomingSec,
            outgoingAnsweredCount = outgoingAnsweredCount,
            outgoingSec = outgoingSec,
            outgoingCanceledCount = outgoingCanceledCount,
            missedCount = missedCount,
            rejectedCount = rejectedCount,
            blockedCount = blockedCount,
            otherCount = otherCount,
            totalTalkSec = totalTalkSec,
            answeredCount = answeredCount,
            longestLabel = longestLabel,
            longestSec = longestSec,
            longestTimeMs = longestTimeMs,
            uniqueContacts = contacts.size,
            topContacts = topContacts,
            busiestHour = busiestHour,
            busiestDay = busiestDay,
            hasStoragePermission = hasStorage,
            audioCount = audioCount,
            audioBytes = audioBytes
        )
    }

    private fun formatReport(period: Period, s: Stats): String {
        val shortTimeFmt = SimpleDateFormat("dd.MM HH:mm", Locale.US)
        val txt = buildString {
            appendLine("📊 ${period.title}")
            appendLine("📅 ${period.rangeLabel}")
            appendLine("────────────")

            if (!s.hasCallPermission) {
                appendLine("ℹ️ Qo'ng'iroqlar statistikasi uchun Jurnal ruxsatini bering.")
            } else if (s.callReadError != null) {
                appendLine("⚠️ ${s.callReadError}")
            } else if (s.totalCalls == 0) {
                appendLine("📞 Bu davrda qo'ng'iroqlar topilmadi.")
            } else {
                appendLine("📞 Jami qo'ng'iroqlar: ${s.totalCalls} ta")
                appendLine("📥 Kiruvchi: ${s.incomingCount} ta (${formatDuration(s.incomingSec)})")
                appendLine("📤 Chiquvchi: ${s.outgoingAnsweredCount} ta (${formatDuration(s.outgoingSec)})")
                appendLine("📤❌ Bekor / javobsiz: ${s.outgoingCanceledCount} ta")
                appendLine("📵 Qabul qilinmagan: ${s.missedCount} ta")
                appendLine("🚫 Rad etilgan: ${s.rejectedCount} ta")
                if (s.blockedCount > 0) appendLine("⛔ Bloklangan: ${s.blockedCount} ta")
                if (s.otherCount > 0) appendLine("🔹 Boshqa: ${s.otherCount} ta")

                appendLine()
                appendLine("⏱ Umumiy suhbat: ${formatDuration(s.totalTalkSec)}")
                if (s.answeredCount > 0) {
                    val avg = s.totalTalkSec / s.answeredCount
                    appendLine("📈 O'rtacha suhbat: ${formatDuration(avg)}")
                }
                if (s.longestSec > 0L && s.longestLabel != null) {
                    val whenTxt = if (s.longestTimeMs > 0L) " (${shortTimeFmt.format(Date(s.longestTimeMs))})" else ""
                    appendLine("⏳ Eng uzoq: ${s.longestLabel} — ${formatDuration(s.longestSec)}$whenTxt")
                }
                appendLine("👥 Noyob raqamlar: ${s.uniqueContacts} ta")

                if (s.busiestHour != null) {
                    val h = s.busiestHour.first
                    val hStr = String.format(Locale.US, "%02d:00–%02d:59", h, h)
                    appendLine("🕒 Eng faol soat: $hStr (${s.busiestHour.second} ta)")
                }
                if (period.multiDay && s.busiestDay != null) {
                    appendLine("📆 Eng faol kun: ${s.busiestDay.first} (${s.busiestDay.second} ta)")
                }

                if (s.topContacts.isNotEmpty()) {
                    appendLine()
                    appendLine("🏆 Top kontaktlar:")
                    s.topContacts.forEachIndexed { idx, c ->
                        appendLine("${idx + 1}. ${c.label()} — ${c.calls} ta | ${formatDuration(c.talkSec)}")
                    }
                }
            }

            appendLine()
            if (s.hasStoragePermission) {
                append("🎙 Audio yozuvlar: ${s.audioCount} ta (${formatSizeMb(s.audioBytes)})")
            } else {
                append("🎙 Audio statistikasi uchun fayllarga ruxsat bering.")
            }
        }
        return if (txt.length > MAX_TEXT_LEN) txt.take(MAX_TEXT_LEN - 3) + "..." else txt
    }

    private fun ensureAnalyticsTopic(store: Store, token: String, group2: String): Long {
        val key = "$group2|$TOPIC_TITLE"
        val existing = store.topic(key)
        if (existing > 0L) return existing
        val id = Telegram.createTopic(token, group2, TOPIC_TITLE)
        store.setTopic(key, id)
        return id
    }

    private fun sendTextToTopic(store: Store, token: String, group2: String, text: String): String? {
        var attempts = 0
        while (!cancelRequested && attempts < 2) {
            attempts++
            try {
                var threadId = ensureAnalyticsTopic(store, token, group2)
                try {
                    Telegram.sendMessage(token, group2, text, threadId)
                } catch (e: Telegram.ApiException) {
                    if (e.code == 400 && e.message?.contains("thread", ignoreCase = true) == true) {
                        store.removeTopic("$group2|$TOPIC_TITLE")
                        threadId = ensureAnalyticsTopic(store, token, group2)
                        Telegram.sendMessage(token, group2, text, threadId)
                    } else {
                        throw e
                    }
                }
                return null
            } catch (e: Telegram.ApiException) {
                if (e.code == 429 && e.retryAfter in 1..20 && attempts < 2) {
                    sleepInterruptible((e.retryAfter + 1) * 1000L)
                } else {
                    return "Tahlil Telegram xatosi: ${(e.message ?: "Xato").replace(token, "***")}"
                }
            } catch (e: IOException) {
                if (attempts < 2 && !cancelRequested) {
                    sleepInterruptible(2500L)
                } else {
                    return "Tahlil internet xatosi: ${(e.message ?: "Xato").replace(token, "***")}"
                }
            }
        }
        return if (cancelRequested) "Bekor qilindi" else "Yuborib bo'lmadi"
    }

    /**
     * Avtomatik ravishda tugagan kunlik (kecha), haftalik (o'tgan du–ya) va oylik (o'tgan oy)
     * tahlillarni 07:00 dan keyin birmartadan yuboradi.
     * true qaytarsa — WorkManager keyinroq qayta urinadi.
     */
    @Synchronized
    fun runAuto(ctx: Context): Boolean {
        cancelRequested = false
        val store = Store(ctx)
        if (!store.analyticsEnabled) {
            store.lastAnalyticsError = ""
            return false
        }

        val token = store.secret("token")?.trim()
        val group1 = store.secret("chat_id")?.trim() ?: ""
        val group2 = store.secret("group2_chat_id")?.trim()
        if (token.isNullOrBlank() || group2.isNullOrBlank()) {
            return false
        }
        if (group2 == group1) {
            store.lastAnalyticsError = "2-guruh ID 1-guruh ID dan farq qilishi kerak"
            return false
        }

        val now = System.currentTimeMillis()
        val calNow = Calendar.getInstance().apply { timeInMillis = now }
        if (calNow.get(Calendar.HOUR_OF_DAY) < 7) {
            return false
        }

        val checks = listOf(
            AutoCheck(ReportType.YESTERDAY, store.lastDailyReport, { key -> store.lastDailyReport = key }),
            AutoCheck(ReportType.LAST_WEEK, store.lastWeeklyReport, { key -> store.lastWeeklyReport = key }),
            AutoCheck(ReportType.LAST_MONTH, store.lastMonthlyReport, { key -> store.lastMonthlyReport = key })
        )

        var retry = false
        val nowTimeFmt = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.US)

        for ((type, lastSentKey, saveKey) in checks) {
            if (cancelRequested) break
            val period = buildPeriod(type, now)
            if (period.key == lastSentKey) continue

            val stats = collectStats(ctx, store, period)
            if (!stats.hasCallPermission && !stats.hasStoragePermission) {
                store.lastAnalyticsError = "Tahlil uchun Fayllar yoki Qo'ng'iroqlar ruxsati kerak"
                return false
            }
            if (stats.callReadError != null) {
                store.lastAnalyticsError = stats.callReadError
                continue
            }

            if (stats.isEmpty()) {
                // Agar qo'ng'iroq jurnali yoqilgan bo'lsa-yu, ruxsat hali berilmagan bo'lsa, ruxsat berilgach yuborish uchun kutamiz
                val callsReady = stats.hasCallPermission || !store.callLogEnabled
                if (callsReady && stats.hasStoragePermission) {
                    saveKey(period.key)
                }
                continue
            }

            val text = formatReport(period, stats)
            val err = sendTextToTopic(store, token, group2, text)
            if (err != null) {
                store.lastAnalyticsError = err
                if (err.contains("internet", ignoreCase = true) || err.contains("429") || err.contains("Too Many", ignoreCase = true)) {
                    retry = true
                }
                break
            }

            saveKey(period.key)
            store.lastAnalyticsError = ""
            store.lastAnalyticsInfo = "Oxirgi tahlil: ${period.title} (${nowTimeFmt.format(Date())})"
            if (!cancelRequested) sleepInterruptible(600L)
        }

        if (store.lastAnalyticsInfo.isEmpty() && store.lastDailyReport.isNotEmpty()) {
            store.lastAnalyticsInfo = "Tahlil faol (kunlik/haftalik/oylik)"
        }
        return retry
    }

    /** Foydalanuvchi tugma bosganda tanlangan tahlilni darhol yuboradi. */
    @Synchronized
    fun sendManual(ctx: Context, types: List<ReportType>): String {
        cancelRequested = false
        val store = Store(ctx)
        val token = store.secret("token")?.trim()
        val group1 = store.secret("chat_id")?.trim() ?: ""
        val group2 = store.secret("group2_chat_id")?.trim()
        if (token.isNullOrBlank() || group2.isNullOrBlank()) {
            return "Avval Bot Token va 2-guruh Chat ID ni kiriting va saqlang."
        }
        if (group2 == group1) {
            return "2-guruh ID 1-guruh ID dan farq qilishi kerak."
        }

        val now = System.currentTimeMillis()
        val nowTimeFmt = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.US)
        var sentCount = 0

        for (type in types) {
            if (cancelRequested) break
            val period = buildPeriod(type, now)
            val stats = collectStats(ctx, store, period)
            val text = formatReport(period, stats)
            val err = sendTextToTopic(store, token, group2, text)
            if (err != null) {
                store.lastAnalyticsError = err
                return err
            }
            sentCount++
            store.lastAnalyticsError = ""
            store.lastAnalyticsInfo = "Oxirgi tahlil: ${period.title} (${nowTimeFmt.format(Date())})"
            if (sentCount < types.size && !cancelRequested) sleepInterruptible(600L)
        }

        return "$sentCount ta tahlil '$TOPIC_TITLE' mavzusiga yuborildi ✅"
    }
}
