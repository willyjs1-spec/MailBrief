package com.willy.mailbrief.mail

import com.sun.mail.pop3.POP3Folder
import com.willy.mailbrief.auth.AuthManager
import com.willy.mailbrief.data.Endpoint
import com.willy.mailbrief.data.MailAuth
import com.willy.mailbrief.data.MailServerConfig
import com.willy.mailbrief.data.Security
import com.willy.mailbrief.data.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Date
import java.util.Properties
import javax.mail.Address
import javax.mail.FetchProfile
import javax.mail.Flags
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.UIDFolder
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeBodyPart
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeMultipart
import javax.mail.search.ComparisonTerm
import javax.mail.search.ReceivedDateTerm

/** A mail read over IMAP or POP3. */
data class FetchedMail(
    val id: String,
    val subject: String,
    val fromName: String,
    val fromEmail: String,
    val receivedAt: Long,
    val read: Boolean,
    val body: String,
)

enum class Protocol(val label: String) { IMAP("IMAP"), POP3("POP3"), SMTP("SMTP") }

/**
 * IMAP / POP3 / SMTP client (JavaMail). Login with the user's password or with an OAuth 2.0 token
 * (XOAUTH2, required by Microsoft 365 and Outlook.com for POP and IMAP).
 * Mailboxes are opened read-only: MailBrief never deletes, moves or marks mail.
 */
class MailProtocolClient(private val settings: SettingsStore, private val auth: AuthManager) {

    companion object {
        val OAUTH_SCOPES = mapOf(
            Protocol.IMAP to listOf("https://outlook.office.com/IMAP.AccessAsUser.All"),
            Protocol.POP3 to listOf("https://outlook.office.com/POP.AccessAsUser.All"),
            Protocol.SMTP to listOf("https://outlook.office.com/SMTP.Send"),
        )
        private const val MAX_BODY_BYTES = 400_000
    }

    private suspend fun secret(cfg: MailServerConfig, p: Protocol): String = when (cfg.auth) {
        MailAuth.PASSWORD -> settings.mailPassword() ?: throw IllegalStateException("Isi kata sandi email terlebih dahulu di menu Akun Outlook")
        MailAuth.OAUTH_MICROSOFT -> auth.tokenForScopes(OAUTH_SCOPES.getValue(p))
    }

    private fun props(prefix: String, e: Endpoint, oauth: Boolean): Properties = Properties().apply {
        put("mail.$prefix.host", e.host)
        put("mail.$prefix.port", e.port.toString())
        put("mail.$prefix.connectiontimeout", "15000")
        put("mail.$prefix.timeout", "30000")
        put("mail.$prefix.writetimeout", "30000")
        when (e.security) {
            Security.SSL_TLS -> { put("mail.$prefix.ssl.enable", "true"); put("mail.$prefix.ssl.checkserveridentity", "true") }
            Security.STARTTLS -> { put("mail.$prefix.starttls.enable", "true"); put("mail.$prefix.starttls.required", "true"); put("mail.$prefix.ssl.checkserveridentity", "true") }
            Security.NONE -> Unit
        }
        if (oauth) {
            put("mail.$prefix.auth.mechanisms", "XOAUTH2")
            put("mail.$prefix.auth.login.disable", "true")
            put("mail.$prefix.auth.plain.disable", "true")
        }
    }

    // ------------------------------------------------------------------ IMAP
    suspend fun fetchImap(cfg: MailServerConfig, sinceMillis: Long, limit: Int = 60): List<FetchedMail> = withContext(Dispatchers.IO) {
        require(cfg.username.isNotBlank()) { "Isi alamat email / nama pengguna" }
        val oauth = cfg.auth == MailAuth.OAUTH_MICROSOFT
        val session = Session.getInstance(props("imap", cfg.imap, oauth))
        val store = session.getStore("imap")
        store.connect(cfg.imap.host, cfg.imap.port, cfg.username, secret(cfg, Protocol.IMAP))
        try {
            val inbox = store.getFolder("INBOX")
            inbox.open(Folder.READ_ONLY) // read-only: reading never marks mail as read
            val found = inbox.search(ReceivedDateTerm(ComparisonTerm.GE, Date(sinceMillis - 24 * 3600_000L)))
            val fp = FetchProfile().apply { add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.FLAGS); add(UIDFolder.FetchProfileItem.UID) }
            inbox.fetch(found, fp)
            val uidFolder = inbox as? UIDFolder
            val out = found.sortedByDescending { it.receivedDate ?: it.sentDate ?: Date(0) }
                .filter { (it.receivedDate ?: it.sentDate ?: Date(0)).time >= sinceMillis }
                .take(limit)
                .map { m ->
                    val uid = uidFolder?.getUID(m)?.toString() ?: (m as? MimeMessage)?.messageID ?: m.messageNumber.toString()
                    toFetched("imap:" + uid, m, read = m.isSet(Flags.Flag.SEEN))
                }
            inbox.close(false)
            out
        } finally {
            runCatching { store.close() }
        }
    }

    // ------------------------------------------------------------------ POP3
    suspend fun fetchPop(cfg: MailServerConfig, sinceMillis: Long, limit: Int = 60): List<FetchedMail> = withContext(Dispatchers.IO) {
        require(cfg.username.isNotBlank()) { "Isi alamat email / nama pengguna" }
        val oauth = cfg.auth == MailAuth.OAUTH_MICROSOFT
        val session = Session.getInstance(props("pop3", cfg.pop, oauth))
        val store = session.getStore("pop3")
        store.connect(cfg.pop.host, cfg.pop.port, cfg.username, secret(cfg, Protocol.POP3))
        try {
            val inbox = store.getFolder("INBOX")
            inbox.open(Folder.READ_ONLY) // POP3: nothing is deleted from the server
            val count = inbox.messageCount
            if (count == 0) return@withContext emptyList()
            // POP3 has no search: take the newest messages (highest numbers) and filter by date.
            val msgs = inbox.getMessages(maxOf(1, count - limit * 2 + 1), count)
            val fp = FetchProfile().apply { add(FetchProfile.Item.ENVELOPE); add(UIDFolder.FetchProfileItem.UID) }
            inbox.fetch(msgs, fp)
            val pop = inbox as? POP3Folder
            val out = msgs.reversed()
                .filter { (it.sentDate ?: it.receivedDate ?: Date(0)).time >= sinceMillis }
                .take(limit)
                .map { m -> toFetched("pop:" + (pop?.getUID(m) ?: (m as? MimeMessage)?.messageID ?: m.messageNumber.toString()), m, read = false) }
            inbox.close(false)
            out
        } finally {
            runCatching { store.close() }
        }
    }

    // ------------------------------------------------------------------ SMTP
    suspend fun send(cfg: MailServerConfig, to: String, subject: String, text: String, html: String? = null, fromName: String = "MailBrief") =
        withContext(Dispatchers.IO) {
            require(cfg.username.isNotBlank()) { "Isi alamat email / nama pengguna" }
            val oauth = cfg.auth == MailAuth.OAUTH_MICROSOFT
            val p = props("smtp", cfg.smtp, oauth).apply {
                put("mail.smtp.auth", "true")
                put("mail.smtp.from", cfg.username)
            }
            val session = Session.getInstance(p)
            val msg = MimeMessage(session).apply {
                setFrom(InternetAddress(cfg.username, fromName, "UTF-8"))
                setRecipients(Message.RecipientType.TO, InternetAddress.parse(to))
                setSubject(subject, "UTF-8")
                sentDate = Date()
                if (html == null) setText(text, "UTF-8")
                else setContent(MimeMultipart("alternative").apply {
                    addBodyPart(MimeBodyPart().apply { setText(text, "UTF-8") })
                    addBodyPart(MimeBodyPart().apply { setContent(html, "text/html; charset=UTF-8") })
                })
                saveChanges()
            }
            val transport = session.getTransport("smtp")
            transport.connect(cfg.smtp.host, cfg.smtp.port, cfg.username, secret(cfg, Protocol.SMTP))
            try {
                transport.sendMessage(msg, msg.allRecipients)
            } finally {
                runCatching { transport.close() }
            }
        }

    // ------------------------------------------------------------------ helpers
    private fun toFetched(id: String, m: Message, read: Boolean): FetchedMail {
        val from = m.from?.firstOrNull()
        val (name, email) = person(from)
        val body = runCatching { if (m.size in 0..MAX_BODY_BYTES || m.size < 0) MimeText.extract(m) else "" }.getOrDefault("")
        return FetchedMail(
            id = id,
            subject = m.subject?.takeIf { it.isNotBlank() } ?: "(tanpa subjek)",
            fromName = name, fromEmail = email,
            receivedAt = (m.receivedDate ?: m.sentDate ?: Date()).time,
            read = read, body = body,
        )
    }

    private fun person(a: Address?): Pair<String, String> = when (a) {
        is InternetAddress -> (a.personal?.takeIf { it.isNotBlank() } ?: a.address.orEmpty()) to a.address.orEmpty().lowercase()
        null -> "(pengirim tidak diketahui)" to ""
        else -> a.toString() to ""
    }
}

/** Plain text of a MIME message: first text/plain part, else text/html with tags removed. */
object MimeText {
    fun extract(p: Part, depth: Int = 0): String {
        if (depth > 6) return ""
        return when {
            p.isMimeType("text/plain") -> (p.content as? String).orEmpty()
            p.isMimeType("text/html") -> htmlToText((p.content as? String).orEmpty())
            p.isMimeType("multipart/*") -> {
                val mp = p.content as Multipart
                val parts = (0 until mp.count).map { mp.getBodyPart(it) }
                    .filter { !Part.ATTACHMENT.equals(it.disposition, ignoreCase = true) }
                parts.firstOrNull { it.isMimeType("text/plain") }?.let { extract(it, depth + 1) }
                    ?: parts.firstNotNullOfOrNull { extract(it, depth + 1).takeIf { t -> t.isNotBlank() } }
                    ?: ""
            }
            p.isMimeType("message/rfc822") -> (p.content as? Part)?.let { extract(it, depth + 1) }.orEmpty()
            else -> ""
        }.take(6000)
    }

    fun htmlToText(html: String): String = html
        .replace(Regex("(?is)<(script|style|head)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</tr>|</li>"), "\n")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex("\\n\\s*\\n+"), "\n")
        .trim()
}
