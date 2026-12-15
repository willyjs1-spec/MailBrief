package com.willy.mailbrief.data

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.settingsDataStore by preferencesDataStore(name = "settings")

enum class IntervalUnit(val label: String, val minutes: Int) { MINUTES("Menit", 1), HOURS("Jam", 60) }
enum class SummaryEngine(val label: String) { ON_DEVICE("Di perangkat (offline)"), CLAUDE("Claude AI") }

/** Where mail comes from. */
enum class MailSource(val label: String, val detail: String) {
    GRAPH("Microsoft 365 (Graph API)", "Fitur paling lengkap: jabatan pengirim dan isi email penuh. Butuh pendaftaran aplikasi Azure oleh tim IT."),
    IMAP("IMAP", "Protokol email standar. Status dibaca ikut tersinkron. Direkomendasikan dibanding POP3."),
    POP3("POP3", "Protokol email lama: hanya mengunduh email, tanpa status dibaca dari server."),
    WEBMAIL("Webmail (Outlook di web)", "Masuk lewat halaman Outlook di web di dalam aplikasi. Tanpa pendaftaran IT. Beta."),
    OUTLOOK_APP("Aplikasi Outlook", "Membaca notifikasi aplikasi Outlook. Hanya di versi distribusi kantor (Intune)."),
}

data class Settings(
    // Connection
    val mailSource: MailSource = MailSource.GRAPH,
    // Scheduler
    val syncEnabled: Boolean = true,
    val intervalValue: Int = 15,
    val intervalUnit: IntervalUnit = IntervalUnit.MINUTES,
    val digestWindowHours: Int = 24,
    // Sound
    val soundEnabled: Boolean = true,
    val soundUri: String? = null,          // null = bundled "MailBrief Chime"
    val soundName: String = "MailBrief Chime",
    val soundOnlyHighPriority: Boolean = false,
    val quietStartHour: Int = 22,
    val quietEndHour: Int = 6,
    val quietHoursEnabled: Boolean = true,
    // Priority
    val vipEmails: Set<String> = emptySet(),
    // Summary
    val summaryEngine: SummaryEngine = SummaryEngine.ON_DEVICE,
    // Approval reminders
    val approvalReminderEnabled: Boolean = true,
    val approvalReminderMinutes: Int = 60,
) {
    val intervalMinutes: Int get() = (intervalValue * intervalUnit.minutes).coerceAtLeast(MIN_INTERVAL_MINUTES)

    companion object { const val MIN_INTERVAL_MINUTES = 5 }
}

class SettingsStore(private val context: Context) {

    private object K {
        val source = stringPreferencesKey("mail_source")
        val server = stringPreferencesKey("mail_server")
        val syncEnabled = booleanPreferencesKey("sync_enabled")
        val intervalValue = intPreferencesKey("interval_value")
        val intervalUnit = stringPreferencesKey("interval_unit")
        val digestWindow = intPreferencesKey("digest_window_h")
        val soundEnabled = booleanPreferencesKey("sound_enabled")
        val soundUri = stringPreferencesKey("sound_uri")
        val soundName = stringPreferencesKey("sound_name")
        val soundOnlyHigh = booleanPreferencesKey("sound_only_high")
        val quietEnabled = booleanPreferencesKey("quiet_enabled")
        val quietStart = intPreferencesKey("quiet_start")
        val quietEnd = intPreferencesKey("quiet_end")
        val vip = stringSetPreferencesKey("vip_emails")
        val engine = stringPreferencesKey("summary_engine")
        val apprEnabled = booleanPreferencesKey("approval_enabled")
        val apprMinutes = intPreferencesKey("approval_minutes")
    }

    val flow: Flow<Settings> = context.settingsDataStore.data.map { fromPrefs(it) }

    private fun fromPrefs(p: Preferences): Settings {
        val d = Settings()
        return Settings(
            mailSource = p[K.source]?.let { runCatching { MailSource.valueOf(it) }.getOrNull() } ?: d.mailSource,
            syncEnabled = p[K.syncEnabled] ?: d.syncEnabled,
            intervalValue = p[K.intervalValue] ?: d.intervalValue,
            intervalUnit = p[K.intervalUnit]?.let { runCatching { IntervalUnit.valueOf(it) }.getOrNull() } ?: d.intervalUnit,
            digestWindowHours = p[K.digestWindow] ?: d.digestWindowHours,
            soundEnabled = p[K.soundEnabled] ?: d.soundEnabled,
            soundUri = p[K.soundUri]?.takeIf { it.isNotBlank() },
            soundName = p[K.soundName] ?: d.soundName,
            soundOnlyHighPriority = p[K.soundOnlyHigh] ?: d.soundOnlyHighPriority,
            quietHoursEnabled = p[K.quietEnabled] ?: d.quietHoursEnabled,
            quietStartHour = p[K.quietStart] ?: d.quietStartHour,
            quietEndHour = p[K.quietEnd] ?: d.quietEndHour,
            vipEmails = p[K.vip] ?: d.vipEmails,
            summaryEngine = p[K.engine]?.let { runCatching { SummaryEngine.valueOf(it) }.getOrNull() } ?: d.summaryEngine,
            approvalReminderEnabled = p[K.apprEnabled] ?: d.approvalReminderEnabled,
            approvalReminderMinutes = p[K.apprMinutes] ?: d.approvalReminderMinutes,
        )
    }

    suspend fun current(): Settings = flow.first()

    // ---- Server settings for IMAP / POP3 / SMTP / Webmail
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    val serverFlow: Flow<MailServerConfig> = context.settingsDataStore.data.map { p ->
        p[K.server]?.let { runCatching { json.decodeFromString<MailServerConfig>(it) }.getOrNull() } ?: MailServerConfig()
    }

    suspend fun server(): MailServerConfig = serverFlow.first()

    suspend fun saveServer(cfg: MailServerConfig) {
        context.settingsDataStore.edit { it[K.server] = json.encodeToString(cfg) }
    }

    suspend fun update(transform: (Settings) -> Settings) {
        context.settingsDataStore.edit { p ->
            val s = transform(fromPrefs(p))
            p[K.source] = s.mailSource.name
            p[K.syncEnabled] = s.syncEnabled
            p[K.intervalValue] = s.intervalValue
            p[K.intervalUnit] = s.intervalUnit.name
            p[K.digestWindow] = s.digestWindowHours
            p[K.soundEnabled] = s.soundEnabled
            p[K.soundUri] = s.soundUri ?: ""
            p[K.soundName] = s.soundName
            p[K.soundOnlyHigh] = s.soundOnlyHighPriority
            p[K.quietEnabled] = s.quietHoursEnabled
            p[K.quietStart] = s.quietStartHour
            p[K.quietEnd] = s.quietEndHour
            p[K.vip] = s.vipEmails
            p[K.engine] = s.summaryEngine.name
            p[K.apprEnabled] = s.approvalReminderEnabled
            p[K.apprMinutes] = s.approvalReminderMinutes
        }
    }

    // ---- Secret: Claude API key kept in encrypted storage, never in DataStore ----
    private val secrets by lazy {
        val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            context, "secrets", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    fun mailPassword(): String? = secrets.getString("mail_password", null)?.takeIf { it.isNotEmpty() }
    fun setMailPassword(value: String?) = secrets.edit().putString("mail_password", value).apply()

    fun claudeApiKey(): String? = secrets.getString("claude_api_key", null)?.takeIf { it.isNotBlank() }
    fun setClaudeApiKey(value: String?) = secrets.edit().putString("claude_api_key", value?.trim()).apply()
}
