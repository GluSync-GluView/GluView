package com.gluview.app.therapy

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.entity.GlucoseEntity
import com.gluview.app.data.sensor.SensorWarmupState
import com.gluview.app.data.sibionics.EcoGlucoseEngine
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.ReadingQuality
import com.gluview.app.domain.model.SensorRangeMark
import com.gluview.therapy.BolusCalculator
import com.gluview.therapy.GlucoseBlock
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** O que a regra precisa saber além da própria leitura. Sem valor padrão: esquecido, um bloqueio sumiria calado. */
data class DoseContext(
    val nowMs: Long,
    /** Duração do aquecimento em andamento (min); 0 = o sensor não está aquecendo. */
    val warmupMin: Int,
    /** A glicemia da fonte escolhida já foi conferida ([DataSourceType.isTrustedForDosing]). */
    val trustedSource: Boolean,
    /** Glicemia do broadcast do xDrip+, sem o app de origem escolhido. */
    val originUnknown: Boolean
)

/**
 * A regra única de "vale para dose": a calculadora e o envio ao AndroidAPS perguntam aqui. Os alarmes, o gráfico e o
 * histórico não: uma leitura fora da dose continua avisando da baixa.
 */
object DoseRule {
    /** Folga para a leitura passar à frente do relógio do celular. */
    const val MAX_AHEAD_MS = 60_000L

    fun blocks(reading: GlucoseReading, c: DoseContext): Set<GlucoseBlock> =
        blocks(reading.epochMs, reading.isStale, reading.quality, reading.rangeMark, reading.unproven, c)

    fun blocks(reading: GlucoseEntity, c: DoseContext): Set<GlucoseBlock> =
        blocks(reading.dateMs, reading.isStale, ReadingQuality.of(reading.quality), SensorRangeMark.of(reading.rangeMark),
            EcoGlucoseEngine.isEcoSensor(reading.sensorMac), c)

    private fun blocks(atMs: Long, stale: Boolean, quality: ReadingQuality, mark: SensorRangeMark?, unproven: Boolean, c: DoseContext) = buildSet {
        if (atMs - c.nowMs > MAX_AHEAD_MS) add(GlucoseBlock.FUTURE)
        if (stale || (c.nowMs - atMs) / 60_000L > BolusCalculator.MAX_GLUCOSE_AGE_MIN) add(GlucoseBlock.OLD)
        if (mark != null) add(GlucoseBlock.OUT_OF_RANGE)
        if (unproven) add(GlucoseBlock.SENSOR_UNPROVEN)
        if (!quality.validForDose) add(when (quality) {
            ReadingQuality.UNSETTLED -> GlucoseBlock.SENSOR_WARMUP
            ReadingQuality.DISPLAY_ONLY -> GlucoseBlock.DISPLAY_ONLY
            ReadingQuality.CALIBRATION_PENDING -> GlucoseBlock.CALIBRATION_PENDING
            ReadingQuality.UNCONFIRMED_SOURCE -> GlucoseBlock.SOURCE_UNCONFIRMED
            ReadingQuality.ALGORITHM_WARNING, ReadingQuality.NORMAL -> GlucoseBlock.SENSOR_WARNING
        })
        addAll(ofSensor(c))
    }

    /** Os motivos que vêm do sensor de agora, com ou sem leitura dele. */
    fun ofSensor(c: DoseContext): Set<GlucoseBlock> = buildSet {
        if (c.warmupMin > 0) add(GlucoseBlock.SENSOR_WARMUP)
        if (!c.trustedSource) add(GlucoseBlock.SENSOR_UNPROVEN)
        if (c.originUnknown) add(GlucoseBlock.SOURCE_UNCONFIRMED)
    }

    /**
     * Pode ir para o AndroidAPS? Só o "LO" sozinho passa além das leituras boas: ele só faz a bomba parar, e sem ele a
     * basal continuaria. O "HI" não vai: a correção seria feita sobre um número que ninguém mediu.
     */
    fun mayFeedLoop(blocks: Set<GlucoseBlock>, mark: SensorRangeMark?): Boolean =
        blocks.isEmpty() || (mark == SensorRangeMark.LO && blocks == setOf(GlucoseBlock.OUT_OF_RANGE))
}

/** A medição vale por si, sem olhar a hora nem o sensor de agora: para listas e para lembrar a última glicemia boa. */
val GlucoseEntity.measuredForDose: Boolean
    get() = ReadingQuality.of(quality).validForDose && !EcoGlucoseEngine.isEcoSensor(sensorMac)

/** Junta o que a [DoseRule] precisa saber do sensor e dos ajustes deste celular. */
@Singleton
class DoseGate @Inject constructor(private val preferences: AppPreferences, private val warmup: SensorWarmupState) {
    suspend fun context(nowMs: Long = System.currentTimeMillis()): DoseContext {
        // Conta só de seguidor não lê sensor: a fonte guardada nos ajustes não diz nada sobre a glicemia dela.
        val source = DataSourceType.fromId(preferences.dataSource.first()).takeUnless { preferences.isFollowerOnly.first() }
        return DoseContext(
            nowMs = nowMs,
            warmupMin = warmup.windowMin(nowMs),
            trustedSource = source?.isTrustedForDosing ?: true,
            originUnknown = source == DataSourceType.XDRIP_BROADCAST_IN && preferences.xdripInApp.first().isBlank()
        )
    }
}
