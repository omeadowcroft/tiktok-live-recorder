package app.liverecorder.ui

import app.liverecorder.core.Phase
import app.liverecorder.core.Resolution
import app.liverecorder.core.Resolution.Reason
import app.liverecorder.recording.RecorderState

class Described(val title: String, val detail: String? = null, val offerPage: Boolean = false)

fun describe(s: RecorderState): Described {
    if (s.badShortLink) return Described("Can't open that short link", "Still trying. Pasting the @username instead is quicker.")
    val st = s.status
    val again = if (st.phase == Phase.RECONNECTING) "Reconnecting" else "Connecting"
    return when (val p = st.problem) {
        null -> when (st.phase) {
            Phase.CONNECTING -> Described("Connecting")
            Phase.WAITING -> Described("Waiting for the live to start")
            Phase.RECORDING -> Described("Recording")
            Phase.RECONNECTING -> Described("Reconnecting", "The live dropped. What was recorded is safe.")
        }
        Resolution.Offline ->
            if (st.phase == Phase.RECONNECTING) Described("Live may have ended", "Checking for a moment before saving.")
            else Described("Waiting for the live to start", "Recording begins by itself when they go live.")
        Resolution.NotFound -> Described("Account not found", "Check the spelling. Still trying in case TikTok is wrong.")
        Resolution.Restricted -> Described("This live is restricted", "TikTok isn't sharing the video. Logging in may help.")
        is Resolution.Failed -> when (p.reason) {
            Reason.NO_NETWORK -> Described("No internet connection", "Continues as soon as the phone is back online.")
            Reason.WEBVIEW_OUTDATED -> Described("Update needed", "Update Android System WebView in the Play Store.")
            else -> Described(again, if (st.failures >= 3) "TikTok isn't answering. It may want you to complete a check." else "TikTok didn't answer. Trying again.",
                offerPage = st.failures >= 3)
        }
        is Resolution.Live -> Described(again)
    }
}

fun clock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

fun size(bytes: Long): String =
    if (bytes >= 1_000_000_000) "%.1f GB".format(bytes / 1e9) else "%d MB".format(Math.round(bytes / 1e6))
