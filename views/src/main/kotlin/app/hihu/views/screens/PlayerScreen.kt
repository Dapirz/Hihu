package app.hihu.views.screens

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.background
import androidx.compose.material3.FilledIconButton
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import app.hihu.state.SleepTimer
import app.hihu.state.SoundEffects
import app.hihu.views.chrome.SleepSheet
import app.hihu.views.chrome.EqualizerSheet
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.hihu.state.NowPlaying
import app.hihu.state.Playback
import app.hihu.state.Repeat
import app.hihu.state.SongChapters
import app.hihu.state.SongLyrics
import app.hihu.views.chrome.ChaptersSheet
import app.hihu.state.StreamQuality
import app.hihu.views.chrome.SpeedSheet
import app.hihu.views.chrome.InfoItem
import app.hihu.views.chrome.HideArtistItems
import app.hihu.music.AudioQuality
import app.hihu.views.shared.LocalSongBadges
import app.hihu.views.shared.RowBadge
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.draw.clip
import app.hihu.state.Preferences
import androidx.compose.runtime.saveable.rememberSaveable
import app.hihu.ui.CoverColors
import app.hihu.ui.DarkSystemBars
import app.hihu.ui.HihuTheme
import app.hihu.ui.Icons
import app.hihu.views.R
import app.hihu.views.chrome.DownloadItems
import app.hihu.views.chrome.HideItem
import app.hihu.views.chrome.RadioItem
import app.hihu.views.chrome.ShareItem
import app.hihu.views.chrome.LocalSongActions
import app.hihu.views.chrome.MenuItem
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hihu.ui.Motion
import app.hihu.views.shared.Artwork
import app.hihu.views.shared.LocalCoverTransition
import app.hihu.views.shared.swipeToSkip
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import app.hihu.views.shared.fadeToBottom
import app.hihu.views.shared.nowPlayingCover
import app.hihu.views.shared.formatDuration
import app.hihu.views.shared.rememberCoverColors
import app.hihu.views.shared.troubleMessage

/**
 * The full-screen now-playing view. The background runs from near-black into the cover's
 * colour; below the cover sit the titles, the seek bar and the transport row. Dragging the view
 * down closes it, and swiping the cover sideways skips to the next or previous song.
 */
@Composable
fun PlayerScreen(
    now: NowPlaying,
    playback: Playback,
    lyrics: SongLyrics,
    chapters: SongChapters,
    preferences: Preferences,
    streamQuality: StreamQuality,
    sleepTimer: SleepTimer,
    soundEffects: SoundEffects,
    onClose: () -> Unit,
    onQueue: () -> Unit,
) {
    val m = HihuTheme.metrics
    var showLyrics by rememberSaveable { mutableStateOf(false) }
    var sleeping by rememberSaveable { mutableStateOf(false) }
    var equalizing by rememberSaveable { mutableStateOf(false) }
    // The song whose chapters are listed, so the list does not open by itself on the next song.
    var listingChaptersOf by rememberSaveable { mutableStateOf<String?>(null) }
    // Chapters are only looked for while the player shows.
    DisposableEffect(chapters) {
        chapters.setVisible(true)
        onDispose { chapters.setVisible(false) }
    }
    val chaptersNow by chapters.state.collectAsStateWithLifecycle()
    val chapterList = chaptersNow.chapters.takeIf { chaptersNow.songId == now.songId && !now.live }.orEmpty()
    val chapterIndex = if (chapterList.isEmpty()) -1 else chaptersNow.indexAt(now.positionMs)
    if (listingChaptersOf == now.songId && chapterList.isNotEmpty()) {
        ChaptersSheet(chapterList, chapterIndex, onSeek = playback::seekTo, onDismiss = { listingChaptersOf = null })
    }
    if (sleeping) {
        val song = now.songId
        val endOfChapter = when (chapterIndex >= 0 && song != null) {
            // The last chapter ends with the song, which the end of the song already stops at.
            true -> when (chapterIndex == chapterList.lastIndex) {
                true -> sleepTimer::endOfSong
                false -> { { sleepTimer.endOfChapter(song, chaptersNow.endOf(chapterIndex, now.durationMs)) } }
            }
            false -> null
        }
        SleepSheet(sleepTimer, endOfChapter, onDismiss = { sleeping = false })
    }
    if (equalizing) EqualizerSheet(soundEffects, onDismiss = { equalizing = false })
    val colors = rememberCoverColors(now.artworkUri)
    DarkSystemBars()
    // The version switch shows here, so the playing track's other version is looked up meanwhile.
    DisposableEffect(playback) { onDispose(playback.watchVersions()) }
    val background = Brush.verticalGradient(listOf(colors.base, colors.tint))
    val close by rememberUpdatedState(onClose)
    // How far the view is dragged down; it follows the finger at half the distance.
    var pulled by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val settling = remember { arrayOfNulls<Job>(1) }
    // Let go: far enough down it closes, sliding on from where it is, else it springs back up.
    fun letGo(limit: Float) {
        settling[0]?.cancel()
        when (pulled > limit) {
            true -> close()
            false -> settling[0] = scope.launch { animate(pulled, 0f, animationSpec = Motion.settle(Motion.PIXEL)) { value, _ -> pulled = value } }
        }
    }
    // Opened again before it was gone, it comes back up from there.
    val staying = LocalCoverTransition.current?.side?.transition?.targetState != EnterExitState.PostExit
    LaunchedEffect(staying) { if (staying && pulled > 0f) letGo(Float.MAX_VALUE) }
    val limit = with(LocalDensity.current) { m.swipeDistance.toPx() }
    // The lyrics list keeps every drag for itself; what it does not use at its top pulls the view
    // down here, so it closes from over the lyrics too.
    val pullThrough = remember(limit) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (pulled <= 0f || available.y >= 0f) return Offset.Zero
                // Caught while it springs back: the finger has it again.
                settling[0]?.cancel()
                val used = maxOf(available.y, -pulled)
                pulled += used
                return Offset(0f, used)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
                settling[0]?.cancel()
                pulled += available.y
                return Offset(0f, available.y)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (pulled <= 0f) return Velocity.Zero
                letGo(limit)
                return available
            }
        }
    }
    val sleepOn = sleepTimer.endsAt.collectAsStateWithLifecycle().value != null ||
        sleepTimer.atEndOfSong.collectAsStateWithLifecycle().value ||
        sleepTimer.atChapterEnd.collectAsStateWithLifecycle().value != null
    val hasEqualizer = soundEffects.info.collectAsStateWithLifecycle().value != null
    val jumps = now.isLong && preferences.jumpButtons.collectAsStateWithLifecycle().value
    // A running timer keeps its button, so it can still be turned off.
    val showSleep = preferences.sleepButton.collectAsStateWithLifecycle().value || sleepOn
    val showEqualizer = hasEqualizer && preferences.equalizerButton.collectAsStateWithLifecycle().value
    val equalizerOn by soundEffects.on.collectAsStateWithLifecycle()

    // The buttons along the top: close, then the video switch and the menu.
    val topBar: @Composable (Boolean) -> Unit = { floating ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TopButton(floating, colors) {
                IconButton(onClick = onClose) {
                    Icon(painterResource(Icons.collapse), stringResource(R.string.close_player), Modifier.size(m.iconLg))
                }
            }
            Box(Modifier.weight(1f))
            if (now.versions != null) TopButton(floating, colors) { VersionButton(now, playback) }
            // A short window has no room for a row under the controls; its buttons stay up here.
            if (m.compact) {
                if (!now.live) LyricsButton(showLyrics, colors) { showLyrics = !showLyrics }
                QueueButton(onQueue)
                if (showSleep) ToolButton(Icons.sleep, R.string.sleep_title, sleepOn, colors) { sleeping = true }
                if (showEqualizer && !now.live) ToolButton(Icons.equalizer, R.string.equalizer_title, equalizerOn, colors) { equalizing = true }
            }
            TopButton(floating, colors, Modifier.padding(start = m.gapSm)) { SongMenu(now, preferences) }
        }
    }
    // The lyrics, when they show, or the cover at [side], which a sideways swipe skips.
    val stage: @Composable (Modifier, Dp, Dp, Alignment) -> Unit = { modifier, side, radius, align ->
        // A broadcast has no lyrics to follow.
        Crossfade(showLyrics && !now.live, modifier, Motion.fade(), label = "lyrics or cover") { lyricsShown ->
            when (lyricsShown) {
                true -> LyricsPane(lyrics, preferences, now, colors, onSeek = playback::seekTo)
                false -> Box(Modifier.fillMaxSize(), contentAlignment = align) {
                    Box(Modifier.swipeToSkip(now, playback::previous, playback::next)) {
                        Artwork(now.artworkUri, side, Modifier.nowPlayingCover(), radius = radius)
                    }
                }
            }
        }
    }
    val controls: @Composable () -> Unit = {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(top = if (m.compact) m.gapSm else m.gapLg),
        ) {
            Column(Modifier.weight(1f)) {
                SongTitle(now.title)
                ArtistName(now, colors)
            }
            FavoriteButton(now, colors)
        }
        chapterList.getOrNull(chapterIndex)?.let { chapter ->
            ChapterLine(chapter.title, colors) { listingChaptersOf = now.songId }
        }
        when (now.live) {
            true -> LiveLabel(colors)
            false -> SeekBar(now, streamQuality, colors, onSeek = playback::seekTo)
        }
        Transport(now, playback, colors)
        if (!m.compact) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = m.gapLg),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // A long track gets jumps back and ahead at the ends of this row, out of the way.
                if (jumps) JumpButton(Icons.replay10, R.string.replay_10, colors) { playback.seekBy(-JUMP_MS) }
                if (!now.live) LyricsButton(showLyrics, colors) { showLyrics = !showLyrics }
                QueueButton(onQueue)
                if (showSleep) ToolButton(Icons.sleep, R.string.sleep_title, sleepOn, colors) { sleeping = true }
                if (showEqualizer && !now.live) ToolButton(Icons.equalizer, R.string.equalizer_title, equalizerOn, colors) { equalizing = true }
                if (jumps) JumpButton(Icons.forward10, R.string.forward_10, colors) { playback.seekBy(JUMP_MS) }
            }
        }
    }

    CompositionLocalProvider(LocalContentColor provides colors.content) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { translationY = pulled.coerceAtLeast(0f) * PULL_FOLLOW }
                .background(background)
                .nestedScroll(pullThrough)
                .pointerInput(Unit) {
                    val limit = m.swipeDistance.toPx()
                    detectVerticalDragGestures(
                        onDragStart = { settling[0]?.cancel() },
                        onDragEnd = { letGo(limit) },
                        onDragCancel = { letGo(Float.MAX_VALUE) },
                    ) { _, dy -> pulled = (pulled + dy).coerceAtLeast(0f) }
                },
        ) {
            val wide = maxWidth > maxHeight && maxWidth >= m.twoColumnMin
            when (wide || m.compact) {
                // Wider than tall, a phone on its side or a tablet, or a short window: the cover
                // sits inside the margins, beside the controls when there is room.
                true -> Column(
                    Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = m.gapXl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    topBar(false)
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        val halfSide = minOf(maxWidth / 2, maxHeight, m.playerArtworkMax)
                        when (wide) {
                            true -> Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                                stage(Modifier.weight(1f).fillMaxHeight(), halfSide, m.radiusLg, Alignment.Center)
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                    modifier = Modifier.weight(1f).fillMaxHeight().padding(start = m.gapXl),
                                ) { controls() }
                            }
                            // The cover gets what the controls leave, so it is sized from that room
                            // and never cut.
                            false -> Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                                    val fit = minOf(maxWidth, maxHeight, m.playerArtworkMax)
                                    stage(Modifier.fillMaxSize(), fit, m.radiusLg, Alignment.Center)
                                }
                                controls()
                            }
                        }
                    }
                }
                // Upright: the cover fills the width from the very top and fades into the colours
                // below, with the top buttons floating on it.
                false -> {
                    val cover = maxWidth
                    // The cover's box is never taller than the cover, so the fade ends where the cover
                    // does; the room left over goes between it and the controls.
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                        when (showLyrics && !now.live) {
                            true -> stage(
                                Modifier.weight(1f).fillMaxWidth().statusBarsPadding().padding(top = m.playerTopButton + m.gapSm, start = m.gapXl, end = m.gapXl),
                                cover,
                                m.none,
                                Alignment.TopCenter,
                            )
                            false -> stage(
                                Modifier
                                    .weight(1f, fill = false)
                                    .heightIn(max = cover)
                                    .fillMaxWidth()
                                    .clipToBounds()
                                    .fadeToBottom(),
                                cover,
                                m.none,
                                Alignment.TopCenter,
                            )
                        }
                        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = m.gapXl)) { controls() }
                    }
                    Box(Modifier.statusBarsPadding().padding(horizontal = m.gapLg, vertical = m.gapSm)) { topBar(true) }
                }
            }
        }
    }
}

/** A top button of the player; over the cover it sits on a dim circle, so it shows on any picture. */
@Composable
private fun TopButton(floating: Boolean, colors: CoverColors, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val m = HihuTheme.metrics
    when (floating) {
        true -> Box(
            modifier.size(m.playerTopButton).clip(CircleShape).background(colors.base.copy(alpha = TOP_BUTTON_ALPHA)),
            contentAlignment = Alignment.Center,
        ) { content() }
        false -> Box(modifier) { content() }
    }
}

/** A button in the row under the controls, lit while what it opens is on. */
@Composable
private fun ToolButton(icon: Int, label: Int, on: Boolean, colors: CoverColors, onClick: () -> Unit) {
    val m = HihuTheme.metrics
    val state = stringResource(if (on) R.string.state_on else R.string.state_off)
    IconButton(onClick = onClick, modifier = Modifier.semantics { stateDescription = state }) {
        Icon(
            painterResource(icon),
            stringResource(label),
            tint = if (on) colors.content else colors.contentMuted,
            modifier = Modifier.size(m.iconMd),
        )
    }
}

/** Jumps back or ahead in a long track by a few seconds. */
@Composable
private fun JumpButton(icon: Int, label: Int, colors: CoverColors, onClick: () -> Unit) {
    val m = HihuTheme.metrics
    IconButton(onClick = onClick) {
        Icon(painterResource(icon), stringResource(label), tint = colors.contentMuted, modifier = Modifier.size(m.iconMd))
    }
}

/**
 * The title of the song playing. A long one gets smaller letters, and a third line, in the same
 * room; one cut off even then shows whole when tapped, and short again when tapped once more.
 */
@Composable
private fun SongTitle(title: String) {
    val m = HihuTheme.metrics
    val style = when (m.compact) {
        true -> MaterialTheme.typography.titleMedium
        false -> MaterialTheme.typography.headlineSmall
    }.copy(fontWeight = FontWeight.Bold, lineHeight = TITLE_LINE)
    var whole by remember(title) { mutableStateOf(false) }
    var cut by remember(title) { mutableStateOf(false) }
    val label = stringResource(if (whole) R.string.title_less else R.string.title_whole)
    val tap = when (whole || cut) {
        true -> Modifier.clip(RoundedCornerShape(m.radiusSm)).clickable(onClickLabel = label) { whole = !whole }
        false -> Modifier
    }
    when {
        whole -> Text(title, tap, style = if (m.compact) style else style.copy(fontSize = style.fontSize * TITLE_SHRINK))
        // Too little room there for a third line, and the letters are small already.
        m.compact -> Text(
            title,
            tap,
            style = style,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { cut = it.hasVisualOverflow || it.isLineEllipsized(it.lineCount - 1) },
        )
        else -> {
            // The room of two lines at full size, which three of the smallest mostly fit in as well;
            // with large text set on the phone small letters grow more than big ones, and need more. A pixel a line is for rounding.
            val room = with(LocalDensity.current) {
                maxOf(style.fontSize.toDp() * 2, (style.fontSize * TITLE_SHRINK).toDp() * 3) * TITLE_LINE.value + 3.toDp()
            }
            Text(
                title,
                tap.heightIn(max = room),
                style = style,
                autoSize = TextAutoSize.StepBased(style.fontSize * TITLE_SHRINK, style.fontSize, TITLE_STEP),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { cut = it.hasVisualOverflow || it.isLineEllipsized(it.lineCount - 1) },
            )
        }
    }
}

/**
 * The chapter playing, under the titles of a track that has chapters; tapping it lists them all.
 */
@Composable
private fun ChapterLine(title: String, colors: CoverColors, onOpen: () -> Unit) {
    val m = HihuTheme.metrics
    val label = stringResource(R.string.chapters_open, title)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(top = m.gapSm)
            .clip(RoundedCornerShape(m.radiusSm))
            .clickable(onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = label }
            .padding(vertical = m.gapXs),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(
            painterResource(Icons.expandMore),
            null,
            tint = colors.contentMuted,
            modifier = Modifier.padding(start = m.gapXs).size(m.iconSm),
        )
    }
}

/** In place of the seek bar while a live broadcast plays: it has no length to move along. */
@Composable
private fun LiveLabel(colors: CoverColors) {
    val m = HihuTheme.metrics
    // A tag in the cover's own colours, which stays readable on any cover.
    Row(Modifier.fillMaxWidth().padding(top = if (m.compact) m.gapXs else m.gapXl, bottom = m.gapSm)) {
        Text(
            stringResource(R.string.live),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = colors.base,
            modifier = Modifier
                .background(colors.content, RoundedCornerShape(m.radiusSm))
                .padding(horizontal = m.gapSm, vertical = m.gapXs),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeekBar(now: NowPlaying, streamQuality: StreamQuality, colors: CoverColors, onSeek: (Long) -> Unit) {
    val m = HihuTheme.metrics
    // While the thumb is held the slider shows the drag position instead of the live one. A new
    // song starts with none, so a hold that outlived the old song cannot seek in the new one.
    var dragging by remember(now.songId) { mutableStateOf<Float?>(null) }
    val position = dragging ?: now.positionMs.toFloat()
    val duration = now.durationMs.toFloat().coerceAtLeast(1f)
    val label = stringResource(R.string.seek)
    // The track thickens while the thumb is held, so the finger sees what it moves.
    val track by animateDpAsState(if (dragging != null) m.seekTrackActive else m.seekTrack, label = "seek track")
    val sliderColors = SliderDefaults.colors(
        thumbColor = colors.content,
        activeTrackColor = colors.content,
        inactiveTrackColor = colors.contentMuted.copy(alpha = m.seekTrackAlpha),
    )

    Column(Modifier.fillMaxWidth().padding(top = if (m.compact) m.gapXs else m.gapXl)) {
        Slider(
            value = position.coerceIn(0f, duration),
            onValueChange = { dragging = it },
            onValueChangeFinished = {
                dragging?.let { onSeek(it.toLong()) }
                dragging = null
            },
            valueRange = 0f..duration,
            // With no length known yet, touching it could only seek to the start.
            enabled = now.durationMs > 0,
            colors = sliderColors,
            // A thin line with a round thumb, rather than Material's thick track and bar thumb.
            thumb = {
                Box(Modifier.size(m.seekThumb).background(colors.content, CircleShape))
            },
            track = { state ->
                SliderDefaults.Track(
                    sliderState = state,
                    colors = sliderColors,
                    drawStopIndicator = null,
                    thumbTrackGapSize = m.none,
                    trackInsideCornerSize = m.none,
                    modifier = Modifier.height(track),
                )
            },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatDuration(position.toLong()), style = MaterialTheme.typography.labelMedium, color = colors.contentMuted)
            FormatLabel(now, streamQuality, colors)
            Text(formatDuration(now.durationMs), style = MaterialTheme.typography.labelMedium, color = colors.contentMuted)
        }
    }
}

/**
 * How the song is coded, as the player reads it, and for a streamed song the quality it opened
 * in: "Opus · High". Tapping a streamed song's label picks another quality for it alone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FormatLabel(now: NowPlaying, streamQuality: StreamQuality, colors: CoverColors) {
    val m = HihuTheme.metrics
    val opened by streamQuality.opened.collectAsStateWithLifecycle()
    val downloaded = now.songId?.let { LocalSongBadges.current[it] } == RowBadge.Downloaded
    // A download, a file on the phone or a broadcast has no quality to pick.
    val quality = now.song?.uri?.let(opened::get)?.takeUnless { now.live || downloaded }
    val format = now.format
    var picking by remember { mutableStateOf(false) }
    val text = when {
        format != null && quality != null -> stringResource(R.string.stream_format_quality, format.codec, stringResource(quality.label))
        quality != null -> stringResource(quality.label)
        format == null -> return
        else -> when (val kbps = format.kbps) {
            null -> format.codec
            else -> stringResource(R.string.stream_format, format.codec, kbps)
        }
    }
    val change = stringResource(R.string.stream_quality_change)
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = colors.contentMuted,
        modifier = when (quality) {
            null -> Modifier
            else -> Modifier
                .clip(RoundedCornerShape(m.radiusSm))
                .clickable(onClickLabel = change, role = Role.Button) { picking = true }
                .padding(horizontal = m.gapSm)
        },
    )
    if (picking && quality != null) {
        ModalBottomSheet(onDismissRequest = { picking = false }) {
            Text(
                stringResource(R.string.stream_quality_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = m.gapXl),
            )
            Text(
                stringResource(R.string.stream_quality_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = m.gapXl, vertical = m.gapSm),
            )
            Column(Modifier.selectableGroup().padding(bottom = m.gapXl)) {
                AudioQuality.entries.forEach { option ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = option == quality, role = Role.RadioButton) {
                                picking = false
                                if (option != quality) streamQuality.choose(option)
                            }
                            .padding(horizontal = m.gapLg, vertical = m.gapSm),
                    ) {
                        RadioButton(selected = option == quality, onClick = null)
                        Column(Modifier.padding(start = m.gapMd)) {
                            Text(stringResource(option.label), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                stringResource(option.detail),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The name Settings give this quality. */
private val AudioQuality.label: Int
    get() = when (this) {
        AudioQuality.High -> R.string.quality_high
        AudioQuality.Normal -> R.string.quality_normal
        AudioQuality.DataSaver -> R.string.quality_saver
    }

/** The line Settings show under this quality. */
private val AudioQuality.detail: Int
    get() = when (this) {
        AudioQuality.High -> R.string.quality_high_detail
        AudioQuality.Normal -> R.string.quality_normal_detail
        AudioQuality.DataSaver -> R.string.quality_saver_detail
    }

@Composable
private fun Transport(now: NowPlaying, playback: Playback, colors: CoverColors) {
    val m = HihuTheme.metrics
    val toggled = IconButtonDefaults.iconButtonColors(contentColor = colors.content, disabledContentColor = colors.contentMuted)
    val idle = IconButtonDefaults.iconButtonColors(contentColor = colors.contentMuted, disabledContentColor = colors.contentMuted)
    val on = stringResource(R.string.state_on)
    val off = stringResource(R.string.state_off)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth().padding(
            top = if (m.compact) m.none else m.gapLg,
            bottom = if (m.compact) m.gapSm else m.gapMd,
        ),
    ) {
        IconButton(
            onClick = playback::toggleShuffle,
            colors = if (now.shuffle) toggled else idle,
            modifier = Modifier.semantics { stateDescription = if (now.shuffle) on else off },
        ) {
            Icon(painterResource(Icons.shuffle), stringResource(R.string.shuffle), Modifier.size(m.iconMd))
        }
        IconButton(onClick = playback::previous, enabled = now.hasPrevious, colors = toggled) {
            Icon(painterResource(Icons.previous), stringResource(R.string.previous), Modifier.size(if (m.compact) m.iconLg else m.iconXl))
        }
        // Play is the one filled button, in the cover's text colour, so the thumb finds it at once.
        FilledIconButton(
            onClick = playback::toggle,
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = colors.content, contentColor = colors.base),
            modifier = Modifier.size(m.playButton),
        ) {
            val (icon, label) = when (now.showsPause) {
                true -> Icons.pause to R.string.pause
                false -> Icons.play to R.string.play
            }
            Icon(painterResource(icon), stringResource(label), Modifier.size(m.playButton * m.playIconShare))
        }
        IconButton(onClick = playback::next, enabled = now.hasNext, colors = toggled) {
            Icon(painterResource(Icons.next), stringResource(R.string.next), Modifier.size(if (m.compact) m.iconLg else m.iconXl))
        }
        val (repeatIcon, repeatLabel) = when (now.repeat) {
            Repeat.Off -> Icons.repeat to R.string.repeat_off
            Repeat.All -> Icons.repeat to R.string.repeat_all
            Repeat.One -> Icons.repeatOne to R.string.repeat_one
        }
        IconButton(onClick = playback::cycleRepeat, colors = if (now.repeat == Repeat.Off) idle else toggled) {
            Icon(painterResource(repeatIcon), stringResource(repeatLabel), Modifier.size(m.iconMd))
        }
    }
}

/** More for the playing song: a radio from it, add it to a playlist, share, download, or never play it again. */
@Composable
private fun SongMenu(now: NowPlaying, preferences: Preferences) {
    val m = HihuTheme.metrics
    val actions = LocalSongActions.current
    val song = now.song ?: return
    var open by remember { mutableStateOf(false) }
    var tuning by remember { mutableStateOf(false) }
    if (tuning) SpeedSheet(preferences, onDismiss = { tuning = false })
    Box {
        IconButton(onClick = { open = true }) {
            Icon(painterResource(Icons.more), stringResource(R.string.more), Modifier.size(m.iconMd))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            RadioItem(song) { open = false }
            MenuItem(R.string.add_to_playlist) {
                open = false
                actions.pickPlaylist(listOf(song))
            }
            ShareItem(song) { open = false }
            // A broadcast cannot be kept: it has no end to download up to.
            if (!now.live) DownloadItems(song) { open = false }
            // A broadcast plays as it happens, at its own pace.
            if (!now.live) {
                MenuItem(R.string.speed_title) {
                    open = false
                    tuning = true
                }
            }
            InfoItem(song) { open = false }
            HideItem(song) { open = false }
            HideArtistItems(song) { open = false }
        }
    }
}

/** Shows or hides the lyrics in place of the cover; lit while they show. */
@Composable
private fun LyricsButton(showing: Boolean, colors: CoverColors, onToggle: () -> Unit) {
    val m = HihuTheme.metrics
    val state = stringResource(if (showing) R.string.state_on else R.string.state_off)
    IconButton(onClick = onToggle, modifier = Modifier.semantics { stateDescription = state }) {
        Icon(
            painterResource(Icons.lyrics),
            stringResource(R.string.lyrics),
            tint = if (showing) colors.content else colors.contentMuted,
            modifier = Modifier.size(m.iconMd),
        )
    }
}

@Composable
private fun QueueButton(onQueue: () -> Unit) {
    val m = HihuTheme.metrics
    IconButton(onClick = onQueue) {
        Icon(painterResource(Icons.queue), stringResource(R.string.queue), Modifier.size(m.iconMd))
    }
}

/**
 * The artists of what plays; a tap opens the artist's page, or with several artists, a menu of
 * them to pick from. While the song will not load, what goes on stands here instead.
 */
@Composable
private fun ArtistName(now: NowPlaying, colors: CoverColors) {
    val m = HihuTheme.metrics
    troubleMessage(now.trouble)?.let { message ->
        Text(
            message,
            style = MaterialTheme.typography.bodyLarge,
            color = colors.contentMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = m.gapXs).semantics { liveRegion = LiveRegionMode.Polite },
        )
        return
    }
    val actions = LocalSongActions.current
    val names = now.song?.let(actions.artists::names).orEmpty()
    var picking by remember { mutableStateOf(false) }
    val text: @Composable (Modifier) -> Unit = { modifier ->
        Text(
            now.artist ?: stringResource(R.string.unknown_artist),
            style = MaterialTheme.typography.bodyLarge,
            color = colors.contentMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier.padding(top = m.gapXs),
        )
    }
    if (names.isEmpty()) return text(Modifier)
    Box {
        text(
            Modifier.clickable(onClickLabel = stringResource(R.string.open_artist), role = Role.Button) {
                when (names.size == 1) {
                    true -> actions.openArtist(names.first())
                    false -> picking = true
                }
            },
        )
        DropdownMenu(expanded = picking, onDismissRequest = { picking = false }) {
            names.forEach { name ->
                DropdownMenuItem(
                    text = { Text(name) },
                    onClick = {
                        picking = false
                        actions.openArtist(name)
                    },
                )
            }
        }
    }
}

/** Switches between a song and its music video; shown only when both are known. */
@Composable
private fun VersionButton(now: NowPlaying, playback: Playback) {
    val m = HihuTheme.metrics
    if (now.versions == null) return
    val (icon, label) = when (now.isVideo) {
        true -> Icons.music to R.string.play_album_version
        false -> Icons.musicVideo to R.string.play_music_video
    }
    IconButton(onClick = playback::switchVersion) {
        Icon(painterResource(icon), stringResource(label), Modifier.size(m.iconMd))
    }
}

/** A heart that adds the playing song to the favourites, filled when it is one already. */
@Composable
private fun FavoriteButton(now: NowPlaying, colors: CoverColors) {
    val m = HihuTheme.metrics
    val actions = LocalSongActions.current
    val favorites by actions.favorites.ids.collectAsStateWithLifecycle()
    val song = now.song ?: return
    val isFavorite = song.id in favorites
    val on = stringResource(R.string.state_on)
    val off = stringResource(R.string.state_off)
    FilledIconButton(
        onClick = { actions.favorites.toggle(song) },
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = colors.content.copy(alpha = ROUND_BUTTON_ALPHA),
            contentColor = colors.content,
        ),
        modifier = Modifier.size(m.roundButton).semantics { stateDescription = if (isFavorite) on else off },
    ) {
        Icon(
            painterResource(if (isFavorite) Icons.favorite else Icons.favoriteBorder),
            stringResource(R.string.section_favorites),
            Modifier.size(m.iconMd),
        )
    }
}

private const val PULL_FOLLOW = 0.5f

// How far the jump buttons of a long track move it back and ahead, the same both ways.
private const val JUMP_MS = 10_000L

/** How dim the circle under a button over the cover is. */
private const val TOP_BUTTON_ALPHA = 0.45f

/** How strongly a round tonal button shows the cover's text colour behind its icon. */
private const val ROUND_BUTTON_ALPHA = 0.16f

/** How small a long title's letters get, as a share of their full size. Under two thirds, three lines fit in the room of two. */
private const val TITLE_SHRINK = 0.65f

/** How tall a line of the title is, as a share of its letters, so lines close up as these shrink. */
private val TITLE_LINE = 1.33.em

/** How finely the size of a long title is fitted. */
private val TITLE_STEP = 0.5.sp
