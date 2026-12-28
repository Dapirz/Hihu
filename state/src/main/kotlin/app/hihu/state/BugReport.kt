package app.hihu.state

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A text to attach to a bug report: Hihu's version, the phone's Android and model, why Android
 * ended Hihu lately (Android 11 and up), Hihu's own lines of today and yesterday from [days], the
 * [troubles] noted when songs would not load, and the rest of this run's system log. It stays
 * within 60,000 characters, since messaging apps cut longer text off at its end, where the newest
 * lines are; each part lets its oldest lines go. Web addresses and paths on the phone are taken
 * out, since stream URLs carry the phone's IP address. Nothing leaves the phone unless the user
 * shares it.
 */
class BugReport(
    private val version: String,
    private val context: Context,
    private val days: DayLog,
    private val troubles: TroubleLog,
    private val scope: CoroutineScope,
) {
    private var job: Job? = null

    /** Reads the logs off the main thread and hands the finished text to [ready] on the main thread. */
    fun build(ready: (String) -> Unit) {
        job?.cancel()
        job = scope.launch {
            val kept = newestDays(days.read(), DAYS_CHARS)
            val failures = newest(troubles.read(), PART_CHARS)
            val (exits, system) = withContext(Dispatchers.IO) { newest(exits(), EXITS_CHARS) to newest(systemLog(), PART_CHARS) }
            val parts = listOf(
                EXITS_HEADING to exits,
                DAYS_HEADING to kept,
                FAILURES_HEADING to failures,
                SYSTEM_HEADING to system,
            )
            ready(header() + parts.filter { it.second.isNotBlank() }.joinToString("") { "\n\n${it.first}\n${it.second}" })
        }
    }

    private fun header(): String =
        "Hihu $version · Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}"

    /** The end of [text], from a line's start, in at most [most] characters. */
    private fun newest(text: String, most: Int): String = when (text.length <= most) {
        true -> text
        false -> text.takeLast(most).substringAfter('\n')
    }

    /** Like [newest], but the first line kept still has its day's heading above it. */
    private fun newestDays(text: String, most: Int): String {
        if (text.length <= most) return text
        val kept = newest(text, most - HEADING_CHARS)
        if (DAY.matches(kept.substringBefore('\n'))) return kept
        val day = text.dropLast(kept.length).lineSequence().lastOrNull(DAY::matches) ?: return kept
        return "$day\n$kept"
    }

    /** Why Android ended Hihu's last processes, oldest first; empty below Android 11 or when unknown. */
    private fun exits(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return ""
        return runCatching {
            val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(context.packageName, 0, EXITS)
                .reversed()
                .joinToString("\n") { describe(it, time) }
        }.getOrElse {
            Log.w(TAG, "report: cannot read why Hihu was closed", it)
            ""
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun describe(exit: ApplicationExitInfo, time: SimpleDateFormat): String {
        val why = when (exit.reason) {
            ApplicationExitInfo.REASON_EXIT_SELF -> "closed itself"
            ApplicationExitInfo.REASON_SIGNALED -> "killed by a signal"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
            ApplicationExitInfo.REASON_CRASH -> "crash"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
            ApplicationExitInfo.REASON_ANR -> "not responding"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "failed to start"
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "a permission changed"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "used too much"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "stopped by the user"
            ApplicationExitInfo.REASON_USER_STOPPED -> "the phone's user was stopped"
            ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "something it needs died"
            ApplicationExitInfo.REASON_OTHER -> "ended by the system"
            // Named only from Android 14 and 15 on.
            14 -> "failed while frozen"
            15 -> "its state was changed"
            16 -> "Hihu was updated"
            else -> "reason ${exit.reason}"
        }
        val description = exit.description?.let { ", " + scrubbed(it.replace('\n', ' ')).take(DESCRIPTION_CHARS) }.orEmpty()
        // Android does not always know how much memory was in use.
        val memory = when (exit.pss > 0) {
            true -> ", ${exit.pss / KB_PER_MB} MB"
            false -> ""
        }
        return "${time.format(Date(exit.timestamp))} $why, importance ${exit.importance}$memory$description"
    }

    /**
     * What else this process wrote to the log, Hihu's own lines left out since [days] has them; an
     * app may read its own lines without a permission.
     */
    private fun systemLog(): String = try {
        val command = arrayOf("logcat", "-d", "-v", "time", "--pid", Process.myPid().toString(), "$TAG:S", "*:V")
        val process = Runtime.getRuntime().exec(command)
        val lines = process.inputStream.bufferedReader().use { it.readLines() }
        // logcat -d ends on its own; the wait is bounded all the same.
        if (!process.waitFor(LOG_WAIT_S, TimeUnit.SECONDS)) process.destroy()
        lines.takeLast(MAX_LINES).joinToString("\n", transform = ::scrubbed)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "report: cannot read the log", e)
        ""
    }

    private companion object {
        const val TAG = "Hihu"
        const val MAX_LINES = 500
        const val LOG_WAIT_S = 5L
        const val EXITS = 10

        // Together with the header and headings, under 60,000.
        const val EXITS_CHARS = 3_000
        const val DAYS_CHARS = 38_000
        const val PART_CHARS = 9_000
        const val DESCRIPTION_CHARS = 200

        /** Room for a day's heading put back above a cut part. */
        const val HEADING_CHARS = 11
        const val KB_PER_MB = 1024
        val DAY = Regex("""\d{4}-\d{2}-\d{2}""")
        const val EXITS_HEADING = "--- Why Hihu was closed ---"
        const val DAYS_HEADING = "--- Today and yesterday ---"
        const val FAILURES_HEADING = "--- Songs that would not load ---"
        const val SYSTEM_HEADING = "--- This run's system log ---"
    }
}

/** [line] through [scrub], and without a path on the phone, which may hold a song's name. */
internal fun scrubbed(line: String): String = scrub(line).replace(PATH, "[file]")

/**
 * [line] without what could point at the user: addresses, hosts, files named by an address, and
 * the values of cookies or tokens, which another library could have written.
 */
internal fun scrub(line: String): String = line
    .replace(URL, "[url]")
    .replace(HEADER) { "${it.groupValues[1]}=[hidden]" }
    .replace(SECRET) { "${it.groupValues[1]}=[hidden]" }
    .replace(LIST_KEY, "Key [id]")
    .replace(HOST, "[host]")
    .replace(IPV4, "[ip]")
    .replace(IPV6, "[ip]")

/** A path on the phone: everything from it to the end. */
private val PATH = Regex("""/(?:storage|sdcard|data|mnt)/.*""")
private val URL = Regex("""(?:https?|file|content|hihu-yt)://\S+""")

/** Headers whose value has several parts, so all that follows on the line goes. */
private val HEADER = Regex("""(?i)\b((?:set-)?cookie|authorization)["']?\s*[=:].*""")
private val SECRET = Regex("""(?i)\b(sapisid|__Secure-[\w-]+|[a-z]*sid|token|key)\s*[=:]\s*\S+""")

/** The key Compose names when a list holds it twice, which can be a song's id. */
private val LIST_KEY = Regex("""Key "[^"]*"""")

/** A host name, but not the start of a class name such as java.io.File in a stack trace. */
private val HOST = Regex("""\b(?:[a-z0-9-]+\.)+(?:com|net|org|io|dev|be|app|tv|me|info|xyz|cloud)\b(?!\.[a-z])""", RegexOption.IGNORE_CASE)
private val IPV4 = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")
private val IPV6 = Regex("""\b[0-9a-fA-F]{1,4}(?::[0-9a-fA-F]{0,4}){3,7}\b""")
