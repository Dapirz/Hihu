package app.hihu

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import app.hihu.state.NowPlaying
import app.hihu.state.Playback
import app.hihu.state.toSong
import app.hihu.ui.Icons
import app.hihu.views.shared.coverBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The home screen widget. The system asks it to draw when it is placed, after a boot and after an
 * update of Hihu; in between, [PlayerWidgetUpdater] redraws it as playback changes.
 */
class PlayerWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) = redraw(context)

    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        // Android 12 and later pick the layout for the size themselves; before, it is picked here.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) redraw(context)
    }

    private fun redraw(context: Context) {
        val app = context.applicationContext as HihuApplication
        hold(app) { PlayerWidgetUpdater.redrawAndWait(app) }
    }
}

/** What the widget's buttons send. It is not exported, so no other app can press them. */
class PlayerWidgetButtons : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as HihuApplication
        val playback = app.state.playback
        val before = playback.state.value
        // Called here and now: Android lets the music service start only just after the tap.
        when (intent.action) {
            ACTION_TOGGLE -> playback.toggle()
            ACTION_NEXT -> playback.next()
            ACTION_PREVIOUS -> playback.previous()
            else -> return
        }
        // Playing already, the service is in the foreground and has the tap.
        if (before.showsPause) return
        // Otherwise the process is held until the tap has taken: the player may still be connecting.
        val toggled = intent.action == ACTION_TOGGLE
        hold(app) {
            playback.state.first { it.song != null && (!toggled || it.showsPause) }
            delay(SETTLE_MS)
        }
    }
}

/**
 * Keeps this broadcast, and with it the process, open while [work] runs, for [HOLD_MS] at most.
 * Call from `onReceive` only.
 */
private fun BroadcastReceiver.hold(app: HihuApplication, work: suspend () -> Unit) {
    val pending = goAsync()
    app.scope.launch {
        try {
            withTimeoutOrNull(HOLD_MS) { work() }
        } finally {
            pending.finish()
        }
    }
}

/**
 * Draws every placed widget. Main thread only, and one drawing at a time: a newer one cancels the
 * older, so a cover that arrives late never lands on another song.
 */
internal object PlayerWidgetUpdater {
    private var drawing: Job? = null

    /** What the widgets were last given. */
    private var drawn: Shown? = null

    /** The last cover drawn, by its URI, so a pause or a play does not read it again. */
    private var cover: Pair<String, Bitmap>? = null

    /** Follows playback from now on. Called once, by [HihuApplication] after its state is built. */
    fun start(app: HihuApplication) {
        app.scope.launch {
            app.state.playback.state.map { it.shown() }.distinctUntilChanged().collect { redraw(app) }
        }
    }

    /** Redraws, and returns once that drawing, or a newer one that replaced it, is done. */
    suspend fun redrawAndWait(app: HihuApplication) {
        redraw(app)
        while (true) {
            val job = drawing ?: return
            job.join()
            if (job === drawing) return
        }
    }

    /**
     * Shows the widgets as paused, before returning: for the service when it stops the music as the
     * app is closed, when the process may end before playback's state says so.
     */
    fun showStopped(app: HihuApplication) {
        val last = drawn ?: return
        drawing?.cancel()
        publish(app, last.copy(showsPause = false))
    }

    private fun redraw(app: HihuApplication) {
        drawing?.cancel()
        drawing = app.scope.launch { draw(app) }
    }

    /** The text first, then the cover once it is read. With no widget placed, nothing is read. */
    private suspend fun draw(app: HihuApplication) {
        if (placed(app).isEmpty()) return
        var shown = app.state.playback.state.value.shown()
        if (shown == null) {
            // The queue may have been emptied just now: give it the moment it takes to be saved so.
            if (drawn?.id != null) delay(SAVE_SETTLE_MS)
            shown = lastSaved(app.state.playback) ?: NOTHING
        }
        publish(app, shown)
        val uri = shown.artworkUri ?: return
        if (cover?.first == uri) return
        val source = coverBitmap(app, uri, COVER_PX) ?: run {
            // Once more a little later: right after a boot the network may not be there yet.
            delay(COVER_RETRY_MS)
            coverBitmap(app, uri, COVER_PX)
        } ?: return
        val bitmap = withContext(Dispatchers.Default) { rounded(source) } ?: return
        cover = uri to bitmap
        publish(app, shown)
    }

    private fun placed(app: HihuApplication): IntArray =
        AppWidgetManager.getInstance(app)?.getAppWidgetIds(ComponentName(app, PlayerWidget::class.java)) ?: IntArray(0)

    private fun publish(app: HihuApplication, shown: Shown) {
        val manager = AppWidgetManager.getInstance(app) ?: return
        val art = cover?.takeIf { it.first == shown.artworkUri }?.second
        placed(app).forEach { id -> manager.updateAppWidget(id, sized(app, manager.getAppWidgetOptions(id), shown, art)) }
        drawn = shown
    }

    /** One widget's views for every size it can take: chosen by the launcher from Android 12 on. */
    private fun sized(context: Context, options: Bundle, shown: Shown, art: Bitmap?): RemoteViews {
        fun at(width: Float, height: Float) = views(context, shown, art, middle = width >= MIDDLE_DP, wide = width >= WIDE_DP, tall = height >= TALL_DP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val sizes = listOf(NARROW_DP, MIDDLE_DP, WIDE_DP).flatMap { width -> listOf(SHORT_DP, TALL_DP).map { SizeF(width, it) } }
            return RemoteViews(sizes.associateWith { at(it.width, it.height) })
        }
        fun option(key: String, unknown: Float) = options.getInt(key).takeIf { it > 0 }?.toFloat() ?: unknown
        // In portrait a widget is its smallest width and largest height; in landscape the reverse.
        return RemoteViews(
            at(option(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, WIDE_DP), option(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, SHORT_DP)),
            at(option(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, WIDE_DP), option(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, SHORT_DP)),
        )
    }

    /** A narrower widget lets go of previous, then of next, so the title keeps its room. */
    private fun views(context: Context, shown: Shown, art: Bitmap?, middle: Boolean, wide: Boolean, tall: Boolean): RemoteViews {
        val layout = when (tall) {
            true -> when (wide) {
                true -> R.layout.widget_player_tall
                false -> R.layout.widget_player_stack
            }
            false -> R.layout.widget_player
        }
        val views = RemoteViews(context.packageName, layout)
        val played = shown.id != null
        val title = when (played) {
            true -> shown.title
            false -> context.getString(R.string.app_name)
        }
        val artist = when (played) {
            true -> shown.artist.orEmpty()
            false -> context.getString(R.string.widget_nothing)
        }
        views.setTextViewText(R.id.widget_title, title)
        views.setTextViewText(R.id.widget_artist, artist)
        views.setViewVisibility(R.id.widget_artist, visibility(artist.isNotBlank()))
        if (art != null) views.setImageViewBitmap(R.id.widget_cover, art)
        views.setViewVisibility(R.id.widget_cover, visibility(art != null))
        views.setViewVisibility(R.id.widget_placeholder, visibility(art == null))

        views.setViewVisibility(R.id.widget_play, visibility(played))
        views.setViewVisibility(R.id.widget_previous, visibility(played && wide))
        views.setViewVisibility(R.id.widget_next, visibility(played && middle))
        views.setImageViewResource(
            R.id.widget_play,
            when (shown.showsPause) {
                true -> Icons.pause
                false -> Icons.play
            },
        )
        views.setContentDescription(
            R.id.widget_play,
            context.getString(
                when (shown.showsPause) {
                    true -> R.string.widget_pause
                    false -> R.string.widget_play
                },
            ),
        )
        views.setContentDescription(R.id.widget_previous, context.getString(R.string.widget_previous))
        views.setContentDescription(R.id.widget_next, context.getString(R.string.widget_next))

        views.setOnClickPendingIntent(android.R.id.background, open(context))
        views.setOnClickPendingIntent(R.id.widget_play, press(context, ACTION_TOGGLE, REQUEST_TOGGLE))
        views.setOnClickPendingIntent(R.id.widget_previous, press(context, ACTION_PREVIOUS, REQUEST_PREVIOUS))
        views.setOnClickPendingIntent(R.id.widget_next, press(context, ACTION_NEXT, REQUEST_NEXT))
        return views
    }

    private fun visibility(shown: Boolean) = when (shown) {
        true -> View.VISIBLE
        false -> View.GONE
    }

    private fun open(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_OPEN,
        Intent(context, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** A button's broadcast, in the foreground queue so the tap is not held back. */
    private fun press(context: Context, action: String, request: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        request,
        Intent(context, PlayerWidgetButtons::class.java).setAction(action).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

/** What the widget shows. [id] is null only when nothing was ever played. */
private data class Shown(
    val id: String?,
    val title: String,
    val artist: String?,
    val artworkUri: String?,
    val showsPause: Boolean,
)

private fun NowPlaying.shown(): Shown? = song?.let { Shown(it.id, it.title, it.artist, it.artworkUri, showsPause) }

/**
 * The song the saved queue stopped at, paused: playback's state stays empty until it connects to
 * the service, which a process started for the widget alone does not do.
 */
@OptIn(UnstableApi::class)
private suspend fun lastSaved(playback: Playback): Shown? = withContext(Dispatchers.Default) {
    val items = playback.resumable()?.items ?: return@withContext null
    val song = items.mediaItems.getOrNull(items.startIndex)?.let(::toSong) ?: return@withContext null
    Shown(song.id, song.title, song.artist, song.artworkUri, showsPause = false)
}

/**
 * A small software copy of [source], cut square with rounded corners: a hardware bitmap cannot be
 * handed to the launcher, and what is handed over has a size limit. Null when it cannot be copied.
 */
private fun rounded(source: Bitmap): Bitmap? {
    val soft = when (source.config == Bitmap.Config.HARDWARE) {
        true -> source.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        false -> source
    }
    val side = minOf(soft.width, soft.height)
    val size = minOf(side, COVER_PX)
    val scale = size.toFloat() / side
    val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    paint.shader = BitmapShader(soft, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        setLocalMatrix(
            Matrix().apply {
                setScale(scale, scale)
                postTranslate((size - soft.width * scale) / 2, (size - soft.height * scale) / 2)
            },
        )
    }
    val radius = size * COVER_CORNER
    Canvas(out).drawRoundRect(0f, 0f, size.toFloat(), size.toFloat(), radius, radius, paint)
    return out
}

private val NOTHING = Shown(id = null, title = "", artist = null, artworkUri = null, showsPause = false)

private const val ACTION_TOGGLE = "app.hihu.widget.TOGGLE"
private const val ACTION_NEXT = "app.hihu.widget.NEXT"
private const val ACTION_PREVIOUS = "app.hihu.widget.PREVIOUS"

private const val REQUEST_OPEN = 1
private const val REQUEST_TOGGLE = 2
private const val REQUEST_NEXT = 3
private const val REQUEST_PREVIOUS = 4

/** How long a broadcast is held at most; a foreground one must be done within 10 seconds. */
private const val HOLD_MS = 8_000L

/** After a tap has taken, the moment the service needs to move to the foreground or save. */
private const val SETTLE_MS = 700L

/** Longer than playback waits before it saves a changed queue. */
private const val SAVE_SETTLE_MS = 1_000L

/** How long after a cover failed to load it is tried once more. */
private const val COVER_RETRY_MS = 4_000L

/** The widest the cover is handed to the launcher. */
private const val COVER_PX = 240

/** The cover's corner radius as a part of its side; 8dp on the small cover. */
private const val COVER_CORNER = 0.14f

/** The sizes in dp the layouts are made for, and from which width and height each is used. */
private const val NARROW_DP = 180f
private const val MIDDLE_DP = 240f
private const val WIDE_DP = 300f
private const val SHORT_DP = 30f
private const val TALL_DP = 140f
