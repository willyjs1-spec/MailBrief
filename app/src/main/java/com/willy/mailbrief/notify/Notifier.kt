package com.willy.mailbrief.notify

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.willy.mailbrief.R
import com.willy.mailbrief.approval.ApprovalActionReceiver
import com.willy.mailbrief.data.MailItem
import com.willy.mailbrief.data.PendingApproval
import com.willy.mailbrief.data.Priority
import com.willy.mailbrief.data.Settings
import com.willy.mailbrief.ui.MainActivity
import java.time.LocalTime
import kotlin.math.abs

/**
 * Notification sounds on Android 8+ belong to the channel and cannot be changed after creation,
 * so each sound choice gets its own channel id; the old one is deleted when the user changes sound.
 */
class Notifier(private val context: Context) {

    private val nm = context.getSystemService(NotificationManager::class.java)
    private val accent = 0xFFEC008C.toInt()

    companion object {
        const val ID_UPDATES = 1001
        private const val PREFIX_UPDATES = "updates_"
        private const val PREFIX_APPROVALS = "approvals_"
    }

    fun bundledChimeUri(): Uri =
        Uri.parse("${ContentResolver.SCHEME_ANDROID_RESOURCE}://${context.packageName}/${R.raw.mailbrief_chime}")

    fun soundUri(settings: Settings): Uri = settings.soundUri?.let(Uri::parse) ?: bundledChimeUri()

    private fun ensureChannel(prefix: String, name: String, importance: Int, settings: Settings): String {
        val uri = soundUri(settings)
        val id = prefix + abs(uri.toString().hashCode())
        if (nm.getNotificationChannel(id) == null) {
            nm.notificationChannels.filter { it.id.startsWith(prefix) && it.id != id }.forEach { nm.deleteNotificationChannel(it.id) }
            val ch = NotificationChannel(id, name, importance).apply {
                setSound(uri, AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                enableLights(true); lightColor = accent
                enableVibration(true)
            }
            nm.createNotificationChannel(ch)
        }
        return id
    }

    /** Call after the user changes the sound so the system channel picks up the new tone. */
    fun refreshChannels(settings: Settings) {
        ensureChannel(PREFIX_UPDATES, context.getString(R.string.channel_updates), NotificationManager.IMPORTANCE_DEFAULT, settings)
        ensureChannel(PREFIX_APPROVALS, context.getString(R.string.channel_approvals), NotificationManager.IMPORTANCE_HIGH, settings)
    }

    fun inQuietHours(settings: Settings, now: LocalTime = LocalTime.now()): Boolean {
        if (!settings.quietHoursEnabled) return false
        val h = now.hour
        val s = settings.quietStartHour; val e = settings.quietEndHour
        return if (s <= e) h in s until e else h >= s || h < e
    }

    private fun silent(settings: Settings, hasHigh: Boolean) =
        !settings.soundEnabled || inQuietHours(settings) || (settings.soundOnlyHighPriority && !hasHigh)

    /** Sound + summary notification after a scheduler run found new mail. */
    fun newMail(newItems: List<MailItem>, headline: String, settings: Settings) {
        if (newItems.isEmpty()) return
        val channel = ensureChannel(PREFIX_UPDATES, context.getString(R.string.channel_updates), NotificationManager.IMPORTANCE_DEFAULT, settings)
        val high = newItems.count { it.priority == Priority.HIGH }
        val sorted = newItems.sortedByDescending { it.score }
        val title = buildString {
            append("${newItems.size} email baru")
            if (high > 0) append(" · $high prioritas tinggi")
        }
        val style = NotificationCompat.InboxStyle().setSummaryText(headline.take(80))
        sorted.take(5).forEach { m ->
            style.addLine("${if (m.priority == Priority.HIGH) "● " else ""}${m.fromName}: ${m.summary.ifBlank { m.subject }}")
        }
        val n = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(accent)
            .setContentTitle(title)
            .setContentText("${sorted.first().fromName}: ${sorted.first().subject}")
            .setStyle(style)
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .setSilent(silent(settings, high > 0))
            .setCategory(NotificationCompat.CATEGORY_EMAIL)
            .build()
        post(ID_UPDATES, n)
    }

    fun approvalReminder(a: PendingApproval, pendingCount: Int, overdue: Boolean, settings: Settings) {
        val channel = ensureChannel(PREFIX_APPROVALS, context.getString(R.string.channel_approvals), NotificationManager.IMPORTANCE_HIGH, settings)
        val notifId = 2000 + abs(a.messageId.hashCode() % 5000)
        val title = if (overdue) "Approval lewat tenggat" else "Menunggu approval Anda"
        val n = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_approval)
            .setColor(accent)
            .setContentTitle(title + if (pendingCount > 1) " · $pendingCount total" else "")
            .setContentText("${a.subject} — ${a.fromName}")
            .setStyle(NotificationCompat.BigTextStyle().bigText("${a.subject}\nDari ${a.fromName}"))
            .setContentIntent(openMail(a.messageId, a.webLink, notifId))
            .addAction(0, "Buka di Outlook", openMail(a.messageId, a.webLink, notifId + 1))
            .addAction(0, "Tunda 1 jam", action(ApprovalActionReceiver.ACTION_SNOOZE, a.messageId, notifId))
            .addAction(0, "Sudah selesai", action(ApprovalActionReceiver.ACTION_DONE, a.messageId, notifId))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setSilent(!settings.soundEnabled || inQuietHours(settings))
            .setAutoCancel(true)
            .build()
        post(notifId, n)
    }

    /** Plays the chosen tone once (preview button in settings). */
    fun preview(settings: Settings) {
        RingtoneManager.getRingtone(context, soundUri(settings))?.play()
    }

    @SuppressLint("MissingPermission")
    private fun post(id: Int, n: android.app.Notification) {
        val mgr = NotificationManagerCompat.from(context)
        if (!mgr.areNotificationsEnabled()) return
        runCatching { mgr.notify(id, n) }
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun openMail(id: String, webLink: String, req: Int): PendingIntent = PendingIntent.getActivity(
        context, req, com.willy.mailbrief.ui.OpenMailActivity.intent(context, id, webLink),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun action(act: String, messageId: String, notifId: Int): PendingIntent = PendingIntent.getBroadcast(
        context, (act + messageId).hashCode(),
        Intent(context, ApprovalActionReceiver::class.java).setAction(act)
            .putExtra(ApprovalActionReceiver.EXTRA_ID, messageId)
            .putExtra(ApprovalActionReceiver.EXTRA_NOTIF, notifId),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
