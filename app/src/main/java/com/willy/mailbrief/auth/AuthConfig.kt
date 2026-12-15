package com.willy.mailbrief.auth

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import com.willy.mailbrief.R
import kotlinx.serialization.json.*
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest

/** Azure app registration values entered in the app (or bundled at build time). */
data class AuthConfig(val clientId: String, val tenant: String) {
    companion object {
        private val guid = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
        fun isValidClientId(s: String) = guid.matches(s.trim())
        /** Tenant may be a GUID, a verified domain (company.co.id) or blank (any work account). */
        fun isValidTenant(s: String) = s.isBlank() || guid.matches(s.trim()) || Regex("""^[a-zA-Z0-9-]+(\.[a-zA-Z0-9-]+)+$""").matches(s.trim())
    }
}

class NotConfiguredException : Exception("Aplikasi belum dikonfigurasi: isi Client ID dari Azure terlebih dahulu")

sealed interface AuthStatus {
    data object NotConfigured : AuthStatus
    data object SignedOut : AuthStatus
    data class SignedIn(val username: String) : AuthStatus
}

/** Stores the Azure config entered by the user; falls back to res/raw/auth_config.json filled at build time. */
class AuthConfigStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("auth_config", Context.MODE_PRIVATE)

    fun load(): AuthConfig? {
        val id = prefs.getString("client_id", null)
        if (!id.isNullOrBlank()) return AuthConfig(id, prefs.getString("tenant", "").orEmpty())
        return bundled()
    }

    fun save(cfg: AuthConfig) = prefs.edit()
        .putString("client_id", cfg.clientId.trim()).putString("tenant", cfg.tenant.trim()).apply()

    fun clear() = prefs.edit().clear().apply()

    private fun bundled(): AuthConfig? = runCatching {
        val raw = context.resources.openRawResource(R.raw.auth_config).bufferedReader().use { it.readText() }
        val obj = Json.parseToJsonElement(raw).jsonObject
        val id = obj["client_id"]?.jsonPrimitive?.content.orEmpty()
        if (!AuthConfig.isValidClientId(id)) return null
        val tenant = obj["authorities"]?.jsonArray?.firstOrNull()?.jsonObject?.get("audience")?.jsonObject
            ?.get("tenant_id")?.jsonPrimitive?.content.orEmpty().takeUnless { it.startsWith("YOUR_") }.orEmpty()
        AuthConfig(id, tenant)
    }.getOrNull()
}

object AppSignature {
    /** Base64 SHA-1 of the APK signing certificate: what Azure calls the "Signature hash". */
    fun hash(context: Context): String {
        val pm = context.packageManager
        val cert: ByteArray = if (Build.VERSION.SDK_INT >= 28) {
            val si = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!
            (if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory).first().toByteArray()
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures!!.first().toByteArray()
        }
        return Base64.encodeToString(MessageDigest.getInstance("SHA-1").digest(cert), Base64.NO_WRAP)
    }

    fun redirectUri(context: Context): String =
        "msauth://${context.packageName}/${URLEncoder.encode(hash(context), "UTF-8")}"

    /** Writes the MSAL configuration for [cfg] to a private file and returns it. */
    fun writeMsalConfig(context: Context, cfg: AuthConfig): File {
        val json = buildJsonObject {
            put("client_id", cfg.clientId.trim())
            put("authorization_user_agent", "DEFAULT")
            put("redirect_uri", redirectUri(context))
            put("account_mode", "SINGLE")
            // Lets Microsoft Authenticator / Company Portal handle sign-in when the company requires it (Intune).
            put("broker_redirect_uri_registered", true)
            putJsonArray("authorities") {
                addJsonObject {
                    put("type", "AAD")
                    put("default", true)
                    putJsonObject("audience") {
                        if (cfg.tenant.isBlank()) put("type", "AzureADMultipleOrgs")
                        else { put("type", "AzureADMyOrg"); put("tenant_id", cfg.tenant.trim()) }
                    }
                }
            }
        }
        return File(context.filesDir, "msal_config.json").apply { writeText(json.toString()) }
    }
}

/** Turns MSAL / Entra ID errors into short, actionable Indonesian messages. */
fun friendlyAuthError(e: Throwable): String {
    val m = (e.message ?: "") + " " + (e.cause?.message ?: "")
    return when {
        e is NotConfiguredException -> e.message!!
        e is NotSignedInException -> e.message ?: "Belum masuk ke akun Outlook"
        "AADSTS50011" in m || "redirect_uri" in m.lowercase() ->
            "Redirect URI belum terdaftar di Azure. Minta tim IT mendaftarkan signature hash di menu ini (platform Android)."
        "AADSTS700016" in m -> "Client ID tidak ditemukan di tenant ini. Periksa Client ID dan Tenant."
        "AADSTS90002" in m || "AADSTS900023" in m -> "Tenant tidak dikenali. Gunakan Tenant ID (GUID) atau domain perusahaan."
        "AADSTS65001" in m || "AADSTS90094" in m || "AADSTS90008" in m ->
            "Izin aplikasi butuh persetujuan admin. Minta tim IT memberi admin consent untuk MailBrief."
        "AADSTS50105" in m -> "Akun Anda belum diberi akses ke aplikasi ini oleh admin."
        "AADSTS50020" in m -> "Akun ini bukan dari tenant yang dikonfigurasi."
        "AADSTS53000" in m || "AADSTS53003" in m ->
            "Diblokir kebijakan akses perusahaan. Perangkat mungkin harus terdaftar lewat Intune Company Portal."
        "AADSTS50076" in m || "AADSTS50079" in m -> "Perlu verifikasi MFA. Coba masuk lagi dan selesaikan MFA."
        "cancel" in m.lowercase() -> "Login dibatalkan."
        "network" in m.lowercase() || "UnknownHost" in m || "timeout" in m.lowercase() -> "Tidak ada koneksi internet. Coba lagi."
        else -> e.message?.take(180) ?: "Terjadi kesalahan saat masuk"
    }
}
