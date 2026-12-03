package com.drivesync.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.drivesync.app.service.AudioSyncForegroundService
import com.drivesync.app.utils.PrefManager
import com.drivesync.app.worker.SyncWorker

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == "android.intent.action.QUICKBOOT_POWERON"
        ) {
            val prefManager = PrefManager(context)
            Log.d("BootReceiver", "Telefon yoqildi. Xizmat holati: ${prefManager.isServiceRunning}")

            if (prefManager.isServiceRunning && prefManager.isConfigured()) {
                // Android 14/15 da Boot dan FGS cheklansa ham WorkManager albatta ishga tushadi
                SyncWorker.schedule(context, prefManager.intervalMinutes)

                val serviceIntent = Intent(context, AudioSyncForegroundService::class.java).apply {
                    action = AudioSyncForegroundService.ACTION_START
                }

                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(serviceIntent)
                    } else {
                        context.startService(serviceIntent)
                    }
                } catch (e: Exception) {
                    Log.w("BootReceiver", "Boot vaqtida ForegroundService cheklandi, WorkManager faol qoldi", e)
                }
            }
        }
    }
}
