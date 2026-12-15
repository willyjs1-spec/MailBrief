package com.willy.mailbrief

import com.willy.mailbrief.data.MailAuth
import com.willy.mailbrief.data.MailServerConfig
import com.willy.mailbrief.data.Security
import com.willy.mailbrief.data.ServerPreset
import com.willy.mailbrief.mail.MimeText
import com.willy.mailbrief.mail.friendlyMailError
import org.junit.Assert.*
import org.junit.Test
import java.net.UnknownHostException

class ProtocolLogicTest {

    @Test fun microsoftPresetUsesOfficialServers() {
        val c = MailServerConfig(username = "willy@ioh.co.id").withPreset(ServerPreset.MICROSOFT_365)
        assertEquals("outlook.office365.com", c.imap.host); assertEquals(993, c.imap.port); assertEquals(Security.SSL_TLS, c.imap.security)
        assertEquals("outlook.office365.com", c.pop.host); assertEquals(995, c.pop.port)
        assertEquals("smtp.office365.com", c.smtp.host); assertEquals(587, c.smtp.port); assertEquals(Security.STARTTLS, c.smtp.security)
        assertTrue("password must be flagged for Microsoft POP/IMAP", c.passwordBlockedForPopImap)
        assertFalse(c.copy(auth = MailAuth.OAUTH_MICROSOFT).passwordBlockedForPopImap)
    }

    @Test fun exchangePresetDerivesHostFromDomain() {
        val c = MailServerConfig(username = "willy@ioh.co.id").withPreset(ServerPreset.EXCHANGE_ONPREM)
        assertEquals("mail.ioh.co.id", c.imap.host)
        assertEquals("https://mail.ioh.co.id/owa/", c.webmailUrl)
        assertFalse(c.passwordBlockedForPopImap)
    }

    @Test fun htmlBodyBecomesText() {
        val t = MimeText.htmlToText("<html><style>p{}</style><body><p>Mohon&nbsp;persetujuan</p><br>PO &amp; invoice</body></html>")
        assertTrue(t.contains("Mohon persetujuan"))
        assertTrue(t.contains("PO & invoice"))
        assertFalse(t.contains("<"))
    }

    @Test fun friendlyErrors() {
        val ms = friendlyMailError(javax.mail.AuthenticationFailedException("AUTHENTICATE failed."), "outlook.office365.com")
        assertTrue(ms, ms.contains("Basic auth") || ms.contains("OAuth"))
        val other = friendlyMailError(javax.mail.AuthenticationFailedException("LOGIN failed"), "mail.ioh.co.id")
        assertTrue(other, other.contains("ditolak"))
        val dns = friendlyMailError(javax.mail.MessagingException("x", UnknownHostException("mail.salah")), "mail.salah")
        assertTrue(dns, dns.contains("tidak ditemukan"))
        val smtp = friendlyMailError(Exception("550 5.7.30 Basic authentication is not supported for Client Submission."), "smtp.office365.com")
        assertTrue(smtp, smtp.contains("OAuth"))
    }
}
