package app.liverecorder.core

import org.json.JSONException
import org.json.JSONObject

data class StreamOption(val url: String, val quality: String, val codec: String, val rank: Int)

sealed interface Resolution {
    data class Live(val title: String, val streams: List<StreamOption>) : Resolution
    data object Offline : Resolution
    data object NotFound : Resolution
    /** Live, but TikTok gave no stream: usually needs a login, a subscription or an age check. */
    data object Restricted : Resolution
    data class Failed(val reason: Reason) : Resolution

    enum class Reason { NO_NETWORK, NO_ANSWER, REFUSED, WEBVIEW_OUTDATED }
}

/** Reads the live details that TikTok's own live page receives. */
object RoomParser {
    private const val USER_NOT_FOUND = 19881007
    private const val STATUS_LIVE = 2

    fun parse(body: String): Resolution {
        try {
            val root = JSONObject(body)
            if (root.optInt("statusCode") == USER_NOT_FOUND || root.optString("message") == "user_not_found") {
                return Resolution.NotFound
            }
            val data = root.optJSONObject("data") ?: return Resolution.Failed(Resolution.Reason.REFUSED)
            val room = data.optJSONObject("liveRoom")
            val status = room?.optInt("status", 0)?.takeIf { it != 0 }
                ?: data.optJSONObject("user")?.optInt("status", 0) ?: 0
            if (status != STATUS_LIVE || room == null) return Resolution.Offline

            val streams = (options(room.optJSONObject("streamData"), "h264") +
                options(room.optJSONObject("hevcStreamData"), "h265"))
                .distinctBy { it.url }
                // Best picture first. At equal quality H.264 wins because it plays everywhere.
                .sortedWith(compareByDescending<StreamOption> { it.rank }.thenBy { it.codec != "h264" })
            return if (streams.isEmpty()) Resolution.Restricted
            else Resolution.Live(room.optString("title"), streams)
        } catch (_: JSONException) {
            return Resolution.Failed(Resolution.Reason.REFUSED)
        }
    }

    private fun options(stream: JSONObject?, defaultCodec: String): List<StreamOption> {
        val pull = stream?.optJSONObject("pull_data") ?: return emptyList()
        val raw = pull.optString("stream_data")
        if (raw.isBlank()) return emptyList()
        val byName = try { JSONObject(raw).optJSONObject("data") } catch (_: JSONException) { null } ?: return emptyList()
        return byName.keys().asSequence().mapNotNull { name ->
            if (name == "ao") return@mapNotNull null // audio only
            val main = byName.optJSONObject(name)?.optJSONObject("main") ?: return@mapNotNull null
            val url = main.optString("flv")
            if (!url.startsWith("http")) return@mapNotNull null
            val params = try { JSONObject(main.optString("sdk_params")) } catch (_: JSONException) { JSONObject() }
            val codec = params.optString("VCodec").ifBlank { defaultCodec }.lowercase()
            StreamOption(url.replaceFirst("http://", "https://"), name, codec, rank(name))
        }.toList()
    }

    private fun rank(name: String): Int = when {
        name.startsWith("origin") -> 100
        name.startsWith("uhd") -> 80
        name.startsWith("fhd") || name.startsWith("full_hd") -> 70
        name.startsWith("hd") -> 60
        name.startsWith("sd") -> 40
        name.startsWith("ld") -> 20
        else -> 10
    } + if (name.endsWith("60")) 5 else 0
}
