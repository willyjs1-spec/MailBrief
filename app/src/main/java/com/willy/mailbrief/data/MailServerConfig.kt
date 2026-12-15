package com.willy.mailbrief.data

import kotlinx.serialization.Serializable

@Serializable
enum class Security(val label: String) { SSL_TLS("SSL/TLS"), STARTTLS("STARTTLS"), NONE("Tanpa enkripsi") }

@Serializable
enum class MailAuth(val label: String) { PASSWORD("Kata sandi"), OAUTH_MICROSOFT("OAuth Microsoft 365") }

@Serializable
enum class ServerPreset(val label: String) {
    MICROSOFT_365("Microsoft 365 / Outlook.com"),
    EXCHANGE_ONPREM("Exchange kantor (on-premises)"),
    CUSTOM("Server lain (manual)"),
}

@Serializable
data class Endpoint(val host: String, val port: Int, val security: Security)

/** Server settings for the IMAP, POP3, SMTP and Webmail methods. The password is kept separately, encrypted. */
@Serializable
data class MailServerConfig(
    val preset: ServerPreset = ServerPreset.MICROSOFT_365,
    val username: String = "",
    val auth: MailAuth = MailAuth.PASSWORD,
    val imap: Endpoint = Endpoint("outlook.office365.com", 993, Security.SSL_TLS),
    val pop: Endpoint = Endpoint("outlook.office365.com", 995, Security.SSL_TLS),
    val smtp: Endpoint = Endpoint("smtp.office365.com", 587, Security.STARTTLS),
    val webmailUrl: String = "https://outlook.office.com/mail/",
    // Daily summary e-mail over SMTP
    val smtpDigestEnabled: Boolean = false,
    val smtpDigestTo: String = "",
    val smtpDigestHour: Int = 7,
    val smtpLastSentDay: String = "",
) {
    val domain: String get() = username.substringAfter('@', "").lowercase()

    /** Applies the server defaults of a preset; keeps the user name and digest settings. */
    fun withPreset(p: ServerPreset): MailServerConfig = when (p) {
        ServerPreset.MICROSOFT_365 -> copy(
            preset = p,
            imap = Endpoint("outlook.office365.com", 993, Security.SSL_TLS),
            pop = Endpoint("outlook.office365.com", 995, Security.SSL_TLS),
            smtp = Endpoint("smtp.office365.com", 587, Security.STARTTLS),
            webmailUrl = "https://outlook.office.com/mail/",
        )
        ServerPreset.EXCHANGE_ONPREM -> {
            val host = if (domain.isNotBlank()) "mail.$domain" else "mail.perusahaan.co.id"
            copy(
                preset = p, auth = MailAuth.PASSWORD,
                imap = Endpoint(host, 993, Security.SSL_TLS),
                pop = Endpoint(host, 995, Security.SSL_TLS),
                smtp = Endpoint(host, 587, Security.STARTTLS),
                webmailUrl = "https://$host/owa/",
            )
        }
        ServerPreset.CUSTOM -> copy(preset = p)
    }

    /** True when the chosen server only accepts OAuth for POP/IMAP (Microsoft cloud). */
    val passwordBlockedForPopImap: Boolean
        get() = auth == MailAuth.PASSWORD && listOf(imap.host, pop.host).any {
            it.endsWith("office365.com", true) || it.endsWith("outlook.com", true)
        }
}
