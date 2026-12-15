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
