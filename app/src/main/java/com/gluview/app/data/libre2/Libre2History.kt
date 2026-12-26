package com.gluview.app.data.libre2

import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.util.AppLogger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/** Os pontos que o nativo separou do último pacote ou leitura por NFC: hora em segundos << 32 | mg/dL × 10. */
internal fun decodeLibre2History(raw: LongArray?): List<Pair<Libre2Reading, Long>> = raw?.asList().orEmpty().mapNotNull { packed ->
    val mgdl = ((packed and 0xFFFFFFFFL).toInt() / 10.0f + 0.5f).toInt()
    if (mgdl <= 0) null else Libre2Reading(mgdl = mgdl, rate = 0f, alarm = 0) to (packed ushr 32) * 1000L
}

/**
 * O histórico que o próprio Libre 2 guarda (um ponto a cada 15 minutos, 8 horas), vindo no pacote do Bluetooth ou na
 * leitura por NFC: preenche o que faltou, sem repetir.
 */
@Singleton
class Libre2History @Inject constructor(
    private val repository: GlucoseRepository,
    private val statusHolder: SibionicsStatusHolder,
    private val appLogger: AppLogger
) {
    /** [calibrate]: a calibração do Juggluco (europeu); null = desligada, ou o brasileiro. Devolve quantos entraram. */
    suspend fun store(
        entries: List<Pair<Libre2Reading, Long>>, sensorMac: String, calibrate: suspend (Int, Long) -> Int? = { _, _ -> null }
    ): Int {
        val plausible = entries.filter { it.first.mgdl in PLAUSIBLE_MGDL }
        if (plausible.isEmpty()) return 0
        val times = plausible.map { it.second }
        val missing = missing(plausible, repository.storedReadingTimes(sensorMac, times.min() - SAME_POINT_MS, times.max() + SAME_POINT_MS))
        for ((reading, atMs) in missing) {
            val calibrated = calibrate(reading.mgdl, atMs)
            val mgdl = calibrated ?: reading.mgdl
            val startMs = statusHolder.status.value.sensorStartMs.takeIf { it > 0L } ?: libre2OldestStart(atMs)
            repository.storeExternalReading(
                dateMs       = atMs,
                sgvMgDl      = mgdl.toDouble(),
                arrow        = "",          // a Abbott não dá tendência para os pontos do histórico
                delta        = 0,
                makeCurrent  = false,
                rawMmol      = reading.mgdl / MMOL_TO_MGDL,
                calibFactor  = if (calibrated != null) mgdl.toDouble() / reading.mgdl else 1.0,
                sensorMac    = sensorMac,
                sensorAgeMin = ((atMs - startMs) / 60_000L).toInt().coerceAtLeast(0),
                confirmed    = null,
                uncalibratedMgDl = calibrated?.let { reading.mgdl.toDouble() }
            )
        }
        if (missing.isNotEmpty()) appLogger.usage(LOG, "Histórico do sensor guardado",
            mapOf("pontos" to missing.size, "deTantos" to entries.size, "horas" to missing.joinToString { it.second.toString() }))
        return missing.size
    }

    internal companion object {
        const val LOG = "LIBRE2_HIST"
        const val MMOL_TO_MGDL = 18.0182
        val PLAUSIBLE_MGDL = 20..600

        /** O mesmo ponto volta em vários pacotes com segundos diferentes, e a leitura ao vivo do mesmo minuto vale mais. */
        const val SAME_POINT_MS = 90_000L

        fun <T> missing(entries: List<Pair<T, Long>>, stored: List<Long>): List<Pair<T, Long>> {
            val known = stored.toMutableList()
            return entries.sortedBy { it.second }.filter { (_, atMs) ->
                known.none { abs(it - atMs) < SAME_POINT_MS }.also { new -> if (new) known += atMs }
            }
        }
    }
}
