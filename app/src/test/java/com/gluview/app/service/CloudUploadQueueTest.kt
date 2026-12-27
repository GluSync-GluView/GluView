package com.gluview.app.service

import com.gluview.app.data.local.entity.GlucoseEntity
import com.gluview.app.data.remote.UploadResult
import com.gluview.app.data.repository.CloudUpload
import com.gluview.app.data.sibionics.EcoGlucoseEngine
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.domain.model.ReadingQuality
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Nenhuma leitura fica para trás na nuvem só porque a seguinte subiu. */
class CloudUploadQueueTest {
    private val min = 60_000L
    private var now = 1_800_000_000_000L
    private var cursor = now - 60 * min
    private val db = mutableListOf<GlucoseEntity>()
    private val sent = mutableListOf<Long>()
    private val marked = mutableListOf<Long>()
    private val devices = mutableMapOf<Long, String>()
    private var refuse: (Long) -> Boolean = { false }
    private var rejected: (Long) -> Boolean = { false }
    private var asked = 0
    private var lateFrom = 0L
    private var onlyConfirmed = false
    private var account = "a@x"

    private fun newQueue() = CloudUploadQueue(
        readings = { from -> db.filter { it.dateMs >= from } },
        send = { ms, _, _, device ->
            asked++
            when {
                refuse(ms) -> UploadResult.FAILED
                rejected(ms) -> UploadResult.REFUSED
                else -> { sent += ms; devices[ms] = device; if (device == EcoGlucoseEngine.DEVICE) marked += ms; UploadResult.SENT }
            }
        },
        sources = { mapOf("AA" to DataSourceType.LIBRE3.id) },
        loadCursor = { cursor }, saveCursor = { cursor = it }, loadLateFrom = { lateFrom }, saveLateFrom = { lateFrom = it },
        onlyConfirmed = { onlyConfirmed }, account = { account }, clock = { now })
    private val queue = newQueue()

    private fun row(ms: Long, savedAt: Long = ms, mac: String? = "AA", confirmed: Boolean? = null) =
        GlucoseEntity(dateMs = ms, sgvMgDl = 110.0, direction = "Flat", arrow = "→", status = "", delta = 0, isStale = false,
            minutesAgo = 0, fetchedAt = savedAt, sensorMac = mac, confirmed = confirmed).also { db += it }
    private suspend fun live(ms: Long) = queue.live(ms, 110.0, "Flat", "GluView-Libre3")

    @Test fun `a que falhou vai junto com a proxima, e a de agora vai primeiro`() = runBlocking {
        val a = now; row(a); refuse = { true }; live(a)
        assertEquals(now - 60 * min, cursor)
        now += min; val b = now; row(b); refuse = { it == a }; live(b)
        // A mais velha falhou de novo: a de agora chegou, mas o cursor não passa por cima do buraco.
        assertEquals(listOf(b), sent); assertTrue(cursor < a)
        now += min; val c = now; row(c); refuse = { false }; live(c)
        assertEquals(listOf(b, c, a), sent); assertEquals(c, cursor)
        // Nada sobra e nada se repete.
        queue.flush(); live(c)
        assertEquals(3, sent.size)
    }

    @Test fun `leituras recuperadas do sensor vao mesmo com data anterior ao cursor`() = runBlocking {
        row(now); live(now)
        val old = (1..5L).map { now - it * min }
        now += min
        old.forEach { row(it, savedAt = now) }
        row(now - 10 * min, savedAt = now, mac = null) // veio da nuvem: não volta para ela
        row(now - 20 * min, savedAt = now - 90 * min)  // já estava no banco: a fila antiga cuidou dela
        row(now); live(now)
        assertEquals(old.sorted(), sent.drop(2)); assertEquals(now, cursor)
        val size = sent.size; queue.flush(); assertEquals(size, sent.size)
    }

    @Test fun `outra pessoa entra no meio do lote e o resto nao vai para a conta dela`() = runBlocking {
        repeat(5) { row(now - (5 - it) * min) }
        rejected = { if (sent.size == 2) account = "b@x"; false }
        queue.flush()
        assertEquals("a que já estava saindo e as de antes", 3, sent.size)
        queue.flush(); assertEquals("a conta de agora segue a fila", 5, sent.size)
    }

    @Test fun `fila grande vai por partes, sem pular`() = runBlocking {
        cursor = now - 24 * 60 * min
        val all = (0 until 700).map { now - it * min }.onEach { row(it) }.sorted()
        live(now)
        assertEquals(1 + 300, sent.size); assertEquals(all[299], cursor)
        queue.flush(); queue.flush(); queue.flush()
        assertEquals(all.toSet(), sent.toSet()); assertEquals(700, sent.size); assertEquals(now, cursor)
    }

    /** Uma precisa e, nos 4 minutos seguintes, as provisórias que repetem o valor; devolve a hora da precisa. */
    private suspend fun fiveMinutes(): Long {
        now += min; val precise = now
        row(precise, confirmed = true); live(precise)
        repeat(4) { now += min; row(now, confirmed = false) }
        return precise
    }

    @Test fun `no modo das precisas a provisoria nao sobe, e o cursor passa por ela`() = runBlocking {
        onlyConfirmed = true
        val precise = listOf(fiveMinutes(), fiveMinutes(), fiveMinutes())
        assertEquals("nem junto com a precisa seguinte", precise, sent)
        queue.flush()
        assertEquals("nem no reenvio", precise, sent); assertEquals(now, cursor)
    }

    @Test fun `precisa que chega depois sobe, mesmo com o cursor adiante`() = runBlocking {
        onlyConfirmed = true
        fiveMinutes(); queue.flush()
        val same = now - min // o cursor já passou por ela como provisória
        now += min
        db.removeAll { it.dateMs == same }; row(same, savedAt = now, confirmed = true)
        val old = now - 30 * min
        row(old, savedAt = now, confirmed = true); row(old + min, savedAt = now, confirmed = false)
        sent.clear(); queue.flush()
        assertEquals(listOf(old, same), sent)
    }

    @Test fun `no modo de todas as medicoes a provisoria continua subindo`() = runBlocking {
        val first = fiveMinutes(); queue.flush()
        assertEquals((0..4L).map { first + it * min }, sent); assertEquals(now, cursor)
    }

    @Test fun `a do GS1 Eco sobe marcada como em teste, ao vivo e no reenvio`() = runBlocking {
        val eco = "2FNN4KKV1DG74N"
        val a = now - 2 * min; val b = now - min
        row(a, mac = eco); row(b); row(now, mac = eco)
        queue.live(now, 110.0, "Flat", EcoGlucoseEngine.DEVICE)
        assertEquals(listOf(now, a, b), sent); assertEquals(listOf(now, a), marked)
        // A do Eco de outro celular veio do GluSync: não volta para ele.
        val old = now - 30 * min
        now += min; row(old, savedAt = now, mac = "GluView-Eco"); queue.flush()
        assertEquals(3, sent.size)
    }

    @Test fun `uma leitura recusada nao para as outras, e volta a ser tentada`() = runBlocking {
        val all = (1..6L).map { now - it * min }.onEach { row(it) }.sorted()
        rejected = { it == all[1] }; queue.flush()
        assertEquals(all - all[1], sent); assertEquals("não passa pela recusada", all[0], cursor)
        rejected = { false }; queue.flush()
        assertEquals(all.toSet(), sent.toSet()); assertEquals(6, sent.size); assertEquals(all.last(), cursor)
    }

    @Test fun `servidor que recusa tudo nao recebe a fila inteira a cada leitura`() = runBlocking {
        (1..50L).forEach { row(now - it * min) }
        rejected = { true }; queue.flush()
        assertEquals(CloudUploadQueue.MAX_REFUSED, asked); assertEquals(0, sent.size)
    }

    @Test fun `tres leituras sempre recusadas nao seguram as que vem depois, e o cursor espera por elas`() = runBlocking {
        val bad = (28..30L).map { now - it * min }.onEach { row(it) }
        (1..20L).forEach { row(now - it * min) }
        rejected = { it in bad }; queue.flush()
        assertEquals("na primeira vez para nelas", 0, sent.size)
        queue.flush()
        assertEquals((1..20L).map { now - it * min }.sorted(), sent)
        assertTrue("o cursor não passa por cima do que falta", cursor < bad.min())
        rejected = { false }; queue.flush()
        assertEquals(bad.toSet(), sent.drop(20).toSet()); assertEquals(23, sent.size)
        queue.flush(); assertEquals(23, sent.size); assertEquals(now - min, cursor)
    }

    @Test fun `atrasada gravada pouco antes de o app fechar sobe quando ele volta`() = runBlocking {
        row(now); live(now); queue.flush()
        now += min; val old = now - 30 * min; row(old, savedAt = now) // o app fecha antes de mandar
        now += 60 * min; newQueue().flush()
        assertEquals(1, sent.count { it == old }); val size = sent.size
        now += min; newQueue().flush()
        assertEquals("só uma vez", size, sent.size)
    }

    @Test fun `cada leitura sobe com o nome do sensor que a mediu`() = runBlocking {
        row(now - 4 * min); row(now - 3 * min, mac = "ZZ"); row(now - 2 * min, mac = "app:com.outro"); row(now - min, mac = "xdrip:G7")
        queue.flush()
        assertEquals(listOf("GluView-Libre3", CloudUpload.UNKNOWN_DEVICE, "GluView-NotifApp", "GluView-xDripIn"), sent.map { devices[it] })
    }

    @Test fun `cursor no futuro volta para a janela, e so vai o que tem ate 24 h`() = runBlocking {
        cursor = now + 5 * 24 * 60 * min
        row(now - 25 * 60 * min); row(now - 60 * min); row(now)
        queue.flush()
        assertEquals(listOf(now - 60 * min, now), sent); assertEquals(now, cursor)
    }

    @Test fun `a que o algoritmo do sensor nao garante nao sobe, e o cursor passa por ela`() = runBlocking {
        row(now); live(now); val first = now
        now += min; db += row(now).copy(quality = ReadingQuality.ALGORITHM_WARNING.code).also { db.removeAt(db.lastIndex) }
        now += min; row(now); live(now)
        assertEquals(listOf(first, now), sent.sorted()); assertEquals(now, cursor)
    }
}
