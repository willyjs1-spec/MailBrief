package com.willy.mailbrief.priority

import com.willy.mailbrief.data.CachedPerson
import com.willy.mailbrief.data.OrgContext
import com.willy.mailbrief.data.Person
import com.willy.mailbrief.data.SnapshotStore
import com.willy.mailbrief.graph.GraphClient

/**
 * Knows who the signed-in user is in the org chart and who each sender is.
 * Org context is refreshed weekly, sender profiles are cached for 7 days.
 */
class OrgDirectory(private val graph: GraphClient, private val store: SnapshotStore) {

    private val ttl = 7L * 24 * 60 * 60 * 1000

    suspend fun context(now: Long = System.currentTimeMillis()): OrgContext {
        store.org()?.takeIf { now - it.fetchedAt < ttl }?.let { return it }
        val me = graph.me()
        val chain = runCatching { graph.managerChain(me.id) }.getOrDefault(emptyList())
        val reports = graph.directReports(me.id)
        val peers = chain.firstOrNull()?.let { mgr -> graph.directReports(mgr.id).filter { it.id != me.id } } ?: emptyList()
        return OrgContext(me, chain, reports, peers, now).also { store.saveOrg(it) }
    }

    /** Resolves sender profiles (job title, department) for all given emails in one pass. */
    suspend fun resolve(emails: Collection<String>, org: OrgContext, now: Long = System.currentTimeMillis()): Map<String, Person?> {
        val cache = store.people()
        val known = (org.managerChain + org.directReports + org.peers + org.me).associateBy { it.email }
        val result = mutableMapOf<String, Person?>()
        var changed = false
        for (raw in emails.distinct()) {
            val email = raw.lowercase()
            val knownPerson = known[email]
            if (knownPerson != null) { result[email] = knownPerson; continue }
            val cached = cache[email]
            if (cached != null && now - cached.fetchedAt < ttl) { result[email] = cached.person; continue }
            // External domains are not in the directory: skip the lookup.
            val person = if (email.substringAfter('@') == org.companyDomain) runCatching { graph.userByEmail(email) }.getOrNull() else null
            cache[email] = CachedPerson(person, now); changed = true
            result[email] = person
        }
        if (changed) store.savePeople(cache)
        return result
    }
}
