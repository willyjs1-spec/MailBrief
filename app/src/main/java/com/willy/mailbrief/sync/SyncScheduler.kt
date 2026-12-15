package com.willy.mailbrief.sync

import android.content.Context
import androidx.work.*
import com.willy.mailbrief.approval.ApprovalReminderWorker
import com.willy.mailbrief.data.Settings
import java.util.concurrent.TimeUnit

/**
 * Scheduler for the inbox query.
 * - Interval >= 15 min: a WorkManager periodic job (survives reboot, battery-friendly).
 * - Interval 5–14 min: WorkManager does not allow periodic jobs below 15 min, so the worker
 *   re-schedules itself as a chained one-time job after each run.
 * Android may still delay runs in Doze / Battery Saver; the widget shows the last sync time.
 */
object SyncScheduler {
    private const val PERIODIC = "mail_sync_periodic"
    private const val CHAIN = "mail_sync_chain"
    private const val NOW = "mail_sync_now"
    private const val REMINDERS = "approval_reminders"
    const val KEY_CHAINED = "chained"

    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** [userChanged] = true when the user edited the schedule (restart timers); false on app start (keep timers). */
    fun apply(context: Context, s: Settings, userChanged: Boolean = false) {
        val wm = WorkManager.getInstance(context)
        val minutes = s.intervalMinutes.toLong()
        if (!s.syncEnabled) {
            wm.cancelUniqueWork(PERIODIC); wm.cancelUniqueWork(CHAIN)
        } else {
            if (minutes >= 15) {
                wm.cancelUniqueWork(CHAIN)
                val req = PeriodicWorkRequestBuilder<MailSyncWorker>(minutes, TimeUnit.MINUTES)
                    .setConstraints(network)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 2, TimeUnit.MINUTES)
                    .build()
                wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
            } else {
                wm.cancelUniqueWork(PERIODIC)
                scheduleNextChained(context, minutes, if (userChanged) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP)
            }
        }
        // Approval reminders run offline every 15 minutes (minimum allowed), independent of the mail interval.
        if (s.approvalReminderEnabled) {
            wm.enqueueUniquePeriodicWork(
                REMINDERS, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<ApprovalReminderWorker>(15, TimeUnit.MINUTES).build(),
            )
        } else wm.cancelUniqueWork(REMINDERS)
    }

    fun scheduleNextChained(context: Context, minutes: Long, policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE) {
        val req = OneTimeWorkRequestBuilder<MailSyncWorker>()
            .setInitialDelay(minutes, TimeUnit.MINUTES)
            .setConstraints(network)
            .setInputData(workDataOf(KEY_CHAINED to true))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(CHAIN, policy, req)
    }

    /** "Refresh" on the widget or "Sinkron sekarang" in the app. */
    fun syncNow(context: Context) {
        val req = OneTimeWorkRequestBuilder<MailSyncWorker>()
            .setConstraints(network)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, req)
    }
}
