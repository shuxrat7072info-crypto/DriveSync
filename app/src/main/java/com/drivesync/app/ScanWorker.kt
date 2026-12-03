package com.drivesync.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

class ScanWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        return try {
            if (FileSync.run(applicationContext)) Result.retry() else Result.success()
        } catch (e: Exception) {
            Store(applicationContext).lastError = "Kutilmagan xato: ${e.message}"
            Result.success()
        }
    }
}

/** Har 10-15 daqiqada jim ishlaydigan taymer qabul qiluvchisi. */
class SilentAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val store = Store(context)
        if (!store.enabled) return
        Jobs.runNow(context)
        Jobs.scheduleNextAlarm(context, store.intervalMinutes)
    }
}

/** Telefon qayta yonganda avtomatik skanerni tiklash. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == "android.intent.action.QUICKBOOT_POWERON"
        ) {
            val store = Store(context)
            if (store.enabled) {
                Jobs.enable(context, store.intervalMinutes)
            }
        }
    }
}

/** Orqa fonda bildirishnomasiz jim skanerlash boshqaruvchisi. */
object Jobs {
    private const val PERIODIC_NAME = "ovoz_scan"
    private const val NOW_NAME = "ovoz_scan_now"
    private const val ALARM_REQ_CODE = 3011

    private fun constraints() = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    private fun alarmIntent(ctx: Context): PendingIntent {
        val intent = Intent(ctx.applicationContext, SilentAlarmReceiver::class.java)
        return PendingIntent.getBroadcast(
            ctx.applicationContext,
            ALARM_REQ_CODE,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    fun scheduleNextAlarm(ctx: Context, intervalMinutes: Int) {
        val safeMin = intervalMinutes.coerceAtLeast(10).toLong()
        val triggerAt = SystemClock.elapsedRealtime() + safeMin * 60_000L
        val am = ctx.applicationContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, alarmIntent(ctx))
            } else {
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, alarmIntent(ctx))
            }
        } catch (_: Exception) {
        }
    }

    fun enable(ctx: Context, intervalMinutes: Int = 15) {
        val safePeriodic = intervalMinutes.coerceAtLeast(15).toLong()
        val req = PeriodicWorkRequestBuilder<ScanWorker>(safePeriodic, TimeUnit.MINUTES)
            .setConstraints(constraints())
            .build()
        WorkManager.getInstance(ctx.applicationContext).enqueueUniquePeriodicWork(
            PERIODIC_NAME, ExistingPeriodicWorkPolicy.UPDATE, req
        )
        scheduleNextAlarm(ctx, intervalMinutes)
    }

    fun disable(ctx: Context) {
        FileSync.stop()
        val wm = WorkManager.getInstance(ctx.applicationContext)
        wm.cancelUniqueWork(PERIODIC_NAME)
        wm.cancelUniqueWork(NOW_NAME)
        val am = ctx.applicationContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(alarmIntent(ctx))
    }

    fun runNow(ctx: Context) {
        val req = OneTimeWorkRequestBuilder<ScanWorker>()
            .setConstraints(constraints())
            .build()
        WorkManager.getInstance(ctx.applicationContext).enqueueUniqueWork(
            NOW_NAME, ExistingWorkPolicy.KEEP, req
        )
    }
}
