package com.gluview.app.alert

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

    /** Sem leitura nova há [noSignalMin] minutos ou mais (zona "Sem sinal"). */
    fun isWithoutSignal(latestEpochMs: Long, nowMs: Long, noSignalMin: Int): Boolean =
        latestEpochMs > 0L && nowMs - latestEpochMs >= noSignalMin * 60_000L

    /** "72 mg/dL ↘ -5" ou "4,0 mmol/L ↘ -0,3": valor e variação na unidade escolhida em Ajustes. */
    fun valueText(unit: GlucoseUnit, sgvMgDl: Double, arrow: String, delta: Int): String = with(unit) {
        val value = sgvMgDl.toDisplay()
        val deltaText = if (delta == 0) "" else " " + 0.0.deltaToDisplay(delta)
        "$value ${unit.label} $arrow$deltaText".replace("  ", " ").trim()
    }
}
