package app.liverecorder

import android.app.Application
import app.liverecorder.core.SessionStore
import app.liverecorder.recording.Recordings
import app.liverecorder.recording.Saver
import app.liverecorder.tiktok.Accounts
import java.io.File

class App : Application() {
    val sessions by lazy { SessionStore(File(filesDir, "sessions")) }
    val recordings by lazy { Recordings(this) }
    val saver by lazy { Saver(sessions, recordings) }
    val accounts by lazy { Accounts(this) }
}
