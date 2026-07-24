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
import com.example.bleradar.databinding.FragmentCodedPhyBinding
import com.example.bleradar.ui.SimpleRowAdapter
import com.example.bleradar.util.BleNameResolver
import com.example.bleradar.util.SignalUtils

/**
 * Aba Coded PHY / Long Range (ESP32, nRF, etc. anunciando LE Coded).
 */
class CodedPhyFragment : Fragment() {

    private var _binding: FragmentCodedPhyBinding? = null
    private val binding get() = _binding!!
    private val handler = Handler(Looper.getMainLooper())
    private val adapter = SimpleRowAdapter()
    private val devices = linkedMapOf<String, Row>()
    private var scanning = false
    private var farOnly = false

    private data class Row(
        val name: String,
        val rssi: Double,
        val phy: String?,
        val coded: Boolean
    )

    private val scanner by lazy {
        (requireContext().getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager)
            .adapter?.bluetoothLeScanner
    }

    private val callback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val address = result.device?.address ?: return
            val id = BleNameResolver.resolve(result)
            val prev = devices[address]?.rssi
            val smooth = SignalUtils.smoothRssi(prev, result.rssi)
            devices[address] = Row(
                name = id.displayName,
                rssi = smooth,
                phy = BleScanConfig.phyLabel(result),
                coded = BleScanConfig.isCoded(result)
            )
            scheduleUi()
        }

        override fun onScanFailed(errorCode: Int) {
            handler.post {
                Toast.makeText(requireContext(), "Long Range falhou: $errorCode — tentando fallback", Toast.LENGTH_LONG).show()
                startLegacyFallback()
            }
        }
    }

    private var uiScheduled = false
    private val uiRunnable = Runnable {
        uiScheduled = false
        flush()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentCodedPhyBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.rvDevices.layoutManager = LinearLayoutManager(requireContext())
        binding.rvDevices.adapter = adapter
        binding.btnToggle.setOnClickListener { if (scanning) stopScan() else startScan() }
        binding.cbFarOnly.setOnCheckedChangeListener { _, checked ->
            farOnly = checked
            flush()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startScan() {
        val le = scanner ?: return
        devices.clear()
        try {
            le.startScan(null, BleScanConfig.buildSettings(longRange = true), callback)
            scanning = true
            binding.btnToggle.setText(R.string.stop_scan)
            binding.tvStatus.text = getString(R.string.scanning) + " · LR"
            Toast.makeText(requireContext(), R.string.scan_long_range_on, Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(requireContext(), R.string.scan_long_range_fallback, Toast.LENGTH_LONG).show()
            startLegacyFallback()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLegacyFallback() {
        val le = scanner ?: return
        try {
            le.startScan(null, BleScanConfig.buildSettings(false), callback)
            scanning = true
            binding.btnToggle.setText(R.string.stop_scan)
            binding.tvStatus.text = getString(R.string.scanning) + " · legacy"
        } catch (e: Exception) {
            Toast.makeText(requireContext(), e.message, Toast.LENGTH_LONG).show()
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        try {
            scanner?.stopScan(callback)
        } catch (_: Exception) {
        }
        scanning = false
        _binding?.btnToggle?.setText(R.string.start_scan)
        _binding?.tvStatus?.setText(R.string.idle)
    }

    private fun scheduleUi() {
        if (!uiScheduled) {
            uiScheduled = true
            handler.postDelayed(uiRunnable, 250)
        }
    }

    private fun flush() {
        if (_binding == null) return
        var list = devices.entries.toList()
        if (farOnly) list = list.filter { it.value.rssi <= BleScanConfig.FAR_RSSI_MAX }
        list = list.sortedWith(
            compareByDescending<Map.Entry<String, Row>> { it.value.coded }
                .thenByDescending { it.value.rssi }
        )
        binding.tvCount.text = getString(R.string.device_count, list.size)
        adapter.submit(
            list.map { (mac, row) ->
                val phy = row.phy?.let { "PHY $it" } ?: "PHY ?"
                val lr = if (row.coded) " · CODED LR" else ""
                val dist = SignalUtils.formatDistance(SignalUtils.estimateDistanceMeters(row.rssi))
                "${row.name}$lr" to "$mac · RSSI ${row.rssi.toInt()} · $phy · ~$dist"
            }
        )
    }

    override fun onPause() {
        super.onPause()
        stopScan()
    }

    override fun onDestroyView() {
        handler.removeCallbacks(uiRunnable)
        stopScan()
        _binding = null
        super.onDestroyView()
    }
}
