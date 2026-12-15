package com.willy.mailbrief

import android.content.Context
import com.willy.mailbrief.approval.ApprovalTracker
import com.willy.mailbrief.auth.AuthManager
import com.willy.mailbrief.data.SettingsStore
import com.willy.mailbrief.data.SnapshotStore
import com.willy.mailbrief.graph.GraphClient
import com.willy.mailbrief.notify.Notifier
import com.willy.mailbrief.priority.OrgDirectory
import com.willy.mailbrief.mail.DigestMailer
import com.willy.mailbrief.mail.MailProtocolClient
import com.willy.mailbrief.sync.MailSyncEngine

/** Minimal manual DI: one instance of each service per process. */
class ServiceLocator private constructor(private val appContext: Context) {
    val auth = AuthManager(appContext)
    val settings = SettingsStore(appContext)
    val snapshots = SnapshotStore(appContext)
    val notifier = Notifier(appContext)
    val graph = GraphClient { auth.accessToken() }
    val org = OrgDirectory(graph, snapshots)
    val approvals = ApprovalTracker(snapshots, notifier)
    val mail = MailProtocolClient(settings, auth)
    val engine = MailSyncEngine(appContext, graph, org, settings, snapshots, notifier, approvals, mail)
    val digestMailer = DigestMailer(settings, mail)
    /** Background work that must outlive a screen (e.g. marking mail as read after a tap). */
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    companion object {
        @Volatile private var instance: ServiceLocator? = null
        fun get(context: Context): ServiceLocator =
            instance ?: synchronized(this) { instance ?: ServiceLocator(context.applicationContext).also { instance = it } }
    }
}
