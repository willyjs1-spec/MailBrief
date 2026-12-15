package com.willy.mailbrief.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.launch
import com.willy.mailbrief.outlookapp.OutlookApp
import com.willy.mailbrief.outlookapp.OutlookNotificationListener

/**
 * Invisible trampoline used by the widget and notifications to open one email:
 *  1. Microsoft 365 mode: the message's Outlook web link (opens in the Outlook app when installed).
 *  2. Outlook-app mode: Outlook's own intent for that notification, if still known.
 *  3. Otherwise: the Outlook app's inbox.
 */
class OpenMailActivity : Activity() {

    companion object {
        private const val EXTRA_ID = "mail_id"
        private const val EXTRA_LINK = "web_link"

        fun intent(context: Context, id: String, webLink: String): Intent =
            Intent(context, OpenMailActivity::class.java)
                .setData(Uri.parse("mailbrief://open/${Uri.encode(id)}")) // unique per mail
                .putExtra(EXTRA_ID, id)
                .putExtra(EXTRA_LINK, webLink)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent.getStringExtra(EXTRA_LINK).orEmpty()
        val id = intent.getStringExtra(EXTRA_ID)
        if (id != null) {
            val sl = com.willy.mailbrief.ServiceLocator.get(applicationContext)
            sl.scope.launch { sl.snapshots.markLocallyRead(id) }
        }
        val opened = when {
            link.startsWith("https://") -> runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }.isSuccess
            id != null -> OutlookNotificationListener.openCaptured(this, id)
            else -> false
        }
        if (!opened && !OutlookApp.open(this)) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finish()
    }
}
