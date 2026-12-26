package com.gluview.app.alert

import com.gluview.app.data.local.entity.GlucoseEntity
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.domain.model.ReadingQuality
import com.gluview.app.therapy.trendPoint
import com.gluview.therapy.Calibration

/**
 * Queda rápida pelas leituras gravadas, igual para todos os sensores: a glicemia dos últimos 15 minutos caindo a
 * 3 mg/dL por minuto ou mais. A seta não serve de base: a do Sibionics não passa de "caindo", a do SmartGuide e a do
 * Smart 2.0 têm cortes próprios, e o aviso só tocava com a seta dupla.
 */
object FastDrop {
    /** Janela da conta, com folga para o minuto que atrasa. */
    private const val WINDOW_MS = 15 * 60_000L + 30_000L

    /** Buraco maior que isso separa: com 2 horas sem sinal no meio, a diferença não é velocidade. */
    private const val MAX_GAP_MS = 7 * 60_000L

    /** Menos que isso de leituras seguidas ainda é ruído. */
    private const val MIN_SPAN_MIN = 9L

    /** 3 mg/dL por minuto, com folga para o arredondamento da leitura. */
    private const val FAST = -2.85

    /** Já em queda rápida, só sai dela abaixo disto: perto do corte o alarme ligaria e desligaria. */
    private const val STILL_FAST = -2.5

    /** A glicemia que já parou de cair não está em queda rápida, mesmo com a janela ainda inclinada. */
    private const val FALLING_NOW = -1.5
    private const val NOW_WINDOW_MS = 5 * 60_000L + 30_000L

    /** Quanto do histórico [isFast] precisa: a janela, mais a distância até a última que vale. */
    const val LOOKBACK_MS = WINDOW_MS + MAX_GAP_MS

    /** [rows]: leituras já gravadas em volta de [newest], a que acabou de chegar. */
    fun isFast(rows: List<GlucoseEntity>, newest: GlucoseEntity): Boolean {
        if (!newest.measures()) return false
        // Mesmo endereço em outro período é outro sensor: no GS2 o transmissor passa de um para o outro.
        val same = (rows.filter { it.dateMs < newest.dateMs } + newest).sortedBy { it.dateMs }
            .filter { it.measures() && it.sensorMac == newest.sensorMac && it.sensorSession == newest.sensorSession }
        // O Sibionics repete o valor por 5 minutos (provisória) e aí anda de uma vez: a conta usa só os valores novos.
        val points = same.filter { it.confirmed != false }
        val end = points.lastOrNull() ?: return false
        if (newest.dateMs - end.dateMs > MAX_GAP_MS) return false

        var start = points.lastIndex
        while (start > 0 && points[start].dateMs - points[start - 1].dateMs <= MAX_GAP_MS &&
            end.dateMs - points[start - 1].dateMs <= WINDOW_MS) start--
        val series = Calibration.trendSeries(points.subList(start, points.size).map { it.trendPoint() })
        val rate = AlertRules.slopePerMin(series, MIN_SPAN_MIN) ?: return false

        val last = series.last()
        val before = series.first { last.first - it.first <= NOW_WINDOW_MS }
        if (before.first == last.first || (last.second - before.second) * 60_000.0 / (last.first - before.first) > FALLING_NOW) return false

        val already = same.dropLast(1).lastOrNull()
            ?.let { it.arrow == GlucoseThresholds.FAST_DROP_ARROW && newest.dateMs - it.dateMs <= MAX_GAP_MS } == true
        return rate <= if (already) STILL_FAST else FAST
    }

    /** Um número medido, e não "LO"/"HI", aviso de leitura velha ou valor que o próprio sensor não garante. */
    private fun GlucoseEntity.measures() = rangeMark == null && !isStale && sgvMgDl > 0 && ReadingQuality.of(quality).canBeCurrent
}
