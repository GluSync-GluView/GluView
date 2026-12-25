package com.gluview.app.data.sibionics

/** O que a tela diz sobre a glicemia do Eco. */
enum class EcoGlucoseState {
    /** Ainda não há registro para calcular. */
    WAITING,
    /** Primeira hora do sensor, ou o histórico ainda chegando. */
    PREPARING,
    READING,
    /** Transmissor fora do sensor, ou sensor com defeito. */
    BAD_SIGNAL,
    /** Faltam registros do começo, ou mais de meia hora no meio: o cálculo erraria por vários mmol/L. */
    NO_HISTORY,
    /** O sensor foi trocado sem ler o código dele aqui: sem a sensibilidade de fábrica não há cálculo. */
    NO_CODE,
    /** A etiqueta deste sensor não traz a sensibilidade: ler o código de novo não resolve. */
    NO_SENSITIVITY,
    /** Erro repetido no cálculo; tenta de novo sozinho em alguns minutos. */
    FAILED
}

/**
 * Mantém a glicemia em dia com o que está gravado. A cada chamada de [advance], calcula o que falta; ao abrir o app,
 * refaz a conta desde o primeiro minuto (o resultado só depende dos registros, então não há estado para guardar).
 *
 * Uma chamada por vez.
 */
internal class EcoGlucoseTracker(
    private val store: EcoRecordStore,
    /** Glicemias novas, em ordem. */
    private val emit: suspend (EcoStoredSession, List<EcoGlucose>) -> Unit,
    private val logger: EcoLogger = EcoLogger { _, _ -> }
) {
    private var sessionId = 0L
    private var code = ""
    private var engine: EcoGlucoseEngine? = null
    private var fed = 0
    private var missing = 0

    var state = EcoGlucoseState.WAITING
        private set

    /** Usa só o que vem antes de [EcoStoredSession.nextIndex]: dali em diante ainda pode chegar um registro atrasado. */
    suspend fun advance(session: EcoStoredSession) {
        if (session.id != sessionId || session.sensorCode != code) restart(session)
        if (state == EcoGlucoseState.NO_HISTORY) return
        val engine = engine ?: return
        while (fed < session.nextIndex - 1) {
            val page = store.records(session.id, fed + 1, session.nextIndex - 1, PAGE)
            if (page.isEmpty()) return
            val ready = ArrayList<EcoGlucose>()
            for (record in page) {
                missing += record.index - fed - 1
                // Transmissor solto conta como minuto perdido: dar esse sinal ao cálculo faz a glicemia errar até
                // 10 mmol/L depois de encaixar de novo; pular o minuto, cerca de 1.
                val detached = record.currentRaw < EcoGlucoseEngine.DETACHED_BELOW
                if (detached) missing++
                if (missing > MAX_MISSING || fed == 0 && record.index > FIRST_BY) {
                    logger.usage("Histórico incompleto: sem glicemia para este sensor", mapOf("registro" to record.index, "faltam" to missing))
                    if (ready.isNotEmpty()) emit(session, ready)
                    state = EcoGlucoseState.NO_HISTORY
                    return
                }
                fed = record.index
                if (!detached) engine.add(record)?.let { ready += it }
            }
            val last = page.last()
            state = when {
                last.index < SibionicsSensorStatus.WARMUP_MINUTES -> EcoGlucoseState.PREPARING
                last.currentRaw < EcoGlucoseEngine.DETACHED_BELOW || engine.isSensorFaulty -> EcoGlucoseState.BAD_SIGNAL
                else -> EcoGlucoseState.READING
            }
            if (ready.isNotEmpty()) emit(session, ready)
        }
    }

    private fun restart(session: EcoStoredSession) {
        sessionId = session.id
        code = session.sensorCode
        fed = 0
        missing = 0
        val sensitivity = EcoSensorCode.sensitivity(code)
        engine = sensitivity?.let(::EcoGlucoseEngine)
        state = when {
            sensitivity != null -> EcoGlucoseState.WAITING
            code.isEmpty() -> EcoGlucoseState.NO_CODE
            else -> EcoGlucoseState.NO_SENSITIVITY
        }
        logger.usage("Cálculo da glicemia iniciado", mapOf("codigo" to code, "sensibilidade" to (sensitivity ?: "sem código")))
    }

    companion object {
        /** O transmissor guarda desde o minuto 1; perder os primeiros muda a conta do sensor inteiro. */
        const val FIRST_BY = 5
        /**
         * Minutos que podem faltar no total. Medido em 24/12/2026 com três sensores simulados: até 30 minutos seguidos,
         * o erro máximo foi 1,4 mmol/L (raro; o comum é 0 ou 0,1); com 400, chegou a 7.
         */
        const val MAX_MISSING = 30
        const val PAGE = 1000
    }
}
