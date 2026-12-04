package com.pureplay.player.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pureplay.player.ui.theme.PureIcons
import kotlinx.coroutines.delay
import java.util.Locale

/** Receiver volume as shown by the overlay. [token] changes on every hardware volume key press. */
data class VolumeOverlayState(
    val token: Long = 0,
    val active: Boolean = false,
    /** Receiver-confirmed absolute volume, or null when unknown/stale-invalidated/disconnected. */
    val volume: Double? = null,
    /** Effective permitted maximum: min(75, receiver limit). */
    val ceiling: Double = 75.0,
)

object VolumeOverlayMath {
    const val DISMISS_AFTER_MS = 2_000L
    const val FADE_MS = 150

    /** Fraction of the permitted range (0 .. ceiling), clamped to 0..1. */
    fun progress(volume: Double?, ceiling: Double): Float {
        if (volume == null || volume.isNaN()) return 0f
        if (ceiling <= 0.0) return if (volume > 0) 1f else 0f
        return (volume / ceiling).toFloat().coerceIn(0f, 1f)
    }

    fun label(volume: Double?): String = volume?.let { String.format(Locale.US, "%.1f", it) } ?: "--"
}

object VolumeOverlayTags {
    const val OVERLAY = "volume_overlay"
    const val VALUE = "volume_overlay_value"
}

private val OverlayBackground = Color(0xFF303030)
private val TrackColor = Color(0xFF555555)

/**
 * Transient, non-interactive receiver volume indicator. Shown for [VolumeOverlayMath.DISMISS_AFTER_MS]
 * after each key press (timer restarts on every press). It has no pointer input, so touches reach
 * the artwork/playlist beneath it. It never sends commands.
 */
@Composable
fun VolumeOverlay(state: VolumeOverlayState, modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(state.token) {
        if (state.token == 0L) return@LaunchedEffect
        visible = true
        delay(VolumeOverlayMath.DISMISS_AFTER_MS)
        visible = false
    }
    AnimatedVisibility(
        visible = visible && state.active,
        enter = fadeIn(tween(VolumeOverlayMath.FADE_MS)),
        exit = fadeOut(tween(VolumeOverlayMath.FADE_MS)),
        modifier = modifier,
    ) {
        VolumeOverlayContent(state.volume, state.ceiling)
    }
}

@Composable
fun VolumeOverlayContent(volume: Double?, ceiling: Double) {
    val label = VolumeOverlayMath.label(volume)
    val progress = VolumeOverlayMath.progress(volume, ceiling)
    Column(
        Modifier
            .size(width = 36.dp, height = 174.dp)
            .testTag(VolumeOverlayTags.OVERLAY)
            .clip(RoundedCornerShape(18.dp))
            .background(OverlayBackground)
            .padding(top = 12.dp, bottom = 12.dp)
            .clearAndSetSemantics {
                contentDescription = if (volume == null) "Receiver volume unknown" else "Receiver volume $label"
                liveRegion = LiveRegionMode.Polite
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1,
            modifier = Modifier.testTag(VolumeOverlayTags.VALUE))
        Canvas(Modifier.weight(1f).width(8.dp)) {
            val w = 8.dp.toPx()
            val x = (size.width - w) / 2
            val r = CornerRadius(w / 2, w / 2)
            drawRoundRect(TrackColor, Offset(x, 0f), Size(w, size.height), r)
            val fill = size.height * progress
            if (fill > 0f) drawRoundRect(Color.White, Offset(x, size.height - fill), Size(w, fill), r)
        }
        Icon(PureIcons.Speaker, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
    }
}
