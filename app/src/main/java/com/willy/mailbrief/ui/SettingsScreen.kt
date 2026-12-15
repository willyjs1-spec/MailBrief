package com.willy.mailbrief.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.willy.mailbrief.data.IntervalUnit
import com.willy.mailbrief.data.Settings
import com.willy.mailbrief.data.SummaryEngine

// ------------------------------------------------------------------ theme
private val Navy = Color(0xFF0E2841)
private val Magenta = Color(0xFFEC008C)

@Composable
fun MailBriefTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = if (dark) darkColorScheme(
        primary = Color(0xFFFF5CB8), onPrimary = Color(0xFF3A0022),
        secondary = Color(0xFFB9C6DE), background = Color(0xFF0D1526), surface = Color(0xFF0D1526),
        surfaceContainer = Color(0xFF17233B), onSurface = Color(0xFFEEF2FA),
    ) else lightColorScheme(
        primary = Magenta, onPrimary = Color.White,
        secondary = Navy, background = Color(0xFFF6F7FB), surface = Color(0xFFF6F7FB),
        surfaceContainer = Color.White, onSurface = Navy,
    )
    MaterialTheme(colorScheme = scheme, content = content)
}

// ------------------------------------------------------------------ ringtone picker
private class PickSound : ActivityResultContract<Uri?, Uri?>() {
    override fun createIntent(context: Context, input: Uri?) = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
        putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
        putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Pilih nada notifikasi")
        putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
        putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, input)
    }
    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = if (Build.VERSION.SDK_INT >= 33)
        intent?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
    else @Suppress("DEPRECATION") intent?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
}

// ------------------------------------------------------------------ screen
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(vm: MainViewModel, activity: Activity) {
    val s by vm.settings.collectAsState()
    val digest by vm.digest.collectAsState()
    val approvals by vm.approvals.collectAsState()
    val auth by vm.auth.collectAsState()
    val outlookApp by vm.outlookApp.collectAsState()
    val appMode = s.mailSource == com.willy.mailbrief.data.MailSource.OUTLOOK_APP
    val account = if (appMode) (if (outlookApp.access) "Terhubung lewat aplikasi Outlook di HP ini" else null)
        else (auth.status as? com.willy.mailbrief.auth.AuthStatus.SignedIn)?.username
    val org by vm.org.collectAsState()
    val msg by vm.message.collectAsState()
    val hasKey by vm.hasApiKey.collectAsState()
    val ctx = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(msg) { msg?.let { snackbar.showSnackbar(it); vm.consumeMessage() } }

    val picker = rememberLauncherForActivityResult(PickSound()) { uri ->
        if (uri != null) {
            val name = RingtoneManager.getRingtone(ctx, uri)?.getTitle(ctx) ?: "Nada pilihan"
            vm.update { it.copy(soundUri = uri.toString(), soundName = name) }
        }
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // ---------- Hero: account + digest
            item {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Navy).padding(20.dp)
                ) {
                    Text("MailBrief", color = Color(0xFFB9C6DE), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (account == null) "Hubungkan Outlook" else "${digest.unread} belum dibaca",
                        color = Color.White, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold,
                    )
                    Text(account ?: "Lengkapi menu Akun Outlook di bawah untuk mulai", color = Color(0xFFB9C6DE), fontSize = 13.sp)
                    if (digest.headline.isNotBlank()) {
                        Spacer(Modifier.height(12.dp))
                        Text(digest.headline, color = Color.White, fontSize = 15.sp)
                        digest.bullets.forEach { Text("• $it", color = Color(0xFFDCE3F0), fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp)) }
                    }
                    if (account != null) {
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = vm::syncNow, colors = ButtonDefaults.buttonColors(containerColor = Magenta)) {
                            Icon(Icons.Outlined.Sync, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Sinkron sekarang")
                        }
                    }
                }
            }

            // ---------- 1. Outlook connector: sign-in menu
            item { AccountSection(vm, activity) }

            // ---------- SMTP: send the summary by e-mail
            item { SmtpSection(vm, activity) }

            // ---------- Pending approvals
            if (approvals.isNotEmpty()) item {
                Section(Icons.Outlined.Approval, "Menunggu approval Anda", "${approvals.size} permintaan") {
                    approvals.take(8).forEach { a ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(a.subject, fontWeight = FontWeight.SemiBold, maxLines = 1, fontSize = 15.sp)
                                Text(a.fromName, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), fontSize = 13.sp, maxLines = 1)
                            }
                            TextButton(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(a.webLink))) }) { Text("Buka") }
                            TextButton(onClick = { vm.markApprovalDone(a.messageId) }) { Text("Selesai") }
                        }
                    }
                }
            }

            // ---------- 2. Scheduler
            item {
                Section(Icons.Outlined.Schedule, "Jadwal pengecekan email", "Setiap ${label(s)}") {
                    ToggleRow("Pengecekan otomatis", s.syncEnabled) { v -> vm.update { it.copy(syncEnabled = v) } }
                    Text("Cepat pilih", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(5 to IntervalUnit.MINUTES, 15 to IntervalUnit.MINUTES, 30 to IntervalUnit.MINUTES,
                            1 to IntervalUnit.HOURS, 2 to IntervalUnit.HOURS, 4 to IntervalUnit.HOURS).forEach { (v, u) ->
                            FilterChip(
                                selected = s.intervalValue == v && s.intervalUnit == u,
                                onClick = { vm.update { it.copy(intervalValue = v, intervalUnit = u) } },
                                label = { Text("$v ${u.label.lowercase()}") },
                            )
                        }
                    }
                    Text("Atur sendiri", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                    var custom by remember(s.intervalValue) { mutableStateOf(s.intervalValue.toString()) }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = custom, onValueChange = { custom = it.filter(Char::isDigit).take(3) },
                            modifier = Modifier.width(88.dp), singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                        SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
                            IntervalUnit.entries.forEachIndexed { i, u ->
                                SegmentedButton(
                                    selected = s.intervalUnit == u,
                                    onClick = { vm.update { it.copy(intervalUnit = u) } },
                                    shape = SegmentedButtonDefaults.itemShape(i, IntervalUnit.entries.size),
                                ) { Text(u.label) }
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = { custom.toIntOrNull()?.takeIf { it > 0 }?.let { v -> vm.update { it.copy(intervalValue = v) } } },
                        modifier = Modifier.padding(top = 8.dp),
                    ) { Text("Simpan interval") }
                    Hint("Minimal 5 menit. Android bisa menunda jadwal saat mode hemat baterai aktif.")
                    Text("Rentang ringkasan", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(8, 24, 48, 72).forEach { h ->
                            FilterChip(selected = s.digestWindowHours == h, onClick = { vm.update { it.copy(digestWindowHours = h) } }, label = { Text("$h jam") })
                        }
                    }
                }
            }

            // ---------- 3. Sound
            item {
                Section(Icons.Outlined.NotificationsActive, "Suara notifikasi", if (s.soundEnabled) "Aktif · ${s.soundName}" else "Nonaktif") {
                    ToggleRow("Bunyikan saat ada update", s.soundEnabled) { v -> vm.update { it.copy(soundEnabled = v) } }
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Nada", fontSize = 15.sp)
                            Text(s.soundName, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                        }
                        IconButton(onClick = vm::previewSound, enabled = s.soundEnabled) { Icon(Icons.Outlined.PlayCircle, "Putar nada") }
                        OutlinedButton(onClick = { picker.launch(s.soundUri?.let(Uri::parse)) }, enabled = s.soundEnabled) { Text("Ganti") }
                    }
                    if (s.soundUri != null) TextButton(onClick = { vm.update { it.copy(soundUri = null, soundName = "MailBrief Chime") } }) {
                        Text("Kembali ke MailBrief Chime")
                    }
                    ToggleRow("Hanya untuk prioritas tinggi", s.soundOnlyHighPriority, enabled = s.soundEnabled) { v -> vm.update { it.copy(soundOnlyHighPriority = v) } }
                    ToggleRow("Jam tenang ${hh(s.quietStartHour)}–${hh(s.quietEndHour)}", s.quietHoursEnabled, enabled = s.soundEnabled) { v -> vm.update { it.copy(quietHoursEnabled = v) } }
                    if (s.quietHoursEnabled && s.soundEnabled) Column {
                        HourStepper("Mulai", s.quietStartHour) { h -> vm.update { it.copy(quietStartHour = h) } }
                        HourStepper("Selesai", s.quietEndHour) { h -> vm.update { it.copy(quietEndHour = h) } }
                    }
                }
            }

            // ---------- 4. Priority
            item {
                Section(Icons.Outlined.AccountTree, "Prioritas berdasarkan jabatan", "Struktur organisasi dari Microsoft 365") {
                    Hint("Urutan bobot: atasan langsung → atasan di atasnya → VIP → rekan satu atasan → tim langsung → satu departemen → satu perusahaan → eksternal. Jabatan pengirim (Direktur, VP, Head, Manager…) menambah skor.")
                    org?.let { o ->
                        Spacer(Modifier.height(8.dp))
                        Text("Rantai atasan Anda", style = MaterialTheme.typography.labelLarge)
                        if (o.managerChain.isEmpty()) Hint("Belum terbaca (butuh izin User.Read.All).")
                        o.managerChain.forEachIndexed { i, p ->
                            Text("${"  ".repeat(i)}↑ ${p.name} · ${p.jobTitle ?: "-"}", fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Pengirim VIP (email atau nama)", style = MaterialTheme.typography.labelLarge)
                    var vip by remember { mutableStateOf("") }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(vip, { vip = it }, Modifier.weight(1f), placeholder = { Text("nama@kantor.com atau Budi Santoso") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                        TextButton(onClick = {
                            if (vip.trim().length >= 3) { val e = vip.trim().lowercase(); vm.update { it.copy(vipEmails = it.vipEmails + e) }; vip = "" }
                        }) { Text("Tambah") }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        s.vipEmails.forEach { e ->
                            InputChip(selected = false, onClick = { vm.update { it.copy(vipEmails = it.vipEmails - e) } }, label = { Text(e) },
                                trailingIcon = { Icon(Icons.Outlined.Close, "Hapus $e", Modifier.size(16.dp)) })
                        }
                    }
                }
            }

            // ---------- 5. Summary engine
            item {
                Section(Icons.Outlined.AutoAwesome, "Mesin ringkasan", s.summaryEngine.label) {
                    SummaryEngine.entries.forEach { e ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = s.summaryEngine == e, onClick = { vm.update { it.copy(summaryEngine = e) } })
                            Text(e.label, fontSize = 15.sp)
                        }
                    }
                    if (s.summaryEngine == SummaryEngine.CLAUDE) {
                        var key by remember { mutableStateOf("") }
                        OutlinedTextField(
                            key, { key = it }, Modifier.fillMaxWidth(), singleLine = true,
                            label = { Text(if (hasKey) "API key tersimpan — isi untuk mengganti" else "Claude API key") },
                            visualTransformation = PasswordVisualTransformation(),
                        )
                        TextButton(onClick = { vm.setApiKey(key); key = "" }) { Text("Simpan key") }
                        Hint("Isi email akan dikirim ke Anthropic API untuk diringkas. Aktifkan hanya bila diizinkan kebijakan keamanan data perusahaan. Bila gagal, aplikasi otomatis kembali ke ringkasan di perangkat.")
                    } else Hint("Ringkasan dibuat di ponsel. Tidak ada isi email yang keluar dari perangkat.")
                }
            }

            // ---------- 6. Approval reminders
            item {
                Section(Icons.Outlined.Alarm, "Pengingat approval", if (s.approvalReminderEnabled) "Setiap ${mins(s.approvalReminderMinutes)}" else "Nonaktif") {
                    ToggleRow("Ingatkan approval yang belum ditindaklanjuti", s.approvalReminderEnabled) { v -> vm.update { it.copy(approvalReminderEnabled = v) } }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(30, 60, 120, 240).forEach { m ->
                            FilterChip(selected = s.approvalReminderMinutes == m, enabled = s.approvalReminderEnabled,
                                onClick = { vm.update { it.copy(approvalReminderMinutes = m) } }, label = { Text(mins(m)) })
                        }
                    }
                    Hint("Mendekati tenggat (≤ 4 jam) atau lewat tenggat, pengingat dipercepat tiap 30 menit. Approval otomatis ditutup bila Anda sudah membalas thread-nya.")
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

// ------------------------------------------------------------------ small components
@Composable
internal fun Section(icon: ImageVector, title: String, subtitle: String, content: @Composable ColumnScope.() -> Unit) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.fillMaxWidth().padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(36.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                    Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text(subtitle, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
                }
            }
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun ToggleRow(text: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.4f))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun HourStepper(label: String, hour: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, modifier = Modifier.width(64.dp))
        IconButton(onClick = { onChange((hour + 23) % 24) }) { Icon(Icons.Outlined.Remove, "Kurangi jam $label") }
        Text(hh(hour), fontWeight = FontWeight.SemiBold)
        IconButton(onClick = { onChange((hour + 1) % 24) }) { Icon(Icons.Outlined.Add, "Tambah jam $label") }
    }
}

@Composable
internal fun Hint(text: String) =
    Text(text, fontSize = 12.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f), modifier = Modifier.padding(top = 4.dp))

private fun hh(h: Int) = "%02d:00".format(h)
private fun mins(m: Int) = if (m % 60 == 0) "${m / 60} jam" else "$m menit"
private fun label(s: Settings) = "${s.intervalValue} ${s.intervalUnit.label.lowercase()}"
