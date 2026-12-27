package com.gluview.app.data.sibionics

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.repository.SensorHistoryRepository
import com.gluview.app.domain.model.ReadingQuality
import com.gluview.app.util.AppLogger
import com.gluview.therapy.Calibration
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt

/** Leitura de fábrica do Sibionics (sem o ajuste fino) e quando foi medida. */
data class FactoryReading(val atMs: Long, val mgDl: Double, val sensorMinute: Int)

/** Ajuste fino calculado e ainda não gravado: a pessoa vê o que muda antes de aceitar. */
data class FineTuneProposal(val meterMgDl: Int, val reading: FactoryReading, val currentFactor: Double, val factor: Double) {
    /** Uma baixa importante, o limite da baixa e uma alta: o que o app mostra hoje e o que passaria a mostrar. */
    val examples: List<Pair<Int, Int>> get() = listOf(55, 70, 180).map { it to (it / currentFactor * factor).roundToInt() }
}

enum class FineTuneRefusal { NO_RECENT_READING, WARMUP, FEW_READINGS, FAST_CHANGE, TOO_DIFFERENT }

sealed interface FineTuneResult {
    data class Ready(val proposal: FineTuneProposal) : FineTuneResult
    data class Refused(val reason: FineTuneRefusal, val reading: FactoryReading? = null) : FineTuneResult
}

/** Regras do ajuste fino (fator = medidor ÷ leitura de fábrica), que muda todas as leituras dali em diante. */
object SibionicsFineTune {
    /** Correção maior que esta é erro de medida ou defeito do sensor, não desvio de fábrica. */
    val FACTORS = 0.7..1.4
    const val MAX_AGE_MS = 10 * 60_000L

    /** [readings]: as leituras de fábrica deste sensor nos últimos ~20 min. */
    fun evaluate(meterMgDl: Int, currentFactor: Double, readings: List<FactoryReading>, nowMs: Long): FineTuneResult {
        // Um pouco no futuro: a hora da leitura é calculada pelo minuto do sensor.
        val now = readings.filter { it.atMs <= nowMs + 60_000L }.maxByOrNull { it.atMs }
        if (now == null || nowMs - now.atMs >= MAX_AGE_MS) return FineTuneResult.Refused(FineTuneRefusal.NO_RECENT_READING, now)
        if (now.sensorMinute * 60_000L < Calibration.WARMUP_MS) return FineTuneResult.Refused(FineTuneRefusal.WARMUP, now)
        val change = Calibration.shortAvgDelta(now.atMs, readings.map { it.atMs to it.mgDl })
            ?: return FineTuneResult.Refused(FineTuneRefusal.FEW_READINGS, now)
        if (abs(change) > Calibration.DELTA_GATE_PER_5MIN) return FineTuneResult.Refused(FineTuneRefusal.FAST_CHANGE, now)
        val factor = meterMgDl / now.mgDl
        if (factor !in FACTORS) return FineTuneResult.Refused(FineTuneRefusal.TOO_DIFFERENT, now)
        return FineTuneResult.Ready(FineTuneProposal(meterMgDl, now, currentFactor.takeIf { it > 0.0 } ?: 1.0, factor))
    }

    /** O ajuste que o servidor guardou, se ainda for aceitável; senão o valor de fábrica. */
    fun restored(factor: Double?): Double = factor?.takeIf { it in FACTORS } ?: 1.0
}

/** Lê o que o ajuste fino precisa e grava o resultado, aqui e na cópia do servidor. */
@Singleton
class SibionicsFineTuner @Inject constructor(
    private val preferences: AppPreferences,
    private val repository: GlucoseRepository,
    private val sensorHistory: SensorHistoryRepository,
    private val appLogger: AppLogger
) {
    /** A leitura de fábrica mais nova do sensor configurado (últimas 24 h), ou null. */
    suspend fun latest(): FactoryReading? = readings(24 * 3_600_000L).maxByOrNull { it.atMs }

    private suspend fun readings(periodMs: Long): List<FactoryReading> {
        val mac = preferences.sibionicsMac.first()
        if (mac.isBlank()) return emptyList()
        return repository.getRecentReadings(System.currentTimeMillis() - periodMs).mapNotNull { r ->
            // A que veio com aviso do algoritmo repete o último valor: ajustar por ela seria comparar com o passado.
            val raw = r.rawValue?.takeIf { it > 0.0 && r.sensorMac == mac && ReadingQuality.of(r.quality).validForDose } ?: return@mapNotNull null
            FactoryReading(r.dateMs, raw * MMOL_TO_MGDL, r.sensorAgeMin ?: return@mapNotNull null)
        }
    }

    suspend fun evaluate(meterMgDl: Int): FineTuneResult =
        SibionicsFineTune.evaluate(meterMgDl, preferences.sibionicsCalFactor.first(), readings(30 * 60_000L), System.currentTimeMillis()).also {
            appLogger.usage(LOG, "Ajuste fino pedido", mapOf("medidorMgdl" to meterMgDl, "resultado" to it.toString()))
        }

    suspend fun apply(proposal: FineTuneProposal) = save(proposal.factor)

    /** Volta ao valor de fábrica. */
    suspend fun reset() = save(1.0)

    /** A cópia do servidor vai junto: é ela que volta quando o app é reinstalado com o sensor no braço. */
    private suspend fun save(factor: Double) {
        preferences.saveSibionicsCalFactor(factor)
        sensorHistory.updateCalibration(factor)
        appLogger.usage(LOG, "Ajuste fino gravado", mapOf("fator" to "%.4f".format(factor)))
    }

    private companion object {
        const val LOG = "SIBIONICS_AJUSTE"
        const val MMOL_TO_MGDL = 18.0182
    }
}
