package com.willy.mailbrief.approval

import com.willy.mailbrief.graph.GraphClient.GMessage
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

/**
 * Detects emails that wait for the user's approval (EN + ID wording, workflow systems)
 * and tries to read a due date from the flag or the text.
 */
object ApprovalDetector {

    data class Result(val isApproval: Boolean, val due: Long?)

    private val subjectPatterns = Regex(
        """(approval|approve|for your approval|pending approval|awaiting approval|request for approval|""" +
            """sign[- ]?off|persetujuan|mohon persetujuan|mohon approve|mohon di-?approve|perlu approval|""" +
            """butuh approval|approval request|\bPR\b.*approv|\bPO\b.*approv|cuti.*approv|reimburse)""",
        RegexOption.IGNORE_CASE,
    )

    private val bodyPatterns = Regex(
        """(please approve|kindly approve|need your approval|requires your approval|waiting for your approval|""" +
            """approve or reject|approve / reject|setujui atau tolak|mohon (bapak|ibu|bpk)?\s*(dapat )?(menyetujui|approve)|""" +
            """mohon persetujuannya|menunggu persetujuan)""",
        RegexOption.IGNORE_CASE,
    )

    /** Workflow / approval systems that send approval tasks. */
    private val workflowSenders = Regex(
        """(flow-noreply@microsoft\.com|approvals?@|workflow|noreply-approval|sap|servicenow|oracle.*(fusion|cloud)|concur|docusign)""",
        RegexOption.IGNORE_CASE,
    )

    /** Text that says it is only an FYI about an approval, not a request to me. */
    private val notARequest = Regex(
        """(has been approved|telah disetujui|sudah di-?approve|approved by|was rejected|ditolak oleh)""",
        RegexOption.IGNORE_CASE,
    )

    private val dueRegexes = listOf(
        Regex("""(\d{1,2})[/\-.](\d{1,2})[/\-.](\d{4})"""),                                   // 18/12/2026
        Regex("""(\d{1,2})\s+(jan|feb|mar|apr|mei|may|jun|jul|agu|aug|sep|okt|oct|nov|des|dec)[a-z]*\s+(\d{4})""", RegexOption.IGNORE_CASE),
    )
    private val dueHints = Regex("""(by|before|due|deadline|paling lambat|sebelum|batas waktu|maks(imal)?)""", RegexOption.IGNORE_CASE)

    fun detect(msg: GMessage, zone: ZoneId = ZoneId.systemDefault()): Result {
        val flagDate = msg.flag?.dueDateTime
        val flagDue = flagDate?.dateTime?.let {
            runCatching { LocalDateTime.parse(it.take(19)).atZone(ZoneId.of(flagDate?.timeZone ?: "UTC")).toInstant().toEpochMilli() }.getOrNull()
        }
        return detectText(msg.subject.orEmpty(), msg.body?.content ?: msg.bodyPreview, msg.from?.emailAddress?.address.orEmpty(), flagDue, zone)
    }

    /** Same rules on plain text (used for Outlook-app notifications, where only subject + preview exist). */
    fun detectText(subject: String, bodyText: String, sender: String, flagDue: Long? = null, zone: ZoneId = ZoneId.systemDefault()): Result {
        val body = bodyText.take(4000)
        if (notARequest.containsMatchIn(subject)) return Result(false, null)
        val hit = subjectPatterns.containsMatchIn(subject) ||
            bodyPatterns.containsMatchIn(body) ||
            (workflowSenders.containsMatchIn(sender) && Regex("approv|persetujuan", RegexOption.IGNORE_CASE).containsMatchIn(subject + body.take(500)))
        if (!hit) return Result(false, null)
        return Result(true, flagDue ?: dueFromText(subject + "\n" + body, zone))
    }

    private val months = mapOf(
        "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "mei" to 5, "may" to 5, "jun" to 6, "jul" to 7,
        "agu" to 8, "aug" to 8, "sep" to 9, "okt" to 10, "oct" to 10, "nov" to 11, "des" to 12, "dec" to 12,
    )

    private fun dueFromText(text: String, zone: ZoneId): Long? {
        // Only trust a date that stands near a deadline word.
        for (line in text.lineSequence().filter { dueHints.containsMatchIn(it) }.take(20)) {
            dueRegexes[0].find(line)?.let { m ->
                val (d, mo, y) = m.destructured
                return runCatching { LocalDate.of(y.toInt(), mo.toInt(), d.toInt()).atTime(17, 0).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
            }
            dueRegexes[1].find(line)?.let { m ->
                val (d, mon, y) = m.destructured
                val mm = months[mon.lowercase(Locale.ROOT).take(3)] ?: return@let
                return runCatching { LocalDate.of(y.toInt(), mm, d.toInt()).atTime(17, 0).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
            }
        }
        return null
    }
}
