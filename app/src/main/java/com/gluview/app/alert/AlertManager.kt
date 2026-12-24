package com.gluview.app.alert

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.speech.tts.TextToSpeech
import android.telephony.SmsManager
import androidx.annotation.StringRes
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.dao.AlertLogDao
import com.gluview.app.data.local.entity.AlertLogEntity
import com.gluview.app.data.remote.IftttWebhookClient
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.domain.model.SensorRangeMark
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.util.AppLogger
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.withAppLanguage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Calendar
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
        @ApplicationContext context: Context
    ) : this(notificationHelper, preferences, glucoseRepository, alertLogDao, iftttClient, wearables, appLogger, signalLoss,
        context, CoroutineScope(Dispatchers.IO + SupervisorJob()), System::currentTimeMillis)

    private val mutex  = Mutex()

    @Volatile private var lastZone: GlucoseZone? = null
    @Volatile private var silencedUntil: Long = 0L

    private var reAlarmJob: Job? = null
    private var callJob: Job? = null

    /** Última leitura avaliada e última leitura de baixa (de verdade, não a cópia marcada "sem sinal"). */
    private var lastReading: GlucoseReading? = null
    private var lastLowReading: GlucoseReading? = null

    /** O sinal caiu durante esta baixa e o alarme dela continua (opção "Manter o alarme de baixa sem sinal"). */
    @Volatile private var heldLow: GlucoseReading? = null

    /** Já avisou que está caindo rápido nesta permanência na zona de baixa. */
    private var fastDropAlerted = false

    /** Há uma soneca cujo fim ainda não foi tratado (ver [afterSnooze]). */
    @Volatile private var snoozePending = false
    private var snoozeEndJob: Job? = null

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
    private val snoozeRestored: Job = scope.launch {
        runCatching { preferences.alertSilencedUntilMs.first() }.getOrNull()
            ?.let { saved -> if (saved > silencedUntil) silencedUntil = saved }
        if (isSilenced()) {
            wearables.silenceUntil(silencedUntil)
            snoozePending = true
            scheduleSnoozeEnd(silencedUntil)
        }
    }

    init {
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
            mutex.withLock { evaluateInternal(reading) }
        }
    }

    /**
     * O seguidor passou a acompanhar [patientId] (null = ninguém): a zona, os alarmes tocando e a previsão
     * da pessoa anterior não valem para a nova. A soneca é do celular e fica. Não faz nada se a leitura
     * avaliada já é da pessoa nova.
     */
    fun onSubjectChanged(patientId: String?) {
        scope.launch { mutex.withLock { if (lastReading?.patientId != patientId) forgetSubject() } }
    }

    /** Saiu da conta: nenhum alarme dela continua tocando, e a próxima conta começa do zero. */
    fun onSignedOut() {
        scope.launch { mutex.withLock { forgetSubject() } }
    }

    private fun forgetSubject() {
        lastZone = null
        lastReading = null
        lastLowReading = null
        heldLow = null
        fastDropAlerted = false
        predictiveActive = false
        predictivePending = false
        lastPredictiveAtMs = 0L
        reAlarmJob?.cancel()
        callJob?.cancel()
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
        if (com.gluview.app.demo.DemoMode.isRuntime) return
        scope.launch {
            snoozeRestored.join()
            mutex.withLock {
                // Com o celular dormindo o relógio do delay() para: o fim da soneca também é conferido aqui.
                afterSnooze()
                if (latest == null || warmingUp) return@withLock
                if (lastZone == GlucoseZone.STALE) return@withLock
                if (!AlertRules.isWithoutSignal(latest.epochMs, nowMs, preferences.sensorNoSignalMin.first())) return@withLock
                evaluateInternal(latest.copy(zone = GlucoseZone.STALE, isStale = true))
            }
        }
    }

    fun silenceFor(hours: Int) = silenceForMinutes(hours * 60)

    fun silenceForMinutes(minutes: Int) {
        val until = clock() + TimeUnit.MINUTES.toMillis(minutes.toLong())
        silencedUntil = until
        snoozePending = true
        wearables.silenceUntil(until)
        scope.launch { runCatching { preferences.saveAlertSilencedUntilMs(until) } }
        scheduleSnoozeEnd(until)
    }

    private fun scheduleSnoozeEnd(untilMs: Long) {
        snoozeEndJob?.cancel()
        snoozeEndJob = scope.launch {
            delay((untilMs - clock()).coerceAtLeast(0L))
            mutex.withLock { afterSnooze() }
        }
    }

    /**
     * Fim da soneca, pelo tempo ou porque a pessoa cancelou: se a glicemia continua fora da faixa, o
     * alerta toca agora. Antes a baixa que começava durante a soneca nunca tocava: a zona já constava
     * como avisada quando o silêncio acabava. Respeita os tipos ligados em cada faixa e a opção
     * "Avisar quando a soneca acabar". Chamar com o [mutex] na mão.
     */
    private suspend fun afterSnooze() {
        if (!snoozePending || isSilenced()) return
        snoozePending = false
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
        appLogger.usage("ALERT", "Fim da soneca com a glicemia fora da faixa", mapOf("zona" to zone.name))
        fireZoneAlert(reading, zone, besideLow = low != null)
    }

    private suspend fun isOld(reading: GlucoseReading): Boolean =
        AlertRules.isWithoutSignal(reading.epochMs, clock(), preferences.sensorNoSignalMin.first())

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
    fun clearSilence() {
        silencedUntil = 0L
        snoozeEndJob?.cancel()
        wearables.clearSilence()
        scope.launch { runCatching { preferences.saveAlertSilencedUntilMs(0L) } }
        scope.launch { mutex.withLock { afterSnooze() } }
    }

    // ── Lógica central ────────────────────────────────────────────────────────

    private suspend fun evaluateInternal(reading: GlucoseReading) {
        val zone = reading.zone

        // Leitura de outra pessoa: a baixa de uma não pode passar por "já avisada" na outra.
        lastReading?.let { if (it.patientId != reading.patientId) forgetSubject() }

        // Leitura velha não tira o "Sem sinal": a nuvem devolve a mesma última leitura a cada
        // consulta e, sem isto, o alerta apagava e voltava a tocar a cada minuto. Só uma leitura
        // nova (mais nova que o limite de Ajustes › Sensor) encerra o "Sem sinal".
        if (lastZone == GlucoseZone.STALE && zone != GlucoseZone.STALE && isOld(reading)) {
            afterSnooze()
            return
        }

        lastReading = reading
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
            }
            afterSnooze()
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
            fireZoneAlert(reading, zone, besideLow = true)
            return
        }

        val held = heldLow
        heldLow = null
        if (held != null) {
            notificationHelper.cancelStaleBesideLow()
            // O sinal voltou e segue na mesma baixa: o alarme que já vale continua, sem recomeçar.
            if (held.zone == zone) return
        }

        reAlarmJob?.cancel()
        callJob?.cancel()
        // O alarme da zona anterior para de tocar (o de alarme toca até ser atendido): sair de
        // "baixa urgente" para "baixa" não pode deixar o som da urgente tocando.
        notificationHelper.cancelAllAlerts()
        fastDropAlerted = AlertRules.isFastDrop(reading.arrow)
        if (zone != GlucoseZone.NORMAL) onZoneEntered(reading, zone)
    }

    /** [zone] ainda é a zona de agora, ou a baixa que segue valendo sem sinal. */
    private fun stillActive(zone: GlucoseZone): Boolean =
        lastZone == zone || heldLow?.let { it.zone == zone && AlertRules.heldLowStillValid(it, clock()) } == true

    private suspend fun onZoneEntered(reading: GlucoseReading, zone: GlucoseZone) {
        fireZoneAlert(reading, zone)

        // S14 — re-alarme: a tela promete "re-alarmar se não resolvido" a cada intervalo. Antes tocava
        // uma vez só e repetia o valor de quando a zona começou.
        if (preferences.reAlarmEnabled.first()) {
            val interval = preferences.reAlarmInterval.first().coerceAtLeast(1)
            reAlarmJob = scope.launch {
                while (true) {
                    delay(TimeUnit.MINUTES.toMillis(interval.toLong()))
                    val stillInZone = mutex.withLock {
                        if (!stillActive(zone)) return@withLock false
                        val current = glucoseRepository.currentReading.value
                            ?.takeIf { it.zone == zone && it.epochMs >= reading.epochMs } ?: reading
                        fireZoneAlert(current, zone)
                        true
                    }
                    if (!stillInZone) break
                }
            }
        }

        // S16 — agenda ligação em hipo urgente
        if (zone == GlucoseZone.URGENT_LOW && preferences.callAlertEnabled.first()) {
            val delayMin = preferences.callAlertDelay.first()
            callJob = scope.launch {
                delay(TimeUnit.MINUTES.toMillis(delayMin.toLong()))
                if (stillActive(GlucoseZone.URGENT_LOW)) makeCall()
            }
        }

        // S17 — envia SMS em hipo (urgente ou simples)
        if ((zone == GlucoseZone.URGENT_LOW || zone == GlucoseZone.LOW)
            && preferences.smsAlertEnabled.first()) {
            sendSms(reading)
        }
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
        val fastDrop = zone in AlertRules.LOW_ZONES && AlertRules.isFastDrop(reading.arrow)
        val plainTitle = if (fastDrop) "${zoneTitle(zone)} · ${zoneTitle(GlucoseZone.QUICK_DROP)}" else zoneTitle(zone)
        val title   = withSubject(plainTitle, reading)
        val message = buildMessage(reading, zone)
        val silenced = isSilenced()
        val quiet    = isInQuietPeriod()

        var fired = false
        var highestType = AlertType.NOTIFICATION

        // PT-5 — Não Perturbe: a escolha da faixa (furar ou respeitar; vibrar ou não) decide; o
        // Android decide se o canal de furar pode mesmo ignorar o DND (sem acesso, não finge).
        val dndState = notificationHelper.currentDndState()
        val wantsBypass = on(AlertType.DND)
        val decision = DndPolicy.decide(
            dnd              = dndState,
            wantsBypass      = wantsBypass,
            vibrateWhenQuiet = on(AlertType.DND_VIBRATE),
            bypassReady      = dndState.active && wantsBypass && notificationHelper.dndBypassReady(),
            alarmsAllowed    = dndState == DndState.PRIORITY && notificationHelper.dndAllowsAlarms()
        )

        // Cada tipo é independente — todos os habilitados disparam
        if (!silenced && decision.postBypassChannel) {
            notificationHelper.showAlertNotification(title, message, NotificationHelper.CHANNEL_DND,
                if (besideLow) NotificationHelper.NOTIF_ID_STALE_BESIDE_DND else NotificationHelper.NOTIF_ID_ALERT_DND)
            fired = true; highestType = AlertType.DND
        }
        if (!silenced && on(AlertType.ALARM)) {
            notificationHelper.showAlertNotification(title, message, NotificationHelper.CHANNEL_ALARM,
                if (besideLow) NotificationHelper.NOTIF_ID_STALE_BESIDE_ALARM else NotificationHelper.NOTIF_ID_ALERT_ALARM)
            fired = true; if (highestType == AlertType.NOTIFICATION) highestType = AlertType.ALARM
        }
        if (!silenced && !quiet && on(AlertType.NOTIFICATION)) {
            notificationHelper.showAlertNotification(title, message, NotificationHelper.CHANNEL_ALERT,
                if (besideLow) NotificationHelper.NOTIF_ID_STALE_BESIDE_NOTIFICATION else NotificationHelper.NOTIF_ID_ALERT_NOTIFICATION)
            fired = true
        }
        if (!silenced && fired && decision.vibrate) notificationHelper.vibrateAlert()

        if (!fired) return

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
                  else str(R.string.alert_tts, spokenValue(reading), title))
        }

        // S18 — log no Room. Com o Não Perturbe ligado, o histórico diz o que aconteceu de fato
        // (tocou furando, só vibrou, ficou mudo por escolha, ou não conseguiu furar).
        alertLogDao.insert(AlertLogEntity(
            sgvMgDl   = reading.sgvMgDl,
            zone      = zone.name,
            alertType = decision.outcome.logType ?: highestType.name.lowercase(),
            // No modo seguidor o histórico diz de quem era a glicemia (podem ser várias pessoas).
            title     = reading.patientName,
            message   = reading.rangeMark?.label
        ))

        // IFTTT — best-effort, nunca bloqueia alerta local
        for (band in bands) runCatching { iftttClient.triggerZone(band, reading) }
    }

    // ── S14 — Alerta preditivo ────────────────────────────────────────────────

    private suspend fun checkPredictive(reading: GlucoseReading) {
        if (!preferences.predictiveEnabled.first()) { predictiveActive = false; predictivePending = false; return }
        // A conta usa o histórico do banco, que é só do próprio usuário: no modo seguidor não há previsão.
        if (reading.patientId != null) return
        val thresholdMin = preferences.predictiveMinutes.first()
        val now = clock()

        val recent = glucoseRepository.getRecentReadings(now - TimeUnit.MINUTES.toMillis(AlertRules.PREDICTIVE_WINDOW_MIN))
        val ratePerMin = AlertRules.slopePerMin(recent.map { it.dateMs to it.sgvMgDl })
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
            runCatching { iftttClient.triggerPredictive(reading, minutesToHypo) }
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
        alertLogDao.insert(AlertLogEntity(
            sgvMgDl   = reading.sgvMgDl,
            zone      = "PREDICTIVE",
            alertType = AlertType.ALARM.name.lowercase(),
            title     = reading.patientName,
            message   = reading.rangeMark?.label
        ))
        notificationHelper.showAlertNotification(
            title   = title,
            message = msg,
            channel = NotificationHelper.CHANNEL_ALARM,
            notifId = NotificationHelper.NOTIF_ID_PREDICTIVE
        )
        wearables.alert(com.gluview.wearables.core.WearableAlertKind.PREDICTIVE, title, msg)
    }

    // ── S16 — Ligação ─────────────────────────────────────────────────────────

    private suspend fun makeCall() {
        val phone = preferences.callAlertPhone.first()
        if (phone.isBlank()) return
        if (context.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) return
        context.startActivity(
            Intent(Intent.ACTION_CALL, Uri.parse("tel:$phone"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    // ── S17 — SMS ─────────────────────────────────────────────────────────────

    private suspend fun sendSms(reading: GlucoseReading) {
        val contact = preferences.smsContact.first()
        if (contact.isBlank()) return
        // O modelo padrão é o mesmo que a tela mostra, no idioma do app ({sgv} segue em mg/dL, como
        // a ajuda da tela explica).
        val template = preferences.smsMessage.first().ifBlank { str(R.string.alertsettings_sms_default_message) }
        val message = withSubject(template
            .replace("{sgv}", reading.rangeMark?.label ?: reading.sgvMgDl.toInt().toString())
            .replace("{arrow}", reading.arrow), reading)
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
            sms?.sendTextMessage(contact, null, message, null, null)
            appLogger.usage("ALERT", "SMS de alerta enviado")
        } catch (e: Exception) {
            appLogger.error("ALERT", "SMS de alerta falhou", mapOf("erro" to e.javaClass.simpleName))
        }
    }

    // ── S15 — Período de silêncio ─────────────────────────────────────────────

    private suspend fun isInQuietPeriod(): Boolean {
        if (!preferences.quietPeriodEnabled.first()) return false
        val hour  = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val start = preferences.quietStartHour.first()
        val end   = preferences.quietEndHour.first()
        return if (start <= end) hour in start until end
               else hour >= start || hour < end  // período noturno que passa da meia-noite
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
            tts = TextToSpeech(context) { status ->
                ttsReady = status == TextToSpeech.SUCCESS
                if (ttsReady) tts?.let(::say)
            }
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

    private suspend fun buildMessage(reading: GlucoseReading, zone: GlucoseZone): String {
        val ageMin = if (reading.epochMs > 0) ((clock() - reading.epochMs) / 60_000L).toInt() else 0
        if (zone == GlucoseZone.STALE) {
            val min = ageMin
            val body = str(R.string.alert_stale_body, min.coerceAtLeast(0))
            // Diz o motivo só quando o app sabe (Bluetooth desligado, sem internet…).
            return signalLoss.cause().textRes?.let { "$body ${str(it)}" } ?: body
        }
        val value = AlertRules.valueText(unit(), reading.sgvMgDl, reading.arrow, reading.delta, reading.rangeMark)
        // Baixa que segue alarmando sem sinal: diz a idade, para o número não passar por atual.
        return if (isOld(reading)) "$value · ${str(R.string.alert_held_low_age, ageMin)}" else value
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
