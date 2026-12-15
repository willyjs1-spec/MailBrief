package com.willy.mailbrief.sync

import com.willy.mailbrief.approval.ApprovalDetector
import com.willy.mailbrief.approval.ApprovalTracker
import com.willy.mailbrief.auth.NotConfiguredException
import com.willy.mailbrief.auth.NotSignedInException
import com.willy.mailbrief.data.*
import com.willy.mailbrief.graph.GraphClient
import com.willy.mailbrief.notify.Notifier
import com.willy.mailbrief.priority.OrgDirectory
import com.willy.mailbrief.priority.PriorityEngine
import com.willy.mailbrief.summary.ClaudeSummarizer
import com.willy.mailbrief.summary.MailForSummary
import com.willy.mailbrief.summary.OnDeviceSummarizer

/**
 * One scheduler run:
 *  fetch inbox (rolling window) -> detect approvals -> resolve senders in the org chart
 *  -> score priority -> summarise -> save digest -> notify (sound) -> track approvals.
 */
class MailSyncEngine(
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

        val digest = try {
            val ctx = org.context(now)
            val messages = graph.inboxSince(now - settings.digestWindowHours * 3600_000L)
            val people = org.resolve(messages.mapNotNull { it.from?.emailAddress?.address }, ctx, now)

            val scored = messages.map { m ->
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

            val summarizer = settingsStore.claudeApiKey()
                ?.takeIf { settings.summaryEngine == SummaryEngine.CLAUDE }
                ?.let { ClaudeSummarizer(it) } ?: OnDeviceSummarizer
            val summary = summarizer.summarize(scored, settings.digestWindowHours)

            val items = scored.map { it.item.copy(summary = summary.perItem[it.item.id].orEmpty()) }
                .sortedWith(compareBy<MailItem> { it.priority.ordinal }.thenByDescending { it.isApproval }.thenByDescending { it.receivedAt })

            Digest(now, settings.digestWindowHours, summary.headline, summary.bullets, items.take(60), signedIn = true)
        } catch (e: NotSignedInException) {
            previous.copy(signedIn = false, error = e.message)
        } catch (e: NotConfiguredException) {
            previous.copy(signedIn = false, error = e.message)
        } catch (e: Exception) {
            // Keep the last good digest on the widget; show a short error line.
            store.saveDigest(previous.copy(error = "Gagal sinkron: ${e.message?.take(60)}"))
            throw e
        }

        store.saveDigest(digest)
        if (!digest.signedIn) return digest

        // New-mail notification with the chosen sound
        val seen = store.seenIds()
        val fresh = digest.items.filter { it.id !in seen && !it.isRead }
        if (notify && seen.isNotEmpty()) notifier.newMail(fresh, digest.headline, settings)
        store.saveSeenIds(seen + digest.items.map { it.id })

        approvals.merge(digest.items, graph)
        approvals.remindDue(settings, now)
        return digest
    }
}
