package com.drivesync.app.receiver

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.drivesync.app.utils.PrefManager
import com.drivesync.app.worker.SyncWorker

class SilentAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val prefManager = PrefManager(context)
        if (!prefManager.isServiceRunning || !prefManager.isConfigured() || !prefManager.silentMode) {
            return
        }

        Log.d("SilentAlarmReceiver", "Jim rejim taymeri ishladi — orqa fon skaneri chaqirilmoqda")
        SyncWorker.runOnceNow(context)
        scheduleNext(context, prefManager.intervalMinutes)
    }

    companion object {
        private const val REQUEST_CODE = 2026

        private fun buildPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context.applicationContext, SilentAlarmReceiver::class.java)
            return PendingIntent.getBroadcast(
                context.applicationContext,
                REQUEST_CODE,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }

        fun scheduleNext(context: Context, intervalMinutes: Int, runImmediately: Boolean = false) {
            val safeMinutes = intervalMinutes.coerceAtLeast(10).toLong()
            val delayMillis = if (runImmediately) 1000L else safeMinutes * 60L * 1000L
            val triggerAt = SystemClock.elapsedRealtime() + delayMillis

            val alarmManager = context.applicationContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pendingIntent = buildPendingIntent(context)

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        triggerAt,
                        pendingIntent
                    )
                } else {
                    alarmManager.set(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        triggerAt,
                        pendingIntent
                    )
                }
            } catch (e: Exception) {
                Log.w("SilentAlarmReceiver", "Alarm rejalashtirishda xato", e)
            }
        }

        fun cancel(context: Context) {
            val alarmManager = context.applicationContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarmManager.cancel(buildPendingIntent(context))
        }
    }
}
