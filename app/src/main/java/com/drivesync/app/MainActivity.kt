package com.drivesync.app

import android.Manifest
import android.app.DatePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.InputType
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var store: Store
    private var unlocked = false
    private var stopTime = 0L
    private var suppressNextLock = false
    private var statusView: TextView? = null
    private var folderInputRef: EditText? = null
    private val uiHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var manualSyncActive = false

    @Volatile
    private var analyticsSendActive = false

    private var lastOtpSentElapsed = 0L

    private val pickFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                val docId = DocumentsContract.getTreeDocumentId(uri)
                if (docId.startsWith("primary:")) {
                    val rel = docId.removePrefix("primary:").trim('/')
                    if (rel.isNotEmpty()) {
                        store.folder = rel
                        folderInputRef?.setText(rel)
                        toast("Papka tanlandi: $rel")
                    }
                } else {
                    toast("Faqat ichki xotiradagi papkani tanlang (yoki yo'lni qo'lda yozing)")
                }
            } catch (_: Exception) {
            }
        }
    }

    private val callLogPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            toast("Qo'ng'iroqlar jurnaliga ruxsat berildi!")
        } else {
            toast("Qo'ng'iroqlar jurnaliga ruxsat berilmadi!")
        }
        if (unlocked) refreshStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        store = Store(this)
        if (savedInstanceState != null) {
            unlocked = savedInstanceState.getBoolean("unlocked", false)
            stopTime = savedInstanceState.getLong("stop_time", 0L)
            val elapsedDiff = SystemClock.elapsedRealtime() - stopTime
            if (store.hasPassword() && unlocked && stopTime > 0L &&
                (elapsedDiff < 0L || elapsedDiff > 30_000L)
            ) {
                unlocked = false
            }
        }
        showEntry()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("unlocked", unlocked)
        outState.putLong("stop_time", stopTime)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            stopTime = SystemClock.elapsedRealtime()
        }
    }

    override fun onStart() {
        super.onStart()
        val elapsedDiff = SystemClock.elapsedRealtime() - stopTime
        if (!suppressNextLock && store.hasPassword() && unlocked && stopTime > 0 &&
            (elapsedDiff < 0L || elapsedDiff > 30_000L)
        ) {
            unlocked = false
            showEntry()
        }
        suppressNextLock = false
    }

    override fun onResume() {
        super.onResume()
        if (unlocked) refreshStatus()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ================= UI yordamchilari =================

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun screen(build: LinearLayout.() -> Unit) {
        statusView = null
        folderInputRef = null
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(28))
        }
        root.build()
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun LinearLayout.heading(t: String) {
        addView(TextView(context).apply {
            text = t
            textSize = 21f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, dp(10))
        })
    }

    private fun LinearLayout.section(t: String) {
        addView(TextView(context).apply {
            text = t
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(14), 0, dp(4))
        })
    }

    private fun LinearLayout.label(t: String): TextView {
        val tv = TextView(context).apply {
            text = t
            textSize = 14f
            setPadding(0, dp(4), 0, dp(4))
        }
        addView(tv)
        return tv
    }

    private fun LinearLayout.input(hint: String, secret: Boolean = false, value: String = ""): EditText {
        val e = EditText(context).apply {
            this.hint = hint
            inputType = if (secret) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT
            }
            typeface = Typeface.DEFAULT
            setText(value)
            setSingleLine()
        }
        addView(e)
        return e
    }

    private fun LinearLayout.button(t: String, bgColor: Int? = null, onClick: () -> Unit): Button {
        val b = Button(context).apply {
            text = t
            if (bgColor != null) {
                setBackgroundColor(bgColor)
                setTextColor(Color.WHITE)
            }
            setOnClickListener { onClick() }
        }
        addView(b)
        return b
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    // ================= Kirish va Parol ekranlari =================

    private fun showEntry() {
        if (!store.hasPassword()) {
            showSetPasswordScreen(requireCurrent = false)
        } else if (unlocked) {
            showMain()
        } else {
            showLogin()
        }
    }

    private fun showSetPasswordScreen(requireCurrent: Boolean) {
        screen {
            heading(if (requireCurrent) "Parolni o'zgartirish" else "Ilova uchun parol o'rnating")
            label("Kirish uchun parol kiriting (kamida 4 ta belgi).")
            val cur = if (requireCurrent) input("Hozirgi parol", secret = true) else null
            val p1 = input("Yangi parol", secret = true)
            val p2 = input("Yangi parolni takrorlang", secret = true)
            button("Saqlash") {
                if (cur != null && !store.checkPassword(cur.text.toString())) {
                    toast("Hozirgi parol noto'g'ri")
                    return@button
                }
                val a = p1.text.toString()
                val b = p2.text.toString()
                when {
                    a.length < 4 -> toast("Parol kamida 4 ta belgidan iborat bo'lsin")
                    a != b -> toast("Parollar bir xil emas")
                    else -> {
                        store.setPassword(a)
                        unlocked = true
                        toast("Parol saqlandi")
                        showMain()
                    }
                }
            }
            if (requireCurrent) {
                button("Orqaga") { showMain() }
            }
        }
    }

    private fun showLogin() {
        screen {
            heading("DriveSync")
            label("Kirish uchun ilova parolini kiriting")
            val pw = input("Parol", secret = true)
            val msg = label("")
            button("Kirish") {
                val left = store.lockUntil - System.currentTimeMillis()
                if (left > 0) {
                    msg.text = "Bloklangan. ${left / 60_000 + 1} daqiqadan keyin urinib ko'ring."
                    return@button
                }
                if (store.checkPassword(pw.text.toString())) {
                    store.failCount = 0
                    unlocked = true
                    showMain()
                } else {
                    var f = store.failCount + 1
                    if (f >= 5) {
                        store.lockUntil = System.currentTimeMillis() + 5 * 60_000
                        f = 0
                        msg.text = "5 marta xato kiritildi. 5 daqiqaga bloklandi."
                    } else {
                        msg.text = "Parol noto'g'ri. Qolgan urinish: ${5 - f}"
                    }
                    store.failCount = f
                }
            }
            if (store.biometric && biometricAvailable()) {
                button("Barmoq izi bilan kirish") { promptBiometric() }
            }
            button("Parolni unutdim") { showRecovery() }
            if (store.biometric && biometricAvailable()) {
                uiHandler.post { promptBiometric() }
            }
        }
    }

    private fun biometricAvailable(): Boolean {
        val bm = BiometricManager.from(this)
        val res = bm.canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK
        )
        return res == BiometricManager.BIOMETRIC_SUCCESS
    }

    private fun promptBiometric() {
        suppressNextLock = true
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    suppressNextLock = false
                    store.failCount = 0
                    unlocked = true
                    showMain()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    suppressNextLock = false
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("DriveSync")
            .setSubtitle("Barmoq izi bilan oching")
            .setNegativeButtonText("Parol bilan")
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK
            )
            .build()
        prompt.authenticate(info)
    }

    private fun showRecovery() {
        screen {
            heading("Parolni tiklash")
            label(
                "Shaxsiy Telegram ID ingizga 6 xonali bir martalik tiklash kodi yuboriladi. " +
                    "Buning uchun botga avval /start bosgan bo'lishingiz kerak."
            )
            val msg = label("")
            button("Shaxsiy Telegramga kod yuborish") {
                val token = store.secret("token")
                val uid = store.secret("user_id")
                if (token.isNullOrBlank() || uid.isNullOrBlank()) {
                    msg.text = "Bot Token yoki Shaxsiy Telegram ID kiritilmagan."
                    return@button
                }
                val nowElapsed = SystemClock.elapsedRealtime()
                if (lastOtpSentElapsed > 0L && nowElapsed - lastOtpSentElapsed < 30_000L) {
                    val waitSec = ((30_000L - (nowElapsed - lastOtpSentElapsed)) / 1000L) + 1L
                    msg.text = "Iltimos, qayta kod yuborishdan oldin $waitSec soniya kuting."
                    return@button
                }
                lastOtpSentElapsed = nowElapsed
                val code = (100000 + SecureRandom().nextInt(900000)).toString()
                store.setSecret("rec_code", code)
                store.setSecret("rec_exp", (System.currentTimeMillis() + 10 * 60_000).toString())
                store.setSecret("rec_tries", "0")
                msg.text = "Yuborilmoqda..."
                Thread {
                    var failed = false
                    val r = try {
                        Telegram.sendMessage(token, uid, "🔐 DriveSync tiklash kodi: $code\n⏱ 10 daqiqa amal qiladi.")
                        "Kod shaxsiy Telegramingizga yuborildi."
                    } catch (e: Exception) {
                        failed = true
                        "Yuborib bo'lmadi: ${(e.message ?: "Xato").replace(token, "***")}"
                    }
                    runOnUiThread {
                        if (failed) lastOtpSentElapsed = 0L
                        if (!isFinishing && !isDestroyed) msg.text = r
                    }
                }.start()
            }
            val codeInput = input("6 xonali kod")
            val np1 = input("Yangi parol (kamida 4 belgi)", secret = true)
            val np2 = input("Yangi parolni takrorlang", secret = true)
            button("Tiklash") {
                val saved = store.secret("rec_code")
                val exp = store.secret("rec_exp")?.toLongOrNull() ?: 0L
                val tries = store.secret("rec_tries")?.toIntOrNull() ?: 0
                if (saved == null || System.currentTimeMillis() > exp || tries >= 5) {
                    store.removeSecret("rec_code")
                    store.removeSecret("rec_exp")
                    store.removeSecret("rec_tries")
                    msg.text = "Kod yo'q, muddati o'tgan yoki urinishlar tugagan. Yangi kod oling."
                    return@button
                }
                val enteredBytes = codeInput.text.toString().trim().toByteArray(Charsets.UTF_8)
                val savedBytes = saved.toByteArray(Charsets.UTF_8)
                if (!MessageDigest.isEqual(enteredBytes, savedBytes)) {
                    store.setSecret("rec_tries", (tries + 1).toString())
                    msg.text = "Kod noto'g'ri."
                    return@button
                }
                val a = np1.text.toString()
                if (a.length < 4) {
                    msg.text = "Parol kamida 4 ta belgidan iborat bo'lsin."
                    return@button
                }
                if (a != np2.text.toString()) {
                    msg.text = "Parollar bir xil emas."
                    return@button
                }
                store.setPassword(a)
                store.removeSecret("rec_code")
                store.removeSecret("rec_exp")
                store.removeSecret("rec_tries")
                store.failCount = 0
                store.lockUntil = 0L
                unlocked = true
                toast("Yangi parol o'rnatildi!")
                showMain()
            }
            button("Orqaga") { showLogin() }
        }
    }

    // ================= Asosiy ekran =================

    private fun hasCallLogPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG) ==
            PackageManager.PERMISSION_GRANTED

    private fun startOfToday(): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun dateLabel(): String =
        "Boshlanish sanasi: " + SimpleDateFormat("dd.MM.yyyy", Locale.US).format(Date(store.startMillis))

    private fun openAllFilesSettings() {
        suppressNextLock = true
        try {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }

    private fun normalizeTopicIdInput(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return ""
        if (t.toLongOrNull() != null) return t
        // Agar foydalanuvchi t.me/c/.../123 havolasini qo'ysa, oxirgi raqamni ajratib olamiz
        val match = Regex("""/(\d+)(?:\?.*)?$""").find(t)
        return match?.groupValues?.get(1) ?: t
    }

    private fun refreshStatus() {
        val v = statusView ?: return
        val fmt = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.US)
        v.text = buildString {
            appendLine("Fayllarga ruxsat: " + if (Environment.isExternalStorageManager()) "BOR ✅" else "YO'Q ❌")
            appendLine("Qo'ng'iroqlar jurnali ruxsati: " + if (hasCallLogPermission()) "BOR ✅" else "YO'Q ❌")
            appendLine("Avtomatik yuborish: " + if (store.enabled) "Yoqilgan (har 20 daqiqada)" else "O'chiq")
            appendLine(
                "Oxirgi skaner: " +
                    if (store.lastScan > 0) fmt.format(Date(store.lastScan)) else "hali bo'lmagan"
            )
            appendLine("Yuborilgan audiolar: ${store.sentTotal} ta | Qo'ng'iroqlar: ${store.sentCallsTotal} ta")
            val hasGroup2 = !store.secret("group2_chat_id").isNullOrBlank()
            if (hasGroup2 || store.sentGroup2Total > 0) {
                appendLine("2-guruh audiolar: ${store.sentGroup2Total} ta")
            }
            if (store.lastInfo.isNotEmpty()) appendLine(store.lastInfo)
            if (store.lastGroup2Info.isNotEmpty()) appendLine(store.lastGroup2Info)
            if (store.lastCallInfo.isNotEmpty()) appendLine(store.lastCallInfo)
            if (store.lastAnalyticsInfo.isNotEmpty()) appendLine(store.lastAnalyticsInfo)
            if (store.lastError.isNotEmpty()) appendLine("Audio xato: ${store.lastError}")
            if (store.lastGroup2Error.isNotEmpty()) appendLine("2-guruh xato: ${store.lastGroup2Error}")
            if (store.lastAnalyticsError.isNotEmpty()) appendLine("Tahlil xato: ${store.lastAnalyticsError}")
            if (store.lastCallError.isNotEmpty()) append("Jurnal xato: ${store.lastCallError}")
        }.trimEnd()
    }

    private fun showMain() {
        if (store.startMillis <= 0L) store.startMillis = startOfToday()

        screen {
            heading("DriveSync (Ovoz va Jurnal)")
            statusView = label("").apply {
                setBackgroundColor(Color.parseColor("#EEF3F8"))
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }

            section("1. Papka va Sana")
            val folder = input("Papka yo'li (masalan: Recordings/Call)", value = store.folder)
            folderInputRef = folder
            button("Papkani tanlash (ixtiyoriy)") {
                suppressNextLock = true
                pickFolderLauncher.launch(null)
            }

            val dateBtn = button(dateLabel()) {}
            dateBtn.setOnClickListener {
                val c = Calendar.getInstance().apply { timeInMillis = store.startMillis }
                DatePickerDialog(
                    this@MainActivity,
                    { _, y, m, d ->
                        val cc = Calendar.getInstance().apply {
                            set(y, m, d, 0, 0, 0)
                            set(Calendar.MILLISECOND, 0)
                        }
                        store.startMillis = cc.timeInMillis
                        dateBtn.text = dateLabel()
                    },
                    c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)
                ).show()
            }

            section("2. Telegram va Google Drive (Yashirin)")
            val token = input("Bot token", secret = true, value = store.secret("token") ?: "")
            val chat = input("1-guruh / Kanal chat ID (sana bo'yicha)", secret = true, value = store.secret("chat_id") ?: "")
            val group2 = input("2-guruh Chat ID (raqamlar bo'yicha, ixtiyoriy)", secret = true, value = store.secret("group2_chat_id") ?: "")
            val user = input("Shaxsiy Telegram ID (tiklash uchun)", secret = true, value = store.secret("user_id") ?: "")
            val callTopic = input(
                "Qo'ng'iroqlar jurnali Topic ID (bo'sh = General)",
                secret = true,
                value = store.secret("call_topic_id") ?: ""
            )
            val drive = input("Google Drive Web App URL (ixtiyoriy)", secret = true, value = store.secret("drive_url") ?: "")

            val showSecretsCb = CheckBox(this@MainActivity).apply {
                text = "Kiritilgan ma'lumotlarni ko'rsatish"
                isChecked = false
            }
            addView(showSecretsCb)
            showSecretsCb.setOnCheckedChangeListener { _, visible ->
                val mode = if (visible) {
                    InputType.TYPE_CLASS_TEXT
                } else {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
                listOf(token, chat, group2, user, callTopic, drive).forEach { field ->
                    field.inputType = mode
                    field.typeface = Typeface.DEFAULT
                    field.setSelection(field.text.length)
                }
            }

            val topicsCb = CheckBox(this@MainActivity).apply {
                text = "Ovozlar uchun har kun sana bilan Topic ochish"
                isChecked = store.useTopics
            }
            addView(topicsCb)

            val callLogCb = CheckBox(this@MainActivity).apply {
                text = "Qo'ng'iroqlar jurnalini matn ko'rinishida yuborish"
                isChecked = store.callLogEnabled
            }
            addView(callLogCb)

            val analyticsCb = CheckBox(this@MainActivity).apply {
                text = "2-guruhda '📊 Tahlil' Topic (kunlik/haftalik/oylik)"
                isChecked = store.analyticsEnabled
            }
            addView(analyticsCb)

            fun save(): Boolean {
                val t = token.text.toString().trim()
                val c = chat.text.toString().trim()
                val g2 = group2.text.toString().trim()
                val u = user.text.toString().trim()
                val ct = normalizeTopicIdInput(callTopic.text.toString())
                val d = drive.text.toString().trim()

                if (t.isNotEmpty() && c.isEmpty() && g2.isEmpty()) {
                    toast("Telegram Token va kamida bitta Guruh ID kiritilishi kerak")
                    return false
                }
                if (t.isEmpty() && (c.isNotEmpty() || g2.isNotEmpty())) {
                    toast("Guruh ID uchun Bot Token ham kiritilishi kerak")
                    return false
                }
                if (t.isEmpty() && d.isEmpty()) {
                    toast("Telegram yoki Google Drive ma'lumotlarini kiriting")
                    return false
                }
                if (c.isNotEmpty() && c.toLongOrNull() == null) {
                    toast("1-guruh ID raqam bo'lishi kerak")
                    return false
                }
                if (g2.isNotEmpty() && g2.toLongOrNull() == null) {
                    toast("2-guruh ID raqam bo'lishi kerak")
                    return false
                }
                if (g2.isNotEmpty() && c.isNotEmpty() && g2 == c) {
                    toast("2-guruh ID 1-guruh ID dan farq qilishi kerak")
                    return false
                }
                if (u.isNotEmpty() && u.toLongOrNull() == null) {
                    toast("Shaxsiy Telegram ID raqam bo'lishi kerak")
                    return false
                }
                if (ct.isNotEmpty() && (ct.toLongOrNull() == null || ct.toLong() <= 0L)) {
                    toast("Qo'ng'iroqlar Topic ID musbat raqam bo'lishi kerak (yoki bo'sh qoldiring)")
                    return false
                }
                if (d.isNotEmpty() && !d.startsWith("https://", ignoreCase = true)) {
                    toast("Google Drive URL https:// bilan boshlanishi kerak")
                    return false
                }

                if (t.isNotEmpty()) store.setSecret("token", t) else store.removeSecret("token")
                if (c.isNotEmpty()) store.setSecret("chat_id", c) else store.removeSecret("chat_id")
                if (g2.isNotEmpty()) store.setSecret("group2_chat_id", g2) else store.removeSecret("group2_chat_id")
                if (u.isNotEmpty()) store.setSecret("user_id", u) else store.removeSecret("user_id")
                if (ct.isNotEmpty()) {
                    store.setSecret("call_topic_id", ct)
                    if (ct != callTopic.text.toString().trim()) {
                        callTopic.setText(ct)
                    }
                } else {
                    store.removeSecret("call_topic_id")
                }
                if (d.isNotEmpty()) store.setSecret("drive_url", d) else store.removeSecret("drive_url")

                store.folder = folder.text.toString().trim().ifEmpty { "Recordings/Call" }
                store.useTopics = topicsCb.isChecked
                store.callLogEnabled = callLogCb.isChecked
                store.analyticsEnabled = analyticsCb.isChecked
                return true
            }

            button("Saqlash") {
                if (save()) {
                    if (store.enabled) Jobs.enable(this@MainActivity)
                    refreshStatus()
                    toast("Saqlandi")
                }
            }

            button("Test xabar yuborish") {
                if (!save()) return@button
                val t = store.secret("token")
                val c = store.secret("chat_id")
                val g2 = store.secret("group2_chat_id")
                if (t.isNullOrBlank() || (c.isNullOrBlank() && g2.isNullOrBlank())) {
                    toast("Avval Bot Token va Guruh ID ni kiriting")
                    return@button
                }
                val ct = store.secret("call_topic_id")?.toLongOrNull()?.takeIf { it > 0L }
                Thread {
                    val parts = ArrayList<String>()
                    if (!c.isNullOrBlank()) {
                        try {
                            Telegram.sendMessage(t, c, "✅ DriveSync ulandi.", ct)
                            parts.add(if (ct != null) "1-guruh Topic #$ct ga yuborildi" else "1-guruh General ga yuborildi")
                        } catch (e: Exception) {
                            parts.add("1-guruh xato: ${(e.message ?: "Noma'lum").replace(t, "***")}")
                        }
                    }
                    if (!g2.isNullOrBlank()) {
                        try {
                            Telegram.sendMessage(t, g2, "✅ DriveSync 2-guruh ulandi.")
                            parts.add("2-guruhga yuborildi")
                        } catch (e: Exception) {
                            parts.add("2-guruh xato: ${(e.message ?: "Noma'lum").replace(t, "***")}")
                        }
                    }
                    val r = parts.joinToString("\n")
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) toast(r)
                    }
                }.start()
            }

            button("Tahlilni hozir yuborish (2-guruh)") {
                if (!save()) return@button
                if (store.secret("token").isNullOrBlank() || store.secret("group2_chat_id").isNullOrBlank()) {
                    toast("Avval Bot Token va 2-guruh Chat ID ni kiriting")
                    return@button
                }
                if (analyticsSendActive) {
                    toast("Tahlil yuborilmoqda, kuting...")
                    return@button
                }
                val options = arrayOf(
                    "Bugungi tahlil",
                    "Kechagi (kunlik) tahlil",
                    "Shu haftalik tahlil",
                    "O'tgan haftalik tahlil",
                    "Shu oylik tahlil",
                    "O'tgan oylik tahlil",
                    "Barchasi (Kunlik + Haftalik + Oylik)"
                )
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Qaysi tahlilni yuboramiz?")
                    .setItems(options) { _, which ->
                        val types = when (which) {
                            0 -> listOf(AnalyticsSync.ReportType.TODAY)
                            1 -> listOf(AnalyticsSync.ReportType.YESTERDAY)
                            2 -> listOf(AnalyticsSync.ReportType.THIS_WEEK)
                            3 -> listOf(AnalyticsSync.ReportType.LAST_WEEK)
                            4 -> listOf(AnalyticsSync.ReportType.THIS_MONTH)
                            5 -> listOf(AnalyticsSync.ReportType.LAST_MONTH)
                            else -> listOf(
                                AnalyticsSync.ReportType.YESTERDAY,
                                AnalyticsSync.ReportType.LAST_WEEK,
                                AnalyticsSync.ReportType.LAST_MONTH
                            )
                        }
                        analyticsSendActive = true
                        toast("Tahlil tayyorlanmoqda...")
                        Thread {
                            val res = try {
                                AnalyticsSync.sendManual(applicationContext, types)
                            } catch (e: Exception) {
                                "Tahlil xatosi: ${e.message}"
                            } finally {
                                analyticsSendActive = false
                            }
                            runOnUiThread {
                                if (!isFinishing && !isDestroyed) {
                                    refreshStatus()
                                    toast(res)
                                }
                            }
                        }.start()
                    }
                    .setNegativeButton("Bekor qilish", null)
                    .show()
            }

            section("3. Ruxsatlar va Orqa fon (Har 20 daqiqada jim)")
            button("1) Fayllarga ruxsat berish") { openAllFilesSettings() }
            button("2) Batareya sozlamasi (Cheklanmagan qiling)") {
                suppressNextLock = true
                try {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                } catch (_: Exception) {
                    try {
                        startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:$packageName")
                            )
                        )
                    } catch (_: Exception) {
                        toast("Sozlamalarni ochib bo'lmadi")
                    }
                }
            }
            button("3) Qo'ng'iroqlar jurnaliga ruxsat berish") {
                suppressNextLock = true
                callLogPermissionLauncher.launch(Manifest.permission.READ_CALL_LOG)
            }

            val auto = SwitchCompat(this@MainActivity).apply {
                text = "Avtomatik yuborish (har 20 daqiqada jim)"
                isChecked = store.enabled
                setPadding(0, dp(8), 0, dp(8))
            }
            addView(auto)
            var revertingAuto = false
            auto.setOnCheckedChangeListener { _, on ->
                if (revertingAuto) return@setOnCheckedChangeListener
                if (on) {
                    if (!save()) {
                        revertingAuto = true
                        auto.isChecked = false
                        revertingAuto = false
                        return@setOnCheckedChangeListener
                    }
                    if (!Environment.isExternalStorageManager()) {
                        toast("Avval fayllarga ruxsat bering")
                        revertingAuto = true
                        auto.isChecked = false
                        revertingAuto = false
                        return@setOnCheckedChangeListener
                    }
                    if (store.callLogEnabled && !hasCallLogPermission()) {
                        toast("Eslatma: Qo'ng'iroqlar jurnali uchun 3-ruxsatni ham bering")
                    }
                    store.enabled = true
                    Jobs.enable(this@MainActivity)
                } else {
                    store.enabled = false
                    Jobs.disable(this@MainActivity)
                }
                refreshStatus()
            }

            lateinit var scanBtn: Button
            scanBtn = button("Hozir skanerlash va yuborish", Color.parseColor("#1565C0")) {
                if (manualSyncActive) {
                    FileSync.stop()
                    CallLogSync.stop()
                    AnalyticsSync.stop()
                    scanBtn.isEnabled = false
                    scanBtn.text = "To'xtatilmoqda..."
                    return@button
                }
                if (!save()) return@button
                if (!Environment.isExternalStorageManager()) {
                    toast("Avval fayllarga ruxsat bering")
                    return@button
                }
                manualSyncActive = true
                scanBtn.text = "Yuklashni to'xtatish (Stop)"
                scanBtn.setBackgroundColor(Color.parseColor("#D32F2F"))
                toast("Skanerlash boshlandi...")

                val ticker = object : Runnable {
                    override fun run() {
                        if (manualSyncActive) {
                            refreshStatus()
                            uiHandler.postDelayed(this, 2000L)
                        }
                    }
                }
                uiHandler.postDelayed(ticker, 1500L)

                Thread {
                    try {
                        try {
                            FileSync.run(applicationContext)
                        } catch (e: Exception) {
                            store.lastError = "Audio xato: ${e.message}"
                        }
                        if (!FileSync.isCancelled()) {
                            try {
                                CallLogSync.run(applicationContext)
                            } catch (e: Exception) {
                                store.lastCallError = "Jurnal xato: ${e.message}"
                            }
                        }
                        if (!FileSync.isCancelled()) {
                            try {
                                AnalyticsSync.runAuto(applicationContext)
                            } catch (e: Exception) {
                                store.lastAnalyticsError = "Tahlil xato: ${e.message}"
                            }
                        }
                    } finally {
                        runOnUiThread {
                            manualSyncActive = false
                            uiHandler.removeCallbacks(ticker)
                            if (!isFinishing && !isDestroyed) {
                                scanBtn.isEnabled = true
                                scanBtn.text = "Hozir skanerlash va yuborish"
                                scanBtn.setBackgroundColor(Color.parseColor("#1565C0"))
                                refreshStatus()
                                toast("Tekshiruv tugadi")
                            }
                        }
                    }
                }.start()
            }
            if (manualSyncActive) {
                scanBtn.text = "Yuklashni to'xtatish (Stop)"
                scanBtn.setBackgroundColor(Color.parseColor("#D32F2F"))
            }

            button("Holatni yangilash") { refreshStatus() }

            section("4. Xavfsizlik (Parol)")
            if (biometricAvailable()) {
                val bio = SwitchCompat(this@MainActivity).apply {
                    text = "Barmoq izi bilan kirish"
                    isChecked = store.biometric
                    setPadding(0, dp(6), 0, dp(6))
                }
                addView(bio)
                bio.setOnCheckedChangeListener { _, on -> store.biometric = on }
            }

            button("Parolni o'zgartirish") { showSetPasswordScreen(requireCurrent = true) }
            button("Hozir qulflash") {
                unlocked = false
                showEntry()
            }

            refreshStatus()
        }
    }
}
