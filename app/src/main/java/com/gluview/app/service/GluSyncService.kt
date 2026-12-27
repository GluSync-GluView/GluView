package com.gluview.app.service

import kotlinx.coroutines.isActive
import android.os.SystemClock
import com.gluview.app.util.accountIdOf
import com.gluview.app.util.shownThresholds
import com.microsoft.signalr.HubConnectionState
import androidx.annotation.RequiresApi
import com.gluview.app.util.smoothed
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.gluview.app.BuildConfig
import com.gluview.app.alert.AlertManager
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.dao.AlertLogDao
import com.gluview.app.data.local.dao.EventLogDao
import com.gluview.app.data.local.entity.AlertLogEntity
import com.gluview.app.data.repository.CaregiverRepository
import com.gluview.app.data.sibionics.GlucoseDisplayMode
import com.gluview.app.data.sibionics.oracle.OracleLog
import com.gluview.app.util.AppLogger
import com.gluview.app.util.ArrowMapper
import com.gluview.app.util.GlucoseGraphRenderer
import com.gluview.app.util.GluSyncConstants
import com.gluview.app.watchface.miband.MiBandWatchFacePusher
import com.gluview.app.util.NetworkMonitor
import com.gluview.app.util.ServiceMonitor
import com.gluview.app.util.WallClock
import com.gluview.app.util.applyDisplayMode
import com.gluview.app.util.toGraphReading
import com.gluview.app.data.remote.GluSyncUploader
import com.gluview.app.data.remote.UploadResult
import com.gluview.app.data.repository.AlertPreferencesRepository
import com.gluview.app.data.repository.CloudAccessRepository
import com.gluview.app.data.repository.CloudUpload
import com.gluview.app.data.repository.TermsRepository
import com.gluview.app.data.remote.auth.TokenRefresher
import com.gluview.app.data.remote.dto.NovaMedicaoDto
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.repository.SensorHistoryRepository
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.data.source.GlucoseSource
import com.gluview.app.data.source.SensorSourceRegistry
import com.gluview.app.data.sibionics.EcoGlucoseEngine
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.util.personLabel
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.notification.NotificationHelper.Companion.NOTIF_ID_PERSISTENT
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.TimeFormat
import com.gluview.app.util.inAppLanguage
import com.gluview.app.util.withAppLanguage
import com.gluview.app.util.graph.systemIsDark
import com.gluview.app.notification.buildPersistentNotificationContent
import com.gluview.app.util.agedFor
import com.gluview.app.widget.GluViewChartWidget
import com.gluview.app.widget.encodeWidgetPoints
import com.gluview.app.widget.GluViewWidget
import com.gluview.app.widget.GluViewXDripWidget
import com.microsoft.signalr.HubConnection
import com.microsoft.signalr.HubConnectionBuilder
import dagger.hilt.android.AndroidEntryPoint
import io.reactivex.rxjava3.core.Single
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject

@AndroidEntryPoint
class GluSyncService : LifecycleService() {

    companion object {
        /** O serviço está vivo neste processo (o vigia não deve dizer que parou). */
        @Volatile var alive = false
            private set
        /** Botão do alerta "upload_error" no sino: força fechar a conexão de upload e reenviar pendências. */
        const val ACTION_FORCE_UPLOAD_RECONNECT = "com.gluview.app.action.FORCE_UPLOAD_RECONNECT"
        /** Ícone Bluetooth da Home: reinicia apenas a fonte BLE selecionada pelo usuário. */
        const val ACTION_RECONNECT_ACTIVE_SENSOR = "com.gluview.app.action.RECONNECT_ACTIVE_SENSOR"
        /** Bem antes de o celular ligar: a primeira consulta sai na hora. */
        private const val NEVER_POLLED = -365L * 24 * 60 * 60 * 1000
        /** Margem de antecedência pra renovar o access token (validade 1h) antes de expirar. */
        private val TOKEN_REFRESH_MARGIN_MS = TimeUnit.MINUTES.toMillis(15)
    }

    @Inject lateinit var repository: GlucoseRepository
    @Inject lateinit var preferences: AppPreferences
    @Inject lateinit var notificationHelper: NotificationHelper
    @Inject lateinit var alertManager: AlertManager
    @Inject lateinit var serviceMonitor: ServiceMonitor
    @Inject lateinit var alertLogDao: AlertLogDao
    @Inject lateinit var eventLogDao: EventLogDao
    @Inject lateinit var appLogger: AppLogger
    // Logger isolado da instrumentação de validação da .so Sibionics (temporário). Só p/ retenção aqui.
    @Inject lateinit var oracleLog: OracleLog
    @Inject lateinit var sensorSourceRegistry: SensorSourceRegistry
    @Inject lateinit var sensorHistory: SensorHistoryRepository
    @Inject lateinit var gluSyncUploader: GluSyncUploader
    @Inject lateinit var cloudAccess: CloudAccessRepository
    @Inject lateinit var alertPreferences: AlertPreferencesRepository
    @Inject lateinit var termsRepository: TermsRepository
    @Inject lateinit var miBandPusher: MiBandWatchFacePusher
    @Inject lateinit var xiaomiFacePusher: com.gluview.app.watchface.xiaomi.XiaomiWatchfacePusher
    @Inject lateinit var wearBridge: com.gluview.app.wear.WearBridge
    @Inject lateinit var xdripBroadcaster: com.gluview.app.data.broadcast.XdripBroadcaster
    @Inject lateinit var dexcomShareUploader: com.gluview.app.data.integration.DexcomShareUploader
    @Inject lateinit var ownNightscoutSync: com.gluview.app.data.ownnightscout.OwnNightscoutSync
    @Inject lateinit var sensorStatusHolder: com.gluview.app.data.sibionics.SibionicsStatusHolder
    // Sensor novo aquecendo: o silêncio é esperado e não vira alerta "Sem sinal".
    @Inject lateinit var sensorWarmup: com.gluview.app.data.sensor.SensorWarmupState
    @Inject lateinit var widgetUpdater: com.gluview.app.widget.WidgetUpdater
    @Inject lateinit var floatingWindow: com.gluview.app.overlay.FloatingGlucoseWindow
    @Inject lateinit var mirrorManager: com.gluview.app.mirror.MirrorManager
    @Inject lateinit var bedsideReturner: com.gluview.app.bedside.BedsideReturner
    @Inject lateinit var sensorEndNotifier: com.gluview.app.data.sensor.SensorEndNotifier
    // Plano 17 (F2.4) — aviso "subindo rápido sem refeição registrada" (desligado por padrão).
    @Inject lateinit var smartMealPrompt: com.gluview.app.data.reminder.SmartMealPrompt
    private var smartMealJob: kotlinx.coroutines.Job? = null
    // Plano 17, Fase 4 — avisos do dia no relógio (no máximo a cada 5 min).
    @Inject lateinit var wearDaySync: com.gluview.app.wear.WearDaySync
    @Volatile private var lastWearDayMs = 0L
    @Inject lateinit var networkMonitor: NetworkMonitor
    @Inject lateinit var tokenRefresher: TokenRefresher
    @Inject lateinit var caregiverRepository: CaregiverRepository
    @Inject lateinit var followed: FollowedPatientMonitor
    @Inject lateinit var heartbeat: SourceHeartbeat

    private var pollingJob: Job? = null
    private var miBandAutoSendJob: Job? = null
    private var xdripSendJob: Job? = null
    private var dexcomShareJob: Job? = null
    private var ownNightscoutJob: Job? = null
    private var wearSendJob: Job? = null
    private var mobileUploadCatchupJob: Job? = null
    private var wifiUploadCatchupJob: Job? = null
    private var caregiverWatchJob: Job? = null
    private var tokenRefreshJob: Job? = null
    private var visualRefreshTickJob: Job? = null
    // Serializa a inicialização/troca manual da fonte para não sobrepor dois ciclos BLE.
    private var sourceSetupJob: Job? = null
    // Coletor do pipeline de uma fonte local; precisa ser único entre reconexões manuais.
    private var localReadingJob: Job? = null
    // Fonte de sensor local ativa (Sibionics ou Libre 2); null quando a fonte é GluSync (nuvem).
    @Volatile private var activeSource: GlucoseSource? = null
    // Tag "device" enviada ao GluSync — derivada da fonte ativa.
    @Volatile private var uploadDevice = CloudUpload.UNKNOWN_DEVICE
    @Volatile private var hubConnection: HubConnection? = null
    /** Servidor e conta da [hubConnection]: outra conta não reaproveita a conexão. */
    @Volatile private var hubFor = ""
    private var signalRJob: Job? = null
    private val signalRLock = Any()
    /** Hora da última consulta periódica, no relógio que não volta. */
    @Volatile private var lastPollUptimeMs = NEVER_POLLED
    private var lastCleanupMs = 0L
    private var consecutiveErrors = 0
    private var errorNotificationShown = false
    @Volatile private var signalRRetryMs = 30_000L
    // Erro de gravação (upload) persistente: marca a 1ª falha após um sucesso e, se passar de
    // 1h sem nenhum sucesso no meio, dispara o alerta "upload_error" (uma vez só, até resolver).
    @Volatile private var uploadFirstFailureMs = 0L
    @Volatile private var uploadErrorAlerted = false

    override fun onCreate() {
        super.onCreate()
        alive = true
        serviceMonitor.recordStarted()
        // Limites atuais para classificar as leituras que chegam pelo SignalR (callback síncrono).
        lifecycleScope.launch { preferences.glucoseThresholds.collect { thresholds = it } }
        // Plano 21, F2: espelhamento sem servidor e servidor web local (vivem com o serviço).
        mirrorManager.start(lifecycleScope)
        // Plano 21, F1: janela flutuante segue os ajustes dela, a unidade, o limiar de "sem sinal"
        // e o idioma do app.
        lifecycleScope.launch {
            kotlinx.coroutines.flow.combine(
                preferences.floatingConfig, preferences.glucoseUnit,
                preferences.sensorNoSignalMin, preferences.appLanguage
            ) { cfg, u, ns, lang -> listOf(cfg, u, ns, lang) }.collect { (cfg, u, ns, lang) ->
                floatingWindow.applySettings(
                    cfg as com.gluview.app.overlay.FloatingConfig, GlucoseUnit.fromString(u as String),
                    ns as Int, lang as String
                )
                if ((cfg as com.gluview.app.overlay.FloatingConfig).enabled) floatingWindow.update(
                    repository.currentReading.value?.let { withDynamicStaleness(it) }, floatingLabel()
                )
            }
        }
        // Isolamento de glicemia por conta (migration 12→13): reclama o histórico legado pra
        // conta atualmente logada. Fica aqui (não só nos 4 pontos de login em AuthRepository)
        // porque uma sessão já autenticada antes desta atualização nunca passa por um login
        // novo — sem isso, o histórico de quem já estava logado ficaria "sem dono" para sempre.
        // Idempotente, seguro de rodar toda vez que o serviço sobe.
        lifecycleScope.launch(appLogger.crashGuard("SERVICE")) { repository.claimUnownedReadings(preferences.userEmail.first()) }
        notificationHelper.createChannels()
        // O banco recusou uma leitura: os alarmes seguem, mas o histórico e o gráfico ficam com buracos. Segue o
        // interruptor "Avisar sobre o sensor".
        lifecycleScope.launch {
            kotlinx.coroutines.flow.combine(repository.storageFailing, preferences.sensorWarnEnabled) { failing, warn -> failing && warn }
                .distinctUntilChanged()
                .collect { if (it) notificationHelper.showStorageFailure() else notificationHelper.cancelStorageFailure() }
        }
        val initialNotif = notificationHelper.buildPersistentNotification(
            inAppLanguage().getString(com.gluview.app.R.string.notif_service_text)
        )
        // Escolhe o tipo de FGS conforme a fonte de dados configurada (ver ForegroundType).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForegroundSafely(initialNotif, resolveInitialFgsType())
        } else {
            startForeground(NOTIF_ID_PERSISTENT, initialNotif)
        }
        ServiceWatchdogWorker.schedule(this)
        GapBackfillWorker.schedule(this)
        androidx.core.content.ContextCompat.registerReceiver(this, timeChangeReceiver,
            android.content.IntentFilter(Intent.ACTION_TIME_CHANGED), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        androidx.core.content.ContextCompat.registerReceiver(this, bedsidePowerReceiver,
            android.content.IntentFilter(Intent.ACTION_POWER_CONNECTED), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        // Celular reiniciou, app atualizou ou o Android matou o processo com a cabeceira aberta: volta a ela.
        lifecycleScope.launch { runCatching { bedsideReturner.onServiceStarted() } }
    }

    /**
     * Plano 27, D4 — ligou no carregador dentro da noite: abre o modo cabeceira, se a pessoa pediu
     * (vem desligado) e concedeu "sobrepor a outros apps" (sem isso o Android barra abrir tela daqui).
     * Registrado em código: o ACTION_POWER_CONNECTED não chega a receptor do manifesto desde o Android 8.
     */
    private val bedsidePowerReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            lifecycleScope.launch {
                val cfg = preferences.bedsideConfig.first()
                if (!cfg.autoOpenOnCharge) return@launch
                val profile = preferences.patientProfile.first()
                val now = java.time.LocalTime.now()
                val canDraw = android.provider.Settings.canDrawOverlays(this@GluSyncService)
                if (com.gluview.app.bedside.BedsideRules.shouldAutoOpen(cfg, profile.bedTimeMin, profile.wakeTimeMin,
                        now.hour * 60 + now.minute, canDraw)) {
                    runCatching { startActivity(com.gluview.app.bedside.BedsideActivity.intent(this@GluSyncService)) }
                        .onSuccess { appLogger.usage("BEDSIDE", "Aberto ao ligar no carregador") }
                        .onFailure { appLogger.error("BEDSIDE", "Não abriu ao ligar no carregador", mapOf("erro" to (it.message ?: ""))) }
                } else if (!canDraw) {
                    appLogger.usage("BEDSIDE", "Carregador ligado, mas sem permissão de sobrepor")
                }
            }
        }
    }

    private val wallClock = WallClock()
    private val timeChangeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            lifecycleScope.launch(appLogger.crashGuard("SERVICE")) { checkWallClock() }
        }
    }

    /**
     * A hora do celular foi acertada: a fonte ativa leva o início do sensor e as leituras gravadas para a hora nova,
     * e todo lugar que mostra a glicemia volta à leitura certa. Conferido também a cada minuto, se o aviso do Android
     * não chegar.
     */
    private suspend fun checkWallClock() {
        val jump = wallClock.jump()
        if (jump == 0L) return
        appLogger.usage("SERVICE", "Hora do celular mudou", mapOf("puloS" to jump / 1000))
        withContext(Dispatchers.IO) {
            runCatching { activeSource?.onWallClockJump(jump) }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                appLogger.error("SERVICE", "Falha ao acertar as leituras com a hora nova", mapOf("erro" to (e.message ?: e::class.simpleName.orEmpty())))
            }
            repository.onWallClockJump()
        }
        repository.latest()?.let { updateNotificationForReading(it) }
    }

    /** Leitura síncrona de uma única chave do DataStore; em falha, assume fonte da nuvem. */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun resolveInitialFgsType(): Int {
        val isLocalSensor = runCatching {
            runBlocking { !preferences.isFollowerOnly.first() && DataSourceType.fromId(preferences.dataSource.first()).isLocalSensor }
        }.getOrDefault(false)
        return ForegroundType.of(Build.VERSION.SDK_INT, isLocalSensor, hasBtConnect())
    }

    private fun hasBtConnect(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED

    /**
     * Inicia o FGS tolerando as recusas do Android (início em segundo plano bloqueado, permissão que
     * falta). Em vez de deixar o app fechar, registra o erro e tenta os outros tipos possíveis; se
     * nenhum subir, avisa e encerra — o ServiceWatchdogWorker tenta de novo mais tarde.
     */
    @RequiresApi(Build.VERSION_CODES.Q) // os dois chamadores conferem SDK_INT >= Q
    private fun startForegroundSafely(notif: android.app.Notification, type: Int) {
        for (t in listOf(type) + ForegroundType.fallbacks(Build.VERSION.SDK_INT, hasBtConnect()).filter { it != type }) {
            try {
                startForeground(NOTIF_ID_PERSISTENT, notif, t)
                notificationHelper.cancelServiceStopped()
                return
            } catch (e: Exception) {
                appLogger.error("SERVICE", "Falha ao iniciar FGS", mapOf("erro" to e.javaClass.simpleName, "tipo" to t))
            }
        }
        // Não foi possível subir como FGS agora — encerra; o watchdog tentará de novo.
        notificationHelper.showServiceStopped()
        stopSelf()
    }

    /**
     * Android 15+: acabou o tempo diário de um tipo com limite. O GluView não usa esses tipos lá (ver
     * [ForegroundType]); se um dia chegar aqui, sair em segundos evita que o Android derrube o app.
     */
    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onTimeout(startId: Int, fgsType: Int) {
        appLogger.error("SERVICE", "Tempo do serviço esgotado", mapOf("tipo" to fgsType))
        notificationHelper.showServiceStopped()
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // Se foi a ação que ligou o serviço, só obedecer a ela o deixava sem a conferência de cada minuto (alarmes) e
        // sem os envios: nesse caso segue para o início completo, que já conecta, e o reenvio pedido vai junto.
        if (visualRefreshTickJob != null) when (intent?.action) {
            ACTION_FORCE_UPLOAD_RECONNECT -> {
                forceUploadReconnect()
                return START_STICKY
            }
            ACTION_RECONNECT_ACTIVE_SENSOR -> {
                sourceSetupJob?.cancel()
                sourceSetupJob = lifecycleScope.launch { reconnectConfiguredSensor() }
                return START_STICKY
            }
        }
        val resend = intent?.action == ACTION_FORCE_UPLOAD_RECONNECT
        appLogger.usage("SERVICE", "Serviço iniciado")

        // Reenvio do histórico de sensores que só existe no aparelho. Fica aqui, e não apenas na
        // tela de configuração de sensor, porque quem tem histórico perdido não tem motivo nenhum
        // pra abrir aquela tela — o sensor dele já está configurado. Custa um GET quando não há
        // nada a enviar, e é idempotente no servidor (ver SensorHistoryRepository).
        lifecycleScope.launch {
            if (!preferences.localOnlyMode.first()) sensorHistory.reconcileWithServer()
        }

        sourceSetupJob?.cancel()
        sourceSetupJob = lifecycleScope.launch {
            migrateStaleBaseUrlIfNeeded()
            // Modo Seguidor: conta sem papel de paciente não tem sensor próprio nem leitura
            // própria a sincronizar — em vez do pipeline de paciente, assina ao vivo o
            // paciente ativo (notificação persistente + Mi Band passam a mostrar ele).
            if (preferences.isFollowerOnly.first()) {
                startFollowing()
                return@launch
            }
            followed.stop()
            val localOnly = preferences.localOnlyMode.first()
            val source = DataSourceType.fromId(preferences.dataSource.first())
            // Sensor de biblioteca nativa salvo num aparelho 32 bits (NativeSensorSupport): não há
            // como ligá-lo, então segue pelo GluSync em vez de ficar sem nenhuma fonte.
            if (source.isLocalSensor && !source.isUsableOnThisDevice) {
                appLogger.error("SERVICE", "Sensor indisponível neste aparelho (sem arm64); usando GluSync",
                    mapOf("fonte" to source.id))
            }
            if (source.isLocalSensor && source.isUsableOnThisDevice) {
                startLocalSensor(source)
                // Foi a pessoa que pediu: vai também pelos dados móveis, como com o serviço já ligado.
                if (resend) forceUploadReconnect()
            } else if (!localOnly) startCloud()
        }
        // F8 — visor da Mi Band: a cada leitura nova (qualquer fonte), tenta reenviar o visor;
        // o pusher aplica o toggle das preferências e o intervalo mínimo de 5 min.
        miBandAutoSendJob?.cancel()
        miBandAutoSendJob = lifecycleScope.launch {
            repository.currentReading.filterNotNull().collect {
                miBandPusher.maybeAutoSend()
                runCatching { xiaomiFacePusher.maybeAutoSend() }   // F7.4: visor da Xiaomi nova
            }
        }
        // Fase 5 do plano 14 (Wear OS): cada leitura nova vai para o relógio Wear OS pareado (se houver
        // um com o GluView). Melhor esforço — sem Play Services ou sem relógio, não faz nada.
        wearSendJob?.cancel()
        wearSendJob = lifecycleScope.launch {
            // Troca de conta ou de pessoa acompanhada: o relógio apaga a anterior sem esperar a próxima leitura.
            launch {
                combine(preferences.userEmail, preferences.isFollowerOnly, preferences.activeFollowedPatient) { a, b, c -> Triple(a, b, c?.id) }
                    .distinctUntilChanged().collect { wearBridge.syncOwner() }
            }
            // Unidade, limites, hora e prazo do "sem sinal" chegam ao relógio sem esperar a próxima leitura.
            launch {
                combine(preferences.glucoseUnit, preferences.glucoseThresholds, preferences.timeFormat, preferences.sensorNoSignalMin) { a, b, c, d -> listOf(a, b, c, d) }
                    .distinctUntilChanged().drop(1).collectLatest { delay(2_000); wearBridge.onDisplaySettingsChanged() }
            }
            repository.currentReading.filterNotNull().collect { wearBridge.onNewReading(it) }
        }
        // PT-7 Fase A: envio local no formato do xDrip (AndroidAPS etc.), só para os apps escolhidos.
        xdripSendJob?.cancel()
        xdripSendJob = lifecycleScope.launch {
            repository.currentReading.filterNotNull().collect { reading ->
                runCatching {
                    // Plano 25, L1.1: o nome do sensor que o AndroidAPS reconhece (não o rótulo do GluView).
                    xdripBroadcaster.onNewReading(reading, sensorStatusHolder.status.value.sensorStartMs,
                        com.gluview.app.data.aaps.AapsSensorName.of(
                            com.gluview.app.data.source.DataSourceType.fromId(preferences.dataSource.first())))
                }
            }
        }
        // F8.3 — envio ao Dexcom Share (opcional, desligado por padrão). Só leitura do SENSOR LOCAL:
        // fonte GLUSYNC (seguir alguém, integração Dexcom puxada pela nuvem) nunca volta para a Dexcom.
        dexcomShareJob?.cancel()
        dexcomShareJob = lifecycleScope.launch {
            repository.currentReading.filterNotNull().collect { reading ->
                val source = com.gluview.app.data.source.DataSourceType.fromId(preferences.dataSource.first())
                // A do GS1 Eco está em teste: não vira dado da Dexcom, de onde outros apps leem para calcular dose.
                if (source != com.gluview.app.data.source.DataSourceType.GLUSYNC && !reading.unproven) {
                    runCatching { dexcomShareUploader.onNewReading(reading) }
                }
            }
        }
        // Plano 27, E2 — Nightscout próprio (opcional, em paralelo ao GluSync e também no modo só
        // local). A classe confere ligado, fonte (nuvem não volta), configuração e cursor; cada
        // leitura nova também reenvia o que ficou para trás.
        ownNightscoutJob?.cancel()
        ownNightscoutJob = lifecycleScope.launch {
            repository.currentReading.filterNotNull().collect {
                runCatching { ownNightscoutSync.onNewReading() }
            }
        }
        smartMealJob?.cancel()
        smartMealJob = lifecycleScope.launch {
            repository.currentReading.filterNotNull().collect {
                runCatching { smartMealPrompt.onNewReading() }
                val now = System.currentTimeMillis()
                if (now - lastWearDayMs > 5 * 60_000L) { lastWearDayMs = now; wearDaySync.request() }
            }
        }
        // F6 — Acompanhamento: convite recebido/aceito vira notificação + badge do sino.
        startCaregiverInviteWatch()
        // Renova o access token ANTES de expirar — evita o negotiate 401 permanente do SignalR.
        startTokenProactiveRefresh()
        // Mantém notificação/widgets/visor da Mi Band vivos mesmo sem leitura nova (sensor
        // desconectado) — ver startVisualRefreshTick.
        startVisualRefreshTick()
        heartbeat.attach(::checkSource)
        return START_STICKY
    }

    /** A fonte da glicemia segue viva? Conexão muda, reconexão atrasada e consulta vencida são refeitas aqui. */
    private suspend fun checkSource() {
        val sensor = activeSource
        runCatching {
            when {
                sensor != null -> sensor.checkLink()
                pollingJob?.isActive == true -> if (pollWaitMs() <= 0L) poll()
                else -> followed.checkNow()
            }
        }.onFailure { e ->
            if (e is kotlinx.coroutines.CancellationException) throw e
            appLogger.error("SERVICE", "Falha ao conferir a fonte", mapOf("erro" to (e.message ?: e::class.simpleName.orEmpty())))
        }
    }

    /**
     * Notificação/widgets/visor da Mi Band só eram re-renderizados dentro do collect de uma
     * NOVA leitura (`repository.currentReading.filterNotNull()`). Se o sensor parar de entregar
     * dados (ex.: sensor não reconectou após o Bluetooth do sistema ser religado), a imagem do
     * gráfico ficava congelada para sempre no horário da última medição — em vez de continuar
     * avançando o eixo X e deixar claro, visualmente, que a leitura parou.
     *
     * Este tick roda independente de haver leitura nova: a cada minuto, redesenha o gráfico com
     * `agora` atualizado (o eixo X avança e a curva simplesmente para de ganhar pontos após a
     * última leitura real — o "buraco" fica visível) e recalcula `isStale` pela idade real
     * (ver [withDynamicStaleness]), fazendo o valor virar "sem sinal" depois do limiar
     * configurado em vez de continuar mostrando um número desatualizado como se fosse atual.
     */
    private fun startVisualRefreshTick() {
        visualRefreshTickJob?.cancel()
        visualRefreshTickJob = lifecycleScope.launch {
            while (true) {
                delay(TimeUnit.MINUTES.toMillis(1))
                runCatching { checkWallClock() }
                // Também no modo seguidor, que não grava leitura própria: o log e as exportações não podem crescer para sempre.
                runCatching { maybeCleanup() }
                // Em paralelo: a consulta da nuvem pode demorar, e o "Sem sinal" abaixo não espera por ela.
                launch { heartbeat.beat() }
                launch { alertPreferences.retryUnsent() }
                // Auditoria 28 (S0): sem leitura nova há N min → alerta "Sem sinal" de Ajustes › Alertas,
                // para qualquer fonte. Depois de reiniciar o processo a leitura em memória ainda é nula:
                // usa a mais nova do banco, senão um sensor morto antes do reinício nunca alarmaria.
                runCatching {
                    val latest = repository.latest()
                    alertManager.evaluateStaleness(latest, warmingUp = sensorWarmup.isWarmingUp())
                }.onFailure { e -> appLogger.error("ALERT", "Falha ao conferir sinal",
                    mapOf("erro" to (e.message ?: e::class.simpleName.orEmpty()))) }
                // Avisos próprios do relógio: limites, soneca e aquecimento sempre atuais lá.
                runCatching { wearBridge.syncAlarmConfig(warmupUntilMs = sensorWarmup.endsAtMs()) }
                runCatching { sensorEndNotifier.check() }
                    .onFailure { e -> appLogger.error("SENSOR", "Falha ao conferir o prazo do sensor",
                        mapOf("erro" to (e.message ?: e::class.simpleName.orEmpty()))) }
                // Processo novo, sem leitura desde que subiu: a do banco também envelhece na notificação e nos widgets.
                val reading = repository.latest() ?: continue
                runCatching { updateNotificationForReading(reading) }
                    .onFailure { e -> appLogger.error("SERVICE", "Falha no tick de atualização visual",
                        mapOf("erro" to (e.message ?: e::class.simpleName.orEmpty()))) }
                // Em paralelo: o envio leva minutos, e este tique também confere o "Sem sinal". Cada um recusa
                // um segundo envio enquanto o primeiro está em andamento.
                launch { runCatching { miBandPusher.maybeAutoSend() } }
                launch { runCatching { xiaomiFacePusher.maybeSendStale() } }
            }
        }
    }

    /**
     * Fonte de sensor local (BLE direto: Sibionics ou Libre 2 Plus): o sensor é lido direto; cada
     * leitura cai no mesmo pipeline de notificação/widgets/alertas via observação de currentReading.
     * Sem polling/SignalR nesse modo. A implementação concreta vem do [SensorSourceRegistry].
     */
    private fun startLocalSensor(source: DataSourceType) {
        appLogger.usage("SERVICE", "Fonte: ${source.label}")
        val sensor = sensorSourceRegistry.forType(source)
        if (sensor == null) {
            if (!source.isUsableOnThisDevice) {
                appLogger.error("SERVICE", "Sensor indisponível neste aparelho (sem arm64)",
                    mapOf("fonte" to source.id))
            } else {
                appLogger.error("SERVICE", "Sem fonte de sensor para ${source.label}")
            }
            return
        }
        if (activeSource === sensor) {
            appLogger.usage("SERVICE", "Fonte já está ativa", mapOf("fonte" to source.id))
            return
        }
        activeSource?.stop()
        localReadingJob?.cancel()
        // Trocou da nuvem para o sensor com o serviço ligado: a consulta e o tempo real param aqui.
        pollingJob?.cancel()
        stopSignalR()
        activeSource = sensor
        uploadDevice = CloudUpload.device(source)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForegroundSafely(
                notificationHelper.buildPersistentNotification(
                    getString(com.gluview.app.R.string.notif_service_text)),
                ForegroundType.of(Build.VERSION.SDK_INT, localSensor = true, bluetoothAllowed = hasBtConnect())
            )
        }
        sensor.start(source)
        // Reenvio em lote do que ficou pendente enquanto o app esteve offline / servidor dormindo.
        // Antes, confere se a conta tem a nuvem liberada (ADR-0030) — sem isso o lote nem sai.
        lifecycleScope.launch {
            runCatching { cloudAccess.refreshIfStale() }
            runCatching { termsRepository.syncAcceptance() } // aceite feito antes do login
            maybeFlushPendingUploads()
        }
        // Poupa dados móveis: ao vivo só por Wi-Fi (uploadReadingToCloud); em dados móveis o
        // envio vira lote periódico, e ao reconectar em Wi-Fi tudo pendente sai de uma vez.
        startMobileUploadCatchup()
        startWifiUploadCatchup()
        localReadingJob = lifecycleScope.launchReadingRoutes(
            repository.currentReading.filterNotNull(),
            alarm = { alertManager.evaluate(it) },
            show = { heartbeat.alive(); updateNotificationForReading(it) },
            // Fonte BLE: o GluView é a ORIGEM dos dados → publica no GluSync via WebSocket.
            upload = { uploadReadingToCloud(it) },
            onError = { route, e -> appLogger.error("SERVICE", "Falha ao tratar a leitura",
                mapOf("destino" to route, "erro" to (e.message ?: e::class.simpleName.orEmpty()))) }
        )
    }

    /** Leituras vindas do GluSync: o que faltou, a consulta periódica e o tempo real. */
    private suspend fun startCloud() {
        withContext(Dispatchers.IO) { repository.backfillIfNeeded() }
        // O vigia passa aqui a cada 15 min: consulta em dia e conexão de pé ficam como estão.
        if (pollingJob?.isActive != true || pollWaitMs() <= 0L) startPolling()
        val connected = hubConnection?.connectionState == HubConnectionState.CONNECTED
        if (!connected || hubFor != hubAccount()) startSignalR()
    }

    private suspend fun hubAccount() = "${preferences.baseUrl.first().trimEnd('/')}|${preferences.userEmail.first()}"

    /**
     * Reconexão manual do ícone Bluetooth. A seleção vem sempre da fonte salva no DataStore,
     * portanto Libre 2 Plus e os dois protocolos Sibionics passam pelo mesmo comando, mas cada
     * um usa seu próprio transporte e handshake via [SensorSourceRegistry].
     */
    private suspend fun reconnectConfiguredSensor() {
        if (preferences.isFollowerOnly.first()) {
            appLogger.usage("SERVICE", "Reconexão de sensor ignorada no modo seguidor")
            return
        }
        val source = DataSourceType.fromId(preferences.dataSource.first())
        if (!source.isLocalSensor) {
            // Fonte trocada com o serviço ligado (início do GS1 Eco desfeito): larga o sensor e volta à nuvem.
            if (activeSource != null) {
                appLogger.usage("SERVICE", "Voltando ao GluSync", mapOf("fonte" to source.id))
                localReadingJob?.cancel(); localReadingJob = null
                mobileUploadCatchupJob?.cancel()
                wifiUploadCatchupJob?.cancel()
                activeSource?.stop()
                activeSource = null
                if (!preferences.localOnlyMode.first()) startCloud()
                return
            }
            appLogger.usage("SERVICE", "Reconexão de sensor ignorada para fonte não BLE",
                mapOf("fonte" to source.id))
            return
        }

        appLogger.usage("SERVICE", "Reconexão manual do sensor ativo", mapOf("fonte" to source.id))
        localReadingJob?.cancel()
        localReadingJob = null
        activeSource?.stop()
        activeSource = null
        startLocalSensor(source)
    }

    override fun onBind(intent: Intent): IBinder? = super.onBind(intent)

    // ── Polling ───────────────────────────────────────────────────────────────

    private fun startPolling() {
        pollingJob?.cancel()
        lastPollUptimeMs = NEVER_POLLED
        pollingJob = lifecycleScope.launch {
            while (true) {
                // Quem consulta pode ter sido o despertador, com o celular dormindo: a espera recomeça dali.
                val waitMs = pollWaitMs()
                if (waitMs > 0L) delay(waitMs) else poll()
            }
        }
    }

    /** Quanto falta para a próxima consulta (0 ou menos = já passou da hora), no relógio que anda com o celular dormindo. */
    private suspend fun pollWaitMs(): Long =
        lastPollUptimeMs + TimeUnit.MINUTES.toMillis(preferences.pollingInterval.first().toLong()) - SystemClock.elapsedRealtime()

    private suspend fun poll() {
        lastPollUptimeMs = SystemClock.elapsedRealtime()
        val reading = repository.fetchAndStore() ?: run {
            consecutiveErrors++
            serviceMonitor.recordError("Falha ao buscar dados")
            appLogger.error("POLL", "Falha ao buscar leitura", mapOf("consecutiveErrors" to consecutiveErrors))
            // Na 3ª falha, aviso de sincronização; na 10ª a sessão pode ter expirado, e o texto muda.
            if (consecutiveErrors == 3 || consecutiveErrors == 10) {
                errorNotificationShown = true
                notificationHelper.showErrorNotification(sessionExpired = consecutiveErrors >= 10)
            }
            return
        }
        consecutiveErrors = 0
        if (errorNotificationShown) {
            errorNotificationShown = false
            notificationHelper.cancelError()
        }
        serviceMonitor.recordSync()
        appLogger.usage("POLL", "Leitura ok", mapOf(
            "sgv"   to reading.sgvMgDl,
            "arrow" to reading.arrow,
            "zone"  to reading.zone.name
        ))
        alertManager.evaluate(reading)
        // Falha ao desenhar a notificação ou um widget não pode encerrar a consulta periódica.
        runCatching { updateNotificationForReading(reading) }.onFailure { e ->
            if (e is kotlinx.coroutines.CancellationException) throw e
            appLogger.error("SERVICE", "Falha ao mostrar a leitura", mapOf("erro" to (e.message ?: e::class.simpleName.orEmpty())))
        }
    }

    /**
     * Recalcula `isStale` a partir da idade real da leitura (agora − epochMs), em vez de confiar
     * cegamente no valor gravado no momento em que ela chegou. Fontes locais (Sibionics/Libre2)
     * sempre gravam `isStale=false` (é verdade NAQUELE instante) — sem isto, uma leitura antiga
     * continuaria sendo desenhada como "atual" para sempre enquanto o sensor não reconectasse.
     * Mesmo limiar (`sensorNoSignalMin`) já usado pelo aviso de "sem sinal" e pelo visor da Mi Band.
     */
    private suspend fun withDynamicStaleness(reading: GlucoseReading): GlucoseReading =
        reading.agedFor(preferences.sensorNoSignalMin.first())

    private suspend fun updateNotificationForReading(rawReading: GlucoseReading) {
        val reading = withDynamicStaleness(rawReading)
        val unit = GlucoseUnit.fromString(preferences.glucoseUnit.first())
        val timeFormat = TimeFormat.fromString(preferences.timeFormat.first())
        // Notificação e widgets seguem o tema do SISTEMA, onde aparecem (decisão 5.4 #1) — não o
        // tema do gráfico do app (antes saía caixa escura em cartão claro).
        val dark = systemIsDark(resources)
        val notifHours = preferences.notifGraphHours.first()
        val fromMs = System.currentTimeMillis() - notifHours * 3_600_000L
        val recentReadings = repository.getRecentReadingsForNotification(fromMs)
        val displayMode = GlucoseDisplayMode.fromId(preferences.glucoseDisplayMode.first())
        val graphReadings = recentReadings.map { it.toGraphReading() }.applyDisplayMode(displayMode)
            .smoothed(preferences.smoothingMethod.first())
        val limits = preferences.shownThresholds()
        val content = buildPersistentNotificationContent(
            withAppLanguage(preferences.appLanguage.first()), reading, graphReadings, unit, timeFormat,
            hipo = limits.low, hiper = limits.high, hours = notifHours,
            urgentLow = limits.urgentLow, urgentHigh = limits.urgentHigh
        )
        val localized = withAppLanguage(preferences.appLanguage.first())
        val quickAddLabel = if (preferences.notifQuickAdd.first())
            localized.getString(com.gluview.app.R.string.notif_quick_add_action) else null
        // PT-6: Android 16 com Live Update ligado → notificação promovida (chip na barra de status,
        // barra Now da Samsung). Qualquer falha, ou Android < 16, cai na notificação de sempre.
        val live = if (preferences.notifLiveUpdate.first() && notificationHelper.liveUpdatesSupported()) {
            val time = if (reading.epochMs > 0) com.gluview.app.util.epochMsToTimeOfDay(reading.epochMs, timeFormat) else null
            notificationHelper.buildLiveUpdateNotification(
                com.gluview.app.notification.LiveUpdateFormat.format(
                    reading.sgvMgDl, reading.arrow, reading.delta, reading.isStale, time, unit, limits.low, limits.high,
                    localized.getString(com.gluview.app.R.string.zone_stale),
                    person = reading.personLabel(), mark = reading.rangeMark
                ) { localized.getString(com.gluview.app.R.string.notif_last_reading, it) },
                quickAddLabel
            )
        } else null
        val notif = live ?: notificationHelper.buildPersistentNotification(
            content.text, content.sgvArrowText, content.detailText, content.graph, content.dots,
            quickAddLabel = quickAddLabel
        )
        val mgr = getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager
        mgr.notify(NOTIF_ID_PERSISTENT, notif)
        updateWidget(reading, unit, dark)
        floatingWindow.update(reading, reading.patientName)
        // Espelho: só a glicemia deste celular (nunca repassa a de quem se segue pelo GluSync).
        if (!preferences.isFollowerOnly.first()) mirrorManager.publish(reading)
    }

    /** No modo seguidor a janela flutuante mostra de quem é a glicemia. */
    private suspend fun floatingLabel(): String? =
        if (preferences.isFollowerOnly.first()) preferences.activeFollowedPatientName.first() else null

    private suspend fun updateWidget(reading: GlucoseReading, unit: GlucoseUnit, dark: Boolean) =
        widgetUpdater.update(reading, unit, dark)

    // A URL do GluSync é fixa e igual pra todo mundo (GluSyncConstants.BASE_URL), mas só é
    // regravada em DataStore no momento do login (AuthRepository.login/register). Sessão que já
    // estava logada quando o domínio mudou (ex.: Render renomeou o serviço) fica presa na URL
    // antiga pra sempre, já que não passa pela tela de login de novo — corrige aqui, uma vez por
    // início do serviço, antes de qualquer chamada de rede.
    private suspend fun migrateStaleBaseUrlIfNeeded() {
        val stored = preferences.baseUrl.first()
        if (stored.isNotBlank() && stored.trimEnd('/') != GluSyncConstants.BASE_URL) {
            preferences.saveBaseUrl(GluSyncConstants.BASE_URL)
        }
    }

    private suspend fun maybeCleanup() {
        val now = System.currentTimeMillis()
        if (now - lastCleanupMs < TimeUnit.HOURS.toMillis(24)) return
        lastCleanupMs = now

        // Trava: a hora do celular saltou dias (ou voltou) desde a última limpeza. Nesta rodada nada do
        // histórico sai; a próxima parte da hora de agora.
        val lastPrune = preferences.lastCleanupMs.first()
        val steadyClock = lastPrune > 0 && now - lastPrune in 0..TimeUnit.DAYS.toMillis(3)
        if (now - lastPrune !in 0 until TimeUnit.HOURS.toMillis(24)) preferences.saveLastCleanupMs(now)
        if (steadyClock && now - lastPrune >= TimeUnit.HOURS.toMillis(24)) pruneHistory(now)
        else if (lastPrune > 0 && !steadyClock) appLogger.usage("SERVICE", "Limpeza do histórico pulada: a hora do celular saltou",
            mapOf("ultima" to lastPrune, "agora" to now))

        // F1/T05 — retenção dos logs do app (texto + Room), corte fixo de 7 dias. Independente
        // da retenção de glicemia (não é dado de glicemia) — sempre roda.
        appLogger.prune(now - TimeUnit.DAYS.toMillis(AppLogger.RETENTION_DAYS.toLong()))
        withContext(Dispatchers.IO) { runCatching { com.gluview.app.util.ExportFiles.prune(this@GluSyncService) } }
        // Retenção dos logs de validação do oráculo Sibionics — corte de 7 dias (temporário).
        oracleLog.prune(now - TimeUnit.DAYS.toMillis(OracleLog.RETENTION_DAYS.toLong()))
    }

    private suspend fun pruneHistory(now: Long) {
        // Período de arrependimento: uma redução de retenção só é efetivada (e só então apaga
        // dado) 7 dias depois de escolhida — dá tempo do usuário desistir sem perder nada.
        val pendingAt = preferences.pendingRetentionChangeAtMs.first()
        if (pendingAt > 0 && now - pendingAt >= TimeUnit.DAYS.toMillis(7)) {
            preferences.commitPendingRetention(preferences.pendingRetentionDays.first())
        }

        // Retenção parametrizável (AppPreferences.dataRetentionDays) — histórico completo fica
        // no servidor (GluSync) quando há conta; em modo 100% local o aparelho é a única cópia.
        val retentionDays = preferences.dataRetentionDays.first()
        if (retentionDays != -1) {
            val cutoff = now - TimeUnit.DAYS.toMillis(retentionDays.coerceAtLeast(30).toLong())
            alertLogDao.deleteOlderThan(cutoff)
            // Plano 17 (D2): o diário NÃO segue a retenção da glicemia — ocupa pouco e é o histórico da pessoa.
        }
        // À parte: consulta a nuvem antes de apagar, e a leitura que chamou não pode esperar por ela.
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                val readings = repository.pruneOldReadings(retentionDays, now) // piso de 1 mês garantido lá dentro
                val sensors = sensorHistory.pruneOld()
                appLogger.usage("SERVICE", "Limpeza do histórico",
                    mapOf("retencaoDias" to retentionDays, "leituras" to readings.toString(), "sensores" to sensors))
            }.onFailure { e -> appLogger.error("SERVICE", "Falha na limpeza do histórico",
                mapOf("erro" to (e.message ?: e::class.simpleName.orEmpty()))) }
        }
    }

    // ── Envio ao GluSync via WebSocket (fonte BLE) ──────────────────────────────

    private val uploads = CloudUploadQueue(
        readings = { repository.getRecentReadings(it) },
        send = ::uploadAndTrack,
        sources = { repository.sensorSources() },
        loadCursor = { preferences.wsLastUploadedMs.first() },
        saveCursor = { preferences.saveWsLastUploadedMs(it) },
        loadLateFrom = { preferences.wsLateFromMs.first() },
        saveLateFrom = { preferences.saveWsLateFromMs(it) },
        onlyConfirmed = { GlucoseDisplayMode.fromId(preferences.glucoseDisplayMode.first()) == GlucoseDisplayMode.CONFIRMED_ONLY },
        account = { preferences.userEmail.first() },
        onBatch = { appLogger.usage("WS_UP", "Reenvio em lote", mapOf("qtd" to it)) }
    )

    /**
     * Publica a leitura no GluSync (SignalR GravarLeitura) — só AO VIVO por Wi-Fi, pra poupar
     * dados móveis. Em dados móveis, essa mesma leitura aparece como "prévia" periódica
     * ([uploadLatestPreviewOverMobile]) e é garantida por completo ao reconectar em Wi-Fi
     * ([startWifiUploadCatchup]). Idempotente; pula stale e já enviadas.
     */
    private suspend fun uploadReadingToCloud(reading: GlucoseReading) {
        if (preferences.localOnlyMode.first()) return
        if (reading.isStale) return
        if (!networkMonitor.isWifi()) return
        val dateMs = reading.epochMs.takeIf { it > 0 } ?: System.currentTimeMillis()
        uploads.live(dateMs, reading.sgvMgDl, ArrowMapper.toAssetName(reading.arrow), deviceOf(reading))
    }

    /**
     * Encaminha ao [gluSyncUploader] e acompanha sucesso/falha para o alerta de erro de
     * gravação persistente (>1h). Ponto único usado pelos 3 caminhos de envio (ao vivo,
     * reenvio em lote e prévia por dados móveis).
     */
    private suspend fun uploadAndTrack(dateMs: Long, sgvMgDl: Double, arrow: String, device: String): UploadResult {
        // ADR-0030 — conta sem a nuvem liberada: as leituras ficam só no aparelho. Não é falha
        // (não conta para o alerta de erro de gravação) e o cursor não avança: se a liberação
        // vier depois, o reenvio em lote manda o que estiver dentro da janela dele.
        if (!preferences.cloudUploadAllowed.first()) return UploadResult.FAILED
        val result = gluSyncUploader.uploadReading(dateMs, sgvMgDl, arrow, device)
        recordUploadResult(result == UploadResult.SENT)
        return result
    }

    /** Glicemia em teste (GS1 Eco) sobe marcada, para nenhum celular usá-la em dose. */
    private fun deviceOf(reading: GlucoseReading) = if (reading.unproven) EcoGlucoseEngine.DEVICE else uploadDevice

    private fun recordUploadResult(ok: Boolean) {
        if (ok) {
            serviceMonitor.recordSync()
            uploadFirstFailureMs = 0L
            if (uploadErrorAlerted) {
                uploadErrorAlerted = false
                lifecycleScope.launch(appLogger.crashGuard("WS_UP")) { alertLogDao.dismissByKind("upload_error") }
            }
            return
        }
        val now = System.currentTimeMillis()
        if (uploadFirstFailureMs == 0L) {
            uploadFirstFailureMs = now
            return
        }
        if (!uploadErrorAlerted && now - uploadFirstFailureMs >= TimeUnit.HOURS.toMillis(1)) {
            uploadErrorAlerted = true
            fireUploadErrorAlert()
        }
    }

    private fun fireUploadErrorAlert() {
        val res = inAppLanguage()
        val title = res.getString(com.gluview.app.R.string.notif_upload_error_title)
        val message = res.getString(com.gluview.app.R.string.notif_upload_error_text)
        appLogger.error("WS_UP", "Erro de gravação persistente (>1h sem sucesso)")
        lifecycleScope.launch(appLogger.crashGuard("WS_UP")) {
            alertLogDao.insert(AlertLogEntity(kind = "upload_error", title = title, message = message))
        }
        notificationHelper.showUploadErrorNotification(title, message)
    }

    /** Botão do alerta "upload_error": fecha a conexão de upload atual e reenvia o pendente. */
    private fun forceUploadReconnect() {
        appLogger.usage("WS_UP", "Reconexão manual solicitada pelo usuário")
        gluSyncUploader.stop()
        lifecycleScope.launch { flushPendingUploads() }
    }

    /** Reenvio em lote do que ficou só no aparelho (ver [CloudUploadQueue]). */
    private suspend fun flushPendingUploads() {
        if (preferences.localOnlyMode.first()) return
        uploads.flush()
    }

    /** Só flusha em dados móveis se a preferência permitir; por Wi-Fi sempre flusha. */
    private suspend fun maybeFlushPendingUploads() {
        if (networkMonitor.isWifi() || preferences.uploadOverMobileData.first()) {
            flushPendingUploads()
        }
    }

    /**
     * Em dados móveis, manda só a leitura MAIS RECENTE a cada ciclo — visibilidade "ao vivo"
     * sem gastar dados reenviando tudo que ficou pendente. NÃO avança o cursor real
     * (`wsLastUploadedMs`), então o que ficou pra trás (ex.: leituras 1-4 antes
     * da 5 ser mandada como prévia) continua marcado como pendente e é reenviado por completo,
     * de uma vez, quando reconectar em Wi-Fi ([startWifiUploadCatchup]/[flushPendingUploads]).
     * Reenviar a mesma leitura depois é inofensivo — o servidor faz upsert por
     * (usuário, timestamp).
     */
    private suspend fun uploadLatestPreviewOverMobile() {
        if (preferences.localOnlyMode.first()) return
        if (!preferences.uploadOverMobileData.first()) return
        val reading = repository.currentReading.value ?: return
        if (reading.isStale) return
        val dateMs = reading.epochMs.takeIf { it > 0 } ?: System.currentTimeMillis()
        uploadAndTrack(dateMs, reading.sgvMgDl, ArrowMapper.toAssetName(reading.arrow), deviceOf(reading))
    }

    /**
     * Enquanto em dados móveis, a cada X min manda a prévia da leitura mais recente
     * ([uploadLatestPreviewOverMobile]) — o intervalo é relido a cada ciclo, então mudar nas
     * configurações se aplica sem reiniciar o serviço.
     */
    private fun startMobileUploadCatchup() {
        mobileUploadCatchupJob?.cancel()
        mobileUploadCatchupJob = lifecycleScope.launch {
            while (true) {
                val intervalMin = preferences.uploadMobileIntervalMin.first()
                delay(TimeUnit.MINUTES.toMillis(intervalMin.toLong()))
                // Liberação da nuvem pode mudar a qualquer momento (concedida ou revogada no
                // servidor); só vai à rede quando a última consulta tem mais de 6 h.
                runCatching { cloudAccess.refreshIfStale() }
                if (!networkMonitor.isWifi()) uploadLatestPreviewOverMobile()
            }
        }
    }

    /**
     * Ao reconectar em Wi-Fi, reenvia IMEDIATAMENTE tudo que ficou pendente em dados móveis.
     * `drop(1)` ignora o snapshot inicial da rede (se o serviço já start com Wi-Fi ativo, isso
     * já é coberto pelo flush de startup em [startLocalSensor] — sem o drop, os dois corriam
     * juntos e mandavam o mesmo lote em dobro toda vez que o app abre com Wi-Fi ligado).
     */
    private fun startWifiUploadCatchup() {
        wifiUploadCatchupJob?.cancel()
        wifiUploadCatchupJob = lifecycleScope.launch {
            networkMonitor.isWifiFlow.drop(1).filter { it }.collect {
                appLogger.usage("WS_UP", "Wi-Fi conectado — reenviando pendências")
                flushPendingUploads()
            }
        }
    }

    // ── Modo Seguidor — leitura do paciente acompanhado ─────────────────────────

    /** Conta que só segue outras pessoas: nada de sensor, consulta ou tempo real próprios ao mesmo tempo. */
    private fun startFollowing() {
        pollingJob?.cancel()
        localReadingJob?.cancel()
        activeSource?.stop()
        activeSource = null
        stopSignalR()
        followed.start(lifecycleScope) { reading -> if (reading != null) updateNotificationForReading(reading) else showNoReading() }
    }

    /** Ninguém escolhido, ou paciente recém-trocado: o número do anterior sai de todo lugar. */
    private suspend fun showNoReading() {
        val mgr = getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager
        mgr.notify(NOTIF_ID_PERSISTENT, notificationHelper.buildPersistentNotification(
            withAppLanguage(preferences.appLanguage.first()).getString(com.gluview.app.R.string.notif_service_text)))
        widgetUpdater.clear()
        floatingWindow.update(null, floatingLabel())
    }

    // ── SignalR ───────────────────────────────────────────────────────────────

    /** Fecha a conexão e impede que uma ainda em preparo apareça depois. */
    private fun stopSignalR(): Unit = synchronized(signalRLock) {
        signalRJob?.cancel()
        signalRJob = null
        val old = hubConnection
        hubConnection = null   // antes do stop(): o onClosed dela não pode achar que ainda é a atual
        old?.stop()
        serviceMonitor.recordSignalR(false)
    }

    private fun startSignalR(): Unit = synchronized(signalRLock) {
        stopSignalR()
        // Build demo: não há servidor de tempo real (o DemoBackend só responde HTTP); o polling basta.
        if (com.gluview.app.demo.DemoMode.active) return@synchronized

        signalRJob = lifecycleScope.launch(Dispatchers.IO) {
            val baseUrl = preferences.baseUrl.first().trimEnd('/')
            if (baseUrl.isBlank()) return@launch
            val account = hubAccount()

            val connection = HubConnectionBuilder
                .create("$baseUrl/ws/live")
                // 300s: Render free tier pode ficar ~60-90s sem enviar pings;
                // deixar margem para não desconectar prematuramente.
                .withServerTimeout(300_000)
                .withKeepAliveInterval(15_000)
                .withAccessTokenProvider(Single.fromCallable {
                    runBlocking { preferences.accessToken.first() }
                })
                .build()

            connection.on("NovaMedicao", { dto: NovaMedicaoDto ->
                val reading = liveReading(dto, repository.currentReading.value, thresholds, System.currentTimeMillis()) ?: return@on
                // A consulta periódica pode ter trazido uma mais nova neste instante.
                if (repository.offerCloudReading(reading) !== reading) return@on
                alertManager.evaluate(reading)
                lifecycleScope.launch(appLogger.crashGuard("SERVICE")) { updateNotificationForReading(reading) }
            }, NovaMedicaoDto::class.java)

            val adopted = synchronized(signalRLock) {
                isActive.also { if (it) { hubConnection = connection; hubFor = account } }
            }
            if (!adopted) return@launch   // parou, ou já há outra a caminho; esta nem chegou a abrir
            connection.onClosed { e ->
                if (hubConnection == connection) serviceMonitor.recordSignalR(false)
                appLogger.error("SIGNALR", "Conexão encerrada", mapOf("erro" to (e?.message ?: "desconhecido")))
                if (hubConnection == connection) scheduleSignalRReconnect(connection)
            }
            connection.start().subscribe(
                {
                    // Fechada enquanto ainda conectava: não pode ficar aberta sem dono.
                    if (hubConnection != connection) { connection.stop(); return@subscribe }
                    signalRRetryMs = 30_000L   // reset backoff após conexão bem-sucedida
                    serviceMonitor.recordSignalR(true)
                    // O servidor só manda as leituras a quem assina o paciente, mesmo sendo a própria conta.
                    val self = accountIdOf(runBlocking { preferences.accessToken.first() })
                    if (self == null) appLogger.error("SIGNALR", "Sem identificador da conta: leituras só pela consulta")
                    else runCatching { connection.send("SubscribePatient", self) }
                        .onFailure { e -> appLogger.error("SIGNALR", "Falha ao assinar as leituras", mapOf("erro" to (e.message ?: "?"))) }
                    appLogger.usage("SIGNALR", "Conectado", mapOf("url" to "$baseUrl/ws/live"))
                },
                { err ->
                    if (hubConnection == connection) serviceMonitor.recordSignalR(false)
                    val msg = err?.message
                    appLogger.error("SIGNALR", "Falha ao conectar", mapOf("erro" to (msg ?: "desconhecido")))
                    // Access token (validade 1h) pode ter expirado sem nenhuma chamada REST no
                    // meio pra renová-lo sozinha (TokenAuthenticator só cobre o caminho OkHttp).
                    // Sem isso, reconectaria pra sempre com o mesmo token vencido.
                    if (tokenRefresher.isAuthFailure(msg)) {
                        lifecycleScope.launch(Dispatchers.IO) {
                            if (tokenRefresher.refresh()) {
                                appLogger.usage("SIGNALR", "Token renovado — reconectando")
                                signalRRetryMs = 30_000L
                                if (hubConnection == connection) startSignalR()
                            } else if (hubConnection == connection) {
                                scheduleSignalRReconnect(connection)
                            }
                        }
                    } else {
                        // onClosed não dispara quando start() falha; retry explícito necessário
                        scheduleSignalRReconnect(connection)
                    }
                }
            )
        }
    }

    // Backoff exponencial: 30s → 60s → 120s → 300s (máx).
    // Reduz o "storm" de reconexões durante falhas persistentes (ex: servidor frio no Render).
    private fun scheduleSignalRReconnect(fromConnection: HubConnection) {
        val delay = signalRRetryMs
        signalRRetryMs = (signalRRetryMs * 2).coerceAtMost(300_000L)
        lifecycleScope.launch(Dispatchers.IO) {
            delay(delay)
            if (hubConnection == fromConnection) startSignalR()
        }
    }

    /** Limites de Ajustes > Alertas, mantidos atualizados desde o onCreate (L2). */
    @Volatile private var thresholds = GlucoseThresholds.DEFAULT

    // Regra única de zona (GlucoseThresholds — a mesma do AlertEngine.ClassifyZone do GluSync),
    // com os limites do usuário; antes 55/70/180/250 fixos (L2).
    // ── Renovação proativa do access token ──────────────────────────────────────
    // O access token dura 1h; se expirar sem nenhuma chamada REST no meio tempo (comum no modo
    // BLE puro), o SignalR passa a falhar com negotiate 401 pra sempre (ver TokenRefresher.kt).
    // Loop PRÓPRIO (não acoplado ao callback de leitura do sensor) — se o BLE parar de entregar
    // leituras (ex.: sensor com falha de decodificação), essa checagem continua rodando do
    // mesmo jeito, então nunca fica "presa" esperando um evento que não vem.
    private fun startTokenProactiveRefresh() {
        tokenRefreshJob?.cancel()
        tokenRefreshJob = lifecycleScope.launch {
            while (true) {
                if (preferences.hasAccount.first() && !preferences.localOnlyMode.first()) {
                    runCatching { maybeRefreshTokenProactively() }
                        .onFailure { e ->
                            appLogger.error("AUTH", "Falha na checagem de renovação proativa", mapOf("erro" to (e.message ?: "?")))
                        }
                }
                delay(TimeUnit.MINUTES.toMillis(5))
            }
        }
    }

    private suspend fun maybeRefreshTokenProactively() {
        val expiresAt = preferences.accessTokenExpiresAtMs.first()
        if (expiresAt <= 0L) return // desconhecido (sessão de antes desta chave existir) — nada a antecipar
        val now = System.currentTimeMillis()
        if (expiresAt - now > TOKEN_REFRESH_MARGIN_MS) return
        if (tokenRefresher.refresh()) {
            appLogger.usage("AUTH", "Token renovado proativamente", mapOf("faltavamMs" to (expiresAt - now)))
        }
    }

    // ── F6 — Acompanhamento: observa convites/aceites e notifica localmente ────
    // Decisão de projeto: alerta/decisão fica no GluView (local), não no GluSync — por isso
    // isso é um poll periódico do próprio app, sem depender de push do servidor.

    private fun startCaregiverInviteWatch() {
        caregiverWatchJob?.cancel()
        caregiverWatchJob = lifecycleScope.launch {
            while (true) {
                if (preferences.hasAccount.first() && !preferences.localOnlyMode.first()) {
                    runCatching { checkCaregiverInvites() }
                        .onFailure { e ->
                            appLogger.error("CAREGIVER", "Falha ao checar convites", mapOf("erro" to (e.message ?: "?")))
                        }
                }
                delay(TimeUnit.MINUTES.toMillis(5))
            }
        }
    }

    private suspend fun checkCaregiverInvites() {
        val myId = caregiverRepository.me().id
        val links = caregiverRepository.links()
        val notifiedReceived = preferences.notifiedInvitesReceived.first()
        val notifiedAccepted = preferences.notifiedInvitesAccepted.first()
        val res = withAppLanguage(preferences.appLanguage.first())

        for (link in links) {
            val iAmFollower = link.iAmFollower(myId)
            val otherName = link.otherPartyName(myId)

            // Convite recebido: alguém me convidou e eu ainda não respondi nem fui avisado.
            if (link.status == "pending" && link.initiatedBy != myId && link.id !in notifiedReceived) {
                // Quem convida para eu SEGUIR é o paciente (quer compartilhar); senão, pede para me seguir.
                val message = res.getString(
                    if (iAmFollower) com.gluview.app.R.string.notif_caregiver_invite_share
                    else com.gluview.app.R.string.notif_caregiver_invite_follow,
                    otherName
                )
                val title = res.getString(com.gluview.app.R.string.notif_caregiver_invite_title)
                alertLogDao.insert(AlertLogEntity(kind = "caregiver_invite", title = title, message = message))
                notificationHelper.showCaregiverNotification(title, message, NotificationHelper.NOTIF_ID_CAREGIVER_INVITE)
                preferences.markInviteReceivedNotified(link.id)
                appLogger.usage("CAREGIVER", "Convite recebido notificado", mapOf("linkId" to link.id))
            }

            // Convite aceito: SÓ quando aceito (não em recusa/revogação) — e só quem convidou é avisado.
            if (link.status == "accepted" && link.initiatedBy == myId && link.id !in notifiedAccepted) {
                val message = res.getString(com.gluview.app.R.string.notif_caregiver_accepted_text, otherName)
                val title = res.getString(com.gluview.app.R.string.notif_caregiver_accepted_title)
                alertLogDao.insert(AlertLogEntity(kind = "caregiver_accepted", title = title, message = message))
                notificationHelper.showCaregiverNotification(title, message, NotificationHelper.NOTIF_ID_CAREGIVER_ACCEPTED)
                preferences.markInviteAcceptedNotified(link.id)
                appLogger.usage("CAREGIVER", "Convite aceito notificado", mapOf("linkId" to link.id))
            }
        }
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    override fun onDestroy() {
        alive = false
        heartbeat.detach()
        appLogger.usage("SERVICE", "Serviço encerrado")
        runCatching { unregisterReceiver(bedsidePowerReceiver) }
        runCatching { unregisterReceiver(timeChangeReceiver) }
        floatingWindow.shutdown()
        mirrorManager.stop()
        sourceSetupJob?.cancel()
        localReadingJob?.cancel()
        pollingJob?.cancel()
        mobileUploadCatchupJob?.cancel()
        wifiUploadCatchupJob?.cancel()
        caregiverWatchJob?.cancel()
        followed.stop()
        tokenRefreshJob?.cancel()
        visualRefreshTickJob?.cancel()
        stopSignalR()
        activeSource?.stop()
        activeSource = null
        gluSyncUploader.stop()
        serviceMonitor.recordStopped()
        super.onDestroy()
    }
}
