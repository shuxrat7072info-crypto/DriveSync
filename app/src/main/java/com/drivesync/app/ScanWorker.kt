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
    override fun doWork(): Result {
        return try {
            val retryAudio = FileSync.run(applicationContext)
            val retryCalls = CallLogSync.run(applicationContext)
            if (retryAudio || retryCalls) Result.retry() else Result.success()
        } catch (e: Exception) {
            Store(applicationContext).lastError = "Kutilmagan xato: ${e.message}"
            Result.success()
        }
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
        WorkManager.getInstance(ctx.applicationContext).cancelUniqueWork(PERIODIC_NAME)
    }
}
