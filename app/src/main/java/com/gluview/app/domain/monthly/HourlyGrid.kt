package com.gluview.app.domain.monthly

import java.time.YearMonth
import java.time.ZoneId

/**
 * Glicemias por horário (1.8.3): a tabela mensal que vai para o médico. Uma linha por dia do mês
 * (sempre todos os dias, mesmo sem leitura) e uma coluna por horário de [SLOT_HOURS]. Cada célula é
 * a média das leituras de 1 h antes até 1 h depois do horário (12:00 = média de 11:00 a 13:00); sem
 * leitura nessa janela a célula fica vazia (null). A janela das 00:00 começa às 23:00 do dia
 * anterior (para o dia 1, do último dia do mês anterior).
 */
object HourlyGrid {

    val SLOT_HOURS: List<Int> = listOf(0, 3, 6, 9, 12, 15, 18, 21)
    const val HALF_WINDOW_MS: Long = 3_600_000L

    data class Sample(val timeMs: Long, val mgDl: Double)

    /** [cells] = um item por dia (índice 0 = dia 1), cada um com um valor por horário (null = sem leitura). */
    data class MonthGrid(val month: YearMonth, val cells: List<List<Double?>>) {
        val hasData: Boolean get() = cells.any { day -> day.any { it != null } }
    }

    /** Intervalo de leituras que o mês precisa, já com a 1 h de folga de cada lado: [início, fim]. */
    fun bounds(month: YearMonth, zone: ZoneId): Pair<Long, Long> {
        val start = month.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return (start - HALF_WINDOW_MS) to (end + HALF_WINDOW_MS)
    }

    fun compute(samples: List<Sample>, month: YearMonth, zone: ZoneId): MonthGrid {
        val sorted = samples.filter { it.mgDl > 0 }.sortedBy { it.timeMs }
        val times = LongArray(sorted.size) { sorted[it].timeMs }
        val cells = (1..month.lengthOfMonth()).map { day ->
            val date = month.atDay(day)
            SLOT_HOURS.map { hour ->
                val t = date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
                mean(sorted, times, t - HALF_WINDOW_MS, t + HALF_WINDOW_MS)
            }
        }
        return MonthGrid(month, cells)
    }

    /** Média das leituras com horário em [from, to] (as duas pontas entram); null se não houver. */
    private fun mean(sorted: List<Sample>, times: LongArray, from: Long, to: Long): Double? {
        var i = lowerBound(times, from)
        var sum = 0.0
        var n = 0
        while (i < times.size && times[i] <= to) { sum += sorted[i].mgDl; n++; i++ }
        return if (n == 0) null else sum / n
    }

    private fun lowerBound(a: LongArray, key: Long): Int {
        var lo = 0; var hi = a.size
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (a[mid] < key) lo = mid + 1 else hi = mid }
        return lo
    }

    /** Meses entre [from] e [to] (inclusive), em ordem. */
    fun monthsBetween(from: YearMonth, to: YearMonth): List<YearMonth> =
        generateSequence(from) { it.plusMonths(1) }.takeWhile { !it.isAfter(to) }.toList()

    /** Limite do pedido: no máximo 12 meses por relatório. */
    const val MAX_MONTHS = 12
}
