package com.gluview.app.watchface.miband

import android.content.Context
import android.util.Log
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.sibionics.GlucoseDisplayMode
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.ui.screen.watchface.WatchFaceRuntimeData
import com.gluview.app.ui.screen.watchface.watchFaceWords
import com.gluview.app.util.ArrowMapper
import com.gluview.app.util.GlucoseGraphRenderer
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.PhoneBattery
import com.gluview.app.util.TimeFormat
import com.gluview.app.util.applyDisplayMode
import com.gluview.app.util.epochMsToTimeOfDay
import com.gluview.app.util.withAppLanguage
import com.gluview.app.util.toGraphReading
import com.gluview.app.util.personLabel
import com.gluview.app.watchface.WatchFaceDesign
import com.gluview.app.watchface.showsGlucose
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Monta o visor da Mi Band com os dados atuais (glicemia, delta, seta, gráfico) e o envia por
 * BLE. Ponto único usado pelo botão manual (MiBandViewModel), pelo envio de um visor desenhado
 * no editor ([sendDrawn]) e pelo envio automático do GluSyncService ([maybeAutoSend], intervalo
 * dia/noite configurável ou a cada leitura), que manda de novo o visor que está na pulseira: o
 * desenhado ou o padrão.
 */
@Singleton
class MiBandWatchFacePusher internal constructor(
    private val context: Context,
    private val prefs: AppPreferences,
    private val repository: GlucoseRepository,
    private val uploader: MiBandUploader,
    private val statusHolder: SibionicsStatusHolder,
    private val clock: () -> Long
) {
    @Inject constructor(
        @ApplicationContext context: Context, prefs: AppPreferences, repository: GlucoseRepository,
        uploader: MiBandUploader, statusHolder: SibionicsStatusHolder
    ) : this(context, prefs, repository, uploader, statusHolder, System::currentTimeMillis)

    private val tag = "MiBandPusher"
    private val sendMutex = Mutex()
    @Volatile private var lastAutoAttemptMs = 0L

    /** O que um envio põe na tela; igual ao último, não há por que mandar de novo. [face]: null = o visor padrão. */
    private data class Shown(val measuredAtMs: Long, val sgvMgDl: Double, val patientId: String?, val expired: Boolean, val face: String?)
    @Volatile private var onBand: Shown? = null
    @Volatile private var lastTried: Shown? = null

    private companion object {
        /** Vencida e sem hora: sai "--". */
        val NO_READING = GlucoseReading(sgvMgDl = 0.0, direction = "", arrow = "", timestamp = "", zone = GlucoseZone.STALE, delta = 0,
            isStale = true, minutesAgo = 0, epochMs = 1L)
        val MAC_RE = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")
    }

    /**
     * Envio automático (chamado pelo serviço a cada nova leitura e a cada minuto). Só manda quando há o que
     * mudar na pulseira: leitura nova, ou a que está lá venceu e tem de virar "--". Respeita o toggle nas
     * preferências e o intervalo mínimo entre TENTATIVAS — sucesso ou falha contam (senão uma
     * band fora de alcance viraria uma reconexão BLE a cada leitura de 1 min). O intervalo é
     * dia/noite, configurável pelo usuário (ex.: 5 min de dia, 30 min à noite).
     */
    suspend fun maybeAutoSend() {
        if (com.gluview.app.demo.DemoMode.active) return // Plano 24, P5: nada sai do aparelho na demonstração.
        if (!prefs.miBandAutoSend.first() || sendMutex.isLocked) return
        val face = drawnFace()
        if (face != null && !face.design.showsGlucose()) return // visor sem glicemia: nada a atualizar
        val reading = latestReading() ?: return blankIfOwed()
        val now = clock()
        val shown = shown(reading, now, face)
        val before = onBand
        if (shown == before) return
        // O valor que está na pulseira venceu: sai já. "Atualizar a cada nova medição" também pula o intervalo,
        // mas só para leitura nova: a que falhou espera como as outras.
        val urgent = lastTried != shown &&
            (prefs.miBandUpdateEveryReading.first() || (shown.expired && before?.expired == false))
        if (!urgent && now - lastAutoAttemptMs < currentIntervalMs()) return
        lastAutoAttemptMs = now
        lastTried = shown
        val ok = if (face != null) sendDrawn(face.design) { Log.d(tag, it) } else sendDefault { Log.d(tag, it) }
        Log.i(tag, "Envio automático do visor (${if (face != null) "desenhado" else "padrão"}${if (shown.expired) ", sem sinal" else ""}): " +
            if (ok) "ok" else "falhou")
    }

    /**
     * Chamado pelo watchdog de "sem sinal" dos sensores locais: não há leitura nova, mas a que está na
     * pulseira pode ter vencido.
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun maybeSendStaleRefresh(minutesSinceReading: Int) = maybeAutoSend()

    /**
     * Quem usava saiu da conta e o número dela continua na pulseira: manda o visor sem leitura. Se falhar (pulseira
     * longe), o envio automático repete no intervalo dele até a próxima pessoa ter leitura.
     */
    suspend fun blankIfOwed() {
        if (com.gluview.app.demo.DemoMode.active) return
        if (!prefs.miBandAutoSend.first() || sendMutex.isLocked || AppPreferences.BAND_HUAMI !in prefs.bandsToBlank.first()) return
        // Sem ninguém na conta, a última leitura ainda está no banco, mas é de quem saiu.
        if (prefs.isConfigured.first() && latestReading() != null) return
        val face = drawnFace()
        if (face != null && !face.design.showsGlucose()) return prefs.bandRefreshed(AppPreferences.BAND_HUAMI)
        val now = clock()
        if (now - lastAutoAttemptMs < currentIntervalMs()) return
        lastAutoAttemptMs = now
        val ok = if (face != null) sendDrawn(face.design, blank = true) { Log.d(tag, it) } else sendDefault(blank = true) { Log.d(tag, it) }
        if (ok) onBand = null
        Log.i(tag, "Visor sem leitura depois de sair da conta: ${if (ok) "ok" else "falhou"}")
    }

    /** Ligou o envio automático com um visor sem glicemia na pulseira: volta o padrão, que é o que mostra a leitura. */
    suspend fun dropFaceWithoutGlucose() {
        if (drawnFace()?.design?.showsGlucose() == false) prefs.saveMiBandDrawnFace("")
    }

    private suspend fun latestReading(): GlucoseReading? = repository.latest()

    /** O visor desenhado que está na pulseira de agora; null = o padrão. */
    private suspend fun drawnFace(): MiBandDrawnFace? = MiBandDrawnFace.fromJson(prefs.miBandDrawnFace.first())
        ?.takeIf { it.mac == prefs.miBandMac.first().trim() && it.model == prefs.miBandModel.first() }

    private suspend fun shown(reading: GlucoseReading, now: Long, face: MiBandDrawnFace?) =
        Shown(reading.epochMs, reading.sgvMgDl, reading.patientId, isExpired(reading, now), face?.toJson())

    private suspend fun isExpired(reading: GlucoseReading, now: Long): Boolean {
        val ageMin = if (reading.epochMs > 0L) (now - reading.epochMs) / 60_000L else reading.minutesAgo.toLong()
        return reading.isStale || reading.zone == GlucoseZone.STALE || ageMin >= prefs.sensorNoSignalMin.first()
    }

    /** Intervalo mínimo entre tentativas, conforme o horário atual (local, granularidade de
     *  minuto) esteja dentro do período especial configurado ou não. O período pode cruzar a
     *  meia-noite (ex.: 22:00–07:00) ou não (ex.: 00:30–06:30). */
    private suspend fun currentIntervalMs(): Long = com.gluview.app.watchface.BandFaceInterval.currentMs(prefs, clock())

    /**
     * Botão manual: envia o visor padrão com a leitura atual, e ele passa a ser o da pulseira. Retorna false
     * sem fazer nada se outro envio já estiver em andamento, se faltar pareamento ou se não houver leitura.
     */
    suspend fun send(logger: (String) -> Unit): Boolean {
        val ok = sendDefault(logger = logger)
        if (ok) prefs.saveMiBandDrawnFace("")
        return ok
    }

    /**
     * Envia um visor desenhado no editor, com a leitura atual. A partir daí é ele que o envio automático
     * mantém em dia. Espera um envio em andamento terminar, em vez de recusar o pedido da pessoa.
     */
    suspend fun sendDrawn(design: WatchFaceDesign, blank: Boolean = false, logger: (String) -> Unit): Boolean = sendMutex.withLock {
        guarded(logger) { mac, key ->
            val template = MiBandDrawnFace.template(design.wearable.id)
            val profile = MiBandDrawnFace.profile(design.wearable.id)
            if (template == null || profile == null) { logger("Pulseira sem suporte: ${design.wearable.name}"); return@guarded false }
            val face = MiBandDrawnFace(design, mac, prefs.miBandModel.first())
            val reading = if (blank) null else latestReading()
            val now = clock()
            val runtime = runtime(reading, now)
            logger("Gerando visor desenhado para ${profile.model.displayName}…")
            val bin = withContext(Dispatchers.Default) { WatchFaceDesignGenerator(context, template).generate(design, runtime) }
            upload(mac, key, bin, profile, logger).also { ok ->
                if (ok) {
                    prefs.saveMiBandDrawnFace(face.toJson())
                    onBand = reading?.let { shown(it, now, face) }
                }
            }
        }
    }

    /** Pareamento conferido e erro virando log: o corpo de todo envio. Chamar com o [sendMutex] na mão. */
    private suspend fun guarded(logger: (String) -> Unit, block: suspend (String, ByteArray) -> Boolean): Boolean {
        if (com.gluview.app.demo.DemoMode.active) return false // Plano 24, P5: nada sai do aparelho na demonstração.
        val mac = prefs.miBandMac.first().trim()
        val keyStr = prefs.miBandAuthKey.first().trim().removePrefix("0x")
        if (!MAC_RE.matches(mac)) { logger("MAC da Mi Band inválido/não configurado."); return false }
        if (keyStr.length != 32 || !keyStr.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
            logger("Auth key da Mi Band inválida/não configurada."); return false
        }
        return try {
            block(mac, parseHex(keyStr))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger("Erro ao gerar/enviar visor: ${e.message}")
            Log.e(tag, "Erro no envio do visor", e)
            false
        }
    }

    private suspend fun upload(mac: String, key: ByteArray, bin: ByteArray, profile: HuamiProfile, logger: (String) -> Unit): Boolean {
        logger("Visor gerado: ${bin.size} bytes. Enviando por BLE…")
        // O prazo é de cada tentativa e fica no BandLink: um alerta no meio não gasta o tempo do visor.
        val ok = withContext(Dispatchers.IO) { uploader.connectAndUpload(mac, key, bin, logger, profile) }
        if (ok) prefs.bandRefreshed(AppPreferences.BAND_HUAMI) else logger("Falha/timeout no envio do visor.")
        return ok
    }

    /** Dados ao vivo do visor desenhado: os mesmos que a prévia do editor mostra (WatchFaceViewModelSupport). */
    private suspend fun runtime(reading: GlucoseReading?, now: Long): WatchFaceRuntimeData {
        // L11: modo de exibição do Sibionics também no visor.
        val mode = GlucoseDisplayMode.fromId(prefs.glucoseDisplayMode.first())
        return WatchFaceRuntimeData(
            nowMs = now,
            reading = reading,
            graphReadings = if (reading == null) emptyList() else repository.getRecentReadingsForNotification(now - MIBAND_GRAPH_HOURS * 3_600_000L)
                .map { it.toGraphReading() }.applyDisplayMode(mode),
            sensorStatus = statusHolder.status.value,
            hipo = prefs.lowThreshold.first(),
            hiper = prefs.highThreshold.first(),
            urgentLow = prefs.urgentLowThreshold.first(),
            urgentHigh = prefs.urgentHighThreshold.first(),
            timeFormat = TimeFormat.fromString(prefs.timeFormat.first()),
            batteryPercent = PhoneBattery.currentPercent(context),
            unit = GlucoseUnit.fromString(prefs.glucoseUnit.first()),
            words = context.withAppLanguage(prefs.appLanguage.first()).watchFaceWords(),
            noSignalMin = prefs.sensorNoSignalMin.first()
        )
    }

    /** Gera o visor padrão com a leitura atual e envia à band. */
    private suspend fun sendDefault(blank: Boolean = false, logger: (String) -> Unit): Boolean {
        if (!sendMutex.tryLock()) { logger("Envio já em andamento."); return false }
        return try { guarded(logger) { mac, key ->
            val now = clock()
            val reading = if (blank) NO_READING else latestReading()
                ?: run { logger("Nenhuma leitura de glicemia disponível ainda."); return@guarded false }
            val isStale = isExpired(reading, now)

            val unit = GlucoseUnit.fromString(prefs.glucoseUnit.first())
            val bgValue = with(unit) { reading.valueText() }
            // Curto e no idioma do app; a hora da última leitura já vai ao lado ("sem sinal · 14:05").
            val delta = if (isStale) context.withAppLanguage(prefs.appLanguage.first()).getString(R.string.miband_no_signal)
                else with(unit) { reading.sgvMgDl.deltaToDisplay(reading.delta) }
            val arrowName = ArrowMapper.toAssetName(reading.arrow)
            val isHigh = reading.zone == GlucoseZone.HIGH || reading.zone == GlucoseZone.URGENT_HIGH
            val isLow = reading.zone == GlucoseZone.LOW || reading.zone == GlucoseZone.URGENT_LOW

            val measuredAtMs = if (reading.epochMs > 0L) reading.epochMs else now - reading.minutesAgo * 60_000L
            val timeFormat = TimeFormat.fromString(prefs.timeFormat.first())
            val timeText = if (reading === NO_READING) "" else epochMsToTimeOfDay(measuredAtMs, timeFormat)

            // F7.2: modelo escolhido (padrão Mi Band 6, o caminho de sempre).
            val model = com.gluview.app.wearables.huami.HuamiLegacyModel.fromId(prefs.miBandModel.first())
            val profile = model?.let { HuamiProfile.of(it) } ?: HuamiProfile.MI_BAND_6
            logger("Gerando visor ($bgValue $delta) para ${profile.model.displayName}…")
            val bin = withContext(Dispatchers.Default) {
                val generator = MiBandWatchFaceGenerator(context, profile)
                // 3 h fixas, a mesma janela do editor de visor (L14; antes as horas do widget).
                val graphHours = MIBAND_GRAPH_HOURS
                val hipo = prefs.lowThreshold.first()
                val hiper = prefs.highThreshold.first()
                val urgentLow = prefs.urgentLowThreshold.first()
                val urgentHigh = prefs.urgentHighThreshold.first()
                val fromMs = now - graphHours * 3_600_000L
                // L11: modo de exibição do Sibionics também no visor.
                val mode = GlucoseDisplayMode.fromId(prefs.glucoseDisplayMode.first())
                val graphReadings = if (blank) emptyList() else repository.getRecentReadingsForNotification(fromMs).map { it.toGraphReading() }
                    .applyDisplayMode(mode)
                val graphBitmap = if (graphReadings.isNotEmpty() && generator.graphWidth > 0)
                    GlucoseGraphRenderer.renderWatchface(graphReadings, generator.graphWidth, generator.graphHeight, graphHours,
                        hipo = hipo, hiper = hiper, unit = unit, urgentLow = urgentLow, urgentHigh = urgentHigh)
                else null

                generator.generate(
                    MiBandWatchData(
                        bgValue = bgValue, delta = delta, timeText = timeText,
                        arrowName = arrowName, isHigh = isHigh, isLow = isLow, isStale = isStale,
                        graph = graphBitmap, person = reading.personLabel(12)
                    )
                )
            }
            upload(mac, key, bin, profile, logger).also { ok -> if (ok) onBand = if (reading === NO_READING) null else shown(reading, now, null) }
        } } finally {
            sendMutex.unlock()
        }
    }

    private fun parseHex(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i ->
            ((hex[i * 2].digitToInt(16) shl 4) + hex[i * 2 + 1].digitToInt(16)).toByte()
        }
}
