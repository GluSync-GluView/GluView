package com.gluview.app.data.sibionics

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import androidx.core.content.ContextCompat
import com.gluview.app.data.ble.GattOperationQueue
import com.gluview.app.util.AppLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bluetooth do GS1 Eco. Mesmo serviço dos outros Sibionics (FF30/FF31/FF32), em um gerenciador próprio como o do
 * SmartGuide e do Smart 2.0: fila de escrita, reconexão sem prazo e busca pelo nome exato valem só para o Eco, e
 * o código que lê os GS1 não muda.
 *
 * Só leva e traz bytes; quem decide é o [EcoReader]. Tudo roda na thread "eco-ble".
 */
@Singleton
class EcoBleManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appLogger: AppLogger
) : EcoLink {

    private val handler by lazy { Handler(HandlerThread("eco-ble").apply { start() }.looper) }
    private val adapter: BluetoothAdapter? by lazy {
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    }

    @Volatile private var onEvent: ((EcoEvent) -> Unit)? = null
    @Volatile private var onRssi: ((Int) -> Unit)? = null
    /** Número da conexão atual; muda a cada [open] e [close]. */
    private val lastLink = AtomicInteger()
    private val link get() = lastLink.get()

    // Só na thread "eco-ble".
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var linkScan: ScanCallback? = null
    private var receiver: BroadcastReceiver? = null
    private val queue by lazy {
        GattOperationQueue(object : GattOperationQueue.Timer {
            private var pending: Runnable? = null
            override fun start(delayMs: Long, action: () -> Unit) {
                cancel()
                pending = Runnable(action).also { handler.postDelayed(it, delayMs) }
            }
            override fun cancel() { pending?.let(handler::removeCallbacks); pending = null }
        }) { name, reason ->
            appLogger.error(LOG, "Operação Bluetooth falhou", mapOf("operacao" to name, "motivo" to reason))
            lost(link)
        }
    }

    /** Começa a entregar eventos. Chamar antes do primeiro [open]. */
    fun attach(onEvent: (EcoEvent) -> Unit, onRssi: (Int) -> Unit) {
        this.onEvent = onEvent
        this.onRssi = onRssi
        handler.post { registerBluetoothState() }
    }

    fun detach() {
        onEvent = null
        onRssi = null
        close()
        handler.post { receiver?.let { r -> runCatching { context.unregisterReceiver(r) } }; receiver = null }
    }

    // ── EcoLink ────────────────────────────────────────────────────────────────

    override fun open(mac: String, name: String, how: EcoConnect): Int {
        val id = lastLink.incrementAndGet()
        handler.post {
            release()
            // Com o Bluetooth desligado não há o que tentar: o EcoReader espera, e religar o acorda na hora.
            if (id != link || adapter?.isEnabled != true) return@post
            appLogger.usage(LOG, "Conectando", mapOf("forma" to how.name, "mac" to mac))
            when (how) {
                EcoConnect.DIRECT -> connect(id, mac, auto = false)
                EcoConnect.WAIT -> connect(id, mac, auto = true)
                EcoConnect.SCAN -> linkScan = startScan(name, mac) { found ->
                    if (id != link || linkScan == null) return@startScan
                    stopScan(linkScan)
                    linkScan = null
                    connect(id, found, auto = false)
                }
            }
        }
        return id
    }

    override fun close() {
        lastLink.incrementAndGet()
        handler.post { release() }
    }

    override fun send(command: V120Command) {
        // Última barreira: nada que inicie, acerte ou encerre o sensor sai por aqui.
        check(!command.changesSensor) { "leitura passiva não pode ${command.name}" }
        enqueue(command)
    }

    override fun changeSensor(command: V120Command) {
        check(command.changesSensor)
        enqueue(command)
    }

    private fun enqueue(command: V120Command) {
        val id = link
        handler.post { if (id == link) queue.add(command.name) { write(command.wire) } }
    }

    // ── Busca ──────────────────────────────────────────────────────────────────

    /** Procura o transmissor pelo nome exato, com o app aberto; devolve o endereço, ou null se o prazo passar. */
    suspend fun find(name: String, timeoutMs: Long): String? {
        val found = CompletableDeferred<String>()
        var scan: ScanCallback? = null // só na thread "eco-ble"
        handler.post { scan = startScan(name, mac = null) { found.complete(it) } }
        return try { withTimeoutOrNull(timeoutMs) { found.await() } } finally { handler.post { stopScan(scan) } }
    }

    @SuppressLint("MissingPermission")
    private fun startScan(name: String, mac: String?, onFound: (mac: String) -> Unit): ScanCallback? {
        val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner ?: return null
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val seen = result.scanRecord?.deviceName ?: runCatching { result.device.name }.getOrNull()
                // Nome inteiro: um transmissor parecido pode ser o de outra pessoa.
                if (seen != null && !seen.trim().equals(name, ignoreCase = true)) return
                if (seen == null && !result.device.address.equals(mac, ignoreCase = true)) return
                handler.post { onFound(result.device.address) }
            }
            override fun onScanFailed(errorCode: Int) {
                appLogger.error(LOG, "A busca Bluetooth falhou", mapOf("codigo" to errorCode))
            }
        }
        // Com a tela apagada, o Android só entrega resultados de busca com filtro.
        val filters = mac?.let {
            listOf(ScanFilter.Builder().setDeviceName(name).build(), ScanFilter.Builder().setDeviceAddress(it.uppercase()).build())
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        return runCatching { scanner.startScan(filters, settings, callback); callback }.onFailure { e ->
            appLogger.error(LOG, "Não deu para procurar", mapOf("erro" to e::class.simpleName.orEmpty()))
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    private fun stopScan(callback: ScanCallback?) {
        if (callback != null) runCatching { adapter?.bluetoothLeScanner?.stopScan(callback) }
    }

    // ── Conexão ────────────────────────────────────────────────────────────────

    @SuppressLint("MissingPermission")
    private fun connect(id: Int, mac: String, auto: Boolean) {
        gatt = runCatching {
            adapter!!.getRemoteDevice(mac.uppercase()).connectGatt(context, auto, Callback(id), BluetoothDevice.TRANSPORT_LE,
                BluetoothDevice.PHY_LE_1M_MASK, handler)
        }.onFailure { e ->
            appLogger.error(LOG, "Não deu para conectar", mapOf("erro" to e::class.simpleName.orEmpty()))
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    private fun release() {
        stopScan(linkScan)
        linkScan = null
        queue.clear()
        writeChar = null
        gatt?.let { g -> runCatching { g.disconnect() }; runCatching { g.close() } }
        gatt = null
    }

    private fun lost(id: Int) {
        if (id != link) return
        release()
        onEvent?.invoke(EcoEvent.Lost(id))
    }

    private inner class Callback(private val id: Int) : BluetoothGattCallback() {
        private fun mine(g: BluetoothGatt) = id == link && g === gatt

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (!mine(g)) return
            appLogger.usage(LOG, "Conexão mudou", mapOf("estado" to newState, "status" to status))
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> queue.add("descobrir") { g.discoverServices() }
                BluetoothProfile.STATE_DISCONNECTED -> lost(id)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (!mine(g)) return
            queue.finished(status == BluetoothGatt.GATT_SUCCESS, status)
            if (status != BluetoothGatt.GATT_SUCCESS) return
            val service = g.getService(SibionicsBleManager.SERVICE_UUID)
            val notify = service?.getCharacteristic(SibionicsBleManager.NOTIFY_UUID)
            val cccd = notify?.getDescriptor(SibionicsBleManager.CCCD_UUID)
            writeChar = service?.getCharacteristic(SibionicsBleManager.WRITE_UUID)
            if (notify == null || cccd == null || writeChar == null) {
                appLogger.error(LOG, "O aparelho não tem o serviço do transmissor", mapOf("servico" to (service != null)))
                lost(id)
                return
            }
            queue.add("ligar avisos") { g.setCharacteristicNotification(notify, true) && enable(g, cccd) }
            queue.add("ler sinal") { g.readRemoteRssi() }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (!mine(g)) return
            queue.finished(status == BluetoothGatt.GATT_SUCCESS, status)
            if (status == BluetoothGatt.GATT_SUCCESS) onEvent?.invoke(EcoEvent.Ready(id))
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            if (!mine(g)) return
            // O sinal é só informação: falhar aqui não derruba a conexão.
            queue.finished(success = true)
            if (status == BluetoothGatt.GATT_SUCCESS) onRssi?.invoke(rssi)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (mine(g)) queue.finished(status == BluetoothGatt.GATT_SUCCESS, status)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) = received(g, c, value)

        @Deprecated("API < 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            // Nas versões novas o Android chama os dois; o valor já veio no outro.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) received(g, c, c.value?.copyOf() ?: return)
        }

        private fun received(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (mine(g) && c.uuid == SibionicsBleManager.NOTIFY_UUID) onEvent?.invoke(EcoEvent.Packet(id, value))
        }
    }

    @SuppressLint("MissingPermission")
    private fun enable(g: BluetoothGatt, cccd: BluetoothGattDescriptor): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
        } else @Suppress("DEPRECATION") {
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            g.writeDescriptor(cccd)
        }

    @SuppressLint("MissingPermission")
    private fun write(bytes: ByteArray): Boolean {
        val g = gatt ?: return false
        val c = writeChar ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(c, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
        } else @Suppress("DEPRECATION") {
            c.value = bytes
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            g.writeCharacteristic(c)
        }
    }

    // ── Bluetooth do celular ligado e desligado ────────────────────────────────

    /** Quando o rádio inteiro cai, vários aparelhos não avisam pela conexão: o aviso vem daqui. */
    private fun registerBluetoothState() {
        if (receiver != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                    BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> handler.post { if (gatt != null) lost(link) }
                    BluetoothAdapter.STATE_ON -> onEvent?.invoke(EcoEvent.BluetoothOn)
                }
            }
        }
        receiver = r
        runCatching {
            ContextCompat.registerReceiver(context, r, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        }.onFailure { receiver = null }
    }

    private companion object { const val LOG = "SIBIONICS_ECO" }
}
