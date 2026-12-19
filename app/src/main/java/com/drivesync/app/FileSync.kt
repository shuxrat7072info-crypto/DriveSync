package com.drivesync.app

import android.content.Context
import android.os.Environment
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Papkani skaner qilib, yangi audio fayllarni Telegram va Google Drive'ga yuboradi. */
object FileSync {
    private const val MAX_BYTES = 50L * 1024 * 1024 // Telegram Bot API chegarasi: 50 MB
    internal val EXTENSIONS = setOf("m4a", "mp3", "amr", "aac", "3ga", "ogg", "wav", "opus")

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

    private fun redact(msg: String?, secret: String?): String {
        val base = msg ?: "Xato"
        return if (!secret.isNullOrBlank()) base.replace(secret, "***") else base
    }

    internal fun resolveTimeMs(file: File): Long {
        val rawMod = file.lastModified()
        if (rawMod >= 946684800000L) return rawMod // 2000-01-01 dan katta haqiqiy sana

        // Agar tizim sanasi bo'sh bo'lsa, Samsung fayl nomidan (_YYMMDD_HHMMSS) olish
        return ContactResolver.parseStartTimeFromFileName(file.name) ?: rawMod
    }

    private fun ensureTopic(store: Store, token: String, chat: String, name: String): Long {
        val key = "$chat|$name"
        val existing = store.topic(key)
        if (existing > 0L) return existing
        val id = Telegram.createTopic(token, chat, name)
        store.setTopic(key, id)
        return id
    }

    private fun ensureGroup2Topic(
        store: Store,
        token: String,
        group2: String,
        target: ContactResolver.TopicTarget
    ): Pair<Long, String> {
        val primaryKey = "$group2|${target.topicKey}"
        val existingPrimary = store.topic(primaryKey)
        if (existingPrimary > 0L) return existingPrimary to primaryKey

        if (target.fallbackNameKey != null) {
            val fallbackKey = "$group2|${target.fallbackNameKey}"
            val existingFallback = store.topic(fallbackKey)
            if (existingFallback > 0L) {
                // Eski nomli Topic'ni raqamli kalitga bog'lab qo'yamiz (dublikat Topic ochilmasin)
                store.setTopic(primaryKey, existingFallback)
                return existingFallback to fallbackKey
            }
        }

        val id = Telegram.createTopic(token, group2, target.topicTitle)
        store.setTopic(primaryKey, id)
        return id to primaryKey
    }

    /** true qaytarsa — WorkManager keyinroq qayta urinadi (internet uzilgan va h.k.). */
    @Synchronized
    fun run(ctx: Context): Boolean {
        cancelRequested = false
        val store = Store(ctx)
        val token = store.secret("token")?.trim()
        val chat = store.secret("chat_id")?.trim()
        val group2Raw = store.secret("group2_chat_id")?.trim() ?: ""
        val driveUrl = store.secret("drive_url")?.trim() ?: ""

        val useTg = !token.isNullOrBlank() && !chat.isNullOrBlank()
        val useDrive = driveUrl.isNotBlank()
        val group2SameAs1 = group2Raw.isNotEmpty() && group2Raw == chat
        val useTg2 = !token.isNullOrBlank() && group2Raw.isNotBlank() && !group2SameAs1

        if (group2SameAs1) {
            store.lastGroup2Error = "2-guruh ID 1-guruh ID dan farq qilishi kerak"
        } else if (!useTg2) {
            store.lastGroup2Error = ""
        }

        if (!useTg && !useDrive && !useTg2) {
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
        val sentTg2 = store.loadSentTg2()
        val sentDrive = store.loadSentDrive()

        val pending = eligible.filter { (f, _) ->
            val key = "${f.absolutePath}|${f.length()}"
            (useTg && f.length() <= MAX_BYTES && key !in sentTg) ||
                (useTg2 && f.length() <= MAX_BYTES && key !in sentTg2) ||
                (useDrive && key !in sentDrive)
        }

        val contactIndex = if (useTg2) ContactResolver.buildIndex(ctx) else null

        val oversizedTg = if (useTg || useTg2) {
            eligible.count { (f, _) -> f.length() > MAX_BYTES }
        } else {
            0
        }

        val newest = allAudio.lastOrNull()
        val newestTxt = if (newest != null) "${newest.first.name} (${dayName(newest.second)})" else "yo'q"
        store.lastInfo = buildString {
            append("Jami: ${allAudio.size} ta | Mos: ${eligible.size} ta | Yangi: ${pending.size} ta")
            if (oversizedTg > 0) append(" | 50MB+: $oversizedTg ta")
            append("\nOxirgi: $newestTxt")
        }
        if (useTg2) {
            val g2Pending = eligible.count { (f, _) ->
                val key = "${f.absolutePath}|${f.length()}"
                f.length() <= MAX_BYTES && key !in sentTg2
            }
            store.lastGroup2Info = "2-guruh: yangi $g2Pending ta | jami yuborilgan ${store.sentGroup2Total} ta"
            store.lastGroup2Error = ""
        }

        var retry = false
        var retryGroup2 = false
        store.lastError = ""
        var batchCount = 0
        var group2BatchCount = 0
        var group2Blocked = false

        for ((f, timeMs) in pending) {
            if (cancelRequested) {
                store.lastInfo = "Foydalanuvchi tomonidan to'xtatildi ($batchCount ta yuborildi)."
                break
            }
            if (!f.isFile || f.length() <= 0L) continue

            val key = "${f.absolutePath}|${f.length()}"
            var tgDone = !useTg || f.length() > MAX_BYTES || key in sentTg
            var tg2Done = !useTg2 || f.length() > MAX_BYTES || key in sentTg2
            var driveDone = !useDrive || key in sentDrive
            val didGroup1OrDriveWork = !tgDone || !driveDone
            var tg1MsgId: Long? = null

            // 1. 1-guruhga (sana bo'yicha) yuborish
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

                        tg1MsgId = try {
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
                            store.lastError = "Telegram: ${redact(e.message, token)}"
                            if (e.code == 429) retry = true
                            break
                        }
                    } catch (e: FileNotFoundException) {
                        if (!f.exists()) break
                        if (attempts < 2 && !cancelRequested) {
                            sleepInterruptible(2500L)
                        } else {
                            store.lastError = "Internet xatosi: ${redact(e.message, token)}"
                            retry = true
                            break
                        }
                    } catch (e: IOException) {
                        if (attempts < 2 && !cancelRequested) {
                            sleepInterruptible(2500L)
                        } else {
                            store.lastError = "Internet xatosi: ${redact(e.message, token)}"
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
                    } catch (e: FileNotFoundException) {
                        if (!f.exists()) break
                        if (attempts < 2 && !cancelRequested) {
                            sleepInterruptible(2500L)
                        } else {
                            store.lastError = "Drive internet xatosi: ${redact(e.message, driveUrl)}"
                            retry = true
                            break
                        }
                    } catch (e: IOException) {
                        if (attempts < 2 && !cancelRequested) {
                            sleepInterruptible(2500L)
                        } else {
                            store.lastError = "Drive internet xatosi: ${redact(e.message, driveUrl)}"
                            retry = true
                            break
                        }
                    } catch (e: Exception) {
                        store.lastError = redact(e.message, driveUrl)
                        break
                    }
                }
                if (retry) break
            }

            if (didGroup1OrDriveWork && tgDone && driveDone) {
                batchCount++
                store.sentTotal = store.sentTotal + 1
            }

            // 3. 2-guruhga (faqat audio, Nom + raqam Topic) yuborish — mustaqil xato himoyasi bilan
            if (!tg2Done && !group2Blocked && !cancelRequested && token != null && contactIndex != null) {
                val target = ContactResolver.resolve(f.name, timeMs, contactIndex)
                var attempts = 0
                while (!tg2Done && !cancelRequested && attempts < 2) {
                    attempts++
                    try {
                        var (thread2Id, usedKey) = ensureGroup2Topic(store, token, group2Raw, target)

                        fun sendOrCopy(targetThread: Long) {
                            val canCopy = tg1MsgId != null && !chat.isNullOrBlank()
                            if (canCopy) {
                                try {
                                    Telegram.copyMessage(token, group2Raw, chat!!, tg1MsgId!!, targetThread)
                                    return
                                } catch (e: Telegram.ApiException) {
                                    val msg = e.message?.lowercase(Locale.ROOT) ?: ""
                                    val isCopyIssue = e.code == 400 &&
                                        !msg.contains("thread") &&
                                        !msg.contains("chat not found") &&
                                        (msg.contains("copy") || msg.contains("message"))
                                    if (!isCopyIssue) throw e
                                }
                            }
                            Telegram.sendAudio(token, group2Raw, targetThread, f, timeMs)
                        }

                        try {
                            sendOrCopy(thread2Id)
                        } catch (e: Telegram.ApiException) {
                            if (e.code == 400 && e.message?.contains("thread", ignoreCase = true) == true) {
                                store.removeTopic("$group2Raw|${target.topicKey}")
                                if (usedKey != "$group2Raw|${target.topicKey}") {
                                    store.removeTopic(usedKey)
                                }
                                target.fallbackNameKey?.let { store.removeTopic("$group2Raw|$it") }
                                val recreated = ensureGroup2Topic(store, token, group2Raw, target)
                                thread2Id = recreated.first
                                sendOrCopy(thread2Id)
                            } else {
                                throw e
                            }
                        }

                        sentTg2.add(key)
                        store.saveSentTg2(sentTg2)
                        store.sentGroup2Total = store.sentGroup2Total + 1
                        group2BatchCount++
                        tg2Done = true
                    } catch (e: Telegram.ApiException) {
                        if (e.code == 429 && e.retryAfter in 1..20 && attempts < 2) {
                            sleepInterruptible((e.retryAfter + 1) * 1000L)
                        } else {
                            store.lastGroup2Error = "2-guruh Telegram: ${(e.message ?: "Xato").replace(token, "***")}"
                            if (e.code == 429) {
                                retryGroup2 = true
                                group2Blocked = true
                            } else if (e.code == 400 || e.code == 403 || e.code == 401) {
                                // Guruh ID/ruxsat xatosida qolgan fayllarni behuda urinib o'tirmaymiz
                                group2Blocked = true
                            }
                            break
                        }
                    } catch (e: FileNotFoundException) {
                        if (!f.exists()) break
                        if (attempts < 2 && !cancelRequested) {
                            sleepInterruptible(2500L)
                        } else {
                            store.lastGroup2Error = "2-guruh internet xatosi: ${redact(e.message, token)}"
                            retryGroup2 = true
                            group2Blocked = true
                            break
                        }
                    } catch (e: IOException) {
                        if (attempts < 2 && !cancelRequested) {
                            sleepInterruptible(2500L)
                        } else {
                            store.lastGroup2Error = "2-guruh internet xatosi: ${redact(e.message, token)}"
                            retryGroup2 = true
                            group2Blocked = true
                            break
                        }
                    }
                }
            }

            if (!cancelRequested) {
                sleepInterruptible(500L)
            }
        }

        if (useTg2) {
            store.lastGroup2Info = "2-guruh: shu safar $group2BatchCount ta | jami ${store.sentGroup2Total} ta"
        }

        store.lastScan = System.currentTimeMillis()
        return retry || retryGroup2
    }
}
