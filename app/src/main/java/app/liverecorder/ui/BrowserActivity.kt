package app.liverecorder.ui

import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import app.liverecorder.App
import app.liverecorder.BuildConfig
import app.liverecorder.tiktok.Page
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Shows TikTok's own page: to log in, or (with [USER]) to complete a check TikTok is asking for. */
class BrowserActivity : ComponentActivity() {
    private val accounts by lazy { (application as App).accounts }
    private val user by lazy { intent.getStringExtra(USER) }
    private var web: WebView? = null
    private var checking by mutableStateOf(false)
    private var note by mutableStateOf<String?>(null)
    private var answer: CompletableDeferred<String?>? = null
    private var previous: String? = null
    private var closing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (!Page.supported) { finish(); return }
        if (user == null && !BuildConfig.DEBUG) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val view = try { WebView(this) } catch (_: Exception) { finish(); return }
        web = view
        view.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        Page.setUp(view, checkLogin = user == null) { if (it is Page.Message.LoggedInAs) answer?.complete(it.user) }
        view.webViewClient = object : WebViewClient() {
            // TikTok's page tries to open its app through its own link types.
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = !Page.isWeb(r.url.toString())
            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                if (r.isForMainFrame) note = "The page didn't load. Check your connection, then close this and try again."
            }
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean { web = null; v.destroy(); close(); return true }
        }
        setContent {
            AppTheme {
                Surface {
                    BackHandler { if (!checking && web?.canGoBack() == true) web?.goBack() else close() }
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(if (user == null) "Log in to TikTok" else "TikTok", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            TextButton(::close) { Text(if (user == null) "Cancel" else "Done", color = MaterialTheme.colorScheme.onSurface) }
                        }
                        Text(note ?: if (user == null) "Use your phone, email or username. Google and Facebook buttons don't work inside other apps."
                            else "Complete anything TikTok asks for, then press Done.",
                            Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp), style = MaterialTheme.typography.bodySmall,
                            color = if (note != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        Box(Modifier.fillMaxSize()) {
                            AndroidView({ view }, Modifier.fillMaxSize())
                            if (checking) Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), androidx.compose.foundation.layout.Arrangement.Center, Alignment.CenterHorizontally) {
                                CircularProgressIndicator()
                                Text("Checking the login works", Modifier.padding(top = 16.dp))
                            }
                        }
                    }
                }
            }
        }
        lifecycleScope.launch {
            val u = user
            if (u != null) { view.loadUrl(Page.live(u)); return@launch }
            previous = accounts.state.value.active?.name
            accounts.clearBrowser()
            view.loadUrl(Page.LOGIN)
            while (isActive) {
                delay(1_000)
                if (!closing && accounts.hasSession() && confirm(view)) return@launch
            }
        }
    }

    /** TikTok has set a session. Load a page with it and see whether TikTok agrees who this is. */
    private suspend fun confirm(view: WebView): Boolean {
        checking = true
        val a = CompletableDeferred<String?>().also { answer = it }
        view.loadUrl(Page.HOME)
        val name = withTimeoutOrNull(25_000) { a.await() }
        answer = null
        if (closing) return true
        if (name != null) {
            accounts.add(name)
            closing = true
            finish()
            return true
        }
        accounts.clearBrowser()
        note = "TikTok didn't confirm that login, so it wasn't saved. Please try again."
        view.loadUrl(Page.LOGIN)
        checking = false
        return false
    }

    private fun close() {
        if (closing) return
        closing = true
        lifecycleScope.launch {
            if (user == null) withContext(NonCancellable) { accounts.use(previous) }
            finish()
        }
    }

    override fun onDestroy() {
        web?.let { (it.parent as? ViewGroup)?.removeView(it); it.destroy() }
        web = null
        super.onDestroy()
    }

    companion object { const val USER = "user" }
}
