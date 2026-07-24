package com.example.bleradar

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.bleradar.ble.BleAdvertiser
import com.example.bleradar.ble.BleBondManager
import com.example.bleradar.ble.BleConnector
import com.example.bleradar.ble.BleScanConfig
import com.example.bleradar.databinding.ActivityMainBinding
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
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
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
    /** Mantém intenção de escanear ao voltar de Configurações / permissões. */
    private var wantScan = false

    private var allVisibleDevices: List<DeviceInfo> = emptyList()
    private var listPage = 0

    private val mainHandler = Handler(Looper.getMainLooper())
    private val publishRunnable = Runnable {
        uiScheduled = false
        flushUi()
    }

    private val bluetoothAdapter: BluetoothAdapter? by lazy {
        val manager = this.getSystemService(BLUETOOTH_SERVICE) as BluetoothManager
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
        } else Toast.makeText(this, R.string.permission_needed, Toast.LENGTH_LONG).show()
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

            val displayName = pickBestName(previous, identity)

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
            Log.d(TAG, "BLE #${devices.size} $displayName | $address | RSSI=$raw")
            scheduleUi()
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            for (r in results) onScanResult(0, r)
        }

        override fun onScanFailed(errorCode: Int) {
            mainHandler.post {
                Log.e(TAG, "onScanFailed code=$errorCode")
                Toast.makeText(this@MainActivity, "Scan falhou: $errorCode", Toast.LENGTH_SHORT).show()
                setScanningUi(false)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Mantém conteúdo entre status bar e barra de navegação (não sob notch/footer)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySafeInsets()

        bondManager = BleBondManager(this) { address, state, message ->
            updateBondState(address, state, message)
        }
        bondManager.register()

        advertiser = BleAdvertiser(this)

        connector = BleConnector(
            context = this,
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

        orientation = OrientationHelper(this) { heading, _ ->
            currentHeadingDeg = heading
            gyroReady = true
            // ~20 Hz na UI (sensor chega mais rápido)
            if (!headingUiScheduled) {
                headingUiScheduled = true
                mainHandler.postDelayed({
                    headingUiScheduled = false
                    if (::binding.isInitialized) {
                        binding.radarView.setHeading(currentHeadingDeg, active = true, fromHardware = true)
                    }
                }, 50)
            }
        }

        binding.rvDevices.layoutManager = LinearLayoutManager(this)
        binding.rvDevices.setHasFixedSize(true)
        binding.rvDevices.itemAnimator = null
        binding.rvDevices.adapter = adapter
        binding.tvDeviceCount.text = getString(R.string.device_count, 0)

        binding.btnToggleScan.setOnClickListener {
            if (scanning || wantScan) {
                wantScan = false
                stopScan()
            } else {
                wantScan = true
                ensurePermissionsAndStart()
            }
        }

        binding.btnPrevPage.setOnClickListener {
            if (listPage > 0) {
                listPage--
                renderDevicePage()
            }
        }
        binding.btnNextPage.setOnClickListener {
            val pages = pageCount()
            if (listPage < pages - 1) {
                listPage++
                renderDevicePage()
            }
        }

        binding.root.postDelayed({
            wantScan = true
            ensurePermissionsAndStart()
            startAdvertisingIfAllowed()
        }, 400)
        binding.root.alpha = 0f
        binding.root.animate().alpha(1f).setDuration(380).start()
        binding.tvLocalDevice.text = getString(R.string.local_device_off, localName)
    }

    override fun onStop() {
        super.onStop()
        // Não zera wantScan: ao voltar de Localização/permissões o scan retoma
        stopScan(keepWant = true)
    }

    override fun onResume() {
        super.onResume()
        if (wantScan && !scanning) {
            mainHandler.postDelayed({
                if (wantScan && !scanning) ensurePermissionsAndStart()
            }, 300)
        }
    }

    override fun onDestroy() {
        wantScan = false
        mainHandler.removeCallbacks(publishRunnable)
        stopOrientation()
        if (::bondManager.isInitialized) bondManager.unregister()
        if (::advertiser.isInitialized) advertiser.stop()
        if (::connector.isInitialized) connector.disconnect(silent = true)
        super.onDestroy()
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
            Toast.makeText(this, R.string.bt_disabled, Toast.LENGTH_LONG).show()
            return
        }
        if (!hasConnectPermission()) {
            Toast.makeText(this, R.string.permission_needed, Toast.LENGTH_LONG).show()
            return
        }
        if (scanning) stopScan()

        Toast.makeText(
            this,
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
            Toast.makeText(this, getString(R.string.pair_failed, e.message ?: "erro"), Toast.LENGTH_LONG).show()
        }
    }

    @SuppressLint("MissingPermission")
    private fun unpairDevice(info: DeviceInfo) {
        val adapterBt = bluetoothAdapter ?: return
        if (!hasConnectPermission()) {
            Toast.makeText(this, R.string.permission_needed, Toast.LENGTH_LONG).show()
            return
        }
        // Encerra GATT se estiver aberto
        if (connector.connectedAddress() == info.address) {
            connector.disconnect(silent = true)
        }
        try {
            bondManager.unpair(adapterBt.getRemoteDevice(info.address))
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.pair_failed, e.message ?: "erro"), Toast.LENGTH_LONG).show()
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
            Toast.makeText(this, R.string.pair_first, Toast.LENGTH_SHORT).show()
            return false
        }
        if (!connector.isConnectedTo(info.address)) {
            openGattAfterPair(info.address)
            Toast.makeText(this, "Abrindo link GATT… tente de novo em 1s", Toast.LENGTH_SHORT).show()
            return false
        }
        return true
    }

    private fun handleControlEvent(event: BleConnector.ControlEvent) {
        when (event) {
            is BleConnector.ControlEvent.Services -> {
                AlertDialog.Builder(this)
                    .setTitle(R.string.services_title)
                    .setMessage(event.text)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
            is BleConnector.ControlEvent.Battery -> {
                Toast.makeText(this, getString(R.string.battery_result, event.percent), Toast.LENGTH_LONG).show()
            }
            is BleConnector.ControlEvent.Message -> {
                Toast.makeText(this, event.text, Toast.LENGTH_SHORT).show()
            }
            is BleConnector.ControlEvent.Error -> {
                Toast.makeText(this, event.text, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun hasConnectPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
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
                Toast.makeText(this, getString(R.string.paired_toast, localName, remote), Toast.LENGTH_LONG).show()
                // Mantém/abre GATT para Serviços/Bateria/RSSI
                if (connector.connectedAddress() != address) openGattAfterPair(address)
            }
            BondState.UNPAIRED -> {
                val label = devices[address]?.displayName ?: address
                Toast.makeText(this, getString(R.string.unpaired_toast, label), Toast.LENGTH_SHORT).show()
                if (connector.connectedAddress() == address) connector.disconnect(silent = true)
            }
            BondState.FAILED -> {
                Toast.makeText(
                    this,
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

    /** Padding extra pelas barras do sistema (notch / gesture nav). */
    private fun applySafeInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.updatePadding(
                left = bars.left + dp(12),
                top = bars.top + dp(8),
                right = bars.right + dp(12),
                bottom = bars.bottom + dp(8)
            )
            insets
        }
        // Remove padding fixo do XML para não somar duas vezes
        binding.root.setPadding(0, 0, 0, 0)
        ViewCompat.requestApplyInsets(binding.root)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
    private fun pickBestName(
        previous: DeviceInfo?,
        identity: BleNameResolver.ResolvedIdentity
    ): String {
        val candidates = listOfNotNull(
            identity.rawName?.takeIf { it.isNotBlank() }?.let { identity.displayName },
            identity.displayName.takeIf { !it.startsWith("BLE ") },
            previous?.rawName?.takeIf { it.isNotBlank() }?.let { previous.displayName },
            previous?.displayName?.takeIf { !it.startsWith("BLE ") },
            identity.displayName,
            previous?.displayName
        )
        return candidates.maxBy { scoreName(it) }
    }

    private fun scoreName(name: String): Int {
        var s = name.length
        if (name.startsWith("BLE ")) s -= 40
        if (name.contains("Mfg 0x")) s -= 20
        if (name.contains("TV", ignoreCase = true) ||
            name.contains("JBL", ignoreCase = true) ||
            name.contains("Samsung", ignoreCase = true) ||
            name.contains("LG", ignoreCase = true) ||
            name.contains("Mac", ignoreCase = true) ||
            name.contains("Sony", ignoreCase = true) ||
            name.contains("Apple", ignoreCase = true)
        ) s += 30
        if (name.contains(' ')) s += 10
        return s
    }

    private fun ensurePermissionsAndStart() {
        val needed = requiredPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isEmpty()) startScanInternal()
        else permissionLauncher.launch(needed.toTypedArray())
    }

    private fun requiredPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startAdvertisingIfAllowed() {
        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADVERTISE) ==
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
            Toast.makeText(this, R.string.bt_disabled, Toast.LENGTH_LONG).show()
            return
        }
        if (!isLocationEnabled()) {
            Toast.makeText(this, R.string.location_needed, Toast.LENGTH_LONG).show()
            try {
                startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            } catch (_: Exception) {
            }
            return
        }
        val leScanner = scanner
        if (leScanner == null) {
            Toast.makeText(this, "BluetoothLeScanner indisponível", Toast.LENGTH_LONG).show()
            return
        }

        devices.clear()
        uiDirty = true
        flushUi()

        val settings = BleScanConfig.buildSettings(longRange = false)
        Log.i(TAG, "startScan")

        try {
            // Garante que não há scan anterior pendente
            try {
                leScanner.stopScan(scanCallback)
            } catch (_: Exception) {
            }
            wantScan = true
            leScanner.startScan(null, settings, scanCallback)
            startOrientation()
            setScanningUi(true)
            Toast.makeText(this, R.string.scan_listing_all, Toast.LENGTH_SHORT).show()
        } catch (e: SecurityException) {
            Toast.makeText(this, R.string.permission_needed, Toast.LENGTH_LONG).show()
        } catch (e: IllegalStateException) {
            Toast.makeText(this, "Bluetooth indisponível: ${e.message}", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Scan falhou: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun isLocationEnabled(): Boolean {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                lm.isLocationEnabled
            } else {
                @Suppress("DEPRECATION")
                lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                    lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            }
        } catch (_: Exception) {
            true // não bloqueia se o serviço não existir
        }
    }

    private fun stopScan(keepWant: Boolean = false) {
        if (!keepWant) wantScan = false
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
            Toast.makeText(this, R.string.gyro_scan_hint, Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, R.string.gyro_manual_hint, Toast.LENGTH_LONG).show()
        }
    }

    private fun stopOrientation() {
        if (::orientation.isInitialized) orientation.stop()
        gyroReady = false
        if (::binding.isInitialized) {
            binding.radarView.setHeadingListener(null)
            binding.radarView.setHeading(currentHeadingDeg, active = false, fromHardware = false)
        }
    }

    private fun setScanningUi(active: Boolean) {
        scanning = active
        binding.btnToggleScan.setText(if (active) R.string.stop_scan else R.string.start_scan)
        binding.tvStatus.text = getString(if (active) R.string.scanning else R.string.idle)
        binding.radarView.setScanning(active)
    }

    private fun scheduleUi() {
        uiDirty = true
        if (!uiScheduled) {
            uiScheduled = true
            mainHandler.postDelayed(publishRunnable, 250)
        }
    }

    private fun flushUi() {
        if (!uiDirty || !::binding.isInitialized) return
        uiDirty = false
        val list = devices.values.sortedByDescending { it.rssiSmoothed }
        allVisibleDevices = list
        val pages = pageCount().coerceAtLeast(1)
        if (listPage >= pages) listPage = pages - 1
        if (listPage < 0) listPage = 0

        binding.radarView.setDevices(list)
        binding.tvDeviceCount.text = getString(R.string.device_count, list.size)
        renderDevicePage()
    }

    private fun pageCount(): Int {
        if (allVisibleDevices.isEmpty()) return 1
        return (allVisibleDevices.size + PAGE_SIZE - 1) / PAGE_SIZE
    }

    private fun renderDevicePage() {
        if (!::binding.isInitialized) return
        val total = allVisibleDevices.size
        val pages = pageCount()
        val start = listPage * PAGE_SIZE
        val end = minOf(start + PAGE_SIZE, total)
        val pageItems = if (total == 0) emptyList() else allVisibleDevices.subList(start, end)

        binding.rvDevices.post {
            adapter.submitList(pageItems.toList())
            val from = if (total == 0) 0 else start + 1
            val to = end
            binding.tvPageLabel.text = getString(R.string.page_label, from, to, total)
            binding.tvPageInfo.text = getString(R.string.page_info, listPage + 1, pages)
            binding.btnPrevPage.isEnabled = listPage > 0
            binding.btnNextPage.isEnabled = listPage < pages - 1
            binding.btnPrevPage.alpha = if (listPage > 0) 1f else 0.4f
            binding.btnNextPage.alpha = if (listPage < pages - 1) 1f else 0.4f
        }
    }

    companion object {
        private const val TAG = "BleRadar"
        private const val PAGE_SIZE = 6
    }
}
