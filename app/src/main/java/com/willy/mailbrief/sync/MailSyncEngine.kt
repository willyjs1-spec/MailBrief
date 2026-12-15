package com.willy.mailbrief.sync

import android.content.Context
import com.willy.mailbrief.approval.ApprovalDetector
import com.willy.mailbrief.approval.ApprovalTracker
import com.willy.mailbrief.auth.NotConfiguredException
import com.willy.mailbrief.auth.NotSignedInException
import com.willy.mailbrief.data.*
import com.willy.mailbrief.graph.GraphClient
import com.willy.mailbrief.notify.Notifier
import com.willy.mailbrief.outlookapp.OutlookApp
import com.willy.mailbrief.priority.OrgDirectory
import com.willy.mailbrief.priority.PriorityEngine
import com.willy.mailbrief.summary.ClaudeSummarizer
import com.willy.mailbrief.summary.MailForSummary
import com.willy.mailbrief.summary.OnDeviceSummarizer

/**
 * One scheduler run. Two sources:
 *  - Microsoft 365 (Graph): fetch inbox -> resolve senders in the org chart -> score -> summarise.
 *  - Aplikasi Outlook: mail captured from Outlook for Android notifications -> score (lite) -> summarise.
 * Then: save digest -> notify with sound -> track approvals.
 */
class MailSyncEngine(
    private val context: Context,
    private val graph: GraphClient,
    private val org: OrgDirectory,
    private val settingsStore: SettingsStore,
    private val store: SnapshotStore,
    private val notifier: Notifier,
    private val approvals: ApprovalTracker,
) {
    suspend fun run(notify: Boolean = true): Digest {
        val settings = settingsStore.current()
        val now = System.currentTimeMillis()
        val previous = store.digest()

        val scored: List<MailForSummary> = try {
            when (settings.mailSource) {
                MailSource.GRAPH -> fromGraph(settings, now)
                MailSource.OUTLOOK_APP -> fromOutlookApp(settings, now)
            }
        } catch (e: NotSignedInException) {
            return previous.copy(signedIn = false, error = e.message).also { store.saveDigest(it) }
        } catch (e: NotConfiguredException) {
            return previous.copy(signedIn = false, error = e.message).also { store.saveDigest(it) }
        } catch (e: Exception) {
            // Keep the last good digest on the widget; show a short error line.
            store.saveDigest(previous.copy(error = "Gagal sinkron: ${e.message?.take(60)}"))
            throw e
        }

        val summarizer = settingsStore.claudeApiKey()
            ?.takeIf { settings.summaryEngine == SummaryEngine.CLAUDE }
            ?.let { ClaudeSummarizer(it) } ?: OnDeviceSummarizer
        val summary = summarizer.summarize(scored, settings.digestWindowHours)
        val items = scored.map { it.item.copy(summary = summary.perItem[it.item.id].orEmpty()) }
            .sortedWith(compareBy<MailItem> { it.priority.ordinal }.thenByDescending { it.isApproval }.thenByDescending { it.receivedAt })
        val digest = Digest(now, settings.digestWindowHours, summary.headline, summary.bullets, items.take(60), signedIn = true)
        store.saveDigest(digest)

        // New-mail notification with the chosen sound
        val seen = store.seenIds()
        val fresh = digest.items.filter { it.id !in seen && !it.isRead }
        if (notify && seen.isNotEmpty()) notifier.newMail(fresh, digest.headline, settings)
        store.saveSeenIds(seen + digest.items.map { it.id })

        approvals.merge(digest.items, if (settings.mailSource == MailSource.GRAPH) graph else null)
        approvals.remindDue(settings, now)
        return digest
    }

    private suspend fun fromGraph(settings: Settings, now: Long): List<MailForSummary> {
        val ctx = org.context(now)
        val messages = graph.inboxSince(now - settings.digestWindowHours * 3600_000L)
        val people = org.resolve(messages.mapNotNull { it.from?.emailAddress?.address }, ctx, now)
        return messages.map { m ->
            val email = m.from?.emailAddress?.address.orEmpty().lowercase()
            val sender = people[email]
            val appr = ApprovalDetector.detect(m)
            val p = PriorityEngine.score(m, sender, ctx, settings.vipEmails, appr.isApproval)
            MailForSummary(
                MailItem(
                    id = m.id, conversationId = m.conversationId,
                    subject = m.subject?.ifBlank { null } ?: "(tanpa subjek)",
                    fromName = m.from?.emailAddress?.name?.ifBlank { null } ?: email,
                    fromEmail = email, receivedAt = m.receivedMillis, webLink = m.webLink,
                    isRead = m.isRead, senderTitle = sender?.jobTitle, relation = p.relation,
                    priority = p.priority, score = p.score, reasons = p.reasons,
                    isApproval = appr.isApproval, approvalDue = appr.due,
                ),
                body = m.body?.content ?: m.bodyPreview,
            )
        }
    }

    private suspend fun fromOutlookApp(settings: Settings, now: Long): List<MailForSummary> {
        if (!OutlookApp.hasNotificationAccess(context)) {
            throw NotSignedInException("Izinkan MailBrief membaca notifikasi Outlook di menu Akun Outlook")
        }
        val since = now - settings.digestWindowHours * 3600_000L
        return store.captured().filter { it.postedAt >= since }.map { c ->
            val appr = if (c.hidden) ApprovalDetector.Result(false, null) else ApprovalDetector.detectText(c.subject, c.preview, c.sender)
            val p = PriorityEngine.scoreLite(c.sender, c.subject, c.preview, settings.vipEmails, appr.isApproval)
            MailForSummary(
                MailItem(
                    id = c.id, conversationId = c.id, subject = c.subject, fromName = c.sender, fromEmail = "",
                    receivedAt = c.postedAt, webLink = "", isRead = c.read, senderTitle = null,
                    relation = p.relation, priority = p.priority, score = p.score, reasons = p.reasons,
                    isApproval = appr.isApproval, approvalDue = appr.due,
                ),
                body = c.preview,
            )
        }
    }
}
