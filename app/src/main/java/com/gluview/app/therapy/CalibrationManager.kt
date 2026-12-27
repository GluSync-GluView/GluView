package com.gluview.app.therapy

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.dao.GlucoseDao
import com.gluview.app.data.local.dao.SensorHistoryDao
import com.gluview.app.data.local.entity.GlucoseEntity
import com.gluview.app.data.sibionics.EcoGlucoseEngine
import com.gluview.app.domain.model.ReadingQuality
import com.gluview.therapy.CalFitProblem
import com.gluview.therapy.CalPair
import com.gluview.therapy.CalRejection
import com.gluview.therapy.Calibration
import com.gluview.therapy.LinearCalibration
import com.gluview.therapy.TrendPoint
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Par guardado, amarrado ao sensor (o MAC gravado nas leituras) e ao ajuste fino que valia na hora
 * ([factor], só do Sibionics; 1 = sem ajuste). Mudou o ajuste fino, o par deixa de valer: o valor do sensor
 * com que ele foi feito não é mais o mesmo, e as duas correções se somariam (60 virava 90). null = par de uma
 * versão que não anotava o ajuste; [CalibrationManager.pairs] descobre qual era, e sem saber ele não vale.
 */
data class StoredCalPair(val sensorKey: String, val pair: CalPair, val factor: Double? = 1.0) {
    fun appliesTo(key: String?, currentFactor: Double): Boolean =
        sensorKey == key && factor != null && kotlin.math.abs(factor - currentFactor) < 1e-6
}

/** Para medir tendência: o valor de fábrica é o bruto gravado; sem ele, o de antes da calibração. */
fun GlucoseEntity.trendPoint() = TrendPoint(dateMs, sgvMgDl, rawValue?.let { it * MMOL_TO_MGDL } ?: uncalibratedMgDl ?: sgvMgDl)

private const val MMOL_TO_MGDL = 18.0182

sealed interface CalAddResult {
    data class Added(val calibration: LinearCalibration?, val fitProblem: CalFitProblem?) : CalAddResult
    data class Rejected(val reason: CalRejection) : CalAddResult
}

/**
 * Plano 21, F3.1 — calibração com glicemia capilar (desligada por padrão). Vale só para os
 * sensores lidos pelo próprio celular (é aplicada em GlucoseRepository.storeExternalReading, o ponto
 * único de gravação deles) e só para o sensor em que os pares foram feitos: trocou o sensor,
 * recomeça do zero, também quando o sensor novo usa o mesmo transmissor (e o mesmo endereço): só vale
 * o par medido depois do início do sensor atual. Leituras vindas da nuvem não são recalibradas.
 *
 * Depende do DAO (não do repositório) para não criar dependência circular com o repositório.
 */
@Singleton
class CalibrationManager @Inject constructor(
    private val preferences: AppPreferences,
    private val glucoseDao: GlucoseDao,
    private val sensorHistoryDao: SensorHistoryDao
) {
    @Volatile private var cacheKey: Triple<String, Double, Long>? = null
    @Volatile private var cacheRaw: String? = null
    @Volatile private var cacheModel: LinearCalibration? = null

    suspend fun enabled(): Boolean = preferences.calibrationEnabled.first()

    suspend fun pairs(): List<StoredCalPair> = resolved(preferences.calibrationPairs.first())

    /** Pares sem o ajuste anotado: fora do Sibionics não há ajuste; nele, vale o da leitura daquela hora. */
    private suspend fun resolved(raw: String?): List<StoredCalPair> = decode(raw).map { p ->
        when {
            p.factor != null -> p
            p.sensorKey != preferences.sibionicsMac.first() -> p.copy(factor = 1.0)
            else -> glucoseDao.getBetween(preferences.userEmail.first(), p.pair.atMs - LEGACY_NEAR_MS, p.pair.atMs + LEGACY_NEAR_MS)
                .filter { it.sensorMac == p.sensorKey }.minByOrNull { kotlin.math.abs(it.dateMs - p.pair.atMs) }
                ?.let { p.copy(factor = it.calibFactor ?: 1.0) } ?: p
        }
    }

    /**
     * Calibração em uso para o sensor, ou null (desligada, poucos pares, ou fora das travas). [factor]: o
     * ajuste fino já aplicado ao valor (Sibionics); só valem os pares feitos com ele.
     */
    suspend fun modelFor(sensorKey: String?, factor: Double = 1.0): LinearCalibration? {
        if (sensorKey.isNullOrBlank() || !enabled()) return null
        val raw = preferences.calibrationPairs.first()
        val start = sensorStart(sensorKey) ?: return null
        val key = Triple(sensorKey, factor, start)
        if (key == cacheKey && raw == cacheRaw) return cacheModel
        val fit = Calibration.fit(resolved(raw).filter { it.appliesTo(sensorKey, factor) && it.pair.atMs >= start }.map { it.pair }, System.currentTimeMillis())
        val model = (fit as? Calibration.Fit.Ok)?.calibration
        cacheKey = key; cacheRaw = raw; cacheModel = model
        return model
    }

    /** A leitura mais nova gravada por sensor local (últimos 30 min). */
    private suspend fun currentReading(): GlucoseEntity? =
        glucoseDao.getFrom(preferences.userEmail.first(), System.currentTimeMillis() - 30 * 60_000L)
            .filter { !it.sensorMac.isNullOrBlank() && it.sensorMac != EcoGlucoseEngine.DEVICE }.maxByOrNull { it.dateMs }

    /** Quando o sensor em uso começou; null = o GluView não sabe, e a calibração por ponta de dedo não vale. */
    suspend fun sensorStart(sensorKey: String?): Long? =
        if (sensorKey.isNullOrBlank()) null else sensorHistoryDao.getActive()?.takeIf { it.mac == sensorKey }?.startedAt

    /** O sensor atual aceita ponta de dedo? Só os que têm o início registrado (null = nenhum sensor agora). */
    suspend fun supported(): Boolean? = currentSensorKey()?.let { sensorStart(it) != null }

    /** Sensor atual: o MAC da leitura mais nova gravada por sensor local. */
    suspend fun currentSensorKey(): String? = currentReading()?.sensorMac

    /** O sensor atual e os pares que valem para ele agora. */
    suspend fun current(): Pair<String?, List<StoredCalPair>> {
        val r = currentReading() ?: return null to emptyList()
        val start = sensorStart(r.sensorMac) ?: return r.sensorMac to emptyList()
        return r.sensorMac to pairs().filter { it.appliesTo(r.sensorMac, fineTuneOf(r)) && it.pair.atMs >= start }
    }

    /**
     * O ajuste fino da leitura. Só o do Sibionics conta: no Libre 2 europeu o `calibFactor` é o da calibração
     * do Juggluco, que muda a cada leitura e já vem com o valor sem ela em `uncalibratedMgDl`.
     */
    private suspend fun fineTuneOf(r: GlucoseEntity): Double =
        if (r.sensorMac == preferences.sibionicsMac.first()) r.calibFactor ?: 1.0 else 1.0

    /** Acrescenta uma ponta de dedo, se passar nas travas. */
    suspend fun add(fingerstickMgDl: Double, atMs: Long = System.currentTimeMillis()): CalAddResult {
        val now = currentReading() ?: return CalAddResult.Rejected(CalRejection.NO_RECENT_SENSOR)
        val key = now.sensorMac.orEmpty()
        val factor = fineTuneOf(now)
        // Leitura de antes de mudar o ajuste fino está em outra escala: não serve para comparar. A que o sensor avisou não
        // ser confiável (o Sibionics repete o último valor quando a corrente falha) e o LO/HI não são medidas.
        val rows = glucoseDao.getFrom(preferences.userEmail.first(), atMs - 30 * 60_000L)
            .filter { it.sensorMac == key && it.rangeMark == null && ReadingQuality.of(it.quality).validForDose && fineTuneOf(it) == factor }
        val sensor = rows.map { it.dateMs to (it.uncalibratedMgDl ?: it.sgvMgDl) }
        val start = sensorStart(key)
        Calibration.check(atMs, fingerstickMgDl, start, sensor)?.let { return CalAddResult.Rejected(it) }
        val sensorValue = Calibration.sensorAt(atMs, sensor) ?: return CalAddResult.Rejected(CalRejection.NO_RECENT_SENSOR)
        // (o modelo em cache por sensor é refeito no próximo modelFor: a chave de cache inclui o texto dos pares)
        val all = pairs() + StoredCalPair(key, CalPair(atMs, fingerstickMgDl, sensorValue), factor)
        preferences.saveCalibrationPairs(encode(all.takeLast(MAX_STORED)))
        return when (val f = Calibration.fit(all.filter { it.appliesTo(key, factor) && it.pair.atMs >= (start ?: atMs) }.map { it.pair }, atMs)) {
            is Calibration.Fit.Ok -> CalAddResult.Added(f.calibration, null)
            is Calibration.Fit.Rejected -> CalAddResult.Added(null, f.problem)
        }
    }

    suspend fun undoLast() {
        val last = current().second.lastOrNull() ?: return
        val all = pairs()
        val idx = all.lastIndexOf(last)
        if (idx >= 0) preferences.saveCalibrationPairs(encode(all.filterIndexed { i, _ -> i != idx }))
    }

    suspend fun clearCurrent() {
        val key = currentSensorKey()
        preferences.saveCalibrationPairs(encode(pairs().filterNot { it.sensorKey == key }))
    }

    companion object {
        private const val MAX_STORED = 60
        private const val LEGACY_NEAR_MS = 15 * 60_000L

        fun encode(list: List<StoredCalPair>): String = list.joinToString(";") {
            "${it.sensorKey.replace('|', '_').replace(';', '_')}|${it.pair.atMs}|${it.pair.fingerstickMgDl}|${it.pair.sensorMgDl}" +
                (it.factor?.let { f -> "|$f" } ?: "")
        }

        fun decode(raw: String?): List<StoredCalPair> = raw.orEmpty().split(';').mapNotNull { e ->
            val p = e.split('|')
            if (p.size !in 4..5) return@mapNotNull null
            val at = p[1].toLongOrNull() ?: return@mapNotNull null
            val f = p[2].toDoubleOrNull() ?: return@mapNotNull null
            val s = p[3].toDoubleOrNull() ?: return@mapNotNull null
            StoredCalPair(p[0], CalPair(at, f, s), p.getOrNull(4)?.let { it.toDoubleOrNull() ?: return@mapNotNull null })
        }
    }
}
