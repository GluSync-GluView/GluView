package com.gluview.app.alert

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.telecom.TelecomManager
import android.telephony.SmsManager
import androidx.annotation.StringRes
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.dao.AlertLogDao
import com.gluview.app.data.local.entity.AlertLogEntity
import com.gluview.app.data.local.entity.unreliable
import com.gluview.app.data.remote.IftttWebhookClient
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.domain.model.SensorRangeMark
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.therapy.trendPoint
import com.gluview.app.util.AppLogger
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.withAppLanguage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

val ALERT_ZONES = listOf(
    GlucoseZone.URGENT_LOW, GlucoseZone.LOW, GlucoseZone.HIGH,
    GlucoseZone.URGENT_HIGH, GlucoseZone.STALE, GlucoseZone.QUICK_DROP
)

@Singleton
class AlertManager internal constructor(
    private val notificationHelper: NotificationHelper,
    private val preferences: AppPreferences,
    private val glucoseRepository: GlucoseRepository,
    private val alertLogDao: AlertLogDao,
    private val iftttClient: IftttWebhookClient,
    private val wearables: AlertWearables,
    private val appLogger: AppLogger,
    private val signalLoss: SignalLossReader,
    private val wakeUp: AlertWakeUp,
    private val context: Context,
    // Escopo e relógio trocáveis: os testes andam no tempo sem esperar.
    private val scope: CoroutineScope,
    private val clock: () -> Long
) {
    @Inject constructor(
        notificationHelper: NotificationHelper,
        preferences: AppPreferences,
        glucoseRepository: GlucoseRepository,
        alertLogDao: AlertLogDao,
        iftttClient: IftttWebhookClient,
        wearables: AlertWearables,
        appLogger: AppLogger,
        signalLoss: SignalLossReader,
        wakeUp: AlertWakeUp,
        @ApplicationContext context: Context
    ) : this(notificationHelper, preferences, glucoseRepository, alertLogDao, iftttClient, wearables, appLogger, signalLoss,
        wakeUp, context, CoroutineScope(Dispatchers.IO + SupervisorJob() + appLogger.crashGuard("ALERT")), System::currentTimeMillis)

    private val mutex  = Mutex()

    @Volatile private var lastZone: GlucoseZone? = null
    @Volatile private var silencedUntil: Long = 0L

    /** Repetição do alarme da zona atual e ligação da baixa urgente, com a hora marcada pelo relógio. */
    private class ReAlarm(val zone: GlucoseZone, val reading: GlucoseReading, val everyMs: Long, var dueMs: Long)
    private var reAlarm: ReAlarm? = null
    private var callDueMs: Long? = null
    /** Última ligação desta baixa (0 = nenhuma). */
    private var lastCallMs = 0L
    /** Repetição do "Sem sinal" que entrou ao lado de uma baixa: a dela segue em [reAlarm]. */
    private var staleReAlarm: ReAlarm? = null

    /** Hora da leitura mais nova conhecida, nunca no futuro: dela sai a hora de avisar "Sem sinal". */
    private var newestReadingMs = 0L
    /** A data com que essa leitura veio (ver [noteNewest]). */
    private var newestDatedMs = 0L
    private var timerJob: Job? = null

    /** Última leitura avaliada e última leitura de baixa (de verdade, não a cópia marcada "sem sinal"). */
    private var lastReading: GlucoseReading? = null
    private var lastLowReading: GlucoseReading? = null

    /** O sinal caiu durante esta baixa e o alarme dela continua (opção "Manter o alarme de baixa sem sinal"). */
    @Volatile private var heldLow: GlucoseReading? = null

    /** A hora em que o sensor foi esquecido (ver [onReadingStopped]) e a do último SMS: têm de valer também no próximo processo. */
    private val localState by lazy { context.getSharedPreferences("alert_state", Context.MODE_PRIVATE) }

    /** Já avisou que está caindo rápido nesta permanência na zona de baixa. */
    private var fastDropAlerted = false

    /** Há uma soneca cujo fim ainda não foi tratado (ver [afterSilence]). */
    @Volatile private var snoozePending = false
    /** O silêncio noturno calou o aviso da zona atual, e nada dela tocou: vale conferir quando ele acabar. */
    private var quietPending = false

    // Auditoria 28: a hipo prevista avisa UMA vez por episódio de queda (antes tocava a cada leitura).
    @Volatile private var predictiveActive = false
    /** Episódio previsto que ainda não tocou porque a soneca estava ligada. */
    private var predictivePending = false
    @Volatile private var lastPredictiveAtMs = 0L

    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false

    // Plano OTA (E7) — a soneca sobrevive à troca de processo (atualização do app, reinício):
    // restaura o valor salvo. Só a soneca é persistida; lastZone continua em memória de
    // propósito (persistir mudaria quando o alarme da zona atual volta a tocar).
    // As avaliações esperam por ela: sem isto, a primeira leitura depois de reiniciar podia tocar
    // no meio de uma soneca ainda não lida.
    // Não mexe no despertador: o que o processo anterior marcou vale até a primeira leitura ou conferência.
    private val snoozeRestored: Job = scope.launch {
        runCatching { preferences.alertSilencedUntilMs.first() }.getOrNull()
            ?.let { saved -> if (saved > silencedUntil) silencedUntil = saved }
        if (isSilenced()) {
            wearables.silenceUntil(silencedUntil)
            snoozePending = true
        }
    }

    init {
        notificationHelper.alarmSound.onTakeOver = { playing ->
            appLogger.usage("ALERT", "Alarme sem som no Android (silencioso ou vibrar)", mapOf("app_tocando" to playing))
        }
        // F7.1 — soneca pedida no pulso (recusou a "chamada" na pulseira): o celular também para de tocar.
        scope.launch {
            wearables.snoozeRequests.collect { minutes ->
                silenceForMinutes(minutes)
                notificationHelper.cancelAllAlerts()
                appLogger.usage("ALERT", "Soneca pedida na pulseira", mapOf("min" to minutes))
            }
        }
    }

    // Chamado do GluSyncService (polling ou SignalR) — thread-safe
    fun evaluate(reading: GlucoseReading) {
        // Plano 24, P5: dados fictícios não disparam alerta (nem som, nem IFTTT, nem relógio).
        if (com.gluview.app.demo.DemoMode.isRuntime) return
        scope.launch {
            snoozeRestored.join()
            mutex.withLock {
                // A tela inicial e o serviço, ao abrir, repõem a última leitura do banco como a atual.
                if (isFromForgottenSensor(reading)) return@withLock
                evaluateDelivered(reading)
                scheduleNext()
            }
        }
    }

    /**
     * O seguidor passou a acompanhar [patientId] (null = ninguém): a zona, os alarmes tocando e a previsão
     * da pessoa anterior não valem para a nova. A soneca é do celular e fica. Não faz nada se a leitura
     * avaliada já é da pessoa nova.
     */
    fun onSubjectChanged(patientId: String?) {
        scope.launch { mutex.withLock { if (lastReading?.patientId != patientId) { forgetSubject(); scheduleNext() } } }
    }

    /** Saiu da conta: nenhum alarme dela continua tocando, e a próxima conta começa do zero. */
    fun onSignedOut() {
        scope.launch { mutex.withLock { forgetSubject(); scheduleNext() } }
    }

    /**
     * A pessoa esqueceu o sensor e o serviço parou: não chega mais leitura para encerrar um alarme, então nada
     * dele continua tocando nem marcado, e as leituras dele não tocam mais nada. Se a fonte escolhida ainda tem
     * de onde receber leitura, não faz nada: aí é o "Sem sinal" que avisa que ela parou.
     */
    fun onReadingStopped() {
        scope.launch {
            repeat(2) { round ->
                // O serviço leva um instante para parar: a leitura que chegar nesse meio também é esquecida.
                if (round > 0) delay(SERVICE_STOP_MS)
                mutex.withLock {
                    if (signalLoss.expectsReadings()) return@withLock
                    localState.edit().putLong(KEY_FORGOTTEN_AT, clock()).commit()
                    forgetSubject()
                    scheduleNext()
                }
            }
        }
    }

    /**
     * Leitura medida antes de a pessoa esquecer o sensor. A de quem é seguido não conta, e se o relógio do celular
     * voltou para antes daquela hora ela não vale: calaria o sensor novo.
     */
    private fun isFromForgottenSensor(reading: GlucoseReading): Boolean =
        reading.patientId == null && reading.epochMs > 0L && localState.getLong(KEY_FORGOTTEN_AT, 0L) in reading.epochMs..clock()

    private fun forgetSubject() {
        lastZone = null
        newestReadingMs = 0L
        newestDatedMs = 0L
        lastReading = null
        lastLowReading = null
        heldLow = null
        fastDropAlerted = false
        predictiveActive = false
        predictivePending = false
        lastPredictiveAtMs = 0L
        reAlarm = null
        staleReAlarm = null
        quietPending = false
        callDueMs = null
        lastCallMs = 0L
        localState.edit().remove(KEY_LAST_SMS_AT).remove(KEY_LAST_URGENT_SMS_AT).apply()
        wakeUp.cancel()
        notificationHelper.cancelAllAlerts()
    }

    /**
     * Auditoria 28 (S0): a zona "Sem sinal" só era avaliada quando chegava uma leitura marcada como
     * velha — o que só acontece no modo nuvem. Com sensor local (Bluetooth), seguidor ou servidor fora
     * do ar, quando os dados paravam de chegar nada chamava o alerta configurado em Ajustes › Alertas.
     * O serviço chama isto a cada minuto com a leitura mais nova que houver. [warmingUp]: sensor novo
     * nos minutos de aquecimento, quando o silêncio é esperado (mesma regra da tela inicial).
     */
    fun evaluateStaleness(latest: GlucoseReading?, warmingUp: Boolean, nowMs: Long = clock()) {
        scope.launch { checkNow(latest, warmingUp, nowMs) }
    }

    /**
     * Confere tudo o que tem hora: fim da soneca e do silêncio noturno, repetição, ligação e "Sem sinal". Chamado pelo serviço a
     * cada minuto e pelo despertador do Android ([AlertWakeUp]), que funciona com o celular dormindo. O despertador tem
     * prazo, e quem espera pode desistir, mas a conferência vai até o fim: cortada depois de anotar a faixa e antes de
     * avisar, a baixa constaria como avisada e não tocaria mais.
     */
    suspend fun checkNow(latest: GlucoseReading?, warmingUp: Boolean, nowMs: Long = clock()) =
        scope.async { check(latest, warmingUp, nowMs) }.await()

    private suspend fun check(latest: GlucoseReading?, warmingUp: Boolean, nowMs: Long) {
        if (com.gluview.app.demo.DemoMode.isRuntime) return
        snoozeRestored.join()
        mutex.withLock {
            // Sensor esquecido e nenhum no lugar: não há de onde vir sinal.
            val known = latest?.takeUnless { isFromForgottenSensor(it) && !signalLoss.expectsReadings() }
            known?.let(::noteNewest)
            runDue()
            if (known != null && !warmingUp) {
                val value = byValue(known)
                // Baixa que ainda não passou por aqui. Num processo novo no meio dela (o Android encerrou o anterior), a
                // repetição e a ligação marcadas se perderam, e a baixa guardada passava direto para "Sem sinal".
                if (isUnseen(value) && value.zone in AlertRules.LOW_ZONES && AlertRules.heldLowStillValid(value, nowMs) &&
                    !isFromForgottenSensor(known)) evaluateDelivered(known)
                if (lastZone != GlucoseZone.STALE &&
                    AlertRules.isWithoutSignal(newestReadingMs, nowMs, preferences.sensorNoSignalMin.first())) {
                    noteLow(value)
                    evaluateInternal(known.copy(zone = GlucoseZone.STALE, isStale = true))
                }
            }
            scheduleNext()
        }
    }

    /**
     * Dispara o que já venceu. Pode ser chamado quantas vezes for: cada prazo vale uma vez. Com o [mutex] na mão.
     * Os interruptores são relidos aqui: quem desligou depois que a baixa começou não quer o que estava marcado.
     */
    private suspend fun runDue() {
        afterSilence()
        callDueMs?.let { due ->
            if (clock() < due) return@let
            callDueMs = null
            // De 54 para 56 a baixa não passou: a contagem começou na urgente e vale enquanto for baixa.
            if (AlertRules.LOW_ZONES.none(::stillActive)) return@let
            lastCallMs = clock()
            // Só o interruptor dela: há quem desligue os avisos deste celular e conte com a ligação.
            if (preferences.callAlertEnabled.first()) makeCall()
            else appLogger.usage("ALERT", "Ligação marcada não feita: foi desligada nos Ajustes")
        }
        reAlarm?.let { r ->
            if (clock() < r.dueMs) return@let
            // Os tipos ligados na faixa são relidos em [fireZoneAlert]: com todos desligados, nada toca.
            if (!stillActive(r.zone) || !preferences.reAlarmEnabled.first()) { reAlarm = null; return@let }
            r.dueMs = clock() + r.everyMs
            val current = glucoseRepository.currentReading.value
                ?.takeIf { it.zone == r.zone && it.epochMs >= r.reading.epochMs } ?: r.reading
            fireZoneAlert(current, r.zone)
        }
        staleReAlarm?.let { r ->
            if (clock() < r.dueMs) return@let
            if (lastZone != GlucoseZone.STALE || !preferences.reAlarmEnabled.first()) { staleReAlarm = null; return@let }
            r.dueMs = clock() + r.everyMs
            // A baixa sem sinal deixou de valer (duas horas): o "Sem sinal" passa a ser o único aviso.
            val besideLow = AlertRules.LOW_ZONES.any(::stillActive)
            if (!besideLow) notificationHelper.cancelAllAlerts()
            fireZoneAlert(r.reading, GlucoseZone.STALE, besideLow = besideLow)
        }
    }

    /** Marca o próximo prazo: aqui dentro (celular acordado) e no despertador do Android (dormindo). */
    private suspend fun scheduleNext() {
        timerJob?.cancel()
        // Nenhuma leitura conhecida (processo novo, saiu da conta, esqueceu o sensor): não há o que avisar nem no
        // fim da soneca ou do silêncio. O despertador fica como está: num processo novo, ainda vale o que o anterior marcou.
        if (newestReadingMs <= 0L) return
        val now = clock()
        val timed = listOfNotNull(silencedUntil.takeIf { snoozePending }, quietEndMs(now), callDueMs, reAlarm?.dueMs, staleReAlarm?.dueMs).minOrNull()
        timerJob = timed?.let { due ->
            scope.launch {
                delay((due - now).coerceAtLeast(0L))
                // Outra tarefa: remarcar cancela esta, e o que venceu não pode parar no meio.
                scope.launch { mutex.withLock { runDue(); scheduleNext() } }
            }
        }
        val next = listOfNotNull(timed, staleDueMs(now)).minOrNull()
        if (next != null) wakeUp.at(next) else wakeUp.cancel()
    }

    /**
     * Datada no futuro conta como da hora em que apareceu: senão o "Sem sinal" só valeria quando a data chegasse.
     * A do sensor esquecido também: o sensor novo tem o prazo inteiro para mandar a primeira leitura.
     * A mesma leitura não renova essa hora a cada conferência. Se o relógio do celular voltou, conta de agora.
     */
    private fun noteNewest(reading: GlucoseReading) {
        val now = clock()
        if (reading.epochMs != newestDatedMs) {
            newestDatedMs = reading.epochMs
            newestReadingMs = maxOf(newestReadingMs, if (isFromForgottenSensor(reading)) now else minOf(reading.epochMs, now))
        }
        newestReadingMs = minOf(newestReadingMs, now)
    }

    /** Hora de [reading] para contar a idade: a da mais nova é a corrigida por [noteNewest]. */
    private fun measuredMs(reading: GlucoseReading): Long =
        if (reading.epochMs == newestDatedMs) newestReadingMs else reading.epochMs

    /** Quando a leitura mais nova vira "Sem sinal"; null se esse aviso não tocaria nada. */
    private suspend fun staleDueMs(now: Long): Long? {
        if (newestReadingMs <= 0L || lastZone == GlucoseZone.STALE) return null
        if (!anyAlertOn(listOf(GlucoseZone.STALE))) return null
        val due = newestReadingMs + TimeUnit.MINUTES.toMillis(preferences.sensorNoSignalMin.first().toLong())
        // Já passou e não avisou: é aquecimento do sensor. Confere de novo daqui a pouco.
        return if (due > now) due else now + TimeUnit.MINUTES.toMillis(STALE_RECHECK_MIN)
    }

    /** Algum aviso deste celular está ligado em alguma das [bands]. */
    private suspend fun anyAlertOn(bands: List<GlucoseZone>): Boolean =
        bands.any { band -> AlarmHealth.PHONE_ALERT_TYPES.any { preferences.isAlertEnabled(band, it) } }

    fun silenceFor(hours: Int) = silenceForMinutes(hours * 60)

    fun silenceForMinutes(minutes: Int) {
        val until = clock() + TimeUnit.MINUTES.toMillis(minutes.toLong())
        silencedUntil = until
        snoozePending = true
        wearables.silenceUntil(until)
        scope.launch { runCatching { preferences.saveAlertSilencedUntilMs(until) } }
        scope.launch { mutex.withLock { scheduleNext() } }
    }

    /**
     * Fim da soneca, pelo tempo ou porque a pessoa cancelou, ou do silêncio noturno que calou um aviso: se a
     * glicemia continua fora da faixa, o alerta toca agora. Antes a baixa que começava ali nunca tocava: a zona
     * já constava como avisada quando o silêncio acabava. Respeita os tipos ligados em cada faixa e a opção
     * "Avisar no fim da soneca e do silêncio noturno". Chamar com o [mutex] na mão.
     */
    private suspend fun afterSilence() {
        if (isSilenced()) return
        val quietOver = quietPending && !isInQuietPeriod()
        if (!snoozePending && !quietOver) return
        snoozePending = false
        quietPending = false
        if (!preferences.alertAfterSnooze.first()) return
        val low = heldLow?.takeIf { AlertRules.heldLowStillValid(it, clock()) }
        if (low != null) fireZoneAlert(low, low.zone)
        val zone = lastZone ?: return
        val reading = lastReading ?: return
        if (zone == GlucoseZone.NORMAL) return
        // Leitura velha sem o "sem sinal" avaliado ainda: quem avisa é ele, no próximo minuto. A baixa
        // é a exceção: com a opção de manter o alarme sem sinal, ela toca com a idade da leitura.
        if (zone != GlucoseZone.STALE && isOld(reading) &&
            !(zone in AlertRules.LOW_ZONES && preferences.keepLowAlarmWithoutSignal.first())) return
        appLogger.usage("ALERT", if (quietOver) "Fim do silencio noturno com a glicemia fora da faixa"
                                 else "Fim da soneca com a glicemia fora da faixa", mapOf("zona" to zone.name))
        // A repetição conta deste aviso: sem isto as duas podiam tocar com segundos de diferença.
        reAlarm?.let { it.dueMs = maxOf(it.dueMs, clock() + it.everyMs) }
        fireZoneAlert(reading, zone, besideLow = low != null)
    }

    private suspend fun isOld(reading: GlucoseReading): Boolean =
        AlertRules.isWithoutSignal(measuredMs(reading), clock(), preferences.sensorNoSignalMin.first())

    /**
     * Alarme de teste, igual ao de verdade (mesmo canal e som), depois de [delaySec] segundos: dá tempo
     * de apagar a tela. Para sozinho em 30 s. Não entra no histórico nem respeita a soneca.
     */
    fun testAlarm(delaySec: Int) {
        scope.launch {
            delay(TimeUnit.SECONDS.toMillis(delaySec.toLong()))
            notificationHelper.showAlertNotification(
                str(R.string.alarm_health_test_title), str(R.string.alarm_health_test_body),
                NotificationHelper.CHANNEL_ALARM, NotificationHelper.NOTIF_ID_ALARM_TEST, timeoutMs = 30_000L)
            appLogger.usage("ALERT", "Alarme de teste")
        }
    }

    fun isSilenced() = clock() < silencedUntil

    /** Num processo que acabou de nascer, espera a soneca guardada: antes dela [isSilenced] diria que não há nenhuma. */
    suspend fun awaitSnooze() = snoozeRestored.join()

    /** Bloco rápido: silencia por [hours], ou cancela a soneca que houver. */
    fun toggleSilence(hours: Int): Job = scope.launch {
        awaitSnooze()
        if (isSilenced()) clearSilence() else silenceFor(hours)
    }

    fun clearSilence() {
        silencedUntil = 0L
        wearables.clearSilence()
        scope.launch { runCatching { preferences.saveAlertSilencedUntilMs(0L) } }
        scope.launch { mutex.withLock { afterSilence(); scheduleNext() } }
    }

    // ── Lógica central ────────────────────────────────────────────────────────

    private suspend fun evaluateDelivered(reading: GlucoseReading) {
        if (isMarkedOld(reading)) evaluateMarkedOld(byValue(reading)) else evaluateInternal(reading)
    }

    /**
     * A nuvem marca como "Sem sinal" a leitura de mais de 15 minutos, e com isso some a faixa do número. Só a da
     * própria pessoa vem assim: a de quem é seguido chega com a hora e a faixa dos limites dele.
     */
    private fun isMarkedOld(reading: GlucoseReading) = reading.zone == GlucoseZone.STALE && reading.patientId == null

    private suspend fun byValue(reading: GlucoseReading): GlucoseReading =
        if (!isMarkedOld(reading)) reading
        else reading.copy(zone = preferences.glucoseThresholds.first().classify(reading.sgvMgDl, reading.arrow,
            uncalibratedMgDl = reading.uncalibratedMgDl), isStale = false)

    /**
     * O "Sem sinal" da leitura marcada vale como sempre, mas antes dele vem o que o número diz da baixa: a que este
     * celular ainda não viu (estava sem internet, ou o Android tinha encerrado o app) toca, e a que já passou para.
     * Só na primeira vez de cada leitura: a consulta devolve a mesma a cada poucos minutos.
     */
    private suspend fun evaluateMarkedOld(reading: GlucoseReading) {
        lastReading?.let { if (it.patientId != reading.patientId) forgetSubject() }
        if (isUnseen(reading)) when {
            lastZone == GlucoseZone.STALE -> onLateReading(reading)
            reading.zone != lastZone && warnsOfLow(reading) && preferences.keepLowAlarmWithoutSignal.first() -> evaluateInternal(reading)
            else -> noteLow(reading)
        }
        evaluateInternal(reading.copy(zone = GlucoseZone.STALE, isStale = true))
    }

    /** Antes do "Sem sinal": se a leitura mais nova já não é baixa, a baixa anterior não segue tocando ao lado dele. */
    private fun noteLow(reading: GlucoseReading) {
        if (isUnseen(reading)) lastLowReading = reading.takeIf { it.zone in AlertRules.LOW_ZONES }
    }

    private suspend fun evaluateInternal(reading: GlucoseReading) {
        val zone = reading.zone

        // Leitura de outra pessoa: a baixa de uma não pode passar por "já avisada" na outra.
        lastReading?.let { if (it.patientId != reading.patientId) forgetSubject() }

        // Leitura velha não tira o "Sem sinal": a nuvem devolve a mesma última leitura a cada
        // consulta e, sem isto, o alerta apagava e voltava a tocar a cada minuto. Só uma leitura
        // nova (mais nova que o limite de Ajustes › Sensor) encerra o "Sem sinal".
        if (lastZone == GlucoseZone.STALE && zone != GlucoseZone.STALE && isOld(reading)) {
            if (isUnseen(reading)) onLateReading(reading)
            afterSilence()
            return
        }

        // Ao abrir, o app repõe a última leitura guardada: a de horas atrás tocava como se fosse de agora. Fora do
        // prazo do "Sem sinal", quem avisa é ele; só a baixa ainda toca, pelo tempo que ela já vale sem sinal.
        if (zone != GlucoseZone.STALE && isOld(reading) && !(zone in AlertRules.LOW_ZONES &&
                AlertRules.heldLowStillValid(reading, clock()) && preferences.keepLowAlarmWithoutSignal.first())) {
            noteNewest(reading)
            afterSilence()
            return
        }

        // Mais de duas horas sem ver a baixa e ela segue: conta como baixa nova, e toca. É o caso do celular que
        // dormiu sem sinal e nem chegou a marcar "Sem sinal" (com ele, quem decide é [changeZone]).
        if (zone == lastZone && zone in AlertRules.LOW_ZONES && AlertRules.heldLowStillValid(reading, clock()) &&
            lastLowReading?.let { AlertRules.heldLowStillValid(it, clock()) } == false) lastZone = null

        val unseen = isUnseen(reading)
        lastReading = reading
        noteNewest(reading)
        if (zone in AlertRules.LOW_ZONES) lastLowReading = reading
        if (zone != lastZone) {
            changeZone(reading, zone)
            // A entrada na zona já avisou (ou não havia o que avisar): nada fica devendo da soneca.
            if (!isSilenced()) snoozePending = false
        } else {
            // Já baixo e começou a despencar: avisa uma vez, pelos tipos ligados em "Queda rápida".
            if (zone in AlertRules.LOW_ZONES && !fastDropAlerted && AlertRules.isFastDrop(reading.arrow)) {
                fastDropAlerted = true
                fireZoneAlert(reading, zone, bands = listOf(GlucoseZone.QUICK_DROP))
            } else if (unseen && zone != GlucoseZone.NORMAL && zone != GlucoseZone.STALE) {
                // O aviso que está na tela segue com o valor de agora, sem tocar de novo nem calar o alarme.
                notificationHelper.updateShownAlert(alertTitle(reading, zone), buildMessage(reading, zone))
            }
            afterSilence()
        }

        // S14 — preditivo: roda em toda leitura NORMAL, depois da troca de zona (antes rodava antes,
        // e a volta para NORMAL apagava a previsão que acabara de ser mostrada).
        if (zone == GlucoseZone.NORMAL) checkPredictive(reading) else predictiveActive = false
    }

    private suspend fun changeZone(reading: GlucoseReading, zone: GlucoseZone) {
        val previous = lastZone
        lastZone = zone

        // O sinal caiu durante uma baixa: a glicemia não melhorou, só deixou de ser vista. O alarme, a
        // repetição e a ligação da baixa continuam; o "sem sinal" entra ao lado, sem tomar o lugar.
        val low = lastLowReading
        if (zone == GlucoseZone.STALE && previous in AlertRules.LOW_ZONES && low != null &&
            preferences.keepLowAlarmWithoutSignal.first()) {
            heldLow = low
            staleReAlarm = newReAlarm(zone, reading)
            fireZoneAlert(reading, zone, besideLow = true)
            return
        }

        val held = heldLow
        heldLow = null
        staleReAlarm = null
        if (held != null) {
            notificationHelper.cancelStaleBesideLow()
            // O sinal voltou e segue na mesma baixa: o alarme que já vale continua, sem recomeçar. Se o sinal
            // sumiu por tempo demais, ele já tinha parado de valer: a baixa toca, repete e liga de novo.
            if (held.zone == zone && AlertRules.heldLowStillValid(held, clock())) return
        }
        enterZone(reading)
    }

    private suspend fun enterZone(reading: GlucoseReading) {
        reAlarm = null
        staleReAlarm = null
        quietPending = false
        // Oscilar entre baixa urgente e baixa não é melhora: o prazo da ligação só cai quando a baixa passa.
        if (reading.zone !in AlertRules.LOW_ZONES) { callDueMs = null; lastCallMs = 0L }
        // O alarme da zona anterior para de tocar (o de alarme toca até ser atendido): sair de
        // "baixa urgente" para "baixa" não pode deixar o som da urgente tocando.
        notificationHelper.cancelAllAlerts()
        fastDropAlerted = AlertRules.isFastDrop(reading.arrow)
        if (reading.zone != GlucoseZone.NORMAL) onZoneEntered(reading, reading.zone)
    }

    /** Mais nova que a última avaliada desta pessoa. */
    private fun isUnseen(reading: GlucoseReading): Boolean =
        lastReading?.let { it.patientId == reading.patientId && it.epochMs >= reading.epochMs } != true

    /**
     * Leitura nova que já chega fora do prazo do "Sem sinal" (nuvem atrasada, relógio do celular adiantado). Ele
     * continua valendo, mas a baixa não pode passar calada: toca, repete e liga uma vez por baixa, como a que
     * perdeu o sinal no meio. Quando uma leitura mais nova mostra que passou, o "Sem sinal" volta ao lugar dela.
     */
    private suspend fun onLateReading(reading: GlucoseReading) {
        noteNewest(reading)
        val stale = reading.copy(zone = GlucoseZone.STALE, isStale = true)
        lastReading = stale
        // A idade que vem da nuvem é arredondada ao minuto: a mesma baixa, ao completar duas horas, não "passou".
        if (reading.zone in AlertRules.LOW_ZONES && !AlertRules.heldLowStillValid(reading, clock())) return
        val before = heldLow?.takeIf { warnsOfLow(it) }
        val low = reading.takeIf { warnsOfLow(it) && preferences.keepLowAlarmWithoutSignal.first() }
        heldLow = low
        if (low != null) lastLowReading = low
        if (low?.zone == before?.zone) return
        enterZone(low ?: stale)
        if (!isSilenced()) snoozePending = false
    }

    /** Baixa que ainda vale sem sinal e tem algo ligado. Com tudo desligado nela, o "Sem sinal" fica como está. */
    private suspend fun warnsOfLow(reading: GlucoseReading): Boolean =
        reading.zone in AlertRules.LOW_ZONES && AlertRules.heldLowStillValid(reading, clock()) &&
            (anyAlertOn(AlertRules.bandsFor(reading.zone, reading.arrow)) ||
                preferences.callAlertEnabled.first() || preferences.smsAlertEnabled.first())

    /** [zone] ainda é a zona de agora, ou a baixa que segue valendo sem sinal. */
    private fun stillActive(zone: GlucoseZone): Boolean =
        lastZone == zone || heldLow?.let { it.zone == zone && AlertRules.heldLowStillValid(it, clock()) } == true

    private suspend fun onZoneEntered(reading: GlucoseReading, zone: GlucoseZone) {
        // Repetição e ligação são marcadas antes de tudo: nada do que o primeiro aviso faz pode impedi-las.
        // S14 — re-alarme: a tela promete "re-alarmar se não resolvido" a cada intervalo. Antes tocava
        // uma vez só e repetia o valor de quando a zona começou.
        reAlarm = newReAlarm(zone, reading)

        // S16 — agenda ligação em hipo urgente
        if (zone == GlucoseZone.URGENT_LOW && callDueMs == null && preferences.callAlertEnabled.first() &&
            !AlertRules.isRecent(lastCallMs, clock(), AlertRules.CALL_MIN_GAP_MIN)) {
            callDueMs = clock() + TimeUnit.MINUTES.toMillis(preferences.callAlertDelay.first().toLong())
        }

        fireZoneAlert(reading, zone)

        // S17 — envia SMS em hipo (urgente ou simples)
        if ((zone == GlucoseZone.URGENT_LOW || zone == GlucoseZone.LOW)
            && preferences.smsAlertEnabled.first()) {
            sendSms(reading, urgent = zone == GlucoseZone.URGENT_LOW)
        }
    }

    private suspend fun newReAlarm(zone: GlucoseZone, reading: GlucoseReading): ReAlarm? {
        if (!preferences.reAlarmEnabled.first()) return null
        val everyMs = TimeUnit.MINUTES.toMillis(preferences.reAlarmInterval.first().coerceAtLeast(1).toLong())
        return ReAlarm(zone, reading, everyMs, clock() + everyMs)
    }

    // ── Disparo por zona ──────────────────────────────────────────────────────

    /**
     * [bands]: as faixas cujos tipos ligados valem para este alerta (ver [AlertRules.bandsFor]).
     * [besideLow]: "sem sinal" ao lado de uma baixa que segue alarmando — não substitui o alarme dela.
     */
    private suspend fun fireZoneAlert(
        reading: GlucoseReading,
        zone: GlucoseZone,
        bands: List<GlucoseZone> = AlertRules.bandsFor(zone, reading.arrow),
        besideLow: Boolean = false
    ) {
        suspend fun on(type: AlertType) = bands.any { preferences.isAlertEnabled(it, type) }
        val fastDrop = isFastDropIn(zone, reading)
        val title   = alertTitle(reading, zone)
        val message = buildMessage(reading, zone)
        val silenced = isSilenced()
        val quiet    = isInQuietPeriod()

        /** O que foi publicado, do mais alto para o mais baixo. */
        val posted = mutableListOf<AlarmChannel>()

        // PT-5 — Não Perturbe: a escolha da faixa (furar ou respeitar; vibrar ou não) decide; o
        // Android decide se o canal de furar pode mesmo ignorar o DND (sem acesso, não finge).
        val dndState = notificationHelper.currentDndState()
        val wantsBypass = on(AlertType.DND)
        val decision = DndPolicy.decide(
            dnd              = dndState,
            wantsBypass      = wantsBypass,
            vibrateWhenQuiet = on(AlertType.DND_VIBRATE),
            bypassReady      = dndState.active && wantsBypass && notificationHelper.dndBypassReady(),
            alarmsAllowed    = dndState == DndState.PRIORITY && notificationHelper.dndAllowsAlarms(),
            alarmOn          = on(AlertType.ALARM)
        )

        // Cada tipo é independente — todos os habilitados disparam
        if (!silenced && decision.postBypassChannel) {
            notificationHelper.showAlertNotification(title, message, NotificationHelper.CHANNEL_DND,
                if (besideLow) NotificationHelper.NOTIF_ID_STALE_BESIDE_DND else NotificationHelper.NOTIF_ID_ALERT_DND)
            posted += AlarmChannel.DND
        }
        if (!silenced && on(AlertType.ALARM)) {
            notificationHelper.showAlertNotification(title, message, NotificationHelper.CHANNEL_ALARM,
                if (besideLow) NotificationHelper.NOTIF_ID_STALE_BESIDE_ALARM else NotificationHelper.NOTIF_ID_ALERT_ALARM)
            posted += AlarmChannel.ALARM
        }
        if (!silenced && !quiet && on(AlertType.NOTIFICATION)) {
            notificationHelper.showAlertNotification(title, message, NotificationHelper.CHANNEL_ALERT,
                if (besideLow) NotificationHelper.NOTIF_ID_STALE_BESIDE_NOTIFICATION else NotificationHelper.NOTIF_ID_ALERT_NOTIFICATION)
            posted += AlarmChannel.ALERT
        }
        if (posted.isNotEmpty() && decision.vibrate) notificationHelper.vibrateAlert()

        if (posted.isEmpty()) {
            // Calado pelo silêncio noturno: fica no histórico (uma vez, não a cada repetição) e é conferido no fim dele.
            if (!silenced && quiet && !besideLow && !quietPending && on(AlertType.NOTIFICATION)) {
                quietPending = true
                logAlert(reading, zone.name, LOG_QUIET)
            }
            return
        }
        quietPending = false

        // F7.1: também no pulso/relógio (Huami, Xiaomi, Wear OS, Garmin, Zepp), cada um com a vibração
        // escolhida para esta zona — em paralelo, nunca atrasa o alerta acima.
        wearables.alert(zone.wearableKind(), title, message,
            alsoAs = GlucoseZone.QUICK_DROP.wearableKind().takeIf { fastDrop })

        if (decision.outcome != DndOutcome.NORMAL) {
            appLogger.usage("ALERT", "Alerta com Não Perturbe ligado",
                mapOf("zona" to zone.name, "dnd" to dndState.name, "resultado" to decision.outcome.name))
        }

        // S15 — TTS, no idioma e na unidade do app (antes sempre "Glicemia N" em português e mg/dL).
        if (preferences.ttsEnabled.first()) {
            speak(if (zone == GlucoseZone.STALE) title
                  else listOfNotNull(str(R.string.alert_tts, spokenValue(reading), title), lowWithoutCalibration(reading),
                      // A baixa que segue sem sinal não pode soar como medida agora.
                      if (isOld(reading)) str(R.string.alert_held_low_age, ageMinutes(reading)) else null).joinToString(". "))
        }

        // S18 — log no Room. Com o Não Perturbe ligado, o histórico diz o que aconteceu de fato
        // (tocou furando, só vibrou, ficou mudo por escolha, ou não conseguiu furar).
        logAlert(reading, zone.name, shownAs(posted) { decision.outcome.logType ?: it.type.name.lowercase() })

        // IFTTT — à parte: a internet lenta não pode segurar o próximo alarme.
        scope.launch {
            for (band in bands) if (runCatching { iftttClient.triggerZone(band, reading) }.getOrDefault(false) == false) logIftttFailure(band.name)
        }
    }

    private fun logIftttFailure(event: String) =
        appLogger.error("ALERT", "Aviso ao IFTTT nao enviado: sem internet ou chave recusada", mapOf("evento" to event))

    private fun isFastDropIn(zone: GlucoseZone, reading: GlucoseReading) =
        zone in AlertRules.LOW_ZONES && AlertRules.isFastDrop(reading.arrow)

    private suspend fun alertTitle(reading: GlucoseReading, zone: GlucoseZone): String = withSubject(
        if (isFastDropIn(zone, reading)) "${zoneTitle(zone)} · ${zoneTitle(GlucoseZone.QUICK_DROP)}" else zoneTitle(zone), reading)

    /** O histórico diz o que apareceu de fato: canal ou app bloqueado nos ajustes do Android não mostra nada. */
    private fun shownAs(posted: List<AlarmChannel>, type: (AlarmChannel) -> String): String =
        posted.takeIf { notificationHelper.notificationsEnabled() }
            ?.firstOrNull { notificationHelper.channelSound(it) != ChannelSound.BLOCKED }?.let(type) ?: LOG_BLOCKED

    // No modo seguidor o histórico diz de quem era a glicemia (podem ser várias pessoas).
    private suspend fun logAlert(reading: GlucoseReading, zone: String, type: String) = logAlert(AlertLogEntity(
        sgvMgDl = reading.sgvMgDl, zone = zone, alertType = type, title = reading.patientName, message = reading.rangeMark?.label))

    /** Histórico de alertas. Sem espaço no celular o banco recusa, e isso não pode parar o alarme. */
    private suspend fun logAlert(entry: AlertLogEntity) {
        runCatching { alertLogDao.insert(entry) }.onFailure { e ->
            if (e is CancellationException) throw e
            appLogger.error("ALERT", "Alerta não gravado no histórico", mapOf("zona" to entry.zone.orEmpty(), "erro" to e.javaClass.simpleName))
        }
    }

    // ── S14 — Alerta preditivo ────────────────────────────────────────────────

    private suspend fun checkPredictive(reading: GlucoseReading) {
        if (!preferences.predictiveEnabled.first()) { predictiveActive = false; predictivePending = false; return }
        // A conta usa o histórico do banco, que é só do próprio usuário: no modo seguidor não há previsão.
        if (reading.patientId != null) return
        val thresholdMin = preferences.predictiveMinutes.first()
        val now = clock()

        val recent = glucoseRepository.getRecentReadings(now - TimeUnit.MINUTES.toMillis(AlertRules.PREDICTIVE_WINDOW_MIN)).filter { !it.unreliable }
        val ratePerMin = AlertRules.slopePerMin(com.gluview.therapy.Calibration.trendSeries(recent.map { it.trendPoint() }))
        // Até o limite "Urgente baixo" do usuário (L2; antes 55 fixo).
        val urgentLow = preferences.glucoseThresholds.first().urgentLow
        val minutesToHypo = AlertRules.minutesToReach(reading.sgvMgDl, urgentLow, ratePerMin)
        if (ratePerMin == null || minutesToHypo == null || minutesToHypo !in 1..thresholdMin) {
            predictiveActive = false
            predictivePending = false
            return
        }
        // Um aviso por episódio de queda, e nunca dois em menos de 30 min (a previsão oscila).
        if (!predictiveActive) {
            predictiveActive = true
            if (now - lastPredictiveAtMs < TimeUnit.MINUTES.toMillis(AlertRules.PREDICTIVE_COOLDOWN_MIN)) return
            lastPredictiveAtMs = now
            predictivePending = true
            scope.launch {
                if (runCatching { iftttClient.triggerPredictive(reading, minutesToHypo) }.getOrDefault(false) == false) logIftttFailure("PREDICTIVE")
            }
        }
        if (!predictivePending) return
        // Soneca vale também para a previsão (antes só o relógio respeitava). Se ela acabar com a queda
        // ainda acontecendo, o aviso sai na leitura seguinte — a não ser que a pessoa não queira.
        if (isSilenced()) {
            if (!preferences.alertAfterSnooze.first()) predictivePending = false
            return
        }
        predictivePending = false

        val unit = unit()
        val rate = if (unit == GlucoseUnit.MMOL_L) String.format(Locale.getDefault(), "%.2f", -ratePerMin / 18.0)
                   else String.format(Locale.getDefault(), "%.1f", -ratePerMin)
        val title = withSubject(str(R.string.alert_predictive_title, minutesToHypo), reading)
        val msg = str(R.string.alert_predictive_body,
            AlertRules.valueText(unit, reading.sgvMgDl, reading.arrow, 0, reading.rangeMark), rate, unit.label)
        notificationHelper.showAlertNotification(
            title   = title,
            message = msg,
            channel = NotificationHelper.CHANNEL_ALARM,
            notifId = NotificationHelper.NOTIF_ID_PREDICTIVE
        )
        wearables.alert(com.gluview.wearables.core.WearableAlertKind.PREDICTIVE, title, msg)
        logAlert(reading, "PREDICTIVE", shownAs(listOf(AlarmChannel.ALARM)) { it.type.name.lowercase() })
    }

    // ── S16 — Ligação ─────────────────────────────────────────────────────────

    /**
     * Pelo serviço de telefonia do Android, e não abrindo a tela de discagem: com o app em segundo plano
     * o Android barra a abertura de telas sem avisar, e a ligação não saía. O que der errado fica no log,
     * e o que falta (número ou permissão) aparece na Saúde dos alarmes.
     */
    private suspend fun makeCall() {
        val phone = preferences.callAlertPhone.first().trim()
        if (phone.isBlank()) { appLogger.error("ALERT", "Ligação de alerta não feita: sem número"); return }
        if (context.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            appLogger.error("ALERT", "Ligação de alerta não feita: sem permissão CALL_PHONE")
            return
        }
        val number = Uri.fromParts("tel", phone, null)
        runCatching { requireNotNull(context.getSystemService(TelecomManager::class.java)).placeCall(number, Bundle()) }
            .onSuccess { appLogger.usage("ALERT", "Ligação de alerta pedida ao Android") }
            .onFailure { e ->
                appLogger.error("ALERT", "Telefonia recusou a ligação; tentando pela tela de discagem", mapOf("erro" to e.javaClass.simpleName))
                runCatching { context.startActivity(Intent(Intent.ACTION_CALL, number).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { appLogger.error("ALERT", "Ligação de alerta falhou", mapOf("erro" to it.javaClass.simpleName)) }
            }
    }

    // ── S17 — SMS ─────────────────────────────────────────────────────────────

    /** Como dividir o SMS longo (o simulador dos testes não sabe). */
    internal var smsParts: (SmsManager, String) -> List<String> = { sms, text -> sms.divideMessage(text) }

    /**
     * Um a cada [AlertRules.SMS_MIN_GAP_MIN] minutos, com a hora do último em disco: nem a glicemia que oscila nem o
     * app que reinicia no meio da baixa enchem o familiar de mensagens. Leva a hora da medição.
     */
    private suspend fun sendSms(reading: GlucoseReading, urgent: Boolean) {
        val contact = preferences.smsContact.first()
        if (contact.isBlank()) return
        val now = clock()
        if (!AlertRules.smsDue(urgent, localState.getLong(KEY_LAST_SMS_AT, 0L), localState.getLong(KEY_LAST_URGENT_SMS_AT, 0L), now)) {
            appLogger.usage("ALERT", "SMS não repetido: já saiu um há pouco")
            return
        }
        // O modelo padrão é o mesmo que a tela mostra, no idioma do app ({sgv} segue em mg/dL, como
        // a ajuda da tela explica).
        val template = preferences.smsMessage.first().ifBlank { str(R.string.alertsettings_sms_default_message) }
        val message = withSubject(template
            .replace("{sgv}", reading.rangeMark?.label ?: Math.round(reading.sgvMgDl).toString())
            .replace("{arrow}", reading.arrow), reading) +
            lowWithoutCalibration(reading)?.let { " ($it)" }.orEmpty() +
            if (reading.epochMs > 0L) " " + str(R.string.alert_sms_measured_at, hourText(measuredMs(reading))) else ""
        // Plano OTA (E7) — antes a falta de permissão caía no catch vazio e o SMS de hipo deixava
        // de sair sem nenhum rastro. Uma atualização fora de loja pode revogar SEND_SMS; agora fica
        // registrado (log e verificação pós-atualização mostram na tela Atualizações).
        if (context.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            appLogger.error("ALERT", "SMS de alerta não enviado: sem permissão SEND_SMS")
            return
        }
        try {
            val sms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
            requireNotNull(sms)
            // Com seta ou acento cabem 70 caracteres por mensagem: a longa vai em partes, senão o Android a recusa.
            // Se o Android não souber dividir, tenta inteira: a falha dela aparece no resultado do envio.
            val parts = runCatching { smsParts(sms, message) }
                .onFailure { appLogger.error("ALERT", "SMS não dividido em partes", mapOf("erro" to it.javaClass.simpleName)) }.getOrDefault(listOf(message))
            val result = AlertSmsSentReceiver.intent(context)
            if (parts.size > 1) sms.sendMultipartTextMessage(contact, null, ArrayList(parts), ArrayList(parts.map { result }), null)
            else sms.sendTextMessage(contact, null, message, result, null)
            localState.edit().putLong(KEY_LAST_SMS_AT, now).apply { if (urgent) putLong(KEY_LAST_URGENT_SMS_AT, now) }.commit()
            appLogger.usage("ALERT", "SMS de alerta entregue ao Android", mapOf("partes" to parts.size))
        } catch (e: Exception) {
            appLogger.error("ALERT", "SMS de alerta falhou", mapOf("erro" to e.javaClass.simpleName))
            onSmsResult(sent = false, code = 0)
        }
    }

    /**
     * O Android disse se o SMS saiu (sem sinal, sem crédito, sem chip…). Na falha, a próxima entrada na baixa tenta de
     * novo sem esperar o intervalo, e a Saúde dos alarmes e a tela inicial mostram até um SMS sair.
     */
    fun onSmsResult(sent: Boolean, code: Int) {
        if (sent) appLogger.usage("ALERT", "SMS de alerta enviado")
        else appLogger.error("ALERT", "O Android não conseguiu enviar o SMS de alerta", mapOf("codigo" to code))
        localState.edit().putBoolean(KEY_SMS_FAILED, !sent)
            .apply { if (!sent) remove(KEY_LAST_SMS_AT).remove(KEY_LAST_URGENT_SMS_AT) }.commit()
    }

    /** O último SMS de alerta não saiu. */
    val lastSmsFailed: Boolean get() = localState.getBoolean(KEY_SMS_FAILED, false)

    private suspend fun hourText(ms: Long): String =
        android.text.format.DateFormat.getTimeFormat(context.withAppLanguage(preferences.appLanguage.first())).format(java.util.Date(ms))

    // ── S15 — Período de silêncio ─────────────────────────────────────────────

    private suspend fun quietHours(): QuietHours? =
        if (preferences.quietPeriodEnabled.first()) QuietHours(preferences.quietStartHour.first(), preferences.quietEndHour.first()) else null

    private suspend fun isInQuietPeriod(): Boolean = quietHours()?.contains(clock()) == true

    /** Quando conferir o aviso que o silêncio noturno calou; null se não há o que conferir. */
    private suspend fun quietEndMs(now: Long): Long? {
        // Com soneca, é o fim dela que confere.
        if (!quietPending || isSilenced() || !preferences.alertAfterSnooze.first()) return null
        return quietHours()?.takeIf { it.contains(now) }?.endAfter(now) ?: now
    }

    // ── S15 — TTS ─────────────────────────────────────────────────────────────

    private suspend fun speak(text: String) {
        val locale = ttsLocale(preferences.appLanguage.first())
        fun say(engine: TextToSpeech) {
            val ok = engine.setLanguage(locale)
            if (ok < TextToSpeech.LANG_AVAILABLE) engine.setLanguage(Locale(locale.language))
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "gv")
        }
        val current = tts
        if (current == null) {
            var failed = false
            val engine = TextToSpeech(context) { status ->
                ttsReady = status == TextToSpeech.SUCCESS
                // A voz que não subiu agora (motor atualizando, celular ligando) é tentada de novo no próximo alerta.
                if (ttsReady) tts?.let(::say) else { failed = true; tts = null }
            }
            // Sem nenhum motor de voz, o aviso de falha chega antes de o construtor voltar.
            if (failed) runCatching { engine.shutdown() } else tts = engine
        } else if (ttsReady) {
            say(current)
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private suspend fun str(@StringRes id: Int, vararg args: Any): String =
        context.withAppLanguage(preferences.appLanguage.first()).getString(id, *args)

    private suspend fun unit(): GlucoseUnit = GlucoseUnit.fromString(preferences.glucoseUnit.first())

    /** De quem é a glicemia, no modo seguidor (null = da própria pessoa). */
    private fun withSubject(text: String, reading: GlucoseReading): String =
        reading.patientName?.let { "$it · $text" } ?: text

    private suspend fun spokenValue(reading: GlucoseReading): String = when (reading.rangeMark) {
        SensorRangeMark.LO -> str(R.string.glucose_lo_spoken)
        SensorRangeMark.HI -> str(R.string.glucose_hi_spoken)
        null -> with(unit()) { reading.sgvMgDl.toDisplay() }
    }

    private fun ageMinutes(reading: GlucoseReading): Int =
        if (reading.epochMs > 0) ((clock() - measuredMs(reading)) / 60_000L).toInt() else 0

    private suspend fun buildMessage(reading: GlucoseReading, zone: GlucoseZone): String {
        val ageMin = ageMinutes(reading)
        if (zone == GlucoseZone.STALE) {
            val min = ageMin
            val body = str(R.string.alert_stale_body, min.coerceAtLeast(0))
            // Diz o motivo só quando o app sabe (Bluetooth desligado, sem internet…).
            return signalLoss.cause().textRes?.let { "$body ${str(it)}" } ?: body
        }
        val value = AlertRules.valueText(unit(), reading.sgvMgDl, reading.arrow, reading.delta, reading.rangeMark)
        return listOfNotNull(value, lowWithoutCalibration(reading),
            // Baixa que segue alarmando sem sinal: diz a idade, para o número não passar por atual.
            if (isOld(reading)) str(R.string.alert_held_low_age, ageMin) else null).joinToString(" · ")
    }

    /** "sem a calibração, 50 mg/dL": por que é baixa se o número mostrado não é. */
    private suspend fun lowWithoutCalibration(reading: GlucoseReading): String? =
        reading.sensorValueBehindLow(preferences.glucoseThresholds.first())?.let {
            str(R.string.alert_low_without_calibration, AlertRules.valueText(unit(), it, "", 0))
        }

    private suspend fun zoneTitle(zone: GlucoseZone): String = when (zone) {
        GlucoseZone.URGENT_LOW  -> str(R.string.alert_title_urgent_low)
        GlucoseZone.LOW         -> str(R.string.alert_title_low)
        GlucoseZone.HIGH        -> str(R.string.alert_title_high)
        GlucoseZone.URGENT_HIGH -> str(R.string.alert_title_urgent_high)
        GlucoseZone.STALE       -> str(R.string.alert_title_stale)
        GlucoseZone.QUICK_DROP  -> str(R.string.alert_title_quick_drop)
        GlucoseZone.NORMAL      -> ""
    }

    private companion object {
        const val STALE_RECHECK_MIN = 5L
        /** Tipos do histórico para o alerta que não chegou à pessoa (os do Não perturbe estão em [DndOutcome]). */
        const val LOG_QUIET = "silencio_noturno"
        const val LOG_BLOCKED = "bloqueado"
        /** Folga para o serviço terminar de parar (ver [onReadingStopped]). */
        const val SERVICE_STOP_MS = 2_000L
        const val KEY_FORGOTTEN_AT = "sensor_forgotten_at"
        const val KEY_LAST_SMS_AT = "last_sms_at"
        const val KEY_LAST_URGENT_SMS_AT = "last_urgent_sms_at"
        const val KEY_SMS_FAILED = "sms_failed"
    }
}

/** Voz da fala dos alertas no idioma do app (pt do Brasil, inglês dos EUA, espanhol). */
internal fun ttsLocale(appLanguage: String): Locale = when (appLanguage) {
    "en" -> Locale.forLanguageTag("en-US")
    "es" -> Locale.forLanguageTag("es-US")
    else -> Locale.forLanguageTag("pt-BR")
}

/** F7.1 — zona do GluView → tipo de alerta dos vestíveis (mesmos nomes). */
internal fun GlucoseZone.wearableKind(): com.gluview.wearables.core.WearableAlertKind = when (this) {
    GlucoseZone.URGENT_LOW -> com.gluview.wearables.core.WearableAlertKind.URGENT_LOW
    GlucoseZone.LOW -> com.gluview.wearables.core.WearableAlertKind.LOW
    GlucoseZone.NORMAL -> com.gluview.wearables.core.WearableAlertKind.NORMAL
    GlucoseZone.HIGH -> com.gluview.wearables.core.WearableAlertKind.HIGH
    GlucoseZone.URGENT_HIGH -> com.gluview.wearables.core.WearableAlertKind.URGENT_HIGH
    GlucoseZone.QUICK_DROP -> com.gluview.wearables.core.WearableAlertKind.QUICK_DROP
    GlucoseZone.STALE -> com.gluview.wearables.core.WearableAlertKind.STALE
}
