package com.gluview.app.data.health

import android.content.Context
import androidx.health.connect.client.records.BloodGlucoseRecord
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.metadata.Metadata
import com.gluview.app.data.datastore.HealthConnectToggles
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.data.local.entity.GlucoseEntity
import com.gluview.app.data.local.entity.HealthRecordEntity
import com.gluview.app.data.sibionics.EcoGlucoseEngine
import com.gluview.app.data.sibionics.GlucoseDisplayMode
import com.gluview.app.domain.model.ReadingQuality
import com.gluview.app.testing.ReadingStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import kotlin.reflect.KClass

/** Pacote 7.6 do plano de correções: o que vai para o Health Connect, o que não vai e o que uma falha não pode levar junto. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class HealthConnectSyncTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var gateway: FakeGateway
    private lateinit var sync: HealthConnectSync
    private val min = 60_000L
    private val day = 24 * 60 * min
    /** No passado: o Health Connect recusa registro com data no futuro. */
    private val now = 1_700_000_000_000L

    private class FakeGateway(context: Context) : HealthConnectGateway(context) {
        val sgv = mutableListOf<Double>()
        val meals = mutableListOf<Double>()
        val toRead = mutableMapOf<KClass<out Record>, List<Record>>()
        var onInsert: (List<Record>) -> Unit = {}
        var onRead: (KClass<out Record>) -> Unit = {}
        override fun status() = HealthConnectStatus.AVAILABLE
        override suspend fun granted() = permissionsFor(HealthConnectToggles(writeGlucose = true, writeNutrition = true, readSleep = true, readNutrition = true), true)
        override suspend fun insert(records: List<Record>) {
            onInsert(records)
            records.forEach { r ->
                if (r is BloodGlucoseRecord) sgv += r.level.inMilligramsPerDeciliter
                if (r is NutritionRecord) meals += r.totalCarbohydrate!!.inGrams
            }
        }
        @Suppress("UNCHECKED_CAST")
        override suspend fun <T : Record> readAll(type: KClass<T>, from: Instant, to: Instant): List<T> {
            onRead(type); return toRead[type].orEmpty() as List<T>
        }
    }

    @Before fun setUp() = runBlocking<Unit> {
        store = ReadingStore(tmp.root)
        gateway = FakeGateway(store.context)
        sync = HealthConnectSync(store.context, gateway, store.prefs, store.repo, store.db.eventLogDao(), store.db.healthRecordDao(), store.logger)
        store.prefs.saveHealthConnectToggles(HealthConnectToggles(writeGlucose = true, writeNutrition = true))
    }
    @After fun tearDown() = store.close()

    private fun add(mgdl: Double, agoMin: Long, gotAt: Long = now - agoMin * min, change: GlucoseEntity.() -> GlucoseEntity = { this }) = runBlocking {
        store.db.glucoseDao().insertReading(GlucoseEntity(dateMs = now - agoMin * min, sgvMgDl = mgdl, direction = "Flat", arrow = "→",
            status = "", delta = 0, isStale = false, minutesAgo = 0, fetchedAt = gotAt, sensorMac = "AA:BB").change())
    }
    private fun run(at: Long = now) = runBlocking { gateway.sgv.clear(); gateway.meals.clear(); sync.sync(foreground = true, now = at) }

    @Test fun `so vai o que foi medido de verdade`() {
        add(120.0, 10)
        add(101.0, 9) { copy(sensorMac = EcoGlucoseEngine.DEVICE) }
        add(39.0, 8) { copy(rangeMark = -1) }
        add(401.0, 7) { copy(rangeMark = 1) }
        add(102.0, 6) { copy(quality = ReadingQuality.ALGORITHM_WARNING.code) }
        add(103.0, 5) { copy(isStale = true) }
        add(125.0, 4)
        run()
        assertEquals(listOf(120.0, 125.0), gateway.sgv)
    }

    @Test fun `no modo de precisas a provisoria espera ser confirmada`() {
        runBlocking { store.prefs.saveGlucoseDisplayMode(GlucoseDisplayMode.CONFIRMED_ONLY.id) }
        add(120.0, 10) { copy(confirmed = true) }
        add(121.0, 5) { copy(confirmed = false) }
        run()
        assertEquals(listOf(120.0), gateway.sgv)
        add(130.0, 5, gotAt = now + min) { copy(confirmed = true) }
        run(now + 2 * min)
        assertEquals("a mesma data, agora confirmada, vai", listOf(130.0), gateway.sgv)
    }

    @Test fun `a leitura recuperada depois do ultimo envio tambem vai, uma vez`() {
        add(120.0, 10); run()
        add(95.0, 300, gotAt = now + 5 * min)
        run(now + 10 * min)
        assertEquals(listOf(95.0), gateway.sgv)
        run(now + 40 * min)
        assertEquals(emptyList<Double>(), gateway.sgv)
    }

    @Test fun `marcador adiantado pelo relogio nao segura as leituras`() {
        runBlocking { store.prefs.saveHcGlucoseWrittenUntil(now + 3 * day) }
        add(120.0, 10); run()
        assertEquals(listOf(120.0), gateway.sgv)
        assertEquals(now - 10 * min, runBlocking { store.prefs.hcGlucoseWrittenUntil.first() })
    }

    @Test fun `falha na glicemia nao impede as refeicoes e e tentada de novo`() {
        add(120.0, 10)
        runBlocking { store.db.eventLogDao().insert(EventLogEntity(occurredAt = now - 20 * min, type = "meal", value = 45.0, uuid = "m1")) }
        gateway.onInsert = { if (it.first() is BloodGlucoseRecord) error("cota") }
        assertEquals("cota", run().error)
        assertEquals(listOf(45.0), gateway.meals)
        gateway.onInsert = {}
        assertEquals("", run(now + 5 * min).error)
        assertEquals(listOf(120.0), gateway.sgv)
    }

    @Test fun `leitura que falhou nao avanca o marcador, e cancelar nao vira erro`() {
        runBlocking { store.prefs.saveHealthConnectToggles(HealthConnectToggles(readSleep = true, readNutrition = true)) }
        gateway.toRead[NutritionRecord::class] = listOf(NutritionRecord(startTime = Instant.ofEpochMilli(now - 60 * min), startZoneOffset = null,
            endTime = Instant.ofEpochMilli(now - 59 * min), endZoneOffset = null, metadata = Metadata.manualEntry()))
        gateway.onRead = { if (it == SleepSessionRecord::class) error("sem sono") }
        assertEquals("sem sono", run().error)
        assertEquals("o outro tipo entrou", 1, runBlocking { store.db.healthRecordDao().getBetween("nutrition", 0, now).size })
        assertEquals(0L, runBlocking { store.prefs.hcLastReadMs.first() })
        gateway.onRead = { throw CancellationException("parou") }
        assertThrows(CancellationException::class.java) { run() }
        assertEquals("sem sono", runBlocking { store.prefs.hcLastError.first() })
        gateway.onRead = {}
        assertEquals("", run().error)
        assertEquals(now, runBlocking { store.prefs.hcLastReadMs.first() })
    }

    @Test fun `o que veio de outros apps sai junto com as glicemias da epoca`() {
        fun other(id: String, daysAgo: Long) = HealthRecordEntity(hcId = id, kind = "sleep", startMs = now - daysAgo * day, endMs = now - daysAgo * day)
        fun left() = runBlocking { store.db.healthRecordDao().getBetween("sleep", 0, now).map { it.hcId } }
        runBlocking { store.db.healthRecordDao().upsertAll(listOf(other("velho", 400), other("medio", 150), other("novo", 20))) }
        add(120.0, 300 * 24 * 60)
        run()
        assertEquals("a glicemia de 300 dias ainda está aqui", listOf("medio", "novo"), left())
        runBlocking { store.db.glucoseDao().deleteReadings("", listOf(now - 300 * day)) }
        run()
        assertEquals(listOf("novo"), left())
    }
}
