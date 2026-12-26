package com.gluview.app.service

import com.gluview.app.domain.model.ReadingQuality
import com.gluview.app.data.local.entity.GlucoseEntity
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
    private var refuse: (Long) -> Boolean = { false }
    private var onlyConfirmed = false

    private val queue = CloudUploadQueue(
        readings = { from -> db.filter { it.dateMs >= from } },
        send = { ms, _, _, unproven -> if (refuse(ms)) false else { sent += ms; if (unproven) marked += ms; true } },
        loadCursor = { cursor }, saveCursor = { cursor = it }, onlyConfirmed = { onlyConfirmed }, clock = { now })

    private fun row(ms: Long, savedAt: Long = ms, mac: String? = "AA", confirmed: Boolean? = null) =
        GlucoseEntity(dateMs = ms, sgvMgDl = 110.0, direction = "Flat", arrow = "→", status = "", delta = 0, isStale = false,
            minutesAgo = 0, fetchedAt = savedAt, sensorMac = mac, confirmed = confirmed).also { db += it }
    private suspend fun live(ms: Long) = queue.live(ms, 110.0, "Flat", unproven = false)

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
        queue.live(now, 110.0, "Flat", unproven = true)
        assertEquals(listOf(now, a, b), sent); assertEquals(listOf(now, a), marked)
        // A do Eco de outro celular veio do GluSync: não volta para ele.
        val old = now - 30 * min
        now += min; row(old, savedAt = now, mac = "GluView-Eco"); queue.flush()
        assertEquals(3, sent.size)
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
