package com.willy.mailbrief.mail

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.coroutines.resume

/**
 * "Webmail" method: reads the inbox list of Outlook on the web (Microsoft 365 or Exchange OWA)
 * with the session the user opened in [com.willy.mailbrief.ui.WebmailLoginActivity].
 * Nothing is clicked or changed on the page; the script only reads the visible message list.
 */
object WebmailReader {

    @Serializable
    data class Row(
        val id: String,
        val sender: String = "",
        val email: String = "",
        val subject: String = "",
        val preview: String = "",
        val time: String = "",
        val unread: Boolean = false,
    )

    @Serializable
    data class Result(val state: String, val items: List<Row> = emptyList(), val url: String = "")

    /** Desktop browser identity: the mobile page of Outlook on the web may ask to install the app instead. */
    const val DESKTOP_UA =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val json = Json { ignoreUnknownKeys = true }

    /** Reads the message list from the page. Works for the current Outlook on the web and Exchange OWA. */
    val EXTRACT_JS = """
        (function(){
          function t(e){return e?(e.textContent||'').replace(/\s+/g,' ').trim():''}
          var loc=location.href;
          if(/login\.(microsoftonline|live|windows)\.(com|net)|\/adfs\/|\/owa\/auth\/logon|\/oauth2\//i.test(loc)||document.querySelector('input[type=password]'))
            return JSON.stringify({state:'login',items:[],url:loc});
          var rows=[].slice.call(document.querySelectorAll('[role="listbox"] [role="option"],div[data-convid],[data-item-id],tr[role="option"]'));
          var seen={},out=[];
          rows.forEach(function(r,i){
            var id=r.getAttribute('data-convid')||r.getAttribute('data-item-id')||r.id||('row'+i);
            if(seen[id])return; seen[id]=1;
            var label=r.getAttribute('aria-label')||'';
            var lines=(r.innerText||'').split('\n').map(function(s){return s.trim()}).filter(function(s){return s.length>0});
            var se=r.querySelector('[data-testid="SenderName"],[data-sender],span[title*="@"]');
            var sender=t(se)||lines[0]||'';
            var st=se?(se.getAttribute('title')||se.getAttribute('data-sender')||''):'';
            var email=st.indexOf('@')>0?st.replace(/^.*<|>.*$/g,'').trim():'';
            var sub=r.querySelector('[data-testid="SubjectLine"],[class*="subject" i]');
            var subject=t(sub);
            var te=r.querySelector('[data-testid="SentReceivedSavedTime"],time,[class*="time" i][title],span[title*=":"]');
            var time=te?(te.getAttribute('datetime')||te.getAttribute('title')||t(te)):'';
            var pe=r.querySelector('[data-testid="PreviewText"],[class*="preview" i]');
            var preview=t(pe);
            if(!subject){
              var rest=lines.filter(function(s){return s!==sender&&s!==time.trim()&&s!==t(te)});
              subject=rest[0]||'';
              if(!preview)preview=rest.slice(1).join(' ');
            }
            var unread=/(^|\W)(unread|belum dibaca)(\W|$)/i.test(label)||!!r.querySelector('[class*="unread" i]');
            if(sender||subject)out.push({id:String(id),sender:sender,email:email,subject:subject,preview:preview.slice(0,600),time:time,unread:unread});
          });
          return JSON.stringify({state:out.length?'ok':'empty',items:out.slice(0,60),url:loc});
        })()
    """.trimIndent()

    @SuppressLint("SetJavaScriptEnabled")
    fun configure(web: WebView) {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            userAgentString = DESKTOP_UA
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
    }

    /** Loads [url] in a hidden WebView with the saved session and extracts the inbox list. */
    suspend fun read(context: Context, url: String, timeoutMs: Long = 40_000): Result =
        run(context, timeoutMs) { it.loadUrl(url) }

    /** Same extraction on given HTML (used by tests). */
    suspend fun readHtml(context: Context, html: String, baseUrl: String, timeoutMs: Long = 15_000): Result =
        run(context, timeoutMs) { it.loadDataWithBaseURL(baseUrl, html, "text/html", "UTF-8", null) }

    private suspend fun run(context: Context, timeoutMs: Long, load: (WebView) -> Unit): Result = withContext(Dispatchers.Main) {
        val web = WebView(context.applicationContext)
        try {
            configure(web)
            web.webViewClient = WebViewClient()
            // A real size, so the virtualised message list renders rows.
            web.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY))
            web.layout(0, 0, 1280, 2400)
            load(web)
            var last = Result("timeout")
            withTimeoutOrNull(timeoutMs) {
                while (true) {
                    delay(1_500)
                    last = evaluate(web) ?: continue
                    if (last.state == "ok" || last.state == "login") break
                }
            }
            last
        } finally {
            web.stopLoading()
            web.destroy()
        }
    }

    private suspend fun evaluate(web: WebView): Result? = kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        web.evaluateJavascript(EXTRACT_JS) { raw ->
            // evaluateJavascript returns a JSON string literal: decode it twice.
            val r = runCatching {
                val inner = json.decodeFromString<String>(raw)
                json.decodeFromString<Result>(inner)
            }.getOrNull()
            if (cont.isActive) cont.resume(r)
        }
    }

    fun clearSession() {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        android.webkit.WebStorage.getInstance().deleteAllData()
    }

    /** Best-effort parse of the time text shown by Outlook on the web; null when unknown. */
    fun parseTime(text: String, now: Long = System.currentTimeMillis()): Long? {
        val s = text.trim()
        if (s.isEmpty()) return null
        runCatching { return java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() }
        runCatching { return java.time.Instant.parse(s).toEpochMilli() }
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.LocalDate.now(zone)
        Regex("""(\d{1,2})[:.](\d{2})\s*([AaPp][Mm])?""").find(s)?.let { m ->
            var h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
            val ampm = m.groupValues[3].lowercase()
            if (ampm == "pm" && h < 12) h += 12
            if (ampm == "am" && h == 12) h = 0
            val date = Regex("""(\d{1,4})[/\-.](\d{1,2})[/\-.](\d{2,4})""").find(s)?.let { d ->
                val (a, b, c) = d.destructured
                runCatching {
                    if (a.length == 4) java.time.LocalDate.of(a.toInt(), b.toInt(), c.toInt())
                    else {
                        val y = if (c.length == 2) 2000 + c.toInt() else c.toInt()
                        // US order (M/d/y) when the first number cannot be a month, else d/M/y.
                        if (a.toInt() > 12) java.time.LocalDate.of(y, b.toInt(), a.toInt()) else java.time.LocalDate.of(y, a.toInt(), b.toInt())
                    }
                }.getOrNull()
            } ?: today
            val t = date.atTime(h % 24, min).atZone(zone).toInstant().toEpochMilli()
            return if (t > now + 3600_000L) t - 24 * 3600_000L else t
        }
        return null
    }
}
