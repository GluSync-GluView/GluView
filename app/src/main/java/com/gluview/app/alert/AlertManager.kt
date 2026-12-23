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
class AlertManager @Inject constructor(
    private val notificationHelper: NotificationHelper,
    private val preferences: AppPreferences,
    private val glucoseRepository: GlucoseRepository,
    private val alertLogDao: AlertLogDao,
    private val iftttClient: IftttWebhookClient,
    private val wearables: com.gluview.app.wearables.hub.WearablesHub,
    private val appLogger: AppLogger,
    private val signalLoss: SignalLossReader,
    @ApplicationContext private val context: Context
) {
    private val scope  = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mutex  = Mutex()

    @Volatile private var lastZone: GlucoseZone? = null
    @Volatile private var silencedUntil: Long = 0L

    private var reAlarmJob: Job? = null
    private var callJob: Job? = null

    // Auditoria 28: a hipo prevista avisa UMA vez por episódio de queda (antes tocava a cada leitura).
    @Volatile private var predictiveActive = false
    @Volatile private var lastPredictiveAtMs = 0L

    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false

    init {
        // Plano OTA (E7) — a soneca sobrevive à troca de processo (atualização do app, reinício):
        // restaura o valor salvo. Só a soneca é persistida; lastZone continua em memória de
        // propósito (persistir mudaria quando o alarme da zona atual volta a tocar).
        scope.launch {
            runCatching { preferences.alertSilencedUntilMs.first() }.getOrNull()
                ?.let { saved -> if (saved > silencedUntil) silencedUntil = saved }
            if (silencedUntil > System.currentTimeMillis()) wearables.silenceUntil(silencedUntil)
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
        scope.launch { mutex.withLock { evaluateInternal(reading) } }
    }

    /**
     * Auditoria 28 (S0): a zona "Sem sinal" só era avaliada quando chegava uma leitura marcada como
     * velha — o que só acontece no modo nuvem. Com sensor local (Bluetooth), seguidor ou servidor fora
     * do ar, quando os dados paravam de chegar nada chamava o alerta configurado em Ajustes › Alertas.
     * O serviço chama isto a cada minuto com a leitura mais nova que houver. [warmingUp]: sensor novo
     * nos minutos de aquecimento, quando o silêncio é esperado (mesma regra da tela inicial).
     */
    fun evaluateStaleness(latest: GlucoseReading?, warmingUp: Boolean, nowMs: Long = System.currentTimeMillis()) {
        if (com.gluview.app.demo.DemoMode.isRuntime) return
        if (latest == null || warmingUp) return
        scope.launch {
            mutex.withLock {
                if (lastZone == GlucoseZone.STALE) return@withLock
                if (!AlertRules.isWithoutSignal(latest.epochMs, nowMs, preferences.sensorNoSignalMin.first())) return@withLock
                evaluateInternal(latest.copy(zone = GlucoseZone.STALE, isStale = true))
            }
        }
    }

    fun silenceFor(hours: Int) = silenceForMinutes(hours * 60)

    fun silenceForMinutes(minutes: Int) {
        silencedUntil = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(minutes.toLong())
        val until = silencedUntil
        wearables.silenceUntil(until)
        scope.launch { runCatching { preferences.saveAlertSilencedUntilMs(until) } }
    }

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

    fun isSilenced() = System.currentTimeMillis() < silencedUntil
    fun clearSilence() {
        silencedUntil = 0L
        wearables.clearSilence()
        scope.launch { runCatching { preferences.saveAlertSilencedUntilMs(0L) } }
    }

    // ── Lógica central ────────────────────────────────────────────────────────

    private suspend fun evaluateInternal(reading: GlucoseReading) {
        val zone = reading.zone

        // Leitura velha não tira o "Sem sinal": a nuvem devolve a mesma última leitura a cada
        // consulta e, sem isto, o alerta apagava e voltava a tocar a cada minuto. Só uma leitura
        // nova (mais nova que o limite de Ajustes › Sensor) encerra o "Sem sinal".
        if (lastZone == GlucoseZone.STALE && zone != GlucoseZone.STALE &&
            AlertRules.isWithoutSignal(reading.epochMs, System.currentTimeMillis(), preferences.sensorNoSignalMin.first())
        ) return

        if (zone != lastZone) {
            lastZone = zone
            reAlarmJob?.cancel()
            callJob?.cancel()
            // O alarme da zona anterior para de tocar (o de alarme toca até ser atendido): sair de
            // "baixa urgente" para "baixa" não pode deixar o som da urgente tocando.
            notificationHelper.cancelAllAlerts()
            if (zone != GlucoseZone.NORMAL) onZoneEntered(reading, zone)
        }

        // S14 — preditivo: roda em toda leitura NORMAL, depois da troca de zona (antes rodava antes,
        // e a volta para NORMAL apagava a previsão que acabara de ser mostrada).
        if (zone == GlucoseZone.NORMAL) checkPredictive(reading) else predictiveActive = false
    }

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
                        if (lastZone != zone) return@withLock false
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
                if (lastZone == GlucoseZone.URGENT_LOW) makeCall()
            }
        }

        // S17 — envia SMS em hipo (urgente ou simples)
        if ((zone == GlucoseZone.URGENT_LOW || zone == GlucoseZone.LOW)
            && preferences.smsAlertEnabled.first()) {
            sendSms(reading)
        }
    }

    // ── Disparo por zona ──────────────────────────────────────────────────────

    private suspend fun fireZoneAlert(reading: GlucoseReading, zone: GlucoseZone) {
        val title   = zoneTitle(zone)
        val message = buildMessage(reading, zone)
        val silenced = isSilenced()
        val quiet    = isInQuietPeriod()

        var fired = false
        var highestType = AlertType.NOTIFICATION

        // PT-5 — Não Perturbe: a escolha da faixa (furar ou respeitar; vibrar ou não) decide; o
        // Android decide se o canal de furar pode mesmo ignorar o DND (sem acesso, não finge).
        val dndState = notificationHelper.currentDndState()
        val wantsBypass = preferences.isAlertEnabled(zone, AlertType.DND)
        val decision = DndPolicy.decide(
            dnd              = dndState,
            wantsBypass      = wantsBypass,
            vibrateWhenQuiet = preferences.isAlertEnabled(zone, AlertType.DND_VIBRATE),
            bypassReady      = dndState.active && wantsBypass && notificationHelper.dndBypassReady(),
            alarmsAllowed    = dndState == DndState.PRIORITY && notificationHelper.dndAllowsAlarms()
        )

        // Cada tipo é independente — todos os habilitados disparam
        if (!silenced && decision.postBypassChannel) {
            notificationHelper.showAlertNotification(title, message, NotificationHelper.CHANNEL_DND, NotificationHelper.NOTIF_ID_ALERT_DND)
            fired = true; highestType = AlertType.DND
        }
        if (!silenced && preferences.isAlertEnabled(zone, AlertType.ALARM)) {
            notificationHelper.showAlertNotification(title, message, NotificationHelper.CHANNEL_ALARM, NotificationHelper.NOTIF_ID_ALERT_ALARM)
            fired = true; if (highestType == AlertType.NOTIFICATION) highestType = AlertType.ALARM
        }
        if (!silenced && !quiet && preferences.isAlertEnabled(zone, AlertType.NOTIFICATION)) {
            notificationHelper.showAlertNotification(title, message, NotificationHelper.CHANNEL_ALERT, NotificationHelper.NOTIF_ID_ALERT_NOTIFICATION)
            fired = true
        }
        if (!silenced && fired && decision.vibrate) notificationHelper.vibrateAlert()

        if (!fired) return

        // F7.1: também no pulso/relógio (Huami, Xiaomi, Wear OS, Garmin, Zepp), cada um com a vibração
        // escolhida para esta zona — em paralelo, nunca atrasa o alerta acima.
        wearables.alert(zone.wearableKind(), title, message)

        if (decision.outcome != DndOutcome.NORMAL) {
            appLogger.usage("ALERT", "Alerta com Não Perturbe ligado",
                mapOf("zona" to zone.name, "dnd" to dndState.name, "resultado" to decision.outcome.name))
        }

        // S15 — TTS, no idioma e na unidade do app (antes sempre "Glicemia N" em português e mg/dL).
        if (preferences.ttsEnabled.first()) {
            speak(if (zone == GlucoseZone.STALE) title
                  else str(R.string.alert_tts, valueOnly(reading), title))
        }

        // S18 — log no Room. Com o Não Perturbe ligado, o histórico diz o que aconteceu de fato
        // (tocou furando, só vibrou, ficou mudo por escolha, ou não conseguiu furar).
        alertLogDao.insert(AlertLogEntity(
            sgvMgDl   = reading.sgvMgDl,
            zone      = zone.name,
            alertType = decision.outcome.logType ?: highestType.name.lowercase()
        ))

        // IFTTT — best-effort, nunca bloqueia alerta local
        runCatching { iftttClient.triggerZone(zone, reading) }
    }

    // ── S14 — Alerta preditivo ────────────────────────────────────────────────

    private suspend fun checkPredictive(reading: GlucoseReading) {
        if (!preferences.predictiveEnabled.first()) { predictiveActive = false; return }
        val thresholdMin = preferences.predictiveMinutes.first()
        val now = System.currentTimeMillis()

        val recent = glucoseRepository.getRecentReadings(now - TimeUnit.MINUTES.toMillis(AlertRules.PREDICTIVE_WINDOW_MIN))
        val ratePerMin = AlertRules.slopePerMin(recent.map { it.dateMs to it.sgvMgDl })
        // Até o limite "Urgente baixo" do usuário (L2; antes 55 fixo).
        val urgentLow = preferences.glucoseThresholds.first().urgentLow
        val minutesToHypo = AlertRules.minutesToReach(reading.sgvMgDl, urgentLow, ratePerMin)
        if (ratePerMin == null || minutesToHypo == null || minutesToHypo !in 1..thresholdMin) {
            predictiveActive = false
            return
        }
        // Um aviso por episódio de queda, e nunca dois em menos de 30 min (a previsão oscila).
        if (predictiveActive) return
        predictiveActive = true
        if (now - lastPredictiveAtMs < TimeUnit.MINUTES.toMillis(AlertRules.PREDICTIVE_COOLDOWN_MIN)) return
        lastPredictiveAtMs = now

        val unit = unit()
        val rate = if (unit == GlucoseUnit.MMOL_L) String.format(Locale.getDefault(), "%.2f", -ratePerMin / 18.0)
                   else String.format(Locale.getDefault(), "%.1f", -ratePerMin)
        val title = str(R.string.alert_predictive_title, minutesToHypo)
        val msg = str(R.string.alert_predictive_body,
            AlertRules.valueText(unit, reading.sgvMgDl, reading.arrow, 0), rate, unit.label)
        alertLogDao.insert(AlertLogEntity(
            sgvMgDl   = reading.sgvMgDl,
            zone      = "PREDICTIVE",
            alertType = AlertType.ALARM.name.lowercase()
        ))
        runCatching { iftttClient.triggerPredictive(reading, minutesToHypo) }
        // Soneca vale também para a previsão (antes só o relógio respeitava).
        if (isSilenced()) return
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
        val message = template
            .replace("{sgv}", reading.sgvMgDl.toInt().toString())
            .replace("{arrow}", reading.arrow)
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

    private suspend fun valueOnly(reading: GlucoseReading): String =
        with(unit()) { reading.sgvMgDl.toDisplay() }

    private suspend fun buildMessage(reading: GlucoseReading, zone: GlucoseZone): String {
        if (zone == GlucoseZone.STALE) {
            val min = if (reading.epochMs > 0) ((System.currentTimeMillis() - reading.epochMs) / 60_000L).toInt() else 0
            val body = str(R.string.alert_stale_body, min.coerceAtLeast(0))
            // Diz o motivo só quando o app sabe (Bluetooth desligado, sem internet…).
            return signalLoss.cause().textRes?.let { "$body ${str(it)}" } ?: body
        }
        return AlertRules.valueText(unit(), reading.sgvMgDl, reading.arrow, reading.delta)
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
