# Hihu

A light Android music player for YouTube Music and local files. Kotlin, Jetpack Compose,
Media3. GPL-3.0-or-later. The module layout and rules follow Sonora's crate layout
(github.com/sonorahq/sonora), adapted to Android.

## Module layout

```
app/            composition root: Application, MainActivity, PlaybackService (ExoPlayer + MediaSession),
                Retrying (what happens when a song will not load),
                Offline (Media3 downloads and the cache the player reads through), HihuDownloadService,
                Normalizer (the player's volume per song, from each song's loudness, kept on the device),
                AudioOutputs (where the music comes out now, for the equalizer kept per output),
                PlayerWidget (the home screen widget, plain RemoteViews; its buttons go through
                state.Playback, and until that connects it shows the saved queue's song, paused)
views/          screens/, shells/ (HihuRoot), chrome/ (mini player), shared/ (Artwork, SongList, Message)
state/          app-wide state holders and all async work: Playback, Library, Search, Collections, Pager,
                SearchHistory, PlaylistImport, LinkOpener (YouTube links tapped or shared in other apps),
                Backup (what Hihu keeps, in one JSON file saved in Download/Hihu that is merged back;
                if chosen, also saved weekly, checked as Hihu comes on screen, the 4 newest of those kept),
                Updates (a newer release on GitHub, asked once a day; it only tells), Home, RecentSources (the albums and playlists played from lately), Explore,
                Moods, Radio, SongLyrics (with LyricsLatin, lyrics in Latin letters through
                Android's ICU, offline, and JapaneseReadings, Japanese read with Kuromoji, whose 13 MB
                IPADIC jar is left out of the APK and fetched once from Maven Central, checked by
                its SHA-256, only when Japanese lyrics show with Latin letters on), Downloads (behind the DownloadEngine interface),
                Account (the signed-in session, encrypted with the Android Keystore in SessionStore),
                AccountLikes (signed in, a heart is also liked on the account, one way, through a queue),
                HiddenSongs (songs and artists never to come up again in a radio or on Home),
                Listening (how long each song is heard per day, and the statistics and streak from it), LikedDownloads
                (hearted songs downloaded, over Wi-Fi or mobile data too), DownloadExtras (a download's cover,
                lyrics and chapters kept for offline), KeptPlaylists (playlists kept downloaded in full, on Wi-Fi),
                BugReport (the log a user shares for a bug: why Android ended Hihu, DayLog's lines of today
                and yesterday, fed by Log and written out at once on a crash, TroubleLog's record of songs
                that would not load, and this run's logcat), SleepTimer, SoundEffects (the phone's
                equalizer, asked once at start, with choices kept per output, which the service follows), AutoLists (the songs kept
                from streaming, behind KeptStreams, and the top 50), StreamQuality (the quality each stream opens in,
                with a pick for the playing song only, read by the resolver through the app)
music/          models and provider interfaces only (Song, Collection, Page, SongLibrary, MusicSearch,
                MusicBrowse, MusicAccount, StreamResolver), pure Kotlin
music/local/    the MediaStore provider
music/lrclib/   lyrics from lrclib.net (title, artist, album and length only), parsed with NewPipe's nanojson,
                with every word timed for many songs (Lyricsfile.kt), which win over YouTube Music's
                timed lines (`BestLyrics` in music); those are asked first, being for the very recording
music/spotify/  public Spotify playlists and albums, read from the embed page (first 100 tracks, no account),
                for PlaylistImport to find their songs on YouTube Music (MusicSearch.matchSong)
music/youtube/  YouTube Music through NewPipeExtractor: search by kind, suggestions, album and artist
                songs, radio mixes, home/explore/mood feeds and plain lyrics through a small InnerTube client of its
                own (InnerTube.kt, YouTubeFeed.kt; anonymous, with the visitor id in memory only, except a
                second signed client for the account's library and its playlists),
                the trending chart from YouTube Music's own charts page (charts.youtube.com now wants a
                reCAPTCHA token, which Hihu does not get around), and resolving
                `hihu-yt://` URIs to audio streams (asking only for the streams, as one anonymous visitor per run,
                since YouTube cuts some visitors off a minute into each song: HttpDownloader; when NewPipe's way
                fails, asked once more as another client: YouTubeOtherClient), opening shared playlist links
                (PlaylistLinks), and each song's loudness from YouTube's iOS player answer (YouTubeLoudness,
                SongLoudness)
router/         Destination (tabs, collections, playlists, queue, settings, player) and the Navigator back stack, pure Kotlin
storage/        hihu.db on the platform's SQLite: schema and upgrades only; the queries live in state
ui/             design system: HihuTheme, Metrics, CoverColors, Icons and drawables
```

Dependency direction is strict. Do not create a back edge:

```
app → views → state → music
app → music:local, music:youtube, music:lrclib, music:spotify → music
state → storage
views → ui, router
```

- The database goes through `state.Store`, which runs every query on one background thread.
  A schema change bumps `HihuDatabase.VERSION` and adds its statements under that version in
  `MIGRATIONS`; never edit a table that has shipped. Settings are SharedPreferences in `state.Preferences`.
- What the user would miss goes into `state.Backup`: a new table there, a new setting in
  `Preferences`' `TYPES`. A backup file is untrusted: check whatever is read from it.

- `state` and `views` see only the interfaces and models in `music`, never a provider module.
  Only `app/` names a concrete provider.
- `music` and `router` never depend on Android. `ui` never knows about `music`, `state` or
  playback. Widgets that need app state live in `views/chrome/`.
- `app/PlaybackService` owns the one player. ExoPlayer is a dependency of `app` only.
- A provider song whose URI needs work before it plays (`hihu-yt://<id>`) is resolved by a
  `StreamResolver` inside the service's `ResolvingDataSource`, on the loading thread, every time
  it opens. Never resolve stream URLs ahead of time in `state`: they expire.
- The player reads through `Offline.playerSource`, a read-only cache in front of that resolving
  source. A downloaded song is stored under its song URI (`hihu-yt://<id>`), so it plays from the
  cache with no network and no resolving. A provider song that is not downloaded streams through
  a second cache, `streamed` (200 MB, least recently played let go first, off in Settings), keyed
  by its URI and quality; one kept only in part from an earlier run is fetched again whole, since
  a new stream URL may not be the same file byte for byte. Local files and broadcasts are not kept.
- A live broadcast has no file. Asked for under its plain URI, the resolver throws
  `LiveStreamException`; the service then opens it again under `LiveStreams.uriOf` as HLS, which
  resolves to the broadcast's playlist (sound and picture apart; video tracks are turned off).
- A song is resolved through `HttpDownloader.streamsOnly`, which leaves out what NewPipe asks for
  beyond the streams (about 0.1 s against 0.9 s), and as one visitor kept in memory for the run.
  YouTube cuts some visitors off a little after the first megabyte of every song (403 on the
  second chunk); `invalidate` then lets that visitor go. Anything else of a video, like its
  chapters, is asked for apart, never while resolving. A failure to resolve that is not about the
  song itself, nor a failed connection, also lets the visitor go, except the bot check
  (`SignInConfirmNotBotException`): on mobile data addresses it falls on requests at random, not by
  visitor or client (12 of 32 player calls, measured 2026-12-25).
- A failure that is not about the song nor the connection also has the streams asked for once more
  as an older visionOS app (`YouTubeOtherClient`), anonymous with a new visitor each time; it gives
  no broadcasts, so a live URI stays NewPipe's. When a refusal (bot check or rate limit) is what
  stops both, the resolver throws `StreamsRefusedException`, not an `IOException`, so ExoPlayer
  does not retry it by itself. The itag given out for a song and quality is kept for the run and
  taken again by either way, so a song refreshed midway reads on from the same byte.
- A song that will not load is `app/Retrying`'s: tried again after 2, 4 and 8 s with the phone kept
  awake, or once the network is back; one bad song is skipped, but when the next fails too with
  nothing played in between, it is stayed on with waits up to a minute, about 5 minutes in all, then
  paused. Damaged or undecodable data (`DAMAGED_ERRORS`) has the song fetched anew
  (`Offline.fetchAnew`: kept copies and stream URL let go, a download passed by while online) and
  tried twice, then passed over, 3 songs in a row at most. A missing file is passed over at once;
  any other failure is stayed on for three tries, then paused. A `StreamsRefusedException` is not
  the song's fault and the next would fail too: it is stayed on, tried after 5, 10, 20, 40, 60 and
  120 s, then paused, with no skip. What goes on
  reaches `state.Playback` in the session extras (`Trouble`), which the players show in place of
  the artist.
- A stream URL refused (403) while a song opens is asked for anew and opened again at once, in
  `RefreshingDataSource`. Left to ExoPlayer's own retry (Media3 1.11), an open that fails after a
  jump to the middle is tried again from the old place, and the sound song reads as damaged.
- `music/youtube` is the only module that knows NewPipeExtractor. Its R8 rules live in
  `app/proguard-rules.pro`; a release build that cannot search usually means a missing keep rule.

## Signing in

One app, package `app.hihu`. Signing in to YouTube Music is optional and everything works
signed out. The user signs in on Google's own page in a web view (`SignInScreen`), and the
session cookies go to `state.Account`. Every provider call that can use the session checks for
one and falls back to the anonymous client, so a feature never assumes it is signed in.

## Rules

- **Never drive the player from a view.** Go through `state.Playback`, which talks to the
  service through a MediaController.
- **Paged lists go through `state.Pager`.** It drops items with a repeated key, which providers
  send across pages and which would crash a lazy list. Views ask for more with `ListMore`.
- **Only audio is fetched**, music videos included. Hihu never renders video.
- **Async work belongs in `state`.** Launch it in the app scope, keep the `Job` in a field and
  cancel the previous one before starting another. Views only read `StateFlow`s and call methods.
  The one exception is cover images, which `views/shared/Artwork.kt` loads and caches itself.
- **Never hardcode a size, gap or radius in a view.** Read it from `HihuTheme.metrics`. Colours
  come from `MaterialTheme.colorScheme`. A new size goes into `ui/Metrics.kt`.
- **Every user-facing string is a resource.** English in `values/strings.xml`, Indonesian in
  `values-in/strings.xml`. Counts use plurals. Log messages stay in English, prefixed by
  subsystem (`"playback: …"`). A new language also goes into `app/src/main/res/xml/locales_config.xml`,
  which lists the languages for Android's per-app language page; English is the fallback.
- **Log through `state.Log`, never `android.util.Log`**, so a line is kept for a bug report
  (only `Log` and `DayLog` use Android's). It stays two days: never a title, artist, id, search or
  playlist name in a message, or in an exception Hihu builds.
- **Every interactive element has a label.** Icon buttons take a `contentDescription` from a
  string resource; custom clickables add one through `semantics`.
- **Icons are drawables in `ui/src/main/res/drawable`**, exposed through `ui.Icons`.
- **Keep it light.** No DI framework, no image-loading library, no analytics or crash reporting.
  A new dependency needs a reason that a few lines of code cannot cover.
- **Never log the session cookies or the `Authorization` header**, nor a stream URL (it carries
  the phone's IP address).
- **Do not add tests unless asked.**

## Building

```sh
./gradlew assembleDebug
./gradlew assembleRelease      # R8-minified, signed with Hihu's release key
adb install -r app/build/outputs/apk/release/app-release.apk
```

`scripts/uitest.py` drives Hihu over adb and checks the main flows (Settings groups, playlists,
sorting, removing songs, undoing a deletion, Home, Explore, Downloads, search, the equalizer,
lyrics buttons, kanji in Latin letters, the queue, chapters, jump buttons, sleep at a chapter's end). It runs on the first
emulator by default; `--queue` adds the tests that replace the queue, `--list` shows them all.
Run it with `python -I` after a change, extend it when a flow is added, and test by hand only
what it cannot judge (how something sounds or looks). Hihu must be in English on the device.

Release builds are signed with Hihu's own key, `hihu.p12`, kept outside the repository; its path
and password are in `keystore.properties` (ignored, with `storeFile`, `storePassword`, `keyAlias`,
`keyPassword`). Without that file a release build comes out unsigned. Never print or commit either.
Debug builds use the machine's debug key under the package suffix `.debug`.

`local.properties` (ignored) holds `sdk.dir`. compileSdk is 37 because Compose 1.12 needs it;
minSdk is 29.

## Keeping up with YouTube

Streaming breaks when YouTube changes something, whatever account is signed in, as songs are always
streamed anonymously. Look for a new NewPipeExtractor release first: raise `newpipe` in
`gradle/libs.versions.toml`, and `nanojson` to the commit that release depends on. Then check on a
device that a song plays past its first minute, that skipping to a new song takes under a second,
and search, a broadcast, a long mix's chapters and a download. `HttpDownloader` counts on NewPipe
taking the streams as the visionOS client and on its request paths: check those on every update.
The second way, `YouTubeOtherClient`, is used only when NewPipe's fails for no fault of the song or
the connection. It is the only other client kept: on 2026-12-25 the others tried were cut off
after 1 MB (Android VR) or gave no URLs (iOS). Should YouTube retire its client version, bump or
replace it there.

## Code style

- Every type and every function whose behaviour is not obvious from its name carries a KDoc
  comment saying what it is for and what a caller has to know. One or two plain sentences.
- Two-arm boolean choices use `when (flag) { true -> …; false -> … }`. Return early.

## Versions

`versionName` in `app/build.gradle.kts` follows MAJOR.MINOR.PATCH and goes up with every change
that ships, by how big the change is: a fix or small tweak bumps PATCH (0.1.0 → 0.1.1), a new
feature bumps MINOR and resets PATCH (0.1.1 → 0.2.0), a change that breaks what users have (data,
sign-in, a removed feature) bumps MAJOR. `versionCode` goes up by one each time. A release on
GitHub is tagged `v<versionName>`.

## Commits

Conventional Commits: `type(scope): description`, imperative, lowercase, no trailing period.
Scopes: `app`, `views`, `state`, `music`, `local`, `youtube`, `router`, `ui`, `build`.
