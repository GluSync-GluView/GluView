package com.gluview.app.data.sibionics

import kotlin.math.abs

/**
 * Descobre quando o sensor começou, para dar a cada leitura a hora certa.
 *
 * O sensor não manda hora: manda o índice (minutos desde o início). Ligar um sensor já em uso é
 * normal, e aí ele despeja o histórico do minuto 1 em diante. Tomar o primeiro pacote por "agora"
 * datava um sensor de 5 dias até 5 dias no futuro. Três fatos resolvem:
 *  - o índice que chegou já foi medido: o início é no máximo `chegada − índice` (teto rígido);
 *  - o Sibionics China diz quantos minutos ainda faltam (`remaining`): o teto já sai exato;
 *  - quem não diz só é confiável ao vivo, quando o índice anda no ritmo do relógio (1 por minuto).
 */
class SibionicsClock(startMs: Long = 0L) {
    /** Início do sensor (epoch ms). 0 = ainda não dá para saber. */
    var startMs: Long = startMs
        private set

    private var earliestMs = 0L
    private var firstAtMs = 0L
    private var lastIndex = -1
    private var lastAtMs = 0L

    /** Início informado pelo próprio protocolo (GS3). */
    fun set(startMs: Long) { this.startMs = startMs }

    /** Chegou um pacote cujo índice mais novo é [index]; [remaining] = quantos minutos o sensor ainda tem para mandar. */
    fun observe(index: Int, remaining: Int?, atMs: Long) {
        val behind = remaining?.takeIf { it in 0..MAX_BEHIND_MIN }
        val implied = atMs - (index + (behind ?: 0)) * MINUTE_MS
        val live = lastIndex in 0 until index && abs(atMs - lastAtMs - (index - lastIndex) * MINUTE_MS) <= PACE_TOLERANCE_MS
        lastIndex = index
        lastAtMs = atMs
        if (firstAtMs == 0L) firstAtMs = atMs
        earliestMs = if (earliestMs == 0L) implied else minOf(earliestMs, implied)

        if (startMs <= 0L) {
            if (behind != null || live || atMs - firstAtMs >= MAX_WAIT_MS) startMs = earliestMs
        } else if (implied < startMs) {
            startMs = implied
        } else if (live && implied - startMs > LATE_TOLERANCE_MS) {
            // Ao vivo e mesmo assim datada no passado: o relógio do celular estava atrasado quando o início foi fixado.
            startMs = implied
        }
    }

    companion object {
        const val MINUTE_MS = 60_000L
        /** Folga para dizer que o índice anda junto com o relógio. */
        private const val PACE_TOLERANCE_MS = 20_000L
        /** Atraso de entrega aceito antes de mover o início para a frente. */
        private const val LATE_TOLERANCE_MS = 3 * MINUTE_MS
        /** Sem confirmação nesse prazo, vale a melhor estimativa; se melhorar, as datas são reacertadas. */
        private const val MAX_WAIT_MS = 10 * MINUTE_MS
        /** 30 dias: acima disso o campo não é uma contagem de minutos. */
        private const val MAX_BEHIND_MIN = 30 * 24 * 60
    }
}
