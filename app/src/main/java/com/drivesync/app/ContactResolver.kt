package com.drivesync.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import androidx.core.content.ContextCompat
import java.util.Calendar
import java.util.Locale

/** Samsung audio fayl nomi va CallLog ma'lumotlaridan kontakt nomi + raqamni aniqlaydi. */
object ContactResolver {

    data class NormalizedPhone(
        val key: String,
        val display: String
    )

    data class TopicTarget(
        val topicKey: String,
        val topicTitle: String,
        val fallbackNameKey: String? = null
    )

    data class CallTiming(
        val startMs: Long,
        val endMs: Long,
        val name: String,
        val phone: NormalizedPhone
    )

    class CallLogIndex(
        val phoneToName: Map<String, String>,
        val nameToPhone: Map<String, NormalizedPhone>,
        private val timings: List<CallTiming>
    ) {
        fun findByTimestamp(approxTimeMs: Long, filenameHintName: String?): CallTiming? {
            if (timings.isEmpty() || approxTimeMs <= 0L) return null
            val windowMs = 3 * 60_000L
            val candidates = timings.filter { t ->
                approxTimeMs in (t.startMs - windowMs)..(t.endMs + windowMs)
            }
            if (candidates.isEmpty()) return null
            if (!filenameHintName.isNullOrBlank()) {
                val hintLower = filenameHintName.lowercase(Locale.ROOT)
                candidates.firstOrNull { it.name.lowercase(Locale.ROOT) == hintLower }?.let { return it }
            }
            if (candidates.size == 1) return candidates[0]
            return candidates.minByOrNull { t ->
                minOf(kotlin.math.abs(approxTimeMs - t.startMs), kotlin.math.abs(approxTimeMs - t.endMs))
            }
        }
    }

    private val PREFIXES = listOf(
        "Запись вызовов ",
        "Запись вызова ",
        "Call recording ",
        "Qo'ng'iroq yozuvi ",
        "Qo‘ng‘iroq yozuvi "
    )

    private val TRAILING_TS_REGEX =
        Regex("""[_\s-](?:202\d|2\d)(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])[_\s-](?:[01]\d|2[0-3])[0-5]\d[0-5]\d$""")

    private val RECORDING_START_TS_REGEX =
        Regex("""(?:^|[_\s-])(202\d|2\d)(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])[_\s-]([01]\d|2[0-3])([0-5]\d)([0-5]\d)(?:\D|$)""")

    fun sanitizeTopicTitle(raw: String): String {
        val cleaned = raw.replace(Regex("""[\r\n\t]+"""), " ").trim()
        if (cleaned.isEmpty()) return "Noma'lum"
        if (cleaned.length <= 120) return cleaned
        return if (Character.isHighSurrogate(cleaned[119])) cleaned.take(119) else cleaned.take(120)
    }

    fun parseLabelFromFileName(fileName: String): String {
        var base = fileName.substringBeforeLast('.')
        for (prefix in PREFIXES) {
            if (base.startsWith(prefix, ignoreCase = true)) {
                base = base.substring(prefix.length)
                break
            }
        }
        // Avval oxiridagi "(1)" nusxa belgisini olib tashlaymiz, keyin sana-vaqtni kesamiz
        base = base.replace(Regex("""\s*\(\d+\)$"""), "").trim()
        base = base.replace(TRAILING_TS_REGEX, "").trim()
        base = base.replace(Regex("""\s*\(\d+\)$"""), "").trim()
        return base
    }

    fun parseStartTimeFromFileName(fileName: String): Long? {
        val m = RECORDING_START_TS_REGEX.find(fileName) ?: return null
        return try {
            val (yRaw, mo, d, h, mi, s) = m.destructured
            val year = if (yRaw.length == 2) 2000 + yRaw.toInt() else yRaw.toInt()
            Calendar.getInstance().apply {
                set(year, mo.toInt() - 1, d.toInt(), h.toInt(), mi.toInt(), s.toInt())
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        } catch (_: Exception) {
            null
        }
    }

    /** Telefon raqamni bir xil formatga keltiradi (masalan 901234567 va +998901234567 bitta kalit beradi). */
    fun normalizePhone(raw: String): NormalizedPhone? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        // Agar harf bo'lsa — bu telefon raqam emas (kontakt nomi)
        if (trimmed.any { it.isLetter() }) return null
        val digits = trimmed.filter { it.isDigit() }
        if (digits.length < 3) return null
        return normalizeDigits(digits, trimmed.startsWith("+"))
    }

    private fun normalizeDigits(digits: String, hadPlus: Boolean): NormalizedPhone {
        return when {
            hadPlus -> NormalizedPhone(digits, "+$digits")
            digits.length == 9 -> NormalizedPhone("998$digits", "+998$digits")
            digits.length == 12 && digits.startsWith("998") -> NormalizedPhone(digits, "+$digits")
            else -> NormalizedPhone(digits, digits)
        }
    }

    fun buildIndex(ctx: Context): CallLogIndex {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALL_LOG)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return CallLogIndex(emptyMap(), emptyMap(), emptyList())
        }

        val phoneToName = HashMap<String, String>()
        val nameToPhone = HashMap<String, NormalizedPhone>()
        val timings = ArrayList<CallTiming>()

        val projection = arrayOf(
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION
        )

        try {
            ctx.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                null,
                null,
                "${CallLog.Calls.DATE} DESC"
            )?.use { cursor ->
                val numCol = cursor.getColumnIndex(CallLog.Calls.NUMBER)
                val nameCol = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val dateCol = cursor.getColumnIndex(CallLog.Calls.DATE)
                val durCol = cursor.getColumnIndex(CallLog.Calls.DURATION)

                var count = 0
                while (cursor.moveToNext() && count < 5000) {
                    count++
                    val rawNum = if (numCol != -1 && !cursor.isNull(numCol)) cursor.getString(numCol).orEmpty().trim() else ""
                    val rawName = if (nameCol != -1 && !cursor.isNull(nameCol)) cursor.getString(nameCol).orEmpty().trim() else ""
                    val dateMs = if (dateCol != -1) cursor.getLong(dateCol) else 0L
                    val durSec = if (durCol != -1) cursor.getLong(durCol).coerceAtLeast(0L) else 0L

                    val phone = normalizePhone(rawNum) ?: continue
                    if (rawName.isNotEmpty()) {
                        phoneToName.putIfAbsent(phone.key, rawName)
                        nameToPhone.putIfAbsent(rawName.lowercase(Locale.ROOT), phone)
                    }
                    if (dateMs > 0L) {
                        timings.add(CallTiming(dateMs, dateMs + durSec * 1000L, rawName, phone))
                    }
                }
            }
        } catch (_: Exception) {
        }

        return CallLogIndex(phoneToName, nameToPhone, timings)
    }

    /** Fayl uchun 2-guruhdagi Topic kaliti va "Nom + raqam" sarlavhasini qaytaradi. */
    fun resolve(fileName: String, fileTimeMs: Long, index: CallLogIndex): TopicTarget {
        val rawLabel = parseLabelFromFileName(fileName)
        val phoneFromFile = normalizePhone(rawLabel)
        val approxStartMs = parseStartTimeFromFileName(fileName) ?: fileTimeMs

        // 1. Agar fayl nomida raqam bo'lsa (masalan +998901234567 yoki 901234567)
        if (phoneFromFile != null) {
            val contactName = index.phoneToName[phoneFromFile.key]
            val title = if (!contactName.isNullOrBlank()) {
                "$contactName ${phoneFromFile.display}"
            } else {
                phoneFromFile.display
            }
            val fallbackNameKey = contactName?.let { "name:${it.lowercase(Locale.ROOT)}" }
            return TopicTarget("num:${phoneFromFile.key}", sanitizeTopicTitle(title), fallbackNameKey)
        }

        // 2. Agar fayl nomida kontakt nomi bo'lsa (masalan Alisher)
        if (rawLabel.isNotEmpty()) {
            val lowerName = rawLabel.lowercase(Locale.ROOT)
            val fallbackKey = "name:$lowerName"

            val byName = index.nameToPhone[lowerName]
            if (byName != null) {
                return TopicTarget(
                    "num:${byName.key}",
                    sanitizeTopicTitle("$rawLabel ${byName.display}"),
                    fallbackKey
                )
            }

            // Vaqt bo'yicha CallLog'dan mos keladigan raqamni qidirish
            val byTime = index.findByTimestamp(approxStartMs, rawLabel)
            if (byTime != null && (byTime.name.isEmpty() || byTime.name.equals(rawLabel, ignoreCase = true))) {
                val displayName = byTime.name.ifEmpty { rawLabel }
                return TopicTarget(
                    "num:${byTime.phone.key}",
                    sanitizeTopicTitle("$displayName ${byTime.phone.display}"),
                    fallbackKey
                )
            }

            return TopicTarget(fallbackKey, sanitizeTopicTitle(rawLabel))
        }

        // 3. Agar nomdan hech narsa ajratib bo'lmasa — vaqt bo'yicha tekshiramiz
        val byTime = index.findByTimestamp(approxStartMs, null)
        if (byTime != null) {
            val title = if (byTime.name.isNotEmpty()) {
                "${byTime.name} ${byTime.phone.display}"
            } else {
                byTime.phone.display
            }
            return TopicTarget("num:${byTime.phone.key}", sanitizeTopicTitle(title))
        }

        return TopicTarget("other", "Boshqa yozuvlar")
    }
}
