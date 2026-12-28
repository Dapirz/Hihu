<div align="center">

# Hihu

**A light music player for Android, for YouTube Music and the music on your phone.**

No ads, no account needed, no tracking. Just the music.

[![Latest release](https://img.shields.io/github/v/release/Dapirz/Hihu?label=release)](../../releases/latest)
![Android 10+](https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)
[![License: GPL v3](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)

<p>
  <img src="docs/screenshots/home.png" width="13%" alt="Home">
  <img src="docs/screenshots/player.png" width="13%" alt="Player">
  <img src="docs/screenshots/lyrics.png" width="13%" alt="Synced lyrics">
  <img src="docs/screenshots/artist.png" width="13%" alt="Artist">
  <img src="docs/screenshots/queue.png" width="13%" alt="Queue">
  <img src="docs/screenshots/explore.png" width="13%" alt="Explore">
  <img src="docs/screenshots/sleep.png" width="13%" alt="Sleep timer">
</p>

**[Download the latest APK](../../releases/latest)**

</div>

## Why Hihu

- **Light.** A small APK with no ad, analytics or image libraries. It opens in about a fifth
  of a second on a mid-range phone, and with the screen off, decoding is handed to the audio
  DSP when the phone supports it, so playback costs less battery.
- **Yours.** Favourites, playlists, history and stats live on the phone. Signing in is optional.
- **Offline when you want it.** Download songs, albums and playlists, and songs played lately
  are kept so playing them again uses no data.
- **Audio only.** Music videos play as sound, so they cost no more data or battery than a song.

Built with Kotlin, Jetpack Compose and Media3.

## Features

### Listening

- Mini player and full-screen player tinted by the cover, with seek, shuffle and repeat. The
  player shows the cover across the whole width, fading into the controls. Swipe either to
  change songs, pull the player down to close it, and turn the phone on its side for the cover
  beside the controls. A title too long for the mini player runs across it twice as the song plays.
- The mini player floats above the tabs, each in its own box, and the queue takes the colour of
  the song playing.
- A queue you can reorder that is still there after the app is closed. Save it as a playlist,
  or clear what was played or what is coming up. A song added that is already queued moves
  rather than coming twice, and a song can be taken out of the history.
- Crossfade, off unless turned on: each song fades into the next over 3 to 12 seconds as it
  ends, while a skip still changes songs at once.
- A sleep timer that pauses the music after 15 to 60 minutes, any length up to three hours, at
  the end of the song, or at the end of a chapter, fading it out first.
- Play faster or slower and higher or lower, from the player's menu.
- Long tracks, like hour-long mixes, carry on where you left them when you play them again,
  and get buttons to go 10 seconds back or ahead.
- Videos split into chapters, like mixes with a tracklist, show the chapter playing under the
  title; tap it to see them all and jump to one.
- Live broadcasts, like 24/7 lofi radios, play as sound only, marked LIVE in place of a length. They cannot be downloaded.
- A stream that drops is tried again by itself, and waits for the network when the phone is offline.
- A long title gets smaller letters and a third line in the player, and shows whole when tapped
  if it is still cut off.
- A home screen widget with the cover, title and previous, play and next, in the phone's colours.
  Resize it for a bigger cover; a narrow one keeps only play.
- Notification, lockscreen and headset controls, with a heart to add the song to your
  favourites. A headset's play button picks up the last queue after Hihu was closed, and
  optionally a paused song carries on when headphones connect.

### Sound

- The phone's own equalizer with its presets and a slider per band, kept apart for the speaker
  and each headset or pair of earbuds.
- Volume normalization (off by default): songs mastered louder than YouTube's usual level are
  turned down. Song info, from a song's menu, shows where it plays from, its format and how
  much it is turned down.
- The player shows how the song is coded and the quality it streams in, like "Opus · High".
  Tap it to play just that song in another quality. Three streaming qualities, set apart for
  Wi-Fi and mobile data.
- Optionally, skip the silent stretches inside a song and pause when the media volume goes down to
  zero (and play on when it comes up). Swiping Hihu away stops the music unless you turn that off.

### Finding music

- Search YouTube Music for songs, videos, albums or artists, with suggestions as you type and
  more results as you scroll. Paste a YouTube or YouTube Music link to find that song or open
  that playlist, or search YouTube Music's playlists by name.
- A Home tab with rows made from your own history (keep listening, the albums and playlists
  played lately, on repeat, forgotten favourites, similar to the artist you play most, new
  releases from the artists you play) and YouTube Music's home shelves, no account needed.
- **Play something new**, under Home's greeting, plays songs new to you in a random order, from
  the radios of a few songs you hearted or played, leaving out what you already know.
- Open YouTube and YouTube Music links straight from other apps, by tapping or sharing them: a song
  plays with its radio, a playlist or album opens its page. From Android 12 on, allow the links once
  in Settings.
- An Explore tab: moods and genres, new albums and music videos, and what is trending in your
  country, from YouTube Music's charts. The moods also sit as chips on Home and in Search.
- Open an album or an artist and play or shuffle its songs, or start a radio from any artist or
  song. Share a song's YouTube Music link.
- In a playlist, a radio or the queue, a music video plays as its album version, and the player
  switches between the song and the video.
- Hide a song you don't want to hear, or every song by an artist: they leave the queue and stay
  out of radios and Home.
- Import a public Spotify playlist or album: Hihu finds each song on YouTube Music and lists the
  ones it could not find, or that may be another version (Spotify gives the first 100 songs
  without signing in).

### Your library

- Favourites, downloads, the songs kept from streaming, your top 50 of the last 90 days, the
  files on your phone, history and statistics, with your playlists below.
- Listening stats: your streak of days with music, time listened, and top songs and artists for
  the last week, month, year or all time, counted on the phone only.
- Sort favourites, downloads and the files on your phone by date added, title or artist, and
  playlists by date, name or size. Sort a playlist's songs by title or artist, or turn them
  around. Hihu warns before adding a song a playlist already has.
- Hold a song to select several, then queue, add to a playlist, download or hide them at once,
  or take them out of the playlist they are in. Hold a playlist to delete several at once, or
  rename or delete one from its menu; a deletion can be undone for a few seconds.
- Back up your playlists, favourites, history, statistics and settings to one file, and restore it
  on this phone or another. Restoring adds to what is there and puts the file's
  settings in place. Downloads and the sign-in are not in it. You can have one saved by itself
  once a week, as you open Hihu; the 4 newest of those are kept.
- Search within your library, with or without accents.
- Browse the music files on your phone, and play or shuffle all of them.

### Offline

- Download songs from YouTube Music in a quality of their own and play them with no connection.
  A whole album, an artist's songs or a playlist downloads from its page's menu.
- Optionally, every song you heart is downloaded, over Wi-Fi only or on mobile data too, and a
  playlist can be kept downloaded, so songs added to it later download on Wi-Fi as well.
- A downloaded song keeps its cover, lyrics and chapters for offline too. Downloads stay inside Hihu.
- Songs played lately are kept on the phone, up to 200 MB, so playing them again uses no data.

### Lyrics

- Synced lyrics that follow the song, each word filling with colour as it is sung when LRCLIB has
  the words timed, else line by line from YouTube Music or LRCLIB. Word by word can be turned off
  in Settings. Tap a line to jump to it, move the timing, and make the text larger or smaller.
- Lyrics in another script, like Korean, Japanese, Chinese or Cyrillic, can show Latin letters
  under each line, worked out on the phone. Japanese is read word by word, kanji included, with a
  13 MB dictionary fetched the first time Japanese lyrics show. Breaks with no singing show as dots.
- Copy or share the lyrics as text, and keep the screen on while they are open.

### Look and feel

- Light or dark theme, pure black for AMOLED screens, and Material 3 colours from your
  wallpaper, a colour of your choice or, optionally, the cover of the song playing, changing
  gently from song to song. A black-and-white cover gives a grey theme.
- In English or Indonesian, following the phone's language, or picked for Hihu alone from
  Settings (Android 13 and newer). Any other language shows English.
- A plainer player if you like: the jump, sleep timer, equalizer, Latin letters and lyrics
  timing buttons can each be hidden in Settings.
- Home tells you when a new version is out, with a link to it. Hihu downloads nothing by itself, and
  this can be turned off in Settings.
- Fits small windows, like Samsung's pop-up view over a game, by drawing everything smaller.

### Your account (optional)

- Sign in to YouTube Music for your account's playlists, albums and artists in the library,
  Home and Explore as your account sees them, and hearts that are also liked on your account
  (likes made elsewhere stay out of Hihu's favourites).

## Privacy

Hihu has no analytics or crash reporting. It keeps a log of today and yesterday on the phone: what
the app did, errors, and when music played or stopped, not which songs. It leaves the phone only
when you share it. Searching and playing talk to YouTube. Signing in
is optional: it happens on Google's own page, and the session stays on the phone, encrypted
with the Android Keystore, and goes only to YouTube Music. YouTube does not allow other apps to
sign in this way, so it could limit the account.
Opening the lyrics of a song from YouTube asks YouTube Music. For every song, files on your phone
too, Hihu also sends the title, artist, album and length to lrclib.net, and nothing else, to find
when each word is sung. With "Word by word" off in Settings it does so only for files on your phone
and songs YouTube Music has no timed lyrics for. Lyrics are only looked up while they are on
screen, or when a song is downloaded, to keep them with it.
Once a day while it is open, Hihu asks GitHub for its latest release, to tell you about new
versions. Nothing about you or your phone is sent, though GitHub sees your IP address, as any
website does. "Tell me about new versions" in Settings turns it off.
Importing a Spotify playlist opens its public page on open.spotify.com, with no account, and
looks for each song on YouTube Music.
A backup is a readable file with your playlists, history and searches in it, saved in your
phone's Download/Hihu folder and nowhere else. The YouTube Music session is never part of it.
Backups are saved only when you tap "Back up", unless you choose automatic ones in Settings.

## Install

Download `Hihu-<version>.apk` from the [latest release](../../releases/latest) and open it on
your phone; Android asks once to allow installing apps from your browser or file manager. Each
new release installs over the last one and keeps your favourites, playlists and downloads.

Hihu needs Android 10 or newer.

## Reporting a bug

When no song from YouTube plays, search finds nothing, or songs stop after about a minute, YouTube
has most likely changed something: try the [latest release](../../releases/latest) first. The files
on your phone and your downloads keep playing.

Open an issue with the **Bug report** template. In Hihu, **Settings → About → Send log** shares
Hihu's log of today and yesterday, with web addresses taken out, to paste into it. It holds why
Android closed Hihu lately (Android 11 and up), a short record of songs that would not load (the
error and the network, not which song) and the system's lines about this run.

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
