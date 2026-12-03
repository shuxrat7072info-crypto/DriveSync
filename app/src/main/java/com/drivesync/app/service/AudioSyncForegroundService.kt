package com.drivesync.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.drivesync.app.MainActivity
import com.drivesync.app.receiver.SilentAlarmReceiver
import com.drivesync.app.utils.FileScanner
import com.drivesync.app.utils.PrefManager
import com.drivesync.app.worker.SyncWorker
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class AudioSyncForegroundService : Service() {

    private val CHANNEL_ID = "DriveSync_Service_Channel_v2"
    private val NOTIFICATION_ID = 1001

    private lateinit var prefManager: PrefManager
    private lateinit var fileScanner: FileScanner
    private var scheduler: ScheduledExecutorService? = null
    private var scheduledTask: ScheduledFuture<*>? = null
    private var manualExecutor = Executors.newSingleThreadExecutor()
    private var wakeLock: PowerManager.WakeLock? = null

    companion object {
        const val ACTION_START = "ACTION_START"
        const val ACTION_STOP = "ACTION_STOP"
        const val ACTION_TRIGGER_NOW = "ACTION_TRIGGER_NOW"
    }

    override fun onCreate() {
        super.onCreate()
        prefManager = PrefManager(this)
        fileScanner = FileScanner(this)

        createNotificationChannel()

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "DriveSync::ForegroundServiceWakeLock"
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START

        when (action) {
            ACTION_STOP -> {
                stopForegroundServiceExplicitly()
                return START_NOT_STICKY
            }
            ACTION_TRIGGER_NOW -> {
                startForeground(NOTIFICATION_ID, buildNotification("Qo'lda sinxronizatsiya boshlandi..."))
                manualExecutor.execute { runSyncOnce() }
            }
            ACTION_START -> {
                startForeground(NOTIFICATION_ID, buildNotification("Orqa fonda faol (har ${prefManager.intervalMinutes} daqiqa)"))
                prefManager.isServiceRunning = true
                SyncWorker.schedule(this, prefManager.intervalMinutes)
                schedulePeriodicScan()
            }
        }

        return START_STICKY
    }

    private fun schedulePeriodicScan() {
        stopScheduler()
        scheduler = Executors.newSingleThreadScheduledExecutor()

        val intervalMinutes = prefManager.intervalMinutes.coerceAtLeast(10).toLong()
        Log.d("AudioSyncService", "Skanerlash har $intervalMinutes daqiqaga rejalashtirildi")

        scheduledTask = scheduler?.scheduleWithFixedDelay({
            runSyncOnce()
        }, 0, intervalMinutes, TimeUnit.MINUTES)
    }

    private fun runSyncOnce() {
        try {
            wakeLock?.acquire(5 * 60 * 1000L)

            updateNotification("Tekshirilmoqda...")
            val result = fileScanner.scanAndSync { progressMsg ->
                Log.d("AudioSyncService", progressMsg)
            }

            updateNotification(result.message)
        } catch (e: Exception) {
            Log.e("AudioSyncService", "Skanerlashda xatolik", e)
            updateNotification("Xatolik: ${e.localizedMessage}")
        } finally {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val notificationIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, notificationIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, AudioSyncForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DriveSync")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "To'xtatish", stopPendingIntent)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    private fun updateNotification(statusText: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(statusText))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "DriveSync Fon Xizmati (Jim)",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "Ovozli xabarlarni jim sinxronizatsiya qilish"
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun stopScheduler() {
        scheduledTask?.cancel(true)
        scheduler?.shutdownNow()
        scheduledTask = null
        scheduler = null
    }

    private fun cleanupResources() {
        stopScheduler()
        manualExecutor.shutdownNow()
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
    }

    private fun stopForegroundServiceExplicitly() {
        prefManager.isServiceRunning = false
        FileScanner.cancelCurrentScan()
        SilentAlarmReceiver.cancel(this)
        SyncWorker.cancel(this)
        cleanupResources()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        cleanupResources()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
