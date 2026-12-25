package com.gluview.app.data.sibionics

/**
 * Conversa com o transmissor do Eco, sem Android: entra o que aconteceu, saem os comandos a enviar, na ordem.
 *
 * Só leitura passiva: se apresenta, continua a sessão que já existe e pede os registros que faltam. Iniciar e
 * encerrar sensor é com o [EcoStartFlow], enquanto a sessão fica em [State.ACCEPTED].
 */
internal class SibionicsV120Session(
    private val mac: String,
    private val key: V120AppKey,
    /** Primeiro registro ainda não gravado (1 = sensor nunca lido). */
    nextIndex: Int = 1
) {
    enum class State { DISCONNECTED, AUTHENTICATING, ACCEPTED, WAITING_DATA, RECEIVING, REFUSED }

    /** Por que a conexão caiu, para quem reconecta saber o que fazer. */
    enum class Loss {
        /** O transmissor derruba a conexão a cada página do histórico: reconectar já, sem contar como falha. */
        PAGE_END,
        /** Sinal fraco, bateria, outro aparelho: seguir a agenda normal. */
        SIGNAL,
        /** Aceitou a autenticação e não mandou nada: é assim que uma chave errada aparece. */
        NO_DATA,
        /** [MAX_TRIES] vezes sem dados: parar e avisar, sem tentar iniciar nem encerrar nada. */
        REFUSED
    }

    var state = State.DISCONNECTED
        private set
    var nextIndex = nextIndex.coerceAtLeast(1)
        private set
    var wantsReset = false
        private set
    /** Chegou ao registro mais novo com um buraco para trás: reconectar e pedir de novo a partir dele. */
    var needsRestart = false
        private set

    private var authTries = 0
    private var linksWithoutData = 0
    private var remaining = 0
    private var firstReply = false
    private var sawEarly = false
    private var gapAt = 0
    private var gapTries = 0
    private var readWhenAccepted = true

    /** Notificações da FF31 ligadas. [read] falso = depois de se apresentar, parar e esperar [startReading]. */
    fun onLinkReady(read: Boolean = true): List<V120Command> {
        readWhenAccepted = read
        if (state == State.REFUSED) return emptyList()
        authTries = 0
        remaining = 0
        needsRestart = false
        return authenticate()
    }

    /** Recomeça do que está gravado: o que chegou e não foi gravado precisa ser pedido de novo. */
    fun resumeFrom(index: Int) { nextIndex = index.coerceAtLeast(1) }

    /** Pacote estragado: o que vier depois dele não pode ser tomado como "o transmissor só tem daqui em diante". */
    fun onBadPacket() { firstReply = false }

    fun onReply(reply: V120Reply): List<V120Command> {
        if (state == State.REFUSED || state == State.DISCONNECTED) return emptyList()
        return when (reply) {
            V120Reply.Hello -> authenticate()
            V120Reply.WantsReset -> { wantsReset = true; emptyList() }
            is V120Reply.Ack -> if (reply.command == SibionicsV120Frames.CMD_AUTH) onAuthReply(reply) else emptyList()
            is V120Reply.Data -> { onData(reply.records); emptyList() }
            is V120Reply.Other -> emptyList()
        }
    }

    fun onLinkLost(): Loss {
        val before = state
        if (before == State.REFUSED) return Loss.REFUSED
        state = State.DISCONNECTED
        return when {
            before == State.RECEIVING -> if (remaining > 0) Loss.PAGE_END else Loss.SIGNAL
            before != State.WAITING_DATA -> Loss.SIGNAL
            ++linksWithoutData >= MAX_TRIES -> { state = State.REFUSED; Loss.REFUSED }
            else -> Loss.NO_DATA
        }
    }

    /** O próprio GluView fechou a conexão, por um motivo que não é recusa do transmissor. */
    fun onClosedByApp() {
        state = State.DISCONNECTED
        linksWithoutData = 0
    }

    private fun authenticate(): List<V120Command> {
        if (authTries >= MAX_TRIES) { state = State.REFUSED; return emptyList() }
        authTries++
        state = State.AUTHENTICATING
        return listOf(SibionicsV120Frames.auth(mac, key))
    }

    private fun onAuthReply(ack: V120Reply.Ack): List<V120Command> = when {
        state != State.AUTHENTICATING -> emptyList()
        // Regra do Juggluco: qualquer uma das duas indica aceitação.
        ack.status == 1 || ack.aux == 3 -> if (readWhenAccepted) startReading() else { state = State.ACCEPTED; emptyList() }
        else -> authenticate()
    }

    fun startReading(): List<V120Command> {
        state = State.WAITING_DATA
        firstReply = true
        sawEarly = false
        return listOf(SibionicsV120Frames.continueSession(), SibionicsV120Frames.requestData(nextIndex))
    }

    private fun onData(records: List<EcoRecord>) {
        state = State.RECEIVING
        linksWithoutData = 0
        authTries = 0
        remaining = records.lastOrNull()?.remaining ?: 0
        val last = records.lastOrNull() ?: return
        // Salto no meio do caminho = pacote perdido: o próximo pedido recomeça dali. Só a primeira página do
        // histórico pode começar adiante do pedido, quando o transmissor não tem os registros anteriores.
        val jumps = records.first().index > nextIndex
        if (!jumps || (firstReply && remaining > 0)) nextIndex = maxOf(nextIndex, last.index + 1)
        // Um registro ao vivo pode passar na frente da resposta ao pedido: espera mais um pacote antes de concluir.
        val early = firstReply && jumps && remaining == 0 && !sawEarly
        if (early) sawEarly = true else firstReply = false
        if (!early && remaining == 0 && nextIndex <= last.index) onGap(last.index)
    }

    /** O mesmo buraco [MAX_TRIES] vezes: o registro não existe mais no transmissor, segue sem ele. */
    private fun onGap(newest: Int) {
        if (gapAt != nextIndex) { gapAt = nextIndex; gapTries = 0 }
        if (++gapTries >= MAX_TRIES) nextIndex = newest + 1 else needsRestart = true
    }

    companion object {
        const val MAX_TRIES = 3
    }
}
