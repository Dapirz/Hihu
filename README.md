# Hihu

A light music player for Android, for YouTube Music and the music files on your phone.

Built with Kotlin, Jetpack Compose and Media3. Material 3 colours follow your wallpaper.
Decoding is handed to the audio DSP when the phone supports it (except while the equalizer or
crossfade is on), so playback with the screen off costs less battery.

<p>
  <img src="docs/screenshots/home.png" width="14%" alt="Home">
  <img src="docs/screenshots/player.png" width="14%" alt="Player">
  <img src="docs/screenshots/lyrics.png" width="14%" alt="Synced lyrics">
  <img src="docs/screenshots/artist.png" width="14%" alt="Artist">
  <img src="docs/screenshots/queue.png" width="14%" alt="Queue">
  <img src="docs/screenshots/explore.png" width="14%" alt="Explore">
  <img src="docs/screenshots/sleep.png" width="14%" alt="Sleep timer">
</p>

## Status

Early. What works today:

- search YouTube Music for songs, videos, albums or artists, with suggestions as you type and
  more results as you scroll
- open an album or an artist and play or shuffle its songs, or start an artist's radio; album,
  artist and playlist pages show their cover across the top
- music videos play as audio only, so they cost no more data or battery than a song; in a
  playlist, a radio or the queue a music video plays as its album version, and the player
  switches between the song and the video
- live broadcasts, like 24/7 lofi radios, play too, as sound only, marked LIVE in place of a
  length; they cannot be downloaded
- browse the music files on your phone, and play or shuffle all of them
- mini player and full-screen player tinted by the cover, with seek, shuffle and repeat; the
  player shows the cover across the whole width, fading into the controls. Swipe either to
  change songs, pull the player down to close it, and turn the phone on its side for the cover
  beside the controls; a title too long for the mini player runs across it twice as the song plays.
  The mini player and the tabs sit together in one floating box, and the queue takes the
  colour of the song playing
- a sleep timer that pauses the music after 15 to 60 minutes, any length up to three hours, or
  at the end of the song, fading it out first, and the phone's own equalizer with its presets
  and a slider per band, kept apart for the speaker and each headset or pair of earbuds
- crossfade, off unless turned on: each song fades into the next over 3 to 12 seconds as it
  ends, while a skip still changes songs at once
- a stream that drops is tried again by itself, and waits for the network when the phone is
  offline
- a library of collections: favourites, downloads, the songs kept from streaming (they play
  without internet), your top 50 of the last 90 days, the files on your phone, history and
  statistics, with your playlists below
- favourites, your own playlists, play history, and a queue you can reorder that is still
  there after the app is closed; save the queue as a playlist, or clear what was played or what
  is coming up. A song added that is already queued moves rather than coming twice, and a song
  can be taken out of the history
- a "Play something new" button under Home's greeting plays songs new to you in a random order,
  from the radios of a few songs you hearted or played, leaving out what you already know
- hide a song you don't want to hear, or every song by an artist: they leave the queue and stay
  out of radios and Home
- song info from a song's menu: where it plays from, its format, and how much volume
  normalization turns it down
- start a radio from any song, and share a song's YouTube Music link
- paste a YouTube or YouTube Music link into search to find that song or open that playlist,
  or search YouTube Music's playlists by name
- sort favourites, downloads and the files on your phone by date added, title or artist, and
  playlists by date, name or size; Hihu warns before adding a song a playlist already has
- hold a song to select several, then queue, add to a playlist, download or hide them at once
- import a public Spotify playlist or album: Hihu finds each song on YouTube Music and lists
  the ones it could not find, or that may be another version (Spotify gives the first 100 songs
  without signing in)
- search within your library: favourites, playlists, downloads, history and the files on
  your phone, with or without accents
- a Home tab with rows made from your own history (keep listening, the albums and playlists
  played lately, on repeat, forgotten
  favourites, similar to the artist you play most, new releases from the artists you play) and YouTube Music's home shelves, no account needed
- an Explore tab like YouTube Music's: moods and genres, new albums and music videos, and
  what is trending in your country, from YouTube Music's charts. The moods also sit as chips
  on Home, and above your past searches in Search
- download songs from YouTube Music and play them with no connection, in a quality of their
  own; optionally, every song you heart is downloaded, over Wi-Fi only or on mobile data too.
  A whole album, an artist's songs or a playlist downloads from its page's menu.
  Downloads stay inside Hihu and are listed in the library and in settings. A downloaded song
  keeps its cover and lyrics for offline too, each switchable in settings, and a playlist can be
  kept downloaded, so songs added to it later download on Wi-Fi as well
- long tracks, like hour-long mixes, carry on where you left them when you play them again
- synced lyrics that follow the song, from YouTube Music, timed to the very recording, or else
  from LRCLIB; tap a line to jump to it, move the timing, and make the text larger or smaller.
  Lyrics in another script, like Korean, Japanese kana, Chinese or Cyrillic, can show Latin
  letters under each line, worked out on the phone. Breaks with no singing show as dots. Copy
  or share the lyrics as text, and keep the screen on while they are open
- the player shows how the song is coded and the quality it streams in, like "Opus · High";
  tap it to play just that song in another quality
- volume normalization (off by default): songs mastered louder than YouTube's usual level are
  turned down
- optionally, skip the silent stretches inside a song, pause when the media volume goes down
  to zero (and play on when it comes up), and stop the music when Hihu is swiped away
- light or dark theme, pure black for AMOLED screens, a colour of your choice or, optionally,
  colours taken from the cover of the song playing, which change gently from song to song
- in English or Indonesian, following the phone's language, or picked for Hihu alone from
  Settings (Android 13 and newer); any other language shows English
- three streaming qualities, set apart for Wi-Fi and mobile data
- fits small windows, like Samsung's pop-up view over a game, by drawing everything smaller
- play faster or slower and higher or lower, from the player's menu
- listening stats in the library: your streak of days with music, time listened, and top songs
  and artists for the last week, month, year or all time, counted on the phone only
- songs played lately are kept on the phone, up to 200 MB, so playing them again uses no data
- notification, lockscreen and headset controls, with a heart to add the song to your
  favourites; a headset's play button picks up the last
  queue after Hihu was closed, and optionally a paused song carries on when headphones connect

- optionally, sign in to YouTube Music: your account's playlists, albums and artists in the
  library, Home and Explore as your account sees them, and hearts that are also liked on your
  account (likes made elsewhere stay out of Hihu's favourites)

## Privacy

Hihu has no analytics or crash reporting. Searching and playing talk to YouTube. Signing in
is optional: it happens on Google's own page, and the session stays on the phone, encrypted
with the Android Keystore, and goes only to YouTube Music. YouTube does not allow other apps to
sign in this way, so it could limit the account.
Opening the lyrics of a song asks YouTube Music first. When it has no timed lyrics, and for
the files on your phone, Hihu sends the song's title, artist and length to lrclib.net, and
nothing else. Lyrics are only looked up while they are on screen.
Importing a Spotify playlist opens its public page on open.spotify.com, with no account, and
looks for each song on YouTube Music.

## Install

Download `Hihu-<version>.apk` from the [latest release](../../releases/latest) and open it on
your phone; Android asks once to allow installing apps from your browser or file manager. Each
new release installs over the last one and keeps your favourites, playlists and downloads.

Hihu needs Android 10 or newer.

## Reporting a bug

Open an issue with the **Bug report** template. In Hihu, **Settings → About → Send log** shares
Hihu's own log from this run, with web addresses taken out, to paste into it.

## Build

```sh
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk, package app.hihu.debug
./gradlew assembleRelease      # signed only when keystore.properties names a key; see CLAUDE.md
```

The project needs JDK 17 and the Android SDK (`sdk.dir` in `local.properties`, or `ANDROID_HOME`).
Every push to `main` is built by GitHub Actions.

## Credits

The module layout and its rules follow [Sonora](https://github.com/sonorahq/sonora)
(GPL-3.0-or-later), a native desktop music client. Hihu shares no code with it.

YouTube Music search and streams come from
[NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) (GPL-3.0-or-later).

Synced lyrics come from YouTube Music and [LRCLIB](https://lrclib.net).

Spotify playlists are read from Spotify's public embed page; Hihu has no Spotify account and is not affiliated with Spotify.

Icons are [Material Icons](https://github.com/google/material-design-icons) (Apache 2.0).

## License

Copyright (C) 2026 Hihu contributors.

Hihu is free software, released under the [GNU General Public License version 3 or
later](LICENSE).

Hihu is an unofficial client. It is not affiliated with, endorsed by, or sponsored by Google
or YouTube.
