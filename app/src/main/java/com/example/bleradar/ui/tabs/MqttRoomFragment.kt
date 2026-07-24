package com.example.bleradar.ui.tabs

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.bleradar.R
import com.example.bleradar.ble.BleScanConfig
import com.example.bleradar.databinding.FragmentMqttRoomBinding
import com.example.bleradar.mqtt.MqttRoomBridge
import com.example.bleradar.ui.RoomMapView
import com.example.bleradar.ui.SimpleRowAdapter
import com.example.bleradar.util.BleNameResolver
import com.example.bleradar.util.SignalUtils

/**
 * Aba MQTT + vários scanners → localização em nível de sala/cômodo.
 */
class MqttRoomFragment : Fragment() {

    private var _binding: FragmentMqttRoomBinding? = null
    private val binding get() = _binding!!
    private val handler = Handler(Looper.getMainLooper())
    private val listAdapter = SimpleRowAdapter()
    private val localSightings = linkedMapOf<String, MqttRoomBridge.Sighting>()
    private var bridge: MqttRoomBridge? = null
    private var scanning = false
    private var connected = false

    private val scanner by lazy {
        (requireContext().getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager)
            .adapter?.bluetoothLeScanner
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val mac = result.device?.address ?: return
            val name = BleNameResolver.resolve(result).displayName
            val prev = localSightings[mac]?.rssi
            val smooth = SignalUtils.smoothRssi(prev, result.rssi)
            localSightings[mac] = MqttRoomBridge.Sighting(mac, name, smooth)
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentMqttRoomBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.rvRooms.layoutManager = LinearLayoutManager(requireContext())
        binding.rvRooms.adapter = listAdapter

        bridge = MqttRoomBridge(
            onStatus = { msg ->
                if (_binding != null) {
                    binding.tvMqttStatus.text = msg
                    connected = msg.startsWith("conectado") || msg.startsWith("reconectado") || msg.startsWith("publicado")
                    binding.btnPublish.isEnabled = connected || msg.contains("publicado")
                }
            },
            onSnapshot = { fixes ->
                if (_binding == null) return@MqttRoomBridge
                val byRoom = fixes.groupBy { it.room }
                binding.roomMap.setRooms(
                    byRoom.map { (room, list) -> RoomMapView.RoomHit(room, list.size) },
                    binding.etRoom.text?.toString()
                )
                listAdapter.submit(
                    fixes.map {
                        "${it.name} → ${it.room}" to
                            "${it.mac} · scanner ${it.scannerId} · RSSI ${it.rssi.toInt()}"
                    }
                )
            }
        )

        binding.btnConnect.setOnClickListener {
            val broker = binding.etBroker.text?.toString()?.trim().orEmpty()
            val scannerId = binding.etScannerId.text?.toString()?.trim().orEmpty().ifBlank { "pi-1" }
            if (broker.isBlank()) {
                Toast.makeText(requireContext(), "Informe o broker MQTT", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            bridge?.connect(broker, scannerId)
            startLocalScan()
        }

        binding.btnPublish.setOnClickListener {
            val scannerId = binding.etScannerId.text?.toString()?.trim().orEmpty().ifBlank { "pi-1" }
            val room = binding.etRoom.text?.toString()?.trim().orEmpty().ifBlank { "sala-A" }
            val top = localSightings.values.sortedByDescending { it.rssi }.take(40)
            if (top.isEmpty()) {
                Toast.makeText(requireContext(), "Nenhum device no scan local ainda", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            bridge?.publishScan(scannerId, room, top)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLocalScan() {
        if (scanning) return
        val le = scanner ?: return
        try {
            le.startScan(null, BleScanConfig.buildSettings(false), scanCallback)
            scanning = true
            // republica a cada 4s enquanto conectado
            handler.post(publishLoop)
        } catch (e: Exception) {
            Toast.makeText(requireContext(), e.message, Toast.LENGTH_LONG).show()
        }
    }

    private val publishLoop = object : Runnable {
        override fun run() {
            if (_binding == null || !scanning) return
            val scannerId = binding.etScannerId.text?.toString()?.trim().orEmpty().ifBlank { "pi-1" }
            val room = binding.etRoom.text?.toString()?.trim().orEmpty().ifBlank { "sala-A" }
            val top = localSightings.values.sortedByDescending { it.rssi }.take(40)
            if (top.isNotEmpty()) bridge?.publishScan(scannerId, room, top)
            handler.postDelayed(this, 4000)
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopLocalScan() {
        handler.removeCallbacks(publishLoop)
        try {
            scanner?.stopScan(scanCallback)
        } catch (_: Exception) {
        }
        scanning = false
    }

    override fun onPause() {
        super.onPause()
        stopLocalScan()
    }

    override fun onDestroyView() {
        stopLocalScan()
        bridge?.disconnect()
        bridge = null
        _binding = null
        super.onDestroyView()
    }
}
