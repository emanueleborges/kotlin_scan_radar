package com.example.bleradar.ui.tabs

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.bleradar.ble.BleAdvertiser
import com.example.bleradar.ble.BleBondManager
import com.example.bleradar.ble.BleConnector
import com.example.bleradar.ble.BleScanConfig
import com.example.bleradar.R
import com.example.bleradar.databinding.FragmentRssiPathlossBinding
import com.example.bleradar.model.BondState
import com.example.bleradar.model.ConnectionState
import com.example.bleradar.model.DeviceInfo
import com.example.bleradar.model.DeviceKind
import com.example.bleradar.ui.DeviceAdapter
import com.example.bleradar.util.BearingEstimator
import com.example.bleradar.util.BleNameResolver
import com.example.bleradar.util.OrientationHelper
import com.example.bleradar.util.SignalUtils

/**
 * Scan BLE + pareamento (Parear / Desparear).
 * Após pareado, abre GATT em segundo plano para Serviços / Bateria / RSSI.
 */
class RssiPathLossFragment : Fragment() {

    private var _binding: FragmentRssiPathlossBinding? = null
    private val binding get() = _binding!!
    private lateinit var adapter: DeviceAdapter
    private lateinit var connector: BleConnector
    private lateinit var bondManager: BleBondManager
    private lateinit var advertiser: BleAdvertiser

    private val devices = linkedMapOf<String, DeviceInfo>()
    private var scanning = false
    private var uiDirty = false
    private var uiScheduled = false
    /** Endereço aguardando createBond após GATT conectar (pareamento entre devices). */
    private var pendingPairAddress: String? = null
    private val localName = BleAdvertiser.DEFAULT_NAME

    private lateinit var orientation: OrientationHelper
    private val bearingEstimator = BearingEstimator()
    @Volatile private var currentHeadingDeg = 0f
    @Volatile private var gyroReady = false
    private var headingUiScheduled = false
    private var longRangeMode = false
    private var farOnlyFilter = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val publishRunnable = Runnable {
        uiScheduled = false
        flushUi()
    }

    private val bluetoothAdapter: BluetoothAdapter? by lazy {
        val manager = requireContext().getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        manager.adapter
    }

    private val scanner by lazy { bluetoothAdapter?.bluetoothLeScanner }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result.values.all { it }
        if (granted) {
            startScanInternal()
            startAdvertisingIfAllowed()
        } else Toast.makeText(requireContext(), R.string.permission_needed, Toast.LENGTH_LONG).show()
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val address = device.address ?: return
            val identity = BleNameResolver.resolve(result)

            val raw = result.rssi
            val previous = devices[address]
            val smoothed = SignalUtils.smoothRssi(previous?.rssiSmoothed, raw)
            val proximity = SignalUtils.proximityFromRssi(smoothed)

            val bondFromOs = try {
                bondManager.currentBondState(device)
            } catch (_: Exception) {
                previous?.bond ?: BondState.UNPAIRED
            }

            val displayName = when {
                !identity.rawName.isNullOrBlank() -> identity.displayName
                previous?.rawName != null -> previous.displayName
                previous?.bond == BondState.PAIRED && previous.displayName.isNotBlank() -> previous.displayName
                else -> identity.displayName
            }

            val kind = when {
                identity.kind != DeviceKind.UNKNOWN -> identity.kind
                previous?.kind != null && previous.kind != DeviceKind.UNKNOWN -> previous.kind
                else -> identity.kind
            }

            val bearing = if (gyroReady) {
                bearingEstimator.update(address, currentHeadingDeg, smoothed)
            } else {
                previous?.bearingDeg
            }

            val phy = BleScanConfig.phyLabel(result) ?: previous?.phyLabel
            val coded = BleScanConfig.isCoded(result) || (previous?.isCodedPhy == true)

            devices[address] = DeviceInfo(
                address = address,
                displayName = displayName,
                rawName = identity.rawName ?: previous?.rawName,
                detail = identity.detail ?: previous?.detail,
                kind = kind,
                rssiRaw = raw,
                rssiSmoothed = smoothed,
                proximity = proximity,
                bearingDeg = bearing,
                phyLabel = phy,
                isCodedPhy = coded,
                bond = if (previous?.bond == BondState.PAIRING) BondState.PAIRING else bondFromOs,
                gattConnected = previous?.gattConnected ?: false,
                serviceCount = previous?.serviceCount ?: 0,
                connectedRssi = previous?.connectedRssi,
                batteryPercent = previous?.batteryPercent
            )
            scheduleUi()
        }

        override fun onScanFailed(errorCode: Int) {
            mainHandler.post {
                Toast.makeText(requireContext(), "Scan falhou: $errorCode", Toast.LENGTH_SHORT).show()
                setScanningUi(false)
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentRssiPathlossBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        bondManager = BleBondManager(requireContext()) { address, state, message ->
            updateBondState(address, state, message)
        }
        bondManager.register()

        advertiser = BleAdvertiser(requireContext())

        connector = BleConnector(
            context = requireContext(),
            onState = { address, state, _ -> updateGattState(address, state) },
            onExtras = { address, extras -> updateExtras(address, extras) },
            onControl = { _, event -> handleControlEvent(event) }
        )

        adapter = DeviceAdapter(
            onPair = { info -> pairDevice(info) },
            onUnpair = { info -> unpairDevice(info) },
            onServices = { info ->
                if (!ensurePairedAndLinked(info)) return@DeviceAdapter
                connector.dumpServices()
            },
            onBattery = { info ->
                if (!ensurePairedAndLinked(info)) return@DeviceAdapter
                connector.readBattery()
            },
            onRssi = { info ->
                if (!ensurePairedAndLinked(info)) return@DeviceAdapter
                connector.refreshRssi()
            }
        )

        orientation = OrientationHelper(requireContext()) { heading, _ ->
            currentHeadingDeg = heading
            gyroReady = true
            // ~20 Hz na UI (sensor chega mais rápido)
            if (!headingUiScheduled) {
                headingUiScheduled = true
                mainHandler.postDelayed({
                    headingUiScheduled = false
                    if (_binding != null) {
                        binding.radarView.setHeading(currentHeadingDeg, active = true, fromHardware = true)
                    }
                }, 50)
            }
        }

        binding.rvDevices.layoutManager = LinearLayoutManager(requireContext())
        binding.rvDevices.setHasFixedSize(true)
        binding.rvDevices.itemAnimator = null
        binding.rvDevices.adapter = adapter
        binding.tvDeviceCount.text = getString(R.string.device_count, 0)

        binding.btnToggleScan.setOnClickListener {
            if (scanning) stopScan() else ensurePermissionsAndStart()
        }

        binding.cbLongRange.setOnCheckedChangeListener { _, checked ->
            longRangeMode = checked
            if (scanning) {
                Toast.makeText(
                    requireContext(),
                    if (checked) R.string.scan_long_range_restart else R.string.scan_long_range_off,
                    Toast.LENGTH_SHORT
                ).show()
                restartScan()
            }
        }
        binding.cbFarOnly.setOnCheckedChangeListener { _, checked ->
            farOnlyFilter = checked
            uiDirty = true
            flushUi()
        }

        binding.root.postDelayed({
            ensurePermissionsAndStart()
            startAdvertisingIfAllowed()
        }, 400)
        binding.root.alpha = 0f
        binding.root.animate().alpha(1f).setDuration(380).start()
        binding.tvLocalDevice.text = getString(R.string.local_device_off, localName)
    }

    override fun onStop() {
        super.onStop()
        stopScan()
    }

    override fun onPause() {
        super.onPause()
        // Evita dois scanners BLE ao trocar de aba
        stopScan()
    }

    override fun onDestroyView() {
        mainHandler.removeCallbacks(publishRunnable)
        stopOrientation()
        if (::bondManager.isInitialized) bondManager.unregister()
        if (::advertiser.isInitialized) advertiser.stop()
        if (::connector.isInitialized) connector.disconnect(silent = true)
        _binding = null
        super.onDestroyView()
    }

    /**
     * Pareamento entre este aparelho (Raspberry/BleRadar) e o device da lista:
     * 1) abre link GATT
     * 2) chama createBond (bond no sistema Android)
     */
    @SuppressLint("MissingPermission")
    private fun pairDevice(info: DeviceInfo) {
        val adapterBt = bluetoothAdapter
        if (adapterBt == null || !adapterBt.isEnabled) {
            Toast.makeText(requireContext(), R.string.bt_disabled, Toast.LENGTH_LONG).show()
            return
        }
        if (!hasConnectPermission()) {
            Toast.makeText(requireContext(), R.string.permission_needed, Toast.LENGTH_LONG).show()
            return
        }
        if (scanning) stopScan()

        Toast.makeText(
            requireContext(),
            getString(R.string.pair_started, localName, info.displayName),
            Toast.LENGTH_LONG
        ).show()

        pendingPairAddress = info.address
        devices[info.address]?.let {
            devices[info.address] = it.copy(bond = BondState.PAIRING)
            uiDirty = true
            flushUi()
        }

        try {
            val remote = adapterBt.getRemoteDevice(info.address)
            // Se já estiver pareado, só reabre GATT
            if (remote.bondState == android.bluetooth.BluetoothDevice.BOND_BONDED) {
                pendingPairAddress = null
                bondManager.pair(remote)
                connector.connect(remote)
                return
            }
            // Fluxo entre devices: conectar primeiro, depois bond
            connector.connect(remote)
        } catch (e: Exception) {
            pendingPairAddress = null
            Toast.makeText(requireContext(), getString(R.string.pair_failed, e.message ?: "erro"), Toast.LENGTH_LONG).show()
        }
    }

    @SuppressLint("MissingPermission")
    private fun unpairDevice(info: DeviceInfo) {
        val adapterBt = bluetoothAdapter ?: return
        if (!hasConnectPermission()) {
            Toast.makeText(requireContext(), R.string.permission_needed, Toast.LENGTH_LONG).show()
            return
        }
        // Encerra GATT se estiver aberto
        if (connector.connectedAddress() == info.address) {
            connector.disconnect(silent = true)
        }
        try {
            bondManager.unpair(adapterBt.getRemoteDevice(info.address))
        } catch (e: Exception) {
            Toast.makeText(requireContext(), getString(R.string.pair_failed, e.message ?: "erro"), Toast.LENGTH_LONG).show()
        }
    }

    @SuppressLint("MissingPermission")
    private fun openGattAfterPair(address: String) {
        val adapterBt = bluetoothAdapter ?: return
        try {
            connector.connect(adapterBt.getRemoteDevice(address))
        } catch (_: Exception) {
        }
    }

    private fun ensurePairedAndLinked(info: DeviceInfo): Boolean {
        if (info.bond != BondState.PAIRED) {
            Toast.makeText(requireContext(), R.string.pair_first, Toast.LENGTH_SHORT).show()
            return false
        }
        if (!connector.isConnectedTo(info.address)) {
            openGattAfterPair(info.address)
            Toast.makeText(requireContext(), "Abrindo link GATT… tente de novo em 1s", Toast.LENGTH_SHORT).show()
            return false
        }
        return true
    }

    private fun handleControlEvent(event: BleConnector.ControlEvent) {
        when (event) {
            is BleConnector.ControlEvent.Services -> {
                AlertDialog.Builder(requireContext())
                    .setTitle(R.string.services_title)
                    .setMessage(event.text)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
            is BleConnector.ControlEvent.Battery -> {
                Toast.makeText(requireContext(), getString(R.string.battery_result, event.percent), Toast.LENGTH_LONG).show()
            }
            is BleConnector.ControlEvent.Message -> {
                Toast.makeText(requireContext(), event.text, Toast.LENGTH_SHORT).show()
            }
            is BleConnector.ControlEvent.Error -> {
                Toast.makeText(requireContext(), event.text, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun hasConnectPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun updateBondState(address: String, state: BondState, message: String?) {
        val current = devices[address]
        if (current != null) {
            devices[address] = current.copy(
                bond = state,
                gattConnected = if (state == BondState.UNPAIRED || state == BondState.FAILED) false
                else current.gattConnected,
                serviceCount = if (state == BondState.UNPAIRED) 0 else current.serviceCount,
                connectedRssi = if (state == BondState.UNPAIRED) null else current.connectedRssi,
                batteryPercent = if (state == BondState.UNPAIRED) null else current.batteryPercent
            )
        }

        when (state) {
            BondState.PAIRED -> {
                val remote = devices[address]?.displayName ?: address
                Toast.makeText(requireContext(), getString(R.string.paired_toast, localName, remote), Toast.LENGTH_LONG).show()
                // Mantém/abre GATT para Serviços/Bateria/RSSI
                if (connector.connectedAddress() != address) openGattAfterPair(address)
            }
            BondState.UNPAIRED -> {
                val label = devices[address]?.displayName ?: address
                Toast.makeText(requireContext(), getString(R.string.unpaired_toast, label), Toast.LENGTH_SHORT).show()
                if (connector.connectedAddress() == address) connector.disconnect(silent = true)
            }
            BondState.FAILED -> {
                Toast.makeText(
                    requireContext(),
                    getString(R.string.pair_failed, message ?: getString(R.string.pair_hint)),
                    Toast.LENGTH_LONG
                ).show()
            }
            BondState.PAIRING -> Unit
        }

        uiDirty = true
        flushUi()
    }

    private fun updateGattState(address: String, state: ConnectionState) {
        val current = devices[address] ?: return
        val linked = state == ConnectionState.CONNECTED
        devices[address] = current.copy(
            gattConnected = linked,
            connectedRssi = if (!linked) null else current.connectedRssi,
            serviceCount = if (!linked && state == ConnectionState.DISCONNECTED) 0 else current.serviceCount
        )

        // Pareamento entre devices: após GATT up, solicita bond
        if (state == ConnectionState.CONNECTED && pendingPairAddress == address) {
            pendingPairAddress = null
            val adapterBt = bluetoothAdapter
            if (adapterBt != null) {
                try {
                    @SuppressLint("MissingPermission")
                    val remote = adapterBt.getRemoteDevice(address)
                    bondManager.pair(remote)
                } catch (e: Exception) {
                    updateBondState(address, BondState.FAILED, e.message)
                }
            }
        }

        if (state == ConnectionState.FAILED && pendingPairAddress == address) {
            pendingPairAddress = null
            updateBondState(address, BondState.FAILED, "Não foi possível conectar para parear")
        }

        uiDirty = true
        flushUi()
    }

    private fun updateExtras(address: String, extras: BleConnector.ConnectionExtras) {
        val current = devices[address] ?: return
        val newName = extras.gattName?.takeIf { it.isNotBlank() }
        devices[address] = current.copy(
            displayName = newName ?: current.displayName,
            rawName = newName ?: current.rawName,
            detail = listOfNotNull(
                extras.serviceSummary?.let { "GATT $it" },
                current.detail
            ).distinct().joinToString(" · ").ifBlank { current.detail },
            serviceCount = extras.serviceCount.takeIf { it > 0 } ?: current.serviceCount,
            connectedRssi = extras.remoteRssi ?: current.connectedRssi,
            batteryPercent = extras.batteryPercent ?: current.batteryPercent,
            gattConnected = true
        )
        uiDirty = true
        flushUi()
    }

    private fun ensurePermissionsAndStart() {
        val needed = requiredPermissions().filter {
            ContextCompat.checkSelfPermission(requireContext(), it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isEmpty()) startScanInternal()
        else permissionLauncher.launch(needed.toTypedArray())
    }

    private fun requiredPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startAdvertisingIfAllowed() {
        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.BLUETOOTH_ADVERTISE) ==
                PackageManager.PERMISSION_GRANTED
        } else true

        if (!ok) {
            binding.tvLocalDevice.text = getString(R.string.local_device_off, localName)
            return
        }
        val started = advertiser.start(localName)
        binding.tvLocalDevice.text = if (started || advertiser.isAdvertising()) {
            getString(R.string.local_device, localName)
        } else {
            getString(R.string.local_device_off, localName)
        }
    }

    private fun startScanInternal() {
        if (scanning) return
        val adapterBt = bluetoothAdapter
        if (adapterBt == null || !adapterBt.isEnabled) {
            Toast.makeText(requireContext(), R.string.bt_disabled, Toast.LENGTH_LONG).show()
            return
        }
        val leScanner = scanner
        if (leScanner == null) {
            Toast.makeText(requireContext(), "BluetoothLeScanner indisponível", Toast.LENGTH_LONG).show()
            return
        }

        val settings = BleScanConfig.buildSettings(longRangeMode)

        try {
            leScanner.startScan(null, settings, scanCallback)
            startOrientation()
            setScanningUi(true)
            if (longRangeMode) {
                Toast.makeText(requireContext(), R.string.scan_long_range_on, Toast.LENGTH_SHORT).show()
            }
        } catch (e: SecurityException) {
            Toast.makeText(requireContext(), R.string.permission_needed, Toast.LENGTH_LONG).show()
        } catch (e: IllegalStateException) {
            Toast.makeText(requireContext(), "Bluetooth indisponível: ${e.message}", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            // Alguns rádios rejeitam non-legacy / PHY — cai para scan normal
            if (longRangeMode) {
                longRangeMode = false
                binding.cbLongRange.isChecked = false
                Toast.makeText(requireContext(), R.string.scan_long_range_fallback, Toast.LENGTH_LONG).show()
                try {
                    leScanner.startScan(null, BleScanConfig.buildSettings(false), scanCallback)
                    startOrientation()
                    setScanningUi(true)
                } catch (e2: Exception) {
                    Toast.makeText(requireContext(), "Scan falhou: ${e2.message}", Toast.LENGTH_LONG).show()
                }
            } else {
                Toast.makeText(requireContext(), "Scan falhou: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Para e reinicia o scan (troca Long Range ↔ normal). */
    private fun restartScan() {
        try {
            scanner?.stopScan(scanCallback)
        } catch (_: Exception) {
        }
        scanning = false
        mainHandler.postDelayed({ startScanInternal() }, 200)
    }

    private fun stopScan() {
        try {
            scanner?.stopScan(scanCallback)
        } catch (_: SecurityException) {
        } catch (_: IllegalStateException) {
        }
        mainHandler.removeCallbacks(publishRunnable)
        stopOrientation()
        setScanningUi(false)
    }

    private fun startOrientation() {
        bearingEstimator.reset()
        val src = orientation.start()
        val hasHw = src != OrientationHelper.Source.NONE
        gyroReady = true // bearing com heading (HW ou manual)
        binding.radarView.setHeading(currentHeadingDeg, active = true, fromHardware = hasHw)
        binding.radarView.setHeadingListener { deg ->
            currentHeadingDeg = deg
        }
        if (hasHw) {
            Toast.makeText(requireContext(), R.string.gyro_scan_hint, Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(requireContext(), R.string.gyro_manual_hint, Toast.LENGTH_LONG).show()
        }
    }

    private fun stopOrientation() {
        if (::orientation.isInitialized) orientation.stop()
        gyroReady = false
        if (_binding != null) {
            binding.radarView.setHeadingListener(null)
            binding.radarView.setHeading(currentHeadingDeg, active = false, fromHardware = false)
        }
    }

    private fun setScanningUi(active: Boolean) {
        scanning = active
        binding.btnToggleScan.setText(if (active) R.string.stop_scan else R.string.start_scan)
        binding.tvStatus.text = when {
            !active -> getString(R.string.idle)
            longRangeMode -> getString(R.string.scanning) + " · LR"
            else -> getString(R.string.scanning)
        }
        binding.radarView.setScanning(active)
        binding.cbLongRange.isEnabled = true
    }

    private fun scheduleUi() {
        uiDirty = true
        if (!uiScheduled) {
            uiScheduled = true
            mainHandler.postDelayed(publishRunnable, 250)
        }
    }

    private fun flushUi() {
        if (!uiDirty || _binding == null) return
        uiDirty = false
        var list = devices.values.sortedByDescending { it.rssiSmoothed }
        if (farOnlyFilter) {
            list = list.filter { it.rssiSmoothed <= BleScanConfig.FAR_RSSI_MAX }
        }
        // Com Long Range, prioriza Coded no topo entre os filtrados
        if (longRangeMode) {
            list = list.sortedWith(
                compareByDescending<DeviceInfo> { it.isCodedPhy }
                    .thenByDescending { it.rssiSmoothed }
            )
        }
        val visible = list
        binding.rvDevices.post {
            adapter.submitList(visible.toList())
            binding.radarView.setDevices(visible)
            binding.tvDeviceCount.text = getString(R.string.device_count, visible.size)
        }
    }
}
