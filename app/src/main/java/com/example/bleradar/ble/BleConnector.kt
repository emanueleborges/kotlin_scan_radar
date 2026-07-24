package com.example.bleradar.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.example.bleradar.model.ConnectionState
import java.util.UUID

/**
 * Conexão GATT + controles didáticos sobre o device conectado.
 */
class BleConnector(
    private val context: Context,
    private val onState: (address: String, state: ConnectionState, message: String?) -> Unit,
    private val onExtras: (address: String, extras: ConnectionExtras) -> Unit = { _, _ -> },
    private val onControl: (address: String, event: ControlEvent) -> Unit = { _, _ -> }
) {
    data class ConnectionExtras(
        val serviceCount: Int = 0,
        val gattName: String? = null,
        val remoteRssi: Int? = null,
        val serviceSummary: String? = null,
        val batteryPercent: Int? = null
    )

    sealed class ControlEvent {
        data class Services(val text: String) : ControlEvent()
        data class Battery(val percent: Int) : ControlEvent()
        data class Message(val text: String) : ControlEvent()
        data class Error(val text: String) : ControlEvent()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var currentAddress: String? = null
    private var pendingRead: PendingRead = PendingRead.NONE

    private enum class PendingRead { NONE, NAME, BATTERY }

    private val rssiTicker = object : Runnable {
        @SuppressLint("MissingPermission")
        override fun run() {
            try {
                gatt?.readRemoteRssi()
            } catch (_: Exception) {
            }
            if (gatt != null) mainHandler.postDelayed(this, 2000L)
        }
    }

    fun connectedAddress(): String? = currentAddress?.takeIf { gatt != null }

    fun isConnectedTo(address: String): Boolean =
        connectedAddress() == address

    @SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice) {
        val address = device.address ?: return
        if (currentAddress != null && currentAddress != address) {
            disconnect(silent = true)
        }
        currentAddress = address
        publish(address, ConnectionState.CONNECTING, null)

        try {
            gatt?.close()
            gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            publish(address, ConnectionState.FAILED, "Sem permissão BLUETOOTH_CONNECT")
        } catch (e: Exception) {
            publish(address, ConnectionState.FAILED, e.message)
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect(silent: Boolean = false) {
        mainHandler.removeCallbacks(rssiTicker)
        pendingRead = PendingRead.NONE
        val address = currentAddress
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (_: Exception) {
        }
        gatt = null
        currentAddress = null
        if (!silent && address != null) {
            publish(address, ConnectionState.DISCONNECTED, null)
        }
    }

    @SuppressLint("MissingPermission")
    fun refreshRssi() {
        val g = gatt
        val address = currentAddress
        if (g == null || address == null) {
            control(address ?: "", ControlEvent.Error("Nenhum device conectado"))
            return
        }
        try {
            g.readRemoteRssi()
            control(address, ControlEvent.Message("Lendo RSSI remoto…"))
        } catch (e: Exception) {
            control(address, ControlEvent.Error(e.message ?: "Falha RSSI"))
        }
    }

    @SuppressLint("MissingPermission")
    fun createBond(): Boolean {
        val g = gatt ?: run {
            control(currentAddress ?: "", ControlEvent.Error("Conecte antes de parear"))
            return false
        }
        val address = currentAddress ?: return false
        return try {
            val ok = g.device.createBond()
            control(
                address,
                if (ok) ControlEvent.Message("Pedido de pareamento enviado")
                else ControlEvent.Error("Não foi possível iniciar o pareamento")
            )
            ok
        } catch (e: Exception) {
            control(address, ControlEvent.Error(e.message ?: "Falha ao parear"))
            false
        }
    }

    /** Lista serviços e characteristics legíveis/escrevíveis. */
    @SuppressLint("MissingPermission")
    fun dumpServices() {
        val g = gatt
        val address = currentAddress
        if (g == null || address == null) {
            control("", ControlEvent.Error("Nenhum device conectado"))
            return
        }
        val services = g.services.orEmpty()
        if (services.isEmpty()) {
            control(address, ControlEvent.Error("Nenhum serviço descoberto ainda"))
            return
        }
        val sb = StringBuilder()
        services.forEach { svc ->
            sb.appendLine("● ${shortUuid(svc.uuid)}")
            svc.characteristics.orEmpty().forEach { ch ->
                val props = propsLabel(ch.properties)
                sb.appendLine("   · ${shortUuid(ch.uuid)} [$props]")
            }
        }
        control(address, ControlEvent.Services(sb.toString().trim()))
    }

    /** Lê Battery Level (0x2A19) se existir. */
    @SuppressLint("MissingPermission")
    fun readBattery() {
        val g = gatt
        val address = currentAddress
        if (g == null || address == null) {
            control("", ControlEvent.Error("Nenhum device conectado"))
            return
        }
        val batteryService = g.getService(UUID_BATTERY_SERVICE)
        val level = batteryService?.getCharacteristic(UUID_BATTERY_LEVEL)
        if (level == null) {
            control(address, ControlEvent.Error("Device sem serviço de bateria (0x180F)"))
            return
        }
        pendingRead = PendingRead.BATTERY
        try {
            val ok = g.readCharacteristic(level)
            if (!ok) {
                pendingRead = PendingRead.NONE
                control(address, ControlEvent.Error("Leitura de bateria rejeitada"))
            } else {
                control(address, ControlEvent.Message("Lendo bateria…"))
            }
        } catch (e: Exception) {
            pendingRead = PendingRead.NONE
            control(address, ControlEvent.Error(e.message ?: "Falha ao ler bateria"))
        }
    }

    /** Rediscover services. */
    @SuppressLint("MissingPermission")
    fun rediscoverServices() {
        val g = gatt
        val address = currentAddress
        if (g == null || address == null) {
            control("", ControlEvent.Error("Nenhum device conectado"))
            return
        }
        try {
            g.discoverServices()
            control(address, ControlEvent.Message("Redescobrindo serviços…"))
        } catch (e: Exception) {
            control(address, ControlEvent.Error(e.message ?: "Falha discoverServices"))
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            val address = gatt.device?.address ?: currentAddress ?: return
            mainHandler.post {
                when {
                    status != BluetoothGatt.GATT_SUCCESS -> {
                        mainHandler.removeCallbacks(rssiTicker)
                        publish(address, ConnectionState.FAILED, "GATT status=$status")
                        closeGatt(gatt)
                    }
                    newState == BluetoothProfile.STATE_CONNECTED -> {
                        currentAddress = address
                        publish(address, ConnectionState.CONNECTED, null)
                        try {
                            gatt.discoverServices()
                        } catch (_: SecurityException) {
                        }
                        mainHandler.removeCallbacks(rssiTicker)
                        mainHandler.post(rssiTicker)
                    }
                    newState == BluetoothProfile.STATE_DISCONNECTED -> {
                        mainHandler.removeCallbacks(rssiTicker)
                        publish(address, ConnectionState.DISCONNECTED, null)
                        closeGatt(gatt)
                    }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            val address = gatt.device?.address ?: return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                mainHandler.post {
                    control(address, ControlEvent.Error("discoverServices status=$status"))
                }
                return
            }

            val services = gatt.services.orEmpty()
            val summary = services.take(4).joinToString(", ") { shortUuid(it.uuid) }
            mainHandler.post {
                onExtras(
                    address,
                    ConnectionExtras(
                        serviceCount = services.size,
                        serviceSummary = summary.ifBlank { null }
                    )
                )
                control(address, ControlEvent.Message("${services.size} serviços descobertos"))
            }
            pendingRead = PendingRead.NAME
            readDeviceName(gatt)
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            handleCharacteristicRead(gatt, characteristic, characteristic.value, status)
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int
        ) {
            handleCharacteristicRead(gatt, characteristic, value, status)
        }

        override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) return
            val address = gatt.device?.address ?: return
            mainHandler.post {
                onExtras(address, ConnectionExtras(remoteRssi = rssi))
            }
        }
    }

    private fun handleCharacteristicRead(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray?,
        status: Int
    ) {
        val address = gatt.device?.address ?: return
        if (status != BluetoothGatt.GATT_SUCCESS) {
            mainHandler.post {
                control(address, ControlEvent.Error("Leitura falhou status=$status"))
            }
            pendingRead = PendingRead.NONE
            return
        }
        when (characteristic.uuid) {
            UUID_DEVICE_NAME -> {
                val name = value?.toString(Charsets.UTF_8)?.trim()?.takeIf { it.isNotBlank() }
                if (name != null) {
                    mainHandler.post {
                        onExtras(address, ConnectionExtras(gattName = name))
                    }
                }
            }
            UUID_BATTERY_LEVEL -> {
                val percent = value?.firstOrNull()?.toInt()?.and(0xFF)
                if (percent != null) {
                    mainHandler.post {
                        onExtras(address, ConnectionExtras(batteryPercent = percent))
                        control(address, ControlEvent.Battery(percent))
                    }
                }
            }
        }
        pendingRead = PendingRead.NONE
    }

    @SuppressLint("MissingPermission")
    private fun readDeviceName(gatt: BluetoothGatt) {
        val gap = gatt.getService(UUID_GENERIC_ACCESS) ?: return
        val nameChar = gap.getCharacteristic(UUID_DEVICE_NAME) ?: return
        try {
            gatt.readCharacteristic(nameChar)
        } catch (_: Exception) {
        }
    }

    private fun closeGatt(g: BluetoothGatt) {
        try {
            g.close()
        } catch (_: Exception) {
        }
        if (gatt === g) {
            gatt = null
            currentAddress = null
        }
    }

    private fun publish(address: String, state: ConnectionState, message: String?) {
        onState(address, state, message)
    }

    private fun control(address: String, event: ControlEvent) {
        mainHandler.post { onControl(address, event) }
    }

    private fun shortUuid(uuid: UUID): String {
        val s = uuid.toString().uppercase()
        return if (s.startsWith("0000") && s.contains("-0000-1000-8000-00805F9B34FB")) {
            "0x${s.substring(4, 8)}"
        } else {
            s.take(8)
        }
    }

    private fun propsLabel(properties: Int): String {
        val parts = mutableListOf<String>()
        if (properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) parts += "R"
        if (properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) parts += "W"
        if (properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) parts += "Wn"
        if (properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) parts += "N"
        if (properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) parts += "I"
        return parts.joinToString("").ifBlank { "-" }
    }

    companion object {
        val UUID_GENERIC_ACCESS: UUID = UUID.fromString("00001800-0000-1000-8000-00805f9b34fb")
        val UUID_DEVICE_NAME: UUID = UUID.fromString("00002a00-0000-1000-8000-00805f9b34fb")
        val UUID_BATTERY_SERVICE: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
        val UUID_BATTERY_LEVEL: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
    }
}
