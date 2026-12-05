package com.pureplay.player.ui.player

import androidx.compose.foundation.background
import kotlinx.coroutines.delay
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.layout.layout
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.Canvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.SubcomposeAsyncImage
import com.pureplay.player.domain.model.ConnectionState
import com.pureplay.player.domain.model.RepeatMode
import com.pureplay.player.domain.model.ShuffleMode
import com.pureplay.player.domain.soundmode.SoundModeStatus
import com.pureplay.player.ui.components.AudioLabels
import com.pureplay.player.ui.components.EmbeddedArtwork
import com.pureplay.player.ui.theme.PureColors
import com.pureplay.player.ui.theme.PureIcons
import kotlin.math.abs

object PlayerTags {
    const val ARTWORK_REGION = "artwork_region"
    const val ARTWORK = "artwork"
    const val PLAYLIST_BUTTON = "open_playlist"
    const val PLAY_PAUSE = "play_pause"
    const val SHUFFLE = "shuffle"
    const val REPEAT = "repeat"
    const val NEXT = "next"
    const val PREVIOUS = "previous"
    const val PREVIOUS_FOLDER = "previous_folder"
    const val NEXT_FOLDER = "next_folder"
    const val FOLDERS = "folders"
    const val DEVICES = "devices"
    const val SEEK_BAR = "seek_bar"
    const val ELAPSED = "elapsed"
    const val QUALITY = "quality"
    const val SOUND_MODE = "sound_mode"
}

/** Main player. The playlist is a separate screen opened from the header's playlist icon. */
@Composable
fun PlayerScreen(
    state: PlayerUiState,
    actions: PlayerActions,
    modifier: Modifier = Modifier,
    artworkContent: (@Composable (Modifier) -> Unit)? = null,
    volumeOverlay: VolumeOverlayState = VolumeOverlayState(),
) {
    Column(
        modifier
            .fillMaxSize()
            .background(PureColors.Background)
            .safeDrawingPadding()
            .padding(horizontal = 16.dp),
    ) {
        // Position ticks (2/s locally, 1/s on the receiver) only concern the seek bar. Everything else
        // gets an instance that changes only when something other than the position changes, so the
        // artwork, header, track info and controls are skipped on ticks.
        val tickFree = state.copy(positionMs = 0)
        val stable = remember(tickFree) { tickFree }
        Header(stable, actions)
        // Three sections: fixed header, flexible artwork region, bottom-anchored info/seek/controls.
        // The region takes all remaining height; the largest square that fits is centred in it by
        // weighted spacers. Short screens lose the spacers first, then artwork size.
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(top = 8.dp)
                .testTag(PlayerTags.ARTWORK_REGION),
            contentAlignment = Alignment.Center,
        ) {
            val side = minOf(maxWidth, maxHeight)
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.weight(1f))
                Box(Modifier.size(side)) {
                    ArtworkArea(stable, actions, artworkContent)
                }
                Spacer(Modifier.weight(1f))
            }
            // Drawn above the artwork without affecting layout; aligned to the artwork's right edge.
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(side),
                contentAlignment = Alignment.CenterEnd,
            ) {
                VolumeOverlay(volumeOverlay, Modifier.padding(end = 8.dp))
            }
        }
        TrackInfo(stable, actions)
        SeekBar(state, actions.onSeek)
        Controls(stable, actions)
        // 24 dp above the navigation inset (already applied once by safeDrawingPadding).
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Header(state: PlayerUiState, actions: PlayerActions) {
    // Drawn above the artwork so the sound mode row's touch target (extending downward) wins there.
    Column(Modifier.fillMaxWidth().zIndex(1f)) {
    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = actions.onFolders, modifier = Modifier.testTag(PlayerTags.FOLDERS)) {
            Icon(PureIcons.FolderStack, contentDescription = "Browse folders", tint = PureColors.Active, modifier = Modifier.size(26.dp))
        }
        IconButton(onClick = actions.onPlaylist, modifier = Modifier.size(48.dp).testTag(PlayerTags.PLAYLIST_BUTTON)) {
            Icon(PureIcons.ListMusic, contentDescription = "Open playlist", tint = PureColors.Active, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.weight(1f))
        // Connected: name · connecting: name… · preferred but unavailable: name — ✕ · phone: This Phone.
        val connecting = state.connection == ConnectionState.CONNECTING ||
            (state.receiverPreferred && state.connection == ConnectionState.DISCOVERING)
        val unavailable = state.receiverPreferred && state.connection != ConnectionState.CONNECTED && !connecting
        val label = when {
            state.connection == ConnectionState.CONNECTED -> state.outputName
            connecting -> if (state.receiverPreferred) "${state.outputName}…" else "Connecting…"
            unavailable -> "${state.outputName} — ✕"
            state.connection == ConnectionState.FAILED -> "Not connected"
            else -> state.outputName
        }
        Text(
            label,
            color = if (unavailable || state.connection == ConnectionState.FAILED) PureColors.Disabled else PureColors.TextSecondary,
            fontSize = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 220.dp).clickable(onClickLabel = "Choose output", onClick = actions.onDevices),
        )
        IconButton(onClick = actions.onDevices, modifier = Modifier.testTag(PlayerTags.DEVICES)) {
            Icon(
                PureIcons.Cast,
                contentDescription = "Choose output device. Current: ${state.outputName}",
                tint = if (state.connection == ConnectionState.CONNECTED) PureColors.Active else PureColors.TextSecondary,
                modifier = Modifier.size(24.dp),
            )
        }
    }
    state.soundMode?.let { sm ->
        Spacer(Modifier.height(2.dp))
        // Right-aligned with the cast icon's right edge (24 dp icon centred in its 48 dp button).
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { SoundModeRow(sm, actions.onSoundMode) }
    }
    }
}

@Composable
private fun ArtworkArea(
    state: PlayerUiState,
    actions: PlayerActions,
    artworkContent: (@Composable (Modifier) -> Unit)?,
) {
    val density = LocalDensity.current
    val threshold = with(density) { 72.dp.toPx() }
    val onNext by rememberUpdatedState(actions.onNext)
    val onPrevious by rememberUpdatedState(actions.onPrevious)
    Box(
        Modifier
            .fillMaxSize()
            .testTag(PlayerTags.ARTWORK)
            .semantics {
                contentDescription = "Album artwork"
                customActions = listOf(
                    CustomAccessibilityAction("Next track") { onNext(); true },
                    CustomAccessibilityAction("Previous track") { onPrevious(); true },
                )
            }
            .pointerInput(Unit) {
                var total = Offset.Zero
                detectDragGestures(
                    onDragStart = { total = Offset.Zero },
                    onDragEnd = {
                        val (dx, dy) = total
                        // Horizontal must clearly dominate to avoid accidental track changes.
                        if (abs(dx) > threshold && abs(dx) > abs(dy) * 1.5f) {
                            if (dx < 0) onNext() else onPrevious()
                        }
                    },
                    onDrag = { change, amount -> change.consume(); total += amount },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        val shape = RoundedCornerShape(6.dp)
        when {
            artworkContent != null -> artworkContent(Modifier.fillMaxSize().clip(shape))
            state.track != null -> SubcomposeAsyncImage(
                model = EmbeddedArtwork(state.track.uri),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
                loading = { ArtworkPlaceholder() },
                error = { ArtworkPlaceholder() },
                success = { s ->
                    // Fit preserves the original aspect ratio; corners are clipped on the image itself.
                    androidx.compose.foundation.Image(
                        painter = s.painter, contentDescription = null, contentScale = ContentScale.Fit,
                        modifier = Modifier.clip(shape),
                    )
                },
            )
            else -> ArtworkPlaceholder()
        }
    }
}

@Composable
fun ArtworkPlaceholder(modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxSize().clip(RoundedCornerShape(6.dp)).background(PureColors.Surface),
        contentAlignment = Alignment.Center,
    ) {
        Icon(PureIcons.MusicNote, contentDescription = null, tint = PureColors.Disabled, modifier = Modifier.size(72.dp))
    }
}

@Composable
private fun TrackInfo(state: PlayerUiState, actions: PlayerActions) {
    val track = state.track
    // Previous Folder | centred track information | Next Folder. The text column takes the space
    // between the 48 dp buttons, so long titles ellipsize instead of overlapping them.
    // 24 dp from the artwork. Quality padding 2 + 12 + the seek bar's 10 dp inner offset = 24 dp to
    // the visible track; the seek bar's 48 dp touch zone ends exactly at the quality line.
    Row(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
    FolderNavButton(PureIcons.PreviousFolder, "Previous folder", state.canPreviousFolder, actions.onPreviousFolder, PlayerTags.PREVIOUS_FOLDER)
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            track?.title ?: "No track",
            fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = PureColors.TextPrimary,
            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            track?.let(AudioLabels::subtitle) ?: "Tap the folder icon to add music",
            fontSize = 16.sp, color = PureColors.TextSecondary,
            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        )
        if (track != null) {
            Spacer(Modifier.height(2.dp)) // + the quality line's 2 dp touch padding = 4 dp
            Text(
                AudioLabels.qualityLine(track),
                fontSize = 14.sp, color = PureColors.TextSecondary, letterSpacing = 0.3.sp,
                modifier = Modifier
                    .testTag(PlayerTags.QUALITY)
                    .clip(RoundedCornerShape(4.dp))
                    .clickable(onClickLabel = "Show audio information", onClick = actions.onAudioInfo)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        state.errorMessage?.let {
            Spacer(Modifier.height(4.dp))
            Text(it, fontSize = 13.sp, color = PureColors.TextPrimary, maxLines = 2, textAlign = TextAlign.Center)
        }
    }
    FolderNavButton(PureIcons.NextFolder, "Next folder", state.canNextFolder, actions.onNextFolder, PlayerTags.NEXT_FOLDER)
    }
}

/**
 * "[audio] Stereo [v]": receiver-confirmed mode. 20 dp of layout (keeps the header compact); the
 * 48 dp touch target extends downward only, away from the cast icon above.
 */
@Composable
private fun SoundModeRow(status: SoundModeStatus, onClick: () -> Unit) {
    val enabled = status.canSelect
    val tint = if (enabled) PureColors.TextTertiary else PureColors.Disabled
    Row(
        Modifier
            .layout { measurable, constraints ->
                val touch = 48.dp.roundToPx()
                val placeable = measurable.measure(constraints.copy(minHeight = touch, maxHeight = touch))
                layout(placeable.width, 20.dp.roundToPx()) { placeable.place(0, 0) }
            }
            .testTag(PlayerTags.SOUND_MODE)
            .clickable(enabled = enabled, onClickLabel = "Change sound mode", role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = "Receiver sound mode: ${status.label ?: "unknown"}"
            }
            .padding(start = 8.dp, end = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Row(Modifier.height(20.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(PureIcons.Waveform, contentDescription = null, tint = tint, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(6.dp))
        Text(status.label ?: "Sound mode —", fontSize = 12.sp, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.width(4.dp))
        Icon(PureIcons.ChevronDown, contentDescription = null, tint = tint, modifier = Modifier.size(12.dp))
        }
    }
}

@Composable
private fun FolderNavButton(icon: ImageVector, description: String, enabled: Boolean, onClick: () -> Unit, tag: String) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp).testTag(tag)) {
        Icon(icon, contentDescription = description, tint = if (enabled) PureColors.Active else PureColors.Disabled, modifier = Modifier.size(28.dp))
    }
}

@Composable
private fun SeekBar(state: PlayerUiState, onSeek: (Long) -> Unit) {
    val duration = state.durationMs.coerceAtLeast(0)
    val seekable = state.canSeek && duration > 0 && state.track != null
    // While the finger is down: local preview only, no commands are sent.
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    // After release: hold the chosen position until the player/receiver reports it (or briefly times out).
    var heldFraction by remember { mutableStateOf<Float?>(null) }
    val liveFraction = if (duration > 0) (state.positionMs.toFloat() / duration).coerceIn(0f, 1f) else 0f
    LaunchedEffect(heldFraction) {
        if (heldFraction != null) { delay(SEEK_HOLD_MS); heldFraction = null }
    }
    LaunchedEffect(state.positionMs, heldFraction) {
        val h = heldFraction ?: return@LaunchedEffect
        if (abs(h * duration - state.positionMs) <= SEEK_MATCH_MS) heldFraction = null
    }
    val fraction = dragFraction ?: heldFraction ?: liveFraction
    val seek by rememberUpdatedState(onSeek)
    val durationNow by rememberUpdatedState(duration)
    val seekableNow by rememberUpdatedState(seekable)
    val hasTrack = state.track != null
    Column(Modifier.fillMaxWidth()) {
        Canvas(
            Modifier
                .fillMaxWidth()
                // 48 dp touch target, but only 24 dp of layout space (centred), so nothing moves.
                .layout { measurable, constraints ->
                    val touch = 48.dp.roundToPx()
                    val placeable = measurable.measure(constraints.copy(minHeight = touch, maxHeight = touch))
                    val visible = 24.dp.roundToPx()
                    layout(placeable.width, visible) { placeable.place(0, (visible - touch) / 2) }
                }
                .testTag(PlayerTags.SEEK_BAR)
                .semantics {
                    contentDescription = "Seek"
                    stateDescription = "${AudioLabels.time((fraction * duration).toLong())} of ${AudioLabels.time(duration)}"
                    progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                    if (seekable) setProgress { v -> heldFraction = v.coerceIn(0f, 1f); seek((v.coerceIn(0f, 1f) * duration).toLong()); true }
                    else disabled()
                }
                .pointerInput(hasTrack) {
                    if (!hasTrack) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (!seekableNow) {
                            // Clear feedback instead of silently ignoring the touch.
                            if (waitForUpOrCancellation() != null) seek(-1)
                            return@awaitEachGesture
                        }
                        fun frac(x: Float) = (x / size.width).coerceIn(0f, 1f)
                        down.consume()
                        var f = frac(down.position.x)
                        dragFraction = f
                        var released = false
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) { change.consume(); released = true; break }
                            if (change.positionChange() != Offset.Zero) {
                                f = frac(change.position.x)
                                dragFraction = f
                                change.consume()
                            }
                        }
                        if (released) {
                            heldFraction = f
                            seek((f * durationNow).toLong())
                        }
                        dragFraction = null
                    }
                },
        ) {
            val h = 4.dp.toPx()
            val y = (size.height - h) / 2
            val r = CornerRadius(h / 2, h / 2)
            drawRoundRect(PureColors.Divider, Offset(0f, y), Size(size.width, h), r)
            drawRoundRect(PureColors.Active, Offset(0f, y), Size(size.width * fraction, h), r)
            if (dragFraction != null) {
                drawCircle(PureColors.Active, radius = 7.dp.toPx(), center = Offset(size.width * fraction, size.height / 2))
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
            val shownPos = if (duration > 0 && (dragFraction != null || heldFraction != null)) (fraction * duration).toLong() else state.positionMs
            Text(AudioLabels.time(shownPos), fontSize = 16.sp, color = PureColors.TextSecondary, modifier = Modifier.testTag(PlayerTags.ELAPSED))
            Spacer(Modifier.weight(1f))
            Text(if (duration > 0) AudioLabels.time(duration) else "--:--", fontSize = 16.sp, color = PureColors.TextSecondary)
        }
    }
}

private const val SEEK_HOLD_MS = 2_500L
private const val SEEK_MATCH_MS = 1_500L

@Composable
private fun Controls(state: PlayerUiState, actions: PlayerActions) {
    Row(
        Modifier.fillMaxWidth().padding(top = 18.dp).heightIn(min = 72.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val shuffleOn = state.shuffle != ShuffleMode.SHUFFLE_OFF
        ControlButton(
            icon = shuffleIcon(state.shuffle),
            description = "Shuffle: ${state.shuffle.label}",
            tint = if (shuffleOn) PureColors.Active else PureColors.Disabled,
            onClick = actions.onShuffle, tag = PlayerTags.SHUFFLE, stateText = state.shuffle.label,
        )
        ControlButton(PureIcons.Previous, "Previous track", PureColors.Active, actions.onPrevious, PlayerTags.PREVIOUS)
        PlayPauseButton(state.isPlaying, enabled = state.track != null, onClick = actions.onPlayPause)
        ControlButton(PureIcons.Next, "Next track", PureColors.Active, actions.onNext, PlayerTags.NEXT)
        ControlButton(
            icon = if (state.repeat == RepeatMode.ONE) PureIcons.RepeatOne else PureIcons.Repeat,
            description = "Repeat: ${state.repeat.label}",
            tint = if (state.repeat == RepeatMode.OFF) PureColors.Disabled else PureColors.Active,
            onClick = actions.onRepeat, tag = PlayerTags.REPEAT, stateText = state.repeat.label,
        )
    }
}

fun shuffleIcon(mode: ShuffleMode): ImageVector = when (mode) {
    ShuffleMode.SHUFFLE_ALL_SONGS, ShuffleMode.SHUFFLE_OFF -> PureIcons.ShuffleAll
    ShuffleMode.SHUFFLE_FOLDERS -> PureIcons.ShuffleFolders
    ShuffleMode.SHUFFLE_SONGS_WITHIN_FOLDERS -> PureIcons.ShuffleWithinFolders
}

@Composable
private fun ControlButton(icon: ImageVector, description: String, tint: Color, onClick: () -> Unit, tag: String, stateText: String? = null) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(52.dp).testTag(tag).semantics { stateText?.let { stateDescription = it } },
    ) {
        Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(26.dp))
    }
}

@Composable
private fun PlayPauseButton(isPlaying: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(64.dp)
            .clip(CircleShape)
            .background(PureColors.Surface)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .testTag(PlayerTags.PLAY_PAUSE)
            .semantics { role = Role.Button },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (isPlaying) PureIcons.Pause else PureIcons.Play,
            contentDescription = if (isPlaying) "Pause" else "Play",
            tint = if (enabled) PureColors.Active else PureColors.Disabled,
            modifier = Modifier.size(32.dp),
        )
    }
}
