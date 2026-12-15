package com.willy.mailbrief.mail

import com.willy.mailbrief.auth.NotConfiguredException
import com.willy.mailbrief.auth.NotSignedInException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Short, actionable Indonesian messages for IMAP / POP3 / SMTP / Webmail failures. */
fun friendlyMailError(e: Throwable, host: String = ""): String {
    val chain = generateSequence(e) { it.cause }.take(6).toList()
    val m = chain.joinToString(" | ") { it.message.orEmpty() }
    val microsoft = host.endsWith("office365.com", true) || host.endsWith("outlook.com", true)
    return when {
        chain.any { it is NotSignedInException || it is NotConfiguredException || it is IllegalArgumentException || it is IllegalStateException } ->
            chain.first { it is NotSignedInException || it is NotConfiguredException || it is IllegalArgumentException || it is IllegalStateException }.message.orEmpty()
        "SmtpClientAuthentication is disabled" in m ->
            "SMTP AUTH dimatikan oleh admin Microsoft 365 untuk kotak surat ini. Minta tim IT mengaktifkannya, atau matikan kirim ringkasan email."
        "5.7.30" in m || ("5.7.139" in m && "basic" in m.lowercase()) || "basic authentication is disabled" in m.lowercase() ||
            (microsoft && ("AUTHENTICATE failed" in m || "Authentication unsuccessful" in m || "LOGIN failed" in m || "535" in m)) ->
            "Microsoft 365 / Outlook.com menolak login dengan kata sandi (Basic auth sudah dimatikan Microsoft). Pilih login \"OAuth Microsoft 365\" (butuh pendaftaran Azure oleh IT) atau gunakan metode Webmail."
        "AUTHENTICATE failed" in m || "Authentication failed" in m || "LOGIN failed" in m || "Logon failure" in m ||
            "authentication" in m.lowercase() && "fail" in m.lowercase() || "535" in m || "-ERR" in m ->
            "Nama pengguna atau kata sandi ditolak server. Periksa lagi, atau tanyakan ke tim IT apakah POP/IMAP diizinkan untuk akun Anda."
        chain.any { it is UnknownHostException } -> "Server \"$host\" tidak ditemukan. Periksa nama server atau koneksi internet."
        chain.any { it is SocketTimeoutException } || "timed out" in m.lowercase() ->
            "Server tidak menjawab (timeout). Port mungkin diblokir jaringan kantor atau operator."
        chain.any { it is ConnectException } || "Connection refused" in m || "Couldn't connect" in m ->
            "Tidak bisa terhubung ke server. Periksa nama server, port, dan jenis keamanan."
        chain.any { it is SSLException } || "certificate" in m.lowercase() || "handshake" in m.lowercase() ->
            "Koneksi aman gagal. Coba jenis keamanan lain (SSL/TLS atau STARTTLS) atau periksa sertifikat server."
        "disabled" in m.lowercase() && ("pop" in m.lowercase() || "imap" in m.lowercase()) ->
            "Akses POP/IMAP dimatikan untuk akun ini. Minta tim IT mengaktifkannya, atau gunakan metode lain."
        else -> e.message?.take(160) ?: "Terjadi kesalahan koneksi email"
    }
}
