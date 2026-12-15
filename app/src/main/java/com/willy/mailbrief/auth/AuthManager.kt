package com.willy.mailbrief.auth

import android.app.Activity
import android.content.Context
import com.microsoft.identity.client.AcquireTokenSilentParameters
import com.microsoft.identity.client.AuthenticationCallback
import com.microsoft.identity.client.IAccount
import com.microsoft.identity.client.IAuthenticationResult
import com.microsoft.identity.client.ISingleAccountPublicClientApplication
import com.microsoft.identity.client.PublicClientApplication
import com.microsoft.identity.client.SignInParameters
import com.microsoft.identity.client.exception.MsalException
import com.microsoft.identity.client.exception.MsalUiRequiredException
import com.willy.mailbrief.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class NotSignedInException(msg: String = "Belum masuk ke akun Outlook") : Exception(msg)

/**
 * Outlook / Microsoft 365 connector via MSAL (delegated permissions, single account).
 * Tokens are cached and refreshed by MSAL; background workers use acquireTokenSilent only.
 */
class AuthManager(private val context: Context) {

    companion object {
        /** Microsoft Graph delegated scopes. User.Read.All needs tenant admin consent (jobTitle + manager lookups). */
        val SCOPES = listOf(
            "User.Read",
            "User.Read.All",
            "Mail.Read",
            "offline_access",
        )
    }

    private val mutex = Mutex()
    @Volatile private var app: ISingleAccountPublicClientApplication? = null

    private suspend fun client(): ISingleAccountPublicClientApplication = mutex.withLock {
        app ?: withContext(Dispatchers.IO) {
            PublicClientApplication.createSingleAccountPublicClientApplication(context, R.raw.auth_config)
        }.also { app = it }
    }

    suspend fun account(): IAccount? = withContext(Dispatchers.IO) {
        runCatching { client().currentAccount?.currentAccount }.getOrNull()
    }

    suspend fun signIn(activity: Activity): IAccount {
        val c = client()
        return suspendCancellableCoroutine { cont -> signInWith(c, activity, cont) }
    }

    private fun signInWith(
        c: ISingleAccountPublicClientApplication,
        activity: Activity,
        cont: kotlinx.coroutines.CancellableContinuation<IAccount>,
    ) {
        c.signIn(
            SignInParameters.builder()
                .withActivity(activity)
                .withScopes(SCOPES)
                .withCallback(object : AuthenticationCallback {
                    override fun onSuccess(result: IAuthenticationResult) = cont.resume(result.account)
                    override fun onError(e: MsalException) = cont.resumeWithException(e)
                    override fun onCancel() = cont.resumeWithException(NotSignedInException("Login dibatalkan"))
                })
                .build()
        )
    }

    suspend fun signOut() = withContext(Dispatchers.IO) { runCatching { client().signOut() } }

    /** Silent token for background sync. Throws NotSignedInException when interactive login is needed. */
    suspend fun accessToken(): String = withContext(Dispatchers.IO) {
        val c = client()
        val acc = c.currentAccount?.currentAccount ?: throw NotSignedInException()
        try {
            c.acquireTokenSilent(
                AcquireTokenSilentParameters.Builder()
                    .forAccount(acc)
                    .fromAuthority(acc.authority)
                    .withScopes(SCOPES)
                    .build()
            ).accessToken
        } catch (e: MsalUiRequiredException) {
            throw NotSignedInException("Sesi Outlook berakhir, silakan masuk lagi")
        }
    }
}
