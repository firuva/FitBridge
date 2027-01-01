package dev.fitbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper

/**
 * Finds a Galaxy Fit 3 over BLE. The band does not have to be bonded with the
 * phone first: it advertises its name, and the GATT link is opened by address,
 * exactly like the reference implementation does on a fresh phone.
 */
class BandScanner(private val context: Context) {

    /** One advertised band: what the UI needs to offer a connection. */
    data class Found(
        val name: String,
        val address: String,
        val bonded: Boolean,
        val rssi: Int,
    )

    private val handler = Handler(Looper.getMainLooper())
    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager

    private var scanning = false
    private var scanner: BluetoothLeScanner? = null
    private var callback: ScanCallback? = null
    private var timeout: Runnable? = null
    private var onFinished: (() -> Unit)? = null

    /** Names the Fit 3 advertises, including the generic fallback. */
    fun isBandName(name: String): Boolean =
        name.contains("Fit3", ignoreCase = true) ||
            name.contains("R390", ignoreCase = true) ||
            name.contains("Galaxy Fit", ignoreCase = true)

    fun isScanning(): Boolean = scanning

    /**
     * Scans for [durationMs] and reports every band it sees through [onFound]
     * (once per address). [onFinished] runs once when the scan ends, whether
     * it timed out, failed or was stopped.
     */
    @SuppressLint("MissingPermission")
    fun start(
        durationMs: Long = 12_000,
        onFound: (Found) -> Unit,
        onError: (Int) -> Unit,
        onFinished: () -> Unit,
    ) {
        if (scanning) return
        val adapter = manager.adapter ?: run { onError(-1); onFinished(); return }
        val leScanner = runCatching { adapter.bluetoothLeScanner }.getOrNull() ?: run { onError(-1); onFinished(); return }
        val seen = mutableSetOf<String>()
        val scanCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (callback !== this) return
                val device = result.device
                val name = result.scanRecord?.deviceName
                    ?: runCatching { device.name }.getOrNull()
                    ?: return
                if (!isBandName(name)) return
                if (!seen.add(device.address)) return
                val bonded = runCatching {
                    device.bondState == BluetoothDevice.BOND_BONDED
                }.getOrDefault(false)
                onFound(Found(name, device.address, bonded, result.rssi))
            }

            override fun onScanFailed(errorCode: Int) {
                if (callback !== this) return
                try { onError(errorCode) } finally { if (callback === this) finish() }
            }
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanning = true
        scanner = leScanner
        callback = scanCallback
        this.onFinished = onFinished
        val timer = Runnable { if (callback === scanCallback) finish() }
        timeout = timer
        handler.postDelayed(timer, durationMs)
        try {
            leScanner.startScan(null, settings, scanCallback)
        } catch (_: RuntimeException) {
            if (callback === scanCallback) scanCallback.onScanFailed(-1)
        }
    }

    /** Stops an ongoing scan early; [onFinished] runs once. */
    fun stop() {
        if (scanning) finish()
    }

    @SuppressLint("MissingPermission")
    private fun finish() {
        if (!scanning && callback == null) return
        timeout?.let { handler.removeCallbacks(it) }
        timeout = null
        scanning = false
        val activeScanner = scanner
        val activeCallback = callback
        scanner = null
        callback = null
        if (activeScanner != null && activeCallback != null) {
            runCatching { activeScanner.stopScan(activeCallback) }
        }
        val finished = onFinished
        onFinished = null
        finished?.invoke()
    }
}
