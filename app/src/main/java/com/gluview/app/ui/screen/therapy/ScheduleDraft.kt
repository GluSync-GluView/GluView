package com.gluview.app.ui.screen.therapy

import com.gluview.therapy.Block
import com.gluview.therapy.Schedule
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * Um valor por horário (sensibilidade, relação carbo, alvo) enquanto é editado.
 *
 * Estes números mudam a dose sugerida. Por isso o texto é da pessoa: o app nunca o reescreve
 * enquanto ela digita ("2" virava "2.0" e o ",5" se perdia), e o que está escrito é exatamente o que
 * será guardado. Texto incompleto ou ambíguo não vale nada: [schedule] fica null e não dá para salvar.
 */
data class ScheduleDraft(val rows: List<Row>) {

    /** [value] em mg/dL (ou gramas); só muda quando o texto muda — abrir em mmol/L e salvar não arredonda. */
    data class Row(val timeText: String, val startMin: Int?, val valueText: String, val value: Double?)

    /** O que vai ser guardado, ou null se algum campo não estiver certo ou dois horários forem iguais. */
    val schedule: Schedule? = if (rows.any { it.startMin == null || it.value == null }) null
        else runCatching { Schedule(rows.map { Block(it.startMin!!, it.value!!) }.sortedBy { it.startMin }) }.getOrNull()

    fun isTimeWrong(i: Int): Boolean = rows[i].startMin == null || rows.withIndex().any { (j, r) -> j != i && r.startMin == rows[i].startMin }
    fun isValueWrong(i: Int): Boolean = rows[i].value == null

    fun withValue(i: Int, text: String, factor: Double) = replace(i, rows[i].copy(valueText = text, value = parseValue(text)?.let { it * factor }))

    /** O primeiro horário é sempre 00:00. */
    fun withTime(i: Int, text: String) = if (i == 0) this else replace(i, rows[i].copy(timeText = text, startMin = parseTime(text)))

    fun without(i: Int) = if (i == 0) this else ScheduleDraft(rows.filterIndexed { j, _ -> j != i })

    /** Mais um horário, 3 h depois do último, repetindo o valor do último. */
    fun plusTime(): ScheduleDraft {
        val last = rows.filter { it.startMin != null }.maxBy { it.startMin!! }
        val next = (last.startMin!! + 180).coerceAtMost(LAST_NEW_TIME_MIN)
        return if (next <= last.startMin) this else ScheduleDraft(rows + last.copy(timeText = timeText(next), startMin = next))
    }

    private fun replace(i: Int, row: Row) = ScheduleDraft(rows.mapIndexed { j, r -> if (j == i) row else r })

    companion object {
        private const val LAST_NEW_TIME_MIN = 23 * 60
        // [0-9] e não \d: no Android o \d aceita dígitos de outros alfabetos.
        private val NUMBER = Regex("^[0-9]{1,4}([.,][0-9]{1,2})?$")
        private val TIME = Regex("^([0-9]{1,2}):([0-9]{2})$")

        /** Perfil novo: nada escrito. Um exemplo já preenchido seria salvo como se fosse do médico. */
        val BLANK = ScheduleDraft(listOf(Row(timeText(0), 0, "", null)))

        /** [factor] = quantos mg/dL vale 1 na unidade mostrada (18 em mmol/L, 1 nos outros casos). */
        fun of(schedule: Schedule, factor: Double, locale: Locale) =
            ScheduleDraft(schedule.blocks.map { Row(timeText(it.startMin), it.startMin, valueText(it.value / factor, locale), it.value) })

        /**
         * Vírgula ou ponto, até 2 casas. O resto é recusado em vez de adivinhado: "1.000" pode ser mil ou
         * um, "2," ainda não acabou, e "1e3"/"5d"/"NaN" o Kotlin aceitaria como número.
         */
        fun parseValue(text: String): Double? = text.trim().takeIf { NUMBER.matches(it) }?.replace(',', '.')?.toDouble()

        /** Até 2 casas, sem zeros sobrando, com o separador do idioma: 2,5 · 45 · 5,56. */
        fun valueText(v: Double, locale: Locale): String =
            BigDecimal(v).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
                .replace('.', DecimalFormatSymbols.getInstance(locale).decimalSeparator)

        fun timeText(min: Int): String = String.format(Locale.US, "%02d:%02d", min / 60, min % 60)

        fun parseTime(text: String): Int? {
            val (h, m) = TIME.find(text.trim())?.destructured ?: return null
            return if (h.toInt() in 0..23 && m.toInt() in 0..59) h.toInt() * 60 + m.toInt() else null
        }
    }
}
