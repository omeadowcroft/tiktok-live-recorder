package app.liverecorder.recording

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import app.liverecorder.App
import app.liverecorder.R
import app.liverecorder.core.HttpStreamOpener
import app.liverecorder.core.LinkParser
import app.liverecorder.core.Phase
import app.liverecorder.core.RecorderEngine
import app.liverecorder.core.RecorderStatus
import app.liverecorder.core.StorageException
import app.liverecorder.core.Target
import app.liverecorder.tiktok.PageResolver
import app.liverecorder.tiktok.ShortLinks
import app.liverecorder.ui.MainActivity
import app.liverecorder.ui.describe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** What the screen shows. [target] is null when nothing is being recorded. */
data class RecorderState(
    val target: String? = null,
    val user: String? = null,
    val status: RecorderStatus = RecorderStatus(),
    val badShortLink: Boolean = false,
    val stoppedByFullDisk: Boolean = false,
)

/** Keeps the recording alive with the screen off and the app closed. */
class RecorderService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as App
    private var job: Job? = null
    private var stopping: Job? = null // the previous recording, until its last file is closed
    private var engine: RecorderEngine? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var network: Network? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) {
            val changed = network != null && network != n
            network = n
            if (changed) engine?.networkChanged()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(ALERTS, "Problems", NotificationManager.IMPORTANCE_DEFAULT))
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networkCallback)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // After Android kills the app for memory it restarts this service with no intent.
        val target = when (intent?.action) {
            STOP -> null
            START -> intent.getStringExtra(TARGET)?.also { prefs(this).edit { putString(TARGET, it) } }
            else -> prefs(this).getString(TARGET, null)
        }
        try {
            showForeground(notification(_state.value.takeIf { it.target != null } ?: RecorderState(target = target)))
        } catch (_: IllegalStateException) { // not allowed from the background right now
            stopSelf(); return START_NOT_STICKY
        }
        when {
            intent?.action == STOP -> { prefs(this).edit { remove(TARGET) }; finish() }
            job != null -> Unit
            target != null -> begin(target)
            else -> finish(recover = true)
        }
        return if (target != null) START_STICKY else START_NOT_STICKY
    }

    private fun begin(target: String) {
        lock()
        job = scope.launch {
            stopping?.join()
            app.saver.recover()
            app.accounts.restore()
            _state.value = RecorderState(target)
            var fullDisk = false
            try {
                val user = findUser(target)
                val e = RecorderEngine(PageResolver(this@RecorderService, app.accounts), HttpStreamOpener(), app.sessions,
                    { filesDir.usableSpace }, app.saver::save)
                engine = e
                val mirror = launch { e.status.collect { _state.value = RecorderState(target, user, it) } }
                val notifier = launch {
                    e.status.distinctUntilChangedBy { Triple(it.phase, it.problem, it.reconnects) }.collect {
                        showForeground(notification(RecorderState(target, user, it)))
                    }
                }
                try { e.run(user) } finally { mirror.cancel(); notifier.cancel() }
            } catch (_: StorageException) {
                fullDisk = true
            } finally {
                engine = null
                _state.value = RecorderState(stoppedByFullDisk = fullDisk)
            }
            if (fullDisk) {
                prefs(this@RecorderService).edit { remove(TARGET) }
                getSystemService(NotificationManager::class.java).notify(ALERT_ID, base(ALERTS)
                    .setContentTitle("Recording stopped").setContentText("The phone is almost full. What was recorded has been kept.").setAutoCancel(true).build())
                job = null
                finish()
            }
        }
    }

    private suspend fun findUser(target: String): String {
        when (val t = LinkParser.parse(target)) {
            is Target.User -> return t.name
            is Target.ShortLink -> while (scope.isActive) {
                ShortLinks.follow(t.url)?.let { return it }
                _state.value = RecorderState(target, badShortLink = true)
                delay(10_000)
            }
            null -> Unit
        }
        return target
    }

    /** Stops recording if needed, waits for files to be written, then goes away. */
    private fun finish(recover: Boolean = false) {
        val running = job ?: stopping
        stopping = running
        job = null
        scope.launch {
            running?.cancel(); running?.join()
            if (recover) app.saver.recover()
            if (job == null) unlock()
            if (job == null && app.saver.state.value.waiting > 0) {
                showForeground(base(CHANNEL).setContentTitle("Saving recording").setProgress(0, 0, true).setOngoing(true).build())
                app.saver.awaitIdle()
            }
            if (job == null) { // the user may have started another in the meantime
                ServiceCompat.stopForeground(this@RecorderService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    override fun onDestroy() {
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback)
        scope.cancel()
        unlock()
        _state.value = RecorderState(stoppedByFullDisk = _state.value.stoppedByFullDisk)
        super.onDestroy()
    }

    @SuppressLint("WakelockTimeout") // a live can last all day; released in finish() and onDestroy()
    private fun lock() {
        if (wakeLock == null) wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LiveRecorder:recording").apply { setReferenceCounted(false); acquire() }
        @Suppress("DEPRECATION")
        if (wifiLock == null) wifiLock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "LiveRecorder:recording").apply { setReferenceCounted(false); acquire() }
    }

    private fun unlock() {
        wakeLock?.release(); wakeLock = null
        wifiLock?.release(); wifiLock = null
    }

    private fun showForeground(n: Notification) = ServiceCompat.startForeground(this, NOTIFICATION_ID, n,
        // "Special use" has no time limit; Android 15 ends "data sync" after six hours.
        if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

    private fun base(channel: String) = NotificationCompat.Builder(this, channel)
        .setSmallIcon(R.drawable.ic_notification)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))

    private fun notification(s: RecorderState): Notification {
        val text = describe(s)
        val recording = s.status.phase == Phase.RECORDING
        return base(CHANNEL)
            .setContentTitle(s.user?.let { "@$it" } ?: "Live Recorder")
            .setContentText(text.title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(recording)
            .setUsesChronometer(recording)
            .setWhen(System.currentTimeMillis() - s.status.recordedMs)
            .addAction(0, "Stop", PendingIntent.getService(this, 1, Intent(this, RecorderService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE))
            .build()
    }

    companion object {
        private const val CHANNEL = "recording"
        private const val ALERTS = "alerts"
        private const val NOTIFICATION_ID = 1
        private const val ALERT_ID = 2
        private const val START = "start"
        private const val STOP = "stop"
        private const val RESUME = "resume"
        private const val TARGET = "target"

        private val _state = MutableStateFlow(RecorderState())
        val state: StateFlow<RecorderState> = _state

        private fun prefs(c: Context) = c.getSharedPreferences("recorder", Context.MODE_PRIVATE)

        fun start(c: Context, target: String) =
            ContextCompat.startForegroundService(c, Intent(c, RecorderService::class.java).setAction(START).putExtra(TARGET, target))

        fun stop(c: Context) = ContextCompat.startForegroundService(c, Intent(c, RecorderService::class.java).setAction(STOP))

        /** Call when the app opens: carries on after a crash and rescues unfinished files. */
        fun resumeIfNeeded(c: Context) {
            if (_state.value.target != null) return
            if (prefs(c).contains(TARGET) || (c.applicationContext as App).saver.run { state.value.waiting == 0 && hasLeftovers() })
                ContextCompat.startForegroundService(c, Intent(c, RecorderService::class.java).setAction(RESUME))
        }
    }
}
