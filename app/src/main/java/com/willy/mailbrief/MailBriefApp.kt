package com.willy.mailbrief

import android.app.Application
import com.willy.mailbrief.sync.SyncScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MailBriefApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        appScope.launch {
            val sl = ServiceLocator.get(this@MailBriefApp)
            val s = sl.settings.current()
            sl.notifier.refreshChannels(s)
            SyncScheduler.apply(this@MailBriefApp, s)
        }
    }
}
