package com.example.bleradar.util

import com.example.bleradar.model.Proximity
import kotlin.math.max
import kotlin.math.min

/**
 * Utilitários de sinal BLE: suavização de RSSI e classificação de proximidade.
 *
 * Questão 2 (Parte C): função [ema] / [smoothRssi] — média móvel exponencial (EMA).
 * Questão 3 (Parte C): função [proximityFromRssi] — calibração VERY_NEAR / NEAR / MID / FAR.
 */
object SignalUtils {

    /** Peso da amostra nova na EMA (0..1). Quanto maior, mais "ágil" e ruidoso. */
    const val EMA_ALPHA: Double = 0.35

    /**
     * Questão 2: alterne para `false` para retornar o RSSI bruto (sem média móvel).
     * Deixe `true` na entrega final.
     */
    const val USE_EMA: Boolean = true

    /**
     * Média móvel exponencial (EMA):
     *   smoothed = alpha * raw + (1 - alpha) * previous
     *
     * Para experimentar a Questão 2, você pode:
     * - retornar apenas [raw].toDouble() (sem suavização), ou
     * - alterar [EMA_ALPHA] (ex.: 0.1 = mais suave; 0.8 = mais reagente).
     */
    fun ema(previous: Double?, raw: Int, alpha: Double = EMA_ALPHA): Double {
        if (previous == null) return raw.toDouble()
        val a = min(1.0, max(0.0, alpha))
        return a * raw + (1.0 - a) * previous
    }

    /** Alias didático — "média móvel do RSSI". */
    fun smoothRssi(previousSmoothed: Double?, rawRssi: Int): Double =
        if (USE_EMA) ema(previousSmoothed, rawRssi) else rawRssi.toDouble()

    /**
     * Classifica proximidade a partir do RSSI suavizado (dBm).
     * Calibrado no Raspberry Pi 5 (Prática 1 — Questão 3):
     *  VERY_NEAR >= -45
     *  NEAR      >= -60
     *  MID       >= -75
     *  FAR       <  -75
     */
    fun proximityFromRssi(rssiSmoothed: Double): Proximity {
        return when {
            rssiSmoothed >= -45 -> Proximity.VERY_NEAR
            rssiSmoothed >= -60 -> Proximity.NEAR
            rssiSmoothed >= -75 -> Proximity.MID
            else -> Proximity.FAR
        }
    }

/**
 * Mapeia RSSI suavizado para raio relativo no radar (0 = centro, 1 = borda).
 * Sinal forte → próximo do centro.
 */
fun rssiToRadarFraction(rssiSmoothed: Double, minRssi: Double = -100.0, maxRssi: Double = -30.0): Float {
    val clamped = min(maxRssi, max(minRssi, rssiSmoothed))
    val t = (maxRssi - clamped) / (maxRssi - minRssi) // 0 perto, 1 longe
    return t.toFloat().coerceIn(0.05f, 0.95f)
}

/**
 * Distância estimada (m) via path-loss log-distance:
 *   RSSI = txPowerAt1m - 10 * n * log10(d)
 *   d = 10 ^ ((txPowerAt1m - RSSI) / (10 * n))
 *
 * txPowerAt1m típico BLE ≈ -59 dBm; n ≈ 2 (livre) … 3–4 (indoor).
 * Precisão típica 2–10 m — barulhento.
 */
fun estimateDistanceMeters(
    rssiSmoothed: Double,
    txPowerAt1m: Double = -59.0,
    pathLossExponent: Double = 2.8
): Double {
    val n = pathLossExponent.coerceAtLeast(1.0)
    val exponent = (txPowerAt1m - rssiSmoothed) / (10.0 * n)
    return Math.pow(10.0, exponent).coerceIn(0.1, 80.0)
}

fun formatDistance(meters: Double): String =
    if (meters < 10) String.format("%.1f m", meters) else String.format("%.0f m", meters)
}
