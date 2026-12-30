package app.liverecorder.core

/** Waits that grow after each failure and start again from the shortest after [reset]. */
class Backoff(private vararg val stepsMs: Long) {
    private var i = 0
    fun next(): Long = stepsMs[minOf(i, stepsMs.lastIndex)].also { if (i < stepsMs.lastIndex) i++ }
    fun reset() { i = 0 }
}
