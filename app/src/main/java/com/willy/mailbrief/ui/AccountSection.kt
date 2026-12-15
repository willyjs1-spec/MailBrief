package com.willy.mailbrief.ui

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.willy.mailbrief.auth.AuthConfig
import com.willy.mailbrief.auth.AuthStatus
import com.willy.mailbrief.data.MailSource
import com.willy.mailbrief.outlookapp.OutlookApp
import android.content.Intent
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.foundation.clickable

/**
 * "Akun Outlook" menu:
 *  Step 1 – Azure configuration (Client ID, Tenant) + values for the IT team (signature hash, redirect URI).
 *  Step 2 – Sign in / switch account / sign out, profile, org-chart access, connection test.
 */
@Composable
fun AccountSection(vm: MainViewModel, activity: Activity) {
    val s by vm.settings.collectAsState()
    val a by vm.auth.collectAsState()
    val app by vm.outlookApp.collectAsState()
    val appMode = s.mailSource == MailSource.OUTLOOK_APP

    // Re-check notification access etc. whenever the user returns from system settings.
    LifecycleResumeEffect(Unit) {
        vm.refreshOutlookApp()
        onPauseOrDispose { }
    }

    val cfgNow by vm.server.collectAsState()
    val subtitle = if (s.mailSource == MailSource.IMAP || s.mailSource == MailSource.POP3) {
        "${s.mailSource.label} · " + (cfgNow.username.ifBlank { "belum diatur" })
    } else if (s.mailSource == MailSource.WEBMAIL) {
        "Webmail · " + cfgNow.webmailUrl.removePrefix("https://").take(40)
    } else if (appMode) {
        when {
            !app.installed -> "Aplikasi Outlook: belum terpasang"
            !app.access -> "Aplikasi Outlook: izinkan akses notifikasi"
            else -> "Terhubung lewat aplikasi Outlook"
        }
    } else when (val st = a.status) {
        AuthStatus.NotConfigured -> "Microsoft 365 · langkah 1 dari 2: konfigurasi Azure"
        AuthStatus.SignedOut -> "Microsoft 365 · langkah 2 dari 2: masuk"
        is AuthStatus.SignedIn -> "Microsoft 365 · ${st.username}"
    }

    Section(Icons.Outlined.ManageAccounts, "Akun Outlook", subtitle) {
        Text("Metode koneksi", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        val ctx = LocalContext.current
        val sources = MailSource.entries.filter { it != MailSource.OUTLOOK_APP || OutlookApp.isListenerDeclared(ctx) }
        sources.forEach { src ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(if (s.mailSource == src) MaterialTheme.colorScheme.primary.copy(alpha = 0.08f) else Color.Transparent)
                    .clickable { if (s.mailSource != src) vm.setSource(src) }.padding(vertical = 6.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.Top,
            ) {
                RadioButton(selected = s.mailSource == src, onClick = { if (s.mailSource != src) vm.setSource(src) })
                Column(Modifier.weight(1f).padding(top = 10.dp)) {
                    Text(src.label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(src.detail, fontSize = 12.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        HorizontalDivider()
        Spacer(Modifier.height(10.dp))
        when (s.mailSource) {
            MailSource.GRAPH -> GraphAccount(vm, a, activity)
            MailSource.IMAP -> ProtocolSetup(vm, activity, pop = false)
            MailSource.POP3 -> ProtocolSetup(vm, activity, pop = true)
            MailSource.WEBMAIL -> WebmailSetup(vm)
            MailSource.OUTLOOK_APP -> OutlookAppSetup(vm, app)
        }
    }
}

/** Setup checklist for the "Aplikasi Outlook" mode. */
@Composable
private fun OutlookAppSetup(vm: MainViewModel, app: OutlookAppUi) {
    val ctx = LocalContext.current
    fun open(intents: List<Intent>) { if (!OutlookApp.startFirst(ctx, intents)) vm.say("Halaman pengaturan tidak bisa dibuka di HP ini") }

    Step(1, "Aplikasi Microsoft Outlook terpasang", app.installed) {
        if (!app.installed) OutlinedButton(onClick = { open(OutlookApp.installIntents()) }) { Text("Pasang dari Play Store") }
        else Hint("Pastikan sudah masuk dengan akun kantor di aplikasi Outlook.")
    }
    Step(2, "Izinkan MailBrief membaca notifikasi", app.access) {
        if (!app.access) {
            Button(onClick = { open(OutlookApp.accessSettingsIntents(ctx)) }) { Text("Beri akses notifikasi") }
            Hint("Aktifkan \"MailBrief\" di halaman yang terbuka. Bila muncul \"Setelan terbatas\" (APK dipasang dari browser): buka Info aplikasi MailBrief → menu ⋮ di kanan atas → \"Izinkan setelan terbatas\", lalu ulangi.")
            TextButton(onClick = { open(listOf(OutlookApp.appInfoIntent(ctx))) }) { Text("Buka Info aplikasi MailBrief") }
        } else Hint("MailBrief hanya menyimpan notifikasi dari aplikasi Outlook. Notifikasi aplikasi lain diabaikan dan tidak disimpan.")
    }
    Step(3, "Notifikasi email di Outlook aktif", if (app.access) app.captured24h > 0 else null) {
        OutlinedButton(onClick = { open(listOf(OutlookApp.outlookNotificationSettingsIntent())) }) { Text("Buka notifikasi Outlook") }
        Hint("Di aplikasi Outlook: Pengaturan → Notifikasi → Email → pilih \"Semua\" atau \"Kotak masuk Prioritas dan Lainnya\" agar semua email tertangkap, bukan hanya Prioritas.")
    }

    if (app.hidden24h > 0) {
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0x1FB45309)).padding(12.dp),
        ) {
            Icon(Icons.Outlined.Shield, null, Modifier.size(18.dp), tint = Color(0xFFB45309))
            Spacer(Modifier.width(8.dp))
            Text("${app.hidden24h} notifikasi Outlook disembunyikan isinya oleh kebijakan perusahaan (Intune). MailBrief hanya bisa menghitungnya. Untuk ringkasan dan prioritas penuh, gunakan mode Microsoft 365.",
                fontSize = 13.sp)
        }
    }

    Spacer(Modifier.height(10.dp))
    val last = app.lastCaptured?.let { java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it)) }
    Text(
        if (!app.access) "Belum terhubung"
        else "${app.captured24h} email tertangkap dalam 24 jam · ${app.unread24h} belum dibaca" + (last?.let { " · terakhir $it" } ?: ""),
        fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold,
    )
    if (app.accounts.isNotEmpty()) Text("Kotak surat: ${app.accounts.joinToString(", ")}", fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
    Spacer(Modifier.height(8.dp))
    FlowRowButtons {
        OutlinedButton(onClick = vm::testOutlookApp) { Text("Tes koneksi") }
        TextButton(onClick = { if (!OutlookApp.open(ctx)) vm.say("Aplikasi Outlook tidak ditemukan") }) { Text("Buka Outlook") }
    }
    Hint("Keterbatasan mode ini: hanya email yang memunculkan notifikasi yang terbaca, sebatas subjek dan cuplikan awal. Jabatan pengirim tidak tersedia, jadi prioritas memakai daftar VIP (nama atau email), kata kunci approval, dan kata mendesak. Approval tidak tertutup otomatis; tandai \"Sudah selesai\" di pengingat.")
}

@Composable
private fun Step(n: Int, title: String, done: Boolean?, content: @Composable ColumnScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
        Box(
            Modifier.size(26.dp).clip(CircleShape)
                .background(if (done == true) Color(0xFF1B8A5A) else MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            if (done == true) Icon(Icons.Outlined.Check, "Selesai", Modifier.size(16.dp), tint = Color.White)
            else Text("$n", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 2.dp))
            Spacer(Modifier.height(4.dp))
            content()
        }
    }
}

/** Microsoft 365 (Graph) mode: Azure config, sign-in, profile, access status. */
@Composable
private fun GraphAccount(vm: MainViewModel, a: AuthUi, activity: Activity) {
    val configured = a.status !is AuthStatus.NotConfigured
    val signedIn = a.status is AuthStatus.SignedIn
    var editing by remember(configured) { mutableStateOf(!configured) }
    if (a.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = 8.dp))
    a.error?.let { ErrorBox(it) }

    // ---------------- Signed in: profile + access status
    if (signedIn) {
        ProfileCard(a)
        Spacer(Modifier.height(10.dp))
        AccessRow("Membaca email (Mail.Read)", true, null)
        AccessRow(
            "Jabatan dan struktur organisasi (User.Read.All)", a.orgAccess == true,
            if (a.orgAccess == true) null else "Tanpa akses ini prioritas hanya memakai tanda penting, approval, dan domain.",
        )
        a.testResult?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.height(12.dp))
        FlowRowButtons {
            OutlinedButton(onClick = vm::testConnection, enabled = !a.busy) { Text("Tes koneksi") }
            if (a.orgAccess != true) OutlinedButton(onClick = { vm.requestOrgAccess(activity) }, enabled = !a.busy) { Text("Minta akses organisasi") }
            TextButton(onClick = { vm.signIn(activity) }, enabled = !a.busy) { Text("Ganti akun") }
            TextButton(onClick = vm::signOut, enabled = !a.busy) { Text("Keluar") }
        }
    }

    // ---------------- Configured, signed out: big sign-in button
    if (configured && !signedIn) {
        Text("Masuk dengan akun Microsoft 365 kantor. Bila perusahaan memakai Intune, login bisa diarahkan ke Microsoft Authenticator atau Company Portal.",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
        Spacer(Modifier.height(10.dp))
        Button(onClick = { vm.signIn(activity) }, enabled = !a.busy, modifier = Modifier.fillMaxWidth().height(48.dp)) {
            Icon(Icons.Outlined.Login, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Masuk ke Outlook")
        }
    }

    // ---------------- Azure configuration
    Spacer(Modifier.height(12.dp))
    HorizontalDivider()
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Konfigurasi Azure", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text(if (configured) "Client ID ${a.clientId.take(8)}… · Tenant ${a.tenant.ifBlank { "semua akun kerja" }}" else "Belum diisi",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f), maxLines = 1)
        }
        if (configured) TextButton(onClick = { editing = !editing }) { Text(if (editing) "Tutup" else "Ubah") }
    }
    if (editing) ConfigForm(vm, a, onSaved = { editing = false })
    ItRegistration(vm)
}

@Composable
private fun ConfigForm(vm: MainViewModel, a: AuthUi, onSaved: () -> Unit) {
    var clientId by remember(a.clientId) { mutableStateOf(a.clientId) }
    var tenant by remember(a.tenant) { mutableStateOf(a.tenant) }
    val idOk = AuthConfig.isValidClientId(clientId)
    val tenantOk = AuthConfig.isValidTenant(tenant)
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            clientId, { clientId = it.trim() }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Application (client) ID") },
            placeholder = { Text("1a2b3c4d-0000-0000-0000-123456789abc") },
            isError = clientId.isNotEmpty() && !idOk,
            supportingText = { if (clientId.isNotEmpty() && !idOk) Text("Format GUID belum benar") },
        )
        OutlinedTextField(
            tenant, { tenant = it.trim() }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Directory (tenant) ID atau domain") },
            placeholder = { Text("perusahaan.co.id") },
            isError = !tenantOk,
            supportingText = { Text(if (tenantOk) "Kosongkan untuk menerima semua akun kerja (aplikasi multi-tenant)" else "Isi GUID atau domain") },
        )
        Button(onClick = { vm.saveConfig(clientId, tenant); onSaved() }, enabled = idOk && tenantOk && !a.busy) { Text("Simpan konfigurasi") }
        if (a.clientId.isNotEmpty()) TextButton(onClick = vm::resetConfig) { Text("Hapus konfigurasi", color = MaterialTheme.colorScheme.error) }
    }
}

/** Values the IT admin needs, with copy buttons. */
@Composable
private fun ItRegistration(vm: MainViewModel) {
    val clipboard = LocalClipboardManager.current
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Data untuk tim IT", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text("Didaftarkan sekali di Azure (platform Android)", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
        }
        TextButton(onClick = { open = !open }) { Text(if (open) "Tutup" else "Lihat") }
    }
    if (open) {
        CopyField("Package name", vm.packageName) { clipboard.setText(AnnotatedString(it)) }
        CopyField("Signature hash", vm.signatureHash) { clipboard.setText(AnnotatedString(it)) }
        CopyField("Redirect URI", vm.redirectUri) { clipboard.setText(AnnotatedString(it)) }
        Spacer(Modifier.height(6.dp))
        FilledTonalButton(onClick = { clipboard.setText(AnnotatedString(vm.itRequestText())) }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Outlined.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Salin permintaan untuk tim IT")
        }
        Hint("Teks berisi langkah pendaftaran aplikasi, izin yang dibutuhkan, dan data di atas, siap ditempel ke email atau tiket IT.")
    }
}

@Composable
private fun CopyField(label: String, value: String, onCopy: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
            Text(value, fontSize = 13.sp, fontFamily = FontFamily.Monospace, maxLines = 2)
        }
        IconButton(onClick = { onCopy(value) }) { Icon(Icons.Outlined.ContentCopy, "Salin $label") }
    }
}

@Composable
private fun ProfileCard(a: AuthUi) {
    val p = a.profile
    val name = p?.name?.ifBlank { null } ?: (a.status as? AuthStatus.SignedIn)?.username.orEmpty()
    val initials = name.split(' ', '.', '@').filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
            Text(initials, color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1)
            p?.email?.let { Text(it, fontSize = 13.sp, maxLines = 1) }
            listOfNotNull(p?.jobTitle, p?.department).joinToString(" · ").takeIf { it.isNotBlank() }?.let {
                Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), maxLines = 1)
            }
            a.manager?.let { Text("Atasan: ${it.name}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), maxLines = 1) }
        }
    }
}

@Composable
private fun AccessRow(label: String, granted: Boolean, note: String?) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
        Icon(
            if (granted) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
            if (granted) "Aktif" else "Belum aktif", Modifier.size(18.dp).padding(top = 1.dp),
            tint = if (granted) Color(0xFF1B8A5A) else Color(0xFFB45309),
        )
        Spacer(Modifier.width(8.dp))
        Column {
            Text("$label: ${if (granted) "aktif" else "belum aktif"}", fontSize = 13.sp)
            note?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)) }
        }
    }
}

@Composable
private fun ErrorBox(text: String) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.errorContainer).padding(12.dp),
    ) {
        Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onErrorContainer)
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onErrorContainer)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowButtons(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }
}
