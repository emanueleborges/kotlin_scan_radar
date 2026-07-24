package com.example.bleradar.model

/**
 * Tipo de produto inferido do anúncio BLE / Class of Device / nome.
 * É uma estimativa: muitos devices BLE não anunciam categoria.
 */
enum class DeviceKind(val labelPt: String) {
    TV("TV"),
    SMARTPHONE("Smartphone"),
    TABLET("Tablet"),
    COMPUTER("Computador"),
    WATCH("Relógio"),
    HEADPHONES("Fone de ouvido"),
    SPEAKER("Caixa de som"),
    HEADSET("Headset"),
    REMOTE("Controle remoto"),
    KEYBOARD_MOUSE("Teclado/Mouse"),
    WEARABLE("Wearable"),
    BEACON("Beacon"),
    HEALTH("Sensor saúde"),
    CAR("Veículo"),
    PRINTER("Impressora"),
    UNKNOWN("Desconhecido")
}
