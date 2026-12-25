package com.gluview.app.data.sibionics

/** O que a pessoa autorizou ao tocar em iniciar o sensor. Guardado nas preferências até o primeiro registro chegar. */
data class EcoStartRequest(
    /** Quando ela mandou iniciar, em segundos Unix. Um sensor que começou dali em diante é o novo. */
    val askedSecs: Long,
    /** Último toque dela confirmando: o pedido vence [EcoStartFlow.VALID_SECS] depois. */
    val confirmedSecs: Long = askedSecs,
    /**
     * Início do sensor antigo que ela aceitou encerrar; [UNKNOWN_START] = o transmissor não disse quando ele começou.
     * Null = não autorizou encerrar nada. Amarrado ao início para nunca encerrar um sensor diferente do que ela viu.
     */
    val endSessionStart: Long? = null,
    /** Nesta tentativa, o comando de encerrar o antigo já foi enviado. */
    val endedOld: Boolean = false
) {
    /** Um início já foi pedido antes e não se sabe se valeu (com autorização para encerrar, sabe-se que não). */
    val isRetry: Boolean get() = confirmedSecs != askedSecs && endSessionStart == null

    companion object { const val UNKNOWN_START = 0L }
}

/**
 * Inicia um sensor novo pelo GluView, sem Android: entra a resposta do transmissor, sai o próximo passo.
 *
 * A ordem é a que o SibionicsKit confirmou em um transmissor real (15/12/2026): `0x07` com a hora inicia, e responde
 * "ocupado" se ainda há um sensor; `0x10` encerra o antigo, e só vale depois que a conexão cai. Aqui o `0x07` vem
 * primeiro, porque com o transmissor ocupado ele é recusado e não muda nada.
 *
 * Encerrar não tem volta. Por isso a autorização serve uma vez só, para o sensor que a pessoa viu, e o pedido inteiro
 * vence: um transmissor que reaparece horas depois não pode perder o sensor sem ninguém olhando.
 */
internal class EcoStartFlow(private val request: EcoStartRequest) {
    sealed interface Step {
        data class Send(val commands: List<V120Command>) : Step
        data object Wait : Step
        /** O sensor novo está valendo: ler do primeiro registro. [alreadyRunning] = já tinha começado, e só foi reconhecido agora. */
        data class Started(val startSecs: Long, val alreadyRunning: Boolean) : Step
        /** Fechar a conexão e tentar de novo. */
        data object Reconnect : Step
        /** Há outro sensor em uso, e a pessoa ainda não autorizou encerrá-lo. */
        data class Busy(val startSecs: Long) : Step
        data object Refused : Step
        /** O pedido venceu sem o sensor novo começar. */
        data object Expired : Step
        /** Aceita a conexão e nunca manda registro: é assim que uma chave errada aparece. */
        data object NoData : Step
    }
    enum class Stage { IDLE, STARTING, LOOKING, ENDING }

    var stage = Stage.IDLE
        private set
    /** O sensor antigo já recebeu o comando de encerrar. */
    var endedOld = request.endedOld
        private set
    /** O comando de iniciar saiu e ainda não se sabe se valeu: desistir agora exige conferir. */
    var maybeStarted = request.isRetry
        private set
    private var endAllowed = request.endSessionStart
    private var acceptedSecs = 0L
    private var failures = 0
    private var silentLinks = 0

    /** O transmissor aceitou a apresentação. */
    fun onAccepted(nowSecs: Long): Step {
        acceptedSecs = nowSecs
        if (!isValid(nowSecs)) return look()
        stage = Stage.STARTING
        maybeStarted = true
        return Step.Send(listOf(SibionicsV120Frames.activate(nowSecs)))
    }

    /** Relógio do celular que voltou também vence: a hora do pedido não diz mais qual sensor é o novo. */
    private fun isValid(nowSecs: Long) = nowSecs - request.confirmedSecs in -CLOCK_SLACK_SECS..VALID_SECS

    fun onReply(reply: V120Reply, nowSecs: Long): Step = when {
        reply is V120Reply.Ack && reply.command == SibionicsV120Frames.CMD_ACTIVATE -> when {
            // Vale também em LOOKING: o "quero encerrar" do transmissor pode chegar antes desta resposta.
            reply.status == 1 && (stage == Stage.STARTING || stage == Stage.LOOKING) -> started(acceptedSecs)
            stage != Stage.STARTING -> Step.Wait
            reply.aux == BUSY -> look()
            else -> { maybeStarted = false; failed() }
        }
        // Ele mesmo diz que há um sensor antigo a encerrar.
        stage == Stage.STARTING && reply == V120Reply.WantsReset -> look()
        stage == Stage.LOOKING && reply is V120Reply.Data && reply.records.isNotEmpty() ->
            reply.records.last().let { decide(it.timeSecs - it.index * 60L, nowSecs) }
        // Qualquer resposta serve: "não há sensor" também quer dizer que já dá para iniciar.
        stage == Stage.ENDING && reply is V120Reply.Ack && reply.command == SibionicsV120Frames.CMD_END -> reconnect()
        else -> Step.Wait
    }

    /** Passou o prazo sem a resposta esperada. */
    fun onSilence(nowSecs: Long): Step = when (stage) {
        Stage.LOOKING -> decide(EcoStartRequest.UNKNOWN_START, nowSecs)
        Stage.ENDING -> reconnect()
        else -> failed()
    }

    /** A conexão caiu. Null = seguir a agenda normal de reconexão. */
    fun onLost(): Step? {
        val was = stage
        stage = Stage.IDLE
        return when {
            // O transmissor pode cair assim que aceita encerrar: volta logo para iniciar o novo.
            was == Stage.ENDING -> Step.Reconnect
            was == Stage.LOOKING && ++silentLinks >= MAX_FAILURES -> Step.NoData
            else -> null
        }
    }

    /** Ocupado com qual sensor? Pode ser o novo, já iniciado, se a resposta se perdeu ou o app fechou no meio. */
    private fun look(): Step {
        stage = Stage.LOOKING
        return Step.Send(listOf(SibionicsV120Frames.continueSession(), SibionicsV120Frames.requestData(1)))
    }

    private fun decide(startSecs: Long, nowSecs: Long): Step {
        if (startSecs in request.askedSecs - SAME_START_SECS..nowSecs + SAME_START_SECS) return started(startSecs, alreadyRunning = true)
        maybeStarted = false
        // Conferido de novo aqui: com o celular dormindo, a resposta pode ser tratada muito depois da conexão.
        if (!isValid(nowSecs)) return Step.Expired
        if (mayEnd(startSecs)) {
            endAllowed = null
            endedOld = true
            stage = Stage.ENDING
            return Step.Send(listOf(SibionicsV120Frames.endSession()))
        }
        endedOld = false // se algum dia o comando saiu, não valeu: há um sensor em uso
        return Step.Busy(startSecs)
    }

    private fun mayEnd(startSecs: Long): Boolean {
        val allowed = endAllowed ?: return false
        return if (allowed == EcoStartRequest.UNKNOWN_START || startSecs == EcoStartRequest.UNKNOWN_START) allowed == startSecs
        else kotlin.math.abs(allowed - startSecs) <= EcoReadingValidator.TOLERANCE_SECS
    }

    private fun started(startSecs: Long, alreadyRunning: Boolean = false): Step { stage = Stage.IDLE; return Step.Started(startSecs, alreadyRunning) }
    private fun reconnect(): Step { stage = Stage.IDLE; return Step.Reconnect }
    private fun failed(): Step = if (++failures >= MAX_FAILURES) Step.Refused else reconnect()

    companion object {
        /** Quanto vale um toque da pessoa. */
        const val VALID_SECS = 15 * 60L
        /** `00 04` na resposta do 0x07. */
        private const val BUSY = 4
        private const val MAX_FAILURES = 3
        private const val CLOCK_SLACK_SECS = 60L
        private const val SAME_START_SECS = 180L
    }
}
