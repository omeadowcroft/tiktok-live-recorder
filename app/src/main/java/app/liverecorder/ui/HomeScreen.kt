package app.liverecorder.ui

import android.content.Intent
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.liverecorder.App
import app.liverecorder.core.LinkParser
import app.liverecorder.core.Phase
import app.liverecorder.recording.RecorderService
import app.liverecorder.recording.RecorderState
import app.liverecorder.recording.Recording
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun HomeScreen(
    link: String, onLink: (String) -> Unit, onRecord: () -> Unit, onStop: () -> Unit,
    onAccounts: () -> Unit, onOpen: (Recording) -> Unit, onShare: (Recording) -> Unit,
) {
    val app = LocalContext.current.applicationContext as App
    val state by RecorderService.state.collectAsStateWithLifecycle()
    val saver by app.saver.state.collectAsStateWithLifecycle()
    val accounts by app.accounts.state.collectAsStateWithLifecycle()
    var recordings by remember { mutableStateOf<List<Recording>?>(null) }
    var deleted by remember { mutableStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(saver.saved, deleted) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { recordings = withContext(Dispatchers.IO) { runCatching { app.recordings.list() }.getOrDefault(emptyList()) } }
    }
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf<Recording?>(null) }

    val controls: @Composable () -> Unit = {
        Header(accounts.active?.name, onAccounts)
        Controls(link, onLink, state, onRecord, onStop)
        if (saver.waiting > 0) Note("Saving recording\u2026")
        if (saver.failed) Note("A recording couldn't be saved yet. It's kept in the app and will be tried again. Freeing some space may help.")
        if (state.stoppedByFullDisk) Note("Recording stopped because the phone is almost full. What was recorded has been kept.")
    }
    val list: LazyListScope.() -> Unit = { recordingItems(recordings, onOpen, onShare) { asking = it } }

    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        if (maxWidth >= 720.dp) Row(Modifier.widthIn(max = 1100.dp).fillMaxSize().padding(horizontal = 32.dp), horizontalArrangement = Arrangement.spacedBy(40.dp)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 24.dp)) { controls() }
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 24.dp), content = list)
        } else LazyColumn(Modifier.widthIn(max = 560.dp).fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp)) {
            item { Column { controls() } }
            item { Spacer(Modifier.size(28.dp)) }
            list()
        }
    }

    asking?.let { r ->
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text("Delete recording?") },
            text = { Text("${r.name} will be removed from this phone.") },
            confirmButton = { TextButton({ asking = null; scope.launch { withContext(Dispatchers.IO) { app.recordings.delete(r) }; deleted++ } }) { Text("Delete") } },
            dismissButton = { TextButton({ asking = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Header(account: String?, onAccounts: () -> Unit) = Row(Modifier.fillMaxWidth().padding(bottom = 20.dp), verticalAlignment = Alignment.CenterVertically) {
    Text("Live Recorder", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    TextButton(onAccounts, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
        Text(account?.let { "@$it" } ?: "Accounts", Modifier.widthIn(max = 160.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Controls(link: String, onLink: (String) -> Unit, state: RecorderState, onRecord: () -> Unit, onStop: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val focus = LocalFocusManager.current
    val active = state.target != null
    val valid = LinkParser.parse(link) != null
    if (active) Status(state)
    else OutlinedTextField(
        value = link, onValueChange = onLink, modifier = Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("TikTok link or @username") },
        isError = link.isNotBlank() && !valid,
        supportingText = if (link.isNotBlank() && !valid) ({ Text("That doesn't look like a TikTok account") }) else null,
        trailingIcon = {
            if (link.isEmpty()) TextButton({ clipboard.getText()?.text?.let { onLink(it.trim()) } }) { Text("Paste") }
            else TextButton({ onLink("") }) { Text("Clear") }
        },
        shape = MaterialTheme.shapes.medium,
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { if (valid) { focus.clearFocus(); onRecord() } }),
    )
    Spacer(Modifier.size(16.dp))
    Button(
        onClick = { focus.clearFocus(); if (active) onStop() else onRecord() },
        enabled = active || valid,
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        shape = MaterialTheme.shapes.medium,
        colors = if (active) ButtonDefaults.buttonColors(MaterialTheme.colorScheme.secondary, MaterialTheme.colorScheme.onSecondary) else ButtonDefaults.buttonColors(),
    ) { Text(if (active) "STOP RECORDING" else "RECORD LIVE", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun Status(state: RecorderState) {
    val context = LocalContext.current
    val s = state.status
    val text = describe(state)
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(s.nextTryAt) { while (s.nextTryAt != null) { now = System.currentTimeMillis(); delay(1000) } }
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceVariant).padding(20.dp)) {
        Text(state.user?.let { "@$it" } ?: state.target.orEmpty(), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(Modifier.padding(top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
            if (s.phase == Phase.RECORDING) { Box(Modifier.size(10.dp).background(MaterialTheme.colorScheme.primary, CircleShape)); Spacer(Modifier.width(8.dp)) }
            Text(text.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        }
        if (s.recordedMs > 0 && s.phase != Phase.WAITING) {
            Text(clock(s.recordedMs), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"))
            val drops = when (s.reconnects) { 0 -> ""; 1 -> ", reconnected once"; else -> ", reconnected ${s.reconnects} times" }
            Text(size(s.bytes) + drops, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        text.detail?.let { Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        s.nextTryAt?.let {
            val wait = ((it - now + 999) / 1000).coerceAtLeast(0)
            Text(if (wait == 0L) "Checking now" else "Next check in ${wait}s", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (text.offerPage && state.user != null) TextButton({
            context.startActivity(Intent(context, BrowserActivity::class.java).putExtra(BrowserActivity.USER, state.user))
        }, contentPadding = PaddingValues(0.dp)) { Text("Open TikTok page") }
    }
}

@Composable
private fun Note(text: String) = Text(text, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

private fun LazyListScope.recordingItems(all: List<Recording>?, onOpen: (Recording) -> Unit, onShare: (Recording) -> Unit, onDelete: (Recording) -> Unit) {
    item { Text("Recordings", Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
    if (all == null) return
    if (all.isEmpty()) item {
        Text("Finished recordings appear here and in your gallery, in Movies/Live Recorder.", Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    items(all, key = { it.uri.toString() }) { r ->
        var menu by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().clickable { onOpen(r) }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(r.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${clock(r.lengthMs)}, ${size(r.bytes)}, ${DateUtils.getRelativeTimeSpanString(r.addedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)}",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box {
                TextButton({ menu = true }, Modifier.semantics { contentDescription = "More for ${r.name}" }) { Text("More") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Play") }, { menu = false; onOpen(r) })
                    DropdownMenuItem({ Text("Share") }, { menu = false; onShare(r) })
                    DropdownMenuItem({ Text("Delete") }, { menu = false; onDelete(r) })
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}
