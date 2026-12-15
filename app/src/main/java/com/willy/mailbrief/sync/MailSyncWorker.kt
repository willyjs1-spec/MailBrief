package com.willy.mailbrief.sync

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.willy.mailbrief.R
import com.willy.mailbrief.ServiceLocator
import com.willy.mailbrief.widget.MailBriefWidget

class MailSyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val sl = ServiceLocator.get(applicationContext)
        val settings = sl.settings.current()
        val result = try {
            val digest = sl.engine.run(notify = true)
            runCatching { sl.digestMailer.maybeSend(digest) } // daily summary e-mail over SMTP (optional)
            Result.success()
        } catch (e: Exception) {
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        } finally {
            MailBriefWidget.refreshAll(applicationContext)
        }
        // Keep the short-interval chain alive (< 15 min).
        if (inputData.getBoolean(SyncScheduler.KEY_CHAINED, false) && settings.syncEnabled && settings.intervalMinutes < 15) {
            SyncScheduler.scheduleNextChained(applicationContext, settings.intervalMinutes.toLong())
        }
        return result
    }

    /** Needed for expedited work on Android 11 and lower. */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val channelId = "sync_status"
        val nm = applicationContext.getSystemService(android.app.NotificationManager::class.java)
        if (nm.getNotificationChannel(channelId) == null) {
            nm.createNotificationChannel(android.app.NotificationChannel(channelId, "Sinkronisasi", android.app.NotificationManager.IMPORTANCE_MIN))
        }
        val n = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(R.drawable.ic_notify).setContentTitle("Memeriksa email Outlook…").setSilent(true).build()
        return ForegroundInfo(42, n)
    }
}
