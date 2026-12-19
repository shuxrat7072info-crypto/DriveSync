package com.drivesync.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

class ScanWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun onStopped() {
        FileSync.stop()
        CallLogSync.stop()
        AnalyticsSync.stop()
        super.onStopped()
    }

    override fun doWork(): Result {
        val store = Store(applicationContext)
        val retryAudio = try {
            FileSync.run(applicationContext)
        } catch (e: Exception) {
            store.lastError = "Kutilmagan audio xato: ${e.message}"
            false
        }
        val retryCalls = if (!isStopped && store.enabled) {
            try {
                CallLogSync.run(applicationContext)
            } catch (e: Exception) {
                store.lastCallError = "Kutilmagan jurnal xato: ${e.message}"
                false
            }
        } else {
            false
        }
        val retryAnalytics = if (!isStopped && store.enabled) {
            try {
                AnalyticsSync.runAuto(applicationContext)
            } catch (e: Exception) {
                store.lastAnalyticsError = "Kutilmagan tahlil xato: ${e.message}"
                false
            }
        } else {
            false
        }
        return if (retryAudio || retryCalls || retryAnalytics) Result.retry() else Result.success()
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
                Jobs.enable(context)
            }
        }
    }
}

/** Har 20 daqiqada bildirishnomasiz jim skanerlash boshqaruvchisi. */
object Jobs {
    private const val PERIODIC_NAME = "ovoz_scan"

    private fun constraints() = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    fun enable(ctx: Context) {
        val req = PeriodicWorkRequestBuilder<ScanWorker>(20, TimeUnit.MINUTES)
            .setConstraints(constraints())
            .build()
        WorkManager.getInstance(ctx.applicationContext).enqueueUniquePeriodicWork(
            PERIODIC_NAME, ExistingPeriodicWorkPolicy.UPDATE, req
        )
    }

    fun disable(ctx: Context) {
        FileSync.stop()
        CallLogSync.stop()
        AnalyticsSync.stop()
        WorkManager.getInstance(ctx.applicationContext).cancelUniqueWork(PERIODIC_NAME)
    }
}
