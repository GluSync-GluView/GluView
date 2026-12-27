package com.gluview.therapy

import kotlin.math.floor

/** Glicemia atual para a calculadora. [ageMin] = minutos desde a medição. */
data class CurrentGlucose(
    val mgDl: Double,
    val ageMin: Int,
    val delta15MinMgDl: Double? = null,
    /** O valor do sensor sem a calibração por ponta de dedo; null = [mgDl] não foi calibrado. */
    val sensorMgDl: Double? = null
) {
    /** Para saber da baixa vale o menor: a calibração não pode esconder a que o sensor mediu. */
    val lowestMgDl: Double get() = minOf(mgDl, sensorMgDl ?: mgDl)
}

data class BolusInput(
    val carbsG: Double,
    val glucose: CurrentGlucose?,
    val useBgCorrection: Boolean = true,
    val useIob: Boolean = true,
    /**
     * Padrão DESLIGADO, como no AAPS (`WizardIncludeCob = false`, conferido no código 4.0.0): ligado,
     * a refeição já anotada no diário e digitada de novo aqui contaria duas vezes (dose dobrada).
     */
    val useCob: Boolean = false,
    val useTrend: Boolean = false,
    /** Por que [glucose] não vale para dose: com qualquer motivo, correção e tendência ficam de fora. */
    val blocks: Set<GlucoseBlock> = emptySet(),
    /** Última ponta de dedo do diário: só para saber se a pessoa está (ou deixou de estar) baixa. */
    val fingerstick: CurrentGlucose? = null,
    /** A última leitura que vale por si, talvez do sensor de antes: também só para saber da baixa, com [blocks]. */
    val trustedSensor: CurrentGlucose? = null
)

enum class BolusWarning {
    PROFILE_INVALID, NO_GLUCOSE, LOW_GLUCOSE_NO_INSULIN,
    /** A baixa só aparece no valor do sensor sem a calibração. */
    LOW_BEFORE_CALIBRATION,
    /** Ainda acima da baixa, mas no ritmo de agora chega nela em 15 min. */
    FALLING_FAST,
    CAPPED_AT_MAX, MORE_CARBS_SUGGESTED, HIGH_IOB, ROUNDED_DOWN
}

/** Cada parcela em U; [suggestedUnits] já arredondada e limitada. */
data class BolusResult(
    val fromCarbs: Double,
    val fromCorrection: Double,
    val fromIob: Double,
    val fromCob: Double,
    val fromTrend: Double,
    val rawTotal: Double,
    val suggestedUnits: Double,
    /** Quando o total dá negativo: carboidrato que falta para não cair (g). */
    val carbsNeededG: Double,
    val iob: Double,
    val cob: Double,
    val isf: Double,
    val ic: Double,
    val target: Double,
    val warnings: Set<BolusWarning>,
    /** Por que a glicemia ficou fora da conta (vazio = entrou, ou não há glicemia nenhuma). */
    val blocks: Set<GlucoseBlock> = emptySet()
)

/**
 * Calculadora de bolus (F4.4), mesmo desenho da do AndroidAPS (BolusWizard): carbo/IC + correção
 * para fora da faixa-alvo − IOB (+ COB e tendência, opcionais). Regras do GluView, conservadoras:
 *  - glicemia ausente, com mais de 15 min ou com qualquer [GlucoseBlock] → sem correção pela glicemia;
 *  - glicemia baixa (≤ [LOW_MGDL]) → NUNCA sugere insulina, só o carboidrato que falta. Vale também com
 *    [GlucoseBlock]: o valor não serve para corrigir, mas não se ignora um possível baixo. E vale por
 *    [LOW_RECALL_MIN] min: sem medição nova, ninguém sabe se a baixa passou (veja [isLow]);
 *  - arredonda PARA BAIXO no passo da caneta; nunca passa do bolus máximo (o menor entre o da
 *    pessoa e o limite fixo do AAPS).
 * Sempre sugere: quem aplica e confere é a pessoa.
 */
object BolusCalculator {
    const val LOW_MGDL = 70.0
    const val MAX_GLUCOSE_AGE_MIN = 15
    /** Uma baixa continua impedindo a sugestão de insulina por este tempo, até uma medição melhor. */
    const val LOW_RECALL_MIN = 60

    /**
     * A última notícia é de glicemia baixa? Vale a medição mais nova entre sensor e ponta de dedo. Uma
     * ponta de dedo baixa de até [MAX_GLUCOSE_AGE_MIN] min vale mesmo com o sensor dizendo outra coisa
     * depois: o sensor atrasa em relação ao sangue.
     */
    fun isLow(sensor: CurrentGlucose?, fingerstick: CurrentGlucose?): Boolean {
        val known = listOfNotNull(sensor, fingerstick).filter { it.ageMin <= LOW_RECALL_MIN }
        val newest = known.minByOrNull { it.ageMin }
        return (newest != null && newest.lowestMgDl <= LOW_MGDL) ||
            (fingerstick != null && fingerstick.ageMin <= MAX_GLUCOSE_AGE_MIN && fingerstick.mgDl <= LOW_MGDL)
    }

    fun calculate(input: BolusInput, profile: TherapyProfile, doses: List<Dose>, carbs: List<Carbs>,
                  nowMs: Long, minuteOfDay: Int): BolusResult {
        val w = mutableSetOf<BolusWarning>()
        if (profile.problems().isNotEmpty()) {
            return BolusResult(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, setOf(BolusWarning.PROFILE_INVALID))
        }
        val isf = profile.isf.at(minuteOfDay)
        val ic = profile.ic.at(minuteOfDay)
        val tLow = profile.targetLow.at(minuteOfDay)
        val tHigh = profile.targetHigh.at(minuteOfDay)
        val iob = OnBoard.iob(doses, nowMs, profile.curve).iob
        val cob = OnBoard.cob(carbs, nowMs, profile.carbAbsorptionMin)

        val fromCarbs = input.carbsG.coerceAtLeast(0.0) / ic
        val g = input.glucose
        val blocks = if (g != null && g.ageMin > MAX_GLUCOSE_AGE_MIN) input.blocks + GlucoseBlock.OLD else input.blocks
        if (g == null) w += BolusWarning.NO_GLUCOSE
        val glucoseUsable = g != null && blocks.isEmpty() // serve para correção e tendência
        var target = (tLow + tHigh) / 2
        val fromCorrection = if (glucoseUsable && input.useBgCorrection) {
            val bg = g!!.mgDl
            when {
                bg <= tLow -> { target = tLow; (bg - tLow) / isf }
                bg >= tHigh -> { target = tHigh; (bg - tHigh) / isf }
                else -> 0.0
            }
        } else 0.0
        val fromIob = if (input.useIob) -iob else 0.0
        val fromCob = if (input.useCob) cob / ic else 0.0
        val fromTrend = if (glucoseUsable && input.useTrend) (g!!.delta15MinMgDl ?: 0.0) / isf else 0.0
        val raw = fromCarbs + fromCorrection + fromIob + fromCob + fromTrend

        // Leitura que não vale para dose acusa a baixa, mas não desmente a que o dedo ou a última boa mostrou.
        val doubtful = blocks.any { it != GlucoseBlock.OLD }
        val low = isLow(g, input.fingerstick) || (doubtful && isLow(input.trustedSensor, input.fingerstick))
        var units = if (raw > 0.0 && !low) raw else 0.0
        if (low) {
            w += BolusWarning.LOW_GLUCOSE_NO_INSULIN
            if (g != null && g.mgDl > LOW_MGDL && g.lowestMgDl <= LOW_MGDL) w += BolusWarning.LOW_BEFORE_CALIBRATION
        }
        if (glucoseUsable && !low && g!!.lowestMgDl + (g.delta15MinMgDl ?: 0.0) <= LOW_MGDL) w += BolusWarning.FALLING_FAST
        val max = profile.effectiveMaxBolus
        if (units > max) { units = max; w += BolusWarning.CAPPED_AT_MAX }
        val rounded = floor(units / profile.penStep + 1e-9) * profile.penStep
        if (rounded < units - 1e-9) w += BolusWarning.ROUNDED_DOWN
        // Carbo que falta: desconta o carbo ainda ativo mesmo com o COB fora da dose — logo depois
        // de comer e aplicar, a insulina ativa é "coberta" pela refeição e não falta nada (antes a
        // tela pedia "faltam 45 g" à toa). Isso só mexe no aviso, nunca soma insulina.
        val rawWithCob = if (input.useCob) raw else raw + cob / ic
        // Sem a glicemia na conta, "faltam X g" sairia só da insulina ativa, igual para quem está em 60 ou em 300.
        val carbsNeeded = if (rawWithCob < 0.0 && glucoseUsable && input.useBgCorrection) -rawWithCob * ic else 0.0
        if (carbsNeeded >= 1.0) w += BolusWarning.MORE_CARBS_SUGGESTED
        if (iob > profile.effectiveMaxBolus) w += BolusWarning.HIGH_IOB

        return BolusResult(fromCarbs, fromCorrection, fromIob, fromCob, fromTrend, raw,
            (rounded * 100).let { Math.round(it) / 100.0 }, carbsNeeded, iob, cob, isf, ic, target, w, blocks)
    }
}
