package com.gluview.app.data.sibionics

import com.gluview.app.data.local.entity.unreliable
import com.gluview.app.domain.model.ReadingQuality
import android.app.Application
import com.gluview.app.data.local.entity.SensorHistoryEntity
import com.gluview.app.data.sibionics.SibionicsProtocol.Reading
import com.gluview.app.testing.ReadingStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections

/** Ligar um sensor já em uso é normal: cada medição tem de cair na hora dela, e só a de agora é a atual. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SibionicsRecorderTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private val holder = SibionicsStatusHolder()
    private val mac = "AA:BB:CC:DD:EE:FF"
    private val min = 60_000L
    private val now = System.currentTimeMillis()
    private val watch = CoroutineScope(Dispatchers.Unconfined)
    private val promoted = Collections.synchronizedList(ArrayList<Pair<Long, Double>>())

    @Before fun setUp() {
        store = ReadingStore(tmp.root)
        watch.launch { store.repo.currentReading.collect { r -> if (r != null) promoted += r.epochMs to r.sgvMgDl } }
    }
    @After fun tearDown() { watch.cancel(); store.close() }

    private fun recorder() = SibionicsRecorder(store.repo, store.prefs, holder, store.logger)
    private fun reading(i: Int, remaining: Int?, mgdl: Int = 100 + i % 50) = Reading(i, mgdl, mgdl / 18.0182, 0, remaining = remaining)
    private fun rows() = runBlocking { store.repo.getRecentReadings(0L) }.sortedBy { it.dateMs }

    /** O sensor despeja [range] em pacotes de 16, um a cada 200 ms, terminando em [endMs]. */
    private suspend fun SibionicsRecorder.dump(range: IntRange, endMs: Long, tells: Boolean, mgdl: (Int) -> Int = { 100 + it % 50 }) {
        val packets = range.chunked(16)
        packets.forEachIndexed { k, p ->
            record(p.map { reading(it, if (tells) range.last - it else null, mgdl(it)) }, endMs - (packets.size - 1 - k) * 200L, mac)
        }
    }

    @Test fun `sensor no segundo dia - historico na hora certa e so a leitura de agora vira a atual`() = runBlocking {
        val age = 2 * 1440
        // Uma baixa de ontem no histórico não pode aparecer como a glicemia de agora.
        recorder().dump(1..age, now, tells = true) { if (it in 1000..1030) 45 else 110 }
        val rows = rows()
        assertEquals((1..age).toList(), rows.map { it.sensorAgeMin })
        for (r in rows) assertTrue("minuto ${r.sensorAgeMin}", now - (age - r.sensorAgeMin!!) * min - r.dateMs in 0..min)
        assertEquals("a baixa ficou em ontem", 31, rows.count { it.sgvMgDl == 45.0 })
        assertTrue("$promoted", promoted.isNotEmpty() && promoted.all { it.second == 110.0 && now - it.first <= 6 * min })
        assertEquals(rows.last().dateMs, store.repo.currentReading.value!!.epochMs)
        assertEquals(age, holder.status.value.lastIndex)
        assertEquals(rows.last().dateMs - age * min, store.prefs.sibionicsSensorStartMs.first())
    }

    @Test fun `quem nao diz quanto falta espera a leitura ao vivo e ai grava tudo certo`() = runBlocking {
        val r = recorder()
        r.dump(1..800, now - 2 * min, tells = false)
        assertTrue(r.isWaiting); assertEquals(0, rows().size); assertNull(store.repo.currentReading.value)
        r.record(listOf(reading(801, null)), now - min, mac)
        r.record(listOf(reading(802, null)), now, mac)
        assertEquals(802, rows().size)
        for (e in rows()) assertTrue(kotlin.math.abs(now - (802 - e.sensorAgeMin!!) * min - e.dateMs) <= min)
        assertTrue(!r.isWaiting)
        assertTrue(rows().all { it.dateMs <= now })
    }

    @Test fun `instalacao que ja estava datando no futuro se conserta sem perder leitura`() = runBlocking {
        // Como a 1.8.11 deixava: início fixado no primeiro pacote do histórico de um sensor de 1 dia.
        val wrong = now - 16 * min
        for (i in 1..1440) store.repo.storeExternalReading(wrong + i * min, 100.0, "→", 0, makeCurrent = i == 1440, sensorMac = mac, sensorAgeMin = i)
        store.repo.storeExternalReading(now - 90 * 1440 * min, 77.0, "→", 0, false, sensorMac = mac, sensorAgeMin = 5000) // sensor anterior, mesmo transmissor
        store.prefs.saveSibionicsSensorStart(wrong)
        holder.restoreAnchor("S", wrong)
        assertTrue(rows().last().dateMs > now + 23 * 60 * min)

        recorder().record(listOf(reading(1441, 0, 123)), now, mac)
        val rows = rows()
        assertEquals("nenhuma a menos", 1442, rows.size)
        assertTrue("nada no futuro", rows.all { it.dateMs <= now })
        assertEquals((1..1441).toList(), rows.drop(1).map { it.sensorAgeMin })
        for (r in rows.drop(1)) assertEquals(now - (1441 - r.sensorAgeMin!!) * min, r.dateMs)
        assertEquals("a do sensor anterior não muda", 77.0 to now - 90 * 1440 * min, rows.first().sgvMgDl to rows.first().dateMs)
        assertEquals(123.0, store.repo.currentReading.value!!.sgvMgDl, 0.0)
        assertEquals(now - 1441 * min, holder.status.value.sensorStartMs)
    }

    @Test fun `volta de 3 horas sem sinal preenche o buraco sem repetir nem promover o passado`() = runBlocking {
        val r = recorder()
        r.record(listOf(reading(500, 0, 90)), now - 180 * min, mac)
        promoted.clear()
        r.dump(501..680, now, tells = true) { if (it == 600) 48 else 95 }
        assertEquals((500..680).toList(), rows().map { it.sensorAgeMin })
        assertTrue("$promoted", promoted.none { it.second == 48.0 })
        assertEquals(95.0, store.repo.currentReading.value!!.sgvMgDl, 0.0)
        // O app reinicia e o sensor manda de novo o que já estava gravado, com alguns segundos de diferença.
        recorder().dump(640..681, now + min - 3_000, tells = true) { 95 }
        assertEquals("cada minuto uma vez", (500..681).toList(), rows().map { it.sensorAgeMin })
    }

    /** Um dia de sensor, minuto a minuto, com o relógio do celular voltando 2 h no meio e sendo corrigido 3 h depois. */
    @Test fun `relogio que volta e depois e corrigido nao deixa leitura fora do lugar`() = runBlocking {
        store.db.sensorHistoryDao().insert(SensorHistoryEntity(mac = mac, serial = "S", customerId = null, source = "X", startedAt = now - 2 * 1440 * min))
        val r = recorder()
        val start = now - 1100 * min
        for (i in 1..1100) {
            val real = start + i * min
            // A entrega atrasa alguns segundos, cada vez um pouco: o início calculado balança.
            r.record(listOf(reading(i, 0)), real + (i % 7) * 1_000L - if (i in 500..680) 120 * min else 0, mac)
        }
        val rows = rows()
        assertEquals((1..1100).toList(), rows.map { it.sensorAgeMin })
        assertEquals("fora do lugar", 0, rows.count { kotlin.math.abs(it.dateMs - (start + it.sensorAgeMin!! * min)) > min })
    }

    @Test fun `40 minutos com o mesmo valor continuam com leitura atual`() = runBlocking {
        val r = recorder()
        for (i in 500..540) {
            r.record(listOf(reading(i, 0, 104).copy(confirmed = i == 500)), now - (540 - i) * min, mac)
            val age = now - (540 - i) * min - store.repo.currentReading.value!!.epochMs
            assertTrue("no minuto $i a atual tinha ${age / min} min", age < 5 * min)
        }
        assertEquals("uma confirmada a cada 5 min", (500..540 step 5).toList(), rows().filter { it.confirmed == true }.map { it.sensorAgeMin })
    }

    @Test fun `pacote do historico nao diz que o sensor esta conectado agora`() = runBlocking {
        val r = recorder()
        r.record(listOf(reading(500, 120, 90)), now, mac)
        assertTrue(!holder.status.value.connected)
        assertEquals(now - 120 * min, holder.status.value.lastReadingMs)
        r.record(listOf(reading(620, 0, 90)), now, mac)
        assertTrue(holder.status.value.connected); assertEquals(now, holder.status.value.lastReadingMs)
    }

    @Test fun `variacao so contra leitura proxima`() = runBlocking {
        val r = recorder()
        r.record(listOf(reading(500, 0, 90)), now - 60 * min, mac)
        r.record(listOf(reading(560, 0, 150)), now, mac)
        assertEquals("60 minutos depois não é variação", 0, store.repo.currentReading.value!!.delta)
        r.record(listOf(reading(561, 0, 153)), now + min, mac)
        assertEquals(3, store.repo.currentReading.value!!.delta)
    }

    @Test fun `primeiros 15 minutos do sensor entram no grafico mas nao viram a atual`() = runBlocking {
        val r = recorder()
        for (i in 1..14) r.record(listOf(reading(i, 0, 36)), now - (15 - i) * min, mac)
        assertNull(store.repo.currentReading.value); assertEquals(14, rows().size)
        r.record(listOf(reading(15, 0, 100)), now, mac)
        assertEquals(100.0, store.repo.currentReading.value!!.sgvMgDl, 0.0)
    }

    @Test fun `GS3 usa o inicio e a seta do proprio protocolo`() = runBlocking {
        val start = now - 300 * min
        recorder().record(listOf(Reading(300, 99, 5.5, 3, arrow = SibionicsGS3Protocol.arrowOf(3))), now, mac, knownStartMs = start)
        val r = store.repo.currentReading.value!!
        assertEquals(99.0 to "↘", r.sgvMgDl to r.arrow); assertEquals(now, r.epochMs)
    }

    @Test fun `banco que recusa a gravacao nao cala a baixa nem perde os minutos`() = runBlocking {
        val r = recorder()
        r.record(listOf(reading(500, 0, 90)), now - 4 * min, mac)
        store.db.openHelper.writableDatabase.execSQL("PRAGMA query_only=ON")
        r.record((501..503).map { reading(it, 503 - it, 50) }, now - min, mac)
        assertEquals("a baixa vira a leitura atual mesmo assim", 50.0, store.repo.currentReading.value!!.sgvMgDl, 0.0)
        assertTrue("o estado do algoritmo não pode ser salvo como gravado", r.isWaiting)
        assertTrue(store.repo.storageFailing.value)
        store.db.openHelper.writableDatabase.execSQL("PRAGMA query_only=OFF")
        r.record(listOf(reading(504, 0, 52)), now, mac)
        assertEquals("nenhum minuto perdido", (500..504).toList(), rows().map { it.sensorAgeMin })
        assertTrue(!r.isWaiting && !store.repo.storageFailing.value)
        assertEquals(52.0, store.repo.currentReading.value!!.sgvMgDl, 0.0)
    }

    @Test fun `mudanca no meio do pacote de volta do sinal vira a leitura atual`() = runBlocking {
        assertEquals("modo padrão", "CONFIRMED_ONLY", store.prefs.glucoseDisplayMode.first())
        val r = recorder()
        r.record(listOf(reading(500, 0, 90)), now - 10 * min, mac)
        // Dez minutos fora de alcance: o 65 aparece no quarto minuto do pacote e os dois últimos o repetem.
        val values = listOf(82, 74, 68, 65, 65, 65)
        r.record(values.mapIndexed { i, v -> reading(505 + i, 5 - i, v).copy(confirmed = i < 4) }, now, mac)
        assertEquals(65.0 to now, store.repo.currentReading.value!!.let { it.sgvMgDl to it.epochMs })
        // Repetir o mesmo número ao vivo segue sem trocar a leitura atual (modo "Precisas a cada 5min").
        r.record(listOf(reading(511, 0, 65).copy(confirmed = false)), now + min, mac)
        assertEquals(now, store.repo.currentReading.value!!.epochMs)
        r.record(listOf(reading(512, 0, 62)), now + 2 * min, mac)
        assertEquals(62.0, store.repo.currentReading.value!!.sgvMgDl, 0.0)
    }

    @Test fun `leitura com aviso do algoritmo fica no grafico e nao vira a atual`() = runBlocking {
        val r = recorder()
        r.record(listOf(reading(500, 0, 150)), now - 40 * min, mac)
        promoted.clear()
        // Corrente zero: o algoritmo repete 150 mg/dL enquanto o sensor não mede nada.
        for (i in 501..530) r.record(listOf(reading(i, 0, 150).copy(unreliable = true, confirmed = false, trend = 1)), now - (540 - i) * min, mac)
        assertEquals("a atual envelhece, e daí vem o aviso de sem sinal", now - 40 * min, store.repo.currentReading.value!!.epochMs)
        assertTrue("$promoted", promoted.isEmpty())
        val marked = rows().drop(1)
        assertEquals((501..530).toList(), marked.map { it.sensorAgeMin })
        assertTrue(marked.all { it.unreliable && it.arrow == "" && it.delta == 0 && it.sgvMgDl == 150.0 })
        val status = holder.status.value
        assertEquals("última leitura que vale", now - 40 * min, status.lastReadingMs)
        assertEquals(530 to now - 10 * min, status.lastIndex to status.lastWarnedMs)
        assertEquals(SensorWarning.UNRELIABLE, status.evaluateWarning(noSignalMin = 20, agingDays = 14, nowMs = now - 10 * min))
        // Voltou a medir: a primeira sem aviso vale na hora, mesmo repetindo o número, e a variação não usa as de aviso.
        r.record(listOf(reading(531, 0, 150).copy(confirmed = false)), now - 9 * min, mac)
        assertEquals(now - 9 * min, store.repo.currentReading.value!!.epochMs)
        assertEquals(true to 0, rows().last().let { it.confirmed to it.delta }); assertEquals(0L, holder.status.value.lastWarnedMs)
    }

    @Test fun `baixa medida com o sensor frio ou quente demais continua valendo para o alarme, e nao para dose`() = runBlocking {
        recorder().record(listOf(reading(500, 0, 62).copy(shifted = true)), now, mac)
        assertEquals(62.0 to now, store.repo.currentReading.value!!.let { it.sgvMgDl to it.epochMs })
        val quality = ReadingQuality.of(rows().single().quality)
        assertEquals(ReadingQuality.DISPLAY_ONLY, quality); assertTrue(!quality.validForDose)
        assertEquals(now, holder.status.value.lastReadingMs)
    }

    @Test fun `pacote com aviso no ultimo minuto mostra o ultimo que vale`() = runBlocking {
        recorder().record(listOf(reading(500, 2, 90), reading(501, 1, 60), reading(502, 0, 60).copy(unreliable = true)), now, mac)
        assertEquals("a baixa medida um minuto antes não some", 60.0 to now - min, store.repo.currentReading.value!!.let { it.sgvMgDl to it.epochMs })
        assertEquals(60 / 18.0182, holder.status.value.lastRawMmol, 0.001)
    }

    @Test fun `historico que chega atrasado nao passa a frente da leitura de agora`() = runBlocking {
        val r = recorder()
        val start = now - 300 * min
        r.record(listOf(reading(300, 0, 70)), now, mac, knownStartMs = start)
        r.record(listOf(reading(297, 3, 120), reading(298, 2, 110)), now + 5_000, mac, knownStartMs = start)
        assertEquals(70.0, store.repo.currentReading.value!!.sgvMgDl, 0.0)
        assertEquals(listOf(297, 298, 300), rows().map { it.sensorAgeMin })
    }

    /** SIB#7: transmissor reaproveitado, sensor novo. As leituras do sensor de antes são de outro período. */
    @Test fun `sensor novo no mesmo transmissor nao muda a hora das leituras do anterior`() = runBlocking {
        val dao = store.db.sensorHistoryDao()
        fun period(startedAt: Long) = SensorHistoryEntity(mac = mac, serial = "S", customerId = null, source = "X", startedAt = startedAt)
        dao.startPeriod(period(now - 1000 * min))
        recorder().dump(1..900, now - 60 * min, tells = true)
        val before = rows().map { it.dateMs }
        dao.startPeriod(period(now - 50 * min))
        store.prefs.saveSibionicsSetup(mac, "", "NOVO1234", null, "SIBIONICS_CHINES", newSensor = true)
        // Pior caso: o início do sensor anterior ainda na memória. Mesmo assim ele não pode arrastar as linhas dele.
        val r = recorder()
        for (i in 20..30) r.record(listOf(reading(i, 0)), now - (30 - i) * min, mac)
        assertEquals("nenhuma das antigas saiu do lugar", before, rows().take(900).map { it.dateMs })
        // A primeira cai no minuto 20 do anterior, que já está guardado, e não pode ficar no lugar dele.
        assertEquals((21..30).toList(), rows().drop(900).map { it.sensorAgeMin })
        assertTrue(rows().all { it.dateMs <= now })
        // Sem período registrado para este endereço, linha de período conhecido também não muda.
        dao.endOpenEntries(now)
        assertEquals(0, store.repo.realignSensorReadings(mac, now - 5 * min, min, before.first() - min))
    }
}
