package com.pureplay.player.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.pureplay.player.domain.soundmode.SoundMode
import com.pureplay.player.domain.soundmode.SoundModeStatus
import com.pureplay.player.ui.theme.PureColors
import com.pureplay.player.ui.theme.PureIcons

/** Compact monochrome sound-mode selector. Closed by the caller once the receiver confirms. */
@Composable
fun SoundModeDialog(status: SoundModeStatus, onSelect: (SoundMode) -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        SoundModeSelector(status, onSelect)
    }
}

@Composable
fun SoundModeSelector(status: SoundModeStatus, onSelect: (SoundMode) -> Unit, modifier: Modifier = Modifier) {
    val current = status.mode
    Column(
        modifier
            .width(280.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(PureColors.Surface)
            .padding(vertical = 12.dp)
            .testTag("sound_mode_dialog"),
    ) {
        Text("Sound mode", fontSize = 16.sp, color = PureColors.TextPrimary, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        // A receiver report PurePlay cannot map (e.g. a native decoder) is shown verbatim, never as a guess.
        if (current == null && status.label != null) {
            Text(status.label!!, fontSize = 12.sp, color = PureColors.TextSecondary, modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 4.dp))
        }
        Column(Modifier.verticalScroll(rememberScrollState())) {
            SoundMode.entries.forEach { mode ->
                val active = mode == current
                val enabled = mode.selectable && status.canSelect
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .background(if (active) PureColors.NowPlaying else PureColors.Surface)
                        .selectable(selected = active, enabled = enabled, role = Role.RadioButton) { onSelect(mode) }
                        .padding(horizontal = 20.dp)
                        .testTag("sound_mode:${mode.name}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        mode.label,
                        fontSize = 15.sp,
                        color = when {
                            !enabled && !active -> PureColors.Disabled
                            status.pending == mode -> PureColors.TextSecondary
                            else -> PureColors.TextPrimary
                        },
                        modifier = Modifier.weight(1f),
                    )
                    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                        if (active) Icon(PureIcons.Check, contentDescription = null, tint = PureColors.Active, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        status.error?.let {
            Text(it, fontSize = 12.sp, color = PureColors.TextSecondary, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).testTag("sound_mode_error"))
        }
    }
}
