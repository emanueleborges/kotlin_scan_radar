package com.example.bleradar.locate

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * BLE Direction Finding (AoA/AoD) real exige CTE + antena array (nRF5340, etc.).
 * No Android stock não há API pública de IQ samples — usamos DF estimado por RSSI+heading.
 */
object AoaCapability {

    fun statusText(context: Context): String {
        val lines = mutableListOf<String>()
        lines += "AoA/AoD nativo (CTE IQ): não exposto no Android AOSP"
        lines += "Hardware tipico: nRF52833/5340, Silicon Labs, tags CTE"
        lines += "Precisão tipica com kit DF: ~0,5–2 m / poucos graus"
        lines += "Neste app: DF estimado = pico de RSSI × giro (soft-AoA)"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val hasBt = context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
            lines += "Bluetooth LE: ${if (hasBt) "ok" else "ausente"}"
        }
        return lines.joinToString("\n")
    }
}
