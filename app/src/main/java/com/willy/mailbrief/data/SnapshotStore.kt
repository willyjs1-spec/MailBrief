package com.willy.mailbrief.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.snapshotDataStore by preferencesDataStore(name = "snapshot")

@Serializable
data class CachedPerson(val person: Person?, val fetchedAt: Long)

/**
 * Local cache of everything the widget and the reminder worker need,
 * so the widget renders instantly and reminders work offline.
 */
class SnapshotStore(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private object K {
        val digest = stringPreferencesKey("digest")
        val approvals = stringPreferencesKey("approvals")
        val org = stringPreferencesKey("org")
        val people = stringPreferencesKey("people")
        val seenIds = stringSetPreferencesKey("seen_ids")
        val captured = stringPreferencesKey("captured_mail")
        val localRead = stringSetPreferencesKey("local_read")
    }

    val digestFlow: Flow<Digest> = context.snapshotDataStore.data.map { it.decode(K.digest) ?: Digest() }
    val approvalsFlow: Flow<List<PendingApproval>> = context.snapshotDataStore.data.map { it.decode(K.approvals) ?: emptyList() }

    suspend fun digest(): Digest = digestFlow.first()
    suspend fun saveDigest(d: Digest) = put(K.digest, json.encodeToString(d))

    suspend fun approvals(): List<PendingApproval> = approvalsFlow.first()
    suspend fun saveApprovals(list: List<PendingApproval>) =
        put(K.approvals, json.encodeToString(list.sortedBy { it.firstSeen }.takeLast(200)))

    suspend fun updateApproval(messageId: String, change: (PendingApproval) -> PendingApproval) {
        saveApprovals(approvals().map { if (it.messageId == messageId) change(it) else it })
    }

    suspend fun org(): OrgContext? = context.snapshotDataStore.data.first().decode(K.org)
    suspend fun saveOrg(org: OrgContext) = put(K.org, json.encodeToString(org))

    suspend fun people(): MutableMap<String, CachedPerson> =
        context.snapshotDataStore.data.first().decode<Map<String, CachedPerson>>(K.people)?.toMutableMap() ?: mutableMapOf()
    suspend fun savePeople(map: Map<String, CachedPerson>) =
        put(K.people, json.encodeToString(map.entries.sortedByDescending { it.value.fetchedAt }.take(500).associate { it.toPair() }))

    suspend fun seenIds(): Set<String> = context.snapshotDataStore.data.first()[K.seenIds] ?: emptySet()
    suspend fun saveSeenIds(ids: Set<String>) {
        context.snapshotDataStore.edit { it[K.seenIds] = ids.toList().takeLast(1000).toSet() }
    }

    // ---- Mail captured from Outlook for Android notifications (kept 7 days, max 500)
    suspend fun captured(): List<CapturedMail> = context.snapshotDataStore.data.first().decode(K.captured) ?: emptyList()

    suspend fun upsertCaptured(mail: CapturedMail) = editCaptured { list ->
        val old = list.firstOrNull { it.id == mail.id }
        list.filterNot { it.id == mail.id } + mail.copy(read = old?.read ?: mail.read, postedAt = old?.postedAt ?: mail.postedAt)
    }

    /** Webmail rows: keep the first-seen time, take the latest read state from the page. */
    suspend fun upsertWebmail(rows: List<CapturedMail>) = editCaptured { list ->
        val byId = list.associateBy { it.id }
        list.filterNot { c -> rows.any { it.id == c.id } } + rows.map { r -> byId[r.id]?.let { old -> r.copy(postedAt = old.postedAt) } ?: r }
    }

    /** Mail the user opened from MailBrief (POP3 has no read flag on the server). */
    suspend fun localRead(): Set<String> = context.snapshotDataStore.data.first()[K.localRead] ?: emptySet()
    suspend fun markLocallyRead(id: String) {
        context.snapshotDataStore.edit { p -> p[K.localRead] = ((p[K.localRead] ?: emptySet()) + id).toList().takeLast(2000).toSet() }
    }

    suspend fun markCapturedReadByKey(key: String) = editCaptured { list -> list.map { if (it.key == key) it.copy(read = true) else it } }

    private suspend fun editCaptured(change: (List<CapturedMail>) -> List<CapturedMail>) {
        val cutoff = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
        context.snapshotDataStore.edit { p ->
            val current = p.decode<List<CapturedMail>>(K.captured) ?: emptyList()
            val next = change(current).filter { it.postedAt >= cutoff }.sortedBy { it.postedAt }.takeLast(500)
            p[K.captured] = json.encodeToString(next)
        }
    }

    suspend fun clearAll() { context.snapshotDataStore.edit { it.clear() } }

    private suspend fun put(key: Preferences.Key<String>, value: String) {
        context.snapshotDataStore.edit { it[key] = value }
    }

    private inline fun <reified T> Preferences.decode(key: Preferences.Key<String>): T? =
        this[key]?.let { runCatching { json.decodeFromString<T>(it) }.getOrNull() }
}
