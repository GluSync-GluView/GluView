package com.gluview.app.wear

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.gluview.app.alert.AlertType
import com.gluview.app.alert.wearableKind
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.sibionics.GlucoseDisplayMode
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.util.GluSyncConstants
import com.gluview.app.util.GlucoseGraphRenderer
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.applyDisplayMode
import com.gluview.app.util.personLabel
import com.gluview.app.util.toGraphReading
import com.gluview.wear.contract.FaceAck
import com.gluview.wear.contract.SnapshotSource
import com.gluview.wear.contract.SnapshotUnit
import com.gluview.wear.contract.SnapshotZone
import com.gluview.wear.contract.WatchFaceSnapshot
import com.gluview.wear.contract.WearAlarmConfig
import com.gluview.wear.contract.WearOwner
import com.gluview.wear.contract.WearPaths
import com.gluview.wear.contract.WearToken
import com.gluview.wear.contract.WearTokenRefusal
import com.gluview.wearables.core.WearableAlertSettings
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import com.gluview.wearables.core.SendResult
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/** Situação do relógio Wear OS vista do celular (card da tela Wearables, Fase 8). */
sealed interface WearStatus {
    /** Sem Google Play Services/Wearable no celular (ex.: Android sem serviços do Google). */
    data object Unavailable : WearStatus
    /** Nenhum relógio Wear OS conectado agora. */
    data object NoWatch : WearStatus
    /** Relógio conectado, mas sem o GluView instalado nele. */
    data class AppMissing(val watchName: String) : WearStatus
    /** Relógio conectado com o GluView: tudo pronto. */
    data class Ready(val watchName: String) : WearStatus
}

/**
 * Ponte celular → relógio Wear OS (Fase 5 do plano Projeto DM1/GluView/14_).
 *
 * A cada leitura nova, monta um [WatchFaceSnapshot] (contrato do módulo :wear-contract), desenha o
 * minigráfico AQUI no celular (mesmo [GlucoseGraphRenderer] do visor da Mi Band, variante WATCH — o
 * relógio não roda o renderizador, poupa bateria) e publica em [WearPaths.READING] como DataItem
 * urgente. Junto, entrega o token de acesso em [WearPaths.TOKEN] por mensagem direta (plano B da
 * Fase 7) — ou [WearToken.CLEARED] em modo só-local, sem conta ou acompanhando outra pessoa. Tudo leva a
 * marca de quem é ([WearOwner]), e o relógio apaga o que for de outra conta ou pessoa.
 *
 * Tudo é "melhor esforço": sem Play Services, sem relógio ou com falha de rede, nada quebra no
 * celular — só registra no log. O relógio decide sozinho quando o dado ficou velho.
 */
@Singleton
class WearBridge @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: AppPreferences,
    private val repository: GlucoseRepository,
    private val wearCredential: WearCredentialProvider,
    private val daySync: WearDaySync,
    // Mesma fonte do visor da Mi Band (MiBand6WatchFaceApplier.snapshotRuntime): sensor e bateria.
    private val sensorStatus: com.gluview.app.data.sibionics.SibionicsStatusHolder,
) {
    private val tag = "WearBridge"
    private val mutex = Mutex()
    /** Última leitura enviada (hora da medição e de quem é). */
    @Volatile private var lastSent: Pair<Long, String>? = null
    /** De quem o relógio já sabe que são os dados. */
    @Volatile private var sentOwner: String? = null

    private val dataClient by lazy { Wearable.getDataClient(context) }
    private val messageClient by lazy { Wearable.getMessageClient(context) }
    private val capabilityClient by lazy { Wearable.getCapabilityClient(context) }
    private val nodeClient by lazy { Wearable.getNodeClient(context) }

    /** Chamado pelo serviço a cada leitura nova. Ignora repetição da mesma medição. */
    suspend fun onNewReading(reading: GlucoseReading) {
        if (com.gluview.app.demo.DemoMode.active) return // Plano 24, P5: nada sai do aparelho na demonstração.
        if (reading.epochMs <= 0L) return
        mutex.withLock {
            runCatching {
                val source = prefs.wearSource()
                // Ainda em memória a de quem se acompanhava antes: não vai com a marca de outra pessoa.
                if (reading.patientId != source.followedId) return
                if (lastSent == reading.epochMs to source.owner) return
                // Sem relógio com o app, não gasta nada (nem desenha o gráfico).
                val nodes = watchNodesWithApp() ?: return
                if (nodes.isEmpty()) return
                announceOwner(source.owner)
                sendReading(reading, source.owner)
                sendToken(nodes, source)
                lastSent = reading.epochMs to source.owner
            }.onFailure { Log.w(tag, "Falha ao enviar ao relógio: ${it.message}") }
        }
    }

    /** Força o reenvio da leitura atual (botão do card; "sincronizar agora" pedido pelo relógio). */
    suspend fun resendCurrent(): Boolean {
        if (com.gluview.app.demo.DemoMode.active) return false // Plano 24, P5: nada sai do aparelho na demonstração.
        val reading = repository.currentReading.value ?: return false
        lastSent = null
        onNewReading(reading)
        return lastSent?.first == reading.epochMs
    }

    /**
     * Unidade, limites, formato de hora ou prazo do "sem sinal" mudou: o relógio recebe na hora, sem esperar a próxima
     * leitura. A faixa da leitura atual é refeita com os limites novos (a de quem se acompanha já vem pronta).
     */
    suspend fun onDisplaySettingsChanged() {
        if (com.gluview.app.demo.DemoMode.active) return
        repository.currentReading.value?.let { r ->
            lastSent = null
            onNewReading(if (r.patientId != null) r else
                r.copy(zone = prefs.glucoseThresholds.first().classify(r.sgvMgDl, r.arrow, uncalibratedMgDl = r.uncalibratedMgDl)))
        }
        daySync.request()
    }

    /** O servidor recusou a credencial que está no relógio: joga fora a guardada e manda outra. */
    suspend fun onCredentialRefused(refusal: WearTokenRefusal) {
        if (wearCredential.refused(refusal.fingerprint)) resendCurrent()
    }

    /**
     * Conta ao relógio de quem são os dados agora. Quando muda (outra conta, ninguém na conta, outra pessoa
     * acompanhada), ele apaga o que era de antes. Repetir a mesma marca não gera tráfego.
     */
    suspend fun syncOwner() {
        if (com.gluview.app.demo.DemoMode.active) return
        mutex.withLock {
            runCatching { announceOwner(prefs.wearSource().owner) }
                .onFailure { Log.i(tag, "Troca de conta não enviada ao relógio: ${it.message}") }
        }
    }

    /** Chamar antes de encerrar a sessão: é com ela que o servidor revoga a chave do relógio. */
    suspend fun revokeCredential() = wearCredential.revoke()

    /** A pessoa saiu da conta: o relógio apaga a leitura e para de buscar na nuvem. Chamar com a sessão já encerrada. */
    suspend fun onSignedOut() {
        wearCredential.clear()
        syncOwner()
        syncAlarmConfig()
    }

    private suspend fun announceOwner(owner: String) {
        val before = sentOwner
        if (owner == before) return
        lastSent = null
        val request = PutDataMapRequest.create(WearPaths.ACCOUNT).apply { dataMap.putString(WearOwner.KEY, owner) }
            .asPutDataRequest().setUrgent()
        withTimeoutOrNull(5_000) { dataClient.putDataItem(request).await() } ?: error("sem resposta do Data Layer")
        sentOwner = owner
        // Também por mensagem: chega na hora e um relógio com a versão anterior do app só entende esta.
        if (before != null || owner == WearOwner.NOBODY) watchNodesWithApp(nearbyOnly = false).orEmpty().forEach { (id, _) ->
            runCatching { withTimeoutOrNull(5_000) { messageClient.sendMessage(id, WearPaths.TOKEN, WearToken.encode(WearToken.CLEARED)).await() } }
        }
        if (before != null) daySync.request()
    }

    suspend fun status(): WearStatus = runCatching {
        val connected = withTimeoutOrNull(5_000) { nodeClient.connectedNodes.await() }
            ?: return WearStatus.NoWatch
        if (connected.isEmpty()) return WearStatus.NoWatch
        val withApp = watchNodesWithApp().orEmpty()
        val node = withApp.firstOrNull()
        if (node != null) WearStatus.Ready(node.second)
        else WearStatus.AppMissing(connected.first().displayName)
    }.getOrElse {
        Log.i(tag, "Wearable indisponível: ${it.message}")
        WearStatus.Unavailable
    }

    /** Algum relógio conectado tem Watch Face Push (Wear OS 6+ com o GluView)? */
    suspend fun watchSupportsFacePush(): Boolean = runCatching {
        val info = withTimeoutOrNull(5_000) {
            capabilityClient.getCapability(WearPaths.CAPABILITY_FACE_PUSH, CapabilityClient.FILTER_REACHABLE).await()
        }
        info?.nodes?.any { it.isNearby } == true
    }.getOrDefault(false)

    /**
     * Plano 16, W3: entrega o visor (APK validado + token) ao relógio como Asset em
     * [WearPaths.WATCHFACE] e espera a resposta em [WearPaths.WATCHFACE_ACK]. null = sem resposta
     * no prazo (o relógio pode instalar depois, quando o Data Layer entregar).
     */
    suspend fun sendFace(apk: java.io.File, token: String, timeoutMs: Long = 60_000): FaceAck? {
        if (com.gluview.app.demo.DemoMode.active) return null // Plano 24, P5: nada sai do aparelho na demonstração.
        val answer = kotlinx.coroutines.CompletableDeferred<FaceAck>()
        val listener = com.google.android.gms.wearable.MessageClient.OnMessageReceivedListener { event ->
            if (event.path == WearPaths.WATCHFACE_ACK) FaceAck.decode(event.data)?.let { answer.complete(it) }
        }
        withTimeoutOrNull(SEND_LIMIT_MS) { messageClient.addListener(listener).await(); true } ?: return null
        try {
            val request = PutDataMapRequest.create(WearPaths.WATCHFACE).apply {
                dataMap.putAsset(WearPaths.ASSET_FACE, Asset.createFromBytes(apk.readBytes()))
                dataMap.putString(WearPaths.K_FACE_TOKEN, token)
                dataMap.putLong(WearPaths.K_FACE_SENT_AT, System.currentTimeMillis())
            }.asPutDataRequest().setUrgent()
            withTimeoutOrNull(FACE_LIMIT_MS) { dataClient.putDataItem(request).await() } ?: return null
            return withTimeoutOrNull(timeoutMs) { answer.await() }
        } finally {
            messageClient.removeListener(listener)
        }
    }

    @Volatile private var sentAlarmConfig: WearAlarmConfig? = null
    @Volatile private var lastWarmupUntilMs = 0L

    /**
     * Entrega ao relógio o que ele precisa para avisar sozinho. DataItem: chega quando o relógio voltar, e
     * repetir o mesmo conteúdo não gera tráfego. null em [warmupUntilMs]/[silencedUntilMs] = manter/ler o salvo.
     */
    suspend fun syncAlarmConfig(warmupUntilMs: Long? = null, silencedUntilMs: Long? = null) {
        if (com.gluview.app.demo.DemoMode.active) return
        warmupUntilMs?.let { lastWarmupUntilMs = it }
        runCatching {
            val rules = com.gluview.app.wearables.hub.WearablesHub.decode(com.gluview.app.wearables.hub.WearableFamily.WEAR_OS,
                prefs.wearableAlerts(com.gluview.app.wearables.hub.WearableFamily.WEAR_OS.id).first(), false)
            val zones = GlucoseZone.entries.associateWith { z -> OWN_ALARM_TYPES.filter { prefs.isAlertEnabled(z, it) }.toSet() }
            val cloud = prefs.wearSource().cloud
            val config = buildAlarmConfig(
                noSignal = prefs.wearOwnNoSignal.first(), lowHigh = prefs.wearOwnLowHigh.first() && cloud,
                limits = prefs.glucoseThresholds.first(), rules = rules, zones = zones,
                silencedUntilMs = silencedUntilMs ?: prefs.alertSilencedUntilMs.first(), warmupUntilMs = lastWarmupUntilMs,
                repeatMin = if (prefs.reAlarmEnabled.first()) prefs.reAlarmInterval.first() else 0,
                quietHours = if (prefs.quietPeriodEnabled.first()) prefs.quietStartHour.first() to prefs.quietEndHour.first() else null,
            )
            if (config == sentAlarmConfig) return
            val request = PutDataMapRequest.create(WearPaths.ALARM_CONFIG).apply {
                config.toMap().forEach { (k, v) ->
                    when (v) {
                        is Int -> dataMap.putInt(k, v)
                        is Long -> dataMap.putLong(k, v)
                        is Boolean -> dataMap.putBoolean(k, v)
                        is String -> dataMap.putString(k, v)
                    }
                }
            }.asPutDataRequest().setUrgent()
            withTimeoutOrNull(5_000) { dataClient.putDataItem(request).await() } ?: return
            sentAlarmConfig = config
        }.onFailure { Log.i(tag, "Avisos próprios do relógio não enviados: ${it.message}") }
    }

    /** Conta ao relógio que o celular já avisou [kind], para ele não repetir. Só com os avisos próprios ligados. */
    suspend fun notePhoneAlert(kind: String) {
        if (!prefs.wearOwnNoSignal.first() && !prefs.wearOwnLowHigh.first()) return
        runCatching {
            watchNodesWithApp(nearbyOnly = false).orEmpty().forEach { (id, _) ->
                withTimeoutOrNull(5_000) { messageClient.sendMessage(id, WearPaths.PHONE_ALERTED, kind.toByteArray()).await() }
            }
        }
    }

    /** (id, nome) dos relógios conectados que anunciam o GluView; null se a API não existe aqui. */
    /**
     * Plano 21, F7.1 — alerta no relógio, com a vibração escolhida (mensagem: chega na hora ou não chega;
     * alerta velho entregue depois engana). [SendResult.DELIVERED] só com a resposta do relógio; mensagem que saiu
     * e ficou sem resposta (relógio sem o app, ou com um GluView antigo) é [SendResult.UNCONFIRMED].
     */
    suspend fun sendAlert(alert: com.gluview.wear.contract.WearAlert): SendResult = runCatching {
        // Alerta vai a todo relógio ALCANÇÁVEL com o app, perto ou não: a mensagem pode ir pela nuvem
        // (no par de emuladores o relógio aparece com rota "cloud" e isNearby=false, e nada chegava).
        // Sem resposta da capacidade (no par de emuladores ela vinha vazia), vai aos relógios conectados:
        // num relógio sem o app a mensagem só é descartada.
        val nodes = watchNodesWithApp(nearbyOnly = false).orEmpty().ifEmpty {
            runCatching { withTimeoutOrNull(5_000) { nodeClient.connectedNodes.await() }.orEmpty().map { it.id to it.displayName } }
                .onFailure { Log.w(tag, "Relógios conectados: ${it.message}") }.getOrDefault(emptyList())
        }
        Log.i(tag, "Alerta para o relógio: ${nodes.size} relógio(s)")
        if (nodes.isEmpty()) return SendResult.FAILED
        val bytes = com.gluview.wear.contract.WearAlert.encode(alert)
        val shown = kotlinx.coroutines.CompletableDeferred<Unit>()
        val listener = com.google.android.gms.wearable.MessageClient.OnMessageReceivedListener { event ->
            if (event.path == WearPaths.ALERT_ACK && event.data.toString(Charsets.UTF_8) == alert.id.toString()) shown.complete(Unit)
        }
        // Sem o ouvinte o alerta sai do mesmo jeito, só fica sem confirmação.
        runCatching { withTimeoutOrNull(ALERT_LISTEN_MS) { messageClient.addListener(listener).await() } }
        try {
            var sent = false
            nodes.forEach { (id, _) ->
                sent = runCatching { withTimeoutOrNull(10_000) { messageClient.sendMessage(id, WearPaths.ALERT, bytes).await() } != null }
                    .getOrDefault(false) || sent
            }
            when {
                !sent -> SendResult.FAILED
                withTimeoutOrNull(ALERT_ACK_MS) { shown.await(); true } == true -> SendResult.DELIVERED
                else -> SendResult.UNCONFIRMED
            }
        } finally {
            messageClient.removeListener(listener)
        }
    }.onFailure { Log.w(tag, "Alerta para o relógio falhou: ${it.message}") }.getOrDefault(SendResult.FAILED)

    private suspend fun watchNodesWithApp(nearbyOnly: Boolean = true): List<Pair<String, String>>? = runCatching {
        val info = withTimeoutOrNull(5_000) {
            capabilityClient.getCapability(WearPaths.CAPABILITY, CapabilityClient.FILTER_REACHABLE).await()
        } ?: return emptyList()
        info.nodes.filter { !nearbyOnly || it.isNearby }.map { it.id to it.displayName }
    }.onFailure { Log.w(tag, "Capacidade do relógio: ${it.message}") }.getOrNull()

    private suspend fun sendReading(reading: GlucoseReading, owner: String) {
        val limits = prefs.glucoseThresholds.first()
        val unit = GlucoseUnit.fromString(prefs.glucoseUnit.first())
        val snapshot = buildSnapshot(
            reading, limits, unit,
            use24h = prefs.timeFormat.first() != "H12",
            staleAfterMin = prefs.sensorNoSignalMin.first(),
            sensor = sensorStatus.status.value,
            phoneBatteryPct = com.gluview.app.util.PhoneBattery.currentPercent(context),
            owner = owner,
        )
        val graphPng = renderGraph(limits, unit)

        val request = PutDataMapRequest.create(WearPaths.READING).apply {
            snapshot.toMap().forEach { (k, v) ->
                when (v) {
                    is Int -> dataMap.putInt(k, v)
                    is Long -> dataMap.putLong(k, v)
                    is Boolean -> dataMap.putBoolean(k, v)
                    is String -> dataMap.putString(k, v)
                }
            }
            graphPng?.let { dataMap.putAsset(WearPaths.ASSET_GRAPH, Asset.createFromBytes(it)) }
        }.asPutDataRequest().setUrgent()
        // Com limite: isto roda dentro do mutex, e o Play Services travado parava também as leituras seguintes.
        withTimeoutOrNull(SEND_LIMIT_MS) { dataClient.putDataItem(request).await() } ?: error("sem resposta do Data Layer")
    }

    private suspend fun sendToken(nodes: List<Pair<String, String>>, source: WearSource) {
        val token = currentToken(source)
        val bytes = WearToken.encode(token)
        // A leitura já foi: um relógio que não recebeu a credencial recebe na próxima.
        nodes.forEach { (id, _) ->
            runCatching { withTimeoutOrNull(5_000) { messageClient.sendMessage(id, WearPaths.TOKEN, bytes).await() } ?: error("sem resposta") }
                .onFailure { Log.i(tag, "Credencial não entregue ao relógio: ${it.message}") }
        }
    }

    private suspend fun currentToken(source: WearSource): WearToken {
        // Acompanhando outra pessoa, também não: a credencial busca a glicemia da própria conta.
        if (!source.cloud) { wearCredential.revoke(); return WearToken.CLEARED }
        val token = prefs.accessToken.first()
        val expires = prefs.accessTokenExpiresAtMs.first()
        if (token.isBlank() || expires <= 0L) { wearCredential.clear(); return WearToken.CLEARED }
        val baseUrl = prefs.baseUrl.first().ifBlank { GluSyncConstants.BASE_URL }.trimEnd('/')
        // Credencial própria do relógio (só leitura, 30 dias): o relógio segue buscando na nuvem com o
        // celular longe. Sem ela (servidor antigo, sem rede), o token curto do celular, como antes.
        wearCredential.current(source.owner)?.let { (key, keyExpires) -> return WearToken(key, baseUrl, keyExpires, source.owner) }
        return WearToken(token, baseUrl, expires, source.owner)
    }

    /** Minigráfico das últimas 3 h, 400×160, fundo preto (variante WATCH). Falha → sem gráfico. */
    private suspend fun renderGraph(limits: GlucoseThresholds, unit: GlucoseUnit): ByteArray? = runCatching {
        val fromMs = System.currentTimeMillis() - GRAPH_HOURS * 3_600_000L
        val mode = GlucoseDisplayMode.fromId(prefs.glucoseDisplayMode.first())
        val points = repository.getRecentReadingsForNotification(fromMs)
            .map { it.toGraphReading() }.applyDisplayMode(mode)
        if (points.isEmpty()) return@runCatching null
        val bmp = GlucoseGraphRenderer.renderWatchface(
            points, GRAPH_W, GRAPH_H, GRAPH_HOURS,
            hipo = limits.low, hiper = limits.high, unit = unit,
            urgentLow = limits.urgentLow, urgentHigh = limits.urgentHigh,
        )
        ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            out.toByteArray()
        }
    }.getOrNull()

    companion object {
        private const val SEND_LIMIT_MS = 10_000L
        /** O alerta não espera mais que isto para começar a ouvir a resposta. */
        private const val ALERT_LISTEN_MS = 2_000L
        private const val ALERT_ACK_MS = 10_000L
        /** O visor leva o APK junto: pelo Bluetooth demora mais. */
        private const val FACE_LIMIT_MS = 30_000L
        private const val GRAPH_HOURS = 3
        private const val GRAPH_W = 400
        private const val GRAPH_H = 160

        private val OWN_ALARM_TYPES = listOf(AlertType.NOTIFICATION, AlertType.ALARM, AlertType.DND)

        /**
         * Ajustes do celular → avisos próprios do relógio. Faixa sem nenhum alerta ligado no celular também não
         * toca no relógio; a que só tem notificação respeita o silêncio noturno, como no celular. "Sem leitura"
         * não depende disso: quem liga este aviso no relógio quer ser avisado, e de noite também. Puro, testado.
         */
        fun buildAlarmConfig(
            noSignal: Boolean, lowHigh: Boolean, limits: GlucoseThresholds, rules: WearableAlertSettings,
            zones: Map<GlucoseZone, Set<AlertType>>, silencedUntilMs: Long, warmupUntilMs: Long, repeatMin: Int,
            quietHours: Pair<Int, Int>?,
        ): WearAlarmConfig {
            fun vibration(z: GlucoseZone): List<Long> = rules.ruleFor(z.wearableKind()).style.segmentsMs.toList()
            val low = zones.filter { (z, types) -> z != GlucoseZone.NORMAL && z != GlucoseZone.STALE && types.isNotEmpty() }
            return WearAlarmConfig(
                noSignal = noSignal, lowHigh = lowHigh,
                urgentLowMgdl = limits.urgentLow.roundToInt(), lowMgdl = limits.low.roundToInt(),
                highMgdl = limits.high.roundToInt(), urgentHighMgdl = limits.urgentHigh.roundToInt(),
                vibrations = low.keys.associate { it.name to vibration(it) } + (WearAlarmConfig.KIND_STALE to vibration(GlucoseZone.STALE)),
                silencedUntilMs = silencedUntilMs, warmupUntilMs = warmupUntilMs, repeatMin = repeatMin.coerceIn(0, 120),
                quietStartHour = quietHours?.first ?: -1, quietEndHour = quietHours?.second ?: -1,
                quietKinds = low.filterValues { it == setOf(AlertType.NOTIFICATION) }.keys.map { it.name }.toSet(),
            )
        }

        /** Leitura do app → contrato. Puro, testado em WearBridgeTest. */
        fun buildSnapshot(
            reading: GlucoseReading,
            limits: GlucoseThresholds,
            unit: GlucoseUnit,
            use24h: Boolean,
            staleAfterMin: Int,
            sensor: com.gluview.app.data.sibionics.SibionicsSensorStatus? = null,
            phoneBatteryPct: Int? = null,
            owner: String? = null,
        ) = WatchFaceSnapshot(
            sgvMgdl = reading.sgvMgDl.roundToInt(),
            deltaMgdl = reading.delta,
            direction = nightscoutDirection(reading.direction.ifBlank { reading.arrow }),
            measuredAtMs = reading.epochMs,
            zone = zoneOf(reading, limits),
            urgentLowMgdl = limits.urgentLow.roundToInt(),
            lowMgdl = limits.low.roundToInt(),
            highMgdl = limits.high.roundToInt(),
            urgentHighMgdl = limits.urgentHigh.roundToInt(),
            unit = if (unit == GlucoseUnit.MMOL_L) SnapshotUnit.MMOL_L else SnapshotUnit.MG_DL,
            use24h = use24h,
            source = SnapshotSource.PHONE,
            staleAfterMin = staleAfterMin.coerceIn(1, 120),
            sensorStartMs = sensor?.sensorStartMs?.takeIf { it > 0 },
            sensorConnected = sensor?.connected,
            phoneBatteryPct = phoneBatteryPct?.takeIf { it in 0..100 },
            rangeMark = reading.rangeMark?.label,
            owner = owner,
            subject = reading.personLabel(),
        )

        /**
         * O app guarda a direção ora como nome Nightscout ("Flat", fontes BLE/entries), ora como a
         * seta ("→", "↓↓", caminho da nuvem). O contrato usa sempre o nome Nightscout.
         */
        fun nightscoutDirection(raw: String): String = WatchFaceSnapshot.directionName(raw)

        // STALE não vai para o relógio: lá a idade é recalculada pelo relógio do próprio relógio.
        private fun zoneOf(reading: GlucoseReading, limits: GlucoseThresholds): SnapshotZone {
            val zone = if (reading.zone == GlucoseZone.STALE) limits.classify(reading.sgvMgDl, reading.arrow, uncalibratedMgDl = reading.uncalibratedMgDl) else reading.zone
            return when (zone) {
                GlucoseZone.URGENT_LOW -> SnapshotZone.URGENT_LOW
                GlucoseZone.LOW -> SnapshotZone.LOW
                GlucoseZone.HIGH -> SnapshotZone.HIGH
                GlucoseZone.URGENT_HIGH -> SnapshotZone.URGENT_HIGH
                GlucoseZone.QUICK_DROP -> SnapshotZone.QUICK_DROP
                GlucoseZone.NORMAL, GlucoseZone.STALE -> SnapshotZone.NORMAL
            }
        }
    }
}
