package com.gluview.app.data.sensor

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import org.robolectric.Shadows.shadowOf

/** Bluetooth do Robolectric para os testes das fontes: rádio, permissão, pareados, conexões e buscas abertas. */
internal class FakeRadio(private val app: Application) {
    private val adapter: BluetoothAdapter = app.getSystemService(BluetoothManager::class.java).adapter
    private val permissions = arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)

    init {
        shadowOf(adapter).setBleScanAlwaysAvailable(false)
        turn(on = true)
        allow()
    }

    fun turn(on: Boolean) = shadowOf(adapter).setEnabled(on)
    fun allow() = shadowOf(app).grantPermissions(*permissions)
    fun deny() = shadowOf(app).denyPermissions(*permissions)

    /** Sem a permissão, o aparelho lança exceção como no Android de verdade. */
    private fun device(mac: String) = adapter.getRemoteDevice(mac).also { shadowOf(it).setShouldThrowSecurityExceptions(true) }

    fun watch(mac: String) { device(mac) }

    /** Os G7 pareados neste celular passam a ser estes. */
    fun bondG7(vararg macs: String) = shadowOf(adapter).setBondedDevices(
        macs.map { mac -> device(mac).also { shadowOf(it).setName("DXCM" + mac.takeLast(2)) } }.toSet())

    /** Quantas vezes o app abriu conexão com este endereço. */
    fun connections(mac: String): Int = shadowOf(device(mac)).bluetoothGatts.size

    /** O aparelho [mac] aparece nas buscas abertas com o nome [name]. */
    fun found(mac: String, name: String) {
        val device = device(mac).also { shadowOf(it).setName(name) }
        scans().forEach { it.onScanResult(1, ScanResult(device, 0, 1, 0, 255, 127, -60, 0, null, 0L)) }
    }

    fun scans(): List<ScanCallback> = adapter.bluetoothLeScanner?.let { shadowOf(it).scanCallbacks.toList() }.orEmpty()
}
