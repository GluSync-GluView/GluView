package com.gluview.app.service

import com.gluview.app.data.local.entity.GlucoseEntity
import com.gluview.app.data.remote.UploadResult
import com.gluview.app.data.repository.CloudUpload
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
 * anterior ao cursor e vão pela lista de [sent]. [loadLateFrom] guarda até que gravação elas já foram conferidas, para o app
 * que fecha antes de mandá-las não as esquecer.
 *
 * No modo "Precisas a cada 5min" ([onlyConfirmed]) a provisória do Sibionics, que só repete o valor anterior,
 * não sobe e o cursor passa por ela: na nuvem, um minuto antes da precisa, ela fazia uma variação comum de
 * 5 minutos parecer queda ou subida rápida para quem acompanha. A que o algoritmo do sensor avisou não ser confiável
 * também não sobe, em nenhum modo.
 *
 * Janela de 24 h e [MAX_PER_RUN] por vez. Para na 1ª falha de conexão; a leitura que o servidor recusa fica para depois e
 * as outras seguem, até [MAX_REFUSED]. Mandar de novo não duplica: o servidor junta pela data.
 */
internal class CloudUploadQueue(
    private val readings: suspend (fromMs: Long) -> List<GlucoseEntity>,
    /** `device`: o nome da origem (ver [CloudUpload.device]). */
    private val send: suspend (dateMs: Long, sgvMgDl: Double, arrow: String, device: String) -> UploadResult,
    /** Endereço → fonte dos sensores deste celular. */
    private val sources: suspend () -> Map<String, String>,
    private val loadCursor: suspend () -> Long,
    private val saveCursor: suspend (Long) -> Unit,
    private val loadLateFrom: suspend () -> Long,
    private val saveLateFrom: suspend (Long) -> Unit,
    private val onlyConfirmed: suspend () -> Boolean,
    /** A conta de agora: se outra pessoa entra no meio de um lote, o resto dele não vai para a conta dela. */
    private val account: suspend () -> String = { "" },
    private val onBatch: (Int) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val mutex = Mutex()
    private val startedAtMs = clock()
    /** Datas aceitas desde que o serviço subiu. */
    private val sent = HashSet<Long>()
    /** Datas que o servidor já recusou: vão por último, para três delas não segurarem as outras até saírem da janela. */
    private val refusedBefore = HashSet<Long>()

    /** Leitura de agora: vai primeiro, porque é a que quem acompanha está esperando; o que ficou para trás vai em seguida. */
    suspend fun live(dateMs: Long, sgvMgDl: Double, arrow: String, device: String) {
        mutex.withLock {
            if (dateMs <= cursor() || dateMs in sent) return
            if (send(dateMs, sgvMgDl, arrow, device) != UploadResult.SENT) return
            sent += dateMs
            if (sendBacklog(until = dateMs - 1)) advance(dateMs)
        }
    }

    /** O que ficou para trás (sem internet, servidor fora, dados móveis poupados). */
    suspend fun flush() { mutex.withLock { sendBacklog(until = clock()) } }

    /** true = não sobrou nada até [until]. */
    private suspend fun sendBacklog(until: Long): Boolean {
        val cursor = cursor()
        val owner = account()
        val startedAt = clock()
        val from = startedAt - WINDOW_MS
        // Guardado já na primeira vez: se o app fechar antes do próximo passo, ele volta sabendo desde quando conferir.
        val lateFrom = loadLateFrom().takeIf { it in 1..startedAt } ?: startedAtMs.also { saveLateFrom(it) }
        sent.removeAll { it < from }
        refusedBefore.removeAll { it < from }
        val rows = readings(from).filter { it.dateMs in from..until }.sortedBy { it.dateMs }
        // A provisória fica fora de [sent]: se a mesma data vier confirmada depois, ela sobe como atrasada.
        val confirmedOnly = onlyConfirmed()
        val wanted = rows.filter { CloudUpload.wants(it, confirmedOnly) && it.dateMs !in sent }
        val pending = wanted.filter { it.dateMs > cursor }
        val late = wanted.filter { it.dateMs <= cursor && it.fetchedAt >= lateFrom }
        val batch = (pending + late).sortedBy { it.dateMs in refusedBefore }.take(MAX_PER_RUN)
        val held = batch.filter { it.dateMs in refusedBefore }.minOfOrNull { it.dateMs } ?: Long.MAX_VALUE
        if (batch.isNotEmpty()) onBatch(batch.size)
        val names = if (batch.isEmpty()) emptyMap() else sources()
        var refused = 0
        for (e in batch) {
            if (account() != owner) return false
            when (send(e.dateMs, e.sgvMgDl, ArrowMapper.toAssetName(e.arrow), CloudUpload.device(e.sensorMac, names))) {
                UploadResult.SENT -> {
                    sent += e.dateMs; refusedBefore -= e.dateMs
                    if (e.dateMs in (cursor + 1) until held && refused == 0) advance(e.dateMs)
                }
                UploadResult.REFUSED -> { refusedBefore += e.dateMs; if (++refused >= MAX_REFUSED) return false }
                UploadResult.FAILED -> return false
            }
        }
        if (refused > 0 || batch.size < pending.size + late.size) return false
        rows.lastOrNull()?.let { advance(it.dateMs) }
        if (late.isNotEmpty() || startedAt - lateFrom >= LATE_STEP_MS) saveLateFrom(startedAt)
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
        const val MAX_REFUSED = 3
        /** De quanto em quanto tempo guardar até onde as atrasadas foram conferidas. */
        private const val LATE_STEP_MS = 10 * 60_000L
        val WINDOW_MS = TimeUnit.HOURS.toMillis(24)
    }
}
