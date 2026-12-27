package com.gluview.app.data.sibionics

import android.app.Application
import com.gluview.app.data.remote.dto.SensorCalibrationRequestDto
import com.gluview.app.data.repository.SensorHistoryRepository
import com.gluview.app.testing.ReadingStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

/** Ajuste fino do Sibionics: só com leitura de agora, sensor aquecido, glicemia estável e correção pequena. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SibionicsFineTuneTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var tuner: SibionicsFineTuner
    private val server = mutableListOf<Double>()
    private val mac = "C4:7C:8D:00:00:01"

    @Before fun setUp() {
        store = ReadingStore(tmp.root)
        store.cloud = { name, body -> if (name == "updateSensorCalibration") server += (body as SensorCalibrationRequestDto).factor; Response.success(Unit) }
        val history = SensorHistoryRepository(store.db.sensorHistoryDao(), store.api, store.prefs)
        tuner = SibionicsFineTuner(store.prefs, store.repo, history, store.logger)
        runBlocking {
            store.prefs.saveSibionicsSensor(mac, "", "1A2B3C4D")
            history.startNew(mac, "", "1A2B3C4D", "SIBIONICS_NACIONAL")
        }
    }
    @After fun tearDown() = store.close()

    /** Leituras de fábrica de minuto em minuto até [agoMin] atrás, chegando a [mgdl] e mudando [per5min] a cada 5 min. */
    private fun measure(mgdl: Double, agoMin: Int = 0, sensorMinute: Int = 3000, per5min: Double = 0.0, sensor: String = mac) = runBlocking {
        val now = System.currentTimeMillis()
        for (i in 15 downTo 0) store.repo.storeExternalReading(
            dateMs = now - (agoMin + i) * 60_000L, sgvMgDl = mgdl - per5min * i / 5, arrow = "→", delta = 0, makeCurrent = false,
            rawMmol = (mgdl - per5min * i / 5) / 18.0182, calibFactor = 1.0, sensorMac = sensor, sensorAgeMin = sensorMinute - i)
    }
    private fun refusal(meter: Int) = (runBlocking { tuner.evaluate(meter) } as FineTuneResult.Refused).reason
    private fun proposal(meter: Int) = (runBlocking { tuner.evaluate(meter) } as FineTuneResult.Ready).proposal
    private fun factor() = runBlocking { store.prefs.sibionicsCalFactor.first() }

    @Test fun `leitura de 3 horas atras nao serve para ajustar`() {
        measure(100.0, agoMin = 180)
        assertEquals(FineTuneRefusal.NO_RECENT_READING, refusal(110))
    }

    @Test fun `a leitura precisa ter menos de 10 minutos e ser deste sensor`() {
        measure(100.0, sensor = "AA:AA:AA:AA:AA:AA")
        assertEquals(FineTuneRefusal.NO_RECENT_READING, refusal(110))
        measure(100.0, agoMin = 10)
        assertEquals(FineTuneRefusal.NO_RECENT_READING, refusal(110))
    }

    @Test fun `fator fora de 0,7 a 1,4 e recusado`() {
        measure(100.0)
        assertEquals(FineTuneRefusal.TOO_DIFFERENT, refusal(200))
        assertEquals(FineTuneRefusal.TOO_DIFFERENT, refusal(141))
        assertEquals(FineTuneRefusal.TOO_DIFFERENT, refusal(69))
        assertEquals(1.39, proposal(139).factor, 0.001)
        assertEquals(0.71, proposal(71).factor, 0.001)
    }

    @Test fun `sensor aquecendo e glicemia mudando rapido sao recusados`() {
        measure(100.0, sensorMinute = 90)
        assertEquals(FineTuneRefusal.WARMUP, refusal(110))
    }

    @Test fun `glicemia mudando rapido e recusada`() {
        measure(100.0, per5min = -8.0)
        assertEquals(FineTuneRefusal.FAST_CHANGE, refusal(110))
    }

    @Test fun `uma leitura so nao diz se a glicemia esta estavel`() {
        val now = System.currentTimeMillis()
        assertEquals(FineTuneResult.Refused(FineTuneRefusal.FEW_READINGS, FactoryReading(now, 100.0, 3000)),
            SibionicsFineTune.evaluate(110, 1.0, listOf(FactoryReading(now, 100.0, 3000)), now))
    }

    @Test fun `a pessoa ve 55, 70 e 180 antes e depois, e so entao grava aqui e no servidor`() {
        measure(100.0)
        val first = proposal(120)
        assertEquals(listOf(55 to 66, 70 to 84, 180 to 216), first.examples)
        assertEquals("nada muda antes de confirmar", 1.0, factor(), 0.0)
        runBlocking { tuner.apply(first) }
        assertEquals(1.2, factor(), 0.001)
        assertEquals("reajustar parte do que aparece hoje", listOf(55 to 50, 70 to 64, 180 to 165), proposal(110).examples)
        runBlocking { tuner.reset() }
        assertEquals(1.0, factor(), 0.0)
        assertEquals("a cópia do servidor também volta ao de fábrica", listOf(1.2, 1.0), server.map { Math.rint(it * 1000) / 1000 })
        assertTrue(runBlocking { store.db.sensorHistoryDao().getActive() }!!.calibrationFactor == 1.0)
    }
}
