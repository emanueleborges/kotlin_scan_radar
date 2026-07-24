package com.example.bleradar.model

/**
 * Estado de um dispositivo BLE detectado no scan.
 * Indexado pelo [address] (MAC) para atualizar o mesmo device ao longo do tempo.
 */
data class DeviceInfo(
    val address: String,
    /** Melhor rótulo disponível (nome, fabricante, UUID ou MAC). */
    val displayName: String,
    val rawName: String?,
    val detail: String?,
    /** Tipo inferido (TV, fone, smartphone…). UNKNOWN se o anúncio não revelar. */
    val kind: DeviceKind = DeviceKind.UNKNOWN,
    val rssiRaw: Int,
    val rssiSmoothed: Double,
    val proximity: Proximity,
    /**
     * Direção absoluta estimada (°) via giroscópio + pico de RSSI.
     * null = ainda não mapeado (gire o aparelho durante o scan).
     */
    val bearingDeg: Float? = null,
    /** PHY do anúncio: 1M / 2M / Coded (Long Range), se o stack informar. */
    val phyLabel: String? = null,
    val isCodedPhy: Boolean = false,
    val bond: BondState = BondState.UNPAIRED,
    /** Link GATT ativo (após parear, para Serviços/Bateria/RSSI). */
    val gattConnected: Boolean = false,
    val serviceCount: Int = 0,
    val connectedRssi: Int? = null,
    val batteryPercent: Int? = null,
    val lastSeenMs: Long = System.currentTimeMillis()
)

enum class Proximity(val labelPt: String) {
    VERY_NEAR("Muito perto"),
    NEAR("Perto"),
    MID("Médio"),
    FAR("Longe")
}

enum class BondState(val labelPt: String) {
    UNPAIRED("Não pareado"),
    PAIRING("Pareando…"),
    PAIRED("Pareado"),
    FAILED("Falha no pareamento")
}

/** Estado do link GATT (interno; UI principal é BondState). */
enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    FAILED
}
