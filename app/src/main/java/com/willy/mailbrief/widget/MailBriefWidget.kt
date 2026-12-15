package com.willy.mailbrief.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.*
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.willy.mailbrief.R
import com.willy.mailbrief.ServiceLocator
import com.willy.mailbrief.data.Digest
import com.willy.mailbrief.data.MailItem
import com.willy.mailbrief.data.Priority
import com.willy.mailbrief.sync.SyncScheduler
import com.willy.mailbrief.ui.MainActivity
import com.willy.mailbrief.widget.WidgetTheme as W
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MailBriefWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = MailBriefWidget()
}

/** Widget refresh button: runs the scheduler job immediately. */
class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        SyncScheduler.syncNow(context)
    }
}

class MailBriefWidget : GlanceAppWidget() {

    companion object {
        private val SMALL = DpSize(150.dp, 150.dp)
        private val WIDE = DpSize(300.dp, 150.dp)
        private val TALL = DpSize(150.dp, 300.dp)
        private val LARGE = DpSize(300.dp, 300.dp)

        suspend fun refreshAll(context: Context) = MailBriefWidget().updateAll(context)
    }

    override val sizeMode = SizeMode.Responsive(setOf(SMALL, WIDE, TALL, LARGE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val store = ServiceLocator.get(context).snapshots
        val initialDigest = store.digest()
        val initialApprovals = store.approvals()
        provideContent {
            val digest by store.digestFlow.collectAsState(initialDigest)
            val approvals by store.approvalsFlow.collectAsState(initialApprovals)
            Content(digest, approvals.count { !it.done })
        }
    }

    // ------------------------------------------------------------------ layout per size
    @Composable
    private fun Content(d: Digest, pendingApprovals: Int) {
        val size = LocalSize.current
        val wide = size.width >= WIDE.width
        val tall = size.height >= TALL.height
        Box(GlanceModifier.fillMaxSize().background(W.ground).cornerRadius(24.dp)) {
            when {
                !d.signedIn && d.generatedAt == 0L -> SignIn()
                wide && tall -> Large(d, pendingApprovals)
                tall -> Tall(d, pendingApprovals)
                wide -> Wide(d, pendingApprovals)
                else -> Small(d, pendingApprovals)
            }
        }
    }

    @Composable
    private fun Small(d: Digest, appr: Int) {
        Column(GlanceModifier.fillMaxSize().padding(12.dp)) {
            HeroTile(d, appr, GlanceModifier.fillMaxWidth().defaultWeight(), compact = true)
            Spacer(GlanceModifier.height(8.dp))
            val top = d.items.firstOrNull { it.priority == Priority.HIGH } ?: d.items.firstOrNull()
            if (top != null) MailLine(top, maxLines = 1, showSummary = false)
            else Label("Inbox tenang", W.soft, 13.sp)
        }
    }

    @Composable
    private fun Wide(d: Digest, appr: Int) {
        Row(GlanceModifier.fillMaxSize().padding(12.dp)) {
            HeroTile(d, appr, GlanceModifier.width(128.dp).fillMaxHeight(), compact = true)
            Spacer(GlanceModifier.width(12.dp))
            Column(GlanceModifier.defaultWeight().fillMaxHeight()) {
                Header(showTitle = false, d)
                Spacer(GlanceModifier.height(4.dp))
                MailList(d, GlanceModifier.defaultWeight(), showSummary = true)
            }
        }
    }

    @Composable
    private fun Tall(d: Digest, appr: Int) {
        Column(GlanceModifier.fillMaxSize().padding(12.dp)) {
            Header(showTitle = true, d)
            Spacer(GlanceModifier.height(8.dp))
            HeroTile(d, appr, GlanceModifier.fillMaxWidth().height(108.dp), compact = true)
            Spacer(GlanceModifier.height(10.dp))
            MailList(d, GlanceModifier.defaultWeight(), showSummary = true)
        }
    }

    @Composable
    private fun Large(d: Digest, appr: Int) {
        Column(GlanceModifier.fillMaxSize().padding(14.dp)) {
            Header(showTitle = true, d)
            Spacer(GlanceModifier.height(10.dp))
            HeroTile(d, appr, GlanceModifier.fillMaxWidth().height(86.dp), compact = false)
            Spacer(GlanceModifier.height(10.dp))
            Insight(d)
            Spacer(GlanceModifier.height(8.dp))
            MailList(d, GlanceModifier.defaultWeight(), showSummary = true)
            d.error?.let { Label(it, W.accent, 11.sp, maxLines = 1) }
        }
    }

    // ------------------------------------------------------------------ building blocks
    @Composable
    private fun Header(showTitle: Boolean, d: Digest) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (showTitle) {
                Image(ImageProvider(R.drawable.ic_notify), null, GlanceModifier.size(16.dp), colorFilter = ColorFilter.tint(W.accent))
                Spacer(GlanceModifier.width(6.dp))
                Label("Ringkasan Outlook", W.ink, 13.sp, bold = true, modifier = GlanceModifier.defaultWeight())
            } else {
                Label(if (d.items.isEmpty()) "Belum ada email" else "Teratas", W.soft, 12.sp, bold = true, modifier = GlanceModifier.defaultWeight())
            }
            if (d.generatedAt > 0) Label(clock(d.generatedAt), W.soft, 11.sp)
            Spacer(GlanceModifier.width(4.dp))
            Box(
                GlanceModifier.size(30.dp).cornerRadius(15.dp).background(W.card).clickable(actionRunCallback<RefreshAction>()),
                contentAlignment = Alignment.Center,
            ) {
                Image(ImageProvider(R.drawable.ic_refresh), "Sinkron sekarang", GlanceModifier.size(16.dp), colorFilter = ColorFilter.tint(W.ink))
            }
        }
    }

    /** Navy hero tile: unread count + priority / approval chips. Tapping opens the app. */
    @Composable
    private fun HeroTile(d: Digest, appr: Int, modifier: GlanceModifier, compact: Boolean) {
        val ctx = LocalContext.current
        val open = actionStartActivity(Intent(ctx, MainActivity::class.java))
        if (compact) {
            Column(modifier.cornerRadius(20.dp).background(W.hero).padding(12.dp).clickable(open)) {
                Label("Belum dibaca", W.onHeroSoft, 12.sp)
                Label(d.unread.toString(), W.onHero, 34.sp, bold = true)
                Spacer(GlanceModifier.defaultWeight())
                Chip("${d.highCount} prioritas", W.accentOnHero)
                Spacer(GlanceModifier.height(2.dp))
                Chip("$appr approval", W.onHero)
            }
        } else {
            Row(modifier.cornerRadius(20.dp).background(W.hero).padding(horizontal = 16.dp, vertical = 10.dp).clickable(open),
                verticalAlignment = Alignment.CenterVertically) {
                Column(GlanceModifier.defaultWeight()) {
                    Label("Belum dibaca · ${d.windowHours} jam", W.onHeroSoft, 12.sp)
                    Label(d.unread.toString(), W.onHero, 34.sp, bold = true)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Chip("${d.highCount} prioritas tinggi", W.accentOnHero)
                    Spacer(GlanceModifier.height(6.dp))
                    Chip("$appr menunggu approval", W.onHero)
                }
            }
        }
    }

    @Composable
    private fun Chip(text: String, dot: ColorProvider) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(GlanceModifier.size(7.dp).cornerRadius(4.dp).background(dot)) {}
            Spacer(GlanceModifier.width(6.dp))
            Label(text, W.onHero, 12.sp, bold = true, maxLines = 1)
        }
    }

    /** AI / on-device digest headline. */
    @Composable
    private fun Insight(d: Digest) {
        Row(GlanceModifier.fillMaxWidth().cornerRadius(16.dp).background(W.card).padding(12.dp)) {
            Image(ImageProvider(R.drawable.ic_sparkle), null, GlanceModifier.size(16.dp), colorFilter = ColorFilter.tint(W.accent))
            Spacer(GlanceModifier.width(8.dp))
            Label(d.headline.ifBlank { "Ringkasan muncul setelah sinkron pertama." }, W.ink, 13.sp, maxLines = 3, modifier = GlanceModifier.defaultWeight())
        }
    }

    @Composable
    private fun MailList(d: Digest, modifier: GlanceModifier, showSummary: Boolean) {
        if (d.items.isEmpty()) {
            Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Label(if (d.signedIn) "Inbox tenang ✓" else "Masuk ke Outlook di aplikasi", W.soft, 13.sp)
            }
            return
        }
        LazyColumn(modifier.fillMaxWidth()) {
            items(d.items, itemId = { it.id.hashCode().toLong() }) { m ->
                Column(GlanceModifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    MailLine(m, maxLines = 1, showSummary = showSummary)
                }
            }
        }
    }

    /** One email row: priority bar, sender (+title), time, subject, one-line summary, approval tag. */
    @Composable
    private fun MailLine(m: MailItem, maxLines: Int, showSummary: Boolean) {
        val open = actionStartActivity(Intent(Intent.ACTION_VIEW, Uri.parse(m.webLink)))
        Row(
            GlanceModifier.fillMaxWidth().cornerRadius(14.dp).background(W.card).padding(horizontal = 10.dp, vertical = 8.dp).clickable(open),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(GlanceModifier.width(4.dp).height(if (showSummary) 40.dp else 18.dp).cornerRadius(2.dp).background(W.priority(m.priority))) {}
            Spacer(GlanceModifier.width(10.dp))
            Column(GlanceModifier.defaultWeight()) {
                Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Label(m.fromName, W.ink, 13.sp, bold = !m.isRead, maxLines = 1, modifier = GlanceModifier.defaultWeight())
                    if (m.isApproval) {
                        Spacer(GlanceModifier.width(4.dp))
                        Label("APPROVAL", W.approval, 10.sp, bold = true)
                    }
                    Spacer(GlanceModifier.width(6.dp))
                    Label(ago(m.receivedAt), W.soft, 11.sp)
                }
                Label(m.subject, W.ink, 12.sp, maxLines = maxLines)
                if (showSummary) Label(m.summary.ifBlank { m.senderTitle ?: m.relation.label }, W.soft, 12.sp, maxLines = 1)
            }
        }
    }

    @Composable
    private fun SignIn() {
        val ctx = LocalContext.current
        Column(
            GlanceModifier.fillMaxSize().padding(16.dp).clickable(actionStartActivity(Intent(ctx, MainActivity::class.java))),
            verticalAlignment = Alignment.CenterVertically, horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(ImageProvider(R.drawable.ic_notify), null, GlanceModifier.size(28.dp), colorFilter = ColorFilter.tint(W.accent))
            Spacer(GlanceModifier.height(8.dp))
            Label("Hubungkan Outlook", W.ink, 15.sp, bold = true)
            Label("Ketuk untuk masuk", W.soft, 12.sp)
        }
    }

    @Composable
    private fun Label(
        text: String, color: ColorProvider, size: TextUnit, bold: Boolean = false,
        maxLines: Int = 1, modifier: GlanceModifier = GlanceModifier,
    ) = Text(text, modifier, TextStyle(color = color, fontSize = size, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal), maxLines)

    private fun clock(t: Long) = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(t))

    private fun ago(t: Long): String {
        val min = (System.currentTimeMillis() - t) / 60_000
        return when {
            min < 1 -> "baru"
            min < 60 -> "${min}m"
            min < 24 * 60 -> "${min / 60}j"
            else -> SimpleDateFormat("d MMM", Locale("id")).format(Date(t))
        }
    }
}
