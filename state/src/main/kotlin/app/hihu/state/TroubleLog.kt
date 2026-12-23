package app.hihu.state

import android.util.Log
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A short record of songs that would not load, kept in [file] so it outlives the process and the
 * phone's log, for [BugReport]. It holds the last [MAX_LINES] lines or [MAX_BYTES], whichever is
 * less. Writing and reading happen off the main thread and never throw. It is not backed up.
 */
class TroubleLog(private val file: File, private val scope: CoroutineScope) {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val thread = Dispatchers.IO.limitedParallelism(1)

    /**
     * Notes [line] under the time it is now, with addresses and files on the phone taken out, and
     * every part of [hide], like a song's id.
     */
    fun add(line: String, hide: List<String> = emptyList()) {
        val time = LocalDateTime.now().format(TIME)
        var text = line
        hide.filter { it.length >= HIDE_LENGTH }.forEach { text = text.replace(it, "[id]") }
        val entry = "$time " + scrub(text).replace(PATH, "[file]").replace('\n', ' ')
        scope.launch(thread) {
            runCatching { write(entry) }.onFailure { Log.w(TAG, "report: cannot keep a failure", it) }
        }
    }

    /** The lines kept, oldest first; empty when there are none or they cannot be read. */
    suspend fun read(): String = withContext(thread) {
        runCatching { lines().joinToString("\n") }.getOrDefault("")
    }

    private fun lines(): List<String> = when (file.exists()) {
        true -> file.readLines()
        false -> emptyList()
    }

    /** Adds [entry], letting the oldest go. Written beside the file first, so it is never left half. */
    private fun write(entry: String) {
        val kept = ArrayDeque((lines() + entry).takeLast(MAX_LINES))
        var bytes = kept.sumOf { it.toByteArray().size + 1 }
        while (bytes > MAX_BYTES && kept.size > 1) bytes -= kept.removeFirst().toByteArray().size + 1
        val next = File(file.path + ".new")
        next.writeText(kept.joinToString("\n", postfix = "\n"))
        check(next.renameTo(file)) { "cannot replace the record" }
    }

    private companion object {
        const val TAG = "Hihu"
        const val MAX_LINES = 200
        const val MAX_BYTES = 32 * 1024

        /** Shorter than this, a part to hide would take ordinary words with it. */
        const val HIDE_LENGTH = 6
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

        /** A path on the phone, which may hold a song's name: everything from it to the end. */
        val PATH = Regex("""/(?:storage|sdcard|data|mnt)/.*""")
    }
}
