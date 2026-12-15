package com.willy.mailbrief.approval

import com.willy.mailbrief.data.MailItem
import com.willy.mailbrief.data.PendingApproval
import com.willy.mailbrief.data.Settings
import com.willy.mailbrief.data.SnapshotStore
import com.willy.mailbrief.graph.GraphClient
import com.willy.mailbrief.notify.Notifier

/**
 * Keeps the list of approvals waiting for the user, closes them when the user has replied,
 * and fires reminders at the configured interval (sooner when the due date is near).
 */
class ApprovalTracker(private val store: SnapshotStore, private val notifier: Notifier) {

    /** Adds new approval emails and auto-closes those the user already answered (needs network). */
    suspend fun merge(items: List<MailItem>, graph: GraphClient?) {
        val current = store.approvals().associateBy { it.messageId }.toMutableMap()
        items.filter { it.isApproval && it.id !in current }.forEach {
            current[it.id] = PendingApproval(
                messageId = it.id, conversationId = it.conversationId, subject = it.subject,
                fromName = it.fromName, webLink = it.webLink, firstSeen = it.receivedAt, due = it.approvalDue,
            )
        }
        if (graph != null) {
            current.values.filter { !it.done && it.conversationId.isNotBlank() }.take(15).forEach { a ->
                if (runCatching { graph.hasRepliedInConversation(a.conversationId, a.firstSeen) }.getOrDefault(false)) {
                    current[a.messageId] = a.copy(done = true)
                }
            }
        }
        // Forget closed ones after 14 days
        val cutoff = System.currentTimeMillis() - 14L * 24 * 3600 * 1000
        store.saveApprovals(current.values.filterNot { it.done && it.firstSeen < cutoff })
    }

    /** Fires reminders that are due. Works offline from the local cache. */
    suspend fun remindDue(settings: Settings, now: Long = System.currentTimeMillis()) {
        if (!settings.approvalReminderEnabled) return
        val interval = settings.approvalReminderMinutes * 60_000L
        val list = store.approvals()
        val updated = list.map { a ->
            if (a.done || now < a.snoozedUntil) return@map a
            val due = a.due
            val dueSoon = due != null && due - now in 0..(4 * 3600_000L)
            val overdue = due != null && now > due
            val gap = if (dueSoon || overdue) minOf(interval, 30 * 60_000L) else interval
            if (now - a.lastReminded >= gap && now - a.firstSeen >= 10 * 60_000L) {
                notifier.approvalReminder(a, pendingCount = list.count { !it.done }, overdue = overdue, settings = settings)
                a.copy(lastReminded = now)
            } else a
        }
        if (updated != list) store.saveApprovals(updated)
    }
}
