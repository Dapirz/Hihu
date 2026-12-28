package app.hihu.state

import android.util.Log
import java.io.File
import java.net.UnknownHostException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Hihu's own log lines of today and yesterday, one file a day in [dir], which holds nothing else:
 * any other file in it is deleted. Addresses and paths on the phone are taken out. A day keeps its
 * newest lines, up to [MAX_BYTES]. Writing and reading happen off the main thread, except
 * [crash], and never throw. It is not backed up. Use it through [Log].
 */
class DayLog(private val dir: File) {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val thread = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + thread)
    private val lock = Any()

    /** The day the files were last cleared of older ones; null until the first write of this run. */
    private var swept: LocalDate? = null

    /** Keeps a line under the time it is now; [level] is I, W or E. */
    fun add(level: Char, message: String, error: Throwable? = null) {
        val at = LocalDateTime.now()
        scope.launch { keep(at, level, message, error, FRAMES) }
    }

    /**
     * Notes an uncaught exception, written before it returns, so it is on disk before the process
     * dies. The lines still waiting go first, as they tell what led to it.
     */
    fun crash(thread: Thread, throwable: Throwable) {
        // Bounded, as the thread that writes them may be the one that crashed.
        runCatching { runBlocking { withTimeoutOrNull(FLUSH_MS) { scope.launch { }.join() } } }
        keep(LocalDateTime.now(), 'E', "app: crashed on thread ${thread.name}", throwable, CRASH_FRAMES)
    }

    /** Both days, oldest first, each under a line with its date; empty when there are none. */
    suspend fun read(): String = withContext(thread) {
        synchronized(lock) {
            val today = LocalDate.now()
            listOf(today.minusDays(1), today).mapNotNull { day ->
                val text = runCatching { file(day).takeIf { it.exists() }?.readText()?.trimEnd() }.getOrNull()
                text?.takeIf { it.isNotEmpty() }?.let { "$day\n$it" }
            }.joinToString("\n")
        }
    }

    private fun file(day: LocalDate) = File(dir, "hihu-$day.log")

    /** Writes one entry. A failure goes to Android's log only, not through [Log], which leads back here. */
    private fun keep(at: LocalDateTime, level: Char, message: String, error: Throwable?, frames: Int) {
        runCatching {
            val lines = message.lines() + error?.let { trace(it, frames) }.orEmpty()
            val entry = lines.joinToString("\n", prefix = "${at.format(TIME)} $level ", postfix = "\n") {
                scrubbed(it.take(MAX_LINE))
            }
            synchronized(lock) {
                dir.mkdirs()
                sweep()
                val file = file(at.toLocalDate())
                file.appendText(entry)
                if (file.length() > MAX_BYTES) halve(file)
            }
        }.onFailure { Log.w(TAG, "report: cannot keep a log line", it) }
    }

    /**
     * [error] and what caused it, each with its first [frames] calls, so a long trace never hides
     * the cause. Being offline is told by its name alone, as it comes often and explains itself.
     */
    private fun trace(error: Throwable, frames: Int): List<String> {
        val causes = generateSequence(error) { it.cause }.take(CAUSES).toList()
        causes.firstOrNull { it is UnknownHostException }?.let { return listOf(it.javaClass.name) }
        return causes.flatMapIndexed { depth, cause ->
            val lead = when (depth == 0) {
                true -> ""
                false -> "Caused by: "
            }
            "$lead$cause".lines() + cause.stackTrace.take(frames).map { "\tat $it" }
        }
    }

    /** Deletes all but today's and yesterday's files, once a run and again when the day changes. */
    private fun sweep() {
        val today = LocalDate.now()
        if (swept == today) return
        val wanted = setOf(file(today).name, file(today.minusDays(1)).name)
        dir.listFiles()?.filterNot { it.name in wanted }?.forEach { it.delete() }
        swept = today
    }

    /** Keeps the newest half of [file], from a line's start. Written beside it first, so it is never left half. */
    private fun halve(file: File) {
        val bytes = file.readBytes()
        var start = (bytes.size - MAX_BYTES / 2).coerceAtLeast(0)
        while (start < bytes.size && start > 0 && bytes[start - 1] != '\n'.code.toByte()) start++
        val next = File(file.path + ".new")
        next.writeBytes(bytes.copyOfRange(start, bytes.size))
        check(next.renameTo(file)) { "cannot replace the log" }
    }

    private companion object {
        const val TAG = "Hihu"
        const val MAX_BYTES = 128 * 1024
        const val MAX_LINE = 2000

        /** How many calls are kept of an error, and of a crash, for each of its first [CAUSES] causes. */
        const val FRAMES = 8
        const val CRASH_FRAMES = 25
        const val CAUSES = 4

        /** How long a crash waits for the lines before it. */
        const val FLUSH_MS = 500L
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.US)
    }
}
