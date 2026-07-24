package com.example.bleradar.util

import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanResult
import android.util.SparseArray
import com.example.bleradar.model.DeviceKind
import java.util.Locale

/**
 * Resolve o melhor nome possível — próximo do que o Bluetooth do celular mostra
 * (LG, TV Samsung, JBL, Mac, etc.) a partir de:
 * nome no anúncio, Class of Device, fabricante (Company ID) e heurísticas.
 */
object BleNameResolver {

    fun resolve(result: ScanResult): ResolvedIdentity {
        val record = result.scanRecord
        val advertised = record?.deviceName?.takeIf { it.isNotBlank() }
        val parsed = record?.let { parseLocalName(it.bytes) }
        val fromDevice = deviceCachedName(result.device)
        val fromAlias = deviceAlias(result.device)

        val name = listOfNotNull(advertised, parsed, fromAlias, fromDevice)
            .firstOrNull { it.isNotBlank() }
            ?.trim()

        val brands = manufacturerBrands(record?.manufacturerSpecificData)
        val brand = brands.firstOrNull()
        val apple = AppleContinuityParser.parse(record?.manufacturerSpecificData)
            .let { AppleContinuityParser.refineByName(name, it) }

        val services = record?.serviceUuids
            ?.mapNotNull { it?.uuid?.toString()?.takeLast(8)?.uppercase() }
            ?.distinct()
            ?.take(3)
            .orEmpty()

        val kind = when {
            apple != null && apple.confidence != AppleContinuityParser.Confidence.LOW -> apple.kind
            apple != null -> apple.kind
            else -> BleDeviceClassifier.classify(result, name ?: brand, brand)
        }
        val classHint = bluetoothClassHint(result.device)

        val displayName = when {
            // Nome real do produto no anúncio
            !name.isNullOrBlank() && apple?.confidence == AppleContinuityParser.Confidence.HIGH &&
                name.contains(apple.label.takeWhile { it != ' ' }, ignoreCase = true) -> name
            !name.isNullOrBlank() && (
                name.contains("iphone", true) || name.contains("ipad", true) ||
                    name.contains("mac", true) || name.contains("airpods", true) ||
                    name.contains("airtag", true) || name.contains("watch", true)
                ) -> name
            apple != null -> apple.label
            else -> buildDisplayName(name, brand, kind, classHint, result.device?.address)
        }

        val detailParts = buildList {
            apple?.detail?.let { add(it) }
            if (apple != null) {
                add(
                    when (apple.confidence) {
                        AppleContinuityParser.Confidence.HIGH -> "ID Apple confiável"
                        AppleContinuityParser.Confidence.MEDIUM -> "ID Apple parcial"
                        AppleContinuityParser.Confidence.LOW -> "Continuity genérico"
                    }
                )
            }
            if (kind != DeviceKind.UNKNOWN) add(kind.labelPt)
            brands.filter { it != brand || name.isNullOrBlank() }.take(2).forEach { add(it) }
            classHint?.let { add(it) }
            if (services.isNotEmpty()) add("UUID ${services.joinToString(", ")}")
            if (name.isNullOrBlank() && apple == null) add("nome via fabricante/COD")
        }

        return ResolvedIdentity(
            displayName = displayName,
            rawName = name,
            detail = detailParts.distinct().joinToString(" · ").ifBlank { null },
            kind = kind
        )
    }

    data class ResolvedIdentity(
        val displayName: String,
        val rawName: String?,
        val detail: String?,
        val kind: DeviceKind
    )

    private fun buildDisplayName(
        name: String?,
        brand: String?,
        kind: DeviceKind,
        classHint: String?,
        address: String?
    ): String {
        // 1) Nome real do anúncio / cache do sistema (como no smartphone)
        if (!name.isNullOrBlank()) {
            return enrichNamedDevice(name, brand, kind)
        }

        // 2) Sem nome: monta rótulo legível Tipo + Marca (ex.: "TV Samsung", "Caixa de som JBL")
        val brandShort = brand?.let { shortBrand(it) }
        return when {
            kind != DeviceKind.UNKNOWN && brandShort != null ->
                "${kind.labelPt} $brandShort"
            brandShort != null && classHint != null ->
                "$classHint $brandShort"
            brandShort != null -> brandShort
            kind != DeviceKind.UNKNOWN -> kind.labelPt
            classHint != null -> classHint
            else -> "BLE ${address?.takeLast(5) ?: "????"}"
        }
    }

    /** Se já tem nome, só completa com marca/tipo quando o nome for genérico demais. */
    private fun enrichNamedDevice(name: String, brand: String?, kind: DeviceKind): String {
        val lower = name.lowercase(Locale.US)
        // Já parece um bom rótulo de produto
        if (name.length >= 3 && !lower.matches(Regex("""^[0-9a-f:]{8,}$"""))) {
            val needsBrand = brand != null &&
                !lower.contains(shortBrand(brand).lowercase(Locale.US)) &&
                looksGeneric(name)
            val needsKind = kind != DeviceKind.UNKNOWN &&
                !lower.contains(kindToken(kind)) &&
                looksGeneric(name)
            return buildString {
                append(name)
                if (needsKind) append(" · ").append(kind.labelPt)
                if (needsBrand) append(" · ").append(shortBrand(brand!!))
            }
        }
        return name
    }

    private fun looksGeneric(name: String): Boolean {
        val l = name.lowercase(Locale.US)
        return l.startsWith("ble ") ||
            l.startsWith("le-") ||
            l == "unknown" ||
            l.length <= 4 ||
            l.matches(Regex("""^[a-f0-9]{4,}$"""))
    }

    private fun kindToken(kind: DeviceKind): String = when (kind) {
        DeviceKind.TV -> "tv"
        DeviceKind.SMARTPHONE -> "phone"
        DeviceKind.HEADPHONES, DeviceKind.HEADSET -> "bud"
        DeviceKind.SPEAKER -> "speak"
        DeviceKind.WATCH -> "watch"
        DeviceKind.COMPUTER -> "mac"
        else -> kind.labelPt.lowercase(Locale.US).take(4)
    }

    private fun shortBrand(brand: String): String = when {
        brand.startsWith("Apple") -> "Apple"
        brand.startsWith("Samsung") -> "Samsung"
        brand.startsWith("LG") -> "LG"
        brand.startsWith("Xiaomi") -> "Xiaomi"
        brand.startsWith("Harman") || brand == "JBL" -> "JBL"
        brand.startsWith("Sony") -> "Sony"
        brand.startsWith("Google") -> "Google"
        brand.startsWith("Microsoft") -> "Microsoft"
        brand.startsWith("Amazon") -> "Amazon"
        brand.startsWith("Bose") -> "Bose"
        else -> brand.substringBefore('/').substringBefore('(').trim()
    }

    @SuppressLint("MissingPermission")
    private fun deviceCachedName(device: BluetoothDevice?): String? {
        if (device == null) return null
        return try {
            device.name?.takeIf { it.isNotBlank() }
        } catch (_: SecurityException) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun deviceAlias(device: BluetoothDevice?): String? {
        if (device == null) return null
        return try {
            // Alias definido pelo usuário / sistema (API 23+)
            val m = device.javaClass.getMethod("getAlias")
            (m.invoke(device) as? String)?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun bluetoothClassHint(device: BluetoothDevice?): String? {
        if (device == null) return null
        val btClass = try {
            device.bluetoothClass
        } catch (_: Exception) {
            null
        } ?: return null

        return when (btClass.majorDeviceClass) {
            BluetoothClass.Device.Major.PHONE -> "Smartphone"
            BluetoothClass.Device.Major.COMPUTER -> "Computador"
            BluetoothClass.Device.Major.AUDIO_VIDEO -> when (btClass.deviceClass) {
                BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET,
                BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES,
                BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE -> "Fone"
                BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
                BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO,
                BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO -> "Caixa de som"
                BluetoothClass.Device.AUDIO_VIDEO_VIDEO_DISPLAY_AND_LOUDSPEAKER,
                BluetoothClass.Device.AUDIO_VIDEO_VIDEO_MONITOR,
                BluetoothClass.Device.AUDIO_VIDEO_SET_TOP_BOX -> "TV"
                else -> "Áudio/Vídeo"
            }
            BluetoothClass.Device.Major.WEARABLE -> "Wearable"
            BluetoothClass.Device.Major.PERIPHERAL -> "Periférico"
            else -> null
        }
    }

    /** AD type 0x08 / 0x09 = local name */
    private fun parseLocalName(bytes: ByteArray?): String? {
        if (bytes == null || bytes.isEmpty()) return null
        var i = 0
        var complete: String? = null
        var shortened: String? = null
        while (i < bytes.size) {
            val len = bytes[i].toInt() and 0xFF
            if (len == 0) break
            if (i + len >= bytes.size) break
            val type = bytes[i + 1].toInt() and 0xFF
            if (type == 0x08 || type == 0x09) {
                val start = i + 2
                val end = i + 1 + len
                val s = bytes.copyOfRange(start, end.coerceAtMost(bytes.size))
                    .toString(Charsets.UTF_8)
                    .trim()
                    .takeIf { it.isNotBlank() }
                if (type == 0x09) complete = s else shortened = s
            }
            i += len + 1
        }
        return complete ?: shortened
    }

    private fun manufacturerBrands(data: SparseArray<ByteArray>?): List<String> {
        if (data == null || data.size() == 0) return emptyList()
        val out = LinkedHashSet<String>()
        for (i in 0 until data.size()) {
            val id = data.keyAt(i)
            val known = KNOWN_COMPANIES[id]
            if (known != null) out += known
            else out += "Mfg 0x${id.toString(16).uppercase(Locale.US).padStart(4, '0')}"
        }
        // Prefere marcas conhecidas sobre "Mfg 0x.."
        return out.sortedBy { if (it.startsWith("Mfg ")) 1 else 0 }
    }

    /**
     * Company Identifiers (Bluetooth SIG) — subset focado em marcas visíveis no scan do celular.
     * https://www.bluetooth.com/specifications/assigned-numbers/
     */
    private val KNOWN_COMPANIES = mapOf(
        0x0006 to "Microsoft",
        0x000A to "Qualcomm",
        0x000D to "Texas Instruments",
        0x000F to "Broadcom",
        0x004C to "Apple",
        0x0059 to "Nordic",
        0x0075 to "Samsung",
        0x0087 to "Garmin",
        0x00A7 to "Bose",
        0x00D2 to "Sony",
        0x00E0 to "Google",
        0x00F0 to "GN Hearing (Jabra)",
        0x0118 to "NXP",
        0x0131 to "Xiaomi",
        0x0157 to "Huami",
        0x015E to "Xiaomi",
        0x0171 to "Amazon",
        0x01D7 to "Amazon",
        0x0214 to "Nike",
        0x02E5 to "Espressif",
        0x0310 to "Sennheiser",
        0x038F to "Xiaomi",
        0x0499 to "Ruuvi",
        0x057C to "LG",
        0x05A7 to "Sonos",
        0x0600 to "Harman (JBL)",
        0x0639 to "Shenzhen (Tuya)",
        0x06D5 to "Nothing",
        0x079A to "OnePlus",
        0x08A9 to "Huawei",
        0x0A1C to "Realme",
        // Harman / JBL frequentemente
        0x008A to "Beats",
        0x015D to "Estimote",
        0x0180 to "Gigaset",
        0x019A to "Roku",
        0x01FF to "Google",
        0x027D to "Xiaomi",
        0x02B6 to "Tile",
        0x03C3 to "Logitech",
        0x049F to "Panasonic",
        0x04C3 to "Hisense",
        0x0505 to "TCL",
        0x054C to "Nintendo",
        0x055D to "Anker",
        0x05C3 to "Marshall",
        0x06AD to "Oculus",
        0x07D7 to "Oppo",
        0x094F to "Vivo"
    )
}
