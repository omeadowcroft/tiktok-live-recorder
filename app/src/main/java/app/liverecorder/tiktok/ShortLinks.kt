package app.liverecorder.tiktok

import app.liverecorder.core.LinkParser
import app.liverecorder.core.Target
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

object ShortLinks {
    private val client by lazy { OkHttpClient.Builder().followRedirects(false).build() }

    /** Follows a vm.tiktok.com link to the account behind it, or null if that did not work. */
    suspend fun follow(link: String): String? = withContext(Dispatchers.IO) {
        var url = link
        try {
            repeat(5) {
                val next = client.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    r.header("Location")?.let { r.request.url.resolve(it)?.toString() }
                } ?: return@withContext null
                (LinkParser.parse(next) as? Target.User)?.let { return@withContext it.name }
                url = next
            }
        } catch (_: IOException) {
        } catch (_: IllegalArgumentException) {
        }
        null
    }
}
