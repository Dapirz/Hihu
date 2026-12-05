package app.hihu.music

/**
 * One playable track, whichever provider it came from. [uri] is what the player opens, and
 * [artworkUri] is a URI the UI can load a cover from, when the provider has one. [live] marks a
 * broadcast known as one from where it was found; it is not stored, and one not marked is still
 * played as live once the player finds out.
 */
data class Song(
    val id: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val durationMs: Long,
    val uri: String,
    val artworkUri: String? = null,
    val live: Boolean = false,
)
