package io.github.muqadarali.offlinesearch.index

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.muqadarali.offlinesearch.App
import java.util.concurrent.TimeUnit

/** WorkManager scheduling rules. All bulk work is constrained — never a polling loop. */
object Scheduler {
    const val CHANNEL = "indexing"
    private const val NOTIF_ID_PROGRESS = 41
    private const val UNIQUE_SWEEP = "ll-sweep"
    private const val UNIQUE_TEXT = "ll-text"
    private const val UNIQUE_PERIODIC = "ll-periodic"

    fun createChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Indexing", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progress of local text indexing"
                setShowBadge(false)
            },
        )
    }

    fun fgInfo(ctx: Context, done: Int, total: Int): ForegroundInfo {
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Reading text on device")
            .setContentText("$done / $total")
            .setProgress(total.coerceAtLeast(1), done, false)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return ForegroundInfo(NOTIF_ID_PROGRESS, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    fun enqueueSweep(ctx: Context, full: Boolean = false) {
        val req = OneTimeWorkRequestBuilder<SweepWorker>()
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .setInputData(androidx.work.workDataOf(SweepWorker.KEY_FULL to full))
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(UNIQUE_SWEEP, ExistingWorkPolicy.KEEP, req)
    }

    /**
     * Queue bulk text extraction. Background sweeps use [ExistingWorkPolicy.KEEP] so live changes do
     * not restart a running worker; user actions (battery toggle, manual refresh, permission grant)
     * pass [replace] = true so a pending charging-only request cannot outlive the setting change.
     */
    fun enqueueText(ctx: Context, chargingOnly: Boolean, replace: Boolean = false) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
            .setRequiresBatteryNotLow(true)
            .apply { if (chargingOnly) setRequiresCharging(true) }
            .build()
        val req = OneTimeWorkRequestBuilder<TextWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
        WorkManager.getInstance(ctx).enqueueUniqueWork(UNIQUE_TEXT, policy, req)
    }

    fun ensurePeriodic(ctx: Context) {
        val req = PeriodicWorkRequestBuilder<CatchUpWorker>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req,
        )
    }
}

/** Metadata sweep: incremental by default, full when requested. Cheap, no charging constraint. */
class SweepWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val indexer = (applicationContext as App).graph.indexer
        val full = inputData.getBoolean(KEY_FULL, false)
        return try {
            indexer.sweepAll(full = full, extractImmediately = false)
            Scheduler.enqueueText(applicationContext, chargingOnly = !(applicationContext as App).graph.prefs.ocrOnBattery)
            Result.success()
        } catch (e: Exception) {
            Log.w("OfflineSearch", "sweep failed: ${e.javaClass.simpleName}")
            Result.retry()
        }
    }

    companion object {
        const val KEY_FULL = "full"
    }
}

/**
 * Bulk text extraction. Charging-only by default (battery friendly), batteryNotLow always,
 * single-flight extraction, stops on thermal pressure. Shows a foreground progress notification.
 */
class TextWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as App
        val indexer = app.graph.indexer
        val total = indexer.pendingTextCount()
        if (total == 0) return Result.success()
        runCatching { setForeground(Scheduler.fgInfo(applicationContext, 0, total)) }
        var done = 0
        try {
            while (done < total) {
                if (Thermal.problem(applicationContext)) {
                    Log.i("OfflineSearch", "thermal pause after $done/$total")
                    return Result.retry()
                }
                val n = indexer.extractPending(BATCH) { batchDone, _ ->
                    runCatching {
                        setForeground(Scheduler.fgInfo(applicationContext, done + batchDone, total))
                    }
                }
                if (n == 0) break
                done += n
            }
            if (done < total && Thermal.problem(applicationContext)) {
                Log.i("OfflineSearch", "thermal pause after $done/$total")
                return Result.retry()
            }
            return Result.success()
        } catch (e: Exception) {
            Log.w("OfflineSearch", "text worker failed: ${e.javaClass.simpleName}")
            return Result.retry()
        }
    }

    private companion object {
        const val BATCH = 16
    }
}

/** 6-hourly cheap catch-up: metadata sweep + enqueue text work if needed. */
class CatchUpWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as App
        runCatching { app.graph.indexer.sweepAll(full = false, extractImmediately = false) }
        if (app.graph.indexer.pendingTextCount() > 0) {
            Scheduler.enqueueText(applicationContext, chargingOnly = !app.graph.prefs.ocrOnBattery)
        }
        return Result.success()
    }
}

/** Re-arm workers after reboot / app update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        Scheduler.ensurePeriodic(context)
        Scheduler.enqueueSweep(context)
    }
}
