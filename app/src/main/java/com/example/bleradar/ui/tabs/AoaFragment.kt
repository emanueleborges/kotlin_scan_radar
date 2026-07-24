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
import com.example.bleradar.databinding.FragmentAoaBinding
import com.example.bleradar.locate.AoaCapability
import com.example.bleradar.ui.AnglePlotView
import com.example.bleradar.ui.SimpleRowAdapter
import com.example.bleradar.util.BearingEstimator
import com.example.bleradar.util.BleNameResolver
import com.example.bleradar.util.OrientationHelper
import com.example.bleradar.util.SignalUtils

/**
 * Aba AoA/AoD: Direction Finding estimado (RSSI × heading).
 * CTE real não está disponível no AOSP sem hardware/vendor específico.
 */
class AoaFragment : Fragment() {

    private var _binding: FragmentAoaBinding? = null
    private val binding get() = _binding!!

    private val handler = Handler(Looper.getMainLooper())
    private val bearings = BearingEstimator()
    private val adapter = SimpleRowAdapter()
    private lateinit var orientation: OrientationHelper

    private var scanning = false
    @Volatile private var heading = 0f
    private val rssiMap = linkedMapOf<String, Pair<String, Double>>()

    private val scanner by lazy {
        (requireContext().getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager)
            .adapter?.bluetoothLeScanner
    }

    private val callback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val address = result.device?.address ?: return
            val name = BleNameResolver.resolve(result).displayName
            val prev = rssiMap[address]?.second
            val smooth = SignalUtils.smoothRssi(prev, result.rssi)
            rssiMap[address] = name to smooth
            bearings.update(address, heading, smooth)
            scheduleUi()
        }
    }

    private var uiScheduled = false
    private val uiRunnable = Runnable {
        uiScheduled = false
        flush()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentAoaBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.tvHwStatus.text = AoaCapability.statusText(requireContext()).lineSequence().first()
        binding.rvAngles.layoutManager = LinearLayoutManager(requireContext())
        binding.rvAngles.adapter = adapter

        orientation = OrientationHelper(requireContext()) { h, _ ->
            heading = h
            handler.post {
                if (_binding != null) {
                    binding.anglePlot.setHeading(h)
                    binding.tvHeading.text = "heading ${h.toInt()}°"
                }
            }
        }

        binding.btnToggle.setOnClickListener {
            if (scanning) stopScan() else startScan()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startScan() {
        val le = scanner ?: run {
            Toast.makeText(requireContext(), "Scanner BLE indisponível", Toast.LENGTH_SHORT).show()
            return
        }
        bearings.reset()
        rssiMap.clear()
        try {
            le.startScan(null, BleScanConfig.buildSettings(false), callback)
            orientation.start()
            scanning = true
            binding.btnToggle.setText(R.string.stop_scan)
            Toast.makeText(requireContext(), R.string.aoa_hint, Toast.LENGTH_LONG).show()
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
        if (::orientation.isInitialized) orientation.stop()
        scanning = false
        _binding?.btnToggle?.setText(R.string.start_scan)
    }

    private fun scheduleUi() {
        if (!uiScheduled) {
            uiScheduled = true
            handler.postDelayed(uiRunnable, 300)
        }
    }

    private fun flush() {
        if (_binding == null) return
        val targets = rssiMap.entries.mapNotNull { (mac, pair) ->
            val bearing = bearings.bearingOf(mac) ?: return@mapNotNull null
            val strength = ((pair.second + 100) / 70.0).toFloat().coerceIn(0f, 1f)
            AnglePlotView.Target(pair.first, bearing, strength)
        }.sortedByDescending { it.strength }

        binding.anglePlot.setTargets(targets)
        adapter.submit(
            targets.map {
                it.label to "AoA≈ ${it.angleDeg.toInt()}° · força ${(it.strength * 100).toInt()}%"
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
