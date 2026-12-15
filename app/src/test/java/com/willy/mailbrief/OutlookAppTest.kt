package com.willy.mailbrief

import com.willy.mailbrief.data.Priority
import com.willy.mailbrief.data.Relation
import com.willy.mailbrief.outlookapp.OutlookParser
import com.willy.mailbrief.priority.PriorityEngine
import org.junit.Assert.*
import org.junit.Test

class OutlookAppTest {

    @Test fun parsesTypicalOutlookNotification() {
        val p = OutlookParser.parse(
            "Rina Wulandari", "Mohon persetujuan PO perangkat Q1",
            "Mohon persetujuan PO perangkat Q1\nMohon Bapak dapat menyetujui PO ini.", "willy@ioh.co.id",
        )!!
        assertEquals("Rina Wulandari", p.sender)
        assertEquals("Mohon persetujuan PO perangkat Q1", p.subject)
        assertEquals("Mohon Bapak dapat menyetujui PO ini.", p.preview)
        assertEquals("willy@ioh.co.id", p.account)
        assertFalse(p.hidden)
    }

    @Test fun parsesSubjectAndPreviewInOneText() {
        val p = OutlookParser.parse("Budi", "Update collection rate\nTolong kirim sebelum rapat.", null, null)!!
        assertEquals("Update collection rate", p.subject)
        assertEquals("Tolong kirim sebelum rapat.", p.preview)
    }

    @Test fun detectsContentHiddenByIntune() {
        assertTrue(OutlookParser.parse("Outlook", "You have a new message", null, null)!!.hidden)
        assertTrue(OutlookParser.parse("Outlook", "Anda memiliki email baru", null, null)!!.hidden)
        assertFalse(OutlookParser.parse("Rina", "Kebijakan email baru", null, null)!!.hidden)
    }

    @Test fun ignoresEmptyNotification() {
        assertNull(OutlookParser.parse(null, null, null, null))
    }

    @Test fun litePriorityUsesVipNamesApprovalAndUrgency() {
        val vipApproval = PriorityEngine.scoreLite("Rina Wulandari", "Mohon persetujuan PO", "", setOf("rina wulandari"), true)
        assertEquals(Relation.VIP, vipApproval.relation)
        assertEquals(Priority.HIGH, vipApproval.priority)

        val approvalOnly = PriorityEngine.scoreLite("Dewi", "Approval cuti", "", emptySet(), true)
        assertEquals(Priority.MEDIUM, approvalOnly.priority)

        val newsletter = PriorityEngine.scoreLite("Newsletter Vendor", "Promo", "", emptySet(), false)
        assertEquals(Priority.LOW, newsletter.priority)

        val partialName = PriorityEngine.scoreLite("Budi Santoso (COO)", "Rapat", "", setOf("budi santoso"), false)
        assertEquals(Relation.VIP, partialName.relation)
    }
}
