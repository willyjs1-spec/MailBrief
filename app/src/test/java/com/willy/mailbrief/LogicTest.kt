package com.willy.mailbrief

import com.willy.mailbrief.approval.ApprovalDetector
import com.willy.mailbrief.auth.AuthConfig
import com.willy.mailbrief.data.OrgContext
import com.willy.mailbrief.data.Person
import com.willy.mailbrief.data.Priority
import com.willy.mailbrief.data.Relation
import com.willy.mailbrief.graph.GraphClient.*
import com.willy.mailbrief.priority.PriorityEngine
import com.willy.mailbrief.summary.OnDeviceSummarizer
import org.junit.Assert.*
import org.junit.Test

class LogicTest {

    private val me = Person("me", "Willy", "willy@company.co.id", "Head of Service Operation", "Service Operation")
    private val boss = Person("b1", "Boss", "boss@company.co.id", "Director Customer Operations", "Customer Operations")
    private val org = OrgContext(me, managerChain = listOf(boss), directReports = listOf(Person("r1", "Ali", "ali@company.co.id", "AVP Billing")))

    private fun msg(from: String, subject: String, body: String = "", importance: String = "normal", toMe: Boolean = true) = GMessage(
        id = subject.hashCode().toString(), subject = subject,
        from = GRecipient(GEmail(from, from.substringBefore('@'))),
        toRecipients = if (toMe) listOf(GRecipient(GEmail(me.email))) else emptyList(),
        ccRecipients = if (toMe) emptyList() else listOf(GRecipient(GEmail(me.email))),
        receivedDateTime = "2026-12-15T02:00:00Z", body = GBody("text", body), importance = importance,
    )

    @Test fun managerApprovalIsHighPriority() {
        val m = msg(boss.email, "Mohon persetujuan PO perangkat Q1")
        val appr = ApprovalDetector.detect(m)
        val r = PriorityEngine.score(m, boss, org, emptySet(), appr.isApproval)
        assertTrue(appr.isApproval)
        assertEquals(Relation.MANAGER, r.relation)
        assertEquals(Priority.HIGH, r.priority)
    }

    @Test fun externalNewsletterIsLowPriority() {
        val m = msg("newsletter@vendor.com", "Promo akhir tahun", toMe = false)
        val r = PriorityEngine.score(m, null, org, emptySet(), false)
        assertEquals(Relation.EXTERNAL, r.relation)
        assertEquals(Priority.LOW, r.priority)
    }

    @Test fun vipSenderIsRaised() {
        val m = msg("partner@bank.co.id", "Rekonsiliasi November")
        val r = PriorityEngine.score(m, null, org, setOf("partner@bank.co.id"), false)
        assertEquals(Relation.VIP, r.relation)
        assertTrue(r.priority != Priority.LOW)
    }

    @Test fun seniorityLadder() {
        assertTrue(PriorityEngine.seniorityOf("Chief Financial Officer") > PriorityEngine.seniorityOf("Director Finance"))
        assertTrue(PriorityEngine.seniorityOf("Director Finance") > PriorityEngine.seniorityOf("Head of Billing"))
        assertTrue(PriorityEngine.seniorityOf("Head of Billing") > PriorityEngine.seniorityOf("Manager Collection"))
        assertEquals(0, PriorityEngine.seniorityOf(null))
    }

    @Test fun approvalDetectionEnglishAndIndonesian() {
        assertTrue(ApprovalDetector.detect(msg(boss.email, "Request for approval: budget 2027")).isApproval)
        assertTrue(ApprovalDetector.detect(msg(boss.email, "Budget", "Mohon Bapak dapat menyetujui usulan ini.")).isApproval)
        assertFalse(ApprovalDetector.detect(msg(boss.email, "PO 123 has been approved")).isApproval)
        assertFalse(ApprovalDetector.detect(msg(boss.email, "Weekly update", "Berikut laporan minggu ini.")).isApproval)
    }

    @Test fun approvalDueDateFromText() {
        val r = ApprovalDetector.detect(msg(boss.email, "Mohon persetujuan cuti", "Paling lambat 18/12/2026 ya."))
        assertTrue(r.isApproval)
        assertNotNull(r.due)
    }

    @Test fun summaryStripsGreetingQuoteAndSignature() {
        val body = "Dear Pak Willy,\n\nTolong kirimkan update collection rate sebelum rapat besok. Fokus pada Direct Sales.\n\nRegards,\nBudi\n\nFrom: Someone\nOld text"
        val clean = OnDeviceSummarizer.clean(body)
        assertTrue(clean.startsWith("Tolong kirimkan"))
        assertFalse(clean.contains("Regards"))
        assertFalse(clean.contains("Old text"))
        assertTrue(OnDeviceSummarizer.gist("Update", body).length <= 170)
    }

    @Test fun authConfigValidation() {
        assertTrue(AuthConfig.isValidClientId("1a2b3c4d-0000-1111-2222-123456789abc"))
        assertFalse(AuthConfig.isValidClientId("YOUR_AZURE_APP_CLIENT_ID"))
        assertTrue(AuthConfig.isValidTenant(""))
        assertTrue(AuthConfig.isValidTenant("company.co.id"))
        assertFalse(AuthConfig.isValidTenant("not a tenant"))
    }
}
