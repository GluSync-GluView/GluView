package com.gluview.app.data.sibionics

/** O que o [EcoReader] pede ao Bluetooth. Cada conexão tem um número, para um aviso atrasado da anterior não valer. */
interface EcoLink {
    /** Começa a conectar (ou a procurar) e devolve o número da conexão. */
    fun open(mac: String, name: String, how: EcoConnect): Int
    fun close()
    fun send(command: V120Command)
}

enum class EcoConnect(
    /** Quanto esperar por esta forma de conectar antes de passar à próxima. */
    val limitMs: Long
) {
    /** Conexão imediata no endereço salvo: rápida, mas desiste em segundos. */
    DIRECT(30_000),
    /**
     * Procura pelo nome exato e conecta. É a primeira ao abrir o app e ao religar o Bluetooth: aí o Android
     * esqueceu o tipo do endereço, e a conexão direta fica pendurada até o prazo (visto no emulador, 24/12/2026).
     */
    SCAN(45_000),
    /** O Android espera o transmissor reaparecer, mesmo com a tela apagada. */
    WAIT(15 * 60_000L)
}

sealed interface EcoEvent {
    /** Avisos da FF31 ligados: já dá para conversar. */
    data class Ready(val link: Int) : EcoEvent
    class Packet(val link: Int, val bytes: ByteArray) : EcoEvent
    data class Lost(val link: Int) : EcoEvent
    data object BluetoothOn : EcoEvent
    /** Passou o tempo de [EcoReader.waitMs] sem nada acontecer. */
    data object Timeout : EcoEvent
}

internal interface EcoClock {
    fun nowSecs(): Long
    /** Relógio que não pula quando a pessoa acerta a hora do celular. */
    fun elapsedMs(): Long
}

/** Uma sessão do sensor no transmissor, como está gravada. */
data class EcoStoredSession(val id: Long, val startSecs: Long, val sensorCode: String, val nextIndex: Int)

interface EcoRecordStore {
    /**
     * A sessão mais recente do transmissor, se for deste sensor. Uma sessão gravada sem código recebe o
     * [sensorCode], a não ser que ele já seja de outra sessão.
     */
    suspend fun resume(transmitter: String, sensorCode: String): EcoStoredSession?
    /** A sessão que começou em [startSecs] (com folga para o relógio), criando se não houver. */
    suspend fun open(transmitter: String, startSecs: Long, sensorCode: String): EcoStoredSession
    suspend fun indexes(sessionId: Long): List<Int>
    /** Grava os registros e o próximo a pedir, tudo ou nada. Devolve quantos eram novos. */
    suspend fun save(sessionId: Long, records: List<EcoRecord>, nextIndex: Int): Int
}

/** Para a tela. */
data class EcoStatus(
    val phase: Phase = Phase.IDLE,
    /** Registros gravados desta sessão. */
    val stored: Int = 0,
    val lastIndex: Int = 0,
    val lastRecordSecs: Long = 0,
    /** Quantos ainda faltam chegar do histórico. */
    val pending: Int = 0,
    /** Início do sensor, em segundos Unix; 0 = ainda não se sabe. */
    val startSecs: Long = 0,
    /** Conexões seguidas em que o transmissor aceitou a apresentação e não mandou nada. */
    val silentLinks: Int = 0
) {
    enum class Phase { IDLE, CONNECTING, AUTHENTICATING, RECEIVING, REFUSED, WRONG_CLOCK }

    /** Registros que deviam existir entre o primeiro minuto e o mais novo e não estão gravados. */
    val missing: Int get() = (lastIndex - stored).coerceAtLeast(0)
}

/** Quando e como voltar a conectar. Sem prazo final: só para se o transmissor nunca aceitou o GluView. */
internal object EcoReconnectPolicy {
    data class Next(val delayMs: Long, val how: EcoConnect)

    /** [failures] = conexões seguidas que não trouxeram nenhum registro novo. Null = parar. */
    fun after(loss: SibionicsV120Session.Loss, failures: Int): Next? = when (loss) {
        SibionicsV120Session.Loss.PAGE_END -> Next(1_500, EcoConnect.DIRECT)
        SibionicsV120Session.Loss.NO_DATA -> Next(30_000, EcoConnect.SCAN)
        SibionicsV120Session.Loss.REFUSED -> null
        // Entrega logo ao Android: ele reconecta mesmo com o celular dormindo, quando os prazos daqui atrasam.
        SibionicsV120Session.Loss.SIGNAL ->
            if (failures % 2 == 0) Next(500, EcoConnect.WAIT) else Next(2_000, EcoConnect.SCAN)
    }
}

/** Registro técnico do app; nada disto aparece na tela. */
internal fun interface EcoLogger { fun usage(message: String, extras: Map<String, Any>) }

/**
 * Lê o GS1 Eco: liga a conversa ([SibionicsV120Session]), a validação e a gravação, e decide quando reconectar.
 * Sem Android, para ser testado inteiro com um transmissor simulado (EcoReaderTest).
 *
 * Só leitura: nunca inicia nem encerra sensor. E só guarda registros crus: converter em glicemia depende do
 * algoritmo do fabricante, ainda não confirmado, e mostrar o valor cru como mg/dL seria perigoso.
 *
 * Um evento por vez: quem chama espera cada [on] terminar.
 */
internal class EcoReader(
    private val mac: String,
    private val transmitter: String,
    private val sensorCode: String,
    private val link: EcoLink,
    private val store: EcoRecordStore,
    private val clock: EcoClock,
    key: V120AppKey = V120AppKey.INTERNATIONAL,
    private val onStatus: (EcoStatus) -> Unit = {},
    private val logger: EcoLogger = EcoLogger { _, _ -> }
) {
    private enum class Step { WAITING, CONNECTING, OPEN, STOPPED }

    private val session = SibionicsV120Session(mac, key)
    private var validator = EcoReadingValidator()
    private var stored: EcoStoredSession? = null
    private var nextIndex = 1

    private var step = Step.STOPPED
    private var current = 0
    private var how = EcoConnect.DIRECT
    private var deadlineMs = 0L
    private var failures = 0
    private var badPackets = 0
    /** Trocas de sessão seguidas sem gravar nada entre elas. */
    private var switches = 0
    private var openedAt = 1
    /** Registros que chegaram nesta conexão. */
    private var received = 0
    /** Conexões seguidas sem nenhum registro, com um sensor que já foi lido. */
    private var silent = 0

    var status = EcoStatus()
        private set(value) { if (field != value) { field = value; onStatus(value) } }

    suspend fun start() {
        // Outro código de sensor = a pessoa trocou o sensor: começa do primeiro registro da sessão nova.
        store.resume(transmitter, sensorCode)?.let { use(it) }
        connect(EcoConnect.SCAN)
    }

    /** Quanto dá para esperar o próximo evento antes de mandar [EcoEvent.Timeout]. */
    fun waitMs(): Long = if (step == Step.STOPPED) Long.MAX_VALUE else (deadlineMs - clock.elapsedMs()).coerceAtLeast(0)

    suspend fun on(event: EcoEvent) {
        if (step == Step.STOPPED) return
        when (event) {
            is EcoEvent.Ready -> if (event.link == current && step == Step.CONNECTING) onReady()
            is EcoEvent.Packet -> if (event.link == current && step == Step.OPEN) onPacket(event.bytes)
            is EcoEvent.Lost -> if (event.link == current && step != Step.WAITING) onLost()
            EcoEvent.BluetoothOn -> if (step != Step.OPEN) { failures = 0; connect(EcoConnect.SCAN) }
            EcoEvent.Timeout -> if (waitMs() == 0L) when (step) {
                Step.WAITING -> connect(how)
                else -> {
                    logger.usage("Tempo esgotado", mapOf("etapa" to step.name))
                    // Conectado por mais de um minuto sem o registro que vem a cada minuto: já dá para conferir a troca.
                    if (session.state == SibionicsV120Session.State.WAITING_DATA) silent = SILENT_LINKS_TO_CHECK
                    drop()
                }
            }
        }
    }

    private fun connect(mode: EcoConnect) {
        step = Step.CONNECTING
        badPackets = 0
        received = 0
        limit(mode.limitMs)
        status = status.copy(phase = EcoStatus.Phase.CONNECTING)
        current = link.open(mac, transmitter, mode)
    }

    private fun onReady() {
        step = Step.OPEN
        limit(AUTH_REPLY_MS)
        // Sensor já lido e transmissor mudo: pode ser um sensor novo, que ainda não chegou ao registro pedido. Pede
        // do primeiro; se for o mesmo sensor, basta um pacote para saber, e a leitura volta para onde estava.
        val checkSwap = silent >= SILENT_LINKS_TO_CHECK
        if (checkSwap) { logger.usage("Transmissor mudo: conferindo se o sensor foi trocado", emptyMap()); silent = 0 }
        session.resumeFrom(if (checkSwap) 1 else nextIndex)
        openedAt = nextIndex
        status = status.copy(phase = EcoStatus.Phase.AUTHENTICATING)
        send(session.onLinkReady())
    }

    private suspend fun onPacket(bytes: ByteArray) {
        val reply = SibionicsV120Frames.decode(bytes)
        if (reply == null) {
            logger.usage("Pacote descartado (tamanho ou soma errados)", mapOf("bytes" to bytes.size, "hex" to bytes.hex()))
            session.onBadPacket()
            if (++badPackets >= MAX_BAD_PACKETS) drop()
            return
        }
        badPackets = 0
        if (reply is V120Reply.Data && reply.records.isNotEmpty()) { onRecords(reply, bytes); return }
        logger.usage("Resposta do transmissor", mapOf("resposta" to reply.toString(), "hex" to bytes.hex()))
        if (reply == V120Reply.WantsReset) logger.usage("O transmissor pede para encerrar a sessão; o GluView não envia isso", emptyMap())
        val before = session.state
        send(session.onReply(reply))
        if (session.state == SibionicsV120Session.State.WAITING_DATA && before != session.state) limit(FIRST_DATA_MS)
        if (reply is V120Reply.Data) { limit(LIVE_SILENCE_MS); status = status.copy(phase = EcoStatus.Phase.RECEIVING, pending = 0, silentLinks = 0) }
        // Recusada de vez no meio da conexão: nada mais vai chegar.
        if (session.state == SibionicsV120Session.State.REFUSED) drop()
    }

    private suspend fun onRecords(reply: V120Reply.Data, bytes: ByteArray) {
        silent = 0
        when (val verdict = validator.check(reply.records, clock.nowSecs())) {
            is EcoReadingValidator.Verdict.WrongClock -> {
                logger.usage("Hora impossível no pacote", mapOf("hora" to verdict.timeSecs, "hex" to bytes.hex()))
                reopen(CLOCK, EcoStatus.Phase.WRONG_CLOCK)
            }
            is EcoReadingValidator.Verdict.OtherSession -> {
                // Guarda à parte. O código lido só vale se a sessão que terminou era de outro sensor; senão, a troca
                // foi feita no app oficial sem ler a caixa aqui.
                val before = stored?.sensorCode.orEmpty()
                val code = if (before.isEmpty() || before == sensorCode) "" else sensorCode
                logger.usage("O transmissor está com outro sensor", mapOf("inicio" to verdict.startSecs, "vez" to ++switches, "hex" to bytes.hex()))
                use(store.open(transmitter, verdict.startSecs, code))
                // Relógio do transmissor acertado no meio da sessão faria as duas se alternarem sem parar.
                if (switches > MAX_SESSION_SWITCHES) reopen(CLOCK, EcoStatus.Phase.WRONG_CLOCK) else reopen(NOW)
            }
            is EcoReadingValidator.Verdict.Accepted -> {
                val target = stored ?: store.open(transmitter, validator.startSecs!!, sensorCode).also { use(it) }
                if (target.nextIndex > session.nextIndex) {
                    // Já gravada: a do sensor anterior, ou a conferência de sensor trocado. Continua de onde parou.
                    logger.usage("Sessão já conhecida", mapOf("mesmoSensor" to (target.sensorCode == sensorCode), "proximo" to nextIndex))
                    reopen(NOW)
                } else save(target, reply, verdict.records, bytes)
            }
        }
    }

    private suspend fun save(target: EcoStoredSession, reply: V120Reply.Data, fresh: List<EcoRecord>, bytes: ByteArray) {
        send(session.onReply(reply))
        val added = store.save(target.id, fresh, session.nextIndex)
        validator.markStored(fresh)
        nextIndex = session.nextIndex
        stored = target.copy(nextIndex = nextIndex)
        if (nextIndex > openedAt) { failures = 0; switches = 0 }
        val last = reply.records.last()
        status = status.copy(phase = EcoStatus.Phase.RECEIVING, stored = status.stored + added,
            lastIndex = maxOf(status.lastIndex, last.index), lastRecordSecs = maxOf(status.lastRecordSecs, last.timeSecs),
            pending = last.remaining, silentLinks = 0)
        received += reply.records.size
        // Uma linha por pacote seriam 20 mil num sensor inteiro: do histórico vai só o total, e os valores crus ficam
        // no banco. Ao vivo, o pacote vai por inteiro.
        if (last.remaining == 0) logger.usage("Registros em dia", mapOf("nestaConexao" to received, "novos" to added, "ultimo" to last.index,
            "hex" to bytes.hex()))
        limit(if (last.remaining > 0) HISTORY_SILENCE_MS else LIVE_SILENCE_MS)
        if (session.needsRestart) { logger.usage("Buraco no histórico: pedindo de novo", mapOf("desde" to nextIndex)); drop() }
    }

    /** Falha ao gravar ou erro inesperado: volta ao que está gravado e reconecta. */
    fun recover(reason: String) {
        if (step == Step.STOPPED) return
        logger.usage("Erro na leitura", mapOf("erro" to reason))
        reopen(EcoReconnectPolicy.Next(30_000, EcoConnect.DIRECT))
    }

    private fun reopen(next: EcoReconnectPolicy.Next, phase: EcoStatus.Phase = EcoStatus.Phase.CONNECTING) {
        link.close()
        session.onClosedByApp()
        retry(next, phase)
    }

    private suspend fun use(session: EcoStoredSession) {
        stored = session
        nextIndex = session.nextIndex
        val indexes = store.indexes(session.id)
        validator = EcoReadingValidator(session.startSecs, indexes)
        val last = indexes.maxOrNull() ?: 0
        status = status.copy(stored = indexes.size, lastIndex = last, pending = 0, startSecs = session.startSecs,
            lastRecordSecs = if (last == 0) 0 else session.startSecs + last * 60L)
    }

    private fun drop() { link.close(); onLost() }

    private fun onLost() {
        val restart = session.needsRestart
        var loss = session.onLinkLost()
        // Página que não trouxe nada de novo não é página: sem isto, um transmissor travado viraria reconexão sem fim.
        if (loss == SibionicsV120Session.Loss.PAGE_END && nextIndex <= openedAt) loss = SibionicsV120Session.Loss.SIGNAL
        if (loss == SibionicsV120Session.Loss.SIGNAL && restart) loss = SibionicsV120Session.Loss.PAGE_END
        if (loss == SibionicsV120Session.Loss.NO_DATA || loss == SibionicsV120Session.Loss.REFUSED) {
            // Já leu este transmissor antes: a chave está certa. Era só não haver registro novo ainda, ou sinal ruim.
            if (stored != null) {
                silent++
                session.onClosedByApp()
                loss = if (failures == 0) SibionicsV120Session.Loss.SIGNAL else SibionicsV120Session.Loss.NO_DATA
            } else status = status.copy(silentLinks = status.silentLinks + 1)
        }
        val next = EcoReconnectPolicy.after(loss, failures++)
        logger.usage("Conexão terminou", mapOf("motivo" to loss.name, "tentativa" to failures, "registros" to received))
        if (next == null) {
            step = Step.STOPPED
            status = status.copy(phase = EcoStatus.Phase.REFUSED)
        } else retry(next)
    }

    private fun retry(next: EcoReconnectPolicy.Next, phase: EcoStatus.Phase = EcoStatus.Phase.CONNECTING) {
        step = Step.WAITING
        how = next.how
        limit(next.delayMs)
        status = status.copy(phase = phase)
    }

    private fun limit(ms: Long) { deadlineMs = clock.elapsedMs() + ms }

    private fun send(commands: List<V120Command>) = commands.forEach {
        check(!it.changesSensor) { "leitura passiva não pode ${it.name}" }
        logger.usage("Comando enviado", mapOf("comando" to it.name, "hex" to it.wire.hex()))
        link.send(it)
    }

    /** Como o pacote passou no ar (tools/sibionics-eco-log.py e [SibionicsV120Frames.crypt] decifram). */
    private fun ByteArray.hex() = joinToString(" ") { "%02X".format(it) }

    private companion object {
        val NOW = EcoReconnectPolicy.Next(1_500, EcoConnect.DIRECT)
        val CLOCK = EcoReconnectPolicy.Next(5 * 60_000L, EcoConnect.DIRECT)
        const val MAX_SESSION_SWITCHES = 3
        const val SILENT_LINKS_TO_CHECK = 2
        /** A resposta da apresentação vem na hora; se chegou estragada, não adianta esperar por ela. */
        const val AUTH_REPLY_MS = 15_000L
        /** Com tudo em dia, o próximo registro leva até um minuto. Se recusou a chave, o transmissor desliga antes. */
        const val FIRST_DATA_MS = 90_000L
        const val HISTORY_SILENCE_MS = 30_000L
        /** Ao vivo vem um registro por minuto. */
        const val LIVE_SILENCE_MS = 330_000L
        const val MAX_BAD_PACKETS = 3
    }
}
