package com.gluview.app.data.sibionics

import androidx.annotation.StringRes
import com.gluview.app.data.sensor.LongWait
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
import kotlinx.coroutines.isActive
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
 * ## Reconexão automática (ver [SibionicsReconnectPolicy])
 * Quando a conexão cai, o Android fica esperando o sensor voltar, o que funciona com o celular dormindo. Além disso, de
 * tempos em tempos o app tenta na hora, porque em alguns aparelhos a espera não vê o sensor que está ali. Não desiste
 * nunca; depois de cerca de 1 h sem conseguir, avisa.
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

        /** De quanto em quanto tempo o protocolo confere se o sensor respondeu ([SibionicsProtocol.onTick]). */
        const val TICK_MS = 20_000L

        /** O estado salvo é da biblioteca que o gerou: o mesmo código lido pela outra não pode recebê-lo. */
        const val V110_STATE = "v110:"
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

    /** NOW = tentativa que acaba em cerca de 30 s; WAITING = o Android espera o sensor aparecer; UP = glicemia ligada. */
    private enum class Link { DOWN, NOW, WAITING, UP }
    /** Segundo o Bluetooth. O status da tela não serve: uma leitura atrasada da fila também o liga. */
    private var link = Link.DOWN
    /** Esta conexão já deu leitura. */
    @Volatile private var useful = false
    private val pause = LongWait()

    @Volatile private var currentMac: String? = null
    @Volatile private var stopped = false
    @Volatile private var packets: Channel<Packet>? = null
    /** Por que este sensor não vai dar leitura até a pessoa mudar algo. null = nada foi recusado. */
    @Volatile private var refusal: SibionicsProtocol.Refusal? = null

    /** Nome do rádio conectado e código da caixa, quando os dois não combinam. */
    @Volatile private var stranger: Pair<String, String>? = null

    /** O aviso na tela é de sinal ou de saúde do sensor, e não o de [stranger]. */
    @Volatile private var otherWarning = false
    /** O contexto nativo não aceita duas threads: pacote (Bluetooth) e gravação do estado usam esta trava. */
    private val protocolLock = Any()
    private val queued = AtomicInteger()
    @Volatile private var sourceType: DataSourceType? = null
    @Volatile private var sensorCode: String = ""   // 连接码 atual, p/ persistir o contexto do algoritmo

    // ── Ciclo de vida ──────────────────────────────────────────────────────────

    override fun start(dataSourceType: DataSourceType) {
        if (scope != null) return
        synchronized(linkLock) { stopped = false; link = Link.DOWN; useful = false }
        refusal = null
        stranger = null
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO + appLogger.crashGuard(LOG))
        scope = s

        sourceType = dataSourceType
        s.launch {
            val mac        = preferences.sibionicsMac.first()
            val serial     = preferences.sibionicsSerial.first()
            val customerId = preferences.sibionicsCustomerId.first()
            val sensorId   = connectionCode(serial, customerId)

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
            // Sensor físico REALMENTE diferente zera a âncora persistida no momento da troca (ver
            // AppPreferences.saveSibionicsSetup) — só nesse caso caímos no reset de verdade abaixo.
            // Quem diz que é outro sensor é o código de conexão: a série pode ficar vazia nos dois, e o início
            // herdado do anterior datava tudo errado.
            val known = statusHolder.status.value
            val persistedStartMs = preferences.sibionicsSensorStartMs.first()
            if (known.serial != serial || known.code != sensorId || (persistedStartMs > 0L) != (known.sensorStartMs > 0L)) {
                if (persistedStartMs > 0L) {
                    appLogger.usage(LOG, "Processo reiniciado — restaurando início do sensor persistido",
                        mapOf("serial" to serial, "sensorStartMs" to persistedStartMs))
                    statusHolder.restoreAnchor(serial, persistedStartMs, sensorId)
                } else {
                    appLogger.usage(LOG, "Sensor diferente do anterior — reiniciando início/idade rastreados",
                        mapOf("serialAnterior" to (known.serial ?: ""), "serialNovo" to serial,
                              "codigoAnterior" to (known.code ?: ""), "codigoNovo" to sensorId))
                    statusHolder.resetForNewSensor(serial, sensorId)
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

            val created = when (dataSourceType) {
                // A biblioteca lê só 8 caracteres: o código de conexão, não o começo do serial.
                DataSourceType.SIBIONICS_NACIONAL -> {
                    sensorCode = V110_STATE + sensorId
                    val (savedCtx, savedIdx) = savedState() ?: (null to -1)
                    appLogger.usage(LOG, "Preparando protocolo v1.1.0",
                        mapOf("sensorId" to sensorId, "restauraContexto" to (savedCtx != null), "idxSalvo" to savedIdx))
                    SibionicsV110Protocol.create(sensorId, appLogger, oracle, savedCtx, savedIdx)
                        .also { if (it == null) refusal = SibionicsProtocol.Refusal.CODE }
                }
                // Sensor Chinês (Sugar Joy, família LT25xx) = protocolo v1.1.2, NÃO v1.2.0.
                // Confirmado por RE: o app oficial com.sugarjoy.plus usa libnative-algorithm-jni-v112.so.
                // O caminho v1.2.0 (libdata-handle-lib.so) era de outro app (Sijoy) e travava o processo.
                // O algoritmo quer o ID de 8 chars (连接码), não o serial GS1 completo:
                //   prefere o customerId escaneado; senão deriva do serial (chars 6-13).
                DataSourceType.SIBIONICS_CHINES   -> {
                    sensorCode = sensorId
                    if (!SibionicsQrParser.isConnectionCode(sensorId)) refusal = SibionicsProtocol.Refusal.CODE
                    val (savedCtx, savedIdx) = savedState() ?: (null to -1)
                    appLogger.usage(LOG, "Preparando protocolo v1.1.2",
                        mapOf("sensorId" to sensorId, "restauraContexto" to (savedCtx != null),
                              "idxSalvo" to savedIdx))
                    val reuseTransmitter = preferences.sibionicsReuseTransmitter.first()
                    SibionicsV112Protocol.create(
                        mac, sensorId, serial, appLogger,
                        restoreContextJson = savedCtx,
                        restoreLastIndex   = savedIdx,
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
                    sensorCode = "" // o GS3 não tem algoritmo a guardar
                    val savedIdx = if (persistedStartMs > 0L)
                        repository.storedSensorMinutes(mac, persistedStartMs, System.currentTimeMillis()).maxOrNull() ?: -1 else -1
                    val savedTimeSecs = if (savedIdx >= 0) (persistedStartMs / 1000L) + (savedIdx * 60L) else 0L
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

            // Parou enquanto isto era preparado: nada fica aberto, nem toma o lugar da fonte que começou depois.
            fun over() = stopped || !s.isActive
            synchronized(protocolLock) {
                if (over()) { created?.release(); return@launch }
                protocol = created
            }
            if (created == null) {
                appLogger.error(LOG, "Protocolo indisponível (biblioteca ausente ou código do sensor recusado)",
                    mapOf("fonte" to dataSourceType.label, "serial" to serial))
                refusal?.let { warnRefused(it) }
                return@launch
            }

            appLogger.usage(LOG, "Protocolo criado — conectando ao sensor",
                mapOf("protocolo" to created::class.simpleName.orEmpty()))
            synchronized(linkLock) {
                if (over()) return@launch
                ble.setListener(this@SibionicsBleSource)
                open(mac, wait = false)
            }
        }

        s.launch { warningLoop() }
        s.launch { while (true) { delay(TICK_MS); if (isLinkUp()) tick() } }
    }

    private fun connectionCode(serial: String, customerId: String): String =
        customerId.ifBlank { SibionicsQrParser.connectionCodeFrom(serial) }.trim()

    /**
     * Estado do algoritmo (JSON e último minuto) SOMENTE se for do MESMO sensor ([sensorCode] bate).
     * Caso contrário, começa limpo (aquecimento) — nunca restaura estado alheio/lixo.
     */
    private suspend fun savedState(): Pair<String, Int>? {
        val json  = preferences.sibionicsAlgoCtx.first()
        val index = preferences.sibionicsAlgoIdx.first()
        return if (preferences.sibionicsAlgoCode.first() == sensorCode && json.isNotBlank() && index >= 0) json to index else null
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
        if (stopped) return // aviso que já estava a caminho quando a fonte parou
        statusHolder.onConnectionChanged(connected)
        if (connected) {
            synchronized(linkLock) {
                link = Link.UP
                useful = false
                reconnectJob?.cancel()
                reconnectJob = null
            }
            // Dedup é responsabilidade do protocolo (gate de ordem por lastIndex, persistido).
            // NÃO limpamos nada aqui — o contexto do algoritmo permanece quente na reconexão.
            appLogger.usage(LOG, "Sensor conectado — prontos para receber pacotes")
            scope?.launch {
                if (preferences.sensorWarnEnabled.first()) clearWarning() else notificationHelper.cancelSensorWarning()
                verifyConnectedIdentity()
            }
        } else synchronized(linkLock) {
            // Volta a esperar já, sem depender de temporizador. Menos quando a conexão não deu leitura nenhuma, ou quando
            // foi a própria espera que falhou: abrir outra em seguida seria um laço, e a agenda cuida disso.
            val waitNow = link == Link.NOW || link == Link.UP && useful
            link = Link.DOWN
            useful = false
            val mac = currentMac
            if (!stopped && mac != null) {
                appLogger.error(LOG, "Conexão perdida", mapOf("esperaJa" to waitNow))
                // Cada tentativa que falha também cai aqui: a agenda em andamento continua de onde está.
                if (reconnectJob?.isActive != true) startReconnect(mac)
                if (waitNow) open(mac, wait = true)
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
            open(mac, wait = false) // o rádio caiu: o que houvesse antes não vale mais
        }
    }

    /** A conexão muda cai aqui, e a tentativa que passou da hora com o celular dormindo é feita. */
    override suspend fun checkLink() {
        if (stopped) return
        ble.checkLink()
        pause.wakeIfDue()
    }

    override fun onReady() {
        appLogger.usage(LOG, "BLE pronto (CCCD ok) — inicializando protocolo")
        talk { p -> p.onReady { bytes -> ble.writeCommand(bytes) }; emptyList() }
    }

    /** Uma volta do relógio do protocolo, com a conexão aberta. */
    internal fun tick() { talk { p -> p.onTick { bytes -> ble.writeCommand(bytes) } } }

    /**
     * Uma conversa com o protocolo: põe na fila de gravação as leituras que saírem dela e para, ou abre outra conexão,
     * se ele não tem como seguir. null = ainda não há protocolo.
     */
    private fun talk(step: (SibionicsProtocol) -> List<SibionicsProtocol.Reading>): List<SibionicsProtocol.Reading>? {
        val (readings, refused, reconnect) = synchronized(protocolLock) {
            val p = protocol ?: return null
            val decoded = step(p)
            if (decoded.isNotEmpty()) {
                useful = true
                queued.incrementAndGet()
                packets?.trySend(Packet(decoded, System.currentTimeMillis(), p.sensorStartMs, currentMac.orEmpty()))
            }
            Triple(decoded, p.refusal, p.needsReconnect)
        }
        if (refused != null) {
            if (refusal != null) return readings
            // Reconectar daria a mesma resposta: avisa e para, em vez de gastar bateria à toa.
            appLogger.error(LOG, "Sensor recusado — sem novas tentativas", mapOf("motivo" to refused.name))
            refusal = refused
            currentMac = null
            scope?.launch { warnRefused(refused) }
            ble.disconnect()
        } else if (reconnect && isLinkUp()) {
            appLogger.error(LOG, "O sensor não respondeu nesta conexão — abrindo outra")
            ble.disconnect()
        }
        return readings
    }

    override fun onPacket(raw: ByteArray) {
        // O protocolo loga internamente cada passo (auth, decode, JSON).
        // Aqui registramos só o envelope de entrada e o resultado final.
        val readings = talk { p -> p.onPacket(raw) { bytes -> ble.writeCommand(bytes) } } ?: run {
            appLogger.error(LOG, "Pacote recebido mas protocolo é null (ainda inicializando?)",
                mapOf("bytes" to raw.size))
            return
        }

        if (readings.isEmpty()) {
            // Normal durante auth v1.2.0; inesperado no v1.1.0 após READY
            appLogger.usage(LOG, "Pacote processado sem leituras (auth ou sem glicemia)",
                mapOf("bytes" to raw.size))
            return
        }

        appLogger.usage(LOG, "Leituras prontas para persistir", mapOf("n" to readings.size))
    }

    // ── Reconexão ──────────────────────────────────────────────────────────────

    /** Chamar com [linkLock] travado. Se nem deu para começar, a agenda tenta de novo. */
    private fun open(mac: String, wait: Boolean) {
        useful = false
        link = when {
            !ble.connect(mac, wait) -> Link.DOWN
            wait -> Link.WAITING
            else -> Link.NOW
        }
        if (link == Link.DOWN && reconnectJob?.isActive != true) startReconnect(mac)
    }

    /**
     * Tenta na hora, a não ser que já haja conexão: o gerente fecha a anterior ao abrir outra. Com [keepWaiting], a espera
     * que já está aberta também fica. True = já havia conexão.
     */
    internal fun connectIfDown(mac: String, keepWaiting: Boolean = false): Boolean = synchronized(linkLock) {
        if (link != Link.UP && !stopped && !(keepWaiting && link == Link.WAITING)) open(mac, wait = false)
        link == Link.UP
    }

    private fun isLinkUp(): Boolean = synchronized(linkLock) { link == Link.UP }

    /** Chamar com [linkLock] travado. */
    private fun startReconnect(mac: String) {
        reconnectJob?.cancel()
        reconnectJob = scope?.launch {
            appLogger.usage(LOG, "Agenda de reconexão iniciada",
                mapOf("mac" to mac, "tentativas" to SibionicsReconnectPolicy.SCHEDULE_MS.size, "duracaoMinutos" to 60))
            retryUntilConnected(SibionicsReconnectPolicy.SCHEDULE_MS, SibionicsReconnectPolicy.EVERY_MS, onScheduleOver = {
                appLogger.error(LOG, "Sensor não reconectou após 60 min — seguindo tentando",
                    mapOf("mac" to mac, "tentativas" to SibionicsReconnectPolicy.SCHEDULE_MS.size))
                if (preferences.sensorWarnEnabled.first())
                    warn(R.string.sensor_warn_disconnected_title, R.string.sibionics_warn_disconnected_body)
            }, pause = pause) { n ->
                val target = currentMac ?: return@retryUntilConnected true
                appLogger.usage(LOG, "Tentativa de reconexão BLE", mapOf("tentativa" to n, "mac" to target))

                if (connectIfDown(target, keepWaiting = !SibionicsReconnectPolicy.connectsNowAt(n))) return@retryUntilConnected true

                // Janela para o handshake GATT completar antes da próxima espera
                pause.wait(SibionicsReconnectPolicy.HANDSHAKE_MS)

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
                        pause.wait(SibionicsReconnectPolicy.HANDSHAKE_MS)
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
     * padrão diferente), e a regra da Fase 3 é nunca interromper leitura. Um sensor errado passa a
     * ser visível no log e num aviso, em vez de se disfarçar de sensor em aquecimento — que foi
     * exatamente o que custou 1h13 sem dado ao trocar de sensor — ou de medir com o código do anterior.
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
        val code = SensorCode(connectionCode(serial, customerId), serial)
        if (!code.isValid) return

        if (SibionicsIdentityMatcher().matches(name, code)) {
            stranger = null
            if (preferences.sibionicsBleName.first() != name) {
                preferences.saveSibionicsBleName(name)
                appLogger.usage(LOG, "Identidade do sensor confirmada",
                    mapOf("nome" to name, "codigo" to code.connectionCode))
            }
        } else {
            appLogger.error(LOG, "Sensor conectado NÃO corresponde à embalagem escaneada",
                mapOf("nomeAnunciado" to name, "codigoEsperado" to code.connectionCode,
                      "mac" to (currentMac ?: "?")))
            val seen = name to code.connectionCode
            val again = stranger == seen
            stranger = seen
            // Uma vez por sensor: numa conexão que cai e volta, o mesmo aviso a cada volta só cansaria.
            if (!again && preferences.sensorWarnEnabled.first()) warnStranger(seen)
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
        val code = SensorCode(connectionCode(serial, customerId), serial)
        if (!code.isValid) {
            appLogger.error(LOG, "Redescoberta ignorada — sem código de conexão utilizável")
            return null
        }
        appLogger.usage(LOG, "Reconexão falhou repetidamente — procurando o sensor da embalagem")
        val found = runCatching { discovery.findSensor(code, SibionicsIdentityMatcher(), onlyIfFree = true,
            knownName = preferences.sibionicsBleName.first()) }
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
    private class Packet(val readings: List<SibionicsProtocol.Reading>, val atMs: Long, val sensorStartMs: Long, val mac: String)

    /** Grava um pacote por vez, na ordem de chegada: a data de um depende do início acertado pelo anterior. */
    private suspend fun recordPackets(packets: Channel<Packet>, recorder: SibionicsRecorder) {
        for (packet in packets) {
            runCatching { recorder.record(packet.readings, packet.atMs, packet.mac, packet.sensorStartMs) }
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

    private fun warn(@StringRes title: Int, @StringRes body: Int, vararg args: Any) {
        otherWarning = true
        notificationHelper.showSensorWarning(title, body, *args)
    }

    private fun warnStranger(seen: Pair<String, String>) {
        otherWarning = false
        notificationHelper.showSensorWarning(R.string.sensor_warn_identity_title, R.string.sensor_warn_identity_body, seen.first, seen.second)
    }

    /** Nada de errado com o sinal nem com o sensor. O aviso de sensor trocado continua valendo e volta para o lugar do que sai. */
    private fun clearWarning() {
        val seen = stranger
        if (seen == null) notificationHelper.cancelSensorWarning() else if (otherWarning) warnStranger(seen)
        otherWarning = false
    }

    /** Segue a chave "avisos do sensor", como os outros avisos daqui. */
    private suspend fun warnRefused(why: SibionicsProtocol.Refusal) {
        if (!preferences.sensorWarnEnabled.first()) return
        when (why) {
            SibionicsProtocol.Refusal.CODE    -> warn(R.string.sensor_warn_code_title, R.string.sensor_warn_code_body)
            SibionicsProtocol.Refusal.ACCOUNT -> warn(R.string.sensor_warn_gs3_account_title, R.string.sensor_warn_gs3_account_body)
            SibionicsProtocol.Refusal.VERSION -> warn(R.string.sensor_warn_gs3_version_title, R.string.sensor_warn_gs3_version_body)
        }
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
                val refused = refusal
                if (!preferences.sensorWarnEnabled.first()) {
                    notificationHelper.cancelSensorWarning()
                } else if (refused != null) {
                    warnRefused(refused)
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
                        SensorWarning.NONE      -> if (status.connected || status.lastReadingMs > 0L) clearWarning()
                        SensorWarning.UNRELIABLE -> {
                            val min = status.minutesSinceReading() ?: 0
                            appLogger.error(LOG, "Aviso: medida não confiável", mapOf("minutosDesde" to min, "index" to status.lastIndex))
                            warn(R.string.sensor_warn_unreliable_title, R.string.sensor_warn_unreliable_body, min)
                            miBandPusher.maybeSendStaleRefresh(min.toInt())
                        }
                        SensorWarning.NO_SIGNAL -> {
                            val min = status.minutesSinceReading() ?: 0
                            appLogger.usage(LOG, "Aviso: sem sinal", mapOf("minutosDesde" to min))
                            warn(R.string.alert_title_stale, R.string.sensor_warn_no_signal_body, min)
                            // Sem leitura nova não há gatilho pro envio automático da Mi Band —
                            // sem isto o visor ficaria congelado sem nenhum indício de que os
                            // dados pararam de chegar.
                            miBandPusher.maybeSendStaleRefresh(min.toInt())
                        }
                        SensorWarning.EXPIRED -> {
                            val dias = status.ageDays() ?: 0
                            appLogger.error(LOG, "Aviso: sensor expirado",
                                mapOf("dias" to dias, "index" to status.lastIndex))
                            warn(R.string.sensor_warn_expired_title, R.string.sensor_warn_expired_body, dias)
                            miBandPusher.maybeSendStaleRefresh(status.minutesSinceReading()?.toInt() ?: 0)
                        }
                        SensorWarning.CHECK_SENSOR -> {
                            val min = status.minutesSinceReading() ?: 0
                            appLogger.error(LOG, "Aviso: sensor inoperante", mapOf("minutosDesde" to min))
                            warn(R.string.sensor_warn_check_title, R.string.sensor_warn_check_body, min)
                            miBandPusher.maybeSendStaleRefresh(min.toInt())
                        }
                        SensorWarning.AGING -> {
                            val days = status.ageDays() ?: 0
                            appLogger.usage(LOG, "Aviso: sensor antigo", mapOf("dias" to days))
                            clearWarning()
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
