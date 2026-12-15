package com.willy.mailbrief.priority

import com.willy.mailbrief.data.OrgContext
import com.willy.mailbrief.data.Person
import com.willy.mailbrief.data.Priority
import com.willy.mailbrief.data.Relation
import com.willy.mailbrief.graph.GraphClient.GMessage

/**
 * Scores an email by WHO sent it (position in the org relative to me + seniority of the job title)
 * and WHAT it asks (approval, importance, flag, To vs CC).
 *
 *  score >= 60  -> HIGH      score >= 30 -> MEDIUM      else -> LOW
 */
object PriorityEngine {

    data class Result(val priority: Priority, val score: Int, val relation: Relation, val reasons: List<String>)

    /** Seniority ladder from job title (EN + ID). First match wins, so order from most senior. */
    private val seniority: List<Pair<Regex, Int>> = listOf(
        Regex("""\b(ceo|cfo|coo|cto|cio|cco|chief|president|presiden direktur|direktur utama|managing director)\b""") to 40,
        Regex("""\b(evp|svp|executive vice president|senior vice president|director|direktur)\b""") to 34,
        Regex("""\b(vp|vice president|general manager|gm|head|kepala)\b""") to 28,
        Regex("""\b(avp|assistant vice president|deputy|senior manager|sr\.? manager)\b""") to 24,
        Regex("""\b(manager|manajer)\b""") to 18,
        Regex("""\b(lead|supervisor|team leader|koordinator|specialist|spesialis)\b""") to 10,
        Regex("""\b(staff|officer|analyst|analis|associate|engineer|admin)\b""") to 5,
    )

    private val bulkSender = Regex("""(no-?reply|newsletter|notification|mailer|digest|marketing|info@|news@)""")

    fun seniorityOf(title: String?): Int {
        val t = title?.lowercase() ?: return 0
        return seniority.firstOrNull { it.first.containsMatchIn(t) }?.second ?: 0
    }

    fun score(
        msg: GMessage,
        sender: Person?,
        org: OrgContext,
        vip: Set<String>,
        isApproval: Boolean,
    ): Result {
        val email = msg.from?.emailAddress?.address.orEmpty().lowercase()
        val reasons = mutableListOf<String>()
        var score = 0

        // 1) Relationship inside the organisation
        val chainIndex = org.managerChain.indexOfFirst { it.email == email }
        val relation = when {
            email in vip.map { it.lowercase() } -> Relation.VIP
            chainIndex == 0 -> Relation.MANAGER
            chainIndex > 0 -> Relation.UPPER_CHAIN
            org.peers.any { it.email == email } -> Relation.PEER
            org.directReports.any { it.email == email } -> Relation.DIRECT_REPORT
            sender?.department?.equals(org.me.department, ignoreCase = true) == true -> Relation.SAME_DEPARTMENT
            email.substringAfter('@') == org.companyDomain -> Relation.SAME_COMPANY
            else -> Relation.EXTERNAL
        }
        score += when (relation) {
            Relation.VIP -> 45
            Relation.MANAGER -> 50
            Relation.UPPER_CHAIN -> 46
            Relation.PEER -> 28
            Relation.DIRECT_REPORT -> 24
            Relation.SAME_DEPARTMENT -> 20
            Relation.SAME_COMPANY -> 12
            Relation.EXTERNAL, Relation.UNKNOWN -> 0
        }
        if (relation != Relation.EXTERNAL && relation != Relation.SAME_COMPANY) reasons += relation.label

        // 2) Seniority of the sender's job title (full weight inside the org, half outside)
        val rank = seniorityOf(sender?.jobTitle)
        val mySeniority = seniorityOf(org.me.jobTitle)
        if (rank > 0) {
            val weight = if (relation == Relation.EXTERNAL) 0.5 else 1.0
            // Senior to me counts more than junior to me
            val bonus = if (rank > mySeniority) 6 else 0
            score += ((rank + bonus) * weight).toInt()
            if (rank >= 24) reasons += sender?.jobTitle.orEmpty()
        }

        // 3) What the email asks for
        if (isApproval) { score += 22; reasons += "Butuh approval" }
        if (msg.importance.equals("high", true)) { score += 15; reasons += "Penting" }
        if (msg.flag?.flagStatus == "flagged") { score += 10; reasons += "Ditandai" }
        val me = org.me.email
        if (msg.toRecipients.any { it.emailAddress.address.equals(me, true) }) score += 8
        else if (msg.ccRecipients.any { it.emailAddress.address.equals(me, true) }) score -= 6

        // 4) Noise
        if (bulkSender.containsMatchIn(email)) score -= 30
        if (msg.inferenceClassification == "other") score -= 10

        val priority = when {
            score >= 60 -> Priority.HIGH
            score >= 30 -> Priority.MEDIUM
            else -> Priority.LOW
        }
        return Result(priority, score, relation, reasons.filter { it.isNotBlank() }.distinct().take(3))
    }

    private val urgentWords = Regex("""(?i)\b(urgent|asap|segera|penting|mendesak|high priority|prioritas tinggi|deadline|hari ini)\b""")

    /**
     * Priority for the "Aplikasi Outlook" mode: notifications carry the sender's display name only
     * (no email, no job title), so it relies on the VIP list (names or emails), approval and urgency words.
     */
    fun scoreLite(
        sender: String, subject: String, preview: String, vip: Set<String>, isApproval: Boolean,
        email: String = "", myDomain: String = "",
    ): Result {
        val reasons = mutableListOf<String>()
        var score = 10 // Outlook only notifies for mail that reached the (Focused) inbox
        val name = sender.lowercase().trim()
        val isVip = vip.any { v ->
            val x = v.lowercase().trim()
            x.isNotEmpty() && (name == x || (email.isNotBlank() && email.equals(x, true)) ||
                (!x.contains('@') && x.length >= 3 && name.contains(x)) || x.substringBefore('@').replace('.', ' ') == name)
        }
        val senderDomain = email.substringAfter('@', "").lowercase()
        val relation = when {
            isVip -> Relation.VIP
            senderDomain.isNotBlank() && myDomain.isNotBlank() && senderDomain == myDomain -> Relation.SAME_COMPANY
            senderDomain.isNotBlank() && myDomain.isNotBlank() -> Relation.EXTERNAL
            else -> Relation.UNKNOWN
        }
        if (relation == Relation.SAME_COMPANY) score += 12
        if (isVip) { score += 45; reasons += "VIP" }
        if (isApproval) { score += 22; reasons += "Butuh approval" }
        if (urgentWords.containsMatchIn(subject) || urgentWords.containsMatchIn(preview.take(300))) { score += 15; reasons += "Mendesak" }
        if (bulkSender.containsMatchIn(name.replace(" ", "")) || bulkSender.containsMatchIn(email)) score -= 30
        val priority = when {
            score >= 60 -> Priority.HIGH
            score >= 30 -> Priority.MEDIUM
            else -> Priority.LOW
        }
        return Result(priority, score, relation, reasons)
    }
}
