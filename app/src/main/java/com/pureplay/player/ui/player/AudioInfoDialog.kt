package com.pureplay.player.ui.player

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pureplay.player.domain.model.AudioFormat
import com.pureplay.player.domain.model.ReceiverState
import com.pureplay.player.domain.model.Track
import com.pureplay.player.domain.model.TransportKind
import com.pureplay.player.domain.playback.DeliveryInfo
import com.pureplay.player.ui.components.AudioLabels
import com.pureplay.player.ui.theme.PureColors

/** Rows for the audio information dialog; separated for testing. */
object AudioInfoRows {
    data class Row(val label: String, val value: String)

    fun source(track: Track): List<Row> = listOf(
        Row("Filename", track.fileName),
        Row("Format", if (track.format == AudioFormat.UNKNOWN) AudioLabels.UNKNOWN else track.format.label),
        Row("Bit depth", track.bitDepth?.let { "$it-bit" } ?: AudioLabels.UNKNOWN),
        Row("Sample rate", track.sampleRateHz?.let { if (track.format == AudioFormat.DSF || track.format == AudioFormat.DFF) AudioLabels.mhz(it) else AudioLabels.khz(it) } ?: AudioLabels.UNKNOWN),
        Row("Bitrate", AudioLabels.bitrate(track.bitrateBps)),
        Row("Channels", AudioLabels.channels(track.channels)),
        Row("Duration", track.durationMs?.let(AudioLabels::time) ?: AudioLabels.UNKNOWN),
        Row("File size", AudioLabels.bytes(track.sizeBytes)),
        Row("Source resolution", AudioLabels.qualityLine(track)),
    )

    fun delivery(transport: TransportKind, delivery: DeliveryInfo?, receiver: ReceiverState): List<Row> = buildList {
        add(Row("Playback transport", transport.label))
        add(Row("Transcoding", if (delivery?.transcoded == true) "Yes" else "None — original file bytes"))
        if (transport != TransportKind.LOCAL) {
            add(Row("Served as", delivery?.servedMimeType ?: AudioLabels.UNKNOWN))
            add(Row("Format advertised by receiver", when (delivery?.formatVerifiedByReceiver) {
                true -> "Yes (DLNA protocol info)"; false -> "No"; null -> "Not reported"
            }))
            add(Row("Receiver input resolution", receiver.reportedInputSignal ?: "Not reported"))
        }
    }
}

@Composable
fun AudioInfoDialog(track: Track, transport: TransportKind, delivery: DeliveryInfo?, receiver: ReceiverState, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PureColors.Surface,
        title = { Text("Audio information", fontSize = 18.sp, color = PureColors.TextPrimary) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Section("Source file (verified from file)")
                AudioInfoRows.source(track).forEach { InfoRow(it) }
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = PureColors.Divider)
                Spacer(Modifier.height(12.dp))
                Section("Delivery")
                AudioInfoRows.delivery(transport, delivery, receiver).forEach { InfoRow(it) }
                delivery?.note?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, fontSize = 12.sp, color = PureColors.TextSecondary)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    if (transport == TransportKind.LOCAL) "Local playback is decoded by Android and may be resampled by the system mixer."
                    else "The receiver gets the unmodified file. Receiver-side processing (Audyssey, bass management, other DSP) may still alter the decoded audio, so this is not a claim of bit-perfect output.",
                    fontSize = 12.sp, color = PureColors.TextSecondary,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close", color = PureColors.TextPrimary) } },
    )
}

@Composable
private fun Section(title: String) {
    Text(title, fontSize = 13.sp, color = PureColors.Disabled, modifier = Modifier.padding(bottom = 6.dp))
}

@Composable
private fun InfoRow(row: AudioInfoRows.Row) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).semantics(mergeDescendants = true) {}) {
        Text(row.label, fontSize = 14.sp, color = PureColors.TextSecondary, modifier = Modifier.width(130.dp))
        Text(row.value, fontSize = 14.sp, color = PureColors.TextPrimary, modifier = Modifier.weight(1f))
    }
}
