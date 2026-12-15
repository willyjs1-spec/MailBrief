package com.willy.mailbrief.ui

import android.app.Activity
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.willy.mailbrief.ServiceLocator
import com.willy.mailbrief.auth.AppSignature
import com.willy.mailbrief.auth.AuthConfig
import com.willy.mailbrief.auth.AuthStatus
import com.willy.mailbrief.auth.friendlyAuthError
import android.service.notification.NotificationListenerService
import com.willy.mailbrief.data.Digest
import com.willy.mailbrief.data.MailSource
import com.willy.mailbrief.outlookapp.OutlookApp
import com.willy.mailbrief.data.MailServerConfig
import com.willy.mailbrief.mail.MailProtocolClient
import com.willy.mailbrief.mail.Protocol
import com.willy.mailbrief.mail.WebmailReader
import com.willy.mailbrief.mail.friendlyMailError
import com.willy.mailbrief.data.OrgContext
import com.willy.mailbrief.data.PendingApproval
import com.willy.mailbrief.data.Person
import com.willy.mailbrief.data.Settings
import com.willy.mailbrief.sync.SyncScheduler
import com.willy.mailbrief.widget.MailBriefWidget
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** Everything the "Akun Outlook" menu shows. */
data class AuthUi(
    val status: AuthStatus = AuthStatus.NotConfigured,
    val clientId: String = "",
    val tenant: String = "",
    val profile: Person? = null,
    val manager: Person? = null,
    val orgAccess: Boolean? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val testResult: String? = null,
)

/** Status of the "Aplikasi Outlook" connection. */
data class OutlookAppUi(
    val installed: Boolean = false,
    val access: Boolean = false,
    val captured24h: Int = 0,
    val unread24h: Int = 0,
    val hidden24h: Int = 0,
    val lastCaptured: Long? = null,
    val accounts: List<String> = emptyList(),
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val sl = ServiceLocator.get(app)

    val settings: StateFlow<Settings> = sl.settings.flow.stateIn(viewModelScope, SharingStarted.Eagerly, Settings())
    val digest: StateFlow<Digest> = sl.snapshots.digestFlow.stateIn(viewModelScope, SharingStarted.Eagerly, Digest())
    val approvals: StateFlow<List<PendingApproval>> = sl.snapshots.approvalsFlow
        .map { list -> list.filter { !it.done }.sortedBy { it.due ?: Long.MAX_VALUE } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _auth = MutableStateFlow(AuthUi())
    val auth: StateFlow<AuthUi> = _auth
    private val _org = MutableStateFlow<OrgContext?>(null)
    val org: StateFlow<OrgContext?> = _org
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message
    private val _hasApiKey = MutableStateFlow(sl.settings.claudeApiKey() != null)
    val hasApiKey: StateFlow<Boolean> = _hasApiKey

    /** Values the IT team registers in Azure (fixed for this APK's signing key). */
    val signatureHash: String = runCatching { AppSignature.hash(app) }.getOrDefault("-")
    val redirectUri: String = runCatching { AppSignature.redirectUri(app) }.getOrDefault("-")
    val packageName: String = app.packageName

    private val _outlookApp = MutableStateFlow(OutlookAppUi())
    val outlookApp: StateFlow<OutlookAppUi> = _outlookApp

    init { refreshAuth(); refreshOutlookApp() }

    // ------------------------------------------------------------------ Outlook for Android (notification mode)
    fun refreshOutlookApp() = viewModelScope.launch {
        val ctx = getApplication<Application>()
        val since = System.currentTimeMillis() - 24 * 3600_000L
        val list = sl.snapshots.captured().filter { it.postedAt >= since }
        val access = OutlookApp.hasNotificationAccess(ctx)
        _outlookApp.value = OutlookAppUi(
            installed = OutlookApp.isInstalled(ctx),
            access = access,
            captured24h = list.size,
            unread24h = list.count { !it.read },
            hidden24h = list.count { it.hidden },
            lastCaptured = list.maxOfOrNull { it.postedAt },
            accounts = list.mapNotNull { it.account }.distinct(),
        )
        if (access) runCatching { NotificationListenerService.requestRebind(OutlookApp.listenerComponent(ctx)) }
    }

    fun setSource(source: MailSource) = viewModelScope.launch {
        sl.settings.update { it.copy(mailSource = source) }
        _message.value = "Sumber email: ${source.label}"
        refreshOutlookApp()
        syncNow()
    }

    fun testOutlookApp() = viewModelScope.launch {
        refreshOutlookApp().join()
        val a = _outlookApp.value
        _message.value = when {
            !a.installed -> "Aplikasi Microsoft Outlook belum terpasang"
            !a.access -> "MailBrief belum diizinkan membaca notifikasi"
            a.captured24h == 0 -> "Terhubung. Belum ada email Outlook dalam 24 jam — kirim email uji ke diri sendiri"
            else -> "Terhubung: ${a.captured24h} email tertangkap dalam 24 jam"
        }
        if (a.access) syncNow()
    }

    fun say(text: String) { _message.value = text }

    // ------------------------------------------------------------------ IMAP / POP3 / SMTP / Webmail
    val server: StateFlow<MailServerConfig> = sl.settings.serverFlow.stateIn(viewModelScope, SharingStarted.Eagerly, MailServerConfig())
    private val _hasPassword = MutableStateFlow(sl.settings.mailPassword() != null)
    val hasPassword: StateFlow<Boolean> = _hasPassword
    private val _protoBusy = MutableStateFlow(false)
    val protoBusy: StateFlow<Boolean> = _protoBusy
    private val _protoResult = MutableStateFlow<Pair<Boolean, String>?>(null) // ok?, text
    val protoResult: StateFlow<Pair<Boolean, String>?> = _protoResult

    fun saveServer(cfg: MailServerConfig, password: String?) = viewModelScope.launch {
        sl.settings.saveServer(cfg)
        if (!password.isNullOrEmpty()) { sl.settings.setMailPassword(password); _hasPassword.value = true }
        _protoResult.value = null
        _message.value = "Pengaturan server tersimpan"
    }

    fun forgetPassword() { sl.settings.setMailPassword(null); _hasPassword.value = false }

    private fun proto(block: suspend () -> String) = viewModelScope.launch {
        _protoBusy.value = true; _protoResult.value = null
        try {
            _protoResult.value = true to block()
        } catch (e: Exception) {
            val cfg = server.value
            val host = when (settings.value.mailSource) { MailSource.POP3 -> cfg.pop.host; else -> cfg.imap.host }
            _protoResult.value = false to friendlyMailError(e, host)
        } finally {
            _protoBusy.value = false
        }
    }

    /** Reads the last 24 hours over IMAP or POP3 and reports what came back. */
    fun testIncoming(pop: Boolean, draft: MailServerConfig? = null) = proto {
        val cfg = draft ?: server.value
        val list = if (pop) sl.mail.fetchPop(cfg, System.currentTimeMillis() - 24 * 3600_000L)
            else sl.mail.fetchImap(cfg, System.currentTimeMillis() - 24 * 3600_000L)
        syncNow()
        "Terhubung lewat ${if (pop) "POP3" else "IMAP"} ke ${if (pop) cfg.pop.host else cfg.imap.host}: ${list.size} email dalam 24 jam" +
            (list.firstOrNull()?.let { " · terbaru: \"${it.subject.take(40)}\"" } ?: "")
    }

    /** Sends a short test e-mail to the user's own address over SMTP. */
    fun testSmtp(draft: MailServerConfig? = null) = proto {
        val cfg = draft ?: server.value
        val to = cfg.smtpDigestTo.ifBlank { cfg.username }
        sl.mail.send(cfg, to, "Tes MailBrief (SMTP)", "Email uji dari MailBrief. Koneksi SMTP ke ${cfg.smtp.host}:${cfg.smtp.port} berhasil.")
        "Email uji terkirim ke $to lewat ${cfg.smtp.host}"
    }

    fun sendDigestNow() = proto {
        sl.digestMailer.send(sl.snapshots.digest())
        "Ringkasan terkirim ke ${server.value.smtpDigestTo.ifBlank { server.value.username }}"
    }

    /** OAuth 2.0 consent for IMAP / POP3 / SMTP on Microsoft 365 (needs the Azure configuration). */
    fun oauthConsent(activity: Activity, protocol: Protocol) = proto {
        sl.auth.consentScopes(activity, MailProtocolClient.OAUTH_SCOPES.getValue(protocol))
        refreshAuth()
        "Izin OAuth untuk ${protocol.label} diberikan"
    }

    fun testWebmail(draft: MailServerConfig? = null) = proto {
        val r = WebmailReader.read(getApplication(), (draft ?: server.value).webmailUrl)
        when (r.state) {
            "ok" -> { syncNow(); "Webmail terbaca: ${r.items.size} email di kotak masuk · terbaru: \"${r.items.first().subject.take(40)}\"" }
            "login" -> throw IllegalStateException("Belum masuk atau sesi berakhir. Tekan \"Masuk ke webmail\".")
            "empty" -> throw IllegalStateException("Halaman webmail terbuka, tetapi daftar email tidak terbaca. Buka webmail sekali, pastikan kotak masuk tampil, lalu coba lagi.")
            else -> throw IllegalStateException("Halaman webmail tidak selesai dimuat. Periksa koneksi lalu coba lagi.")
        }
    }

    fun signOutWebmail() {
        WebmailReader.clearSession()
        _protoResult.value = null
        _message.value = "Sesi webmail dihapus dari HP ini"
    }

    // ------------------------------------------------------------------ Outlook account
    fun refreshAuth() = viewModelScope.launch {
        val cfg = sl.auth.configStore.load()
        val status = sl.auth.status()
        _auth.update { it.copy(status = status, clientId = cfg?.clientId.orEmpty(), tenant = cfg?.tenant.orEmpty()) }
        _org.value = sl.snapshots.org()
        if (status is AuthStatus.SignedIn) loadProfile()
    }

    private suspend fun loadProfile() {
        runCatching { sl.graph.me() }
            .onSuccess { me ->
                val org = runCatching { sl.org.context() }.getOrNull()
                _org.value = org
                _auth.update { it.copy(profile = me, manager = org?.managerChain?.firstOrNull(), orgAccess = sl.auth.orgAccess, error = null) }
            }
            .onFailure { e -> _auth.update { it.copy(error = friendlyAuthError(e), orgAccess = sl.auth.orgAccess) } }
    }

    fun saveConfig(clientId: String, tenant: String) = busy {
        require(AuthConfig.isValidClientId(clientId)) { "Client ID harus berformat GUID, contoh 1a2b3c4d-…" }
        require(AuthConfig.isValidTenant(tenant)) { "Tenant harus berupa Tenant ID (GUID) atau domain perusahaan" }
        sl.auth.configure(AuthConfig(clientId.trim(), tenant.trim()))
        sl.snapshots.clearAll()
        _auth.update { it.copy(profile = null, manager = null, testResult = null) }
        _message.value = "Konfigurasi tersimpan. Silakan masuk."
    }

    fun signIn(activity: Activity) = busy {
        val acc = sl.auth.signIn(activity)
        sl.snapshots.clearAll()
        _message.value = "Masuk sebagai ${acc.username}"
        loadProfile()
        syncNow()
    }

    fun requestOrgAccess(activity: Activity) = busy {
        val ok = sl.auth.requestOrgAccess(activity)
        _message.value = if (ok) "Akses struktur organisasi aktif" else "Akses belum diberikan. Butuh persetujuan admin."
        sl.snapshots.clearAll() // re-read the org chart with the new permission
        loadProfile()
        syncNow()
    }

    /** Reads the profile and counts inbox mail of the last 24 hours. */
    fun testConnection() = busy {
        val me = sl.graph.me()
        val count = sl.graph.inboxSince(System.currentTimeMillis() - 24 * 3600_000L, limit = 100).size
        _auth.update {
            it.copy(testResult = "Terhubung sebagai ${me.name} · $count email masuk dalam 24 jam terakhir · " +
                "struktur organisasi: ${if (sl.auth.orgAccess == true) "aktif" else "belum aktif"}",
                orgAccess = sl.auth.orgAccess)
        }
    }

    fun signOut() = busy {
        sl.auth.signOut()
        sl.snapshots.clearAll()
        _auth.update { it.copy(profile = null, manager = null, orgAccess = null, testResult = null) }
        _org.value = null
        MailBriefWidget.refreshAll(getApplication())
    }

    fun resetConfig() = busy {
        sl.auth.signOut()
        sl.auth.configStore.clear()
        sl.snapshots.clearAll()
        _auth.value = AuthUi()
        MailBriefWidget.refreshAll(getApplication())
    }

    /** Ready-to-send note for the IT / Entra ID admin. */
    fun itRequestText(): String = """
        |Request: Microsoft Entra ID app registration for "MailBrief" (Outlook summary widget, read-only)
        |
        |1. App registration
        |   - Name: MailBrief
        |   - Supported account types: Accounts in this organizational directory only (single tenant)
        |2. Authentication > Add a platform > Android
        |   - Package name: $packageName
        |   - Signature hash: $signatureHash
        |   - Resulting redirect URI: $redirectUri
        |   - Allow public client flows: Yes
        |3. API permissions > Microsoft Graph > Delegated
        |   - User.Read, Mail.Read (read own profile and mailbox)
        |   - User.Read.All (read job title and manager chain for priority) - requires admin consent
        |   - Grant admin consent for the tenant
        |4. Please share back: Application (client) ID and Directory (tenant) ID
        |
        |The app only reads mail. It never sends, deletes or changes mailbox content.
    """.trimMargin()

    private fun busy(block: suspend () -> Unit) = viewModelScope.launch {
        _auth.update { it.copy(busy = true, error = null) }
        try {
            block()
        } catch (e: Exception) {
            _auth.update { it.copy(error = if (e is IllegalArgumentException) e.message else friendlyAuthError(e)) }
        } finally {
            val status = sl.auth.status()
            _auth.update { it.copy(busy = false, status = status, orgAccess = sl.auth.orgAccess,
                clientId = sl.auth.configStore.load()?.clientId.orEmpty(), tenant = sl.auth.configStore.load()?.tenant.orEmpty()) }
        }
    }

    // ------------------------------------------------------------------ settings and sync
    fun update(transform: (Settings) -> Settings) = viewModelScope.launch {
        val before = settings.value
        sl.settings.update(transform)
        val after = sl.settings.current()
        if (before.soundUri != after.soundUri) sl.notifier.refreshChannels(after)
        if (before.intervalMinutes != after.intervalMinutes || before.syncEnabled != after.syncEnabled ||
            before.approvalReminderEnabled != after.approvalReminderEnabled
        ) SyncScheduler.apply(getApplication(), after, userChanged = true)
    }

    fun syncNow() {
        SyncScheduler.syncNow(getApplication())
        _message.value = "Sinkronisasi dimulai…"
    }

    fun previewSound() = sl.notifier.preview(settings.value)

    fun setApiKey(key: String) {
        sl.settings.setClaudeApiKey(key.ifBlank { null })
        _hasApiKey.value = key.isNotBlank()
    }

    fun markApprovalDone(id: String) = viewModelScope.launch {
        sl.snapshots.updateApproval(id) { it.copy(done = true) }
        MailBriefWidget.refreshAll(getApplication())
    }

    fun consumeMessage() { _message.value = null }
}
