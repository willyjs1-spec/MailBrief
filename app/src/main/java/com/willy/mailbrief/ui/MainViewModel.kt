package com.willy.mailbrief.ui

import android.app.Activity
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.willy.mailbrief.ServiceLocator
import com.willy.mailbrief.data.Digest
import com.willy.mailbrief.data.OrgContext
import com.willy.mailbrief.data.PendingApproval
import com.willy.mailbrief.data.Settings
import com.willy.mailbrief.sync.SyncScheduler
import com.willy.mailbrief.widget.MailBriefWidget
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val sl = ServiceLocator.get(app)

    val settings: StateFlow<Settings> = sl.settings.flow.stateIn(viewModelScope, SharingStarted.Eagerly, Settings())
    val digest: StateFlow<Digest> = sl.snapshots.digestFlow.stateIn(viewModelScope, SharingStarted.Eagerly, Digest())
    val approvals: StateFlow<List<PendingApproval>> = sl.snapshots.approvalsFlow
        .map { list -> list.filter { !it.done }.sortedBy { it.due ?: Long.MAX_VALUE } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _account = MutableStateFlow<String?>(null)
    val account: StateFlow<String?> = _account
    private val _org = MutableStateFlow<OrgContext?>(null)
    val org: StateFlow<OrgContext?> = _org
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message
    private val _hasApiKey = MutableStateFlow(sl.settings.claudeApiKey() != null)
    val hasApiKey: StateFlow<Boolean> = _hasApiKey

    init { refreshAccount() }

    private fun refreshAccount() = viewModelScope.launch {
        _account.value = sl.auth.account()?.username
        _org.value = sl.snapshots.org()
    }

    fun signIn(activity: Activity) = viewModelScope.launch {
        runCatching { sl.auth.signIn(activity) }
            .onSuccess { _account.value = it.username; syncNow() }
            .onFailure { _message.value = it.message ?: "Gagal masuk" }
    }

    fun signOut() = viewModelScope.launch {
        sl.auth.signOut()
        sl.snapshots.clearAll()
        _account.value = null; _org.value = null
        MailBriefWidget.refreshAll(getApplication())
    }

    /** Saves settings and re-applies scheduler + sound channel immediately. */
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
        viewModelScope.launch { _org.value = sl.snapshots.org() }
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
