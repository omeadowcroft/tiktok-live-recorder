package app.liverecorder.tiktok

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import app.liverecorder.core.LiveResolver
import app.liverecorder.core.Resolution
import app.liverecorder.core.Resolution.Reason
import app.liverecorder.core.RoomParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream

/** Opens the live page in a hidden browser just long enough to learn where the video is. */
class PageResolver(private val context: Context, private val accounts: Accounts) : LiveResolver {

    override suspend fun resolve(user: String): Resolution = withContext(Dispatchers.Main) {
        if (!online()) return@withContext Resolution.Failed(Reason.NO_NETWORK)
        if (!Page.supported) return@withContext Resolution.Failed(Reason.WEBVIEW_OUTDATED)
        val result = CompletableDeferred<Resolution>()
        var web: WebView? = null
        try {
            web = WebView(context)
            val account = accounts.state.value.active
            Page.setUp(web, checkLogin = account != null) { m ->
                when (m) {
                    is Page.Message.Room -> result.complete(RoomParser.parse(m.body))
                    is Page.Message.LoggedInAs -> if (account != null) accounts.setWorking(account, m.user != null)
                }
            }
            web.settings.blockNetworkImage = true
            web.webViewClient = Client(result)
            // The page needs a size to lay itself out, even though nobody sees it.
            web.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.EXACTLY))
            web.layout(0, 0, 1080, 2000)
            web.loadUrl(Page.live(user))
            withTimeoutOrNull(30_000) { result.await() } ?: Resolution.Failed(Reason.NO_ANSWER)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) { // the system browser is briefly missing while it updates itself
            Resolution.Failed(Reason.NO_ANSWER)
        } finally {
            web?.stopLoading()
            web?.destroy()
        }
    }

    private fun online(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    private class Client(private val result: CompletableDeferred<Resolution>) : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = !Page.isWeb(request.url.toString())

        /** The page would play the video itself, doubling the data used. */
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val path = request.url.path.orEmpty()
            val heavy = listOf(".flv", ".m3u8", ".ts", ".mp4", ".mpd", ".m4s", ".woff2", ".webp", ".image", ".jpeg", ".png").any { path.endsWith(it) }
            return if (heavy) WebResourceResponse("text/plain", "utf-8", 404, "Skipped", emptyMap(), ByteArrayInputStream(ByteArray(0))) else null
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) result.complete(Resolution.Failed(Reason.NO_ANSWER))
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            result.complete(Resolution.Failed(Reason.NO_ANSWER))
            return true // otherwise Android closes the whole app
        }
    }
}
