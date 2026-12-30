package app.liverecorder.ui

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.liverecorder.App
import app.liverecorder.recording.RecorderService
import kotlinx.coroutines.launch

@Composable
fun AccountsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = (context.applicationContext as App).accounts
    val state by store.state.collectAsStateWithLifecycle()
    val recorder by RecorderService.state.collectAsStateWithLifecycle()
    val busy = recorder.target != null
    val scope = rememberCoroutineScope()
    val logIn = { context.startActivity(Intent(context, BrowserActivity::class.java)) }

    Box(Modifier.fillMaxSize().safeDrawingPadding(), Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("Accounts", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                TextButton(onBack) { Text("Done", color = MaterialTheme.colorScheme.onSurface) }
            }
            Text(
                if (busy) "Stop recording to change accounts."
                else "Most lives record without an account. Log in only if a live is restricted.",
                Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Choice("No account", null, state.active == null, !busy, { scope.launch { store.use(null) } })
            state.accounts.forEach { a ->
                Choice("@${a.name}", if (a.working) null else "Logged out", state.active == a, !busy,
                    { if (a.working) scope.launch { store.use(a.name) } else logIn() },
                    listOfNotNull(
                        if (a.working) "Log out" to { scope.launch { store.logOut(a.name) }; Unit } else "Log in" to logIn,
                        "Forget" to { scope.launch { store.forget(a.name) }; Unit },
                    ))
            }
            OutlinedButton(logIn, Modifier.padding(top = 20.dp).fillMaxWidth().heightIn(min = 52.dp), enabled = !busy, shape = MaterialTheme.shapes.medium) {
                Text("Add account", color = if (busy) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            }
            Text("You log in on TikTok's own page. The app keeps the login encrypted on this device and never sees your password.",
                Modifier.padding(top = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Choice(name: String, note: String?, chosen: Boolean, enabled: Boolean, onChoose: () -> Unit, menu: List<Pair<String, () -> Unit>> = emptyList()) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable(enabled, onClick = onChoose).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(chosen, null, Modifier.padding(end = 12.dp), enabled)
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (menu.isNotEmpty()) Box {
            TextButton({ open = true }, Modifier.semantics { contentDescription = "More for $name" }, enabled) { Text("More") }
            DropdownMenu(open, { open = false }) { menu.forEach { (label, action) -> DropdownMenuItem({ Text(label) }, { open = false; action() }) } }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}
