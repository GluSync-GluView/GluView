package com.gluview.app.data.libre2

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.diary.DiaryType
import com.gluview.app.data.local.dao.EventLogDao
import com.gluview.app.data.local.dao.GlucoseDao
import com.gluview.app.util.AppLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * Libre 2 europeu: a calibração opcional do Juggluco ([Libre2EuCalibration]) ligada aos dados do app.
 *
 * As pontas de dedo são as do Diário desde o início do sensor, menos as excluídas na tela do Libre 2.
 * Os valores do sensor são os sem calibração (`rawValue`, o valor da Abbott) gravados por ele (mesmo
 * MAC). As calibrações são refeitas do zero quando o Diário, as opções ou o sensor mudam, e a cada
 * minuto nos 15 min depois de uma ponta de dedo: o Juggluco também refaz a do streaming depois, quando
 * já tem as leituras seguintes.
 *
 * A calibração entra na hora de gravar cada leitura (streaming, histórico do pacote e NFC); leituras já
 * gravadas não são recalculadas, por isso não há o "Apply to past" do Juggluco. Ligada, ela substitui
 * neste sensor a calibração do GluView (tela Calibração), para não calibrar duas vezes.
 */
@Singleton
class Libre2EuCalibrator @Inject constructor(
    private val preferences: AppPreferences,
    private val glucoseDao: GlucoseDao,
    private val eventLogDao: EventLogDao,
    private val appLogger: AppLogger
) {
    data class State(
        val active: Boolean = false,
        val slope: Boolean = true,
        /** Pontas de dedo deste sensor, da mais nova para a mais antiga. */
        val entries: List<Libre2EuCalibrationEntry> = emptyList(),
        val calibrations: List<Libre2EuCaliPara> = emptyList()
    )

    private companion object {
        const val LOG = "LIBRE2_EU_CAL"
        const val MMOL_TO_MGDL = 18.0182
        /** Depois de uma ponta de dedo, refaz a cada minuto por este tempo (as leituras seguintes chegando). */
        const val RECENT_MS = 15 * 60_000L
        const val RECOMPUTE_MS = 60_000L
        /** Fora disso, refaz a cada meia hora: o histórico do pacote pode completar leituras antigas. */
        const val PERIODIC_MS = 30 * 60_000L
        /** Sem início do sensor conhecido: as pontas de dedo e leituras destes dias para trás. */
        const val FALLBACK_MS = 15L * 24 * 3_600_000L
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private val mutex = Mutex()
    private var inputsKey: String? = null
    private var computedAtMs = 0L

    /**
     * A glicemia de uma leitura do sensor ([rawMgdl], sem calibração, da hora [atMs]) com a calibração
     * do Juggluco ligada: calibrada (40–500 mg/dL) ou, sem calibração antes dela, o próprio [rawMgdl].
     * Null quando a calibração está desligada.
     */
    suspend fun calibrate(rawMgdl: Int, atMs: Long): Int? {
        if (!preferences.libre2EuCalActive.first()) return null   // desligada: nem consulta o banco
        val s = refresh(force = false)
        if (!s.active) return null
        val value = Libre2EuCalibration.calibrate(s.calibrations, atMs / 1000, rawMgdl.toDouble()) ?: return rawMgdl
        return value.roundToInt().coerceIn(Libre2EuCalibration.MIN_MGDL.toInt(), Libre2EuCalibration.MAX_MGDL.toInt())
    }

    /** Refaz as calibrações quando algo mudou; com [force], sempre. */
    suspend fun refresh(force: Boolean = true): State = mutex.withLock {
        val nowMs = System.currentTimeMillis()
        val active = preferences.libre2EuCalActive.first()
        val slope = preferences.libre2EuCalSlope.first()
        val excluded = preferences.libre2EuCalExcluded.first()
        val mac = preferences.libre2Mac.first()
        val startMs = preferences.libre2SensorStartMs.first()
        val owner = preferences.userEmail.first()
        val fromMs = if (startMs > 0L) startMs else nowMs - FALLBACK_MS
        val sticks = eventLogDao.getBetween(owner, fromMs, nowMs + 60_000L)
            .filter { it.type == DiaryType.FINGERSTICK.key && it.value > 0.0 }
        val key = "$active|$slope|$mac|$startMs|${excluded.sorted()}|" +
            sticks.joinToString(",") { "${it.uuid}:${it.occurredAt}:${it.value}" }
        val recent = sticks.any { nowMs - it.occurredAt in 0..RECENT_MS }
        val maxAgeMs = if (recent) RECOMPUTE_MS else PERIODIC_MS
        if (!force && key == inputsKey && nowMs - computedAtMs < maxAgeMs) return@withLock _state.value

        val points = if (mac.isBlank()) emptyList() else glucoseDao.getFrom(owner, fromMs)
            .filter { it.sensorMac == mac }
            .map { row ->
                val raw = row.rawValue?.takeIf { it > 0.0 }?.let { it * MMOL_TO_MGDL } ?: row.uncalibratedMgDl ?: row.sgvMgDl
                Libre2EuSensorPoint(row.dateMs / 1000, raw.roundToInt().toDouble())
            }
        val fingersticks = sticks.map {
            Libre2EuFingerstick(it.uuid, it.occurredAt / 1000, it.value, it.uuid in excluded)
        }
        val entries = Libre2EuCalibration.evaluate(fingersticks, points, slope)
        val calibrations = Libre2EuCalibration.calibrations(entries)
        val previous = _state.value
        val next = State(active, slope, entries.reversed(), calibrations)
        _state.value = next
        inputsKey = key
        computedAtMs = nowMs
        if (previous.calibrations != calibrations || previous.active != active || previous.slope != slope) {
            appLogger.usage(LOG, "Calibracao do Juggluco refeita", mapOf(
                "ativa" to active, "inclinacao" to slope, "pontasDeDedo" to sticks.size,
                "leituras" to points.size, "calibracoes" to calibrations.size,
                "ultima" to (calibrations.lastOrNull()?.let { "a=%.3f b=%.1f".format(it.a, it.b) } ?: "-")))
        }
        next
    }
}
