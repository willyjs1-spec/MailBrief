package com.willy.mailbrief.data

import kotlinx.serialization.Serializable

/** Priority tiers shown on the widget. */
enum class Priority(val label: String) { HIGH("Tinggi"), MEDIUM("Sedang"), LOW("Rendah") }

/** How the sender relates to the signed-in user inside the organisation. */
enum class Relation(val label: String) {
    MANAGER("Atasan langsung"),
    UPPER_CHAIN("Atasan di atasnya"),
    PEER("Rekan satu atasan"),
    DIRECT_REPORT("Tim langsung"),
    SAME_DEPARTMENT("Satu departemen"),
    SAME_COMPANY("Satu perusahaan"),
    VIP("VIP"),
    EXTERNAL("Eksternal"),
    UNKNOWN("Email"), // Outlook-app mode: relationship not known from a notification
}

@Serializable
data class Person(
    val id: String = "",
    val name: String = "",
    val email: String = "",
    val jobTitle: String? = null,
    val department: String? = null,
    val companyName: String? = null,
)

/** The signed-in user's position in the org chart, refreshed weekly. */
@Serializable
data class OrgContext(
    val me: Person,
    val managerChain: List<Person> = emptyList(), // [0] = direct manager, [1] = their manager, ...
    val directReports: List<Person> = emptyList(),
    val peers: List<Person> = emptyList(),
    val fetchedAt: Long = 0L,
) {
    val companyDomain: String get() = me.email.substringAfter('@', "").lowercase()
}

@Serializable
data class MailItem(
    val id: String,
    val conversationId: String = "",
    val subject: String,
    val fromName: String,
    val fromEmail: String,
    val receivedAt: Long,
    val webLink: String,
    val isRead: Boolean,
    val senderTitle: String? = null,
    val relation: Relation = Relation.EXTERNAL,
    val priority: Priority = Priority.LOW,
    val score: Int = 0,
    val reasons: List<String> = emptyList(),
    val isApproval: Boolean = false,
    val approvalDue: Long? = null,
    val summary: String = "",
)

/** One digest = what the widget shows. */
@Serializable
data class Digest(
    val generatedAt: Long = 0L,
    val windowHours: Int = 24,
    val headline: String = "",
    val bullets: List<String> = emptyList(),
    val items: List<MailItem> = emptyList(),
    val signedIn: Boolean = false,
    val error: String? = null,
) {
    val total get() = items.size
    val unread get() = items.count { !it.isRead }
    val highCount get() = items.count { it.priority == Priority.HIGH }
    val approvalCount get() = items.count { it.isApproval }
}

/** An approval request that still needs the user's action. */
@Serializable
data class PendingApproval(
    val messageId: String,
    val conversationId: String,
    val subject: String,
    val fromName: String,
    val webLink: String,
    val firstSeen: Long,
    val due: Long? = null,
    val lastReminded: Long = 0L,
    val snoozedUntil: Long = 0L,
    val done: Boolean = false,
)

/** A mail captured from a Microsoft Outlook for Android notification ("Aplikasi Outlook" mode). */
@Serializable
data class CapturedMail(
    val id: String,
    val key: String,
    val sender: String,
    val subject: String,
    val preview: String = "",
    val account: String? = null,
    val postedAt: Long,
    val read: Boolean = false,
    val hidden: Boolean = false,
)
