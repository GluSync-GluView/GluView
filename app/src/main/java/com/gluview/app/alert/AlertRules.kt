package com.gluview.app.alert

import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.domain.model.SensorRangeMark
import com.gluview.app.util.GlucoseUnit

/**
 * Regras puras do motor de alertas (auditoria 28, A5), separadas do [AlertManager] para teste.
 */
internal object AlertRules {

    /** Janela usada para medir a velocidade de queda do alerta preditivo. */
    const val PREDICTIVE_WINDOW_MIN = 15L

    /** Depois de avisar uma hipo prevista, não avisa de novo antes disto (mesmo se a previsão oscilar). */
    const val PREDICTIVE_COOLDOWN_MIN = 30L

    /**
     * Velocidade em mg/dL por minuto pela reta dos mínimos quadrados das leituras da janela.
     * Antes usava só as duas últimas leituras: com sensor de 1 em 1 minuto, 2 mg/dL de ruído viravam
     * "caindo 2 mg/dL/min" e o alarme de hipo prevista tocava sem motivo.
     *
     * Precisa de pelo menos 3 leituras cobrindo [minSpanMin] minutos; senão devolve null (sem previsão).
     * @param points pares (instante em ms, glicemia em mg/dL), em qualquer ordem.
     */
    fun slopePerMin(points: List<Pair<Long, Double>>, minSpanMin: Long = 8): Double? {
        if (points.size < 3) return null
        val t0 = points.minOf { it.first }
        val span = points.maxOf { it.first } - t0
        if (span < minSpanMin * 60_000L) return null
        val xs = points.map { (it.first - t0) / 60_000.0 }
        val ys = points.map { it.second }
        val mx = xs.average()
        val my = ys.average()
        var num = 0.0
        var den = 0.0
        for (i in xs.indices) {
            num += (xs[i] - mx) * (ys[i] - my)
            den += (xs[i] - mx) * (xs[i] - mx)
        }
        return if (den == 0.0) null else num / den
    }

    /**
     * Minutos até [current] chegar em [target] caindo a [ratePerMin] (negativo). Null quando não está
     * caindo ou já está no alvo/abaixo dele.
     */
    fun minutesToReach(current: Double, target: Float, ratePerMin: Double?): Int? {
        if (ratePerMin == null || ratePerMin >= 0.0) return null
        if (current <= target) return null
        return ((current - target) / -ratePerMin).toInt()
    }

    /** Zonas de baixa: ganham da seta de queda e, com a opção ligada, seguem tocando sem sinal. */
    val LOW_ZONES = setOf(GlucoseZone.URGENT_LOW, GlucoseZone.LOW)

    /**
     * Sem sinal, por quanto tempo o alarme de uma baixa ainda vale (contado da última leitura). Depois
     * disto o número é velho demais para seguir re-alarmando; fica só o "sem sinal".
     */
    const val HELD_LOW_MAX_MIN = 120L

    /** Intervalo mínimo entre dois SMS de baixa (ver [smsDue]). */
    const val SMS_MIN_GAP_MIN = 15L

    /** Na mesma baixa, uma segunda ligação só depois disto: oscilar na fronteira não pode ligar a cada poucos minutos. */
    const val CALL_MIN_GAP_MIN = 30L

    /** Menos de [gapMin] minutos desde [lastMs]. Hora no futuro (relógio do celular que voltou) não conta. */
    fun isRecent(lastMs: Long, nowMs: Long, gapMin: Long): Boolean =
        lastMs > 0L && nowMs - lastMs in 0 until gapMin * 60_000L

    /**
     * Manda SMS ao entrar na baixa? Um a cada [SMS_MIN_GAP_MIN] minutos, e a piora de baixa para baixa urgente
     * passa uma vez dentro desse prazo. [lastMs]: último SMS; [lastUrgentMs]: último da baixa urgente.
     */
    fun smsDue(urgent: Boolean, lastMs: Long, lastUrgentMs: Long, nowMs: Long): Boolean =
        !isRecent(lastMs, nowMs, SMS_MIN_GAP_MIN) || urgent && !isRecent(lastUrgentMs, nowMs, SMS_MIN_GAP_MIN)

    fun isFastDrop(arrow: String): Boolean = arrow == GlucoseThresholds.FAST_DROP_ARROW

    /**
     * De quais faixas valem os tipos de alerta ligados (Ajustes › Alertas). Caindo rápido já baixo,
     * somam-se as duas: quem deixou o alarme só na "Queda rápida" continua ouvindo 62 ↓↓, e quem
     * deixou só na baixa também. Tudo desligado nas duas = silêncio.
     */
    fun bandsFor(zone: GlucoseZone, arrow: String): List<GlucoseZone> =
        if (zone in LOW_ZONES && isFastDrop(arrow)) listOf(zone, GlucoseZone.QUICK_DROP) else listOf(zone)

    /** A baixa [low] ainda pode seguir alarmando sem sinal em [nowMs]. */
    fun heldLowStillValid(low: GlucoseReading, nowMs: Long): Boolean =
        low.epochMs > 0L && nowMs - low.epochMs < HELD_LOW_MAX_MIN * 60_000L

    /** Sem leitura nova há [noSignalMin] minutos ou mais (zona "Sem sinal"). */
    fun isWithoutSignal(latestEpochMs: Long, nowMs: Long, noSignalMin: Int): Boolean =
        latestEpochMs > 0L && nowMs - latestEpochMs >= noSignalMin * 60_000L

    /** "72 mg/dL ↘ -5", "4,0 mmol/L ↘ -0,3" ou "LO ↓": valor e variação na unidade escolhida em Ajustes. */
    fun valueText(unit: GlucoseUnit, sgvMgDl: Double, arrow: String, delta: Int, mark: SensorRangeMark? = null): String = with(unit) {
        if (mark != null) return "${mark.label} $arrow".trim()
        val value = sgvMgDl.toDisplay()
        val deltaText = if (delta == 0) "" else " " + 0.0.deltaToDisplay(delta)
        "$value ${unit.label} $arrow$deltaText".replace("  ", " ").trim()
    }
}
