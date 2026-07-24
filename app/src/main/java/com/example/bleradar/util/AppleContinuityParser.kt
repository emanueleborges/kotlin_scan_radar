package com.example.bleradar.util

import android.util.SparseArray
import com.example.bleradar.model.DeviceKind
import java.util.Locale

/**
 * Interpreta manufacturer data Apple (Company ID 0x004C) — Continuity / iBeacon / Find My.
 *
 * Nem sempre dá para separar iPhone × iPad × Mac (Nearby Info é genérico).
 * AirPods, iBeacon, Find My e Watch têm tipagens bem mais claras.
 *
 * Refs: Continuity reverse engineering (furiousMAC / PETs 2019).
 */
object AppleContinuityParser {

    data class AppleIdentity(
        val label: String,
        val detail: String?,
        val kind: DeviceKind,
        /** Confiança: HIGH = tipagem clara; LOW = Continuity genérico */
        val confidence: Confidence
    )

    enum class Confidence { HIGH, MEDIUM, LOW }

    private const val APPLE_COMPANY_ID = 0x004C

    fun parse(manufacturerData: SparseArray<ByteArray>?): AppleIdentity? {
        if (manufacturerData == null) return null
        val payload = manufacturerData.get(APPLE_COMPANY_ID) ?: return null
        if (payload.isEmpty()) return null

        val types = parseTlvs(payload)
        if (types.isEmpty()) {
            // Fallback: primeiro byte como type (sem length clássico)
            types += payload[0].toInt() and 0xFF
        }

        // Prioridade: tipagens específicas → genéricas
        when {
            types.any { it == 0x02 } && isIBeacon(payload) ->
                return AppleIdentity("iBeacon", "Apple iBeacon", DeviceKind.BEACON, Confidence.HIGH)

            types.any { it == 0x12 } ->
                return AppleIdentity(
                    "AirTag / Find My",
                    "Offline Finding (rede Find My)",
                    DeviceKind.BEACON,
                    Confidence.HIGH
                )

            types.any { it == 0x07 } -> {
                val model = proximityModelLabel(payload)
                return AppleIdentity(
                    model ?: "AirPods",
                    "Proximity Pairing",
                    DeviceKind.HEADPHONES,
                    Confidence.HIGH
                )
            }

            types.any { it == 0x0B } ->
                return AppleIdentity("Apple Watch", "MagicSwitch / Watch", DeviceKind.WATCH, Confidence.HIGH)

            types.any { it == 0x09 || it == 0x0A } ->
                return AppleIdentity("Apple TV / AirPlay", "AirPlay", DeviceKind.TV, Confidence.MEDIUM)

            types.any { it == 0x06 } ->
                return AppleIdentity("HomeKit", "HomeKit accessory", DeviceKind.UNKNOWN, Confidence.MEDIUM)

            types.any { it == 0x08 } ->
                return AppleIdentity("Hey Siri", "Apple Continuity", DeviceKind.UNKNOWN, Confidence.MEDIUM)

            types.any { it == 0x05 } ->
                return AppleIdentity("AirDrop", "Apple Continuity", DeviceKind.SMARTPHONE, Confidence.MEDIUM)

            types.any { it == 0x0C || it == 0x0D || it == 0x0E || it == 0x0F || it == 0x10 || it == 0x16 } ->
                return AppleIdentity(
                    "Apple (iPhone/iPad/Mac)",
                    "Continuity ${typeNames(types)} — modelo exato não vem no anúncio",
                    DeviceKind.SMARTPHONE,
                    Confidence.LOW
                )
        }

        return AppleIdentity(
            "Apple",
            "Continuity type ${types.joinToString { "0x%02X".format(it) }}",
            DeviceKind.UNKNOWN,
            Confidence.LOW
        )
    }

    /** Refina pelo nome anunciado quando existir (ex.: "MacBook Pro de …"). */
    fun refineByName(name: String?, base: AppleIdentity?): AppleIdentity? {
        if (name.isNullOrBlank()) return base
        val n = name.lowercase(Locale.US)
        return when {
            n.contains("iphone") ->
                AppleIdentity(name, "nome no anúncio", DeviceKind.SMARTPHONE, Confidence.HIGH)
            n.contains("ipad") ->
                AppleIdentity(name, "nome no anúncio", DeviceKind.TABLET, Confidence.HIGH)
            n.contains("macbook") || n.contains("imac") || n.contains("mac mini") ||
                n.contains("mac studio") || (n.contains("mac ") && !n.contains("imac")) ->
                AppleIdentity(name, "nome no anúncio", DeviceKind.COMPUTER, Confidence.HIGH)
            n.contains("airpods") || n.contains("beats") ->
                AppleIdentity(name, "nome no anúncio", DeviceKind.HEADPHONES, Confidence.HIGH)
            n.contains("watch") ->
                AppleIdentity(name, "nome no anúncio", DeviceKind.WATCH, Confidence.HIGH)
            n.contains("airtag") ->
                AppleIdentity(name, "nome no anúncio", DeviceKind.BEACON, Confidence.HIGH)
            n.contains("apple tv") || n.contains("appletv") ->
                AppleIdentity(name, "nome no anúncio", DeviceKind.TV, Confidence.HIGH)
            else -> base?.copy(label = if (base.confidence == Confidence.LOW) name else base.label)
                ?: AppleIdentity(name, null, DeviceKind.UNKNOWN, Confidence.MEDIUM)
        }
    }

    private fun parseTlvs(payload: ByteArray): MutableList<Int> {
        val types = mutableListOf<Int>()
        var i = 0
        while (i + 1 < payload.size) {
            val type = payload[i].toInt() and 0xFF
            val len = payload[i + 1].toInt() and 0xFF
            if (len < 0 || i + 2 + len > payload.size) {
                // Estrutura quebrada: trata byte 0 como type
                if (types.isEmpty()) types += type
                break
            }
            types += type
            i += 2 + len
            // Evita loop infinito
            if (len == 0 && type == 0) break
        }
        return types
    }

    private fun isIBeacon(payload: ByteArray): Boolean {
        // iBeacon clássico: type 0x02, length 0x15
        if (payload.size >= 2 && (payload[0].toInt() and 0xFF) == 0x02 &&
            (payload[1].toInt() and 0xFF) == 0x15
        ) return true
        // Às vezes type aparece após outro TLV
        var i = 0
        while (i + 1 < payload.size) {
            val type = payload[i].toInt() and 0xFF
            val len = payload[i + 1].toInt() and 0xFF
            if (type == 0x02 && len == 0x15) return true
            if (i + 2 + len > payload.size) break
            i += 2 + len
        }
        return false
    }

    /** Model ID em Proximity Pairing (bytes após type/len/undef). */
    private fun proximityModelLabel(payload: ByteArray): String? {
        // Estrutura típica: 07 | len | 01 | model_hi | model_lo | …
        if (payload.size < 5) return null
        var i = 0
        while (i + 4 < payload.size) {
            val type = payload[i].toInt() and 0xFF
            val len = payload[i + 1].toInt() and 0xFF
            if (type == 0x07 && len >= 3) {
                val model = ((payload[i + 3].toInt() and 0xFF) shl 8) or
                    (payload[i + 4].toInt() and 0xFF)
                return AIRPODS_MODELS[model] ?: "AirPods (modelo 0x${model.toString(16)})"
            }
            if (i + 2 + len > payload.size) break
            i += 2 + len
            if (len == 0) break
        }
        return null
    }

    private fun typeNames(types: List<Int>): String =
        types.map { TYPE_NAMES[it] ?: "0x%02X".format(it) }.distinct().joinToString("+")

    private val TYPE_NAMES = mapOf(
        0x02 to "iBeacon",
        0x05 to "AirDrop",
        0x06 to "HomeKit",
        0x07 to "AirPods",
        0x08 to "Siri",
        0x09 to "AirPlay",
        0x0A to "AirPlay",
        0x0B to "Watch",
        0x0C to "Handoff",
        0x0F to "NearbyAction",
        0x10 to "NearbyInfo",
        0x12 to "FindMy",
        0x16 to "NearbyInfo"
    )

    /** Subset de model IDs públicos (Proximity Pairing). */
    private val AIRPODS_MODELS = mapOf(
        0x0220 to "AirPods (2ª gen)",
        0x0F20 to "AirPods Pro",
        0x0E20 to "AirPods Pro",
        0x1320 to "AirPods (3ª gen)",
        0x1420 to "AirPods Pro (2ª gen)",
        0x1920 to "AirPods (Max)?",
        0x1AB0 to "AirPods Pro 2 USB-C",
        0x1220 to "Beats Fit Pro",
        0x1720 to "Beats Studio Buds"
    )
}
