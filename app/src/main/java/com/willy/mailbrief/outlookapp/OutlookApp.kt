package com.willy.mailbrief.outlookapp

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

/** Helpers for the "Aplikasi Outlook" connection mode (Microsoft Outlook for Android). */
object OutlookApp {
    const val PACKAGE = "com.microsoft.office.outlook"
    val PACKAGES = setOf(PACKAGE, "com.microsoft.outlooklite")

    fun isOutlook(pkg: String?) = pkg != null && pkg in PACKAGES

    fun isInstalled(ctx: Context) = PACKAGES.any { runCatching { ctx.packageManager.getPackageInfo(it, 0) }.isSuccess }

    fun hasNotificationAccess(ctx: Context) =
        NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)

    fun listenerComponent(ctx: Context) = ComponentName(ctx, OutlookNotificationListener::class.java)

    /** False in the standard (sideload) build, which leaves the notification listener out for Play Protect. */
    fun isListenerDeclared(ctx: Context): Boolean =
        runCatching { ctx.packageManager.getServiceInfo(listenerComponent(ctx), 0) }.isSuccess

    /** Opens the system page where the user allows MailBrief to read notifications. */
    fun accessSettingsIntents(ctx: Context): List<Intent> = listOfNotNull(
        if (Build.VERSION.SDK_INT >= 30) Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, listenerComponent(ctx).flattenToString()) else null,
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
    )

    /** App info page: where "Allow restricted settings" lives for apps installed from a browser (Android 13+). */
    fun appInfoIntent(ctx: Context) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null))

    fun outlookNotificationSettingsIntent(): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, PACKAGE)

    fun installIntents(): List<Intent> = listOf(
        Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$PACKAGE")),
        Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$PACKAGE")),
    )

    /** Opens the Outlook app itself. */
    fun open(ctx: Context): Boolean {
        val launch = PACKAGES.firstNotNullOfOrNull { ctx.packageManager.getLaunchIntentForPackage(it) } ?: return false
        return runCatching { ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }

    /** Starts the first intent that resolves. */
    fun startFirst(ctx: Context, intents: List<Intent>): Boolean =
        intents.any { runCatching { ctx.startActivity(Intent(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
}

/**
 * Turns the text of an Outlook for Android mail notification into sender / subject / preview.
 * Pure Kotlin (no Android types) so it is unit-tested on the JVM.
 *
 * Outlook usually posts: title = sender name, text = subject, big text = subject + first lines,
 * sub text = the mailbox address. With Intune "hide notification content", the title is "Outlook"
 * and the text only says that new mail arrived.
 */
object OutlookParser {
    data class Parsed(val sender: String, val subject: String, val preview: String, val account: String?, val hidden: Boolean)

    private val hiddenText = Regex(
        """(?i)(new (mail|message|email)|\d+ new|email baru|pesan baru|anda (memiliki|punya)|you have)""",
    )

    fun parse(title: CharSequence?, text: CharSequence?, bigText: CharSequence?, subText: CharSequence?): Parsed? {
        val t = title?.toString()?.trim().orEmpty()
        val x = text?.toString()?.trim().orEmpty()
        val b = bigText?.toString()?.trim().orEmpty()
        val account = subText?.toString()?.trim()?.ifEmpty { null }
        if (t.isEmpty() && x.isEmpty() && b.isEmpty()) return null

        if (t.equals("Outlook", true) && (x.isEmpty() || hiddenText.containsMatchIn(x))) {
            return Parsed("Outlook", "Email baru (isi disembunyikan kebijakan perusahaan)", "", account, hidden = true)
        }

        val subject: String
        val preview: String
        when {
            x.isNotEmpty() && b.isNotEmpty() && b.startsWith(x) -> { subject = x; preview = b.removePrefix(x).trim() }
            x.contains('\n') -> { subject = x.substringBefore('\n').trim(); preview = x.substringAfter('\n').trim() }
            x.isEmpty() && b.contains('\n') -> { subject = b.substringBefore('\n').trim(); preview = b.substringAfter('\n').trim() }
            else -> { subject = x.ifEmpty { b }; preview = if (b.isNotEmpty() && b != x) b else "" }
        }
        return Parsed(
            sender = t.ifEmpty { "Outlook" },
            subject = subject.ifEmpty { "(tanpa subjek)" },
            preview = preview,
            account = account,
            hidden = false,
        )
    }
}
