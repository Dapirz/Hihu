package app.hihu.state

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Where the last check asked for, or the one running, stands. */
enum class UpdateCheck { Idle, Checking, Done, Failed }

/**
 * Whether a newer Hihu is out on GitHub, since an app installed from a release is not updated by
 * itself. It only tells: downloading and installing are left to the user in a browser. [installed]
 * is this build's version name.
 */
class Updates(val installed: String, private val preferences: Preferences, private val scope: CoroutineScope) {
    private var job: Job? = null

    /** When the last check failed, on the clock that only runs forward; null after one that worked. */
    private var failedAt: Long? = null

    private val _available = MutableStateFlow(preferences.newestVersion?.takeIf(::isNewer))

    /** The newer version, like "1.32.0", or null when the installed one is as new as any known. */
    val available: StateFlow<String?> = _available.asStateFlow()

    private val dismissed = MutableStateFlow(preferences.dismissedVersion)

    /** [available] as Home tells of it: null once closed for that version, or with the setting off. */
    val notice: StateFlow<String?> = combine(_available, dismissed, preferences.checkUpdates) { newest, closed, on -> noticeOf(newest, closed, on) }
        .stateIn(scope, SharingStarted.Eagerly, noticeOf(_available.value, dismissed.value, preferences.checkUpdates.value))

    private val _status = MutableStateFlow(UpdateCheck.Idle)

    /** How [checkNow] went; with [UpdateCheck.Done], [available] holds the answer. */
    val status: StateFlow<UpdateCheck> = _status.asStateFlow()

    /**
     * The check made by itself, to call whenever Hihu comes on screen. It asks at most once a day,
     * not again within an hour of a failure, and never with the setting off. It fails silently.
     */
    fun check() {
        if (!preferences.checkUpdates.value || job?.isActive == true) return
        // A time in the future means the clock was set back, which must not hold the check off.
        if (System.currentTimeMillis() - preferences.updatesCheckedAt in 0 until DAY_MS) return
        failedAt?.let { if (SystemClock.elapsedRealtime() - it < RETRY_MS) return }
        job = scope.launch { ask() }
    }

    /** Asks GitHub right away, as the user wants it, and tells how it went in [status]. */
    fun checkNow() {
        job?.cancel()
        _status.value = UpdateCheck.Checking
        job = scope.launch {
            _status.value = when (ask()) {
                true -> UpdateCheck.Done
                false -> UpdateCheck.Failed
            }
        }
    }

    /** Closes the notice for the version it tells of; a later version shows one again. */
    fun dismiss() {
        val version = _available.value ?: return
        preferences.dismissedVersion = version
        dismissed.value = version
    }

    /** The page of [version]'s release, built here so that no link from the answer is ever opened. */
    fun pageOf(version: String): String = "$PAGE$version"

    /** One request for the latest release, keeping what it says. False when it could not be had. */
    private suspend fun ask(): Boolean {
        val newest = try {
            withContext(Dispatchers.IO) { latest() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Only the kind of failure: its message can hold the address.
            Log.w(TAG, "updates: cannot check (${e.javaClass.simpleName})")
            failedAt = SystemClock.elapsedRealtime()
            return false
        }
        failedAt = null
        // A check by hand that failed earlier is made good by this one.
        if (_status.value == UpdateCheck.Failed) _status.value = UpdateCheck.Idle
        preferences.updatesCheckedAt = System.currentTimeMillis()
        preferences.newestVersion = newest
        _available.value = newest.takeIf(::isNewer)
        return true
    }

    /** The version of the latest release on GitHub; throws when there is no answer that can be used. */
    private fun latest(): String {
        val connection = URL(LATEST).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            // A redirect could lead to another host, so none is followed.
            connection.instanceFollowRedirects = false
            // Nothing about the user, the phone or the installed version.
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "Hihu")
            val code = connection.responseCode
            check(code == HttpURLConnection.HTTP_OK) { "HTTP $code" }
            val body = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(BUFFER_BYTES)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    check(body.size() + read <= MAX_BYTES) { "the answer is too large" }
                    body.write(buffer, 0, read)
                }
            }
            val release = JSONObject(body.toString("UTF-8"))
            check(!release.optBoolean("draft") && !release.optBoolean("prerelease")) { "not a full release" }
            val tag = TAG_NAME.matchEntire(release.optString("tag_name"))
            return checkNotNull(tag) { "an unexpected tag" }.groupValues[1]
        } finally {
            connection.disconnect()
        }
    }

    /** Whether [version] is later than the installed one, number by number. */
    private fun isNewer(version: String): Boolean {
        val theirs = numbers(version) ?: return false
        // A debug build's version ends in "-debug".
        val ours = numbers(installed.substringBefore('-')) ?: return false
        for (i in theirs.indices) {
            if (theirs[i] != ours[i]) return theirs[i] > ours[i]
        }
        return false
    }

    /** The three numbers of a version like "1.32.0", or null when it is not one. */
    private fun numbers(version: String): List<Int>? =
        VERSION.matchEntire(version)?.destructured?.toList()?.map(String::toInt)

    private fun noticeOf(available: String?, dismissed: String?, on: Boolean): String? =
        available?.takeIf { on && it != dismissed }

    private companion object {
        const val TAG = "Hihu"
        const val LATEST = "https://api.github.com/repos/Dapirz/Hihu/releases/latest"
        const val PAGE = "https://github.com/Dapirz/Hihu/releases/tag/v"
        const val TIMEOUT_MS = 10_000
        const val MAX_BYTES = 1024 * 1024
        const val BUFFER_BYTES = 8 * 1024
        const val DAY_MS = 24 * 60 * 60 * 1000L
        const val RETRY_MS = 60 * 60 * 1000L

        // [0-9], as Android's \d takes the digits of every script.
        val VERSION = Regex("""([0-9]{1,4})\.([0-9]{1,4})\.([0-9]{1,4})""")
        val TAG_NAME = Regex("""v([0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,4})""")
    }
}
