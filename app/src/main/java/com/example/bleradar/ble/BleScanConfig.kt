package com.example.bleradar.ble

import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.os.Build

/**
 * Configurações de scan BLE.
 * - Normal: legacy + LOW_LATENCY (máximo de devices comuns)
 * - Long Range: non-legacy + PHY_LE_ALL_SUPPORTED (ouve 1M/2M/Coded)
 */
object BleScanConfig {

    /** RSSI máximo (mais fraco) para considerar “distante” no filtro. */
    const val FAR_RSSI_MAX = -75.0

    fun buildSettings(longRange: Boolean): ScanSettings {
        val builder = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            builder.setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            builder.setNumOfMatches(ScanSettings.MATCH_NUM_MAX_ADVERTISEMENT)
            builder.setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
        }

        if (longRange && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Escuta anúncios extended / Coded PHY (LE Long Range), se o stack/rádio suportarem
            builder.setLegacy(false)
            builder.setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
        }

        return builder.build()
    }

    fun phyLabel(result: ScanResult): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        return phyName(result.primaryPhy)?.let { primary ->
            val secondary = phyName(result.secondaryPhy)
            if (secondary != null && result.secondaryPhy != ScanResult.PHY_UNUSED) {
                "$primary+$secondary"
            } else primary
        }
    }

    fun phyName(phy: Int): String? = when (phy) {
        BluetoothDevice.PHY_LE_1M -> "1M"
        BluetoothDevice.PHY_LE_2M -> "2M"
        BluetoothDevice.PHY_LE_CODED -> "Coded"
        else -> null
    }

    fun isCoded(result: ScanResult): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return result.primaryPhy == BluetoothDevice.PHY_LE_CODED ||
            result.secondaryPhy == BluetoothDevice.PHY_LE_CODED
    }
}
