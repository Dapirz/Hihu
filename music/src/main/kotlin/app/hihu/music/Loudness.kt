package app.hihu.music

/**
 * How loud a provider's songs are, for evening out the volume from one song to the next.
 * Callers run it off the main thread; an implementation may ask the network.
 */
interface SongLoudness {
    /** Whether [uri] is one of this provider's songs, so its loudness can be asked for. */
    fun knows(uri: String): Boolean

    /**
     * How many decibels [uri] is louder than the provider's target loudness (negative when it is
     * quieter), or null when the provider does not know or cannot be reached.
     */
    fun loudnessDb(uri: String): Double?
}

/** What the device knows of a song's loudness, for showing how its volume is set. */
sealed interface KnownLoudness {
    /** Louder than the provider's target by [db] decibels, negative when quieter. */
    data class Figure(val db: Float) : KnownLoudness

    /** The provider was asked and has no figure for it, so it plays as it is. */
    data object None : KnownLoudness

    /** Not asked yet, or the provider could not be reached. */
    data object Unknown : KnownLoudness
}
