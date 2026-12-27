package com.gluview.app.data.sibionics

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import com.gluview.app.data.ble.GattOperationQueue
import com.gluview.app.data.sensor.openGatt
import com.gluview.app.data.source.LinkWatch
import com.gluview.app.util.AppLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * GATT BLE do sensor Sibionics (Frente B / B1), usando a API nativa do Android.
 * UUIDs confirmados nos APKs e no Juggluco:
 *   service FF30 · notify FF31 (sensor→app) · write FF32 (app→sensor) · CCCD 2902
 *
 * Pacotes chegam CRUS (cifrados) e são entregues ao listener para decodificação.
 * Uma operação por vez ([GattOperationQueue]): sem resposta em 10 s, a conexão é derrubada. Aberta e sem pacote por
 * [SILENCE_MS], também. Quem abre outra é o SibionicsBleSource.
 *
 * Permissões (Android 12+): BLUETOOTH_SCAN + BLUETOOTH_CONNECT — verificadas antes de chamar.
 */
@Singleton
class SibionicsBleManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appLogger: AppLogger
) {
    interface Listener {
        /** true só com os avisos da FF31 ligados, ou no primeiro pacote se o sensor recusou ligá-los: antes não há glicemia. */
        fun onConnectionChanged(connected: Boolean)
        fun onPacket(raw: ByteArray)
        fun onRssi(rssi: Int)
        /** CCCD escrito (ou sensor sem CCCD) — enviar comando inicial se o protocolo exigir. */
        fun onReady()
        /**
         * O rádio Bluetooth do SISTEMA acabou de ser ligado pelo usuário (Configurações/painel
         * rápido). Diferente de [onConnectionChanged], que depende do callback GATT do sensor
         * (não confiável quando o rádio inteiro cai — muitos aparelhos nunca disparam
         * `onConnectionStateChange` nesse caso), este evento vem do próprio adapter do sistema.
         * A fonte deve tentar reconectar imediatamente em vez de esperar o próximo passo do
         * cronograma de backoff.
         */
        fun onBluetoothTurnedOn() {}
    }

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("0000ff30-0000-1000-8000-00805f9b34fb")
        val NOTIFY_UUID:  UUID = UUID.fromString("0000ff31-0000-1000-8000-00805f9b34fb")
        val WRITE_UUID:   UUID = UUID.fromString("0000ff32-0000-1000-8000-00805f9b34fb")
        val CCCD_UUID:    UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val LOG = "SIBIONICS_BLE"

        /** O sensor manda um pacote por minuto. Sem nenhum por este tempo a conexão está morta, mesmo que pareça aberta. */
        internal const val SILENCE_MS = 5 * 60_000L
        /** Dono da busca aberta pela tela. */
        private val SCREEN = Any()

        /** Nome que a busca aceita: a família "LT…" dos GS1. Preso por SibionicsScanFilterTest. */
        internal fun acceptsScanName(name: String?): Boolean =
            name != null && name.startsWith("LT", ignoreCase = true)
    }

    private val adapter: BluetoothAdapter? by lazy {
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    }

    // ── Rádio do sistema ligado/desligado ───────────────────────────────────────
    // Registrado uma vez (singleton de app, nunca desregistrado — vive com o processo).
    // Cobre o caso em que o usuário desliga o Bluetooth pelas Configurações com uma conexão GATT
    // ativa: em vários aparelhos (incl. Samsung/One UI) o callback `onConnectionStateChange` do
    // GATT NUNCA dispara quando é o rádio inteiro que cai — sem isso, o app fica "achando" que
    // ainda está conectado e nunca entra no cronograma de reconexão.
    init {
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                    BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                        if (isOpen) {
                            appLogger.error(LOG, "Bluetooth do sistema desligado — forçando estado desconectado")
                            disconnect()
                        }
                    }
                    BluetoothAdapter.STATE_ON -> {
                        appLogger.usage(LOG, "Bluetooth do sistema religado")
                        listener?.onBluetoothTurnedOn()
                    }
                }
            }
        }
        runCatching {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }.onFailure { e ->
            appLogger.error(LOG, "Falha ao registrar receiver de estado do Bluetooth",
                mapOf("erro" to (e::class.simpleName ?: "?")))
        }
    }

    /** Conexão e fila mudam juntas sob esta trava. Nunca chamar o [listener] com ela: ele tem as travas dele. */
    private val gattLock = Any()
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    /** Já avisou [Listener.onConnectionChanged] com true nesta conexão. */
    private var announced = false
    @Volatile private var listener: Listener? = null
    @Volatile private var targetMac: String? = null
    private val isOpen: Boolean get() = synchronized(gattLock) { gatt != null }

    private val handler = Handler(Looper.getMainLooper())
    private val silence = LinkWatch(SILENCE_MS)
    private val queue = GattOperationQueue(object : GattOperationQueue.Timer {
        private var pending: Runnable? = null
        override fun start(delayMs: Long, action: () -> Unit) {
            cancel()
            pending = Runnable { synchronized(gattLock, action) }.also { handler.postDelayed(it, delayMs) }
        }
        override fun cancel() { pending?.let(handler::removeCallbacks); pending = null }
    }) { name, reason ->
        val stuck = gatt // aqui a trava está com quem chamou
        handler.post { lose(stuck, "$name: $reason") }
    }

    /**
     * Nome anunciado pelo dispositivo atualmente conectado, quando o sistema o conhece.
     * É a identidade verificável do rádio (ver [com.gluview.app.data.sensor.SensorIdentityMatcher]):
     * o endereço sozinho não diz de qual sensor ele é, o nome diz.
     */
    @Volatile var connectedDeviceName: String? = null
        private set

    fun setListener(l: Listener?) { listener = l }

    // ── Scan (tela de seleção do sensor) ──────────────────────────────────────
    private var scanCallback: ScanCallback? = null
    private var scanOwner: Any? = null

    /**
     * Devolve false quando nem dá para começar (Bluetooth desligado) — L20: antes voltava em
     * silêncio e a tela ficava "procurando" para sempre. [onFailed] = o sistema recusou o scan.
     *
     * Só há uma busca por vez, e só o [owner] dela a encerra em [stopScan]. Com [onlyIfFree], devolve false
     * em vez de tomar o lugar de uma em andamento: a busca automática da reconexão não apaga a lista da tela.
     *
     * [knownName]: nome com que o sensor já conectou antes, se houver.
     */
    @Synchronized
    @SuppressLint("MissingPermission")
    fun startScan(
        owner: Any = SCREEN,
        onlyIfFree: Boolean = false,
        knownName: String? = null,
        onFailed: (errorCode: Int) -> Unit = {},
        onFound: (name: String?, mac: String, rssi: Int) -> Unit
    ): Boolean {
        val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner ?: run {
            appLogger.error(LOG, "bluetoothLeScanner indisponível (BT desligado?)")
            return false
        }
        if (onlyIfFree && scanCallback != null) {
            appLogger.usage(LOG, "Já há uma busca em andamento — esta fica para depois")
            return false
        }
        scanOwner?.let(::stopScan)
        // SEM filtro de serviço: sensores Sibionics conectados a outro app param de anunciar
        // o serviço ff30, e alguns só colocam ff30 no scan response. Scaneando tudo e
        // identificando pelo nome (família "LT…") garantimos enxergar o sensor real.
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.device.name
                    ?: result.scanRecord?.deviceName  // às vezes só vem no scan record
                // Só loga/reporta sensores Sibionics (nome "LT…"): reduz ruído e flood de log.
                if (acceptsScanName(name)) {
                    android.util.Log.d(LOG, "Scan: name='$name' " +
                        "mac=${result.device.address} rssi=${result.rssi}")
                    onFound(name, result.device.address, result.rssi)
                }
            }
            override fun onScanFailed(errorCode: Int) {
                appLogger.error(LOG, "Scan BLE falhou", mapOf("errorCode" to errorCode))
                forgetScan(this)
                onFailed(errorCode)
            }
        }
        scanCallback = cb
        scanOwner = owner
        val filters = screenOffFilters(knownName)
        scanner.startScan(filters, settings, cb)   // null = sem filtro, mostra todos
        appLogger.usage(LOG, "Scan iniciado", mapOf("comFiltro" to (filters != null)))
        return true
    }

    /** Com a tela apagada o Android suspende a busca sem filtro. Só aí ela vai com um: ele deixa de fora quem não anuncia o serviço. */
    private fun screenOffFilters(knownName: String?): List<ScanFilter>? {
        if (context.getSystemService(PowerManager::class.java)?.isInteractive != false) return null
        return listOfNotNull(
            ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build(),
            knownName?.takeIf { it.isNotBlank() }?.let { ScanFilter.Builder().setDeviceName(it).build() }
        )
    }

    @Synchronized
    @SuppressLint("MissingPermission")
    fun stopScan(owner: Any = SCREEN) {
        if (owner !== scanOwner) return
        val cb = scanCallback
        scanCallback = null
        scanOwner = null
        cb?.let { adapter?.bluetoothLeScanner?.stopScan(it) }
    }

    /** O sistema recusou a busca [cb]: ela não está em andamento. */
    @Synchronized
    private fun forgetScan(cb: ScanCallback) {
        if (scanCallback === cb) { scanCallback = null; scanOwner = null }
    }

    // ── Conexão ────────────────────────────────────────────────────────────────

    /**
     * Abre uma conexão no lugar da que houver. Com [wait], o próprio Android espera o sensor aparecer, sem prazo e com o
     * celular dormindo; sem ele, tenta na hora e desiste em cerca de 30 s. False = nem deu para começar, e o [listener]
     * não é avisado: quem chamou tenta de novo depois.
     */
    @SuppressLint("MissingPermission")
    fun connect(mac: String, wait: Boolean = false): Boolean {
        val a = adapter ?: run { appLogger.error(LOG, "BluetoothAdapter==null"); return false }
        val device = runCatching { a.getRemoteDevice(mac) }.getOrNull() ?: run {
            appLogger.error(LOG, "MAC inválido", mapOf("mac" to mac))
            return false
        }
        appLogger.usage(LOG, "Conectando", mapOf("mac" to mac, "espera" to wait))
        // O aviso do Android pode chegar antes de connectGatt devolver: a trava o segura até [gatt] estar no lugar.
        return synchronized(gattLock) {
            release()
            targetMac = mac
            gatt = openGatt(appLogger, LOG) { device.connectGatt(context, wait, gattCallback, BluetoothDevice.TRANSPORT_LE) }
            gatt != null
        }
    }

    fun disconnect() {
        appLogger.usage(LOG, "Desconectando (solicitação interna)")
        synchronized(gattLock) { release() }
        listener?.onConnectionChanged(false)
    }

    /** Derruba a conexão que ficou muda. Chamado também com o celular dormindo, quando os temporizadores daqui param. */
    fun checkLink() {
        if (silence.expired()) lose(synchronized(gattLock) { gatt }, "sem pacote há ${SILENCE_MS / 60_000} min")
    }

    /** Chamar com [gattLock] travado. */
    @SuppressLint("MissingPermission")
    private fun release() {
        queue.clear()
        silence.closed()
        gatt?.let { g -> runCatching { g.disconnect() }; runCatching { g.close() } }
        gatt = null
        writeChar = null
        announced = false
        connectedDeviceName = null
    }

    /** A conexão [g] acabou, ou não serve mais. De uma já trocada, não mexe na nova. */
    private fun lose(g: BluetoothGatt?, reason: String) {
        synchronized(gattLock) {
            if (g == null || g !== gatt) return
            release()
        }
        appLogger.error(LOG, "Conexão encerrada", mapOf("motivo" to reason, "mac" to (targetMac ?: "?")))
        listener?.onConnectionChanged(false)
    }

    /** Põe na fila um comando para a FF32. Se o Android o recusar ou o sensor não responder, a conexão é derrubada. */
    fun writeCommand(bytes: ByteArray) = synchronized(gattLock) {
        val g = gatt
        val ch = writeChar
        if (g == null || ch == null) {
            appLogger.error(LOG, "Comando sem conexão pronta", mapOf("gatt" to (g != null), "ff32" to (ch != null), "hex" to bytes.toHex()))
        } else queue.add("enviar comando") {
            write(g, ch, bytes).also { ok ->
                if (ok) appLogger.usage(LOG, "FF32 enviado", mapOf("bytes" to bytes.size, "hex" to bytes.toHex()))
                else appLogger.error(LOG, "FF32 falhou", mapOf("bytes" to bytes.size, "hex" to bytes.toHex()))
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun write(g: BluetoothGatt, ch: BluetoothGattCharacteristic, bytes: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(ch, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
        } else @Suppress("DEPRECATION") {
            ch.value = bytes
            ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            g.writeCharacteristic(ch)
        }

    @SuppressLint("MissingPermission")
    private fun enable(g: BluetoothGatt, cccd: BluetoothGattDescriptor): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
        } else @Suppress("DEPRECATION") {
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            g.writeDescriptor(cccd)
        }

    private val gattCallback = object : BluetoothGattCallback() {
        /** Um aviso atrasado da conexão anterior não pode mexer na atual. */
        private inline fun ifMine(g: BluetoothGatt, step: () -> Unit): Boolean = synchronized(gattLock) {
            (g === gatt).also { if (it) step() }
        }

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            val stateName = when (newState) {
                BluetoothProfile.STATE_CONNECTED    -> "CONNECTED"
                BluetoothProfile.STATE_DISCONNECTED -> "DISCONNECTED"
                BluetoothProfile.STATE_CONNECTING   -> "CONNECTING"
                else                                -> "UNKNOWN($newState)"
            }
            val mine = ifMine(g) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    connectedDeviceName = runCatching { g.device?.name }.getOrNull()
                    silence.opened()
                    queue.add("descobrir serviços") { g.discoverServices() }
                }
            }
            appLogger.usage(LOG, "Estado GATT mudou",
                mapOf("mac" to (targetMac ?: "?"), "state" to stateName, "gattStatus" to status, "conexaoAtual" to mine))
            if (newState == BluetoothProfile.STATE_DISCONNECTED) lose(g, "o Android avisou a queda (status $status)")
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) return lose(g, "descoberta de serviços falhou (status $status)")
            // Loga todos os serviços encontrados — útil para confirmar UUIDs no SB01/SB02
            appLogger.usage(LOG, "Serviços GATT descobertos",
                mapOf("services" to g.services.joinToString { svc -> "${svc.uuid}(chars=${svc.characteristics.size})" }))

            val service = g.getService(SERVICE_UUID)
            val notify  = service?.getCharacteristic(NOTIFY_UUID)
            val write   = service?.getCharacteristic(WRITE_UUID)
            if (notify == null || write == null) {
                appLogger.error(LOG, "Characteristics FF31/FF32 ausentes",
                    mapOf("servicoEncontrado" to (service != null), "ff31" to (notify != null), "ff32" to (write != null)))
                return lose(g, "o aparelho não tem o serviço do sensor")
            }

            val cccd = notify.getDescriptor(CCCD_UUID)
            val mine = ifMine(g) {
                queue.finished(success = true)
                writeChar = write
                if (cccd == null) g.setCharacteristicNotification(notify, true)
                else queue.add("ligar avisos") { g.setCharacteristicNotification(notify, true) && enable(g, cccd) }
                g.readRemoteRssi() // só informação: fora da fila, porque a falta de resposta não derruba nada
            }
            // Sensor sem CCCD: notificações podem chegar mesmo assim (comportamento comum em sensores Sibionics mais antigos).
            if (mine && cccd == null) {
                appLogger.usage(LOG, "CCCD ausente — seguindo sem ele")
                announce(g)
                listener?.onReady()
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (!ifMine(g) { queue.finished(success = true) }) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                appLogger.usage(LOG, "CCCD escrito — notificações FF31 habilitadas")
                announce(g)
            } else {
                // Alguns sensores continuam streamando mesmo com CCCD com falha de escrita: segue, e só conta como conectado
                // no primeiro pacote. Se nenhum vier, o prazo de silêncio derruba a conexão.
                appLogger.error(LOG, "Escrita CCCD retornou erro (sensor pode funcionar mesmo assim)", mapOf("status" to status))
            }
            listener?.onReady()
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            // O sensor respondeu: a conversa está viva mesmo que ele não tenha gostado do comando.
            if (!ifMine(g) { queue.finished(success = true) } || status == BluetoothGatt.GATT_SUCCESS) return
            appLogger.error(LOG, "O sensor recusou o comando", mapOf("status" to status))
        }

        // API 33+: valor entregue diretamente no callback
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) = received(g, ch, value)

        // API < 33
        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            // Cópia: o Android reaproveita a característica no pacote seguinte.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) received(g, ch, ch.value?.copyOf() ?: return)
        }

        private fun received(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            if (ch.uuid != NOTIFY_UUID || !ifMine(g) { silence.packet() }) return
            appLogger.usage(LOG, "Pacote FF31", mapOf("bytes" to value.size, "hex" to value.toHex(24)))
            announce(g)
            listener?.onPacket(value)
        }

        private fun announce(g: BluetoothGatt) {
            var first = false
            ifMine(g) { first = !announced; announced = true }
            if (first) listener?.onConnectionChanged(true)
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && ifMine(g) {}) {
                val qualidade = when {
                    rssi >= -60 -> "excelente"
                    rssi >= -70 -> "bom"
                    rssi >= -80 -> "razoável"
                    else        -> "fraco"
                }
                appLogger.usage(LOG, "RSSI", mapOf("rssi" to rssi, "qualidade" to qualidade))
                listener?.onRssi(rssi)
            }
        }
    }
}

/** Hex formatado dos primeiros [maxBytes] bytes. File-private — só para diagnóstico BLE. */
private fun ByteArray.toHex(maxBytes: Int = size): String =
    take(maxBytes).joinToString(" ") { "%02X".format(it) } +
    if (size > maxBytes) " …+${size - maxBytes}" else ""
