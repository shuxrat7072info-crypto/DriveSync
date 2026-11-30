package com.drivesync.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import com.drivesync.app.databinding.ActivityMainBinding
import com.drivesync.app.service.AudioSyncForegroundService
import com.drivesync.app.utils.FileScanner
import com.drivesync.app.utils.PrefManager
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefManager: PrefManager
    private lateinit var fileScanner: FileScanner

    private val selectFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            // Ruxsatni doimiy saqlash (qayta yuklanganda ham yo'qolmasligi uchun)
            val takeFlags: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION
            contentResolver.takePersistableUriPermission(uri, takeFlags)

            prefManager.folderUri = uri.toString()
            val docDir = DocumentFile.fromTreeUri(this, uri)
            binding.tvSelectedFolder.text = "Tanlangan papka: ${docDir?.name ?: uri.path}"
            log("Papka muvaffaqiyatli tanlandi: ${docDir?.name}")
        }
    }

    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            log("Bildirishnomalarga ruxsat berildi.")
        } else {
            log("Diqqat: Bildirishnoma ruxsati berilmadi. Fon xizmati to'xtab qolishi mumkin.")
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
        // Oldingi saqlangan qiymatlarni yuklash
        binding.etBotToken.setText(prefManager.botToken)
        binding.etChatId.setText(prefManager.chatId)
        binding.etDriveUrl.setText(prefManager.driveUrl)

        if (prefManager.folderUri.isNotEmpty()) {
            val uri = Uri.parse(prefManager.folderUri)
            val docDir = DocumentFile.fromTreeUri(this, uri)
            binding.tvSelectedFolder.text = "Tanlangan: ${docDir?.name ?: uri.path}"
        }

        when (prefManager.intervalMinutes) {
            10 -> binding.rb10Min.isChecked = true
            15 -> binding.rb15Min.isChecked = true
            30 -> binding.rb30Min.isChecked = true
            else -> binding.rb15Min.isChecked = true
        }

        binding.tvLastSync.text = "Oxirgi skanerlash: ${prefManager.lastSyncTime}"

        // Papka tanlash tugmasi
        binding.btnSelectFolder.setOnClickListener {
            selectFolderLauncher.launch(null)
        }

        // Sozlamalarni saqlash tugmasi
        binding.btnSave.setOnClickListener {
            saveSettings()
            Toast.makeText(this, "Sozlamalar saqlandi!", Toast.LENGTH_SHORT).show()
            log("Sozlamalar yangilandi va saqlandi.")
        }

        // Test Sync tugmasi
        binding.btnSyncNow.setOnClickListener {
            saveSettings()
            runManualSync()
        }

        // Xizmatni yoqish/o'chirish tugmasi
        binding.btnToggleService.setOnClickListener {
            saveSettings()
            if (prefManager.isServiceRunning) {
                stopSyncService()
            } else {
                startSyncService()
            }
        }
    }

    private fun saveSettings() {
        prefManager.botToken = binding.etBotToken.text.toString().trim()
        prefManager.chatId = binding.etChatId.text.toString().trim()
        prefManager.driveUrl = binding.etDriveUrl.text.toString().trim()

        prefManager.intervalMinutes = when (binding.rgInterval.checkedRadioButtonId) {
            R.id.rb10Min -> 10
            R.id.rb15Min -> 15
            R.id.rb30Min -> 30
            else -> 15
        }
    }

    private fun runManualSync() {
        if (!prefManager.isConfigured()) {
            Toast.makeText(this, "Iltimos, avval papka va bot sozlamalarini to'ldiring!", Toast.LENGTH_LONG).show()
            return
        }

        binding.btnSyncNow.isEnabled = false
        log("Qo'lda sinov skaneri boshlandi...")

        Executors.newSingleThreadExecutor().execute {
            val result = fileScanner.scanAndSync { message ->
                runOnUiThread { log(message) }
            }

            runOnUiThread {
                binding.btnSyncNow.isEnabled = true
                binding.tvLastSync.text = "Oxirgi skanerlash: ${prefManager.lastSyncTime}"
                log(result.message)
                Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun startSyncService() {
        if (!prefManager.isConfigured()) {
            Toast.makeText(this, "Avval papka va Telegram ma'lumotlarini kiriting!", Toast.LENGTH_LONG).show()
            return
        }

        checkBatteryOptimization()

        val serviceIntent = Intent(this, AudioSyncForegroundService::class.java).apply {
            action = AudioSyncForegroundService.ACTION_START
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }

        prefManager.isServiceRunning = true
        updateServiceStatusUI()
        log("Avtomatik fon xizmati yoqildi (Oraliq: ${prefManager.intervalMinutes} daqiqa).")
    }

    private fun stopSyncService() {
        val serviceIntent = Intent(this, AudioSyncForegroundService::class.java).apply {
            action = AudioSyncForegroundService.ACTION_STOP
        }
        startService(serviceIntent)

        prefManager.isServiceRunning = false
        updateServiceStatusUI()
        log("Avtomatik xizmat to'xtatildi.")
    }

    private fun updateServiceStatusUI() {
        if (prefManager.isServiceRunning) {
            binding.tvServiceStatus.text = "Xizmat faol: Har ${prefManager.intervalMinutes} daqiqada yangi .m4a fayllar skanerlanmoqda"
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
        // Android 13+ Notification permission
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
        // Samsung One UI uchun batareya tejash cheklovidan chiqarish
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
        binding.tvLogs.text = newLog.take(1500)
    }
}
