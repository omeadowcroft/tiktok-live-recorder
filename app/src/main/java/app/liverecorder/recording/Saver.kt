package app.liverecorder.recording

import app.liverecorder.core.Session
import app.liverecorder.core.SessionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SaverState(val waiting: Int = 0, val saved: Int = 0, val failed: Boolean = false)

/** Finishes recordings one at a time in the background. */
class Saver(private val sessions: SessionStore, private val recordings: Recordings) {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val taken = HashSet<String>()
    private val _state = MutableStateFlow(SaverState())
    val state: StateFlow<SaverState> = _state

    fun save(session: Session) {
        synchronized(taken) { if (!taken.add(session.dir.name)) return }
        _state.update { it.copy(waiting = it.waiting + 1) }
        scope.launch {
            val ok = try { recordings.publish(session); true } catch (_: Exception) { false }
            // A failed one stays on disk and is tried again next time.
            if (!ok) synchronized(taken) { taken.remove(session.dir.name) }
            _state.update { SaverState(it.waiting - 1, if (ok) it.saved + 1 else it.saved, !ok) }
        }
    }

    fun hasLeftovers(): Boolean = sessions.all().any { it.dir.name !in synchronized(taken) { taken.toSet() } }

    /** Picks up footage left by a crash. Only call this while nothing is being recorded. */
    fun recover() = sessions.all().forEach(::save)

    suspend fun awaitIdle() { state.first { it.waiting == 0 } }
}
