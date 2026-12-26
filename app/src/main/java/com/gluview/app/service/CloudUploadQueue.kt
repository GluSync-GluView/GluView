package com.gluview.app.service

import com.gluview.app.data.local.entity.GlucoseEntity
import com.gluview.app.data.local.entity.unreliable
import com.gluview.app.data.sibionics.EcoGlucoseEngine
import com.gluview.app.util.ArrowMapper
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

/**
 * Envio das leituras deste celular ao GluSync. O cursor guardado é "tudo até aqui já subiu": ele só passa de
 * uma leitura depois que ela e as mais antigas foram aceitas. Antes, a leitura ao vivo que dava certo pulava as
 * que tinham falhado antes dela, e o buraco ficava na nuvem até a conferência da noite.
 *
 * O sensor também entrega leituras atrasadas (o celular ficou longe dele): elas entram no banco com data
 * anterior ao cursor e vão pela lista de [sent].
 *
 * No modo "Precisas a cada 5min" ([onlyConfirmed]) a provisória do Sibionics, que só repete o valor anterior,
 * não sobe e o cursor passa por ela: na nuvem, um minuto antes da precisa, ela fazia uma variação comum de
 * 5 minutos parecer queda ou subida rápida para quem acompanha. A que o algoritmo do sensor avisou não ser confiável
 * também não sobe, em nenhum modo.
 *
 * Janela de 24 h e [MAX_PER_RUN] por vez; para na 1ª falha. Mandar de novo não duplica: o servidor junta pela data.
 */
internal class CloudUploadQueue(
    private val readings: suspend (fromMs: Long) -> List<GlucoseEntity>,
    /** `unproven`: glicemia em teste (GS1 Eco). Sobe marcada, para nenhum celular usá-la em dose. */
    private val send: suspend (dateMs: Long, sgvMgDl: Double, arrow: String, unproven: Boolean) -> Boolean,
    private val loadCursor: suspend () -> Long,
    private val saveCursor: suspend (Long) -> Unit,
    private val onlyConfirmed: suspend () -> Boolean,
    private val onBatch: (Int) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val mutex = Mutex()
    private val startedAtMs = clock()
    /** Datas aceitas desde que o serviço subiu. */
    private val sent = HashSet<Long>()

    /** Leitura de agora: vai primeiro, porque é a que quem acompanha está esperando; o que ficou para trás vai em seguida. */
    suspend fun live(dateMs: Long, sgvMgDl: Double, arrow: String, unproven: Boolean) {
        mutex.withLock {
            if (dateMs <= cursor() || dateMs in sent) return
            if (!send(dateMs, sgvMgDl, arrow, unproven)) return
            sent += dateMs
            if (sendBacklog(until = dateMs - 1)) advance(dateMs)
        }
    }

    /** O que ficou para trás (sem internet, servidor fora, dados móveis poupados). */
    suspend fun flush() { mutex.withLock { sendBacklog(until = clock()) } }

    /** true = não sobrou nada até [until]. */
    private suspend fun sendBacklog(until: Long): Boolean {
        val cursor = cursor()
        val from = clock() - WINDOW_MS
        sent.removeAll { it < from }
        val rows = readings(from).filter { it.dateMs in from..until }.sortedBy { it.dateMs }
        // A provisória fica fora de [sent]: se a mesma data vier confirmada depois, ela sobe como atrasada.
        val confirmedOnly = onlyConfirmed()
        val wanted = rows.filter { !it.unreliable && (!confirmedOnly || it.confirmed != false) }
        val pending = wanted.filter { it.dateMs > cursor && it.dateMs !in sent }
        val late = wanted.filter { it.dateMs <= cursor && !EcoGlucoseEngine.cameFromCloud(it.sensorMac) && it.fetchedAt >= startedAtMs && it.dateMs !in sent }
        val batch = (pending + late).take(MAX_PER_RUN)
        if (batch.isNotEmpty()) onBatch(batch.size)
        for (e in batch) {
            if (!send(e.dateMs, e.sgvMgDl, ArrowMapper.toAssetName(e.arrow), EcoGlucoseEngine.isEcoSensor(e.sensorMac))) return false
            sent += e.dateMs
            if (e.dateMs > cursor) advance(e.dateMs)
        }
        if (batch.size < pending.size + late.size) return false
        rows.lastOrNull()?.let { advance(it.dateMs) }
        return true
    }

    /**
     * Uma leitura datada no futuro deixava o cursor adiantado, e nada mais subia até a data chegar: volta à
     * janela inteira.
     */
    private suspend fun cursor(): Long {
        val saved = loadCursor()
        val now = clock()
        if (saved <= now + 60_000L) return saved
        return (now - WINDOW_MS).also { saveCursor(it) }
    }

    private suspend fun advance(dateMs: Long) { if (dateMs > loadCursor()) saveCursor(dateMs) }

    companion object {
        const val MAX_PER_RUN = 300
        val WINDOW_MS = TimeUnit.HOURS.toMillis(24)
    }
}
