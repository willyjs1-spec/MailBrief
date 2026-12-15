package com.willy.mailbrief.approval

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.willy.mailbrief.ServiceLocator

/** Offline worker: checks the local approval list every 15 minutes and fires due reminders. */
class ApprovalReminderWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val sl = ServiceLocator.get(applicationContext)
        sl.approvals.remindDue(sl.settings.current())
        return Result.success()
    }
}
