package app.liverecorder.recording

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore.MediaColumns
import android.provider.MediaStore.Video.Media
import app.liverecorder.core.Assembler
import app.liverecorder.core.Session
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Recording(val uri: Uri, val name: String, val lengthMs: Long, val bytes: Long, val addedAt: Long)

/** Finished recordings, kept in the phone's own video library under Movies/Live Recorder. */
class Recordings(private val context: Context) {
    private val library: Uri = Media.getContentUri("external_primary")

    /** Turns a session into MP4s. Each piece is only deleted once it is safely in the library. */
    fun publish(session: Session) {
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date(session.startedAt))
        val note = File(session.dir, "unfinished")
        // An earlier attempt that was interrupted left a half-written copy behind.
        if (note.exists()) { runCatching { context.contentResolver.delete(Uri.parse(note.readText()), null, null) }; note.delete() }
        val count = File(session.dir, "count")
        var number = if (count.exists()) count.readText().toInt() else 0
        for (group in Assembler.withoutScraps(Assembler.plan(session.segments()))) {
            number++
            val part = if (session.part > 1) "_part${session.part}" else ""
            val piece = if (number > 1) "_$number" else ""
            save("${session.user}_$stamp$part$piece.mp4", session.startedAt, group, note)
            count.writeText(number.toString())
            group.forEach { it.delete() }
        }
        session.delete()
    }

    private fun save(name: String, startedAt: Long, group: List<File>, note: File) {
        val resolver = context.contentResolver
        val uri = resolver.insert(library, ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, name)
            put(MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaColumns.RELATIVE_PATH, FOLDER)
            put(MediaColumns.DATE_TAKEN, startedAt)
            put(MediaColumns.IS_PENDING, 1)
        }) ?: throw IOException("The video library did not accept the file")
        try {
            note.writeText(uri.toString())
            val length = resolver.openFileDescriptor(uri, "rw")!!.use { fd ->
                FileOutputStream(fd.fileDescriptor).use { out -> Assembler.write(group, out.channel).also { out.fd.sync() } }
            }
            resolver.update(uri, ContentValues().apply {
                put(MediaColumns.IS_PENDING, 0); put(MediaColumns.DURATION, length)
            }, null, null)
            note.delete()
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    fun list(): List<Recording> {
        val columns = arrayOf(MediaColumns._ID, MediaColumns.DISPLAY_NAME, MediaColumns.DURATION, MediaColumns.SIZE, MediaColumns.DATE_ADDED)
        val found = mutableListOf<Recording>()
        context.contentResolver.query(library, columns, "${MediaColumns.RELATIVE_PATH} = ? AND ${MediaColumns.IS_PENDING} = 0",
            arrayOf("$FOLDER/"), "${MediaColumns.DATE_ADDED} DESC, ${MediaColumns._ID} DESC")?.use { c ->
            while (c.moveToNext()) found += Recording(ContentUris.withAppendedId(library, c.getLong(0)),
                c.getString(1).orEmpty().removeSuffix(".mp4"), c.getLong(2), c.getLong(3), c.getLong(4) * 1000)
        }
        return found
    }

    fun delete(r: Recording) { runCatching { context.contentResolver.delete(r.uri, null, null) } }

    companion object { val FOLDER = "${Environment.DIRECTORY_MOVIES}/Live Recorder" }
}
