package com.example.bleradar.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import java.util.UUID

/**
 * Torna este aparelho (ex.: Raspberry) descobertaível via BLE,
 * para o outro dispositivo (ex.: celular) poder vê-lo e parear.
 */
class BleAdvertiser(private val context: Context) {

    private var advertiser: BluetoothLeAdvertiser? = null
    private var advertising = false

    private val callback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            advertising = true
            Log.i(TAG, "Advertising iniciado")
        }

        override fun onStartFailure(errorCode: Int) {
            advertising = false
            Log.w(TAG, "Advertising falhou: $errorCode")
        }
    }

    @SuppressLint("MissingPermission")
    fun start(localName: String = DEFAULT_NAME): Boolean {
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            ?: return false
        if (!adapter.isEnabled) return false

        try {
            adapter.name = localName
        } catch (_: Exception) {
        }

        advertiser = adapter.bluetoothLeAdvertiser ?: return false
        if (advertising) return true

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .setTimeout(0)
            .build()

        // Pacote de anúncio ≤ 31 bytes: UUID no ADV, nome na scan response
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()

        val scanResponse = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .build()

        return try {
            advertiser?.startAdvertising(settings, data, scanResponse, callback)
            true
        } catch (e: Exception) {
            Log.w(TAG, "startAdvertising: ${e.message}")
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        try {
            advertiser?.stopAdvertising(callback)
        } catch (_: Exception) {
        }
        advertising = false
    }

    fun isAdvertising(): Boolean = advertising

    companion object {
        private const val TAG = "BleAdvertiser"
        const val DEFAULT_NAME = "BleRadar-Pi"
        val SERVICE_UUID: UUID = UUID.fromString("0000FFF0-0000-1000-8000-00805F9B34FB")
    }
}
