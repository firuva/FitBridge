package dev.fitbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import java.util.UUID

data class FoundDevice(val name: String?, val address: String, val rssi: Int)

data class GattServiceInfo(val uuid: UUID, val characteristicCount: Int)

/**
 * Minimal BLE client: scan for devices, connect to one, list its GATT services.
 * Protocol work (handshake, sync) is layered on top of this later.
 */
class FitBleClient(
    private val context: Context,
    private val onDevice: (FoundDevice) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onServices: (List<GattServiceInfo>) -> Unit,
) {
    private val manager =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter get() = manager.adapter

    private var scanner: BluetoothLeScanner? = null
    private var gatt: BluetoothGatt? = null
    private var scanning = false

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            onDevice(FoundDevice(device.name, device.address, result.rssi))
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            onStatus("Scan failed (code $errorCode)")
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothGatt.STATE_CONNECTED -> {
                    onStatus("Connected to ${g.device.address}, discovering services…")
                    @SuppressLint("MissingPermission")
                    g.discoverServices()
                }
                BluetoothGatt.STATE_DISCONNECTED -> onStatus("Disconnected")
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                onStatus("Service discovery failed ($status)")
                return
            }
            val services = g.services.map { s: BluetoothGattService ->
                GattServiceInfo(s.uuid, s.characteristics.size)
            }
            onServices(services)
            onStatus("Found ${services.size} services")
        }
    }

    fun isBluetoothEnabled(): Boolean = adapter?.isEnabled == true

    @SuppressLint("MissingPermission")
    fun startScan() {
        if (scanning) return
        scanner = adapter?.bluetoothLeScanner ?: run {
            onStatus("Bluetooth LE is not available")
            return
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner?.startScan(null, settings, scanCallback)
        scanning = true
        onStatus("Scanning…")
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        if (!scanning) return
        scanner?.stopScan(scanCallback)
        scanning = false
    }

    @SuppressLint("MissingPermission")
    fun connect(address: String) {
        stopScan()
        gatt?.close()
        val device: BluetoothDevice = adapter?.getRemoteDevice(address) ?: return
        onStatus("Connecting to $address…")
        gatt = device.connectGatt(
            context,
            false,
            gattCallback,
            BluetoothDevice.TRANSPORT_LE,
        )
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        gatt?.disconnect()
        gatt?.close()
        gatt = null
    }

    fun apiLevelNote(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) "Android 12+ permission model"
        else "Legacy Bluetooth permissions (location)"
}
