package com.example.bleradar.util

/**
 * Estima a direção (bearing) de cada device BLE a partir do heading do giroscópio
 * e do pico de RSSI: gire o aparelho; o heading no sinal mais forte ≈ direção do device.
 */
class BearingEstimator {

    private data class Track(
        var peakRssi: Double,
        var bearingDeg: Float,
        /** Últimas amostras (heading, peso) para média circular. */
        val recent: ArrayDeque<Pair<Float, Float>> = ArrayDeque()
    )

    private val tracks = HashMap<String, Track>()

    fun reset() {
        tracks.clear()
    }

    /**
     * Atualiza estimativa. Retorna bearing absoluto (°) ou null se ainda insuficiente.
     */
    fun update(address: String, headingDeg: Float, rssi: Double): Float? {
        val heading = OrientationHelper.normalizeDeg(headingDeg)
        // Peso: sinal forte conta mais (RSSI −90 → ~0; −30 → ~1)
        val weight = ((rssi + 95.0) / 65.0).coerceIn(0.05, 1.0).toFloat()

        val track = tracks.getOrPut(address) {
            Track(peakRssi = rssi, bearingDeg = heading)
        }

        track.recent.addLast(heading to weight)
        while (track.recent.size > MAX_SAMPLES) track.recent.removeFirst()

        // Novo pico: trava bearing no heading atual
        if (rssi >= track.peakRssi - PEAK_TOLERANCE_DB) {
            if (rssi > track.peakRssi) track.peakRssi = rssi
            val mean = OrientationHelper.weightedCircularMean(track.recent.toList())
            if (mean != null) track.bearingDeg = mean
        }

        // Decaimento lento do pico para permitir re-localizar
        track.peakRssi -= PEAK_DECAY_DB

        return track.bearingDeg
    }

    fun bearingOf(address: String): Float? = tracks[address]?.bearingDeg

    companion object {
        private const val MAX_SAMPLES = 24
        private const val PEAK_TOLERANCE_DB = 3.0
        private const val PEAK_DECAY_DB = 0.02
    }
}
