package com.gluview.app.data.libre2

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
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.gluview.app.data.source.LinkWatch
import com.gluview.app.util.AppLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * GATT do FreeStyle Libre 2 / 2 Plus EUROPEU ("Gen1", inclui a família 7F) — o `Libre2GattCallback`
 * do Juggluco no caminho `sensorgen != 2`. O Gen2 (EUA/Brasil) continua no [Libre2BleManager], sem
 * mudança.
 *
 * Em cada conexão (serviço `fde3`):
 * ```
 *   5  a chave de desbloqueio ([euUnlock]: getStreamingUnlockPayload com a hora do enable + contador)
 *      é escrita em f001                                             (onServicesDiscovered)
 *   4  escrita confirmada → notificação em f002; os pacotes de 46 B   (onCharacteristicWrite)
 *      vão CRUS para o algoritmo ([Libre2Native.euProcessTooth])
 * ```
 * Como no Juggluco: sem pedido de prioridade de conexão; ao cair, no Android 13+ (autoconnect) o MESMO
 * GATT volta a esperar o sensor (`gatt.connect()`), antes disso fecha e conecta de novo; desconexão com
 * status 19 logo depois do desbloqueio, ou a notificação de f002 falhando duas vezes seguidas, quer
 * dizer que o sensor recusou o streaming ([Listener.onStreamingRejected]: o próximo NFC religa).
 *
 * Sem sensor europeu no projeto: sem teste com sensor real.
 */
@Singleton
class Libre2EuBleManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appLogger: AppLogger
) {
    interface Listener {
        fun onConnectionChanged(connected: Boolean)
        /** Glicemia de um pacote de streaming (o algoritmo da Abbott já foi aplicado). */
        fun onReading(reading: Libre2Reading, atMs: Long)
        /** Pontos de histórico do MESMO pacote, cada um com a hora real (nunca o ponto atual). */
        fun onHistoricalReadings(entries: List<Pair<Libre2Reading, Long>>) {}
        fun onRssi(rssi: Int)
        /** Notificação de f002 ligada: o streaming começou. */
        fun onReady()
        /** O sensor recusou o streaming (Juggluco `Natives.resetbluetooth`): bluetoothOn = 0. */
        fun onStreamingRejected() {}
        /** O nativo não tem estado do algoritmo para este sensor: só um NFC o recria. */
        fun onNoAlgorithmState() {}
        /** O rádio Bluetooth do sistema acabou de ser ligado. */
        fun onBluetoothTurnedOn() {}
    }

    private companion object {
        const val LOG = "LIBRE2_EU_BLE"
        const val PACKET_LEN = 46                  // 20 + 18 + 8
        const val MAX_NOTIFY_RETRIES = 5
        const val NOTIFY_RETRY_DELAY_MS = 100L
        // BluetoothGatt GATT_CONN_TERMINATE_PEER_USER: o sensor encerrou a conexão.
        const val GATT_CONN_TERMINATE_PEER_USER = 19
        const val DROP_FALLBACK_MS = 10_000L
        const val MIN_RECONNECT_GAP_MS = 1_000L
        // Um pacote por minuto; o primeiro depois de ligar pode demorar mais.
        const val SILENCE_MS = 5 * 60_000L
        const val FIRST_PACKET_MS = 15 * 60_000L
        // Atendeu e não chegou à notificação de f002 neste prazo: a conversa travou.
        const val TALK_LIMIT_MS = 60_000L
        // O sensor recusou o streaming: só um NFC resolve, então a procura fica cada vez mais espaçada.
        val REJECTED_WAIT_MS = longArrayOf(60_000L, 5 * 60_000L, 15 * 60_000L, 30 * 60_000L)
        // SuperGattCallback: autoconnect = getAndroid13().
        val AUTO_CONNECT = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    }

    private val adapter: BluetoothAdapter? by lazy {
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    }

    // Rádio do sistema ligado/desligado (vários aparelhos não avisam a queda pelo GATT quando é o
    // rádio inteiro que cai). Registrado uma vez; vive com o processo.
    init {
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                    BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                        if (gatt != null) {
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

    private var gatt: BluetoothGatt? = null
    private var loginChar: BluetoothGattCharacteristic? = null
    private var dataChar: BluetoothGattCharacteristic? = null
    private var listener: Listener? = null
    @Volatile private var targetMac: String? = null

    // Estado da conexão (na thread da GATT callback).
    private var conphase = 0
    private val packet = ByteArray(PACKET_LEN)
    private var pack1 = false
    private var pack2 = false
    private var dataNotifyAttempt = 0
    private var dataNotifyPending = false
    private var dataNotifyRetryRunnable: Runnable? = null
    // Libre2GattCallback.justenablednotification: desbloqueio escrito e nenhum pacote ainda. Uma
    // desconexão com status 19 nesse intervalo = o sensor recusou o streaming. Só volta a false com um
    // pacote ou com o próprio status 19, como no Juggluco.
    private var justEnabledNotification = false
    // Libre2GattCallback.failedbefore: a notificação de f002 já falhou uma vez.
    private var failedBefore = false
    // dropConnection(): pediu gatt.disconnect() e aguarda o callback.
    private var dropRunnable: Runnable? = null
    // onLinkLost() sem autoconnect: a nova conexão agendada.
    private var reconnectRunnable: Runnable? = null
    // Hora marcada das duas acima, no relógio que anda com o celular dormindo (ver checkLink).
    private var dropDueMs = 0L
    private var reconnectDueMs = 0L
    private var linkUp = false                      // o sensor atendeu esta conexão
    private var ready = false                       // e a notificação de f002 está ligada
    private var rejections = 0                      // recusas seguidas do streaming, até o próximo pacote
    private val silence = LinkWatch(SILENCE_MS, FIRST_PACKET_MS)
    // UID da sessão nativa com que esta conexão foi aberta: pacote desta conexão não pode entrar no
    // estado de outro sensor (um NFC de outro sensor troca a sessão).
    private var connIdent: ByteArray? = null

    private val watchdog = Handler(Looper.getMainLooper())
    private var watchdogRunnable: Runnable? = null
    @Volatile private var connectStartMs = 0L

    /**
     * Chave de desbloqueio de cada conexão (Juggluco unlockKeySensor): a mesma hora do enable por NFC e
     * um contador que sobe a cada uso. Sem ela não há conexão. Definida pelo [Libre2EuSource].
     */
    @Volatile var euUnlock: (() -> ByteArray?)? = null

    fun setListener(l: Listener?) { listener = l }

    /**
     * A conexão segue viva? Derruba a que ficou muda ou parou no meio da conversa, e faz a reconexão que passou da
     * hora com o celular dormindo. Na thread dos temporizadores daqui, para não correr com eles.
     */
    fun checkLink() {
        watchdog.post {
            val now = SystemClock.elapsedRealtime()
            val mac = targetMac
            val drop = dropRunnable
            val again = reconnectRunnable
            when {
                mac == null || adapter?.isEnabled != true -> Unit
                drop != null -> if (now >= dropDueMs) { watchdog.removeCallbacks(drop); drop.run() }
                again != null -> if (now >= reconnectDueMs) { watchdog.removeCallbacks(again); again.run() }
                gatt == null -> connect(mac)
                linkUp && !ready && now - connectStartMs >= TALK_LIMIT_MS -> dropConnection("the talk never reached f002")
                silence.expired() -> dropConnection("open link without packets")
            }
        }
    }

    private fun armWatchdog(stageLabel: String, afterMs: Long) {
        val phaseAtArm = conphase
        watchdogRunnable?.let { watchdog.removeCallbacks(it) }
        val r = Runnable {
            if (gatt != null && conphase == phaseAtArm) {
                appLogger.error(LOG, "TIMEOUT — conexão travou aguardando: $stageLabel",
                    mapOf("faseAtual" to conphase, "prazoMs" to afterMs,
                          "desdeConexaoMs" to (SystemClock.elapsedRealtime() - connectStartMs)))
                // Ainda esperando o sensor aparecer: a conexão pendente fica.
                if (linkUp) dropConnection("timeout: $stageLabel")
            }
        }
        watchdogRunnable = r
        watchdog.postDelayed(r, afterMs)
    }

    private fun cancelWatchdog() {
        watchdogRunnable?.let { watchdog.removeCallbacks(it) }
        watchdogRunnable = null
    }

    // ── Scan (sem MAC salvo) ──────────────────────────────────────────────────
    private var scanCallback: ScanCallback? = null

    /**
     * Procura o sensor quando não há MAC salvo: casa pelo nome (`ABBOTT…`), pelo serviço `fde3` ou
     * pelo [savedMac] ([Libre2BleManager.matchesLibre2Sensor]; a família 7F anuncia o próprio MAC).
     */
    @SuppressLint("MissingPermission")
    fun startScan(savedMac: String? = null, onFound: (name: String?, mac: String, rssi: Int) -> Unit) {
        val scanner = adapter?.bluetoothLeScanner ?: run {
            appLogger.error(LOG, "bluetoothLeScanner indisponível (BT desligado?)")
            return
        }
        stopScan()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val mac = result.device.address
                if (scanCallback !== this || result.rssi < -85) return
                val name = result.device.name ?: result.scanRecord?.deviceName
                val svcUuidList = result.scanRecord?.serviceUuids?.map { it.uuid.toString() } ?: emptyList()
                if (Libre2BleManager.matchesLibre2Sensor(name, mac, svcUuidList, savedMac)) {
                    appLogger.usage(LOG, "Sensor Libre 2 (EU) encontrado no scan",
                        mapOf("name" to (name ?: "null"), "mac" to mac, "rssi" to result.rssi))
                    onFound(name, mac, result.rssi)
                }
            }
            override fun onScanFailed(errorCode: Int) {
                appLogger.error(LOG, "Scan BLE falhou", mapOf("errorCode" to errorCode))
            }
        }
        scanCallback = cb
        runCatching { scanner.startScan(null, settings, cb) }
            .onSuccess { appLogger.usage(LOG, "Scan de descoberta iniciado") }
            .onFailure { e ->
                appLogger.error(LOG, "Falha ao iniciar scan BLE",
                    mapOf("erro" to (e::class.simpleName ?: "?"), "msg" to (e.message ?: "")))
            }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        scanCallback?.let { runCatching { adapter?.bluetoothLeScanner?.stopScan(it) } }
        scanCallback = null
    }

    // ── Conexão ──────────────────────────────────────────────────────────────
    @SuppressLint("MissingPermission")
    fun connect(mac: String) {
        val a = adapter ?: run { appLogger.error(LOG, "BluetoothAdapter==null (Bluetooth desligado?)"); return }
        if (!a.isEnabled) appLogger.error(LOG, "Bluetooth DESLIGADO — não é possível conectar")
        cancelWatchdog()
        cancelReconnect()
        gatt?.let { runCatching { it.close() } }
        gatt = null
        resetState()
        targetMac = mac
        val device = runCatching { a.getRemoteDevice(mac) }.getOrNull() ?: run {
            appLogger.error(LOG, "MAC inválido", mapOf("mac" to mac)); targetMac = null; return
        }
        val autoConnect = AUTO_CONNECT
        appLogger.usage(LOG, "Conectando", mapOf("mac" to mac, "autoConnect" to autoConnect))
        connectStartMs = SystemClock.elapsedRealtime()
        gatt = runCatching {
            device.connectGatt(context, autoConnect, gattCallback, BluetoothDevice.TRANSPORT_LE)
        }.getOrElse { e ->
            appLogger.error(LOG, "connectGatt lançou exceção",
                mapOf("erro" to (e::class.simpleName ?: "?"), "msg" to (e.message ?: "")))
            null
        }
        if (gatt == null) appLogger.error(LOG, "connectGatt retornou null — conexão não iniciada", mapOf("mac" to mac))
        else armWatchdog("CONNECTED + service discovery", 20_000L)
    }

    /** Para de vez (serviço parando ou Bluetooth desligado): fecha o GATT, sem reconectar. */
    @SuppressLint("MissingPermission")
    fun disconnect() {
        appLogger.usage(LOG, "Desconectando", mapOf("faseAoDesconectar" to conphase))
        cancelWatchdog()
        cancelDrop()
        cancelReconnect()
        targetMac = null
        rejections = 0
        gatt?.let { runCatching { it.disconnect(); it.close() } }
        gatt = null
        resetState()
        listener?.onConnectionChanged(false)
    }

    /**
     * Falha durante a conexão: como o Juggluco (`bluetoothGatt.disconnect()`), derruba o link e deixa
     * o callback de desconexão reconectar. Se o callback não vier, faz o mesmo à mão.
     */
    @SuppressLint("MissingPermission")
    private fun dropConnection(reason: String) {
        val g = gatt ?: return
        appLogger.error(LOG, "Derrubando a conexão", mapOf("motivo" to reason, "fase" to conphase))
        cancelWatchdog()
        runCatching { g.disconnect() }
        cancelDrop()
        val r = Runnable {
            dropRunnable = null
            if (gatt === g) {
                appLogger.error(LOG, "Sem callback de desconexão — tratando como desconectado")
                onLinkLost(g, -1)
            }
        }
        dropRunnable = r
        dropDueMs = SystemClock.elapsedRealtime() + DROP_FALLBACK_MS
        watchdog.postDelayed(r, DROP_FALLBACK_MS)
    }

    private fun cancelDrop() {
        dropRunnable?.let { watchdog.removeCallbacks(it) }
        dropRunnable = null
    }

    private fun cancelReconnect() {
        reconnectRunnable?.let { watchdog.removeCallbacks(it) }
        reconnectRunnable = null
    }

    /**
     * Libre2GattCallback.onConnectionStateChange(DISCONNECTED): status 19 logo após o desbloqueio =
     * streaming recusado; depois reconecta — no Android 13+ (autoconnect) o MESMO GATT volta a esperar
     * o sensor (`bluetoothGatt.connect()`); antes disso fecha e conecta de novo. Depois de uma recusa a espera
     * cresce ([REJECTED_WAIT_MS]): sem ela era um laço de conexão a cada anúncio do sensor, até o próximo NFC.
     */
    @SuppressLint("MissingPermission")
    private fun onLinkLost(g: BluetoothGatt, status: Int) {
        // De uma conexão já trocada: não mexe na nova.
        if (gatt !== g) { runCatching { g.close() }; return }
        cancelWatchdog()
        cancelDrop()
        if (status == GATT_CONN_TERMINATE_PEER_USER) {
            if (justEnabledNotification) {
                justEnabledNotification = false
                appLogger.error(LOG, "Sensor desconectou (19) logo após o desbloqueio — streaming recusado")
                rejected()
            } else {
                appLogger.usage(LOG, "Status 19 sem desbloqueio recente")
            }
        }
        resetState()
        listener?.onConnectionChanged(false)
        val mac = targetMac
        if (AUTO_CONNECT && mac != null && rejections == 0) {
            val ok = runCatching { g.connect() }.getOrDefault(false)
            appLogger.usage(LOG, "Reconexão automática no mesmo GATT", mapOf("ok" to ok))
            if (ok) { connectStartMs = SystemClock.elapsedRealtime(); return }
        }
        runCatching { g.close() }
        gatt = null
        if (mac == null || adapter?.isEnabled != true) return
        // Um connect que falha na hora não pode virar laço apertado: no mínimo 1 s entre tentativas.
        val wait = if (rejections > 0) REJECTED_WAIT_MS[minOf(rejections, REJECTED_WAIT_MS.size) - 1]
            else (MIN_RECONNECT_GAP_MS - (SystemClock.elapsedRealtime() - connectStartMs)).coerceAtLeast(0L)
        val r = Runnable {
            reconnectRunnable = null
            if (gatt == null && targetMac == mac) connect(mac)
        }
        reconnectRunnable = r
        reconnectDueMs = SystemClock.elapsedRealtime() + wait
        watchdog.postDelayed(r, wait)
    }

    private fun rejected() { rejections++; listener?.onStreamingRejected() }

    private fun resetState() {
        linkUp = false; ready = false
        silence.closed()
        dataNotifyRetryRunnable?.let { watchdog.removeCallbacks(it) }
        dataNotifyRetryRunnable = null
        dataNotifyAttempt = 0
        dataNotifyPending = false
        cancelDrop()
        connIdent = null
        loginChar = null; dataChar = null
        conphase = 0
        pack1 = false; pack2 = false
    }

    // ── Escrita / notificação ──────────────────────────────────────────────────
    @SuppressLint("MissingPermission")
    private fun writeChar(ch: BluetoothGattCharacteristic, data: ByteArray): Boolean {
        val g = gatt ?: run { appLogger.error(LOG, "writeChar: gatt==null", mapOf("char" to ch.uuid)); return false }
        val ok = runCatching {
            // Como o Juggluco: valor na characteristic e writeCharacteristic(characteristic).
            @Suppress("DEPRECATION")
            run { ch.value = data; ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT; g.writeCharacteristic(ch) }
        }.getOrElse { e ->
            appLogger.error(LOG, "writeChar lançou exceção",
                mapOf("char" to ch.uuid, "erro" to (e::class.simpleName ?: "?"))); false
        }
        if (!ok) appLogger.error(LOG, "writeChar retornou false",
            mapOf("char" to ch.uuid, "props" to ch.properties, "bytes" to data.size))
        return ok
    }

    @SuppressLint("MissingPermission")
    private fun enableNotify(g: BluetoothGatt, ch: BluetoothGattCharacteristic): Boolean {
        val setOk = runCatching { g.setCharacteristicNotification(ch, true) }.getOrElse { e ->
            appLogger.error(LOG, "setCharacteristicNotification lançou exceção",
                mapOf("char" to ch.uuid, "erro" to (e::class.simpleName ?: "?"))); false
        }
        val cccd = ch.getDescriptor(Libre2BleManager.CCCD_UUID) ?: run {
            appLogger.error(LOG, "CCCD (0x2902) ausente no characteristic", mapOf("char" to ch.uuid))
            return setOk
        }
        val writeOk = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run { cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(cccd) }
            }
        }.getOrElse { e ->
            appLogger.error(LOG, "writeDescriptor(CCCD) lançou exceção",
                mapOf("char" to ch.uuid, "erro" to (e::class.simpleName ?: "?"))); false
        }
        if (!writeOk) appLogger.error(LOG, "writeDescriptor(CCCD) retornou false", mapOf("char" to ch.uuid))
        return writeOk
    }

    // ── GATT Callback ─────────────────────────────────────────────────────────
    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            appLogger.usage(LOG, "Estado GATT",
                mapOf("mac" to (targetMac ?: "?"), "state" to newState, "gattStatus" to status,
                      "desdeConexaoMs" to (SystemClock.elapsedRealtime() - connectStartMs)))
            if (gatt !== g) {
                // Callback de um GATT já trocado (connect/disconnect): só fecha.
                if (newState == BluetoothProfile.STATE_DISCONNECTED) runCatching { g.close() }
                return
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                if (status != BluetoothGatt.GATT_SUCCESS)
                    appLogger.error(LOG, "CONNECTED com status de erro", mapOf("gattStatus" to status))
                connectStartMs = SystemClock.elapsedRealtime()
                linkUp = true
                armWatchdog("service discovery", 20_000L)
                // Sem requestConnectionPriority: o Juggluco só pede HIGH se o usuário ligar a opção.
                val discoverOk = runCatching { g.discoverServices() }.getOrElse { e ->
                    appLogger.error(LOG, "discoverServices lançou exceção",
                        mapOf("erro" to (e::class.simpleName ?: "?"))); false
                }
                appLogger.usage(LOG, "discoverServices chamado", mapOf("ok" to discoverOk))
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                appLogger.error(LOG, "DESCONECTADO",
                    mapOf("gattStatus" to status, "faseAoDesconectar" to conphase,
                          "duracaoMs" to (SystemClock.elapsedRealtime() - connectStartMs),
                          "desbloqueouSemPacote" to justEnabledNotification))
                onLinkLost(g, status)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (gatt !== g) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                appLogger.error(LOG, "Descoberta de serviços falhou", mapOf("status" to status))
                dropConnection("service discovery"); return
            }
            val service = g.getService(Libre2BleManager.SERVICE_UUID) ?: run {
                appLogger.error(LOG, "Serviço fde3 NÃO encontrado", mapOf("servicos" to g.services.map { it.uuid }.toString()))
                dropConnection("no fde3 service"); return
            }
            val login = service.getCharacteristic(Libre2BleManager.LOGIN_UUID)
            val data = service.getCharacteristic(Libre2BleManager.DATA_UUID)
            if (login == null || data == null) {
                appLogger.error(LOG, "Características f001/f002 ausentes",
                    mapOf("f001" to (login != null), "f002" to (data != null)))
                dropConnection("no f001/f002"); return
            }
            loginChar = login
            dataChar = data
            runCatching { g.readRemoteRssi() }
            connIdent = Libre2Native.euSensorIdent()

            // m2831x (sensorgen != 2): conphase=5, escreve a chave de desbloqueio em f001.
            val unlock = euUnlock ?: run {
                appLogger.error(LOG, "EU: sem desbloqueio configurado"); dropConnection("no unlock"); return
            }
            val key = unlock() ?: run {
                appLogger.error(LOG, "EU: a biblioteca não deu a chave de desbloqueio"); dropConnection("no unlock key"); return
            }
            conphase = 5
            val ok = writeChar(login, key)
            appLogger.usage(LOG, "EU: chave de desbloqueio escrita em f001", mapOf("ok" to ok, "bytes" to key.size))
            if (ok) armWatchdog("unlock key write confirmation", 12_000L) else dropConnection("unlock write")
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            if (gatt !== g) return
            appLogger.usage(LOG, "onCharacteristicWrite", mapOf("uuid" to ch.uuid, "status" to status, "fase" to conphase))
            // Juggluco onCharacteristicWrite (sensorgen != 2): chave aceita → notificação de f002.
            if (ch.uuid != Libre2BleManager.LOGIN_UUID || conphase != 5) return
            justEnabledNotification = true
            if (status != BluetoothGatt.GATT_SUCCESS) {
                appLogger.error(LOG, "EU: escrita da chave de desbloqueio falhou", mapOf("status" to status))
                notifyFailed(); return
            }
            val ch2 = dataChar ?: run { notifyFailed(); return }
            conphase = 4
            pack1 = false; pack2 = false
            dataNotifyAttempt = 0
            requestDataNotify(g, ch2)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (gatt !== g) return
            appLogger.usage(LOG, "CCCD escrito",
                mapOf("char" to descriptor.characteristic.uuid, "status" to status, "fase" to conphase))
            if (descriptor.characteristic.uuid != Libre2BleManager.DATA_UUID || conphase != 4 || !dataNotifyPending) return
            dataNotifyPending = false
            if (status == BluetoothGatt.GATT_SUCCESS) {
                dataNotifyAttempt = 0
                dataNotifyRetryRunnable = null
                failedBefore = false
                appLogger.usage(LOG, "BLE pronto — streaming iniciado")
                cancelWatchdog()
                ready = true
                silence.opened()
                // Só agora: um sensor que atende e recusa a chave não está conectado.
                listener?.onConnectionChanged(true)
                listener?.onReady()
            } else {
                appLogger.error(LOG, "CCCD f002 falhou; repetindo",
                    mapOf("status" to status, "tentativa" to (dataNotifyAttempt + 1)))
                scheduleDataNotifyRetry()
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            if (gatt !== g) return
            if (ch.uuid == Libre2BleManager.DATA_UUID) handleDataChunk(value)
        }

        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU || gatt !== g) return
            if (ch.uuid == Libre2BleManager.DATA_UUID) ch.value?.let { handleDataChunk(it) }
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) listener?.onRssi(rssi)
        }
    }

    /**
     * A notificação de f002 não ligou (Juggluco "Enabling notification failed"): na segunda vez seguida
     * o streaming é dado como recusado (resetbluetooth); depois derruba a conexão.
     */
    private fun notifyFailed() {
        if (failedBefore) {
            failedBefore = false
            appLogger.error(LOG, "EU: notificação falhou de novo — streaming recusado")
            rejected()
        } else {
            failedBefore = true
        }
        dropConnection("EU notification")
    }

    /** O Runnable de asknotification(f002) do Juggluco. */
    @SuppressLint("MissingPermission")
    private fun requestDataNotify(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        dataNotifyPending = true
        val attempt = dataNotifyAttempt
        val ok = enableNotify(g, ch)
        appLogger.usage(LOG, "Notify f002 pedido", mapOf("ok" to ok, "tentativa" to (attempt + 1)))
        if (!ok) {
            dataNotifyPending = false
            scheduleDataNotifyRetry()
        } else {
            armWatchdog("f002 CCCD confirmation", 20_000L)
        }
    }

    private fun scheduleDataNotifyRetry() {
        dataNotifyRetryRunnable?.let { watchdog.removeCallbacks(it) }
        if (dataNotifyAttempt + 1 >= MAX_NOTIFY_RETRIES) {
            appLogger.error(LOG, "CCCD f002 falhou após tentativas", mapOf("tentativas" to MAX_NOTIFY_RETRIES))
            notifyFailed()
            return
        }
        dataNotifyAttempt++
        val r = Runnable {
            dataNotifyRetryRunnable = null
            val g = gatt
            val ch = dataChar
            if (g != null && ch != null && conphase == 4) requestDataNotify(g, ch)
        }
        dataNotifyRetryRunnable = r
        watchdog.postDelayed(r, NOTIFY_RETRY_DELAY_MS)
    }

    /**
     * Remonta o pacote (20 + 18 + 8 = 46 bytes) e passa CRU para o algoritmo (o europeu não decifra
     * antes; Juggluco Libre2GattCallback). Fiel ao `oldonCharacteristicChanged` do Juggluco.
     */
    private fun handleDataChunk(value: ByteArray) {
        cancelWatchdog()
        silence.packet()
        rejections = 0
        justEnabledNotification = false
        when (value.size) {
            20 -> { System.arraycopy(value, 0, packet, 0, 20); pack1 = true; pack2 = false }
            18 -> if (pack1) { System.arraycopy(value, 0, packet, 20, 18); pack2 = true }
            8  -> if (pack1 && pack2) {
                pack1 = false; pack2 = false
                System.arraycopy(value, 0, packet, 38, 8)
                val atMs = System.currentTimeMillis()
                val ident = connIdent
                if (ident == null || !ident.contentEquals(Libre2Native.euSensorIdent())) {
                    appLogger.error(LOG, "Pacote de outro sensor (a sessão mudou por NFC) — descartado")
                    dropConnection("session changed")
                    return
                }
                val res = Libre2Native.euProcessTooth(packet.copyOf())
                when (res) {
                    1L -> { appLogger.usage(LOG, "processTooth: pacote duplicado"); return }
                    2L -> { listener?.onNoAlgorithmState(); return }
                }
                decodeLibre2History(Libre2Native.consumeHistory()).takeIf { it.isNotEmpty() }
                    ?.let { listener?.onHistoricalReadings(it) }
                val reading = decodeLibre2EuReading(res) ?: run {
                    appLogger.usage(LOG, "processTooth: sem glicemia neste pacote")
                    return
                }
                appLogger.usage(LOG, "Glicemia",
                    mapOf("mgdl" to reading.mgdl, "rate" to "%.2f".format(reading.rate), "alarm" to reading.alarm))
                listener?.onReading(reading, atMs)
            }
            else -> appLogger.usage(LOG, "Chunk de tamanho inesperado", mapOf("len" to value.size))
        }
    }
}
