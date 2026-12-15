package com.willy.mailbrief.ui

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.willy.mailbrief.data.*
import com.willy.mailbrief.mail.Protocol

private val Amber = Color(0xFFB45309)
private val Green = Color(0xFF1B8A5A)

// ---------------------------------------------------------------- IMAP / POP3

@Composable
internal fun ProtocolSetup(vm: MainViewModel, activity: Activity, pop: Boolean) {
    val cfg by vm.server.collectAsState()
    val hasPw by vm.hasPassword.collectAsState()
    val busy by vm.protoBusy.collectAsState()
    val result by vm.protoResult.collectAsState()
    var draft by remember(cfg) { mutableStateOf(cfg) }
    var password by remember { mutableStateOf("") }
    val proto = if (pop) Protocol.POP3 else Protocol.IMAP

    ServerBasics(draft, { draft = it }, password, { password = it }, hasPw, onForget = vm::forgetPassword)
    Spacer(Modifier.height(8.dp))
    EndpointEditor(
        "Server ${proto.label} (masuk)",
        if (pop) draft.pop else draft.imap,
        startOpen = draft.preset != ServerPreset.MICROSOFT_365,
    ) { e -> draft = if (pop) draft.copy(pop = e) else draft.copy(imap = e) }

    if (draft.passwordBlockedForPopImap) {
        WarnBox(
            "Microsoft 365 dan Outlook.com tidak lagi menerima kata sandi untuk POP/IMAP. Login dengan kata sandi akan ditolak. " +
                "Pilih \"OAuth Microsoft 365\" (butuh pendaftaran aplikasi Azure oleh tim IT) atau gunakan metode Webmail.",
        )
    }
    if (pop) Hint("POP3 hanya mengunduh email dari Kotak Masuk, tanpa status dibaca. Email tidak dihapus dari server.")
    else Hint("Kotak masuk dibuka dalam mode baca saja: MailBrief tidak menandai, memindahkan, atau menghapus email.")

    Spacer(Modifier.height(10.dp))
    ActionRow {
        Button(onClick = { vm.saveServer(draft, password); password = "" }, enabled = !busy) { Text("Simpan") }
        OutlinedButton(onClick = { vm.saveServer(draft, password); password = ""; vm.testIncoming(pop, draft) }, enabled = !busy) { Text("Tes koneksi") }
        if (draft.auth == MailAuth.OAUTH_MICROSOFT) {
            OutlinedButton(onClick = { vm.saveServer(draft, null); vm.oauthConsent(activity, proto) }, enabled = !busy) { Text("Masuk dengan Microsoft") }
        }
    }
    ResultBox(busy, result)
}

// ---------------------------------------------------------------- Webmail

@Composable
internal fun WebmailSetup(vm: MainViewModel) {
    val ctx = LocalContext.current
    val cfg by vm.server.collectAsState()
    val busy by vm.protoBusy.collectAsState()
    val result by vm.protoResult.collectAsState()
    var draft by remember(cfg) { mutableStateOf(cfg) }
    val login = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.testWebmail(draft) }

    Text("Jenis webmail", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    PresetChips(draft.preset) { p -> draft = draft.withPreset(p) }
    OutlinedTextField(
        draft.webmailUrl, { draft = draft.copy(webmailUrl = it.trim()) }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("Alamat webmail") }, placeholder = { Text("https://outlook.office.com/mail/") },
        isError = !draft.webmailUrl.startsWith("https://"),
        supportingText = { Text("Microsoft 365: outlook.office.com/mail · Exchange kantor: https://mail.<domain>/owa/") },
    )
    Spacer(Modifier.height(6.dp))
    ActionRow {
        Button(
            onClick = { vm.saveServer(draft, null); login.launch(WebmailLoginActivity.intent(ctx, draft.webmailUrl)) },
            enabled = !busy && draft.webmailUrl.startsWith("https://"),
        ) { Icon(Icons.Outlined.Language, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Masuk ke webmail") }
        OutlinedButton(onClick = { vm.saveServer(draft, null); vm.testWebmail(draft) }, enabled = !busy) { Text("Tes baca") }
        TextButton(onClick = vm::signOutWebmail, enabled = !busy) { Text("Keluar") }
    }
    ResultBox(busy, result)
    Hint(
        "Kata sandi diketik langsung di halaman Microsoft/Exchange, tidak dibaca atau disimpan MailBrief. Sesi login tersimpan privat di aplikasi ini. " +
            "MailBrief hanya membaca daftar email (pengirim, subjek, cuplikan); tidak ada yang diklik atau diubah. " +
            "Metode ini beta: bila tampilan Outlook di web berubah, pembacaan bisa gagal. Kebijakan keamanan perusahaan (Conditional Access) juga bisa menolak login dari aplikasi.",
    )
}

// ---------------------------------------------------------------- SMTP (sending)

@Composable
fun SmtpSection(vm: MainViewModel, activity: Activity) {
    val cfg by vm.server.collectAsState()
    val hasPw by vm.hasPassword.collectAsState()
    val busy by vm.protoBusy.collectAsState()
    val result by vm.protoResult.collectAsState()
    var draft by remember(cfg) { mutableStateOf(cfg) }
    var password by remember { mutableStateOf("") }

    Section(Icons.Outlined.Send, "Kirim ringkasan lewat email (SMTP)",
        if (cfg.smtpDigestEnabled) "Aktif · setiap hari pukul %02d:00 ke %s".format(cfg.smtpDigestHour, cfg.smtpDigestTo.ifBlank { cfg.username.ifBlank { "-" } }) else "Nonaktif") {
        Hint("SMTP adalah protokol pengiriman, bukan untuk membaca email masuk. MailBrief memakainya untuk mengirim ringkasan harian ke kotak masuk Anda.")
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Kirim ringkasan harian", Modifier.weight(1f), fontSize = 15.sp)
            Switch(checked = draft.smtpDigestEnabled, onCheckedChange = { draft = draft.copy(smtpDigestEnabled = it) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Jam kirim", fontSize = 13.sp, modifier = Modifier.width(80.dp))
            IconButton(onClick = { draft = draft.copy(smtpDigestHour = (draft.smtpDigestHour + 23) % 24) }) { Icon(Icons.Outlined.Remove, "Jam lebih awal") }
            Text("%02d:00".format(draft.smtpDigestHour), fontWeight = FontWeight.SemiBold)
            IconButton(onClick = { draft = draft.copy(smtpDigestHour = (draft.smtpDigestHour + 1) % 24) }) { Icon(Icons.Outlined.Add, "Jam lebih lambat") }
        }
        OutlinedTextField(
            draft.smtpDigestTo, { draft = draft.copy(smtpDigestTo = it.trim()) }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Kirim ke") }, placeholder = { Text(draft.username.ifBlank { "nama@kantor.com" }) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            supportingText = { Text("Kosongkan untuk mengirim ke alamat Anda sendiri") },
        )
        ServerBasics(draft, { draft = it }, password, { password = it }, hasPw, onForget = vm::forgetPassword)
        Spacer(Modifier.height(8.dp))
        EndpointEditor("Server SMTP (keluar)", draft.smtp, startOpen = draft.preset != ServerPreset.MICROSOFT_365) { draft = draft.copy(smtp = it) }
        val msHost = draft.smtp.host.endsWith("office365.com", true) || draft.smtp.host.endsWith("outlook.com", true)
        if (msHost && draft.auth == MailAuth.PASSWORD) {
            WarnBox(
                "Microsoft 365 masih menerima kata sandi untuk SMTP hingga akhir Desember 2026, itu pun hanya bila admin mengaktifkan SMTP AUTH; " +
                    "setelah itu nonaktif secara default. Outlook.com sudah mewajibkan OAuth. Untuk jangka panjang pilih \"OAuth Microsoft 365\".",
            )
        }
        Spacer(Modifier.height(10.dp))
        ActionRow {
            Button(onClick = { vm.saveServer(draft, password); password = "" }, enabled = !busy) { Text("Simpan") }
            OutlinedButton(onClick = { vm.saveServer(draft, password); password = ""; vm.testSmtp(draft) }, enabled = !busy) { Text("Kirim email uji") }
            TextButton(onClick = { vm.saveServer(draft, password); password = ""; vm.sendDigestNow() }, enabled = !busy) { Text("Kirim ringkasan sekarang") }
            if (draft.auth == MailAuth.OAUTH_MICROSOFT) {
                OutlinedButton(onClick = { vm.saveServer(draft, null); vm.oauthConsent(activity, Protocol.SMTP) }, enabled = !busy) { Text("Masuk dengan Microsoft") }
            }
        }
        ResultBox(busy, result)
    }
}

// ---------------------------------------------------------------- shared parts

/** Server type, e-mail address, login method and password. */
@Composable
private fun ServerBasics(
    cfg: MailServerConfig, onChange: (MailServerConfig) -> Unit,
    password: String, onPassword: (String) -> Unit, hasPassword: Boolean, onForget: () -> Unit,
) {
    Text("Jenis server", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    PresetChips(cfg.preset) { onChange(cfg.withPreset(it)) }
    OutlinedTextField(
        cfg.username, { onChange(cfg.copy(username = it.trim())) }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("Alamat email / nama pengguna") }, placeholder = { Text("nama@kantor.com") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
    )
    Text("Metode login", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
    MailAuth.entries.forEach { m ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = cfg.auth == m, onClick = { onChange(cfg.copy(auth = m)) })
            Column {
                Text(m.label, fontSize = 14.sp)
                Text(
                    if (m == MailAuth.PASSWORD) "Untuk Exchange kantor atau server yang masih mengizinkan kata sandi"
                    else "Wajib untuk Microsoft 365 dan Outlook.com. Memakai konfigurasi Azure di metode Microsoft 365.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                )
            }
        }
    }
    if (cfg.auth == MailAuth.PASSWORD) {
        OutlinedTextField(
            password, onPassword, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(if (hasPassword) "Kata sandi tersimpan · isi untuk mengganti" else "Kata sandi") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            supportingText = { Text("Disimpan terenkripsi di HP ini. Gunakan app password bila server mewajibkannya.") },
        )
        if (hasPassword) TextButton(onClick = onForget) { Text("Hapus kata sandi tersimpan") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PresetChips(selected: ServerPreset, onSelect: (ServerPreset) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ServerPreset.entries.forEach { p ->
            FilterChip(selected = selected == p, onClick = { onSelect(p) }, label = { Text(p.label) })
        }
    }
}

/** Host, port and security of one server; collapsed for the Microsoft 365 preset. */
@Composable
private fun EndpointEditor(title: String, e: Endpoint, startOpen: Boolean, onChange: (Endpoint) -> Unit) {
    var open by remember(startOpen) { mutableStateOf(startOpen) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text("${e.host}:${e.port} · ${e.security.label}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
        }
        TextButton(onClick = { open = !open }) { Text(if (open) "Tutup" else "Ubah") }
    }
    if (open) {
        var port by remember(e.port) { mutableStateOf(e.port.toString()) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(e.host, { onChange(e.copy(host = it.trim())) }, Modifier.weight(1f), singleLine = true, label = { Text("Server") })
            OutlinedTextField(
                port, { v -> port = v.filter(Char::isDigit).take(5); port.toIntOrNull()?.let { onChange(e.copy(port = it)) } },
                Modifier.width(96.dp), singleLine = true, label = { Text("Port") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            Security.entries.forEachIndexed { i, sec ->
                SegmentedButton(
                    selected = e.security == sec, onClick = { onChange(e.copy(security = sec)) },
                    shape = SegmentedButtonDefaults.itemShape(i, Security.entries.size),
                ) { Text(sec.label, maxLines = 1, fontSize = 12.sp) }
            }
        }
        if (e.security == Security.NONE) Hint("Tanpa enkripsi, kata sandi dan isi email terkirim terbuka. Gunakan hanya di jaringan internal yang tepercaya.")
    }
}

@Composable
private fun WarnBox(text: String) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(12.dp)).background(Amber.copy(alpha = 0.12f)).padding(12.dp)) {
        Icon(Icons.Outlined.WarningAmber, null, Modifier.size(18.dp), tint = Amber)
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 13.sp)
    }
}

@Composable
private fun ResultBox(busy: Boolean, result: Pair<Boolean, String>?) {
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
    result?.let { (ok, text) ->
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(12.dp))
                .background((if (ok) Green else MaterialTheme.colorScheme.error).copy(alpha = 0.10f)).padding(12.dp),
        ) {
            Icon(if (ok) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline, if (ok) "Berhasil" else "Gagal",
                Modifier.size(18.dp), tint = if (ok) Green else MaterialTheme.colorScheme.error)
            Spacer(Modifier.width(8.dp))
            Text(text, fontSize = 13.sp)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActionRow(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }
}
