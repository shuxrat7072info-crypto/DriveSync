package com.drivesync.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.drivesync.app.service.AudioSyncForegroundService
import com.drivesync.app.utils.PrefManager

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == "android.intent.action.QUICKBOOT_POWERON"
        ) {
            val prefManager = PrefManager(context)
            Log.d("BootReceiver", "Telefon yoqildi. Xizmat holati: ${prefManager.isServiceRunning}")

            if (prefManager.isServiceRunning && prefManager.isConfigured()) {
                val serviceIntent = Intent(context, AudioSyncForegroundService::class.java).apply {
                    action = AudioSyncForegroundService.ACTION_START
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(serviceIntent)
                } else {
                    context.startService(serviceIntent)
                }
            }
        }
    }
}
