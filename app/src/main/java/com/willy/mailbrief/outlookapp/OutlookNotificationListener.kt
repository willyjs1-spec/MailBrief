package com.willy.mailbrief.outlookapp

import android.app.Activity
import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.willy.mailbrief.ServiceLocator
import com.willy.mailbrief.data.CapturedMail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Reads mail notifications posted by Microsoft Outlook for Android (needs "Notification access").
 * Only Outlook's notifications are kept; everything else is ignored and never stored.
 */
class OutlookNotificationListener : NotificationListenerService() {

    companion object {
        /** Outlook's own "open this email" intents, kept in memory so a tap opens the exact message. */
        private val openIntents = ConcurrentHashMap<String, PendingIntent>()

        private val skipCategories = setOf(
            Notification.CATEGORY_EVENT, Notification.CATEGORY_REMINDER, Notification.CATEGORY_PROGRESS,
            Notification.CATEGORY_SERVICE, Notification.CATEGORY_STATUS, Notification.CATEGORY_ERROR,
            Notification.CATEGORY_CALL, Notification.CATEGORY_ALARM,
        )

        /** True for a single mail notification (not a group summary, progress or calendar reminder). */
        fun isMailNotification(n: Notification): Boolean =
            (n.flags and Notification.FLAG_GROUP_SUMMARY) == 0 &&
                (n.flags and Notification.FLAG_ONGOING_EVENT) == 0 &&
                n.category !in skipCategories

        /** Parses and stores one Outlook notification. Public for tests. */
        suspend fun capture(context: Context, key: String, n: Notification, postTime: Long): CapturedMail? {
            val e = n.extras
            val p = OutlookParser.parse(
                e.getCharSequence(Notification.EXTRA_TITLE) ?: e.getCharSequence(Notification.EXTRA_TITLE_BIG),
                e.getCharSequence(Notification.EXTRA_TEXT),
                e.getCharSequence(Notification.EXTRA_BIG_TEXT),
                e.getCharSequence(Notification.EXTRA_SUB_TEXT),
            ) ?: return null
            val id = "n" + Integer.toHexString((key + "|" + p.subject).hashCode())
            n.contentIntent?.let { openIntents[id] = it }
            val mail = CapturedMail(
                id = id, key = key, sender = p.sender, subject = p.subject, preview = p.preview.take(1500),
                account = p.account, postedAt = postTime, hidden = p.hidden,
            )
            ServiceLocator.get(context).snapshots.upsertCaptured(mail)
            return mail
        }

        /** Opens the exact email through Outlook's own intent, if it is still known. */
        fun openCaptured(activity: Activity, id: String): Boolean {
            val pi = openIntents[id] ?: return false
            return try {
                if (Build.VERSION.SDK_INT >= 34) {
                    @Suppress("DEPRECATION")
                    val opts = ActivityOptions.makeBasic()
                        .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                    pi.send(activity, 0, null, null, null, null, opts.toBundle())
                } else {
                    pi.send()
                }
                true
            } catch (e: PendingIntent.CanceledException) {
                openIntents.remove(id); false
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onListenerConnected() {
        // Pick up Outlook notifications that were already in the shade.
        runCatching { activeNotifications }.getOrNull()?.forEach { handle(it) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) = handle(sbn)

    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap, reason: Int) {
        if (!OutlookApp.isOutlook(sbn.packageName)) return
        // Tapped, or cleared by Outlook because the mail was read elsewhere: count it as read.
        if (reason == REASON_CLICK || reason == REASON_APP_CANCEL || reason == REASON_GROUP_SUMMARY_CANCELED) {
            scope.launch { ServiceLocator.get(applicationContext).snapshots.markCapturedReadByKey(sbn.key) }
        }
    }

    private fun handle(sbn: StatusBarNotification) {
        if (!OutlookApp.isOutlook(sbn.packageName) || !isMailNotification(sbn.notification)) return
        scope.launch { runCatching { capture(applicationContext, sbn.key, sbn.notification, sbn.postTime) } }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
