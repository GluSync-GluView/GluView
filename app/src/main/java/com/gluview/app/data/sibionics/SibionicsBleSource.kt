package com.gluview.app.data.sibionics

import com.gluview.app.data.sensor.retryUntilConnected
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.dao.SensorHistoryDao
import com.gluview.app.data.sensor.SensorCode
import com.gluview.app.data.sensor.SensorDiscovery
import com.gluview.app.data.sensor.SibionicsIdentityMatcher
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.sibionics.oracle.SibionicsOracle
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.data.source.GlucoseSource
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.util.AppLogger
import com.gluview.app.watchface.miband.MiBandWatchFacePusher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Orquestrador da Frente B — leitura BLE direta do sensor Sibionics.
 *
 * Suporta dois protocolos, selecionados por [DataSourceType]:
 *   - [DataSourceType.SIBIONICS_NACIONAL] → [SibionicsV110Protocol] (v1.1.0, sem auth)
 *   - [DataSourceType.SIBIONICS_CHINES]   → [SibionicsV112Protocol] (v1.1.2, Sugar Joy/LT25xx)
 *
 * ## Reconexão automática — Tiered Backoff
 *   • Fase 1 (0–5 min):   5 × 1 min  — detecção rápida de reconexão
 *   • Fase 2 (5–20 min):  3 × 5 min  — BLE e bateria estabilizam
 *   • Fase 3 (20–60 min): 4 × 10 min — conserva bateria
 * Após 60 min sem reconectar: notifica o usuário e para de tentar.
 *
 * ## Logs gerados (app_usage.jsonl / app_error.jsonl)
 * - Cada pacote BLE recebido (hex + tamanho)
 * - Cada leitura decodificada (mmol, mgdl, trend, index)
 * - Cada tentativa de reconexão (fase, tentativa/total)
 * - Todos os passos de auth v1.2.0 (bytes enviados/recebidos, JSON retornado pela .so)
 * - Erros de decode, falhas de writeCommand, RSSI
 */
@Singleton
class SibionicsBleSource @Inject constructor(
    private val ble: SibionicsBleManager,
    private val repository: GlucoseRepository,
    private val statusHolder: SibionicsStatusHolder,
    private val preferences: AppPreferences,
    private val notificationHelper: NotificationHelper,
    private val appLogger: AppLogger,
    // Instrumentação de validação da futura reimplementação da .so (não invasiva). Ver [SibionicsOracle].
    private val oracle: SibionicsOracle,
    private val miBandPusher: MiBandWatchFacePusher,
    private val sensorHistoryDao: SensorHistoryDao,
    private val discovery: SensorDiscovery
) : SibionicsBleManager.Listener, GlucoseSource {

    private companion object {
        const val LOG = "SIBIONICS_SRC"
    }

    // Lidos na GATT callback thread, escritos na IO/main thread → @Volatile obrigatório.
    @Volatile private var protocol: SibionicsProtocol? = null
    @Volatile private var scope: CoroutineScope? = null
    @Volatile private var reconnectJob: Job? = null
    /**
     * Conexão e agenda mudam juntas sob esta trava: a queda chega pela thread do Bluetooth e o rádio religado
     * pela principal. Sem ela podiam sobrar duas agendas, e a esquecida derrubava a conexão a cada tentativa.
     */
    private val linkLock = Any()
    /** Conectado segundo o Bluetooth. O status da tela não serve: uma leitura atrasada da fila também o liga. */
    private var linkUp = false

    @Volatile private var currentMac: String? = null
    @Volatile private var stopped = false
    @Volatile private var packets: Channel<Packet>? = null
    /** Código de fábrica recusado pela biblioteca: sem ele não há glicemia confiável. */
    @Volatile private var codeRefused = false
    /** O contexto nativo não aceita duas threads: pacote (Bluetooth) e gravação do estado usam esta trava. */
    private val protocolLock = Any()
    private val queued = AtomicInteger()
    @Volatile private var sourceType: DataSourceType? = null
    @Volatile private var sensorCode: String = ""   // 连接码 atual, p/ persistir o contexto do algoritmo

    // ── Ciclo de vida ──────────────────────────────────────────────────────────

    override fun start(dataSourceType: DataSourceType) {
        if (scope != null) return
        synchronized(linkLock) { stopped = false; linkUp = false }
        codeRefused = false
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = s

        sourceType = dataSourceType
        s.launch {
            val mac        = preferences.sibionicsMac.first()
            val serial     = preferences.sibionicsSerial.first()
            val customerId = preferences.sibionicsCustomerId.first()

            if (mac.isBlank()) {
                appLogger.error(LOG, "MAC não configurado — configure em Sensor > Trocar de sensor")
                return@launch
            }

            // statusHolder é um singleton EM MEMÓRIA — todo reinício de processo (comum: watchdog,
            // Doze, BLE instável) o recria zerado, o que parece "sensor diferente" mesmo sendo o
            // MESMO sensor físico. Distinguimos pela âncora PERSISTIDA (sibionicsSensorStartMs):
            // se existe, é só o processo reiniciando → restauramos em vez de resetar (resetar aqui
            // reancorava o início usando o índice do primeiro pacote de BACKFILL pós-reconexão,
            // sempre atrasado em relação ao índice "ao vivo" — empurrando toda leitura pro futuro).
            // Sensor físico REALMENTE diferente zera a âncora persistida no momento do scan (ver
            // SensorScanViewModel.saveSensor) — só nesse caso caímos no reset de verdade abaixo.
            if (statusHolder.status.value.serial != serial) {
                val persistedStartMs = preferences.sibionicsSensorStartMs.first()
                if (persistedStartMs > 0L) {
                    appLogger.usage(LOG, "Processo reiniciado — restaurando início do sensor persistido",
                        mapOf("serial" to serial, "sensorStartMs" to persistedStartMs))
                    statusHolder.restoreAnchor(serial, persistedStartMs)
                } else {
                    appLogger.usage(LOG, "Sensor diferente do anterior — reiniciando início/idade rastreados",
                        mapOf("serialAnterior" to (statusHolder.status.value.serial ?: ""), "serialNovo" to serial))
                    statusHolder.resetForNewSensor(serial)
                }
            }

            // Depois de restaurar/zerar o início acima: o gravador parte dele.
            queued.set(0)
            val incoming = Channel<Packet>(Channel.UNLIMITED)
            packets = incoming
            val recorder = SibionicsRecorder(repository, preferences, statusHolder, appLogger)
            s.launch { recordPackets(incoming, recorder) }

            currentMac = mac
            appLogger.usage(LOG, "Iniciando Frente B",
                mapOf("fonte" to dataSourceType.label, "mac" to mac, "serial" to serial,
                      "temCustomerId" to customerId.isNotBlank()))

            protocol = when (dataSourceType) {
                // A biblioteca lê só 8 caracteres: o código de conexão, não o começo do serial.
                DataSourceType.SIBIONICS_NACIONAL -> SibionicsV110Protocol.create(
                    customerId.ifBlank { SibionicsQrParser.connectionCodeFrom(serial) }.trim(), appLogger, oracle)
                    .also { codeRefused = it == null }
                // Sensor Chinês (Sugar Joy, família LT25xx) = protocolo v1.1.2, NÃO v1.2.0.
                // Confirmado por RE: o app oficial com.sugarjoy.plus usa libnative-algorithm-jni-v112.so.
                // O caminho v1.2.0 (libdata-handle-lib.so) era de outro app (Sijoy) e travava o processo.
                // O algoritmo quer o ID de 8 chars (连接码), não o serial GS1 completo:
                //   prefere o customerId escaneado; senão deriva do serial (chars 6-13).
                DataSourceType.SIBIONICS_CHINES   -> {
                    val sensorId = customerId.ifBlank { SibionicsQrParser.connectionCodeFrom(serial) }.trim()
                    sensorCode = sensorId
                    codeRefused = !SibionicsQrParser.isConnectionCode(sensorId)
                    // Restaura o estado do algoritmo SOMENTE se for do MESMO sensor (código bate).
                    // Caso contrário, começa limpo (aquecimento) — nunca restaura estado alheio/lixo.
                    val savedCode  = preferences.sibionicsAlgoCode.first()
                    val savedCtx   = preferences.sibionicsAlgoCtx.first()
                    val savedIdx   = preferences.sibionicsAlgoIdx.first()
                    val canRestore = savedCode == sensorId && savedCtx.isNotBlank() && savedIdx >= 0
                    appLogger.usage(LOG, "Preparando protocolo v1.1.2",
                        mapOf("sensorId" to sensorId, "restauraContexto" to canRestore,
                              "idxSalvo" to savedIdx))
                    val reuseTransmitter = preferences.sibionicsReuseTransmitter.first()
                    SibionicsV112Protocol.create(
                        mac, sensorId, serial, appLogger,
                        restoreContextJson = if (canRestore) savedCtx else null,
                        restoreLastIndex   = if (canRestore) savedIdx else -1,
                        oracle             = oracle,
                        reuseTransmitter   = reuseTransmitter
                    )
                }
                DataSourceType.SIBIONICS_GS3      -> {
                    val accountIdStr = preferences.sibionicsGs3AccountId.first()
                    val accountBytes = if (accountIdStr.isNotBlank()) {
                        accountIdStr.toLongOrNull()?.let { SibionicsGS3Protocol.accountIdFromLong(it) }
                            ?: accountIdStr.toByteArray(Charsets.UTF_8).copyOf(12)
                    } else {
                        SibionicsGS3Protocol.DEFAULT_ACCOUNT_ID
                    }
                    // Último minuto deste sensor já gravado (o índice salvo nas preferências é do algoritmo da
                    // China): a reconexão pede só o que falta, em vez do histórico inteiro.
                    val savedStartMs = preferences.sibionicsSensorStartMs.first()
                    val savedIdx = if (savedStartMs > 0L)
                        repository.storedSensorMinutes(mac, savedStartMs, System.currentTimeMillis()).maxOrNull() ?: -1 else -1
                    val savedTimeSecs = if (savedIdx >= 0) (savedStartMs / 1000L) + (savedIdx * 60L) else 0L
                    SibionicsGS3Protocol(
                        mac = mac,
                        accountIdBytes = accountBytes,
                        initialSavedIndex = savedIdx,
                        initialSavedTimeSecs = savedTimeSecs,
                        logger = appLogger
                    )
                }
                else -> null
            }

            if (protocol == null) {
                appLogger.error(LOG, "Protocolo indisponível (biblioteca ausente ou código do sensor recusado)",
                    mapOf("fonte" to dataSourceType.label, "serial" to serial))
                if (codeRefused) warnCodeRefused()
                return@launch
            }

            appLogger.usage(LOG, "Protocolo criado — conectando ao sensor",
                mapOf("protocolo" to protocol!!::class.simpleName.orEmpty()))
            ble.setListener(this@SibionicsBleSource)
            ble.connect(mac)
        }

        s.launch { warningLoop() }
    }

    override fun stop() {
        appLogger.usage(LOG, "Parando Frente B")
        synchronized(linkLock) {
            stopped = true
            reconnectJob?.cancel()
            reconnectJob = null
            ble.setListener(null)
            ble.disconnect()
        }
        synchronized(protocolLock) {
            protocol?.release()
            protocol = null
        }
        statusHolder.onConnectionChanged(false)
        notificationHelper.cancelSensorWarning()
        scope?.cancel()
        scope = null
        packets = null
        currentMac = null
    }

    // ── SibionicsBleManager.Listener ───────────────────────────────────────────

    override fun onConnectionChanged(connected: Boolean) {
        statusHolder.onConnectionChanged(connected)
        if (connected) {
            synchronized(linkLock) {
                linkUp = true
                reconnectJob?.cancel()
                reconnectJob = null
            }
            notificationHelper.cancelSensorWarning()
            // Dedup é responsabilidade do protocolo (gate de ordem por lastIndex, persistido).
            // NÃO limpamos nada aqui — o contexto do algoritmo permanece quente na reconexão.
            appLogger.usage(LOG, "Sensor conectado — prontos para receber pacotes")
            scope?.launch { verifyConnectedIdentity() }
        } else synchronized(linkLock) {
            linkUp = false
            val mac = currentMac
            if (!stopped && mac != null) {
                appLogger.error(LOG, "Conexão perdida — agendando reconexão")
                // Cada tentativa que falha também cai aqui: a agenda em andamento continua de onde está.
                if (reconnectJob?.isActive != true) startReconnect(mac)
            }
        }
    }

    override fun onRssi(rssi: Int) = statusHolder.onRssi(rssi)

    /**
     * Rádio do sistema religado (ver [SibionicsBleManager.Listener.onBluetoothTurnedOn]). Enquanto
     * ele esteve desligado, a conexão pode ter caído sem nunca disparar [onConnectionChanged]
     * (bug conhecido do stack BLE de vários aparelhos) — sem isto, o app ficaria preso esperando
     * um callback que nunca chega. Cancela qualquer backoff em andamento e tenta na hora; se
     * falhar, [onConnectionChanged] reagenda o cronograma normal a partir do zero.
     */
    override fun onBluetoothTurnedOn() {
        if (stopped) return
        val mac = currentMac ?: return
        appLogger.usage(LOG, "Bluetooth religado pelo sistema — reconectando imediatamente", mapOf("mac" to mac))
        synchronized(linkLock) {
            reconnectJob?.cancel()
            reconnectJob = null
            linkUp = false // o rádio caiu: o que houvesse antes não vale mais
            ble.connect(mac)
        }
    }

    override fun onReady() {
        appLogger.usage(LOG, "BLE pronto (CCCD ok) — inicializando protocolo")
        val refused = synchronized(protocolLock) {
            val p = protocol ?: return
            p.onReady { bytes -> ble.writeCommand(bytes) }
            (p as? SibionicsV112Protocol)?.codeRefused == true
        }
        if (!refused) return
        // Sem a calibração de fábrica não há glicemia confiável: avisa e para, em vez de reconectar à toa.
        codeRefused = true
        currentMac = null
        scope?.launch { warnCodeRefused() }
        ble.disconnect()
    }

    override fun onPacket(raw: ByteArray) {
        val p = protocol ?: run {
            appLogger.error(LOG, "Pacote recebido mas protocolo é null (ainda inicializando?)",
                mapOf("bytes" to raw.size))
            return
        }

        // O protocolo loga internamente cada passo (auth, decode, JSON).
        // Aqui registramos só o envelope de entrada e o resultado final.
        val readings = synchronized(protocolLock) {
            val decoded = p.onPacket(raw) { bytes -> ble.writeCommand(bytes) }
            if (decoded.isNotEmpty()) {
                queued.incrementAndGet()
                packets?.trySend(Packet(decoded, System.currentTimeMillis(), p.sensorStartMs))
            }
            decoded
        }

        if (readings.isEmpty()) {
            // Normal durante auth v1.2.0; inesperado no v1.1.0 após READY
            appLogger.usage(LOG, "Pacote processado sem leituras (auth ou sem glicemia)",
                mapOf("bytes" to raw.size))
            return
        }

        appLogger.usage(LOG, "Leituras prontas para persistir", mapOf("n" to readings.size))
    }

    // ── Reconexão com tiered backoff ───────────────────────────────────────────

    /** Abre a conexão, a não ser que já haja uma: o gerente fecha a anterior ao abrir outra. True = já havia. */
    internal fun connectIfDown(mac: String): Boolean = synchronized(linkLock) {
        if (!linkUp && !stopped) ble.connect(mac)
        linkUp
    }

    private fun isLinkUp(): Boolean = synchronized(linkLock) { linkUp }

    /** Chamar com [linkLock] travado. */
    private fun startReconnect(mac: String) {
        reconnectJob?.cancel()
        reconnectJob = scope?.launch {
            appLogger.usage(LOG, "Agenda de reconexão iniciada",
                mapOf("mac" to mac, "tentativas" to SibionicsReconnectPolicy.SCHEDULE_MS.size, "duracaoMinutos" to 60))
            retryUntilConnected(SibionicsReconnectPolicy.SCHEDULE_MS, SibionicsReconnectPolicy.EVERY_MS, onScheduleOver = {
                appLogger.error(LOG, "Sensor não reconectou após 60 min — seguindo tentando",
                    mapOf("mac" to mac, "tentativas" to SibionicsReconnectPolicy.SCHEDULE_MS.size))
                if (preferences.sensorWarnEnabled.first()) notificationHelper.showSensorWarning(
                    R.string.sensor_warn_disconnected_title, R.string.sibionics_warn_disconnected_body)
            }) { n ->
                val target = currentMac ?: return@retryUntilConnected true
                appLogger.usage(LOG, "Tentativa de reconexão BLE", mapOf("tentativa" to n, "mac" to target))

                if (connectIfDown(target)) return@retryUntilConnected true

                // Janela para o handshake GATT completar antes da próxima espera
                delay(SibionicsReconnectPolicy.HANDSHAKE_MS)

                // Auto-cura: se o endereço memorizado não conecta há várias tentativas, ele pode
                // não ser mais o sensor certo (troca de sensor em que o endereço antigo ficou
                // salvo, sensor substituído, endereço aleatorizado). A embalagem escaneada é a
                // fonte da verdade — procuramos o rádio que casa com ELA e adotamos o endereço
                // novo. Sem isso o app fica preso tentando um endereço que nunca vai responder.
                if (SibionicsReconnectPolicy.rescansAt(n) && !isLinkUp()) {
                    val novoMac = rediscoverByIdentity()
                    if (novoMac != null && !novoMac.equals(target, ignoreCase = true) && !isLinkUp()) {
                        appLogger.usage(LOG, "Sensor reencontrado em outro endereço — adotando",
                            mapOf("anterior" to target, "novo" to novoMac))
                        currentMac = novoMac
                        preferences.saveSibionicsMac(novoMac)
                        connectIfDown(novoMac)
                        delay(SibionicsReconnectPolicy.HANDSHAKE_MS)
                    }
                }
                false // conectou = [onConnectionChanged] cancela esta agenda
            }
        }
    }

    /**
     * Confere se o rádio conectado é mesmo o sensor da embalagem escaneada, comparando o nome
     * anunciado com o código de conexão ([SibionicsIdentityMatcher]).
     *
     * **Só observa — nunca desconecta.** Cortar a conexão por um nome que não casa arriscaria
     * derrubar um sensor que está entregando dado (nome ausente no cache do sistema, lote com
     * padrão diferente), e a regra da Fase 3 é nunca interromper leitura. O valor aqui é
     * diagnóstico: um sensor errado passa a ser visível no log em vez de se disfarçar de sensor
     * em aquecimento — que foi exatamente o que custou 1h13 sem dado ao trocar de sensor.
     *
     * Também é o ponto de migração: instalações que só tinham o endereço salvo ganham o nome
     * memorizado na primeira conexão, sem precisar reescanear a caixa.
     */
    private suspend fun verifyConnectedIdentity() {
        if (sourceType != DataSourceType.SIBIONICS_CHINES) return
        val name = ble.connectedDeviceName?.trim().orEmpty()
        if (name.isBlank()) return

        val serial     = preferences.sibionicsSerial.first()
        val customerId = preferences.sibionicsCustomerId.first()
        val code = SensorCode(
            connectionCode = customerId.ifBlank { SibionicsQrParser.connectionCodeFrom(serial) },
            serial         = serial
        )
        if (!code.isValid) return

        if (SibionicsIdentityMatcher().matches(name, code)) {
            if (preferences.sibionicsBleName.first() != name) {
                preferences.saveSibionicsBleName(name)
                appLogger.usage(LOG, "Identidade do sensor confirmada",
                    mapOf("nome" to name, "codigo" to code.connectionCode))
            }
        } else {
            appLogger.error(LOG, "Sensor conectado NÃO corresponde à embalagem escaneada",
                mapOf("nomeAnunciado" to name, "codigoEsperado" to code.connectionCode,
                      "mac" to (currentMac ?: "?")))
        }
    }

    /**
     * Procura o sensor da embalagem configurada e devolve o endereço encontrado, ou null.
     * Só roda para Sibionics Chinês — é a família cuja regra de identidade está confirmada
     * (ver [SibionicsIdentityMatcher]).
     */
    private suspend fun rediscoverByIdentity(): String? {
        if (!SibionicsReconnectPolicy.rescansByBox(sourceType)) return null
        val serial     = preferences.sibionicsSerial.first()
        val customerId = preferences.sibionicsCustomerId.first()
        val code = SensorCode(
            connectionCode = customerId.ifBlank { SibionicsQrParser.connectionCodeFrom(serial) },
            serial         = serial
        )
        if (!code.isValid) {
            appLogger.error(LOG, "Redescoberta ignorada — sem código de conexão utilizável")
            return null
        }
        appLogger.usage(LOG, "Reconexão falhou repetidamente — procurando o sensor da embalagem")
        val found = runCatching { discovery.findSensor(code, SibionicsIdentityMatcher(), onlyIfFree = true) }
            .onFailure { e ->
                appLogger.error(LOG, "Falha na redescoberta do sensor",
                    mapOf("erro" to (e.message ?: e::class.simpleName.orEmpty())))
            }
            .getOrNull() ?: return null
        runCatching { preferences.saveSibionicsBleName(found.name) }
        return found.mac
    }

    // ── Persistência ───────────────────────────────────────────────────────────

    /** Leituras de um pacote, com a hora em que ele chegou (a gravação pode vir bem depois). */
    private class Packet(val readings: List<SibionicsProtocol.Reading>, val atMs: Long, val sensorStartMs: Long)

    /** Grava um pacote por vez, na ordem de chegada: a data de um depende do início acertado pelo anterior. */
    private suspend fun recordPackets(packets: Channel<Packet>, recorder: SibionicsRecorder) {
        for (packet in packets) {
            runCatching { recorder.record(packet.readings, packet.atMs, currentMac.orEmpty(), packet.sensorStartMs) }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    appLogger.error(LOG, "Falha ao gravar leituras",
                        mapOf("n" to packet.readings.size, "erro" to (e.message ?: e::class.simpleName.orEmpty())))
                }
            saveAlgorithmState(recorder)
        }
    }

    /**
     * Persiste o estado do algoritmo JNI (código + JSON + último índice) para manter o filtro
     * quente entre reinícios do processo. Usa o índice REAL alimentado ao algoritmo — e por isso só
     * depois que tudo o que ele já leu está gravado: senão, ao reiniciar no meio do histórico, o app
     * pediria a partir de um minuto adiante e perderia os que estavam na fila.
     */
    private suspend fun saveAlgorithmState(recorder: SibionicsRecorder) {
        val (json, index) = synchronized(protocolLock) {
            if (queued.decrementAndGet() > 0 || recorder.isWaiting || sensorCode.isBlank()) return
            val p = protocol ?: return
            (p.getContextJson()?.takeIf { it.isNotBlank() } ?: return) to p.lastProcessedIndex
        }
        preferences.saveAlgoContext(sensorCode, json, index)
    }

    // ── Loop de aviso de saúde ─────────────────────────────────────────────────

    /** Segue a chave "avisos do sensor", como os outros avisos daqui. */
    private suspend fun warnCodeRefused() {
        if (preferences.sensorWarnEnabled.first())
            notificationHelper.showSensorWarning(R.string.sensor_warn_code_title, R.string.sensor_warn_code_body)
    }

    /** Num processo novo o estado em memória está vazio: a última leitura e a idade do sensor saem do que está gravado. */
    private suspend fun SibionicsSensorStatus.orFromHistory(): SibionicsSensorStatus {
        if (lastReadingMs > 0L) return this
        val newest = repository.newestMeasurementMs.first().takeIf { it > 0L && it >= sensorStartMs } ?: return this
        val index = if (lastIndex < 0 && sensorStartMs > 0L) ((newest - sensorStartMs) / 60_000L).toInt() else lastIndex
        return copy(lastReadingMs = newest, lastIndex = index)
    }

    private suspend fun warningLoop() {
        while (true) {
            runCatching {
                if (!preferences.sensorWarnEnabled.first()) {
                    notificationHelper.cancelSensorWarning()
                } else if (codeRefused) {
                    warnCodeRefused()
                } else {
                    val agingDays   = preferences.sensorAgingDays.first()
                    val noSignalMin = preferences.sensorNoSignalMin.first()
                    val status      = statusHolder.status.value.orFromHistory()
                    // Sensor recém-inserido: os 60 min de aquecimento são silêncio ESPERADO
                    // (ver SibionicsSensorStatus.WARMUP_MINUTES). Alarmar aqui seria alarme
                    // falso a cada troca de sensor; a Home sinaliza o aquecimento no lugar.
                    // pairedMs = startedAt do período ATIVO em sensor_history — gravado no
                    // instante real do scan (SensorScanViewModel.saveSensor → startNew), não
                    // um timestamp reconstruído depois — por isso é a referência confiável.
                    val pairedMs  = sensorHistoryDao.observeActive().first()?.startedAt ?: 0L
                    val warmingUp = status.isWarmingUp(pairedMs)
                    if (warmingUp) {
                        appLogger.usage(LOG, "Sensor em aquecimento",
                            mapOf("minutosDecorridos" to (status.minutesSinceStart(pairedMs) ?: 0),
                                  "faltamMin" to status.warmupMinutesLeft(pairedMs)))
                    }
                    when (status.evaluateWarning(noSignalMin, agingDays, warmingUp = warmingUp)) {
                        // Sem leitura nenhuma para conferir, o aviso de que o sensor não reconecta continua valendo.
                        SensorWarning.NONE      -> if (status.connected || status.lastReadingMs > 0L) notificationHelper.cancelSensorWarning()
                        SensorWarning.NO_SIGNAL -> {
                            val min = status.minutesSinceReading() ?: 0
                            appLogger.usage(LOG, "Aviso: sem sinal", mapOf("minutosDesde" to min))
                            notificationHelper.showSensorWarning(
                                R.string.alert_title_stale, R.string.sensor_warn_no_signal_body, min)
                            // Sem leitura nova não há gatilho pro envio automático da Mi Band —
                            // sem isto o visor ficaria congelado sem nenhum indício de que os
                            // dados pararam de chegar.
                            miBandPusher.maybeSendStaleRefresh(min.toInt())
                        }
                        SensorWarning.EXPIRED -> {
                            val dias = status.ageDays() ?: 0
                            appLogger.error(LOG, "Aviso: sensor expirado",
                                mapOf("dias" to dias, "index" to status.lastIndex))
                            notificationHelper.showSensorWarning(
                                R.string.sensor_warn_expired_title, R.string.sensor_warn_expired_body, dias)
                            miBandPusher.maybeSendStaleRefresh(status.minutesSinceReading()?.toInt() ?: 0)
                        }
                        SensorWarning.CHECK_SENSOR -> {
                            val min = status.minutesSinceReading() ?: 0
                            appLogger.error(LOG, "Aviso: sensor inoperante", mapOf("minutosDesde" to min))
                            notificationHelper.showSensorWarning(
                                R.string.sensor_warn_check_title, R.string.sensor_warn_check_body, min)
                            miBandPusher.maybeSendStaleRefresh(min.toInt())
                        }
                        SensorWarning.AGING -> {
                            val days = status.ageDays() ?: 0
                            appLogger.usage(LOG, "Aviso: sensor antigo", mapOf("dias" to days))
                            notificationHelper.cancelSensorWarning()
                        }
                    }
                }
            }.onFailure { e ->
                appLogger.error(LOG, "Erro no warningLoop",
                    mapOf("error" to (e.message ?: e::class.simpleName.orEmpty())))
            }
            delay(60_000L)
        }
    }
}
