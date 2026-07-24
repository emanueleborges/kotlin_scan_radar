package com.example.bleradar.util

import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import com.example.bleradar.model.DeviceKind
import java.util.Locale
import java.util.UUID

/**
 * Infere o tipo de produto (TV, smartphone, fone, caixa de som…).
 *
 * Fontes (em ordem de confiança):
 * 1. Appearance BLE (AD type 0x19) — padrão Bluetooth SIG
 * 2. Class of Device (Bluetooth clássico / dual-mode)
 * 3. Service UUIDs do anúncio
 * 4. Heurísticas no nome / fabricante
 */
object BleDeviceClassifier {

    fun classify(result: ScanResult, displayName: String?, manufacturer: String?): DeviceKind {
        val record = result.scanRecord
        val appearance = parseAppearance(record?.bytes)
        appearanceToKind(appearance)?.let { return it }

        bluetoothClassKind(result.device)?.let { return it }

        serviceUuidKind(record)?.let { return it }

        return nameHeuristic(displayName, manufacturer)
    }

    /** AD Type 0x19 = Appearance (uint16 LE). */
    fun parseAppearance(bytes: ByteArray?): Int? {
        if (bytes == null || bytes.isEmpty()) return null
        var i = 0
        while (i < bytes.size) {
            val len = bytes[i].toInt() and 0xFF
            if (len == 0) break
            if (i + len >= bytes.size) break
            val type = bytes[i + 1].toInt() and 0xFF
            if (type == 0x19 && len >= 3) {
                val lo = bytes[i + 2].toInt() and 0xFF
                val hi = bytes[i + 3].toInt() and 0xFF
                return (hi shl 8) or lo
            }
            i += len + 1
        }
        return null
    }

    /**
     * Categorias Appearance (Bluetooth Assigned Numbers).
     * Alto byte = categoria genérica; baixo = subcategoria.
     */
    private fun appearanceToKind(appearance: Int?): DeviceKind? {
        if (appearance == null || appearance == 0) return null
        return when (appearance shr 6) {
            0x01 -> DeviceKind.SMARTPHONE          // Phone
            0x02 -> DeviceKind.COMPUTER            // Computer
            0x03 -> DeviceKind.WATCH               // Watch
            0x05 -> DeviceKind.TV                  // Display
            0x06 -> DeviceKind.REMOTE              // Remote Control
            0x0A -> DeviceKind.SPEAKER             // Media Player
            0x0F -> DeviceKind.KEYBOARD_MOUSE      // HID
            0x0D -> DeviceKind.HEALTH              // Heart Rate
            0x0E -> DeviceKind.HEALTH              // Blood Pressure
            0x15 -> DeviceKind.HEALTH              // Pulse Oximeter
            0x16 -> DeviceKind.HEALTH              // Weight Scale
            else -> when (appearance) {
                // Subcategorias comuns de áudio (valores recentes do SIG)
                in 0x0940..0x0947 -> DeviceKind.HEADPHONES
                in 0x0948..0x094F -> DeviceKind.SPEAKER
                in 0x0A40..0x0A47 -> DeviceKind.HEADSET
                else -> null
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun bluetoothClassKind(device: BluetoothDevice?): DeviceKind? {
        if (device == null) return null
        val btClass = try {
            device.bluetoothClass
        } catch (_: Exception) {
            null
        } ?: return null

        return when (btClass.majorDeviceClass) {
            BluetoothClass.Device.Major.PHONE -> DeviceKind.SMARTPHONE
            BluetoothClass.Device.Major.COMPUTER -> DeviceKind.COMPUTER
            BluetoothClass.Device.Major.AUDIO_VIDEO -> when (btClass.deviceClass) {
                BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET,
                BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE,
                BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES -> DeviceKind.HEADPHONES
                BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
                BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO,
                BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO,
                BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO -> DeviceKind.SPEAKER
                BluetoothClass.Device.AUDIO_VIDEO_VIDEO_DISPLAY_AND_LOUDSPEAKER,
                BluetoothClass.Device.AUDIO_VIDEO_VIDEO_MONITOR,
                BluetoothClass.Device.AUDIO_VIDEO_SET_TOP_BOX,
                BluetoothClass.Device.AUDIO_VIDEO_VCR,
                BluetoothClass.Device.AUDIO_VIDEO_CAMCORDER,
                BluetoothClass.Device.AUDIO_VIDEO_VIDEO_CAMERA,
                BluetoothClass.Device.AUDIO_VIDEO_VIDEO_CONFERENCING -> DeviceKind.TV
                else -> DeviceKind.SPEAKER
            }
            BluetoothClass.Device.Major.WEARABLE -> DeviceKind.WEARABLE
            BluetoothClass.Device.Major.PERIPHERAL -> DeviceKind.KEYBOARD_MOUSE
            BluetoothClass.Device.Major.IMAGING -> DeviceKind.PRINTER
            BluetoothClass.Device.Major.TOY -> DeviceKind.UNKNOWN
            BluetoothClass.Device.Major.HEALTH -> DeviceKind.HEALTH
            else -> null
        }
    }

    private fun serviceUuidKind(record: ScanRecord?): DeviceKind? {
        val uuids = record?.serviceUuids?.mapNotNull { it?.uuid } ?: return null
        if (uuids.isEmpty()) return null

        val shorts = uuids.mapNotNull { shortUuid16(it) }.toSet()

        // Áudio / A2DP / Headset
        if (shorts.any { it in AUDIO_SINK_UUIDS }) return DeviceKind.SPEAKER
        if (shorts.any { it in HEADSET_UUIDS }) return DeviceKind.HEADPHONES
        if (shorts.any { it == 0x1812 }) return DeviceKind.KEYBOARD_MOUSE // HID
        if (shorts.any { it in HEALTH_UUIDS }) return DeviceKind.HEALTH
        if (shorts.any { it in BEACON_HINT_UUIDS }) return DeviceKind.BEACON

        // Fast Pair (Google) — tipicamente fones / speakers / phones
        if (uuids.any { it == FAST_PAIR_UUID }) return DeviceKind.HEADPHONES

        return null
    }

    private fun shortUuid16(uuid: UUID): Int? {
        val s = uuid.toString().lowercase(Locale.US)
        // 0000XXXX-0000-1000-8000-00805f9b34fb
        if (!s.endsWith("-0000-1000-8000-00805f9b34fb")) return null
        return s.substring(4, 8).toIntOrNull(16)
    }

    private fun nameHeuristic(displayName: String?, manufacturer: String?): DeviceKind {
        val text = listOfNotNull(displayName, manufacturer)
            .joinToString(" ")
            .lowercase(Locale.US)

        if (text.isBlank()) return DeviceKind.UNKNOWN

        when {
            text.contains("[tv]") || text.contains(" smart tv") ||
                text.contains("smarttv") || Regex("""\btv\b""").containsMatchIn(text) ||
                text.contains("bravia") || text.contains("oled") ||
                text.contains("qled") || text.contains("roku") ||
                text.contains("fire tv") || text.contains("chromecast") ||
                text.contains("mi box") || text.contains("apple tv") ->
                return DeviceKind.TV

            text.contains("airpods") || text.contains("buds") ||
                text.contains("galaxy buds") || text.contains("earbud") ||
                text.contains("earphone") || text.contains("fone") ||
                text.contains("wh-") || text.contains("wf-") ||
                text.contains("quietcomfort") || text.contains("headset") ||
                text.contains("beats ") ->
                return DeviceKind.HEADPHONES

            text.contains("soundbar") || text.contains("speaker") ||
                text.contains("jbl ") || text.contains("homepod") ||
                text.contains("echo ") || text.contains("alexa") ||
                text.contains("google home") || text.contains("nest mini") ||
                text.contains("caixa") || text.contains("boombox") ||
                text.contains("ue boom") || text.contains("sonos") ->
                return DeviceKind.SPEAKER

            text.contains("iphone") || text.contains("galaxy s") ||
                text.contains("pixel ") || text.contains("smartphone") ||
                text.contains("oneplus") || text.contains("motorola") ||
                text.contains("redmi") || text.contains("poco ") ->
                return DeviceKind.SMARTPHONE

            text.contains("ipad") || text.contains("tablet") ||
                text.contains("galaxy tab") ->
                return DeviceKind.TABLET

            text.contains("watch") || text.contains("galaxy watch") ||
                text.contains("mi band") || text.contains("amazfit") ||
                text.contains("fitbit") || text.contains("garmin") ->
                return DeviceKind.WATCH

            text.contains("macbook") || text.contains("thinkpad") ||
                text.contains("laptop") || text.contains("imac") ||
                text.contains("desktop") || text.contains("pc ") ->
                return DeviceKind.COMPUTER

            text.contains("keyboard") || text.contains("mouse") ||
                text.contains("magic keyboard") || text.contains("teclado") ->
                return DeviceKind.KEYBOARD_MOUSE

            text.contains("ibeacon") || text.contains("beacon") ||
                text.contains("eddystone") || text.contains("tile ") ->
                return DeviceKind.BEACON

            text.contains("remote") || text.contains("controle") ->
                return DeviceKind.REMOTE

            text.contains("car ") || text.contains("android auto") ||
                text.contains("carplay") ->
                return DeviceKind.CAR
        }

        // Fabricante sozinho não define tipo com segurança
        return DeviceKind.UNKNOWN
    }

    private val AUDIO_SINK_UUIDS = setOf(0x110B, 0x110A, 0x110D, 0x110C, 0x110E, 0x110F)
    private val HEADSET_UUIDS = setOf(0x1108, 0x1112, 0x111E, 0x111F, 0x1131)
    private val HEALTH_UUIDS = setOf(0x180D, 0x1810, 0x1808, 0x1816, 0x181A)
    private val BEACON_HINT_UUIDS = setOf(0xFEAA) // Eddystone
    private val FAST_PAIR_UUID: UUID = UUID.fromString("0000FE2C-0000-1000-8000-00805F9B34FB")
}
