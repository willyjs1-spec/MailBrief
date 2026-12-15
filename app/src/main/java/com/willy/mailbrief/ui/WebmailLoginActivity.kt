package com.willy.mailbrief.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.willy.mailbrief.mail.WebmailReader

/**
 * Sign-in to Outlook on the web inside MailBrief. The session cookies are kept by Android's WebView
 * (private to this app) and later used by [WebmailReader] to read the inbox list.
 * MailBrief never sees or stores the password: it is typed into Microsoft's own page.
 */
class WebmailLoginActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_URL = "url"
        fun intent(context: Context, url: String) = Intent(context, WebmailLoginActivity::class.java).putExtra(EXTRA_URL, url)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL) ?: "https://outlook.office.com/mail/"
        setContent {
            MailBriefTheme {
                var web by remember { mutableStateOf<WebView?>(null) }
                var title by remember { mutableStateOf("Masuk ke webmail") }
                var loading by remember { mutableStateOf(true) }
                BackHandler { if (web?.canGoBack() == true) web?.goBack() else finishWithSave() }
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text(title, maxLines = 1) },
                            navigationIcon = { IconButton(onClick = { finishWithSave() }) { Icon(Icons.Outlined.Close, "Tutup") } },
                            actions = { TextButton(onClick = { finishWithSave() }) { Text("Selesai") } },
                        )
                    },
                ) { pad ->
                    Column(Modifier.padding(pad).fillMaxSize()) {
                        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    WebmailReader.configure(this)
                                    webViewClient = object : WebViewClient() {
                                        override fun onPageFinished(view: WebView, u: String) {
                                            loading = false
                                            title = view.title?.takeIf { it.isNotBlank() } ?: "Webmail"
                                            CookieManager.getInstance().flush()
                                        }
                                        override fun onPageStarted(view: WebView, u: String, favicon: android.graphics.Bitmap?) { loading = true }
                                    }
                                    loadUrl(url)
                                    web = this
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    private fun finishWithSave() {
        CookieManager.getInstance().flush()
        setResult(RESULT_OK)
        finish()
    }
}
