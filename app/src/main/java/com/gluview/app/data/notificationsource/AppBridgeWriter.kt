package com.gluview.app.data.notificationsource

import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.domain.model.ReadingQuality
import com.gluview.app.domain.model.SensorRangeMark
import com.gluview.app.util.AppLogger
import com.gluview.app.util.FUTURE_TOLERANCE_MS
import com.gluview.app.util.isFromFuture
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * Grava a glicemia que chegou de outro app (notificação ou broadcast do xDrip+) pelo mesmo caminho
 * dos sensores: [GlucoseRepository.storeExternalReading] → Room → notificação/widgets/alertas/GluSync.
 *
 * Variação e seta: a seta do próprio app, quando veio; senão, pela taxa desde a leitura anterior
 * (se ela tiver até 15 min), nos mesmos cortes das outras fontes (1, 2 e 3 mg/dL/min).
 * Leitura mais velha que a atual vai para o histórico sem virar "a leitura de agora".
 */
@Singleton
class AppBridgeWriter @Inject constructor(
    private val repository: GlucoseRepository,
    private val appLogger: AppLogger
) {
    @Volatile private var lastMgdl: Double? = null
    @Volatile private var lastAtMs: Long = 0L
    @Volatile private var lastMarked = false
    @Volatile private var lastTag = ""

    /** Devolve true se a leitura virou a atual. */
    suspend fun store(mgdl: Double, atMs: Long, trend: String?, sourceTag: String, mark: SensorRangeMark? = null,
                      quality: ReadingQuality = ReadingQuality.NORMAL): Boolean {
        // A que ficou datada no futuro (o relógio do celular voltou) não pode barrar as leituras de agora.
        val current = repository.currentReading.value?.takeUnless { it.isFromFuture() }
        if (lastAtMs - System.currentTimeMillis() > FUTURE_TOLERANCE_MS) reset()
        lastTag = sourceTag
        val prevMgdl = lastMgdl ?: current?.sgvMgDl
        val prevAt = if (lastMgdl != null) lastAtMs else current?.epochMs ?: 0L
        val makeCurrent = atMs >= (current?.epochMs ?: 0L)
        val gap = atMs - prevAt
        // "LO"/"HI" não é um número: não há variação nem seta calculada para ele ou a partir dele.
        val prevMarked = if (lastMgdl != null) lastMarked else current?.rangeMark != null
        val usablePrev = prevMgdl != null && prevAt > 0 && gap in 1..MAX_DELTA_GAP_MS && mark == null && !prevMarked
        val delta = if (makeCurrent && usablePrev) (mgdl - prevMgdl!!).roundToInt() else 0
        val arrow = when {
            !makeCurrent -> ""
            trend != null -> trend
            usablePrev -> arrowForRate((mgdl - prevMgdl!!) / (gap / 60_000.0))
            else -> ""
        }
        repository.storeExternalReading(
            dateMs = atMs,
            sgvMgDl = mgdl,
            arrow = arrow,
            delta = delta,
            makeCurrent = makeCurrent,
            sensorMac = sourceTag,
            rangeMark = mark,
            quality = quality
        )
        if (makeCurrent) { lastMgdl = mgdl; lastAtMs = atMs; lastMarked = mark != null }
        return makeCurrent
    }

    /** O relógio do celular voltou: as leituras gravadas com ele adiantado vão para a hora certa. */
    suspend fun onWallClockJump(jumpMs: Long) {
        reset()
        val moved = repository.shiftFutureSensorReadings(lastTag, System.currentTimeMillis(), jumpMs)
        appLogger.usage("SENSOR", "Hora do celular mudou", mapOf("fonte" to lastTag, "puloS" to jumpMs / 1000, "leiturasReacertadas" to moved))
    }

    fun reset() { lastMgdl = null; lastAtMs = 0L; lastMarked = false }

    companion object {
        const val MAX_DELTA_GAP_MS = 15 * 60_000L

        fun arrowForRate(ratePerMin: Double): String = when {
            ratePerMin <= -3 -> "↓↓"
            ratePerMin <= -2 -> "↓"
            ratePerMin <= -1 -> "↘"
            ratePerMin < 1 -> "→"
            ratePerMin < 2 -> "↗"
            ratePerMin < 3 -> "↑"
            else -> "↑↑"
        }
    }
}
