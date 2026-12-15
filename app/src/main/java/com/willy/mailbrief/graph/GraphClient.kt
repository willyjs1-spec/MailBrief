package com.willy.mailbrief.graph

import com.willy.mailbrief.data.Person
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant
import java.util.concurrent.TimeUnit

class GraphException(val code: Int, msg: String) : IOException(msg)

/** Thin Microsoft Graph client: read-only access to mail and the org chart. */
class GraphClient(private val tokenProvider: suspend () -> String) {

    private val base = "https://graph.microsoft.com/v1.0"
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    // ---------- DTOs ----------
    @Serializable data class GEmail(val address: String = "", val name: String = "")
    @Serializable data class GRecipient(val emailAddress: GEmail = GEmail())
    @Serializable data class GBody(val contentType: String = "text", val content: String = "")
    @Serializable data class GDate(val dateTime: String? = null, val timeZone: String? = null)
    @Serializable data class GFlag(val flagStatus: String = "notFlagged", val dueDateTime: GDate? = null)

    @Serializable
    data class GMessage(
        val id: String,
        val conversationId: String = "",
        val subject: String? = null,
        val from: GRecipient? = null,
        val toRecipients: List<GRecipient> = emptyList(),
        val ccRecipients: List<GRecipient> = emptyList(),
        val receivedDateTime: String,
        val bodyPreview: String = "",
        val body: GBody? = null,
        val importance: String = "normal",
        val isRead: Boolean = false,
        val webLink: String = "",
        val flag: GFlag? = null,
        val inferenceClassification: String = "focused",
        val hasAttachments: Boolean = false,
    ) {
        val receivedMillis: Long get() = runCatching { Instant.parse(receivedDateTime).toEpochMilli() }.getOrDefault(0L)
    }

    @Serializable
    data class GUser(
        val id: String = "",
        val displayName: String? = null,
        val mail: String? = null,
        val userPrincipalName: String? = null,
        val jobTitle: String? = null,
        val department: String? = null,
        val companyName: String? = null,
    ) {
        fun toPerson() = Person(
            id = id, name = displayName.orEmpty(),
            email = (mail ?: userPrincipalName).orEmpty().lowercase(),
            jobTitle = jobTitle, department = department, companyName = companyName,
        )
    }

    @Serializable data class GSent(val id: String, val sentDateTime: String? = null)
    @Serializable private data class Page<T>(val value: List<T> = emptyList(), @SerialName("@odata.nextLink") val next: String? = null)

    private val userSelect = "id,displayName,mail,userPrincipalName,jobTitle,department,companyName"

    // ---------- API ----------
    suspend fun me(): Person = get<GUser>("$base/me?\$select=$userSelect").toPerson()

    /** Walks up the manager chain (max 6 levels). 404 means top of the org. */
    suspend fun managerChain(meId: String, maxLevels: Int = 6): List<Person> {
        val chain = mutableListOf<Person>()
        var current = meId
        repeat(maxLevels) {
            val mgr = runCatching { get<GUser>("$base/users/$current/manager?\$select=$userSelect") }
                .getOrElse { e -> if (e is GraphException && e.code == 404) return chain else throw e }
            if (mgr.id.isBlank() || chain.any { it.id == mgr.id }) return chain
            chain += mgr.toPerson()
            current = mgr.id
        }
        return chain
    }

    suspend fun directReports(userId: String): List<Person> =
        runCatching { get<Page<GUser>>("$base/users/$userId/directReports?\$select=$userSelect&\$top=100").value.map { it.toPerson() } }
            .getOrDefault(emptyList())

    /** Directory profile of any sender in the tenant; null for external senders. */
    suspend fun userByEmail(email: String): Person? =
        runCatching { get<GUser>("$base/users/${enc(email)}?\$select=$userSelect").toPerson() }
            .getOrElse { e -> if (e is GraphException && (e.code == 404 || e.code == 400)) null else throw e }

    /** Inbox messages received since [sinceMillis], newest first (max [limit]). */
    suspend fun inboxSince(sinceMillis: Long, limit: Int = 100): List<GMessage> {
        val since = Instant.ofEpochMilli(sinceMillis).toString()
        val select = "id,conversationId,subject,from,toRecipients,ccRecipients,receivedDateTime,bodyPreview," +
            "body,importance,isRead,webLink,flag,inferenceClassification,hasAttachments"
        var url: String? = "$base/me/mailFolders/inbox/messages".toHttpUrl().newBuilder()
            .addQueryParameter("\$filter", "receivedDateTime ge $since")
            .addQueryParameter("\$orderby", "receivedDateTime desc")
            .addQueryParameter("\$select", select)
            .addQueryParameter("\$top", "50")
            .build().toString()
        val out = mutableListOf<GMessage>()
        while (url != null && out.size < limit) {
            val page = get<Page<GMessage>>(url, preferText = true)
            out += page.value
            url = page.next
        }
        return out.take(limit)
    }

    /** True when the signed-in user has already replied in this conversation (used to auto-close approvals). */
    suspend fun hasRepliedInConversation(conversationId: String, afterMillis: Long): Boolean {
        val url = "$base/me/mailFolders/sentitems/messages".toHttpUrl().newBuilder()
            .addQueryParameter("\$filter", "conversationId eq '${conversationId.replace("'", "''")}'")
            .addQueryParameter("\$select", "id,sentDateTime")
            .addQueryParameter("\$top", "5")
            .build().toString()
        val sent = runCatching { get<Page<GSent>>(url).value }.getOrDefault(emptyList())
        return sent.any { s -> s.sentDateTime?.let { Instant.parse(it).toEpochMilli() > afterMillis } ?: false }
    }

    // ---------- HTTP ----------
    private suspend inline fun <reified T> get(url: String, preferText: Boolean = false): T = withContext(Dispatchers.IO) {
        val token = tokenProvider()
        val req = Request.Builder().url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .apply { if (preferText) header("Prefer", "outlook.body-content-type=\"text\"") }
            .build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (resp.code == 429 || resp.code == 503) throw GraphException(resp.code, "Graph sedang sibuk, dicoba lagi nanti")
            if (!resp.isSuccessful) throw GraphException(resp.code, "Graph ${resp.code}: ${body.take(200)}")
            json.decodeFromString<T>(body)
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
