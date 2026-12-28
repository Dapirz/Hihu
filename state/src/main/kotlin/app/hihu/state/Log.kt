package app.hihu.state

/**
 * Hihu's log: every line goes to Android's own and, once [kept] is set, into the two days kept on
 * the phone for a bug report. Since it lasts, a line never names a title, artist, id or search.
 */
object Log {
    /** Where lines are kept besides Android's log; set by the application as it starts. */
    @Volatile
    var kept: DayLog? = null

    fun i(tag: String, message: String, error: Throwable? = null) {
        android.util.Log.i(tag, message, error)
        kept?.add('I', message, error)
    }

    fun w(tag: String, message: String, error: Throwable? = null) {
        android.util.Log.w(tag, message, error)
        kept?.add('W', message, error)
    }

    fun e(tag: String, message: String, error: Throwable? = null) {
        android.util.Log.e(tag, message, error)
        kept?.add('E', message, error)
    }
}
