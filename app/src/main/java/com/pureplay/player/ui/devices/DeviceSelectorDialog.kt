package com.pureplay.player.ui.devices

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pureplay.player.domain.model.ConnectionState
import com.pureplay.player.domain.model.ReceiverDevice
import com.pureplay.player.domain.model.ReceiverState
import com.pureplay.player.ui.theme.PureColors
import com.pureplay.player.ui.theme.PureIcons

/** Minimal output selector: this phone, discovered receivers, manual IP. */
@Composable
fun DeviceSelectorDialog(
    receiver: ReceiverState,
    discovered: List<ReceiverDevice>,
    scanning: Boolean,
    onRefresh: () -> Unit,
    onManual: (String) -> Unit,
    onSelect: (ReceiverDevice) -> Unit,
    onUseLocal: () -> Unit,
    onDismiss: () -> Unit,
) {
    var manual by remember { mutableStateOf("") }
    val connectedId = receiver.device?.id.takeIf { receiver.connection == ConnectionState.CONNECTED }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PureColors.Surface,
        modifier = Modifier.testTag("device_dialog"),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Play on", color = PureColors.TextPrimary, fontSize = 18.sp, modifier = Modifier.weight(1f))
                if (scanning) CircularProgressIndicator(color = PureColors.Active, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                else IconButton(onClick = onRefresh, modifier = Modifier.testTag("device_refresh")) {
                    Icon(PureIcons.Refresh, contentDescription = "Refresh devices", tint = PureColors.Active)
                }
            }
        },
        text = {
            Column {
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    item(key = "local") {
                        DeviceRow(
                            icon = PureIcons.Phone, title = "This phone", subtitle = "Local playback (not bit-perfect)",
                            selected = connectedId == null, tag = "device_local", onClick = onUseLocal,
                        )
                    }
                    items(discovered, key = { it.id }) { d ->
                        val status = when {
                            d.id == receiver.device?.id && receiver.connection == ConnectionState.CONNECTING -> "Connecting…"
                            d.id == connectedId -> "Connected"
                            d.isAvrX1800H -> "Denon AVR-X1800H · ${d.host}"
                            else -> listOfNotNull(d.manufacturer, d.host).joinToString(" · ")
                        }
                        DeviceRow(PureIcons.Receiver, d.displayName, status, d.id == connectedId, "device:${d.host}") { onSelect(d) }
                    }
                }
                receiver.message?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, color = PureColors.TextSecondary, fontSize = 13.sp, modifier = Modifier.testTag("device_message"))
                }
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = PureColors.Divider)
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BasicTextField(
                        value = manual,
                        onValueChange = { v -> manual = v.filter { it.isDigit() || it == '.' }.take(15) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        textStyle = TextStyle(color = PureColors.TextPrimary, fontSize = 16.sp),
                        cursorBrush = SolidColor(PureColors.Active),
                        modifier = Modifier.weight(1f).testTag("manual_ip").semantics { contentDescription = "Receiver IP address" },
                        decorationBox = { inner ->
                            Box(Modifier.clip(RoundedCornerShape(6.dp)).background(PureColors.Background).padding(horizontal = 10.dp, vertical = 9.dp)) {
                                if (manual.isEmpty()) Text("IP address, e.g. 192.168.1.50", color = PureColors.Disabled, fontSize = 15.sp)
                                inner()
                            }
                        },
                    )
                    Spacer(Modifier.width(8.dp))
                    TextButton(
                        onClick = { onManual(manual.trim()) },
                        enabled = DevicesViewModel.isValidIpv4(manual) && !scanning,
                        modifier = Modifier.testTag("manual_find"),
                    ) { Text("Find", color = if (DevicesViewModel.isValidIpv4(manual)) PureColors.TextPrimary else PureColors.Disabled) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done", color = PureColors.TextPrimary) } },
    )
}

@Composable
private fun DeviceRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) PureColors.NowPlaying else PureColors.Surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp)
            .testTag(tag)
            .semantics(mergeDescendants = true) { this.selected = selected },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = if (selected) PureColors.Active else PureColors.TextSecondary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = PureColors.TextPrimary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = PureColors.TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (selected) Icon(PureIcons.Check, contentDescription = "Selected", tint = PureColors.Active, modifier = Modifier.size(20.dp))
    }
}
