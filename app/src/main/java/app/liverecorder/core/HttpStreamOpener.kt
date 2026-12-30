package app.liverecorder.core

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

class HttpStreamOpener(stallSeconds: Long = 15) : StreamOpener {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(stallSeconds, TimeUnit.SECONDS) // no data for this long counts as a drop
        .retryOnConnectionFailure(true)
        .build()

    @Volatile private var call: Call? = null

    override fun open(url: String): InputStream {
        val c = client.newCall(Request.Builder().url(url).header("Referer", "https://www.tiktok.com/").build())
        call = c
        val response = c.execute()
        if (!response.isSuccessful) { response.close(); throw IOException("Server answered ${response.code}") }
        return response.body!!.byteStream()
    }

    override fun abort() {
        call?.cancel()
        client.connectionPool.evictAll()
    }
}
