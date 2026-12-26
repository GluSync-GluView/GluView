package com.gluview.app.therapy

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.diary.DiaryRepository
import com.gluview.app.data.diary.DiaryType
import com.gluview.app.data.diary.InsulinKind
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.data.local.entity.unreliable
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.sensor.SensorWarmupState
import com.gluview.app.data.sibionics.EcoGlucoseEngine
import com.gluview.app.data.source.DataSourceType
import com.gluview.therapy.BolusCalculator
import com.gluview.therapy.Calibration
import com.gluview.therapy.Carbs
import com.gluview.therapy.CurrentGlucose
import com.gluview.therapy.Dose
import com.gluview.therapy.OnBoard
import com.gluview.therapy.TherapyProfile
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/** Tudo que a calculadora e a previsão precisam, num instante. */
data class TherapySnapshot(
    val nowMs: Long,
    val minuteOfDay: Int,
    val doses: List<Dose>,
    val carbs: List<Carbs>,
    val glucose: CurrentGlucose?,
    /** Variação nos últimos 5 min (mg/dL), para a previsão. */
    val delta5: Double?,
    val iob: Double?,
    val cob: Double?,
    /** Sensor em aquecimento. Sem valor padrão de propósito: esquecido, a correção voltaria calada. */
    val sensorWarmup: Boolean,
    /** Glicemia de um sensor ainda em teste no GluView. Também sem valor padrão. */
    val sensorUnproven: Boolean,
    /** Última ponta de dedo do diário, na janela em que uma baixa ainda conta. */
    val fingerstick: CurrentGlucose? = null,
    /** Com a glicemia em teste: a última leitura do sensor de antes, na mesma janela. */
    val trustedSensor: CurrentGlucose? = null,
    /**
     * O AndroidAPS deu sinal, ou há insulina dele no diário, na janela da insulina ativa. O GluView só recebe
     * parte do que a bomba aplica (os SMB não entram no diário), então a conta não serve — nem depois de
     * desligar a integração.
     */
    val aapsInsulin: Boolean = false
)

/**
 * Plano 21, F4 — liga o :therapy-core ao diário e à glicemia. Insulina MISTA entra inteira como
 * rápida no IOB (superestima o IOB, então a calculadora sugere MENOS — o lado seguro). Basal de
 * caneta não entra no IOB rápido.
 */
@Singleton
class TherapyRepository @Inject constructor(
    private val preferences: AppPreferences,
    private val diary: DiaryRepository,
    private val glucose: GlucoseRepository,
    private val warmup: SensorWarmupState
) {
    suspend fun snapshot(nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): TherapySnapshot {
        // Insulina com hora futura foi anotada com o relógio adiantado: conta inteira, senão a dose sairia maior.
        val events = diary.getBetween(nowMs - WINDOW_MS, nowMs + WINDOW_MS).filter { !it.deleted }
        val doses = events.toDoses()
        val carbs = events.filter { it.type == DiaryType.MEAL.key && it.value > 0.0 && it.occurredAt <= nowMs + 5 * 60_000L }
            .map { Carbs(it.occurredAt, it.value) }
        val all = glucose.getRecentReadings(nowMs - GLUCOSE_WINDOW_MS).filter { !it.isStale && !it.unreliable && it.dateMs <= nowMs + 60_000L }
            .sortedBy { it.dateMs }
        val last = all.lastOrNull()
        val unproven = EcoGlucoseEngine.isEcoSensor(last?.sensorMac)
        // A variação só compara leituras do mesmo tipo: a do Eco, em teste, não vira tendência do sensor novo.
        val recent = all.filter { EcoGlucoseEngine.isEcoSensor(it.sensorMac) == unproven }
        val current = last?.let {
            val age = ((nowMs - it.dateMs) / 60_000L).toInt().coerceAtLeast(0)
            CurrentGlucose(it.sgvMgDl, age, deltaOver(recent, 15))
        }
        val finger = events.filter { it.type == DiaryType.FINGERSTICK.key && it.value > 0.0 && it.occurredAt <= nowMs + 60_000L }
            .maxByOrNull { it.occurredAt }
            ?.let { CurrentGlucose(it.value, ((nowMs - it.occurredAt) / 60_000L).toInt().coerceAtLeast(0)) }
        // Trocou para o sensor em teste logo depois de uma baixa: quem a viu foi o de antes, e ela continua valendo.
        val trusted = all.lastOrNull { unproven && !EcoGlucoseEngine.isEcoSensor(it.sensorMac) }
            ?.let { CurrentGlucose(it.sgvMgDl, ((nowMs - it.dateMs) / 60_000L).toInt().coerceAtLeast(0)) }
        val profile = preferences.therapyProfile.first()
        val minute = Instant.ofEpochMilli(nowMs).atZone(zone).let { it.hour * 60 + it.minute }
        val usable = profile?.takeIf { it.problems().isEmpty() }
        return TherapySnapshot(nowMs, minute, doses, carbs, current, deltaOver(recent, 5),
            usable?.let { OnBoard.iob(doses, nowMs, it.curve).iob },
            usable?.let { OnBoard.cob(carbs, nowMs, it.carbAbsorptionMin) },
            sensorWarmup = warmup.isWarmingUp(nowMs),
            sensorUnproven = unproven || !preferences.isFollowerOnly.first() &&
                !DataSourceType.fromId(preferences.dataSource.first()).isTrustedForDosing,
            fingerstick = finger,
            trustedSensor = trusted,
            aapsInsulin = nowMs - preferences.aapsLastHeardMs.first() in -WINDOW_MS until WINDOW_MS ||
                events.any { it.source == EventLogEntity.SOURCE_AAPS && it.type == DiaryType.INSULIN.key && it.value > 0.0 })
    }

    private fun List<EventLogEntity>.toDoses() = filter {
        it.type == DiaryType.INSULIN.key && it.value > 0.0 && InsulinKind.of(it.subtype) != InsulinKind.BASAL
    }.map { Dose(it.occurredAt, it.value) }

    /** Variação da glicemia nos últimos [minutes], ou null sem leitura por perto daquele tempo. */
    private fun deltaOver(sorted: List<com.gluview.app.data.local.entity.GlucoseEntity>, minutes: Int): Double? {
        val last = sorted.lastOrNull() ?: return null
        val target = last.dateMs - minutes * 60_000L
        val before = sorted.minByOrNull { kotlin.math.abs(it.dateMs - target) } ?: return null
        if (kotlin.math.abs(before.dateMs - target) > 3 * 60_000L || before.dateMs >= last.dateMs) return null
        val series = Calibration.trendSeries(sorted.filter { it.dateMs in before.dateMs..last.dateMs }.map { it.trendPoint() })
        return (series.last().second - series.first().second) * minutes * 60_000.0 / (last.dateMs - before.dateMs)
    }

    /** Registra o que a pessoa confirmou: carbo (refeição) e/ou insulina rápida. */
    suspend fun record(profile: TherapyProfile, carbsG: Double, units: Double, atMs: Long = System.currentTimeMillis()) {
        if (carbsG > 0.0) diary.save(EventLogEntity(occurredAt = atMs, type = DiaryType.MEAL.key, value = carbsG,
            unit = "g", notes = NOTE))
        if (units > 0.0) diary.save(EventLogEntity(occurredAt = atMs, type = DiaryType.INSULIN.key, value = units,
            subtype = InsulinKind.RAPID.key, itemName = profile.insulin.label, unit = "U", notes = NOTE))
    }

    companion object {
        /** DIA máximo (10 h) + absorção máxima (8 h) com folga. */
        const val WINDOW_MS = 12 * 3_600_000L
        /** Até onde uma baixa ainda conta, com folga para a variação dos 15 min anteriores. */
        private const val GLUCOSE_WINDOW_MS = (BolusCalculator.LOW_RECALL_MIN + 25) * 60_000L
        const val NOTE = "Calculadora de bolus"
    }
}
