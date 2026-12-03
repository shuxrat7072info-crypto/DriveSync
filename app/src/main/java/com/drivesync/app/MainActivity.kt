package com.drivesync.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import com.drivesync.app.databinding.ActivityMainBinding
import com.drivesync.app.network.TelegramUploader
import com.drivesync.app.receiver.SilentAlarmReceiver
import com.drivesync.app.service.AudioSyncForegroundService
import com.drivesync.app.utils.CryptoHelper
import com.drivesync.app.utils.FileScanner
import com.drivesync.app.utils.PrefManager
import com.drivesync.app.worker.SyncWorker
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefManager: PrefManager
    private lateinit var fileScanner: FileScanner
    @Volatile
    private var isManualSyncRunning = false

    // App Lock holati
    private var isSessionUnlocked = false
    private var suppressNextLock = false
    private var backgroundedAtMs = 0L
    private var failedAttempts = 0
    private var lockoutUntilMs = 0L

    // Telegram OTP tiklash holati (faqat xotirada, 5 daqiqa amal qiladi)
    private var pendingOtpCode: String? = null
    private var pendingOtpExpiresAtMs = 0L
    private var pendingOtpAttempts = 0

    private val selectFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            val takeFlags: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION
            contentResolver.takePersistableUriPermission(uri, takeFlags)

            prefManager.folderUri = uri.toString()
            val displayPath = formatFolderDisplay(uri)
            binding.tvSelectedFolder.text = "Tanlangan papka: $displayPath"
            log("Papka muvaffaqiyatli tanlandi: $displayPath")
        }
    }

    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            log("Bildirishnomalarga ruxsat berildi.")
        } else {
            log("Diqqat: Bildirishnoma ruxsati berilmadi.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefManager = PrefManager(this)
        fileScanner = FileScanner(this)

        initViews()
        initLockViews()
        requestPermissionsIfNeeded()
        updateServiceStatusUI()
        updateLockSettingsUI()

        if (savedInstanceState != null) {
            isSessionUnlocked = savedInstanceState.getBoolean("session_unlocked", false)
        }

        if (prefManager.isAppLockEnabled() && !isSessionUnlocked) {
            showLockScreen(triggerBiometric = true)
        } else {
            isSessionUnlocked = true
            hideLockScreen()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("session_unlocked", isSessionUnlocked)
    }

    override fun onStart() {
        super.onStart()
        if (prefManager.isAppLockEnabled()) {
            val elapsed = if (backgroundedAtMs > 0L) System.currentTimeMillis() - backgroundedAtMs else Long.MAX_VALUE
            if (!isSessionUnlocked || (!suppressNextLock && backgroundedAtMs > 0L && elapsed > 10_000L)) {
                isSessionUnlocked = false
                showLockScreen(triggerBiometric = true)
            }
        }
        suppressNextLock = false
        backgroundedAtMs = 0L
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !suppressNextLock && prefManager.isAppLockEnabled()) {
            backgroundedAtMs = System.currentTimeMillis()
        }
    }

    override fun onResume() {
        super.onResume()
        updateServiceStatusUI()
        updateLockSettingsUI()
    }

    private fun formatFolderDisplay(uri: Uri): String {
        return try {
            val docId = DocumentsContract.getTreeDocumentId(uri)
            if (docId.startsWith("primary:")) {
                docId.removePrefix("primary:").ifBlank { "Ichki xotira" }
            } else {
                docId
            }
        } catch (_: Exception) {
            DocumentFile.fromTreeUri(this, uri)?.name ?: uri.path ?: "Tanlangan"
        }
    }

    private fun initViews() {
        binding.etBotToken.setText(prefManager.botToken)
        binding.etChatId.setText(prefManager.chatId)
        binding.cbEnableTopics.isChecked = prefManager.enableTopics
        binding.cbSilentMode.isChecked = prefManager.silentMode
        binding.cbBiometric.isChecked = prefManager.biometricEnabled
        binding.etDriveUrl.setText(prefManager.driveUrl)
        binding.tvSelectedDate.text = "Tanlangan sana: ${prefManager.filterStartDateStr}"

        if (prefManager.folderUri.isNotEmpty()) {
            val uri = Uri.parse(prefManager.folderUri)
            binding.tvSelectedFolder.text = "Tanlangan: ${formatFolderDisplay(uri)}"
        }

        when (prefManager.intervalMinutes) {
            10 -> binding.rb10Min.isChecked = true
            15 -> binding.rb15Min.isChecked = true
            30 -> binding.rb30Min.isChecked = true
            else -> binding.rb15Min.isChecked = true
        }

        binding.tvLastSync.text = "Oxirgi skanerlash: ${prefManager.lastSyncTime}"

        binding.btnSelectFolder.setOnClickListener {
            suppressNextLock = true
            selectFolderLauncher.launch(null)
        }

        binding.btnSelectDate.setOnClickListener {
            showDatePicker()
        }

        binding.btnClearDate.setOnClickListener {
            prefManager.filterStartDateMillis = 0L
            prefManager.filterStartDateStr = "Barcha sanalar (cheklovsiz)"
            binding.tvSelectedDate.text = "Tanlangan sana: Barcha sanalar (cheklovsiz)"
            log("Sana filtri olib tashlandi: barcha sanadagi ovozlar yuboriladi.")
            Toast.makeText(this, "Barcha sanalar tanlandi!", Toast.LENGTH_SHORT).show()
        }

        binding.btnSave.setOnClickListener {
            saveSettings()
            if (prefManager.isServiceRunning && prefManager.isConfigured()) {
                applyRunningServiceMode()
                updateServiceStatusUI()
            }
            Toast.makeText(this, "Sozlamalar saqlandi!", Toast.LENGTH_SHORT).show()
            log("Sozlamalar yangilandi va saqlandi.")
        }

        binding.btnSyncNow.setOnClickListener {
            if (isManualSyncRunning) {
                FileScanner.cancelCurrentScan()
                binding.btnSyncNow.isEnabled = false
                binding.btnSyncNow.text = "To'xtatilmoqda..."
                log("Yuklashni to'xtatish so'rovi yuborildi...")
            } else {
                saveSettings()
                ensureFullStorageAccessThen { runManualSync() }
            }
        }

        binding.btnToggleService.setOnClickListener {
            saveSettings()
            if (prefManager.isServiceRunning) {
                stopSyncService()
            } else {
                ensureFullStorageAccessThen { startSyncService() }
            }
        }

        binding.cbBiometric.setOnCheckedChangeListener { _, isChecked ->
            prefManager.biometricEnabled = isChecked
        }

        binding.btnSetPassword.setOnClickListener {
            showSetPasswordDialog(requireCurrent = prefManager.isAppLockEnabled())
        }

        binding.btnRemovePassword.setOnClickListener {
            showRemovePasswordDialog()
        }
    }

    // ==================== APP LOCK VA TIKLASH ====================

    private fun initLockViews() {
        binding.btnUnlock.setOnClickListener { attemptPasswordUnlock() }
        binding.etUnlockPassword.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                attemptPasswordUnlock()
                true
            } else {
                false
            }
        }
        binding.btnUnlockBiometric.setOnClickListener { launchBiometricPrompt() }
        binding.btnForgotPassword.setOnClickListener { showForgotPasswordDialog() }
    }

    private fun showLockScreen(triggerBiometric: Boolean) {
        binding.mainScrollView.visibility = View.GONE
        binding.lockOverlay.visibility = View.VISIBLE
        binding.etUnlockPassword.setText("")
        binding.tvLockError.visibility = View.GONE

        val canUseBio = prefManager.biometricEnabled && isBiometricAvailable()
        binding.btnUnlockBiometric.visibility = if (canUseBio) View.VISIBLE else View.GONE

        if (triggerBiometric && canUseBio) {
            launchBiometricPrompt()
        }
    }

    private fun hideLockScreen() {
        binding.lockOverlay.visibility = View.GONE
        binding.mainScrollView.visibility = View.VISIBLE
        binding.tvLockError.visibility = View.GONE
        binding.etUnlockPassword.setText("")
    }

    private fun attemptPasswordUnlock() {
        val now = System.currentTimeMillis()
        if (now < lockoutUntilMs) {
            val secLeft = ((lockoutUntilMs - now) / 1000L).coerceAtLeast(1L)
            showLockError("Ko'p noto'g'ri urinish! $secLeft soniya kuting.")
            return
        }

        val input = binding.etUnlockPassword.text.toString()
        if (input.isEmpty()) {
            showLockError("Parolni kiriting!")
            return
        }

        if (CryptoHelper.verifySecret(input, prefManager.appLockHash)) {
            failedAttempts = 0
            lockoutUntilMs = 0L
            isSessionUnlocked = true
            hideLockScreen()
        } else {
            failedAttempts++
            if (failedAttempts >= 5) {
                lockoutUntilMs = now + 30_000L
                failedAttempts = 0
                showLockError("5 marta noto'g'ri parol! 30 soniya kuting.")
            } else {
                showLockError("Parol noto'g'ri! (${5 - failedAttempts} ta urinish qoldi)")
            }
        }
    }

    private fun showLockError(msg: String) {
        binding.tvLockError.text = msg
        binding.tvLockError.visibility = View.VISIBLE
    }

    private fun isBiometricAvailable(): Boolean {
        val manager = BiometricManager.from(this)
        val res = manager.canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK
        )
        return res == BiometricManager.BIOMETRIC_SUCCESS
    }

    private fun launchBiometricPrompt() {
        if (!isBiometricAvailable()) return
        suppressNextLock = true
        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(this, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                super.onAuthenticationSucceeded(result)
                suppressNextLock = false
                failedAttempts = 0
                isSessionUnlocked = true
                hideLockScreen()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                super.onAuthenticationError(errorCode, errString)
                suppressNextLock = false
            }

            override fun onAuthenticationFailed() {
                super.onAuthenticationFailed()
            }
        })

        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("DriveSync")
            .setSubtitle("Ilovani ochish uchun barmoq izini bosing")
            .setNegativeButtonText("Parol bilan ochish")
            .build()

        prompt.authenticate(info)
    }

    private fun updateLockSettingsUI() {
        if (prefManager.isAppLockEnabled()) {
            binding.tvLockStatus.text = "Holat: Parol himoyasi YOQILGAN ✅"
            binding.tvLockStatus.setTextColor(ContextCompat.getColor(this, R.color.accent))
            binding.btnSetPassword.text = "Parolni o'zgartirish"
            binding.btnRemovePassword.visibility = View.VISIBLE
            binding.cbBiometric.visibility = if (isBiometricAvailable()) View.VISIBLE else View.GONE
        } else {
            binding.tvLockStatus.text = "Holat: Parol o'rnatilmagan"
            binding.tvLockStatus.setTextColor(ContextCompat.getColor(this, R.color.text_sub))
            binding.btnSetPassword.text = "Parol o'rnatish"
            binding.btnRemovePassword.visibility = View.GONE
            binding.cbBiometric.visibility = View.GONE
        }
    }

    private fun showSetPasswordDialog(requireCurrent: Boolean) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 24, 50, 12)
        }

        val etCurrent = if (requireCurrent) {
            EditText(this).apply {
                hint = "Hozirgi parol"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                layout.addView(this)
            }
        } else null

        val etNew = EditText(this).apply {
            hint = "Yangi parol (kamida 4 belgi)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val etConfirm = EditText(this).apply {
            hint = "Yangi parolni takrorlang"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        layout.addView(etNew)
        layout.addView(etConfirm)

        AlertDialog.Builder(this)
            .setTitle(if (requireCurrent) "Parolni o'zgartirish" else "Yangi parol o'rnatish")
            .setView(layout)
            .setPositiveButton("Saqlash") { _, _ ->
                if (etCurrent != null && !CryptoHelper.verifySecret(etCurrent.text.toString(), prefManager.appLockHash)) {
                    Toast.makeText(this, "Hozirgi parol noto'g'ri!", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val newPass = etNew.text.toString()
                val confirmPass = etConfirm.text.toString()
                if (newPass.length < 4) {
                    Toast.makeText(this, "Parol kamida 4 ta belgidan iborat bo'lsin!", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                if (newPass != confirmPass) {
                    Toast.makeText(this, "Parollar mos kelmadi!", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }

                val backupCode = CryptoHelper.generateBackupCode()
                prefManager.appLockHash = CryptoHelper.hashSecret(newPass)
                prefManager.recoveryCodeHash = CryptoHelper.hashSecret(backupCode)
                isSessionUnlocked = true
                updateLockSettingsUI()
                hideLockScreen()
                log("Ilova uchun yangi parol himoyasi o'rnatildi.")
                showBackupCodeDialog(backupCode)
            }
            .setNegativeButton("Bekor qilish", null)
            .show()
    }

    private fun showBackupCodeDialog(backupCode: String) {
        AlertDialog.Builder(this)
            .setTitle("Zaxira tiklash kodi (Saqlab qo'ying!)")
            .setMessage(
                "Agar parolingizni unutib qo'ysangiz, internetsiz ham parolni tiklash uchun quyidagi maxfiy zaxira kodidan foydalanishingiz mumkin:\n\n" +
                    "🔑  $backupCode\n\n" +
                    "Uni xavfsiz joyga yozib oling (yoki nusxalab saqlang)."
            )
            .setPositiveButton("Nusxalash") { _, _ ->
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("DriveSync Recovery Code", backupCode))
                Toast.makeText(this, "Zaxira kodi nusxalandi!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Yopish", null)
            .show()
    }

    private fun showRemovePasswordDialog() {
        val input = EditText(this).apply {
            hint = "Hozirgi parolni kiriting"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val container = LinearLayout(this).apply {
            setPadding(50, 24, 50, 12)
            addView(input)
        }

        AlertDialog.Builder(this)
            .setTitle("Parolni o'chirish")
            .setView(container)
            .setPositiveButton("O'chirish") { _, _ ->
                if (CryptoHelper.verifySecret(input.text.toString(), prefManager.appLockHash)) {
                    prefManager.appLockHash = ""
                    prefManager.recoveryCodeHash = ""
                    updateLockSettingsUI()
                    Toast.makeText(this, "Ilova paroli o'chirildi!", Toast.LENGTH_SHORT).show()
                    log("Ilova parol himoyasi o'chirildi.")
                } else {
                    Toast.makeText(this, "Parol noto'g'ri!", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Bekor qilish", null)
            .show()
    }

    private fun showForgotPasswordDialog() {
        val options = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()

        if (prefManager.isTelegramConfigured()) {
            options.add("1. Telegramga tiklash kodi yuborish (Internet orqali)")
            actions.add { sendTelegramRecoveryOtp() }
        }
        if (prefManager.recoveryCodeHash.isNotEmpty()) {
            options.add("${options.size + 1}. Zaxira tiklash kodini kiritish (Internetsiz)")
            actions.add { showBackupCodeVerifyDialog() }
        }
        options.add("${options.size + 1}. Yordam (Ikkalasi ham yo'q bo'lsa)")
        actions.add {
            AlertDialog.Builder(this)
                .setTitle("To'liq tiklash")
                .setMessage(
                    "Agar Telegram ulanmagan va zaxira kodi ham saqlanmagan bo'lsa, oxirgi chora:\n\n" +
                        "Telefon Sozlamalari -> Ilovalar -> DriveSync -> Xotira -> 'Ma'lumotlarni tozalash' (Очистить данные).\n\n" +
                        "Shundan so'ng ilova parolsiz yangidek ochiladi (sozlamalarni qaytadan kiritish kerak bo'ladi)."
                )
                .setPositiveButton("Tushunarli", null)
                .show()
        }

        AlertDialog.Builder(this)
            .setTitle("Parolni tiklash")
            .setItems(options.toTypedArray()) { _, which ->
                actions[which].invoke()
            }
            .setNegativeButton("Yopish", null)
            .show()
    }

    private fun sendTelegramRecoveryOtp() {
        val otp = CryptoHelper.generateNumericOtp(6)
        pendingOtpCode = otp
        pendingOtpExpiresAtMs = System.currentTimeMillis() + 5 * 60 * 1000L
        pendingOtpAttempts = 0

        Toast.makeText(this, "Telegramga kod yuborilmoqda...", Toast.LENGTH_SHORT).show()

        Executors.newSingleThreadExecutor().execute {
            val uploader = TelegramUploader()
            val msg = "🔐 DriveSync parolni tiklash kodi: $otp\n⏱ Kod 5 daqiqa amal qiladi."
            val res = uploader.sendMessage(prefManager.botToken, prefManager.chatId, msg)

            runOnUiThread {
                if (res.isSuccess) {
                    Toast.makeText(this, "Kod Telegramingizga yuborildi!", Toast.LENGTH_SHORT).show()
                    showOtpVerifyDialog()
                } else {
                    pendingOtpCode = null
                    Toast.makeText(
                        this,
                        "Telegramga yuborib bo'lmadi: ${res.exceptionOrNull()?.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showOtpVerifyDialog() {
        val input = EditText(this).apply {
            hint = "6 xonali Telegram kodini kiriting"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val container = LinearLayout(this).apply {
            setPadding(50, 24, 50, 12)
            addView(input)
        }

        AlertDialog.Builder(this)
            .setTitle("Telegram kodini tasdiqlash")
            .setMessage("Telegram botingizga (yoki guruh General bo'limiga) yuborilgan 6 xonali kodni kiriting:")
            .setView(container)
            .setPositiveButton("Tasdiqlash") { _, _ ->
                val activeOtp = pendingOtpCode
                if (activeOtp == null || System.currentTimeMillis() > pendingOtpExpiresAtMs) {
                    pendingOtpCode = null
                    Toast.makeText(this, "Kod muddati tugagan. Qaytadan yuboring!", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val entered = input.text.toString().trim()
                if (entered == activeOtp) {
                    pendingOtpCode = null
                    Toast.makeText(this, "Tasdiqlandi! Yangi parol o'rnating.", Toast.LENGTH_SHORT).show()
                    showSetPasswordDialog(requireCurrent = false)
                } else {
                    pendingOtpAttempts++
                    if (pendingOtpAttempts >= 5) {
                        pendingOtpCode = null
                        Toast.makeText(this, "Urinishlar tugadi. Yangi kod so'rang.", Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(this, "Kod noto'g'ri!", Toast.LENGTH_SHORT).show()
                        showOtpVerifyDialog()
                    }
                }
            }
            .setNegativeButton("Bekor qilish", null)
            .show()
    }

    private fun showBackupCodeVerifyDialog() {
        val input = EditText(this).apply {
            hint = "Masalan: 1234-5678"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val container = LinearLayout(this).apply {
            setPadding(50, 24, 50, 12)
            addView(input)
        }

        AlertDialog.Builder(this)
            .setTitle("Zaxira tiklash kodi")
            .setMessage("Parol o'rnatilganda berilgan zaxira kodini kiriting:")
            .setView(container)
            .setPositiveButton("Tiklash") { _, _ ->
                val entered = input.text.toString().trim()
                if (CryptoHelper.verifySecret(entered, prefManager.recoveryCodeHash)) {
                    Toast.makeText(this, "Zaxira kodi to'g'ri! Yangi parol o'rnating.", Toast.LENGTH_SHORT).show()
                    showSetPasswordDialog(requireCurrent = false)
                } else {
                    Toast.makeText(this, "Zaxira kodi noto'g'ri!", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Bekor qilish", null)
            .show()
    }

    // ==================== SOZLAMALAR VA SINXRONIZATSIYA ====================

    private fun ensureFullStorageAccessThen(onProceed: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            AlertDialog.Builder(this)
                .setTitle("Barcha fayllarga ruxsat")
                .setMessage("Samsung papkasidagi barcha audio fayllarni (10 000+ fayl bo'lsa ham) to'g'ri va to'liq o'qish uchun 'Barcha fayllarga ruxsat'ni yoqish tavsiya etiladi.")
                .setPositiveButton("Ruxsat berish") { _, _ ->
                    suppressNextLock = true
                    try {
                        val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                            data = Uri.parse("package:$packageName")
                        }
                        startActivity(intent)
                    } catch (_: Exception) {
                        startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                    }
                }
                .setNegativeButton("Davom etish") { _, _ ->
                    onProceed()
                }
                .show()
        } else {
            onProceed()
        }
    }

    private fun showDatePicker() {
        val calendar = Calendar.getInstance()
        if (prefManager.filterStartDateMillis > 0L) {
            calendar.timeInMillis = prefManager.filterStartDateMillis
        }

        val year = calendar.get(Calendar.YEAR)
        val month = calendar.get(Calendar.MONTH)
        val day = calendar.get(Calendar.DAY_OF_MONTH)

        DatePickerDialog(this, { _, selectedYear, selectedMonth, selectedDay ->
            val selectedCalendar = Calendar.getInstance().apply {
                set(Calendar.YEAR, selectedYear)
                set(Calendar.MONTH, selectedMonth)
                set(Calendar.DAY_OF_MONTH, selectedDay)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }

            val dateStr = String.format(Locale.US, "%02d.%02d.%04d", selectedDay, selectedMonth + 1, selectedYear)
            prefManager.filterStartDateMillis = selectedCalendar.timeInMillis
            prefManager.filterStartDateStr = "$dateStr dan boshlab"

            binding.tvSelectedDate.text = "Tanlangan sana: $dateStr dan boshlab"
            log("Sinxronizatsiya filtri: $dateStr dan keyingi fayllar yuboriladi.")
            Toast.makeText(this, "Tanlandi: $dateStr dan boshlab", Toast.LENGTH_SHORT).show()
        }, year, month, day).show()
    }

    private fun saveSettings() {
        prefManager.botToken = binding.etBotToken.text.toString().trim()
        prefManager.chatId = binding.etChatId.text.toString().trim()
        prefManager.enableTopics = binding.cbEnableTopics.isChecked
        prefManager.silentMode = binding.cbSilentMode.isChecked
        prefManager.biometricEnabled = binding.cbBiometric.isChecked
        prefManager.driveUrl = binding.etDriveUrl.text.toString().trim()

        prefManager.intervalMinutes = when (binding.rgInterval.checkedRadioButtonId) {
            R.id.rb10Min -> 10
            R.id.rb15Min -> 15
            R.id.rb30Min -> 30
            else -> 15
        }
    }

    private fun validateBeforeRun(): Boolean {
        if (prefManager.folderUri.isBlank()) {
            Toast.makeText(this, "Avval ovozli xabarlar papkasini tanlang!", Toast.LENGTH_LONG).show()
            return false
        }
        val halfTelegram = (prefManager.botToken.isNotBlank() && prefManager.chatId.isBlank()) ||
                (prefManager.botToken.isBlank() && prefManager.chatId.isNotBlank())
        if (halfTelegram) {
            Toast.makeText(this, "Telegram Bot Token va Chat ID ikkalasi ham kiritilishi kerak!", Toast.LENGTH_LONG).show()
            return false
        }
        if (!prefManager.isConfigured()) {
            Toast.makeText(this, "Telegram yoki Google Drive ma'lumotlarini kiriting!", Toast.LENGTH_LONG).show()
            return false
        }
        return true
    }

    private fun runManualSync() {
        if (!validateBeforeRun()) return

        isManualSyncRunning = true
        binding.btnSyncNow.text = "Yuklashni to'xtatish (Stop)"
        binding.btnSyncNow.setBackgroundColor(ContextCompat.getColor(this, R.color.danger))
        binding.btnSyncNow.setTextColor(ContextCompat.getColor(this, android.R.color.white))
        log("Qo'lda sinov skaneri boshlandi...")

        Executors.newSingleThreadExecutor().execute {
            try {
                val result = fileScanner.scanAndSync { message ->
                    runOnUiThread { log(message) }
                }

                runOnUiThread {
                    binding.tvLastSync.text = "Oxirgi skanerlash: ${prefManager.lastSyncTime}"
                    log(result.message)
                    Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show()
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    log("❌ Xatolik yuz berdi: ${t.localizedMessage}")
                }
            } finally {
                runOnUiThread {
                    isManualSyncRunning = false
                    binding.btnSyncNow.isEnabled = true
                    binding.btnSyncNow.text = "Hozir sinab ko'rish (Test Sync)"
                    binding.btnSyncNow.setBackgroundColor(ContextCompat.getColor(this, R.color.primary_dark))
                    binding.btnSyncNow.setTextColor(ContextCompat.getColor(this, android.R.color.white))
                }
            }
        }
    }

    private fun applyRunningServiceMode() {
        if (prefManager.silentMode) {
            stopService(Intent(this, AudioSyncForegroundService::class.java))
            SyncWorker.schedule(this, prefManager.intervalMinutes)
            SilentAlarmReceiver.scheduleNext(this, prefManager.intervalMinutes, runImmediately = true)
        } else {
            SilentAlarmReceiver.cancel(this)
            val serviceIntent = Intent(this, AudioSyncForegroundService::class.java).apply {
                action = AudioSyncForegroundService.ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
        }
    }

    private fun startSyncService() {
        if (!validateBeforeRun()) return

        checkBatteryOptimization()
        prefManager.isServiceRunning = true
        applyRunningServiceMode()
        updateServiceStatusUI()

        if (prefManager.silentMode) {
            log("Jim rejim yoqildi: bildirishnomasiz orqa fonda har ${prefManager.intervalMinutes} daqiqada skanerlanadi.")
        } else {
            log("Avtomatik fon xizmati yoqildi (Oraliq: ${prefManager.intervalMinutes} daqiqa).")
        }
    }

    private fun stopSyncService() {
        FileScanner.cancelCurrentScan()
        prefManager.isServiceRunning = false
        SilentAlarmReceiver.cancel(this)
        SyncWorker.cancel(this)

        stopService(Intent(this, AudioSyncForegroundService::class.java))

        updateServiceStatusUI()
        log("Avtomatik xizmat to'xtatildi.")
    }

    private fun updateServiceStatusUI() {
        if (prefManager.isServiceRunning) {
            val modeText = if (prefManager.silentMode) "Jim rejim (bildirishnomasiz)" else "Fon xizmati"
            binding.tvServiceStatus.text = "$modeText faol: Har ${prefManager.intervalMinutes} daqiqada skanerlanmoqda"
            binding.tvServiceStatus.setTextColor(ContextCompat.getColor(this, R.color.accent))
            binding.btnToggleService.text = "Avtomatik xizmatni to'xtatish"
            binding.btnToggleService.setBackgroundColor(ContextCompat.getColor(this, R.color.danger))
        } else {
            binding.tvServiceStatus.text = "Xizmat to'xtatilgan"
            binding.tvServiceStatus.setTextColor(ContextCompat.getColor(this, R.color.danger))
            binding.btnToggleService.text = "Avtomatik xizmatni ishga tushirish"
            binding.btnToggleService.setBackgroundColor(ContextCompat.getColor(this, R.color.accent))
        }
        binding.tvLastSync.text = "Oxirgi skanerlash: ${prefManager.lastSyncTime}"
    }

    private fun requestPermissionsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    @SuppressLint("BatteryLife")
    private fun checkBatteryOptimization() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!powerManager.isIgnoringBatteryOptimizations(packageName)) {
                suppressNextLock = true
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                    log("Samsung batareya tejash cheklovidan chiqarish so'ralmoqda...")
                } catch (e: Exception) {
                    suppressNextLock = false
                    log("Batareya optimizatsiyasini ochib bo'lmadi: ${e.message}")
                }
            }
        }
    }

    private fun log(message: String) {
        val currentLogs = binding.tvLogs.text.toString()
        val newLog = "> $message\n$currentLogs"
        binding.tvLogs.text = newLog.take(3500)
    }
}
