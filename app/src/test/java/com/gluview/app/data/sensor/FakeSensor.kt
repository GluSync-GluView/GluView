package com.gluview.app.data.sensor

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBluetoothGatt
import java.util.UUID

/**
 * O sensor do outro lado da conexão: aceita, responde (ou emudece), manda pacote e cai. Completa o [FakeRadio], que só
 * conta conexões. A classe de teste precisa de `@Config(shadows = [FakeSensor.Gatt::class])`.
 *
 * As respostas chegam pela fila da thread principal, como no aparelho chegam depois da chamada; cada função daqui já
 * espera a fila esvaziar.
 */
internal class FakeSensor(private val mac: String, private val services: List<BluetoothGattService>) {
    /** false = o Android aceita a operação e a resposta nunca vem: a conexão viva e muda. */
    var answers = true
    /** true = o próprio Android recusa a operação na hora (ocupado). */
    var refuses = false
    /** Status da resposta às escritas; outro valor = o sensor recusou. */
    var status = BluetoothGatt.GATT_SUCCESS
    val written = mutableListOf<Pair<UUID, ByteArray>>()
    val subscribed = mutableSetOf<UUID>()
    /** O que o sensor responde quando o app lê; o que não está aqui não é legível. */
    val values = mutableMapOf<UUID, ByteArray>()
    /** Quantas vezes o app pôs a MESMA conexão para esperar o sensor de novo. */
    var rejoins = 0
    /** A última prioridade de conexão pedida pelo app. */
    var priority = BluetoothGatt.CONNECTION_PRIORITY_BALANCED

    init { sensors[mac] = this }

    /** A conexão mais nova que o app abriu; guarde para derrubar mais tarde uma que ele já largou. */
    fun link(): BluetoothGatt = link

    private val link: BluetoothGatt get() = shadowOf(BluetoothAdapter.getDefaultAdapter().getRemoteDevice(mac)).bluetoothGatts.last()
    private val callback: BluetoothGattCallback get() = Shadow.extract<Gatt>(link).gattCallback
    val isOpen: Boolean get() = !Shadow.extract<Gatt>(link).isClosed

    /** O sensor atende a última conexão que o app abriu. */
    fun accept() { subscribed.clear(); callback.onConnectionStateChange(link, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED); idle() }

    fun drop(status: Int = 8) = drop(link, status)
    fun drop(which: BluetoothGatt, status: Int = 8) {
        Shadow.extract<Gatt>(which).gattCallback.onConnectionStateChange(which, status, BluetoothProfile.STATE_DISCONNECTED); idle()
    }

    /** Pacote do sensor. Sem a inscrição confirmada, ou com a conexão fechada, não chega: devolve false. */
    fun send(characteristic: UUID, bytes: ByteArray): Boolean {
        if (!isOpen || characteristic !in subscribed) return false
        val from = services.firstNotNullOf { it.getCharacteristic(characteristic) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) callback.onCharacteristicChanged(link, from, bytes)
        else @Suppress("DEPRECATION") { from.value = bytes; callback.onCharacteristicChanged(link, from) }
        idle()
        return true
    }

    /** Espera as respostas pedidas fora daqui (o app agiu sozinho). */
    fun settle() = idle()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun answer(gatt: Gatt, what: () -> Unit) {
        if (answers) Handler(Looper.getMainLooper()).post { if (!gatt.isClosed) what() }
    }

    @Implements(BluetoothGatt::class)
    internal class Gatt : ShadowBluetoothGatt() {
        @RealObject private lateinit var real: BluetoothGatt
        private val sensor: FakeSensor get() = sensors.getValue(real.device.address)

        @Implementation override fun discoverServices(): Boolean {
            sensor.answer(this) { gattCallback.onServicesDiscovered(real, BluetoothGatt.GATT_SUCCESS) }
            return true
        }
        @Implementation override fun getServices(): List<BluetoothGattService> = sensor.services
        @Implementation override fun getService(uuid: UUID): BluetoothGattService? = sensor.services.firstOrNull { it.uuid == uuid }
        @Implementation override fun setCharacteristicNotification(characteristic: BluetoothGattCharacteristic, enable: Boolean): Boolean = true

        @Implementation protected fun writeDescriptor(descriptor: BluetoothGattDescriptor, value: ByteArray): Int {
            val s = sensor
            if (s.refuses) return BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY
            s.answer(this) {
                val on = !value.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE)
                if (s.status == BluetoothGatt.GATT_SUCCESS) descriptor.characteristic.uuid.let { if (on) s.subscribed += it else s.subscribed -= it }
                gattCallback.onDescriptorWrite(real, descriptor, s.status)
            }
            return BluetoothStatusCodes.SUCCESS
        }
        /** Até o Android 12 o valor vai dentro do próprio descritor. */
        @Implementation override fun writeDescriptor(descriptor: BluetoothGattDescriptor): Boolean {
            @Suppress("DEPRECATION") val value = descriptor.value.copyOf()
            return writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
        }
        @Implementation override fun writeCharacteristic(characteristic: BluetoothGattCharacteristic, value: ByteArray, writeType: Int): Int {
            val s = sensor
            if (s.refuses) return BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY
            s.written += characteristic.uuid to value
            s.answer(this) { gattCallback.onCharacteristicWrite(real, characteristic, s.status) }
            return BluetoothStatusCodes.SUCCESS
        }
        @Implementation override fun writeCharacteristic(characteristic: BluetoothGattCharacteristic): Boolean {
            @Suppress("DEPRECATION") val value = characteristic.value.copyOf()
            return writeCharacteristic(characteristic, value, characteristic.writeType) == BluetoothStatusCodes.SUCCESS
        }
        @Implementation protected fun readCharacteristic(characteristic: BluetoothGattCharacteristic): Boolean {
            val value = sensor.values[characteristic.uuid] ?: return false
            sensor.answer(this) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) gattCallback.onCharacteristicRead(real, characteristic, value, BluetoothGatt.GATT_SUCCESS)
                else @Suppress("DEPRECATION") { characteristic.value = value; gattCallback.onCharacteristicRead(real, characteristic, BluetoothGatt.GATT_SUCCESS) }
            }
            return true
        }
        /** Fica esperando o sensor; quem o faz atender é [accept]. */
        @Implementation override fun connect(): Boolean { sensor.rejoins++; return true }
        @Implementation override fun disconnect() {
            sensor.answer(this) { gattCallback.onConnectionStateChange(real, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_DISCONNECTED) }
        }
        @Implementation override fun requestConnectionPriority(priority: Int): Boolean { sensor.priority = priority; return true }
        @Implementation protected fun readRemoteRssi(): Boolean {
            sensor.answer(this) { gattCallback.onReadRemoteRssi(real, -60, BluetoothGatt.GATT_SUCCESS) }
            return true
        }
    }

    companion object {
        private val sensors = mutableMapOf<String, FakeSensor>()
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** Serviço com as características dadas; as de [notify] têm a inscrição (CCCD). */
        fun service(uuid: UUID, notify: List<UUID> = emptyList(), write: List<UUID> = emptyList()) =
            BluetoothGattService(uuid, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
                notify.forEach { addCharacteristic(BluetoothGattCharacteristic(it, BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                    BluetoothGattCharacteristic.PERMISSION_READ).apply { addDescriptor(BluetoothGattDescriptor(CCCD, BluetoothGattDescriptor.PERMISSION_WRITE)) }) }
                write.forEach { addCharacteristic(BluetoothGattCharacteristic(it, BluetoothGattCharacteristic.PROPERTY_WRITE,
                    BluetoothGattCharacteristic.PERMISSION_WRITE)) }
            }
    }
}
