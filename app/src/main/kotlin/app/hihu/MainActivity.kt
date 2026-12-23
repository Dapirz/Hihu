package app.hihu

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.hihu.views.shells.HihuRoot

/**
 * The single activity. It tells playback when it shows and hides, hands the state to the views,
 * and passes on the links other apps open or share with Hihu.
 */
class MainActivity : ComponentActivity() {
    private val app get() = (application as HihuApplication).state

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { HihuRoot(app) }
        // Only a fresh start: after a rotation the link was already taken, and opened again from
        // Recents the system hands over the same old one.
        val fromRecents = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromRecents) receive(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    /**
     * A link tapped in another app, or text shared from one. The activity is exported, so any app
     * can send anything: [app]'s link opener checks it.
     */
    private fun receive(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_VIEW -> intent.dataString?.let(app.linkOpener::view)
            // Some apps share styled text, which getStringExtra would read as nothing. A broken
            // extra from another app must not crash Hihu.
            Intent.ACTION_SEND -> runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() }
                .getOrNull()
                ?.let(app.linkOpener::share)
        }
    }

    override fun onStart() {
        super.onStart()
        app.playback.setVisible(true)
    }

    override fun onStop() {
        app.playback.setVisible(false)
        super.onStop()
    }
}
