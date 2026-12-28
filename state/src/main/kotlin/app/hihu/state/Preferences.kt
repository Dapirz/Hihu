package app.hihu.state

import android.content.Context
import app.hihu.music.AudioQuality
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Light or dark, or whatever the system is set to. */
enum class Appearance { System, Light, Dark }

/** The colour family the theme is built from: the wallpaper's, or a fixed one. */
enum class Palette { Wallpaper, Violet, Blue, Teal, Green, Rose, Amber }

/**
 * The user's settings, kept in SharedPreferences so no extra library is needed. Each setting is
 * a [StateFlow] the UI and providers read; writes are saved straight away.
 */
class Preferences(context: Context) {
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private val _appearance = MutableStateFlow(read(KEY_APPEARANCE, Appearance.System))
    val appearance: StateFlow<Appearance> = _appearance.asStateFlow()

    private val _palette = MutableStateFlow(read(KEY_PALETTE, Palette.Wallpaper))
    val palette: StateFlow<Palette> = _palette.asStateFlow()

    /**
     * The app's colours taken from the cover of the song playing, in place of [palette], which
     * stays for songs without a cover and for when this is off. Off by default.
     */
    private val _coverColors = MutableStateFlow(prefs.getBoolean(KEY_COVER_COLORS, false))
    val coverColors: StateFlow<Boolean> = _coverColors.asStateFlow()

    fun setCoverColors(value: Boolean) {
        _coverColors.value = value
        prefs.edit().putBoolean(KEY_COVER_COLORS, value).apply()
    }

    /** Pure black backgrounds in the dark theme, for AMOLED screens. */
    private val _black = MutableStateFlow(prefs.getBoolean(KEY_BLACK, false))
    val black: StateFlow<Boolean> = _black.asStateFlow()

    /** The streaming quality on Wi-Fi and other unmetered networks. */
    private val _quality = MutableStateFlow(read(KEY_QUALITY, AudioQuality.Normal))
    val quality: StateFlow<AudioQuality> = _quality.asStateFlow()

    /** The streaming quality on mobile data and other metered networks; at first the same as on Wi-Fi. */
    private val _qualityMobile = MutableStateFlow(read(KEY_QUALITY_MOBILE, _quality.value))
    val qualityMobile: StateFlow<AudioQuality> = _qualityMobile.asStateFlow()

    /**
     * Playing on as soon as headphones connect, while Hihu is paused in the background with
     * something queued. Off by default, so music never starts on its own unasked.
     */
    private val _resumeOnConnect = MutableStateFlow(prefs.getBoolean(KEY_RESUME_ON_CONNECT, false))
    val resumeOnConnect: StateFlow<Boolean> = _resumeOnConnect.asStateFlow()

    fun setResumeOnConnect(value: Boolean) {
        _resumeOnConnect.value = value
        prefs.edit().putBoolean(KEY_RESUME_ON_CONNECT, value).apply()
    }

    /**
     * How fast songs play, 1 being as recorded, and how many semitones up or down they sound,
     * apart from the speed. Kept until changed back; the player reads both as it plays.
     */
    private val _speed = MutableStateFlow(prefs.getFloat(KEY_SPEED, NORMAL_SPEED))
    val speed: StateFlow<Float> = _speed.asStateFlow()
    private val _semitones = MutableStateFlow(prefs.getInt(KEY_SEMITONES, 0))
    val semitones: StateFlow<Int> = _semitones.asStateFlow()

    fun setSpeed(value: Float) {
        _speed.value = value
        prefs.edit().putFloat(KEY_SPEED, value).apply()
    }

    fun setSemitones(value: Int) {
        _semitones.value = value
        prefs.edit().putInt(KEY_SEMITONES, value).apply()
    }

    /**
     * The phone's equalizer on the music: off by default. [equalizerPreset] is one of the phone's
     * presets by number, or [CUSTOM_PRESET] for the levels in [equalizerLevels], one per band in
     * millibels. These are the choices from before each output kept its own, which an output not
     * set yet starts from; [equalizerProfile] holds each output's.
     */
    private val _equalizerOn = MutableStateFlow(prefs.getBoolean(KEY_EQ_ON, false))
    val equalizerOn: StateFlow<Boolean> = _equalizerOn.asStateFlow()
    private val _equalizerPreset = MutableStateFlow(prefs.getInt(KEY_EQ_PRESET, CUSTOM_PRESET))
    val equalizerPreset: StateFlow<Int> = _equalizerPreset.asStateFlow()
    private val _equalizerLevels = MutableStateFlow(
        prefs.getString(KEY_EQ_LEVELS, "").orEmpty().split(',').mapNotNull(String::toIntOrNull),
    )
    val equalizerLevels: StateFlow<List<Int>> = _equalizerLevels.asStateFlow()

    /** The equalizer kept for the output under [key], as SoundEffects wrote it, or null when not set. */
    fun equalizerProfile(key: String): String? = prefs.getString(KEY_EQ_PROFILE + key, null)

    fun setEqualizerProfile(key: String, value: String) {
        prefs.edit().putString(KEY_EQ_PROFILE + key, value).apply()
    }

    /**
     * Keeping the songs streamed lately on the phone, up to a set size, so playing one again uses
     * no data. On by default; turned off, what was kept is let go.
     */
    private val _keepStreamed = MutableStateFlow(prefs.getBoolean(KEY_KEEP_STREAMED, true))
    val keepStreamed: StateFlow<Boolean> = _keepStreamed.asStateFlow()

    fun setKeepStreamed(value: Boolean) {
        _keepStreamed.value = value
        prefs.edit().putBoolean(KEY_KEEP_STREAMED, value).apply()
    }

    /** Whether the player shows the sleep timer button; one running shows it anyway, so it can be turned off. On by default. */
    private val _sleepButton = MutableStateFlow(prefs.getBoolean(KEY_SLEEP_BUTTON, true))
    val sleepButton: StateFlow<Boolean> = _sleepButton.asStateFlow()

    fun setSleepButton(value: Boolean) {
        _sleepButton.value = value
        prefs.edit().putBoolean(KEY_SLEEP_BUTTON, value).apply()
    }

    /** Whether the player shows the equalizer button; the equalizer stays in Settings either way. On by default. */
    private val _equalizerButton = MutableStateFlow(prefs.getBoolean(KEY_EQUALIZER_BUTTON, true))
    val equalizerButton: StateFlow<Boolean> = _equalizerButton.asStateFlow()

    fun setEqualizerButton(value: Boolean) {
        _equalizerButton.value = value
        prefs.edit().putBoolean(KEY_EQUALIZER_BUTTON, value).apply()
    }

    /** Whether the lyrics show the button for Latin letters; hidden, the last choice stays. On by default. */
    private val _latinButton = MutableStateFlow(prefs.getBoolean(KEY_LATIN_BUTTON, true))
    val latinButton: StateFlow<Boolean> = _latinButton.asStateFlow()

    fun setLatinButton(value: Boolean) {
        _latinButton.value = value
        prefs.edit().putBoolean(KEY_LATIN_BUTTON, value).apply()
    }

    /** Whether synced lyrics show the buttons that move them earlier or later; hidden, a song's timing set before stays. On by default. */
    private val _timingButtons = MutableStateFlow(prefs.getBoolean(KEY_TIMING_BUTTONS, true))
    val timingButtons: StateFlow<Boolean> = _timingButtons.asStateFlow()

    fun setTimingButtons(value: Boolean) {
        _timingButtons.value = value
        prefs.edit().putBoolean(KEY_TIMING_BUTTONS, value).apply()
    }

    /** Whether a long track gets buttons in the player to jump 10 seconds back and ahead. On by default. */
    private val _jumpButtons = MutableStateFlow(prefs.getBoolean(KEY_JUMP_BUTTONS, true))
    val jumpButtons: StateFlow<Boolean> = _jumpButtons.asStateFlow()

    fun setJumpButtons(value: Boolean) {
        _jumpButtons.value = value
        prefs.edit().putBoolean(KEY_JUMP_BUTTONS, value).apply()
    }

    /** Skipping the silent stretches inside a song, as the player finds them. Off by default. */
    private val _skipSilence = MutableStateFlow(prefs.getBoolean(KEY_SKIP_SILENCE, false))
    val skipSilence: StateFlow<Boolean> = _skipSilence.asStateFlow()

    fun setSkipSilence(value: Boolean) {
        _skipSilence.value = value
        prefs.edit().putBoolean(KEY_SKIP_SILENCE, value).apply()
    }

    /**
     * How many seconds one song fades into the next as it ends, one of [CROSSFADE_CHOICES];
     * 0, the default, is off. The player reads it as it plays.
     */
    private val _crossfadeSeconds = MutableStateFlow(prefs.getInt(KEY_CROSSFADE, 0))
    val crossfadeSeconds: StateFlow<Int> = _crossfadeSeconds.asStateFlow()

    fun setCrossfadeSeconds(value: Int) {
        _crossfadeSeconds.value = value
        prefs.edit().putInt(KEY_CROSSFADE, value).apply()
    }

    /** Showing each lyric line in another script again in Latin letters, under the line. */
    private val _lyricsLatin = MutableStateFlow(prefs.getBoolean(KEY_LYRICS_LATIN, false))
    val lyricsLatin: StateFlow<Boolean> = _lyricsLatin.asStateFlow()

    fun setLyricsLatin(value: Boolean) {
        _lyricsLatin.value = value
        prefs.edit().putBoolean(KEY_LYRICS_LATIN, value).apply()
    }

    /**
     * Filling lyrics word by word as they are sung, which asks LRCLIB about every song whose lyrics
     * show. Off, they follow line by line. On by default.
     */
    private val _lyricsWords = MutableStateFlow(prefs.getBoolean(KEY_LYRICS_WORDS, true))
    val lyricsWords: StateFlow<Boolean> = _lyricsWords.asStateFlow()

    fun setLyricsWords(value: Boolean) {
        _lyricsWords.value = value
        prefs.edit().putBoolean(KEY_LYRICS_WORDS, value).apply()
    }

    /** Keeping the screen on while the lyrics are open, to sing along. Off by default. */
    private val _lyricsAwake = MutableStateFlow(prefs.getBoolean(KEY_LYRICS_AWAKE, false))
    val lyricsAwake: StateFlow<Boolean> = _lyricsAwake.asStateFlow()

    fun setLyricsAwake(value: Boolean) {
        _lyricsAwake.value = value
        prefs.edit().putBoolean(KEY_LYRICS_AWAKE, value).apply()
    }

    /** Pausing when the phone's media volume goes down to nothing, and playing on when it comes up. Off by default. */
    private val _pauseOnMute = MutableStateFlow(prefs.getBoolean(KEY_PAUSE_ON_MUTE, false))
    val pauseOnMute: StateFlow<Boolean> = _pauseOnMute.asStateFlow()

    fun setPauseOnMute(value: Boolean) {
        _pauseOnMute.value = value
        prefs.edit().putBoolean(KEY_PAUSE_ON_MUTE, value).apply()
    }

    /** Stopping the music when Hihu is swiped away from the recent apps. On by default; off, it plays on. */
    private val _stopOnClose = MutableStateFlow(prefs.getBoolean(KEY_STOP_ON_CLOSE, true))
    val stopOnClose: StateFlow<Boolean> = _stopOnClose.asStateFlow()

    fun setStopOnClose(value: Boolean) {
        _stopOnClose.value = value
        prefs.edit().putBoolean(KEY_STOP_ON_CLOSE, value).apply()
    }

    /** Turning songs louder than YouTube's target down, so the volume stays even. Off unless turned on, since it makes songs quieter on a phone speaker. */
    private val _normalize = MutableStateFlow(prefs.getBoolean(KEY_NORMALIZE, false))
    val normalize: StateFlow<Boolean> = _normalize.asStateFlow()

    fun setNormalize(value: Boolean) {
        _normalize.value = value
        prefs.edit().putBoolean(KEY_NORMALIZE, value).apply()
    }

    /** Going on with songs like the last one when a queue ends, instead of stopping. Off by default. */
    private val _autoplay = MutableStateFlow(prefs.getBoolean(KEY_AUTOPLAY, false))
    val autoplay: StateFlow<Boolean> = _autoplay.asStateFlow()

    fun setAutoplay(value: Boolean) {
        _autoplay.value = value
        prefs.edit().putBoolean(KEY_AUTOPLAY, value).apply()
    }

    /** Playing a music video from a playlist, a radio or the queue as its album version, without the intro and skits. On by default. */
    private val _albumVersions = MutableStateFlow(prefs.getBoolean(KEY_ALBUM_VERSIONS, true))
    val albumVersions: StateFlow<Boolean> = _albumVersions.asStateFlow()

    fun setAlbumVersions(value: Boolean) {
        _albumVersions.value = value
        prefs.edit().putBoolean(KEY_ALBUM_VERSIONS, value).apply()
    }

    fun setAppearance(value: Appearance) {
        _appearance.value = value
        prefs.edit().putString(KEY_APPEARANCE, value.name).apply()
    }

    fun setPalette(value: Palette) {
        _palette.value = value
        prefs.edit().putString(KEY_PALETTE, value.name).apply()
    }

    fun setBlack(value: Boolean) {
        _black.value = value
        prefs.edit().putBoolean(KEY_BLACK, value).apply()
    }

    fun setQuality(value: AudioQuality) {
        _quality.value = value
        prefs.edit().putString(KEY_QUALITY, value.name).apply()
    }

    /** The quality songs are downloaded in; Normal at first, since AAC plays through the phone's audio chip. */
    private val _qualityDownload = MutableStateFlow(read(KEY_QUALITY_DOWNLOAD, AudioQuality.Normal))
    val qualityDownload: StateFlow<AudioQuality> = _qualityDownload.asStateFlow()

    fun setQualityDownload(value: AudioQuality) {
        _qualityDownload.value = value
        prefs.edit().putString(KEY_QUALITY_DOWNLOAD, value.name).apply()
    }

    /** Downloading each song as it is hearted, over Wi-Fi only. Off by default. */
    private val _downloadLikes = MutableStateFlow(prefs.getBoolean(KEY_DOWNLOAD_LIKES, false))
    val downloadLikes: StateFlow<Boolean> = _downloadLikes.asStateFlow()

    fun setDownloadLikes(value: Boolean) {
        _downloadLikes.value = value
        prefs.edit().putBoolean(KEY_DOWNLOAD_LIKES, value).apply()
        if (!value) setPendingDownloads(emptySet())
    }

    private val _keptPlaylists = MutableStateFlow(readKept())

    /** The playlists kept downloaded in full, by id. */
    val keptPlaylists: StateFlow<Set<Long>> = _keptPlaylists.asStateFlow()

    fun setKept(id: Long, kept: Boolean) {
        val now = when (kept) {
            true -> _keptPlaylists.value + id
            false -> _keptPlaylists.value - id
        }
        _keptPlaylists.value = now
        prefs.edit().putStringSet(KEY_KEPT_PLAYLISTS, now.mapTo(HashSet(), Long::toString)).apply()
    }

    private fun readKept(): Set<Long> =
        prefs.getStringSet(KEY_KEPT_PLAYLISTS, emptySet()).orEmpty().mapNotNullTo(HashSet()) { it.toLongOrNull() }

    private val _downloadCovers = MutableStateFlow(prefs.getBoolean(KEY_DOWNLOAD_COVERS, true))

    /** Whether a download keeps the song's cover on the phone too, for offline. */
    val downloadCovers: StateFlow<Boolean> = _downloadCovers.asStateFlow()

    fun setDownloadCovers(value: Boolean) {
        _downloadCovers.value = value
        prefs.edit().putBoolean(KEY_DOWNLOAD_COVERS, value).apply()
    }

    private val _downloadLyrics = MutableStateFlow(prefs.getBoolean(KEY_DOWNLOAD_LYRICS, true))

    /** Whether a download keeps the song's lyrics on the phone too, for offline. */
    val downloadLyrics: StateFlow<Boolean> = _downloadLyrics.asStateFlow()

    fun setDownloadLyrics(value: Boolean) {
        _downloadLyrics.value = value
        prefs.edit().putBoolean(KEY_DOWNLOAD_LYRICS, value).apply()
    }

    /** Downloading hearted songs on mobile data too, not only on Wi-Fi. Off by default. */
    private val _downloadLikesMobile = MutableStateFlow(prefs.getBoolean(KEY_DOWNLOAD_LIKES_MOBILE, false))
    val downloadLikesMobile: StateFlow<Boolean> = _downloadLikesMobile.asStateFlow()

    fun setDownloadLikesMobile(value: Boolean) {
        _downloadLikesMobile.value = value
        prefs.edit().putBoolean(KEY_DOWNLOAD_LIKES_MOBILE, value).apply()
    }

    /** Asking GitHub once a day, while Hihu is open, whether a newer Hihu is out. On by default. */
    private val _checkUpdates = MutableStateFlow(prefs.getBoolean(KEY_CHECK_UPDATES, true))
    val checkUpdates: StateFlow<Boolean> = _checkUpdates.asStateFlow()

    fun setCheckUpdates(value: Boolean) {
        _checkUpdates.value = value
        prefs.edit().putBoolean(KEY_CHECK_UPDATES, value).apply()
    }

    /** Saving a backup by itself once a week, as Hihu comes on screen. Off by default. */
    private val _autoBackup = MutableStateFlow(prefs.getBoolean(KEY_AUTO_BACKUP, false))
    val autoBackup: StateFlow<Boolean> = _autoBackup.asStateFlow()

    fun setAutoBackup(value: Boolean) {
        _autoBackup.value = value
        prefs.edit().putBoolean(KEY_AUTO_BACKUP, value).apply()
    }

    /** When the last automatic backup was saved on this phone, in milliseconds since 1970; 0 before the first. */
    var autoBackupAt: Long
        get() = prefs.getLong(KEY_AUTO_BACKUP_AT, 0)
        set(value) = prefs.edit().putLong(KEY_AUTO_BACKUP_AT, value).apply()

    /** When GitHub was last asked for a newer version, in milliseconds since 1970; 0 before the first time. */
    var updatesCheckedAt: Long
        get() = prefs.getLong(KEY_UPDATES_CHECKED_AT, 0)
        set(value) = prefs.edit().putLong(KEY_UPDATES_CHECKED_AT, value).apply()

    /** The newest version GitHub told of, like "1.32.0", or null before the first answer. */
    var newestVersion: String?
        get() = prefs.getString(KEY_NEWEST_VERSION, null)
        set(value) = prefs.edit().putString(KEY_NEWEST_VERSION, value).apply()

    /** The version whose notice on Home the user closed, so it does not come back. */
    var dismissedVersion: String?
        get() = prefs.getString(KEY_DISMISSED_VERSION, null)
        set(value) = prefs.edit().putString(KEY_DISMISSED_VERSION, value).apply()

    /**
     * The settings a backup carries, by key: all but what belongs to this phone or this moment, as
     * the playlists kept downloaded (told apart by ids the backup handles itself), the downloads
     * waiting, the equalizer of each output (its key can hold a device's address), the update check
     * and when the last automatic backup was saved.
     */
    internal fun exported(): Map<String, Any> = prefs.all.mapNotNull { (key, value) ->
        when (value == null || !travels(key)) {
            true -> null
            false -> key to value
        }
    }.toMap()

    /**
     * Writes [values], read from a backup, over the settings, and waits until they are on disk.
     * A key that does not travel, or whose value has another type than the one here, is left out.
     * The flows above keep their old values: Hihu has to start again after this.
     */
    internal fun restore(values: Map<String, Any>, kept: Set<Long>): Boolean {
        val now = prefs.all
        val edit = prefs.edit()
        for ((key, value) in values) {
            if (!travels(key)) continue
            if (value::class != (now[key]?.let { it::class } ?: TYPES[key] ?: value::class)) continue
            when (value) {
                is Boolean -> edit.putBoolean(key, value)
                is Int -> edit.putInt(key, sane(key, value))
                is Float -> if (value in SPEEDS) edit.putFloat(key, value)
                is String -> edit.putString(key, value)
            }
        }
        edit.putStringSet(KEY_KEPT_PLAYLISTS, (_keptPlaylists.value + kept).mapTo(HashSet(), Long::toString))
        return edit.commit()
    }

    /** [value] for the setting [key], held to what Hihu offers, as a backup file can be edited by hand. */
    private fun sane(key: String, value: Int): Int = when (key) {
        KEY_SEMITONES -> value.coerceIn(-SEMITONES_MAX, SEMITONES_MAX)
        KEY_CROSSFADE -> CROSSFADE_CHOICES.minBy { kotlin.math.abs(it.toLong() - value) }
        else -> value
    }

    private fun travels(key: String) = key in TYPES || SortedList.entries.any { sortKey(it) == key }

    /** Hearted songs waiting for Wi-Fi to be downloaded. */
    fun pendingDownloads(): Set<String> = prefs.getStringSet(KEY_PENDING_DOWNLOADS, null).orEmpty().toSet()

    fun setPendingDownloads(ids: Set<String>) {
        prefs.edit().putStringSet(KEY_PENDING_DOWNLOADS, ids).apply()
    }

    /** How large lyrics are drawn, a step of [LYRICS_SIZES]; the second, 100%, at first. */
    private val _lyricsSize = MutableStateFlow(prefs.getInt(KEY_LYRICS_SIZE, 1).coerceIn(LYRICS_SIZES.indices))
    val lyricsSize: StateFlow<Int> = _lyricsSize.asStateFlow()

    fun setLyricsSize(value: Int) {
        val step = value.coerceIn(LYRICS_SIZES.indices)
        _lyricsSize.value = step
        prefs.edit().putInt(KEY_LYRICS_SIZE, step).apply()
    }

    fun setQualityMobile(value: AudioQuality) {
        _qualityMobile.value = value
        prefs.edit().putString(KEY_QUALITY_MOBILE, value.name).apply()
    }

    private val sorts = SortedList.entries.associateWith { list ->
        MutableStateFlow(read(sortKey(list), defaultSort(list)))
    }
    private val sortFlows = sorts.mapValues { it.value.asStateFlow() }

    /** How [list] is ordered in the library. */
    fun sort(list: SortedList): StateFlow<LibrarySort> = sortFlows.getValue(list)

    fun setSort(list: SortedList, value: LibrarySort) {
        sorts.getValue(list).value = value
        prefs.edit().putString(sortKey(list), value.name).apply()
    }

    private fun sortKey(list: SortedList) = SORT_PREFIX + list.name.lowercase()

    /** Files on the phone have no date added here, so they start by title; the rest newest first. */
    private fun defaultSort(list: SortedList) = when (list) {
        SortedList.Device -> LibrarySort.Title
        SortedList.Favorites, SortedList.Downloads, SortedList.Playlists -> LibrarySort.Added
    }

    /** Reads an enum by name, falling back to [default] when unset or no longer known. */
    private inline fun <reified E : Enum<E>> read(key: String, default: E): E =
        prefs.getString(key, null)?.let { name -> enumValues<E>().firstOrNull { it.name == name } } ?: default

    private companion object {
        const val FILE = "settings"
        const val SORT_PREFIX = "sort_"
        const val KEY_AUTO_BACKUP = "auto_backup"
        const val KEY_AUTO_BACKUP_AT = "auto_backup_at"
        const val KEY_CHECK_UPDATES = "check_updates"
        const val KEY_UPDATES_CHECKED_AT = "updates_checked_at"
        const val KEY_NEWEST_VERSION = "newest_version"
        const val KEY_DISMISSED_VERSION = "dismissed_version"
        const val KEY_NORMALIZE = "normalize_volume"
        const val KEY_AUTOPLAY = "autoplay"
        const val KEY_ALBUM_VERSIONS = "album_versions"
        const val KEY_APPEARANCE = "appearance"
        const val KEY_PALETTE = "palette"
        const val KEY_COVER_COLORS = "cover_colors"
        const val KEY_BLACK = "pure_black"
        const val KEY_QUALITY = "audio_quality"
        const val KEY_QUALITY_MOBILE = "audio_quality_mobile"
        const val KEY_QUALITY_DOWNLOAD = "audio_quality_download"
        const val KEY_LYRICS_SIZE = "lyrics_size"
        const val KEY_DOWNLOAD_LIKES = "download_likes"
        const val KEY_DOWNLOAD_LIKES_MOBILE = "download_likes_mobile"
        const val KEY_DOWNLOAD_COVERS = "download_covers"
        const val KEY_KEPT_PLAYLISTS = "kept_playlists"
        const val KEY_DOWNLOAD_LYRICS = "download_lyrics"
        const val KEY_PENDING_DOWNLOADS = "pending_like_downloads"
        const val KEY_RESUME_ON_CONNECT = "resume_on_connect"
        const val KEY_SKIP_SILENCE = "skip_silence"
        const val KEY_JUMP_BUTTONS = "jump_buttons"
        const val KEY_SLEEP_BUTTON = "sleep_button"
        const val KEY_EQUALIZER_BUTTON = "equalizer_button"
        const val KEY_LATIN_BUTTON = "latin_button"
        const val KEY_TIMING_BUTTONS = "timing_buttons"
        const val KEY_CROSSFADE = "crossfade_seconds"
        const val KEY_SPEED = "speed"
        const val KEY_SEMITONES = "semitones"
        const val KEY_KEEP_STREAMED = "keep_streamed"
        const val KEY_EQ_ON = "equalizer_on"
        const val KEY_EQ_PRESET = "equalizer_preset"
        const val KEY_EQ_LEVELS = "equalizer_levels"
        const val KEY_EQ_PROFILE = "equalizer_for_"
        const val NORMAL_SPEED = 1f
        const val SEMITONES_MAX = 12
        val SPEEDS = 0.25f..4f
        const val KEY_LYRICS_LATIN = "lyrics_latin"
        const val KEY_LYRICS_AWAKE = "lyrics_awake"
        const val KEY_LYRICS_WORDS = "lyrics_words"
        const val KEY_PAUSE_ON_MUTE = "pause_on_mute"
        const val KEY_STOP_ON_CLOSE = "stop_on_close"

        /** The settings that go into a backup, with the type each is kept as. A new setting is added here too. */
        val TYPES = buildMap {
            listOf(
                KEY_NORMALIZE, KEY_AUTOPLAY, KEY_ALBUM_VERSIONS, KEY_COVER_COLORS, KEY_BLACK, KEY_DOWNLOAD_LIKES,
                KEY_DOWNLOAD_LIKES_MOBILE, KEY_DOWNLOAD_COVERS, KEY_DOWNLOAD_LYRICS, KEY_RESUME_ON_CONNECT,
                KEY_SKIP_SILENCE, KEY_JUMP_BUTTONS, KEY_SLEEP_BUTTON, KEY_EQUALIZER_BUTTON, KEY_LATIN_BUTTON,
                KEY_TIMING_BUTTONS, KEY_KEEP_STREAMED, KEY_LYRICS_LATIN, KEY_LYRICS_AWAKE, KEY_LYRICS_WORDS,
                KEY_PAUSE_ON_MUTE, KEY_STOP_ON_CLOSE, KEY_CHECK_UPDATES, KEY_AUTO_BACKUP,
            ).forEach { put(it, Boolean::class) }
            listOf(KEY_APPEARANCE, KEY_PALETTE, KEY_QUALITY, KEY_QUALITY_MOBILE, KEY_QUALITY_DOWNLOAD).forEach { put(it, String::class) }
            listOf(KEY_LYRICS_SIZE, KEY_CROSSFADE, KEY_SEMITONES).forEach { put(it, Int::class) }
            put(KEY_SPEED, Float::class)
        }
    }
}

/**
 * How a list in the library is ordered: as it was added (newest first), by title, by artist, or,
 * for playlists, by how many songs they hold.
 */
enum class LibrarySort { Added, Title, Artist, Count }

/** The sizes lyrics can be drawn at, as a share of the normal size. */
val LYRICS_SIZES = listOf(0.9f, 1f, 1.2f, 1.4f)

/** The crossfade lengths offered, in seconds; 0 is off. */
val CROSSFADE_CHOICES = listOf(0, 3, 6, 9, 12)

/** The equalizer's preset when the user set the bands by hand. */
const val CUSTOM_PRESET = -1

/** The library lists the user can put in another order. */
enum class SortedList { Favorites, Downloads, Device, Playlists }
