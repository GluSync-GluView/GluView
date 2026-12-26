package com.gluview.app.service

import com.gluview.app.alert.AlertManager
import com.gluview.app.alert.AlertRules
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.CaregiverRepository
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.domain.model.FollowedPatient
import com.gluview.app.domain.model.FollowedReading
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.util.ServiceMonitor
import com.gluview.app.util.directionToArrow
import com.gluview.app.util.liveArrow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * Modo seguidor: mantém a leitura do paciente acompanhado chegando ao celular do cuidador (notificação,
 * alertas, widgets, relógios), com o app aberto ou não.
 *
 * Regras:
 *  - cada leitura leva o id e o nome de quem é, e só a do paciente escolhido AGORA vira a leitura atual;
 *  - trocar de paciente encerra tudo do anterior antes de começar o novo;
 *  - o vigia do serviço (a cada 15 min) e qualquer ajuste salvo não reiniciam nada;
 *  - a última leitura fica guardada no aparelho: sem internet, mesmo depois de reiniciar, o alerta
 *    "Sem sinal" tem de onde contar o tempo.
 */
@Singleton
class FollowedPatientMonitor internal constructor(
    private val preferences: AppPreferences,
    private val repository: GlucoseRepository,
    private val caregivers: CaregiverRepository,
    private val live: PatientLiveFeed,
    private val alerts: AlertManager,
    private val serviceMonitor: ServiceMonitor,
    private val clock: () -> Long
) {
    @Inject constructor(
        preferences: AppPreferences, repository: GlucoseRepository, caregivers: CaregiverRepository,
        live: PatientLiveFeed, alerts: AlertManager, serviceMonitor: ServiceMonitor
    ) : this(preferences, repository, caregivers, live, alerts, serviceMonitor, System::currentTimeMillis)

    private var job: Job? = null
    @Volatile private var session: Session? = null

    /** Começa a acompanhar; se já está acompanhando, não faz nada. [onReading] recebe null quando não há o que mostrar. */
    fun start(scope: CoroutineScope, onReading: suspend (GlucoseReading?) -> Unit) {
        if (job?.isActive == true) return
        job = scope.launch {
            preferences.activeFollowedPatient.collectLatest { patient ->
                if (repository.currentReading.value?.let { it.patientId != patient?.id } == true) repository.clearCurrentReading()
                alerts.onSubjectChanged(patient?.id)
                if (patient == null) onReading(null) else {
                    val current = Session(patient, onReading).also { session = it }
                    try { current.run() } finally { if (session === current) session = null }
                }
            }
        }
    }

    fun stop() { job?.cancel(); job = null }

    /** Com o celular dormindo a consulta por minuto para: aqui ela é feita, se passou da hora. */
    suspend fun checkNow() { if (job?.isActive == true) session?.pollIfDue() }

    /** O acompanhamento de UM paciente; acaba (e leva tudo junto) quando a pessoa escolhe outro. */
    private inner class Session(private val patient: FollowedPatient, private val onReading: suspend (GlucoseReading?) -> Unit) {
        private val mutex = Mutex()
        private var limits = GlucoseThresholds.DEFAULT
        /** Última consulta; 0 = nenhuma ainda (os limites do paciente vêm antes dela). */
        @Volatile private var polledAtMs = 0L

        suspend fun run() = coroutineScope {
            if (!restore()) onReading(null)
            // Limites antes da primeira leitura: ela já é classificada pelos limites do paciente.
            var refreshed = refresh()
            var refreshedAtMs = clock()
            launch {
                // Consulta por minuto: traz a leitura atual já na conexão e cobre a queda do tempo real.
                while (true) {
                    poll()
                    delay(POLL_MS)
                    // De tempos em tempos (ou já, se falhou): limites mudados e buracos no gráfico.
                    if (!refreshed || clock() - refreshedAtMs >= REFRESH_MS) {
                        refreshed = refresh()
                        refreshedAtMs = clock()
                    }
                }
            }
            launch {
                var wait = RETRY_MIN_MS
                while (true) {
                    val connected = runCatching {
                        live.listen(patient.id, onConnected = { serviceMonitor.recordSignalR(true) }) { dto ->
                            // O Gson deixa passar null aqui apesar do tipo.
                            val direction = (dto.direction as String?).orEmpty()
                            apply(dto.sgv, direction, liveArrow(dto.arrow, direction), dto.date.takeIf { it > 0 } ?: clock())
                        }
                    }.getOrDefault(false)
                    serviceMonitor.recordSignalR(false)
                    wait = if (connected) RETRY_MIN_MS else (wait * 2).coerceAtMost(RETRY_MAX_MS)
                    delay(wait)
                }
            }
        }

        /** O que já se sabia deste paciente antes de o app reiniciar; false = nada. */
        private suspend fun restore(): Boolean {
            val saved = preferences.followedLastReading.first()?.takeIf { it.patientId == patient.id } ?: return false
            limits = saved.limits
            val reading = saved.toReading(patient.name)
            repository.recordFollowerReading(patient.id, reading)
            if (repository.currentReading.value == null) repository.updateReading(reading)
            // Ainda recente: vale como leitura (a consulta seguinte a ignoraria por ser a mesma). Velha: o serviço
            // confere a cada minuto o "Sem sinal" e a baixa que ainda vale sem ele.
            if (!AlertRules.isWithoutSignal(reading.epochMs, clock(), preferences.sensorNoSignalMin.first())) alerts.evaluate(reading)
            onReading(reading)
            return true
        }

        /** Limites e histórico do paciente; false = o GluSync não respondeu, tentar de novo na próxima volta. */
        private suspend fun refresh(): Boolean {
            val new = caregivers.patientThresholds(patient.id)?.also { limits = it }
            val history = runCatching {
                val now = clock()
                caregivers.patientRange(patient.id, now - TimeUnit.HOURS.toMillis(preferences.notifGraphHours.first().toLong()), now)
                    // O Gson deixa passar null aqui apesar do tipo.
                    .map { e -> if ((e.direction as String?) == null) e.copy(direction = "") else e }
                    .also { repository.seedFollowerReadings(patient.id, it); serviceMonitor.recordSync() }
            }.onFailure { if (it is CancellationException) throw it }
            return new != null && history.isSuccess
        }

        /** Com folga: acordado, a consulta por minuto está em dia e isto não faz nada. */
        suspend fun pollIfDue() { if (polledAtMs != 0L && clock() - polledAtMs >= 2 * POLL_MS) poll() }

        private suspend fun poll() {
            polledAtMs = clock()
            runCatching {
                val dto = caregivers.patientCurrent(patient.id)
                val direction = (dto.direction as String?).orEmpty()
                apply(dto.sgv, direction, directionToArrow(direction), dto.date)
            }.onFailure { if (it is CancellationException) throw it }
        }

        /**
         * Mesma trilha para a consulta e o tempo real: datada pela MEDIÇÃO (L8) e classificada pelos
         * limites do paciente (L1). Leitura igual ou mais velha que a atual é ignorada (ver [isNewer]).
         */
        private suspend fun apply(sgv: Double, direction: String, arrow: String, measuredAtMs: Long) {
            val reading = mutex.withLock {
                val previous = repository.currentReading.value?.takeIf { it.patientId == patient.id }
                if (previous != null && !isNewer(measuredAtMs, previous.epochMs, clock())) return
                GlucoseReading(
                    sgvMgDl = sgv, direction = direction, arrow = arrow, timestamp = "",
                    zone = limits.classify(sgv, arrow),
                    // Variação só contra uma leitura próxima: depois de horas sem sinal ela não diz nada.
                    delta = repository.lastFollowerSgvBefore(patient.id, measuredAtMs)?.let { (sgv - it).roundToInt() } ?: 0,
                    isStale = false, epochMs = measuredAtMs,
                    patientId = patient.id, patientName = patient.name.ifBlank { null }
                ).also {
                    repository.updateReading(it)
                    repository.recordFollowerReading(patient.id, it)
                }
            }
            // Seguidor não envia: "última sincronização" = último dado recebido da nuvem (L32).
            serviceMonitor.recordSync()
            alerts.evaluate(reading)
            // Depois do alarme: sem espaço no celular esta gravação falha.
            runCatching {
                preferences.saveFollowedLastReading(
                    FollowedReading(patient.id, sgv, direction, arrow, reading.delta, measuredAtMs, limits))
            }.onFailure { if (it is CancellationException) throw it }
            onReading(reading)
        }
    }

    internal companion object {
        private const val POLL_MS = 60_000L
        private val REFRESH_MS = TimeUnit.MINUTES.toMillis(15)
        private const val RETRY_MIN_MS = 30_000L
        private const val RETRY_MAX_MS = 300_000L
        private val FUTURE_MS = TimeUnit.MINUTES.toMillis(10)

        /**
         * A medição de [measuredMs] substitui a de [previousMs]? Uma leitura datada no futuro (sensor ou
         * relógio errado do outro lado) não pode calar as seguintes por horas: ela não entra por cima de uma
         * boa e perde o lugar para a primeira boa que chegar. Se todas vêm do futuro, quem está atrasado é
         * este celular, e vale a ordem normal.
         */
        internal fun isNewer(measuredMs: Long, previousMs: Long, nowMs: Long): Boolean {
            val future = measuredMs > nowMs + FUTURE_MS
            val previousFuture = previousMs > nowMs + FUTURE_MS
            return if (future == previousFuture) measuredMs > previousMs else previousFuture
        }
    }
}
