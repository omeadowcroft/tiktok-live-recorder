package app.liverecorder.tiktok

import android.annotation.SuppressLint
import android.content.Intent
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/** Set-up shared by the hidden and the visible browser, plus a small script that reports what TikTok's page receives. */
object Page {
    const val HOME = "https://www.tiktok.com/"
    const val LOGIN = "https://www.tiktok.com/login"
    fun live(user: String) = "https://www.tiktok.com/@$user/live"

    private val origins = setOf("https://www.tiktok.com")

    val supported: Boolean
        get() = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)

    sealed interface Message {
        /** The live details, exactly as TikTok sent them to its own page. */
        data class Room(val body: String) : Message
        /** Who the page thinks is logged in. Null means nobody. */
        data class LoggedInAs(val user: String?) : Message
    }

    /** The page does its own requests; this only reads the answers. */
    private const val SCRIPT = """(function(){
if(window!==window.top||window.__lrOn)return;window.__lrOn=1;
var send=function(o){try{__lr.postMessage(JSON.stringify(o))}catch(e){}};
var room=/\/api-live\/user\/room/;
var f=window.fetch;
window.fetch=function(){return f.apply(this,arguments).then(function(r){
 try{if(room.test(r.url))r.clone().text().then(function(t){send({type:'room',body:t})})}catch(e){}return r})};
var o=XMLHttpRequest.prototype.open;
XMLHttpRequest.prototype.open=function(m,u){if(room.test(''+u))this.addEventListener('load',function(){
 try{send({type:'room',body:this.responseText})}catch(e){}});return o.apply(this,arguments)};
document.addEventListener('DOMContentLoaded',function(){
 var name=null;
 try{var c=JSON.parse(document.getElementById('__UNIVERSAL_DATA_FOR_REHYDRATION__').textContent).__DEFAULT_SCOPE__['webapp.app-context'];
  name=(c.user||{}).uniqueId||null}catch(e){}
 if(name){send({type:'user',name:name});return}
 if(!window.__lrCheck)return;
 f('/passport/web/account/info/').then(function(r){return r.ok?r.json():null}).then(function(j){
  if(!j||!j.data)return;var n=j.data.username||j.data.screen_name;
  if(n)send({type:'user',name:n});else if(j.message==='error')send({type:'user',name:null})}).catch(function(){})
})})()"""

    @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
    fun setUp(web: WebView, checkLogin: Boolean, onMessage: (Message) -> Unit) {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
        }
        WebViewCompat.addWebMessageListener(web, "__lr", origins) { _, message, _, mainFrame, _ ->
            if (!mainFrame) return@addWebMessageListener
            val o = try { JSONObject(message.data ?: "") } catch (_: Exception) { return@addWebMessageListener }
            when (o.optString("type")) {
                "room" -> onMessage(Message.Room(o.optString("body")))
                "user" -> onMessage(Message.LoggedInAs(if (o.isNull("name")) null else o.optString("name")))
            }
        }
        WebViewCompat.addDocumentStartJavaScript(web, "window.__lrCheck=$checkLogin;$SCRIPT", origins)
    }

    fun isWeb(url: String?) = url != null && (url.startsWith("https://") || url.startsWith("http://"))
}
