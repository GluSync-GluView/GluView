package com.gluview.app.domain.model

/**
 * Os 4 limites de Ajustes > Alertas, e a ÚNICA regra que transforma glicemia em zona no app
 * (L2, decisão do mantenedor em 18/10/2026): card, ponto do gráfico, widget, notificação E alarme
 * local usam estes valores. Mesma regra do AlertEngine.ClassifyZone do GluSync (Pushover/IFTTT/
 * seguidores): o valor do limite conta como FORA — 70 com "Baixo" em 70 é baixa, 180 com "Alto"
 * em 180 é alta. Antes o alarme local e o card usavam 55/70/180/250 fixos e o ponto usava os
 * limites do usuário com a regra oposta (70 saía verde com o card dizendo "baixa").
 *
 * Diferença de propósito em relação ao GluSync (auditoria 24/12/2026): aqui a baixa vem ANTES da
 * seta "↓↓". Com a seta na frente, 45 ↓↓ virava "Queda rápida" e perdia o alarme, a ligação e o SMS
 * da baixa urgente. "Queda rápida" fica para quem ainda não está baixo; caindo rápido já baixo, o
 * alerta soma os tipos ligados nas duas faixas (ver AlertRules.bandsFor).
 */
data class GlucoseThresholds(
    val urgentLow: Float = 55f,
    val low: Float = 70f,
    val high: Float = 180f,
    val urgentHigh: Float = 250f
) {
    /**
     * Zona da leitura: a baixa ganha da seta, a seta ganha da alta (vale com urgentLow < low < high < urgentHigh).
     * Com calibração por ponta de dedo, a baixa vale pelo menor entre o valor calibrado e [uncalibratedMgDl], o do
     * sensor: uma calibração errada não pode esconder uma hipoglicemia.
     */
    fun classify(sgvMgDl: Double, arrow: String = "", stale: Boolean = false, uncalibratedMgDl: Double? = null): GlucoseZone = when {
        stale -> GlucoseZone.STALE
        minOf(sgvMgDl, uncalibratedMgDl ?: sgvMgDl) <= urgentLow -> GlucoseZone.URGENT_LOW
        minOf(sgvMgDl, uncalibratedMgDl ?: sgvMgDl) <= low -> GlucoseZone.LOW
        arrow == FAST_DROP_ARROW -> GlucoseZone.QUICK_DROP
        sgvMgDl >= urgentHigh -> GlucoseZone.URGENT_HIGH
        sgvMgDl >= high -> GlucoseZone.HIGH
        else -> GlucoseZone.NORMAL
    }

    /** O mesmo, no texto gravado em `GlucoseEntity.status` (urgent_low/low/normal/high/urgent_high). */
    fun status(sgvMgDl: Double): String = when {
        sgvMgDl <= urgentLow -> "urgent_low"
        sgvMgDl <= low -> "low"
        sgvMgDl >= urgentHigh -> "urgent_high"
        sgvMgDl >= high -> "high"
        else -> "normal"
    }

    companion object {
        /** Seta de queda rápida (`DoubleDown`). */
        const val FAST_DROP_ARROW = "↓↓"
        val DEFAULT = GlucoseThresholds()
    }
}
