package com.pureplay.player.network

import com.pureplay.player.domain.model.ReceiverDevice
import com.pureplay.player.network.dlna.UpnpDeviceDescription
import com.pureplay.player.network.heos.HeosPlayer

/** Receiver identification and identity verification. */
object ReceiverIdentifier {

    private val X1800H = Regex("""AVR[-\s]?X1800H""", RegexOption.IGNORE_CASE)

    fun isAvrX1800H(model: String?): Boolean = model != null && X1800H.containsMatchIn(model)

    fun fromDescription(host: String, d: UpnpDeviceDescription, descriptionUrl: String? = null): ReceiverDevice = ReceiverDevice(
        id = d.udn ?: "host:$host",
        host = host,
        friendlyName = d.friendlyName.ifBlank { host },
        manufacturer = d.manufacturer,
        modelName = d.modelName,
        udn = d.udn,
        serial = d.serialNumber,
        avTransportControlUrl = d.avTransport?.controlUrl,
        connectionManagerControlUrl = d.connectionManager?.controlUrl,
        descriptionUrl = descriptionUrl,
    )

    /** Merges HEOS player info into a device found by SSDP (HEOS often has the cleanest model string). */
    fun mergeHeos(device: ReceiverDevice, player: HeosPlayer?): ReceiverDevice =
        if (player == null) device else device.copy(
            heosAvailable = true,
            modelName = device.modelName ?: player.model,
            serial = device.serial ?: player.serial,
            friendlyName = device.friendlyName.ifBlank { player.name },
        )

    /**
     * Identity check before enabling playback/volume control: the device at [host] must report the
     * same UDN (or serial) the user authorised. A mismatch (e.g. DHCP handed the IP to another device)
     * fails closed.
     */
    fun verify(authorised: ReceiverDevice, observed: ReceiverDevice): Boolean {
        if (authorised.udn != null && observed.udn != null) return authorised.udn == observed.udn
        if (authorised.serial != null && observed.serial != null) return authorised.serial == observed.serial
        return false
    }
}
