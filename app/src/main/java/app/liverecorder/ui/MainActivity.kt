package app.liverecorder.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import app.liverecorder.core.LinkParser
import app.liverecorder.recording.RecorderService
import app.liverecorder.recording.Recording

class MainActivity : ComponentActivity() {
    private var link by mutableStateOf("")
    private var accounts by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        accounts = savedInstanceState?.getBoolean("accounts") ?: false
        link = savedInstanceState?.getString("link") ?: prefs().getString("link", "").orEmpty()
        if (savedInstanceState == null) takeShared(intent)
        setContent {
            AppTheme {
                Surface {
                    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { begin() }
                    if (accounts) {
                        BackHandler { accounts = false }
                        AccountsScreen(onBack = { accounts = false })
                    } else HomeScreen(
                        link = link,
                        onLink = { link = it },
                        onRecord = {
                            // Recording works without this; it only decides if the notification is visible.
                            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                                askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                            else begin()
                        },
                        onStop = { RecorderService.stop(this) },
                        onAccounts = { accounts = true },
                        onOpen = ::open,
                        onShare = ::share,
                    )
                }
            }
        }
    }

    override fun onStart() { super.onStart(); runCatching { RecorderService.resumeIfNeeded(this) } }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); takeShared(intent) }

    override fun onSaveInstanceState(outState: Bundle) { outState.putString("link", link); outState.putBoolean("accounts", accounts); super.onSaveInstanceState(outState) }

    private fun takeShared(i: Intent) { if (i.action == Intent.ACTION_SEND) i.getStringExtra(Intent.EXTRA_TEXT)?.let { link = it.trim(); accounts = false } }

    private fun prefs() = getSharedPreferences("ui", Context.MODE_PRIVATE)

    private fun begin() {
        if (LinkParser.parse(link) == null) return
        prefs().edit { putString("link", link) }
        RecorderService.start(this, link)
        askToRunFreely()
    }

    /** Some phones cut off background apps to save battery, so ask once to be left alone. */
    @SuppressLint("BatteryLife")
    private fun askToRunFreely() {
        if (getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName) || prefs().getBoolean("askedBattery", false)) return
        prefs().edit { putBoolean("askedBattery", true) }
        runCatching { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
    }

    private fun open(r: Recording) = view(Intent(Intent.ACTION_VIEW).setDataAndType(r.uri, "video/mp4"))

    private fun share(r: Recording) = view(Intent.createChooser(
        Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, r.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))

    private fun view(i: Intent) {
        try { startActivity(i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
        catch (_: Exception) { Toast.makeText(this, "No app can open this video", Toast.LENGTH_SHORT).show() }
    }
}
