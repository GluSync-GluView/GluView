package com.gluview.app.service

import com.gluview.app.data.remote.dto.NovaMedicaoDto
import com.gluview.app.data.sensor.ReadingDelta
import com.gluview.app.data.sibionics.EcoGlucoseEngine
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.util.liveArrow
import kotlin.math.roundToInt

/**
 * A leitura que o GluSync acabou de mandar, ou null quando ela não substitui a [previous] (repetida, mais
 * velha, ou datada no futuro por cima de uma boa — ver [FollowedPatientMonitor.isNewer]).
 *
 * Datada pela MEDIÇÃO, e não pela hora em que chegou: uma leitura atrasada não aparece nem alarma como
 * atual. A variação é só contra uma leitura próxima; depois de um buraco ela não diz nada.
 */
internal fun liveReading(dto: NovaMedicaoDto, previous: GlucoseReading?, limits: GlucoseThresholds, nowMs: Long): GlucoseReading? {
    val measuredAtMs = dto.date.takeIf { it > 0 } ?: nowMs
    if (previous != null && !FollowedPatientMonitor.isNewer(measuredAtMs, previous.epochMs, nowMs)) return null
    val arrow = liveArrow(dto.arrow, dto.direction)
    return GlucoseReading(
        sgvMgDl = dto.sgv, direction = dto.direction, arrow = arrow, timestamp = dto.timestamp.orEmpty(),
        zone = limits.classify(dto.sgv, arrow),
        delta = previous?.takeIf { measuredAtMs - it.epochMs in 1..ReadingDelta.MAX_GAP_MS }?.let { (dto.sgv - it.sgvMgDl).roundToInt() } ?: 0,
        isStale = false,
        minutesAgo = ((nowMs - measuredAtMs) / 60_000L).toInt().coerceAtLeast(0),
        epochMs = measuredAtMs,
        unproven = EcoGlucoseEngine.isEcoSensor(dto.device)
    )
}
