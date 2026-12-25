package com.gluview.app.data.sibionics

import java.util.BitSet
import kotlin.math.abs

/**
 * Decide o que fazer com os registros de um pacote íntegro. Não corta por idade nem por aquecimento: o
 * algoritmo precisa de todos, e o fim do prazo é só aviso.
 */
internal class EcoReadingValidator(
    /** Início da sessão já conhecido (segundos Unix); null = primeira leitura deste sensor. */
    startSecs: Long? = null,
    storedIndexes: Iterable<Int> = emptyList()
) {
    sealed interface Verdict {
        /** Registros novos, em ordem. Vazio = todos já estavam gravados. */
        data class Accepted(val records: List<EcoRecord>) : Verdict
        /** O início mudou mais de 10 minutos: é outro sensor no mesmo transmissor. Nunca misturar os dois. */
        data class OtherSession(val startSecs: Long) : Verdict
        /** Hora impossível: transmissor sem relógio acertado, ou celular com a data errada. */
        data class WrongClock(val timeSecs: Long) : Verdict
    }

    /** Fixado pelo primeiro pacote aceito; pequenas diferenças do relógio não o movem. */
    var startSecs: Long? = startSecs
        private set

    private val stored = BitSet().apply { storedIndexes.forEach { set(it) } }

    fun check(records: List<EcoRecord>, nowSecs: Long): Verdict {
        val valid = records.filter { it.index > 0 }.sortedBy { it.index }
        val last = valid.lastOrNull() ?: return Verdict.Accepted(emptyList())
        val implied = last.timeSecs - last.index * 60L
        if (last.timeSecs > nowSecs + TOLERANCE_SECS || implied < OLDEST_START_SECS) return Verdict.WrongClock(last.timeSecs)
        val start = startSecs ?: implied.also { startSecs = it }
        if (abs(implied - start) > TOLERANCE_SECS) return Verdict.OtherSession(implied)
        return Verdict.Accepted(valid.filter { !stored[it.index] })
    }

    /** Chamar só depois de gravar: se a gravação falhar, o registro continua valendo como novo. */
    fun markStored(records: List<EcoRecord>) = records.forEach { stored.set(it.index) }

    companion object {
        /** Folga entre inícios da mesma sessão. */
        const val TOLERANCE_SECS = 10 * 60L
        /** 01/01/2020: antes disso, o relógio do transmissor nunca foi acertado. */
        private const val OLDEST_START_SECS = 1_577_836_800L
    }
}
