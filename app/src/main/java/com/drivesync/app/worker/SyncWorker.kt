package com.drivesync.app.worker

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.drivesync.app.utils.FileScanner
import com.drivesync.app.utils.PrefManager
import java.util.concurrent.TimeUnit

class SyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : Worker(appContext, workerParams) {

    override fun doWork(): Result {
        val prefManager = PrefManager(applicationContext)
        if (!prefManager.isServiceRunning || !prefManager.isConfigured()) {
            return Result.success()
        }

        return try {
            Log.d("SyncWorker", "Orqa fon WorkManager skaneri ishga tushdi")
            val scanner = FileScanner(applicationContext)
            scanner.scanAndSync { msg ->
                Log.d("SyncWorker", msg)
            }
            Result.success()
        } catch (e: Exception) {
            Log.e("SyncWorker", "WorkManager xatosi", e)
            Result.retry()
        }
    }

    companion object {
        private const val WORK_NAME = "DriveSyncPeriodicBackupWork"
        private const val ONE_TIME_WORK_NAME = "DriveSyncSilentOneTimeWork"

        fun schedule(context: Context, intervalMinutes: Int) {
            val safeInterval = intervalMinutes.coerceAtLeast(15).toLong()
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<SyncWorker>(safeInterval, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }

        fun runOnceNow(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                ONE_TIME_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request
            )
        }

        fun cancel(context: Context) {
            val wm = WorkManager.getInstance(context.applicationContext)
            wm.cancelUniqueWork(WORK_NAME)
            wm.cancelUniqueWork(ONE_TIME_WORK_NAME)
        }
    }
}
