package com.example.bleradar.locate

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** Detecção de suporte a UWB / Ranging no aparelho. */
object UwbCapability {

    data class Report(
        val hasFeature: Boolean,
        val managerAvailable: Boolean,
        val enabled: Boolean?,
        val summary: String,
        val details: String
    )

    fun probe(context: Context): Report {
        val pm = context.packageManager
        val hasFeature = pm.hasSystemFeature("android.hardware.uwb")


        var managerAvailable = false
        var enabled: Boolean? = null
        val lines = mutableListOf<String>()

        lines += "API ${Build.VERSION.SDK_INT} · feature UWB: ${if (hasFeature) "sim" else "não"}"
        lines += "Precisão típica UWB: 10–30 cm (ToF)"
        lines += "Pi/AOSP genérico: quase sempre sem chip UWB"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val clazz = Class.forName("android.uwb.UwbManager")
                val mgr = context.getSystemService(clazz)
                managerAvailable = mgr != null
                if (mgr != null) {
                    try {
                        val m = clazz.getMethod("isUwbEnabled")
                        enabled = m.invoke(mgr) as? Boolean
                        lines += "UwbManager.isUwbEnabled = $enabled"
                    } catch (_: Exception) {
                        lines += "UwbManager presente (estado enabled indisponível)"
                    }
                } else {
                    lines += "UwbManager = null"
                }
            } catch (e: Exception) {
                lines += "UwbManager indisponível: ${e.javaClass.simpleName}"
            }
        } else {
            lines += "UWB exige API 31+"
        }

        // android.ranging (APIs novas) — reflexão segura
        try {
            Class.forName("android.ranging.RangingManager")
            lines += "android.ranging.RangingManager: classe presente"
        } catch (_: ClassNotFoundException) {
            lines += "android.ranging.RangingManager: ausente neste SDK/device"
        }

        val summary = when {
            hasFeature && enabled == true -> "UWB disponível e ligado"
            hasFeature && enabled == false -> "UWB presente, mas desligado"
            hasFeature -> "UWB feature declarada"
            else -> "UWB não suportado neste aparelho"
        }

        return Report(hasFeature, managerAvailable, enabled, summary, lines.joinToString("\n"))
    }
}
