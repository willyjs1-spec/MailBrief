package com.willy.mailbrief.approval

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import com.willy.mailbrief.ServiceLocator
import com.willy.mailbrief.widget.MailBriefWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Handles "Tunda 1 jam" and "Sudah selesai" buttons on approval reminder notifications. */
class ApprovalActionReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_SNOOZE = "com.willy.mailbrief.SNOOZE"
        const val ACTION_DONE = "com.willy.mailbrief.DONE"
        const val EXTRA_ID = "message_id"
        const val EXTRA_NOTIF = "notif_id"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val notifId = intent.getIntExtra(EXTRA_NOTIF, 0)
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val store = ServiceLocator.get(context).snapshots
                when (intent.action) {
                    ACTION_SNOOZE -> store.updateApproval(id) { it.copy(snoozedUntil = System.currentTimeMillis() + 3600_000L) }
                    ACTION_DONE -> store.updateApproval(id) { it.copy(done = true) }
                }
                NotificationManagerCompat.from(context).cancel(notifId)
                MailBriefWidget.refreshAll(context)
            } finally {
                pending.finish()
            }
        }
    }
}
