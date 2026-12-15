package com.willy.mailbrief

import android.Manifest
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.view.View
import android.widget.FrameLayout
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.compose
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.microsoft.identity.client.PublicClientApplication
import com.willy.mailbrief.auth.AppSignature
import com.willy.mailbrief.auth.AuthConfig
import com.willy.mailbrief.data.*
import com.willy.mailbrief.ui.MainActivity
import com.willy.mailbrief.widget.MailBriefWidget
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Screenshots go to /sdcard/Android/data/com.willy.mailbrief/files/shots (pulled by CI). */
object Shots {
    fun save(context: Context, name: String, bmp: Bitmap) {
        val dir = File(context.getExternalFilesDir(null), "shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

object FakeData {
    private val now = System.currentTimeMillis()
    private fun item(i: Int, from: String, title: String, rel: Relation, p: Priority, subject: String, summary: String, appr: Boolean = false, read: Boolean = false) =
        MailItem(
            id = "m$i", conversationId = "c$i", subject = subject, fromName = from, fromEmail = "u$i@company.co.id",
            receivedAt = now - i * 37 * 60_000L, webLink = "https://outlook.office.com/mail/id/m$i", isRead = read,
            senderTitle = title, relation = rel, priority = p, score = 100 - i * 8, isApproval = appr, summary = summary,
        )

    fun digest() = Digest(
        generatedAt = now, windowHours = 24,
        headline = "12 email dalam 24 jam — 3 prioritas tinggi, 2 menunggu approval Anda.",
        bullets = listOf("Approval · Rina: PO perangkat Q1 perlu disetujui sebelum 18 Des", "Atasan langsung · Budi: minta update collection rate"),
        items = listOf(
            item(1, "Rina Wulandari", "Director Customer Operations", Relation.UPPER_CHAIN, Priority.HIGH, "Mohon persetujuan PO perangkat Q1", "Butuh approval sebelum 18 Des 2026 untuk proses vendor.", appr = true),
            item(2, "Budi Santoso", "Chief Operating Officer", Relation.MANAGER, Priority.HIGH, "Update collection rate untuk rapat besok", "Minta 3 poin utama dan rencana tindak lanjut."),
            item(3, "Ali Pirmansyah", "AVP Billing & Collection", Relation.DIRECT_REPORT, Priority.HIGH, "Approval write-off batch Desember", "Menunggu keputusan untuk 1.240 akun.", appr = true),
            item(4, "Dewi Lestari", "Manager Payment Reconciliation", Relation.SAME_DEPARTMENT, Priority.MEDIUM, "Draft SOP refund rev. 2", "Masukan ditunggu hingga Jumat."),
            item(5, "Vendor Gateway", "Payment partner", Relation.EXTERNAL, Priority.LOW, "Jadwal maintenance 20 Des", "Downtime 01.00–03.00 WIB.", read = true),
        ),
        signedIn = true,
    )
}

@RunWith(AndroidJUnit4::class)
class DeviceTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = instr.targetContext

    @get:Rule
    val notifications: GrantPermissionRule =
        if (Build.VERSION.SDK_INT >= 33) GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS) else GrantPermissionRule.grant()

    /** CI emulators are CPU-starved: close "X isn't responding" dialogs from the system launcher by choosing Wait. */
    private fun dismissSystemAnr(device: UiDevice) {
        repeat(3) {
            val wait = device.findObject(By.text("Wait")) ?: return
            try { wait.click() } catch (e: androidx.test.uiautomator.StaleObjectException) { }
            device.waitForIdle(); Thread.sleep(800)
        }
    }

    /** MSAL must accept the config the app generates (redirect URI + manifest intent filter + signature). */
    @Test
    fun msalAcceptsGeneratedConfig() {
        val file = AppSignature.writeMsalConfig(ctx, AuthConfig("11111111-2222-3333-4444-555555555555", "contoso.onmicrosoft.com"))
        val app = PublicClientApplication.createSingleAccountPublicClientApplication(ctx, file)
        assertNotNull(app)
        assertNull(app.currentAccount.currentAccount)
        assertTrue(AppSignature.redirectUri(ctx).startsWith("msauth://com.willy.mailbrief/"))
    }

    /** A scheduler run without Azure config must not crash; the digest reports "not signed in". */
    @Test
    fun syncWithoutConfigDoesNotCrash() = runBlocking {
        val sl = ServiceLocator.get(ctx)
        sl.auth.configStore.clear()
        val d = sl.engine.run(notify = false)
        assertFalse(d.signedIn)
    }

    /** Renders the Home-screen widget at the 4 design sizes, in light and dark mode, with sample data. */
    @Test
    fun widgetRendersAllSizes() = runBlocking {
        val store = ServiceLocator.get(ctx).snapshots
        store.saveDigest(FakeData.digest())
        store.saveApprovals(FakeData.digest().items.filter { it.isApproval }.map {
            PendingApproval(it.id, it.conversationId, it.subject, it.fromName, it.webLink, it.receivedAt)
        })
        val sizes = linkedMapOf(
            "small" to DpSize(170.dp, 180.dp), "wide" to DpSize(350.dp, 180.dp),
            "tall" to DpSize(170.dp, 380.dp), "large" to DpSize(350.dp, 400.dp),
        )
        for ((name, size) in sizes) {
            val rv = MailBriefWidget().compose(ctx, size = size)
            for (dark in listOf(false, true)) {
                val bmp = render(rv, size, dark)
                assertTrue("widget $name rendered empty", bmp.width > 0)
                Shots.save(ctx, "widget-$name-${if (dark) "dark" else "light"}", bmp)
            }
        }
    }

    private fun render(rv: android.widget.RemoteViews, size: DpSize, dark: Boolean): Bitmap {
        val conf = Configuration(ctx.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                (if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
        }
        val themed = ctx.createConfigurationContext(conf)
        val d = themed.resources.displayMetrics.density
        val w = (size.width.value * d).toInt(); val h = (size.height.value * d).toInt()
        var out: Bitmap? = null
        instr.runOnMainSync {
            val parent = FrameLayout(themed)
            val view = rv.apply(themed, parent)
            parent.addView(view, FrameLayout.LayoutParams(w, h))
            parent.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            parent.layout(0, 0, w, h)
            // second pass lets list views fill their rows
            parent.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            parent.layout(0, 0, w, h)
            val pad = (16 * d).toInt()
            val bmp = Bitmap.createBitmap(w + pad * 2, h + pad * 2, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(if (dark) Color.rgb(32, 33, 36) else Color.rgb(205, 213, 228)) // stand-in wallpaper
            canvas.translate(pad.toFloat(), pad.toFloat())
            parent.draw(canvas)
            out = bmp
        }
        return out!!
    }

    /** Places the real widget on the launcher's Home screen (pin request + "Add") and takes a screenshot. */
    @Test
    fun widgetOnRealHomeScreen() {
        val awm = android.appwidget.AppWidgetManager.getInstance(ctx)
        org.junit.Assume.assumeTrue("launcher cannot pin widgets", awm.isRequestPinAppWidgetSupported)
        val device = UiDevice.getInstance(instr)
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            dismissSystemAnr(device)
            device.wait(Until.hasObject(By.textContains("Akun Outlook")), 15_000)
            // Stop scheduled syncs (no Outlook account on the emulator) so they cannot overwrite the sample data.
            androidx.work.WorkManager.getInstance(ctx).cancelAllWork().result.get()
            Thread.sleep(1_500)
            runBlocking {
                val store = ServiceLocator.get(ctx).snapshots
                store.saveDigest(FakeData.digest())
                store.saveApprovals(FakeData.digest().items.filter { it.isApproval }.map {
                    PendingApproval(it.id, it.conversationId, it.subject, it.fromName, it.webLink, it.receivedAt)
                })
            }
            sc.onActivity { act ->
                android.appwidget.AppWidgetManager.getInstance(act).requestPinAppWidget(
                    android.content.ComponentName(act, com.willy.mailbrief.widget.MailBriefWidgetReceiver::class.java), null, null)
            }
            val addButton = java.util.regex.Pattern.compile("(?i)(add( to home screen)?|tambahkan.*)")
            @Suppress("UNUSED_VARIABLE") var clicked = false
            for (attempt in 0 until 4) {
                val add = device.wait(Until.findObject(By.text(addButton)), 10_000)
                if (attempt == 0) Shots.save(ctx, "home-0-pin-dialog", instr.uiAutomation.takeScreenshot())
                if (add == null) { dismissSystemAnr(device); continue }
                try { add.click(); clicked = true; break } catch (e: androidx.test.uiautomator.StaleObjectException) { Thread.sleep(500) }
            }
        }
        device.pressHome()
        device.waitForIdle()
        // Find the widget on the Home screen (it may land on another page); its list must show email rows.
        var found = false
        for (page in 0 until 4) {
            dismissSystemAnr(device)
            if (device.wait(Until.hasObject(By.textContains("Belum dibaca")), 8_000)) { found = true; break }
            device.swipe((device.displayWidth * 0.85).toInt(), device.displayHeight / 2, (device.displayWidth * 0.15).toInt(), device.displayHeight / 2, 20)
        }
        Thread.sleep(3_000); device.waitForIdle()
        Shots.save(ctx, "home-1-widget", instr.uiAutomation.takeScreenshot())
        val ids = awm.getAppWidgetIds(android.content.ComponentName(ctx, com.willy.mailbrief.widget.MailBriefWidgetReceiver::class.java))
        assertTrue("widget not placed on the Home screen", ids.isNotEmpty())
        assertTrue("widget not visible on any Home page", found)
        assertTrue("widget list shows no email rows", device.wait(Until.hasObject(By.textContains("Mohon persetujuan PO")), 10_000))
        Shots.save(ctx, "home-2-widget-list", instr.uiAutomation.takeScreenshot())
    }

    private fun shell(cmd: String): String =
        instr.uiAutomation.executeShellCommand(cmd).let { pfd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().use { it.readText() }
        }

    /**
     * "Aplikasi Outlook" mode end to end: notification access granted (as the user does in Settings),
     * an Outlook-style mail notification is captured, the scheduler builds a digest from it.
     */
    @Test
    fun outlookAppModeEndToEnd() = runBlocking {
        val sl = ServiceLocator.get(ctx)
        shell("cmd notification allow_listener ${ctx.packageName}/${com.willy.mailbrief.outlookapp.OutlookNotificationListener::class.java.name}")
        Thread.sleep(1_500)
        assertTrue("notification access not granted", com.willy.mailbrief.outlookapp.OutlookApp.hasNotificationAccess(ctx))

        val now = System.currentTimeMillis()
        fun outlookStyle(title: String, text: String, big: String?) =
            androidx.core.app.NotificationCompat.Builder(ctx, "test")
                .setSmallIcon(R.drawable.ic_notify).setContentTitle(title).setContentText(text)
                .apply { big?.let { setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(it)) } }
                .setSubText("willy@ioh.co.id").setCategory(android.app.Notification.CATEGORY_EMAIL).build()
        val n1 = outlookStyle("Rina Wulandari", "Mohon persetujuan PO perangkat Q1",
            "Mohon persetujuan PO perangkat Q1\nMohon Bapak dapat menyetujui PO ini paling lambat 18/12/2026.")
        val n2 = outlookStyle("Outlook", "You have a new message", null)
        assertTrue(com.willy.mailbrief.outlookapp.OutlookNotificationListener.isMailNotification(n1))
        val m1 = com.willy.mailbrief.outlookapp.OutlookNotificationListener.capture(ctx, "0|com.microsoft.office.outlook|101|null|10001", n1, now)!!
        val m2 = com.willy.mailbrief.outlookapp.OutlookNotificationListener.capture(ctx, "0|com.microsoft.office.outlook|102|null|10001", n2, now - 60_000)!!
        assertTrue(m2.hidden)

        sl.settings.update { it.copy(mailSource = MailSource.OUTLOOK_APP, vipEmails = setOf("rina wulandari")) }
        try {
            val d = sl.engine.run(notify = false)
            assertTrue("digest not connected", d.signedIn)
            val item = d.items.first { it.id == m1.id }
            assertEquals("Mohon persetujuan PO perangkat Q1", item.subject)
            assertEquals("Rina Wulandari", item.fromName)
            assertTrue("approval not detected", item.isApproval)
            assertEquals(Priority.HIGH, item.priority)

            val device = UiDevice.getInstance(instr)
            ActivityScenario.launch(MainActivity::class.java).use {
                dismissSystemAnr(device)
                assertTrue(device.wait(Until.hasObject(By.textContains("Aplikasi Outlook")), 15_000))
                device.waitForIdle(); Thread.sleep(800)
                Shots.save(ctx, "outlook-mode-1", instr.uiAutomation.takeScreenshot())
                device.swipe(device.displayWidth / 2, (device.displayHeight * 0.80).toInt(), device.displayWidth / 2, (device.displayHeight * 0.30).toInt(), 25)
                device.waitForIdle(); Thread.sleep(600)
                Shots.save(ctx, "outlook-mode-2", instr.uiAutomation.takeScreenshot())
                device.swipe(device.displayWidth / 2, (device.displayHeight * 0.80).toInt(), device.displayWidth / 2, (device.displayHeight * 0.30).toInt(), 25)
                device.waitForIdle(); Thread.sleep(600)
                Shots.save(ctx, "outlook-mode-3", instr.uiAutomation.takeScreenshot())
            }
        } finally {
            sl.settings.update { it.copy(mailSource = MailSource.GRAPH, vipEmails = emptySet()) }
        }
    }

    /** Opens the app, checks the Outlook account menu, and takes screenshots while scrolling. */
    @Test
    fun appLaunchesAndShowsAccountMenu() {
        runBlocking { ServiceLocator.get(ctx).snapshots.saveDigest(FakeData.digest().copy(signedIn = false)) }
        val device = UiDevice.getInstance(instr)
        ActivityScenario.launch(MainActivity::class.java).use {
            dismissSystemAnr(device)
            assertTrue("Akun Outlook menu not shown", device.wait(Until.hasObject(By.textContains("Akun Outlook")), 15_000))
            device.waitForIdle()
            Shots.save(ctx, "app-1-top", instr.uiAutomation.takeScreenshot())
            device.findObject(By.text("Lihat"))?.click()
            device.waitForIdle(); Thread.sleep(600)
            Shots.save(ctx, "app-2-it-data", instr.uiAutomation.takeScreenshot())
            repeat(5) { i ->
                device.swipe(device.displayWidth / 2, (device.displayHeight * 0.80).toInt(), device.displayWidth / 2, (device.displayHeight * 0.25).toInt(), 25)
                device.waitForIdle(); Thread.sleep(500)
                Shots.save(ctx, "app-${i + 3}-scroll", instr.uiAutomation.takeScreenshot())
            }
        }
    }
}
