package com.gluview.app.therapy

import android.app.Application
import com.gluview.app.data.sibionics.SibionicsProtocol.Reading
import com.gluview.app.data.sibionics.SibionicsRecorder
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.testing.ReadingStore
import com.gluview.therapy.CalPair
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** O Sibionics tem o ajuste fino (tela do sensor) e a calibração por pares: as duas nunca podem se somar. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CalibrationFineTuneTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var recorder: SibionicsRecorder
    private lateinit var manager: CalibrationManager
    private val mac = "AA:BB:CC:DD:EE:FF"
    private val min = 60_000L
    private val now = System.currentTimeMillis()
    private var index = 1000

    @Before fun setUp() = runBlocking<Unit> {
        store = ReadingStore(tmp.root)
        recorder = SibionicsRecorder(store.repo, store.prefs, SibionicsStatusHolder(), store.logger)
        manager = CalibrationManager(store.prefs, store.db.glucoseDao(), store.db.sensorHistoryDao())
        store.prefs.saveSibionicsSensor(mac = mac, serial = "S", customerId = "1A2B3C4D")
        store.prefs.saveCalibrationEnabled(true)
    }
    @After fun tearDown() = store.close()

    /** O sensor (de fábrica) mede [factory]; devolve o que o app guarda. */
    private fun measure(factory: Double): Double = runBlocking {
        index++
        recorder.record(listOf(Reading(index, factory.toInt(), factory / 18.0182, 0, remaining = 0)), now + (index - 1010) * min, mac)
        store.repo.getRecentReadings(0L).maxBy { it.dateMs }.sgvMgDl
    }
    private fun savePairs(vararg p: StoredCalPair) = runBlocking { store.prefs.saveCalibrationPairs(CalibrationManager.encode(p.toList())) }
    /** O sensor marca 2/3 do real: os pares corrigem 40 para 60 e 100 para 120 (+20). */
    private fun pair(sensor: Double, finger: Double, minAgo: Int, factor: Double = 1.0) = StoredCalPair(mac, CalPair(now - minAgo * min, finger, sensor), factor)

    @Test fun `so os pares - corrige uma vez`() {
        savePairs(pair(60.0, 80.0, 600), pair(100.0, 120.0, 300))
        assertEquals(60.0, measure(40.0), 1.5)
    }

    @Test fun `ajuste fino feito depois dos pares - vale so o ajuste fino`() {
        savePairs(pair(60.0, 80.0, 600), pair(100.0, 120.0, 300))
        runBlocking { store.prefs.saveSibionicsCalFactor(1.5) }
        assertEquals("60 real não pode virar 80 ou 90", 60.0, measure(40.0), 0.6)
        runBlocking { store.prefs.saveSibionicsCalFactor(1.0) }
        assertEquals("voltou ao de fábrica: os pares voltam a valer", 60.0, measure(40.0), 1.5)
    }

    @Test fun `pares feitos com o ajuste fino ligado continuam valendo com ele`() {
        runBlocking { store.prefs.saveSibionicsCalFactor(1.5) }
        savePairs(pair(90.0, 100.0, 600, 1.5), pair(150.0, 160.0, 300, 1.5))
        assertEquals("40 x 1,5 = 60, e os pares somam 10", 70.0, measure(40.0), 1.0)
        runBlocking { store.prefs.saveSibionicsCalFactor(1.4) }
        assertEquals("mudou o ajuste fino: só ele", 56.0, measure(40.0), 0.6)
    }

    @Test fun `a tela mostra so os pares que valem e desfazer apaga o ultimo deles`() = runBlocking {
        savePairs(pair(60.0, 80.0, 600), pair(100.0, 120.0, 300), pair(90.0, 100.0, 200, 1.5))
        measure(100.0)
        assertEquals(listOf(80.0, 120.0), manager.current().second.map { it.pair.fingerstickMgDl })
        manager.undoLast()
        assertEquals(listOf(80.0, 100.0), manager.pairs().map { it.pair.fingerstickMgDl })
        store.prefs.saveSibionicsCalFactor(1.5); measure(100.0)
        assertEquals(listOf(100.0), manager.current().second.map { it.pair.fingerstickMgDl })
    }

    @Test fun `o texto guardado diz o ajuste, e o de antes continua sendo lido`() {
        val l = listOf(pair(60.0, 80.0, 6), pair(90.0, 100.0, 2, 1.5))
        assertEquals(l, CalibrationManager.decode(CalibrationManager.encode(l)))
        assertEquals("não diz o ajuste: não se inventa um", listOf(null), CalibrationManager.decode("$mac|5|100.0|110.0").map { it.factor })
        assertEquals(0, CalibrationManager.decode("$mac|5|100.0|110.0|x;$mac|5|100.0|110.0|1.5|9").size)
    }

    /** Pares da versão antiga, sem o ajuste anotado; [factors] = ajuste gravado na leitura de cada hora (null = sem leitura). */
    private fun oldPairs(vararg factors: Double?) = runBlocking {
        val ats = listOf(600, 300).map { now - it * min }
        ats.zip(factors.toList()).forEach { (at, f) ->
            if (f != null) store.repo.storeExternalReading(at, 80.0, "→", 0, makeCurrent = false, calibFactor = f, sensorMac = mac)
        }
        store.prefs.saveCalibrationPairs("$mac|${ats[0]}|80.0|60.0;$mac|${ats[1]}|120.0|100.0")
    }

    @Test fun `par antigo feito com ajuste fino nao volta quando o ajuste e zerado`() {
        oldPairs(0.8, 0.8)
        assertEquals("65 real não pode virar 85", 65.0, measure(65.0), 0.6)
        runBlocking { store.prefs.saveSibionicsCalFactor(0.8) }
        assertEquals("com o ajuste em que foi feito, vale", 80 * 0.8 + 20, measure(80.0), 1.5)
    }

    @Test fun `par antigo feito sem ajuste continua valendo`() {
        oldPairs(1.0, 1.0)
        assertEquals(60.0, measure(40.0), 1.5)
    }

    @Test fun `par antigo sem leitura daquela hora fica de fora`() {
        oldPairs(1.0, null)
        assertEquals("só um par conhecido", listOf(80.0), runBlocking { measure(100.0); manager.current().second.map { it.pair.fingerstickMgDl } })
    }

    @Test fun `par antigo de outro sensor vale como antes`() {
        oldPairs(null, null)
        runBlocking { store.prefs.saveSibionicsSensor(mac = "11:22:33:44:55:66", serial = "O", customerId = "1A2B3C4D") }
        assertEquals(listOf(1.0, 1.0), runBlocking { manager.pairs().map { it.factor } })
    }
}
