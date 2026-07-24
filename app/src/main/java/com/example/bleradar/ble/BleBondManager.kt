package com.example.bleradar.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import com.example.bleradar.model.BondState

/**
 * Pareamento (bond) / despareamento de dispositivos BLE.
 */
class BleBondManager(
    private val context: Context,
    private val onBond: (address: String, state: BondState, message: String?) -> Unit
) {
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
            val device = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            } ?: return
            val address = device.address ?: return
            val bondState = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
            val prev = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.BOND_NONE)

            when (bondState) {
                BluetoothDevice.BOND_BONDING -> onBond(address, BondState.PAIRING, null)
                BluetoothDevice.BOND_BONDED -> onBond(address, BondState.PAIRED, null)
                BluetoothDevice.BOND_NONE -> {
                    if (prev == BluetoothDevice.BOND_BONDING) {
                        onBond(address, BondState.FAILED, "Pareamento cancelado ou recusado")
                    } else {
                        onBond(address, BondState.UNPAIRED, null)
                    }
                }
            }
        }
    }

    fun register() {
        if (registered) return
        val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
        registered = true
    }

    fun unregister() {
        if (!registered) return
        try {
            context.unregisterReceiver(receiver)
        } catch (_: Exception) {
        }
        registered = false
    }

    @SuppressLint("MissingPermission")
    fun pair(device: BluetoothDevice): Boolean {
        val address = device.address ?: return false
        return try {
            when (device.bondState) {
                BluetoothDevice.BOND_BONDED -> {
                    onBond(address, BondState.PAIRED, "Já estava pareado")
                    true
                }
                BluetoothDevice.BOND_BONDING -> {
                    onBond(address, BondState.PAIRING, null)
                    true
                }
                else -> {
                    onBond(address, BondState.PAIRING, null)
                    // Preferir TRANSPORT_LE quando disponível (pareamento BLE entre devices)
                    val ok = try {
                        val m = device.javaClass.getMethod("createBond", Int::class.javaPrimitiveType)
                        m.invoke(device, 2 /* TRANSPORT_LE */) as Boolean
                    } catch (_: Exception) {
                        device.createBond()
                    }
                    if (!ok) onBond(address, BondState.FAILED, "createBond retornou false")
                    ok
                }
            }
        } catch (e: SecurityException) {
            onBond(address, BondState.FAILED, "Sem permissão BLUETOOTH_CONNECT")
            false
        } catch (e: Exception) {
            onBond(address, BondState.FAILED, e.message)
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun unpair(device: BluetoothDevice): Boolean {
        val address = device.address ?: return false
        return try {
            if (device.bondState == BluetoothDevice.BOND_NONE) {
                onBond(address, BondState.UNPAIRED, null)
                return true
            }
            val method = device.javaClass.getMethod("removeBond")
            val ok = method.invoke(device) as Boolean
            if (!ok) onBond(address, BondState.FAILED, "removeBond retornou false")
            ok
        } catch (e: SecurityException) {
            onBond(address, BondState.FAILED, "Sem permissão para desparear")
            false
        } catch (e: Exception) {
            onBond(address, BondState.FAILED, e.message ?: "Falha ao desparear")
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun currentBondState(device: BluetoothDevice): BondState {
        return when (device.bondState) {
            BluetoothDevice.BOND_BONDED -> BondState.PAIRED
            BluetoothDevice.BOND_BONDING -> BondState.PAIRING
            else -> BondState.UNPAIRED
        }
    }
}
