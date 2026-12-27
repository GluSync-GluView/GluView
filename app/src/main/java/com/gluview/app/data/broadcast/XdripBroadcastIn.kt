package com.gluview.app.data.broadcast

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.notificationsource.AppBridgeStatusHolder
import com.gluview.app.data.notificationsource.AppBridgeWriter
import com.gluview.app.data.notificationsource.NotificationReadingGate
import com.gluview.app.data.repository.CloudUpload
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.data.source.GlucoseSource
import com.gluview.app.util.AppLogger
import com.gluview.app.util.FUTURE_TOLERANCE_MS
import com.gluview.app.domain.model.SensorRangeMark
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/** Leitura que chegou pelo broadcast `BgEstimate` (já validada). */
data class IncomingXdripReading(
    val mgDl: Double, val atMs: Long, val trend: String?, val sourceDesc: String?,
    /** Abaixo ou acima do que o sensor mede: [mgDl] é só o valor de apoio. */
    val mark: SensorRangeMark? = null,
    val sourceInfo: String? = null
) {
    /** O que o app diz da origem: o xDrip+ preenche a descrição; o Juggluco, só o tipo do sensor. */
    val declared: String? get() = sourceDesc?.takeIf { it.isNotBlank() } ?: sourceInfo
}

/**
 * Plano 27, A7 — RECEBER o broadcast `com.eveningoutpost.dexdrip.BgEstimate` (Juggluco, xDrip+ e
 * outros que mandam "como o xDrip"). Mesmos extras que o GluView já manda ([XdripBroadcastFormat]).
 * Puro, testável na JVM.
 */
object XdripBroadcastIncoming {

    /** Reloginho de outro app adiantado: até 2 min no futuro vira "agora"; mais que isso, descarta. */
    private const val MAX_FUTURE_MS = 2 * 60_000L
    /** Leitura de mais de 1 dia atrás não vem por broadcast ao vivo — descarta. */
    private const val MAX_AGE_MS = 24 * 60 * 60_000L

    fun parse(bgEstimate: Double?, timeMs: Long?, slopeName: String?, sourceDesc: String?, nowMs: Long, sourceInfo: String? = null): IncomingXdripReading? {
        val bg = bgEstimate?.takeIf { it.isFinite() } ?: return null
        // Eco do próprio GluView (alguém mandou de volta o que enviamos): ignora.
        if (sourceDesc.equals("GluView", ignoreCase = true)) return null
        val sent = bg.roundToInt()
        // O xDrip+ manda 38 quando mostra "LOW" (até 12 são códigos de erro do sensor).
        val mark = SensorRangeMark.outside(sent, 39..500)
        if (sent !in 39..500 && mark == null) return null
        val mgdl = (mark?.storedMgDl ?: sent).toDouble()
        val at = when {
            timeMs == null || timeMs <= 0 -> nowMs
            timeMs > nowMs + MAX_FUTURE_MS -> return null
            timeMs > nowMs -> nowMs
            timeMs < nowMs - MAX_AGE_MS -> return null
            else -> timeMs
        }
        return IncomingXdripReading(mgdl, at, arrowOf(slopeName), sourceDesc, mark, sourceInfo)
    }

    /** Nome de tendência do xDrip (`BgSlopeName`) → seta do GluView; "NONE"/desconhecido = calcular. */
    fun arrowOf(slopeName: String?): String? = when (slopeName) {
        "DoubleUp" -> "↑↑"; "SingleUp" -> "↑"; "FortyFiveUp" -> "↗"; "Flat" -> "→"
        "FortyFiveDown" -> "↘"; "SingleDown" -> "↓"; "DoubleDown" -> "↓↓"
        else -> null
    }
}

/**
 * Fonte "Juggluco / xDrip+ (broadcast)". Como no leitor de notificações, o recebedor é do Android e
 * esta fonte decide pela preferência salva: só grava com [DataSourceType.XDRIP_BROADCAST_IN].
 * Repetição: nunca a mesma hora duas vezes nem duas leituras a menos de 50 s.
 */
@Singleton
class XdripBroadcastSource @Inject constructor(
    private val preferences: AppPreferences,
    private val writer: AppBridgeWriter,
    private val status: AppBridgeStatusHolder,
    private val origin: XdripOrigin,
    private val appLogger: AppLogger
) : GlucoseSource {

    @Volatile private var lastAtMs = 0L
    @Volatile private var loggedOtherSource = false

    override fun start(type: DataSourceType) {
        lastAtMs = 0L; loggedOtherSource = false; writer.reset()
        appLogger.usage(LOG, "Fonte pelo broadcast do xDrip+ ligada")
    }

    override fun stop() { lastAtMs = 0L; writer.reset() }

    override suspend fun onWallClockJump(jumpMs: Long) { lastAtMs = 0L; writer.onWallClockJump(jumpMs) }

    /** [sender]: o app que mandou, quando o Android informa. */
    internal suspend fun handle(reading: IncomingXdripReading, sender: String?) {
        val source = DataSourceType.fromId(preferences.dataSource.first())
        if (source != DataSourceType.XDRIP_BROADCAST_IN) {
            if (!loggedOtherSource) {
                loggedOtherSource = true
                appLogger.usage(LOG, "Broadcast do xDrip+ recebido, mas outra fonte está escolhida", mapOf("fonte" to source.id))
            }
            return
        }
        val quality = origin.check(sender, reading.declared) ?: return
        if (lastAtMs - System.currentTimeMillis() > FUTURE_TOLERANCE_MS) lastAtMs = 0L // o relógio do celular voltou
        if (lastAtMs > 0 && reading.atMs - lastAtMs < NotificationReadingGate.MIN_GAP_MS) {
            appLogger.usage(LOG, "Leitura repetida pelo broadcast", mapOf("mgdl" to reading.mgDl, "horaMs" to reading.atMs))
            return
        }
        val current = writer.store(reading.mgDl, reading.atMs, reading.trend, "${CloudUpload.FROM_XDRIP}${reading.sourceDesc ?: "?"}", reading.mark, quality)
        lastAtMs = maxOf(lastAtMs, reading.atMs)
        status.onReading(reading.atMs, null, null)
        appLogger.usage(LOG, "Leitura pelo broadcast gravada", mapOf("mgdl" to reading.mgDl, "origem" to (reading.declared ?: "?"),
            "app" to (sender ?: "?"), "qualidade" to quality.name, "atual" to current))
    }

    private companion object { const val LOG = "XDRIP_IN" }
}

/**
 * Recebedor exportado (o broadcast vem de outro app). Juggluco e xDrip+ mandam com destino
 * explícito (`setPackage`) para os apps escolhidos na lista deles — por isso funciona como
 * recebedor do manifesto mesmo no Android 8+. Qualquer app poderia mandar; o mesmo vale para o
 * AndroidAPS, que também aceita este broadcast. Por isso a fonte é "Sem teste", só vale com ela
 * escolhida de propósito no assistente, e a glicemia só entra em dose com o app de origem confirmado ([XdripOrigin]).
 */
@AndroidEntryPoint
class XdripBroadcastReceiver : BroadcastReceiver() {
    @Inject lateinit var source: XdripBroadcastSource

    override fun onReceive(context: Context, intent: Intent) {
        if (com.gluview.app.demo.DemoMode.active) return
        if (intent.action != XdripBroadcastFormat.ACTION) return
        val extras = intent.extras ?: return
        val reading = runCatching {
            XdripBroadcastIncoming.parse(
                bgEstimate = extras.getDouble(XdripBroadcastFormat.EXTRA_BG_ESTIMATE, Double.NaN),
                timeMs = extras.getLong(XdripBroadcastFormat.EXTRA_TIMESTAMP, 0L),
                slopeName = extras.getString(XdripBroadcastFormat.EXTRA_BG_SLOPE_NAME),
                sourceDesc = extras.getString(XdripBroadcastFormat.EXTRA_SOURCE_DESC),
                nowMs = System.currentTimeMillis(),
                sourceInfo = extras.getString(XdripBroadcastFormat.EXTRA_SOURCE_INFO)
            )
        }.getOrNull() ?: return
        // Só no Android 14+, e se o outro app deixar.
        val sender = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) sentFromPackage else null
        val pending = goAsync()
        scope.launch {
            try { source.handle(reading, sender) } catch (_: Exception) {} finally { pending.finish() }
        }
    }

    private companion object { val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO) }
}
