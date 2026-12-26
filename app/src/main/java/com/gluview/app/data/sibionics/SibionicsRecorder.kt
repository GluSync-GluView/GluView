package com.gluview.app.data.sibionics

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.domain.model.ReadingQuality
import com.gluview.app.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlin.math.abs

/**
 * Grava as leituras do Sibionics com a hora certa ([SibionicsClock]), uma vez cada minuto do sensor.
 *
 * Num sensor já em uso o histórico entra no gráfico na hora em que foi medido, e só a leitura ao vivo
 * vira a atual (tela, alarmes, relógio, nuvem). Enquanto não dá para saber a hora, as leituras esperam.
 *
 * Um pacote por vez, na ordem de chegada (ver a fila em [SibionicsBleSource]).
 */
class SibionicsRecorder(
    private val repository: GlucoseRepository,
    private val preferences: AppPreferences,
    private val statusHolder: SibionicsStatusHolder,
    private val appLogger: AppLogger
) {
    private val clock = SibionicsClock(statusHolder.status.value.sensorStartMs)
    private val waiting = ArrayList<SibionicsProtocol.Reading>()
    private var lastIndex = -1
    private var lastMgdl = 0

    /** Minuto da última confirmada (-1 = nenhuma ainda neste processo). */
    private var confirmedIndex = -1

    /** Valor e minuto da última leitura que virou a atual (0 e -1 = nenhuma ainda neste processo). */
    private var shownMgdl = 0
    private var shownIndex = -1

    /** A anterior veio com aviso do algoritmo: a primeira sem aviso já conta como confirmada. */
    private var afterWarning = false

    /** Há leitura esperando a hora certa ou recusada pelo banco: o estado do algoritmo ainda não pode ser salvo como "gravado". */
    val isWaiting: Boolean get() = waiting.isNotEmpty()

    /** [knownStartMs]: início do sensor segundo o próprio protocolo (GS3); 0 = descobrir pelo índice. */
    suspend fun record(readings: List<SibionicsProtocol.Reading>, atMs: Long, mac: String, knownStartMs: Long = 0L) {
        if (readings.isEmpty()) return
        val newest = readings.maxBy { it.index }
        val oldStartMs = clock.startMs
        if (knownStartMs > 0L) clock.set(knownStartMs) else clock.observe(newest.index, newest.remaining, atMs)
        waiting += readings
        val startMs = clock.startMs
        if (startMs <= 0L) {
            appLogger.usage(LOG, "Recebendo o histórico — leituras aguardam a hora certa",
                mapOf("n" to waiting.size, "index" to newest.index))
            return
        }
        if (startMs != oldStartMs) moveStart(mac, oldStartMs, startMs, newest.index)

        val batch = waiting.sortedBy { it.index }
        waiting.clear()
        // Recusadas pelo banco voltam para a fila e são gravadas junto do próximo pacote.
        waiting += store(batch, newest, startMs, atMs, mac)

        val liveIndex = newest.index + (newest.remaining ?: 0)
        // Pacote do histórico, ou que esperava na fila quando a conexão caiu: não é sinal de agora.
        fun measuredMs(r: SibionicsProtocol.Reading) = startMs + r.index * 60_000L
        fun live(r: SibionicsProtocol.Reading) = atMs - measuredMs(r) <= LIVE_MAX_AGE_MS
        fun seenMs(r: SibionicsProtocol.Reading) = if (r === newest && live(r)) atMs else measuredMs(r)
        // "Última leitura" é a última que vale: a com aviso diz só que o sensor está ligado.
        readings.filter { !it.unreliable }.maxByOrNull { it.index }
            ?.let { statusHolder.onReading(liveIndex, startMs, seenMs(it), it.batteryMv, live(it)) }
        if (newest.unreliable) statusHolder.onUnreliable(liveIndex, startMs, seenMs(newest), newest.batteryMv, live(newest))
    }

    private suspend fun moveStart(mac: String, oldStartMs: Long, startMs: Long, index: Int) {
        // Sem espaço no celular nem isto grava, e a leitura não pode parar aqui.
        attempt("inicio do sensor") { preferences.saveSibionicsSensorStart(startMs) }
        statusHolder.moveAnchor(startMs)
        val jumped = oldStartMs > 0L && abs(startMs - oldStartMs) > SAME_MINUTE_MS
        if (oldStartMs > 0L && !jumped) return
        val fixed = attempt("reacerto das horas") {
            repository.realignSensorReadings(mac, startMs, SAME_MINUTE_MS, if (jumped) oldStartMs else null)
        } ?: 0
        appLogger.usage(LOG, if (jumped) "Início do sensor corrigido" else "Início do sensor encontrado",
            mapOf("ajusteMin" to if (jumped) (startMs - oldStartMs) / 60_000 else 0, "index" to index, "leiturasReacertadas" to fixed))
    }

    /** null se o banco ou as preferências recusarem: vai para o log e quem chamou segue. */
    private suspend fun <T> attempt(what: String, block: suspend () -> T): T? =
        runCatching { block() }.onFailure { e ->
            if (e is CancellationException) throw e
            appLogger.error(LOG, "Falha no armazenamento", mapOf("em" to what, "erro" to (e.message ?: e::class.simpleName.orEmpty())))
        }.getOrNull()

    /** Devolve as leituras que o banco recusou. */
    private suspend fun store(
        batch: List<SibionicsProtocol.Reading>, newest: SibionicsProtocol.Reading, startMs: Long, atMs: Long, mac: String
    ): List<SibionicsProtocol.Reading> {
        // Glicemia bruta = saída do algoritmo de fábrica (mmol/L). O 连接码 injeta a calibração
        // de fábrica (dia 0) em initAlgorithmContext. Num sensor JÁ USADO o GluView não tem o
        // histórico de deriva que o Sugar Joy acumulou desde a ativação → aplicamos uma ÂNCORA
        // de ponto único (ponta de dedo): fator = ref / bruto. Num sensor NOVO rastreado desde o
        // índice 1 o fator fica 1.0 (precisão nativa, sem âncora).
        val anchor = preferences.sibionicsCalFactor.first().takeIf { it > 0.0 } ?: 1.0
        // A mais nova sem aviso do algoritmo: é a que pode ser a atual, e a base do ajuste fino.
        val reliable = batch.lastOrNull { !it.unreliable }
        reliable?.let { statusHolder.onRawMmol(it.mmol) }

        // Modo de exibição (Ajustes > Sensor): no modo CONFIRMED_ONLY, só leituras confirmadas
        // (a .so mudou de valor) viram a leitura atual/disparam alerta — ver GlucoseDisplayMode.
        // Nada deixa de ser GRAVADO (o Room recebe as mesmas leituras em qualquer modo).
        // Numa volta de sinal o número pode ter mudado no meio do pacote e o minuto mais novo só o repete: sem
        // comparar com o que está valendo, a baixa ficava gravada e nenhum alarme a via até o número mudar de novo.
        val displayMode = GlucoseDisplayMode.fromId(preferences.glucoseDisplayMode.first())

        // O sensor pode mandar de novo um minuto já guardado (reinstalação do contexto, GS3 depois de reiniciar).
        val stored = attempt("leituras guardadas") { repository.storedSensorMinutes(mac,
            startMs + batch.first().index * 60_000L - SAME_MINUTE_MS, startMs + batch.last().index * 60_000L + SAME_MINUTE_MS) }.orEmpty()

        val refused = ArrayList<SibionicsProtocol.Reading>()
        var saved = 0
        for (r in batch) {
            if (r.index in stored) continue
            val mgdl = Math.round(r.mmol * anchor * MMOL_TO_MGDL).toInt()
            if (mgdl !in PLAUSIBLE_MGDL) {
                appLogger.usage(LOG, "Leitura descartada (fora da faixa)", mapOf("mgdl" to mgdl, "index" to r.index))
                continue
            }
            val dateMs = startMs + r.index * 60_000L
            // Piso de estabilização: nos primeiros minutos do sensor o algoritmo ainda está
            // assentando e pode devolver valor positivo porém incoerente — o caso observado foi
            // 36 mg/dL com seta dupla para CIMA no minuto 5, valor e tendência se contradizendo.
            // A leitura continua sendo GRAVADA (entra no gráfico e no histórico, como você pediu),
            // mas não vira a leitura atual nem dispara alerta antes do piso. O app oficial é ainda
            // mais restritivo: não exibe valor nenhum antes do índice 60.
            val settled = r.index >= STABILIZATION_MIN_INDEX
            val live = r.index == reliable?.index && atMs - dateMs <= LIVE_MAX_AGE_MS
            // O algoritmo calcula um valor novo a cada 5 minutos e o repete entre um e outro. Quando o novo é igual ao
            // anterior, contar só a mudança deixava a glicemia estável sem confirmada nenhuma: a leitura atual parava
            // no tempo e, com o sensor funcionando, vinha o "Sem sinal".
            if (confirmedIndex !in 0..r.index) confirmedIndex = r.index
            val confirmed = r.confirmed || r.index - confirmedIndex >= CONFIRM_EVERY_MIN || afterWarning && !r.unreliable
            if (confirmed) confirmedIndex = r.index
            afterWarning = r.unreliable
            // Com aviso de corrente (sensor solto), o número é o último repetido: fica no gráfico, mas não é a glicemia de
            // agora. Com aviso de temperatura ele mediu, e esconder a leitura calaria um alarme de baixa. O histórico que chega atrasado também não passa à frente.
            val current = live && settled && !r.unreliable && r.index >= shownIndex &&
                (displayMode != GlucoseDisplayMode.CONFIRMED_ONLY || confirmed || mgdl != shownMgdl)
            if (current) { shownMgdl = mgdl; shownIndex = r.index }
            repository.storeExternalReading(
                dateMs       = dateMs,
                sgvMgDl      = mgdl.toDouble(),
                arrow        = if (r.unreliable) "" else r.arrow ?: trendToArrow(r.trend),
                delta        = if (!r.unreliable && lastIndex >= 0 && r.index - lastIndex in 1..DELTA_MAX_GAP_MIN) mgdl - lastMgdl else 0,
                makeCurrent  = current,
                rawMmol      = r.mmol,
                calibFactor  = anchor,
                fineTune     = anchor,
                sensorMac    = mac,
                sensorAgeMin = r.index,
                confirmed    = confirmed,
                quality      = when {
                    r.unreliable -> ReadingQuality.ALGORITHM_WARNING
                    !settled     -> ReadingQuality.UNSETTLED
                    r.shifted    -> ReadingQuality.DISPLAY_ONLY
                    else         -> ReadingQuality.NORMAL
                },
                onNotStored  = { refused += r }
            )
            if (!r.unreliable) { lastIndex = r.index; lastMgdl = mgdl }
            saved++
        }
        saved -= refused.size
        if (saved > 0) {
            appLogger.usage(LOG, "Leituras salvas",
                mapOf(
                    "n"          to saved,
                    "mgdl"       to lastMgdl,
                    "ancora"     to "%.4f".format(anchor),
                    "index"      to newest.index,
                    "faltam"     to (newest.remaining ?: "n/d"),
                    "comAviso"   to batch.count { it.unreliable },
                    "foraDaTemperatura" to batch.count { it.shifted },
                    "sensorDias" to "%.1f".format((atMs - startMs) / 86_400_000.0),
                    "bateriaMv"  to newest.batteryMv
                ))
        }
        if (refused.isNotEmpty()) appLogger.error(LOG, "Leituras não gravadas — nova tentativa no próximo pacote",
            mapOf("n" to refused.size, "mgdl" to lastMgdl, "index" to newest.index))
        return refused
    }

    companion object {
        private const val LOG = "SIBIONICS_SRC"
        private const val MMOL_TO_MGDL = 18.0182
        // Faixa fisiologicamente plausível; valores fora disso são descartados.
        private val PLAUSIBLE_MGDL = 20..600

        /**
         * Minutos de sensor a partir dos quais uma leitura válida pode virar "leitura atual" e
         * disparar alerta. Antes disso ela é gravada normalmente (gráfico/histórico/sincronização)
         * mas não é promovida.
         */
        private const val STABILIZATION_MIN_INDEX = 15

        /** De quanto em quanto tempo o algoritmo calcula um valor novo. */
        private const val CONFIRM_EVERY_MIN = 5

        /** Leitura mais velha que isso é histórico: entra no gráfico, mas não vira a atual nem toca alarme. */
        private const val LIVE_MAX_AGE_MS = 5 * 60_000L

        /** Diferença de data abaixo da qual duas leituras de mesmo índice são o mesmo minuto do sensor. */
        private const val SAME_MINUTE_MS = 5 * 60_000L

        /** A variação só vale contra uma leitura próxima. */
        private const val DELTA_MAX_GAP_MIN = 15

        /**
         * Mapeia ig_trend (campo da .so) para seta Unicode.
         * TODO(SB01): confirmar mapeamento no device — valores negativos/positivos podem variar.
         */
        internal fun trendToArrow(trend: Int): String = when {
            trend >= 3  -> "↑↑"
            trend == 2  -> "↑"
            trend == 1  -> "↗"
            trend == 0  -> "→"
            trend == -1 -> "↘"
            trend == -2 -> "↓"
            else        -> "↓↓"
        }
    }
}
