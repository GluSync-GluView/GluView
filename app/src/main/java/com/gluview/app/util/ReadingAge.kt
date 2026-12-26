package com.gluview.app.util

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseThresholds
import kotlinx.coroutines.flow.first

/** Folga para a hora de uma medição passar à frente do relógio do celular (servidor ou sensor com a hora um pouco diferente). */
const val FUTURE_TOLERANCE_MS = 2 * 60_000L

/** Datada no futuro: o relógio do celular voltou, ou quem mandou está com a hora errada. Não dá para saber a idade dela. */
fun GlucoseReading.isFromFuture(nowMs: Long = System.currentTimeMillis()): Boolean = epochMs - nowMs > FUTURE_TOLERANCE_MS

/**
 * A leitura vira "sem sinal" pela IDADE real (agora − hora da medição), no limiar de Ajustes >
 * Sensor ([noSignalMin]). Fontes locais gravam isStale=false (verdade só naquele instante); sem
 * isto, notificação, Auto e Dream mostravam o último valor como atual para sempre (L12). A datada no futuro também
 * é "sem sinal": pela conta da idade ela seria atual até a data chegar.
 */
fun GlucoseReading.agedFor(noSignalMin: Int, nowMs: Long = System.currentTimeMillis()): GlucoseReading {
    if (isStale || epochMs <= 0L) return this
    return if (isNoSignal(epochMs, noSignalMin, nowMs)) copy(isStale = true) else this
}

/** A medição de [measuredAtMs] não serve mais como glicemia de agora (ou está datada no futuro). */
fun isNoSignal(measuredAtMs: Long, noSignalMin: Int, nowMs: Long = System.currentTimeMillis()): Boolean =
    nowMs - measuredAtMs >= noSignalMin * 60_000L || measuredAtMs - nowMs > FUTURE_TOLERANCE_MS

/** Limites de quem está na tela: no modo seguidor os do paciente acompanhado, e não os de quem acompanha. */
suspend fun AppPreferences.shownThresholds(): GlucoseThresholds =
    followedLimits(activeFollowedPatient.first()?.id).takeIf { isFollowerOnly.first() } ?: glucoseThresholds.first()

/** Os últimos limites conhecidos de [patientId], guardados com a última leitura dele. */
suspend fun AppPreferences.followedLimits(patientId: String?): GlucoseThresholds? =
    followedLastReading.first()?.takeIf { patientId != null && it.patientId == patientId }?.limits
