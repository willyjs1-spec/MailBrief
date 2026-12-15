package com.willy.mailbrief.auth

import android.app.Activity
import android.content.Context
import com.microsoft.identity.client.AcquireTokenParameters
import com.microsoft.identity.client.AcquireTokenSilentParameters
import com.microsoft.identity.client.AuthenticationCallback
import com.microsoft.identity.client.IAccount
import com.microsoft.identity.client.IAuthenticationResult
import com.microsoft.identity.client.ISingleAccountPublicClientApplication
import com.microsoft.identity.client.PublicClientApplication
import com.microsoft.identity.client.SignInParameters
import com.microsoft.identity.client.exception.MsalException
import com.microsoft.identity.client.exception.MsalUiRequiredException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class NotSignedInException(msg: String = "Belum masuk ke akun Outlook") : Exception(msg)

/**
 * Outlook / Microsoft 365 connector via MSAL (delegated, single account, read-only).
 *
 * Two permission tiers:
 *  - BASE (User.Read, Mail.Read): enough to read and summarise mail.
 *  - ORG  (+ User.Read.All, needs admin consent): job titles and manager chain for priority.
 * If ORG is not consented yet, the app keeps working on BASE and priority falls back to
 * importance, approval and domain.
 */
class AuthManager(private val context: Context) {

    companion object {
        val BASE_SCOPES = listOf("User.Read", "Mail.Read")
        val ORG_SCOPES = BASE_SCOPES + "User.Read.All"
        private const val ORG_RECHECK_MS = 6 * 60 * 60 * 1000L
    }

    val configStore = AuthConfigStore(context)
    private val mutex = Mutex()
    @Volatile private var app: ISingleAccountPublicClientApplication? = null
    @Volatile private var appKey: String? = null

    /** null = not checked yet. */
    @Volatile var orgAccess: Boolean? = null
        private set
    @Volatile private var orgCheckedAt = 0L

    private suspend fun client(): ISingleAccountPublicClientApplication = mutex.withLock {
        val cfg = configStore.load() ?: throw NotConfiguredException()
        val key = "${cfg.clientId}|${cfg.tenant}"
        app?.takeIf { appKey == key } ?: withContext(Dispatchers.IO) {
            PublicClientApplication.createSingleAccountPublicClientApplication(context, AppSignature.writeMsalConfig(context, cfg))
        }.also { app = it; appKey = key }
    }

    fun isConfigured() = configStore.load() != null

    /** Saves new Azure values. Signs out of the previous configuration first. */
    suspend fun configure(cfg: AuthConfig) {
        if (isConfigured()) signOut()
        configStore.save(cfg)
        mutex.withLock { app = null; appKey = null }
        orgAccess = null
    }

    suspend fun account(): IAccount? = withContext(Dispatchers.IO) {
        if (!isConfigured()) null else runCatching { client().currentAccount?.currentAccount }.getOrNull()
    }

    suspend fun status(): AuthStatus = when {
        !isConfigured() -> AuthStatus.NotConfigured
        else -> account()?.let { AuthStatus.SignedIn(it.username) } ?: AuthStatus.SignedOut
    }

    /** Interactive sign-in with the base permissions. Replaces any account already signed in. */
    suspend fun signIn(activity: Activity): IAccount {
        val c = client()
        withContext(Dispatchers.IO) {
            if (runCatching { c.currentAccount?.currentAccount }.getOrNull() != null) runCatching { c.signOut() }
        }
        orgAccess = null
        return suspendCancellableCoroutine { cont ->
            c.signIn(
                SignInParameters.builder()
                    .withActivity(activity)
                    .withScopes(BASE_SCOPES)
                    .withCallback(callback(cont) { it.account })
                    .build()
            )
        }
    }

    /** Asks for User.Read.All (job titles + org chart). Shows Microsoft's consent / "request approval" page. */
    suspend fun requestOrgAccess(activity: Activity): Boolean {
        val c = client()
        val acc = account() ?: throw NotSignedInException()
        val granted = suspendCancellableCoroutine { cont ->
            c.acquireToken(
                AcquireTokenParameters.Builder()
                    .startAuthorizationFromActivity(activity)
                    .forAccount(acc)
                    .withScopes(ORG_SCOPES)
                    .withCallback(callback(cont) { r -> r.scope.any { it.equals("User.Read.All", true) } })
                    .build()
            )
        }
        orgAccess = granted; orgCheckedAt = System.currentTimeMillis()
        return granted
    }

    /** Silent token for another resource, e.g. Outlook IMAP/POP/SMTP (XOAUTH2). */
    suspend fun tokenForScopes(scopes: List<String>): String = withContext(Dispatchers.IO) {
        val c = client()
        val acc = c.currentAccount?.currentAccount ?: throw NotSignedInException("Masuk dulu dengan OAuth Microsoft di menu Akun Outlook")
        silent(c, acc, scopes) ?: throw NotSignedInException("Izin OAuth untuk protokol email belum diberikan. Tekan \"Masuk dengan Microsoft\".")
    }

    /** Interactive consent for protocol scopes. Signs in first when no account is present. */
    suspend fun consentScopes(activity: Activity, scopes: List<String>): String {
        val c = client()
        val acc = account() ?: signIn(activity)
        return suspendCancellableCoroutine { cont ->
            c.acquireToken(
                AcquireTokenParameters.Builder()
                    .startAuthorizationFromActivity(activity)
                    .forAccount(acc)
                    .withScopes(scopes)
                    .withCallback(callback(cont) { it.accessToken })
                    .build()
            )
        }
    }

    suspend fun signOut() = withContext(Dispatchers.IO) {
        runCatching { client().signOut() }
        orgAccess = null
    }

    /**
     * Silent token for Graph calls (background-safe). Uses the org tier when consented, else the base tier.
     * Throws NotSignedInException when interactive sign-in is needed again.
     */
    suspend fun accessToken(): String = withContext(Dispatchers.IO) {
        val c = client()
        val acc = c.currentAccount?.currentAccount ?: throw NotSignedInException()
        val now = System.currentTimeMillis()
        val tryOrg = orgAccess != false || now - orgCheckedAt > ORG_RECHECK_MS
        if (tryOrg) {
            val t = silent(c, acc, ORG_SCOPES)
            orgAccess = t != null; orgCheckedAt = now
            if (t != null) return@withContext t
        }
        silent(c, acc, BASE_SCOPES) ?: throw NotSignedInException("Sesi Outlook berakhir. Silakan masuk lagi.")
    }

    private fun silent(c: ISingleAccountPublicClientApplication, acc: IAccount, scopes: List<String>): String? = try {
        c.acquireTokenSilent(
            AcquireTokenSilentParameters.Builder()
                .forAccount(acc)
                .fromAuthority(acc.authority)
                .withScopes(scopes)
                .build()
        ).accessToken
    } catch (e: MsalUiRequiredException) {
        null
    }

    private fun <T> callback(cont: CancellableContinuation<T>, map: (IAuthenticationResult) -> T) = object : AuthenticationCallback {
        override fun onSuccess(result: IAuthenticationResult) { if (cont.isActive) cont.resume(map(result)) }
        override fun onError(e: MsalException) { if (cont.isActive) cont.resumeWithException(e) }
        override fun onCancel() { if (cont.isActive) cont.resumeWithException(NotSignedInException("Login dibatalkan.")) }
    }
}
