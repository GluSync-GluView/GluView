package com.gluview.app.util

import com.gluview.app.domain.model.GlucoseReading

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
    return if (nowMs - epochMs >= noSignalMin * 60_000L || isFromFuture(nowMs)) copy(isStale = true) else this
}
