package com.drivesync.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.DatePickerDialog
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
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import com.drivesync.app.databinding.ActivityMainBinding
import com.drivesync.app.receiver.SilentAlarmReceiver
import com.drivesync.app.service.AudioSyncForegroundService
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
        requestPermissionsIfNeeded()
        updateServiceStatusUI()
    }

    override fun onResume() {
        super.onResume()
        updateServiceStatusUI()
    }

    private fun initViews() {
        binding.etBotToken.setText(prefManager.botToken)
        binding.etChatId.setText(prefManager.chatId)
        binding.cbEnableTopics.isChecked = prefManager.enableTopics
        binding.cbSilentMode.isChecked = prefManager.silentMode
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
    }

    private fun ensureFullStorageAccessThen(onProceed: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            AlertDialog.Builder(this)
                .setTitle("Barcha fayllarga ruxsat")
                .setMessage("Samsung papkasidagi barcha audio fayllarni (10 000+ fayl bo'lsa ham) to'g'ri va to'liq o'qish uchun 'Barcha fayllarga ruxsat'ni yoqish tavsiya etiladi.")
                .setPositiveButton("Ruxsat berish") { _, _ ->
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
            // Bildirishnomali ForegroundService ni to'xtatib, faqat jim orqa fon rejimga o'tamiz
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
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                    log("Samsung batareya tejash cheklovidan chiqarish so'ralmoqda...")
                } catch (e: Exception) {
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
