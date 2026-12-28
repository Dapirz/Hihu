package app.hihu

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import app.hihu.state.DayLog
import androidx.media3.common.util.Log as Media3Log

/**
 * Has Media3's warnings and errors kept in [days] too. Every line still reaches Android's log as
 * Media3 writes it by itself.
 */
@OptIn(UnstableApi::class)
internal fun keepMediaLog(days: DayLog) {
    val usual = Media3Log.Logger.DEFAULT
    Media3Log.setLogger(object : Media3Log.Logger {
        override fun d(tag: String, message: String, throwable: Throwable?) = usual.d(tag, message, throwable)

        override fun i(tag: String, message: String, throwable: Throwable?) = usual.i(tag, message, throwable)

        override fun w(tag: String, message: String, throwable: Throwable?) {
            usual.w(tag, message, throwable)
            days.add('W', "$tag: $message", throwable)
        }

        override fun e(tag: String, message: String, throwable: Throwable?) {
            usual.e(tag, message, throwable)
            days.add('E', "$tag: $message", throwable)
        }
    })
}
