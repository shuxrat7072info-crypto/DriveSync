package com.drivesync.app

import android.content.Context
import android.os.Environment
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Papkani skaner qilib, yangi audio fayllarni Telegram va Google Drive'ga yuboradi. */
object FileSync {
    private const val MAX_BYTES = 50L * 1024 * 1024 // Telegram Bot API chegarasi: 50 MB
    private val EXTENSIONS = setOf("m4a", "mp3", "amr", "aac", "3ga", "ogg", "wav", "opus")

    @Volatile
    private var cancelRequested = false

    fun stop() {
        cancelRequested = true
    }

    fun isCancelled(): Boolean = cancelRequested

    private fun sleepInterruptible(ms: Long) {
        var slept = 0L
        while (slept < ms && !cancelRequested) {
            val step = minOf(200L, ms - slept)
            Thread.sleep(step)
            slept += step
        }
    }

    private fun dayName(millis: Long): String =
        SimpleDateFormat("dd.MM.yyyy", Locale.US).format(Date(millis))

    private fun resolveTimeMs(file: File): Long {
        val rawMod = file.lastModified()
        if (rawMod >= 946684800000L) return rawMod // 2000-01-01 dan katta haqiqiy sana

        // Agar tizim sanasi bo'sh bo'lsa, Samsung fayl nomidan (_YYMMDD_HHMMSS) olish
        val match = Regex("""(?:^|[_\s-])(2\d)(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])[_\s-]([01]\d|2[0-3])([0-5]\d)([0-5]\d)""")
            .find(file.name)
        if (match != null) {
            val (y, m, d, h, mi, s) = match.destructured
            return Calendar.getInstance().apply {
                set(2000 + y.toInt(), m.toInt() - 1, d.toInt(), h.toInt(), mi.toInt(), s.toInt())
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }
        return rawMod
    }

    private fun ensureTopic(store: Store, token: String, chat: String, name: String): Long {
        val key = "$chat|$name"
        val existing = store.topic(key)
        if (existing > 0L) return existing
        val id = Telegram.createTopic(token, chat, name)
        store.setTopic(key, id)
        return id
    }

    /** true qaytarsa — WorkManager keyinroq qayta urinadi (internet uzilgan va h.k.). */
    @Synchronized
    fun run(ctx: Context): Boolean {
        cancelRequested = false
        val store = Store(ctx)
        val token = store.secret("token")?.trim()
        val chat = store.secret("chat_id")?.trim()
        val driveUrl = store.secret("drive_url")?.trim() ?: ""

        val useTg = !token.isNullOrBlank() && !chat.isNullOrBlank()
        val useDrive = driveUrl.isNotBlank()

        if (!useTg && !useDrive) {
            store.lastError = "Telegram yoki Google Drive sozlanmagan"
            return false
        }

        if (!Environment.isExternalStorageManager()) {
            store.lastError = "Fayllarga ruxsat berilmagan"
            return false
        }
        if (store.startMillis <= 0L) {
            store.lastError = "Boshlanish sanasi tanlanmagan"
            return false
        }

        val dir = File(Environment.getExternalStorageDirectory(), store.folder.trim('/'))
        if (!dir.isDirectory) {
            store.lastError = "Papka topilmadi: ${dir.path}"
            store.lastScan = System.currentTimeMillis()
            return false
        }

        val now = System.currentTimeMillis()
        val allAudio = dir.walkTopDown().maxDepth(3)
            .filter { f ->
                f.isFile && EXTENSIONS.contains(f.extension.lowercase(Locale.ROOT))
            }
            .map { f -> f to resolveTimeMs(f) }
            .sortedBy { it.second }
            .toList()

        val eligible = allAudio.filter { (f, timeMs) ->
            timeMs >= store.startMillis && (now - f.lastModified()) > 60_000L
        }

        val sentTg = store.loadSentTg()
        val sentDrive = store.loadSentDrive()

        val pending = eligible.filter { (f, _) ->
            val key = "${f.absolutePath}|${f.length()}"
            (useTg && f.length() <= MAX_BYTES && key !in sentTg) || (useDrive && key !in sentDrive)
        }

        val newest = allAudio.lastOrNull()
        val newestTxt = if (newest != null) "${newest.first.name} (${dayName(newest.second)})" else "yo'q"
        store.lastInfo = "Jami: ${allAudio.size} ta | Mos: ${eligible.size} ta | Yangi: ${pending.size} ta\nOxirgi: $newestTxt"

        var retry = false
        store.lastError = ""
        var batchCount = 0

        for ((f, timeMs) in pending) {
            if (cancelRequested) {
                store.lastInfo = "Foydalanuvchi tomonidan to'xtatildi ($batchCount ta yuborildi)."
                break
            }
            if (f.length() <= 0L) continue

            val key = "${f.absolutePath}|${f.length()}"
            var tgDone = !useTg || f.length() > MAX_BYTES || key in sentTg
            var driveDone = !useDrive || key in sentDrive

            if (useTg && f.length() > MAX_BYTES && key !in sentTg) {
                store.lastError = "${f.name}: 50 MB dan katta (Telegram limiti)"
            }

            // 1. Telegramga yuborish
            if (!tgDone && token != null && chat != null) {
                var attempts = 0
                while (!tgDone && !cancelRequested && attempts < 2) {
                    attempts++
                    try {
                        val topicTitle = "📅 ${dayName(timeMs)}"
                        var threadId: Long? = null
                        if (store.useTopics) {
                            threadId = ensureTopic(store, token, chat, topicTitle)
                        }

                        try {
                            Telegram.sendAudio(token, chat, threadId, f, timeMs)
                        } catch (e: Telegram.ApiException) {
                            // Agar guruhdagi Topic o'chirilgan bo'lsa, qayta ochamiz
                            if (store.useTopics && e.code == 400 && e.message?.contains("thread", ignoreCase = true) == true) {
                                store.removeTopic("$chat|$topicTitle")
                                threadId = ensureTopic(store, token, chat, topicTitle)
                                Telegram.sendAudio(token, chat, threadId, f, timeMs)
                            } else {
                                throw e
                            }
                        }
                        sentTg.add(key)
                        store.saveSentTg(sentTg)
                        tgDone = true
                    } catch (e: Telegram.ApiException) {
                        if (e.code == 429 && e.retryAfter in 1..20 && attempts < 2) {
                            sleepInterruptible((e.retryAfter + 1) * 1000L)
                        } else {
                            store.lastError = "Telegram: ${e.message}"
                            if (e.code == 429) retry = true
                            break
                        }
                    } catch (e: IOException) {
                        if (attempts < 2 && !cancelRequested) {
                            sleepInterruptible(2500L)
                        } else {
                            store.lastError = "Internet xatosi: ${e.message}"
                            retry = true
                            break
                        }
                    }
                }
                if (retry) break
            }

            // 2. Google Drivega yuborish (ixtiyoriy URL kiritilgan bo'lsa)
            if (!driveDone && !cancelRequested && useDrive) {
                var attempts = 0
                while (!driveDone && !cancelRequested && attempts < 2) {
                    attempts++
                    try {
                        GoogleDrive.uploadFile(driveUrl, f)
                        sentDrive.add(key)
                        store.saveSentDrive(sentDrive)
                        driveDone = true
                    } catch (e: IOException) {
                        if (attempts < 2 && !cancelRequested) {
                            sleepInterruptible(2500L)
                        } else {
                            store.lastError = "Drive internet xatosi: ${e.message}"
                            retry = true
                            break
                        }
                    } catch (e: Exception) {
                        store.lastError = "${e.message}"
                        break
                    }
                }
                if (retry) break
            }

            if (tgDone && driveDone) {
                batchCount++
                store.sentTotal = store.sentTotal + 1
            }

            if (!cancelRequested) {
                sleepInterruptible(500L)
            }
        }

        store.lastScan = System.currentTimeMillis()
        return retry
    }
}
