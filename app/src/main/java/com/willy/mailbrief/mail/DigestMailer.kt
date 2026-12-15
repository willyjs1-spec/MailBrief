package com.willy.mailbrief.mail

import com.willy.mailbrief.data.Digest
import com.willy.mailbrief.data.Priority
import com.willy.mailbrief.data.SettingsStore
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.LocalTime
import java.util.Date
import java.util.Locale

/** Sends the summary as an e-mail over SMTP, once a day after the chosen hour (option in the SMTP menu). */
class DigestMailer(private val settings: SettingsStore, private val mail: MailProtocolClient) {

    suspend fun maybeSend(d: Digest) {
        val cfg = settings.server()
        if (!cfg.smtpDigestEnabled || !d.signedIn) return
        val today = LocalDate.now().toString()
        if (cfg.smtpLastSentDay == today || LocalTime.now().hour < cfg.smtpDigestHour) return
        send(d)
        settings.saveServer(settings.server().copy(smtpLastSentDay = today))
    }

    suspend fun send(d: Digest, subjectPrefix: String = "Ringkasan email") {
        val cfg = settings.server()
        val to = cfg.smtpDigestTo.ifBlank { cfg.username }
        val date = SimpleDateFormat("EEEE, d MMM yyyy HH:mm", Locale("id")).format(Date(d.generatedAt.takeIf { it > 0 } ?: System.currentTimeMillis()))
        val top = d.items.sortedWith(compareBy({ it.priority.ordinal }, { -it.receivedAt })).take(15)
        val text = buildString {
            appendLine(d.headline.ifBlank { "${d.total} email dalam ${d.windowHours} jam." })
            appendLine()
            d.bullets.forEach { appendLine("• $it") }
            if (d.bullets.isNotEmpty()) appendLine()
            top.forEach { m ->
                val tag = when { m.isApproval -> "[APPROVAL] "; m.priority == Priority.HIGH -> "[PENTING] "; else -> "" }
                appendLine("$tag${m.fromName} — ${m.subject}")
                if (m.summary.isNotBlank()) appendLine("   ${m.summary}")
            }
            appendLine()
            appendLine("Dikirim oleh MailBrief · $date")
        }
        val html = buildString {
            append("<div style=\"font-family:Calibri,Arial,sans-serif;color:#0E2841;max-width:640px\">")
            append("<p style=\"font-size:16px;font-weight:bold\">").append(esc(d.headline)).append("</p>")
            if (d.bullets.isNotEmpty()) { append("<ul>"); d.bullets.forEach { append("<li>").append(esc(it)).append("</li>") }; append("</ul>") }
            append("<table style=\"border-collapse:collapse;width:100%\">")
            top.forEach { m ->
                val color = when { m.isApproval -> "#5B3FD6"; m.priority == Priority.HIGH -> "#C80076"; m.priority == Priority.MEDIUM -> "#B45309"; else -> "#A3ADC0" }
                append("<tr><td style=\"border-left:4px solid $color;padding:6px 10px;border-bottom:1px solid #E6E9F1\">")
                append("<b>").append(esc(m.fromName)).append("</b>")
                if (m.isApproval) append(" <span style=\"color:#5B3FD6;font-size:12px\">APPROVAL</span>")
                append("<br>").append(esc(m.subject))
                if (m.summary.isNotBlank()) append("<br><span style=\"color:#56657F\">").append(esc(m.summary)).append("</span>")
                append("</td></tr>")
            }
            append("</table><p style=\"color:#56657F;font-size:12px\">Dikirim oleh MailBrief · ").append(esc(date)).append("</p></div>")
        }
        mail.send(cfg, to, "$subjectPrefix · ${d.unread} belum dibaca, ${d.approvalCount} approval", text, html)
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
