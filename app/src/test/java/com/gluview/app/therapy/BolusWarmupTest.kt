package com.gluview.app.therapy

import android.app.Application
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.gluview.app.R
import com.gluview.app.data.aaps.AapsIntegration
import com.gluview.app.data.broadcast.XdripBroadcaster
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.diary.DiaryRepository
import com.gluview.app.data.diary.DiaryType
import com.gluview.app.data.diary.DiarySyncScheduler
import com.gluview.app.data.health.HealthConnectGateway
import com.gluview.app.data.health.HealthConnectScheduler
import com.gluview.app.data.health.HealthConnectSync
import com.gluview.app.data.local.AppDatabase
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.data.local.entity.SensorHistoryEntity
import com.gluview.app.data.medlevensohn.CurrentGlucose
import com.gluview.app.data.remote.GluSyncApi
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.sensor.SensorWarmupState
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.domain.model.ReadingQuality
import com.gluview.app.domain.model.SensorRangeMark
import com.gluview.app.ui.screen.therapy.BolusContent
import com.gluview.app.ui.theme.GluViewTheme
import com.gluview.app.util.AppLogger
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.wear.WearDaySync
import com.gluview.therapy.GlucoseBlock
import com.gluview.therapy.Schedule
import com.gluview.therapy.TherapyProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.Proxy

private class TestLifecycleOwner(initial: Lifecycle.State) : LifecycleOwner {
    private val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = initial }
    override val lifecycle: Lifecycle get() = registry
    fun handleLifecycleEvent(e: Lifecycle.Event) = registry.handleLifecycleEvent(e)
}

/**
 * Sensor em aquecimento na calculadora de bolus, do estado do sensor até a tela: a proteção existia
 * na conta (:therapy-core), mas a tela nunca a ligava. Banco Room e preferências de verdade.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "pt-rBR")
class BolusWarmupTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val now = System.currentTimeMillis()
    private val min = 60_000L
    private val status = SibionicsStatusHolder()
    private lateinit var db: AppDatabase
    private lateinit var preferences: AppPreferences
    private lateinit var glucose: GlucoseRepository
    private lateinit var warmup: SensorWarmupState
    private lateinit var therapy: TherapyRepository
    private lateinit var gate: DoseGate

    // (220 − 120) / 50 = 2 U de correção fora do aquecimento.
    private val profile = TherapyProfile(isf = Schedule.single(50.0), ic = Schedule.single(10.0),
        targetLow = Schedule.single(100.0), targetHigh = Schedule.single(120.0), penStep = 0.5, maxBolus = 10.0)

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        preferences = AppPreferences(
            PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "teste.preferences_pb") }, context)
        // A calculadora só lê o que está no aparelho: qualquer chamada à nuvem aqui é erro.
        val api = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(GluSyncApi::class.java)) { _, m, _ ->
            error("chamada à nuvem: ${m.name}")
        } as GluSyncApi
        glucose = GlucoseRepository(api, db.glucoseDao(), preferences, db.eventLogDao(),
            CalibrationManager(preferences, db.glucoseDao(), db.sensorHistoryDao()))
        val diary = DiaryRepository(db.eventLogDao(), db.diaryCatalogDao(), db.fingerstickLogDao(), glucose, preferences,
            DiarySyncScheduler(context), HealthConnectScheduler(context),
            HealthConnectSync(context, HealthConnectGateway(context), preferences, glucose, db.eventLogDao(),
                db.healthRecordDao(), AppLogger(context, db.appLogDao())),
            WearDaySync(context), { error("AndroidAPS não entra aqui") })
        warmup = SensorWarmupState(preferences, status, db.sensorHistoryDao())
        gate = DoseGate(preferences, warmup)
        therapy = TherapyRepository(preferences, diary, glucose, gate)
        runBlocking { preferences.saveTherapyProfile(profile) }
    }

    @After fun tearDown() { db.close(); scope.cancel() }

    /** Uma leitura de 1 min atrás gravada pelo caminho comum dos sensores, no minuto [sensorMinute] do sensor. */
    private fun reading(source: DataSourceType, sensorMinute: Int, mgDl: Double, sensor: String? = null) = runBlocking {
        preferences.saveDataSource(source.id)
        glucose.storeExternalReading(now - min, mgDl, "→", 0, makeCurrent = false, sensorAgeMin = sensorMinute, sensorMac = sensor)
        status.onReading(sensorMinute, now - sensorMinute * min, now - min)
    }

    private fun show(snap: TherapySnapshot) = compose.setContent {
        GluViewTheme { BolusContent(false, true, true, profile, snap, GlucoseUnit.MG_DL, false, {}, {}, {}, { _, _ -> }, {}, {}) }
    }

    private fun count(text: String, n: Int) { compose.onAllNodesWithText(text).assertCountEquals(n) }
    private fun reason(id: Int) = context.getString(R.string.bolus_w_blocked, context.getString(id))
    private val aviso get() = reason(R.string.dose_block_warmup)
    private val TherapySnapshot.sensorWarmup get() = GlucoseBlock.SENSOR_WARMUP in blocks
    private val TherapySnapshot.sensorUnproven get() = GlucoseBlock.SENSOR_UNPROVEN in blocks
    private fun sugestao(units: String) = context.getString(R.string.bolus_suggested, units)
    private fun fmt(v: Double) = String.format(java.util.Locale.getDefault(), "%.1f", v)

    @Test fun `aquecendo a correcao sai da conta e o aviso aparece na tela`() {
        reading(DataSourceType.SIBIONICS_CHINES, sensorMinute = 20, mgDl = 220.0)
        val snap = runBlocking { therapy.snapshot(now) }
        assertEquals(220.0, snap.glucose!!.mgDl, 0.0) // a leitura do aquecimento chega à calculadora
        assertTrue(snap.sensorWarmup)
        show(snap)
        count(aviso, 1)
        count(sugestao(fmt(0.0)), 1)
    }

    @Test fun `depois do aquecimento nada muda`() {
        reading(DataSourceType.SIBIONICS_CHINES, sensorMinute = 60, mgDl = 220.0)
        val snap = runBlocking { therapy.snapshot(now) }
        assertFalse(snap.sensorWarmup)
        show(snap)
        count(aviso, 0)
        count(sugestao(fmt(2.0)), 1)
    }

    @Test fun `glicemia do GS1 Eco, em teste, nao entra na correcao nem vai para o AndroidAPS`() = runBlocking {
        val eco = "2FNN4KKV1DG74N" // código de um sensor do Eco
        reading(DataSourceType.SIBIONICS_GS1_ECO, sensorMinute = 600, mgDl = 220.0, sensor = eco)
        val snap = therapy.snapshot(now)
        assertTrue(snap.sensorUnproven); assertFalse(snap.sensorWarmup)
        show(snap)
        count(reason(R.string.dose_block_unproven), 1)
        count(sugestao(fmt(0.0)), 1)

        preferences.saveLocalBroadcastEnabled(true)
        preferences.saveLocalBroadcastPackages(setOf("info.nightscout.androidaps"))
        val sentTo = mutableListOf<String?>()
        val counting = object : ContextWrapper(context) { override fun sendBroadcast(intent: Intent) { sentTo += intent.`package` } }
        val broadcaster = XdripBroadcaster(counting, preferences, gate, AppLogger(context, db.appLogDao()))
        suspend fun sent(source: DataSourceType, reading: GlucoseReading): Int {
            preferences.saveDataSource(source.id)
            broadcaster.onNewReading(reading, 0, source.id)
            return sentTo.count { it == "info.nightscout.androidaps" }
        }
        val fromEco = glucose.storeExternalReading(now - min, 220.0, "→", 0, makeCurrent = false, sensorMac = eco)
        val fromGs1 = GlucoseReading(220.0, "Flat", "→", "", GlucoseZone.HIGH, 0, isStale = false, epochMs = now)
        assertTrue(fromEco.unproven)
        assertEquals("GS1 Eco", 0, sent(DataSourceType.SIBIONICS_GS1_ECO, fromEco))
        assertEquals("a última do Eco, já com outro sensor escolhido", 0, sent(DataSourceType.SIBIONICS_CHINES, fromEco))
        assertTrue("a calculadora também segue desconfiando dela", therapy.snapshot(now).sensorUnproven)
        assertEquals("os outros continuam indo", 1, sent(DataSourceType.SIBIONICS_CHINES, fromGs1))
        assertTrue(broadcaster.lastSentAtMs > 0)
        sent(DataSourceType.SIBIONICS_GS1_ECO, fromEco)
        assertEquals("nada recebido do GluView: a aba do AndroidAPS não diz que está em dia", 0L, broadcaster.lastSentAtMs)
        assertEquals("os dois Sibionics em teste e os leitores do Libre ficam de fora",
            listOf(DataSourceType.SIBIONICS_NACIONAL, DataSourceType.SIBIONICS_GS1_ECO),
            DataSourceType.entries.filter { !it.isTrustedForDosing && !it.isLibreBridge })
    }

    @Test fun `depois do Eco, a leitura de outro sensor volta a valer e nao herda a tendencia`() = runBlocking {
        preferences.saveDataSource(DataSourceType.SIBIONICS_CHINES.id)
        glucose.storeExternalReading(now - 6 * min, 100.0, "→", 0, makeCurrent = false, sensorMac = "2FNN4KKV1DG74N")
        glucose.storeExternalReading(now - min, 220.0, "→", 0, makeCurrent = false, sensorMac = "AA:BB:CC:DD:EE:FF")
        val snap = therapy.snapshot(now)
        assertFalse(snap.sensorUnproven)
        assertEquals(null, snap.delta5)
        // Vinda do GluSync, de outro celular com o Eco: chega marcada pelo nome de quem enviou.
        glucose.storeExternalReading(now, 220.0, "→", 0, makeCurrent = false, sensorMac = "GluView-Eco")
        assertTrue(therapy.snapshot(now).sensorUnproven)
    }

    @Test fun `trocar para o Eco logo depois de uma baixa nao libera insulina`() {
        val eco = "2FNN4KKV1DG74N"
        runBlocking {
            glucose.storeExternalReading(now - 20 * min, 60.0, "→", 0, makeCurrent = false, sensorMac = "AA:BB:CC:DD:EE:FF")
            preferences.saveDataSource(DataSourceType.SIBIONICS_GS1_ECO.id)
            glucose.storeExternalReading(now - min, 130.0, "→", 0, makeCurrent = false, sensorMac = eco, sensorAgeMin = 600)
        }
        val snap = runBlocking { therapy.snapshot(now) }
        assertEquals(130.0, snap.glucose!!.mgDl, 0.0)
        show(snap)
        compose.onNodeWithText(context.getString(R.string.bolus_carbs)).performTextInput("60")
        count(context.getString(R.string.bolus_w_low), 1)
        count(sugestao(fmt(0.0)), 1)
    }

    @Test fun `com o Eco, o sensor de antes nao esconde a ponta de dedo baixa`() {
        runBlocking {
            glucose.storeExternalReading(now - 8 * min, 110.0, "→", 0, makeCurrent = false, sensorMac = "AA:BB:CC:DD:EE:FF")
            preferences.saveDataSource(DataSourceType.SIBIONICS_GS1_ECO.id)
            glucose.storeExternalReading(now - 2 * min, 95.0, "→", 0, makeCurrent = false, sensorMac = "2FNN4KKV1DG74N", sensorAgeMin = 600)
        }
        event(DiaryType.FINGERSTICK, 55.0, agoMin = 10)
        val snap = runBlocking { therapy.snapshot(now) }
        assertEquals(55.0, snap.fingerstick!!.mgDl, 0.0); assertEquals(110.0, snap.trustedSensor!!.mgDl, 0.0)
        show(snap)
        compose.onNodeWithText(context.getString(R.string.bolus_carbs)).performTextInput("45")
        count(context.getString(R.string.bolus_w_low), 1)
        count(sugestao(fmt(0.0)), 1)
    }

    @Test fun `cada motivo aparece escrito na calculadora e tira a correcao`() {
        var blocks by mutableStateOf(emptySet<GlucoseBlock>())
        val base = TherapySnapshot(now, 600, emptyList(), emptyList(), com.gluview.therapy.CurrentGlucose(220.0, 1), 0.0, null, null, emptySet())
        compose.setContent {
            GluViewTheme { BolusContent(false, true, true, profile, base.copy(blocks = blocks), GlucoseUnit.MG_DL, false, {}, {}, {}, { _, _ -> }, {}, {}) }
        }
        count(sugestao(fmt(2.0)), 1)
        val texts = mapOf(GlucoseBlock.FUTURE to R.string.dose_block_future, GlucoseBlock.OLD to R.string.dose_block_old,
            GlucoseBlock.OUT_OF_RANGE to R.string.dose_block_range, GlucoseBlock.SENSOR_WARMUP to R.string.dose_block_warmup,
            GlucoseBlock.SENSOR_UNPROVEN to R.string.dose_block_unproven, GlucoseBlock.SOURCE_UNCONFIRMED to R.string.dose_block_origin,
            GlucoseBlock.CALIBRATION_PENDING to R.string.dose_block_calibration, GlucoseBlock.DISPLAY_ONLY to R.string.dose_block_display,
            GlucoseBlock.SENSOR_WARNING to R.string.dose_block_warning)
        assertEquals("todo motivo tem o seu texto", GlucoseBlock.entries.toSet(), texts.keys)
        assertEquals(texts.size, texts.values.map { context.getString(it) }.toSet().size)
        for ((block, text) in texts) {
            compose.runOnIdle { blocks = setOf(block) }
            count(reason(text), 1); count(sugestao(fmt(0.0)), 1)
            count(context.getString(R.string.prediction_unavailable), 1)
        }
    }

    /** Uma leitura de um sensor já aquecido, há [agoMin] minutos. */
    private fun normal(agoMin: Int, mgDl: Double, sensor: String = "AA:BB:CC:DD:EE:FF", quality: ReadingQuality = ReadingQuality.NORMAL,
                       mark: SensorRangeMark? = null, raw: Double? = null, sensorAge: Int = 5_000) = runBlocking {
        glucose.storeExternalReading(now - agoMin * min, mgDl, "→", 0, makeCurrent = false, sensorMac = sensor, sensorAgeMin = sensorAge,
            quality = quality, rangeMark = mark, uncalibratedMgDl = raw)
    }

    @Test fun `leitura que nao vale para dose diz por que, e nao e trocada pela anterior`() = runBlocking {
        preferences.saveDataSource(DataSourceType.DEXCOM_G7.id)
        normal(agoMin = 9, mgDl = 200.0)
        assertTrue(therapy.snapshot(now).blocks.isEmpty())
        val cases = listOf(ReadingQuality.DISPLAY_ONLY to GlucoseBlock.DISPLAY_ONLY, ReadingQuality.CALIBRATION_PENDING to GlucoseBlock.CALIBRATION_PENDING,
            ReadingQuality.ALGORITHM_WARNING to GlucoseBlock.SENSOR_WARNING, ReadingQuality.UNSETTLED to GlucoseBlock.SENSOR_WARMUP,
            ReadingQuality.UNCONFIRMED_SOURCE to GlucoseBlock.SOURCE_UNCONFIRMED)
        assertEquals(ReadingQuality.entries.filter { !it.validForDose }.toSet(), cases.map { it.first }.toSet())
        cases.forEachIndexed { i, (quality, block) ->
            normal(agoMin = 8 - i, mgDl = 210.0 + i, quality = quality)
            val snap = therapy.snapshot(now)
            assertEquals("$quality: mostra a mais nova", 210.0 + i, snap.glucose!!.mgDl, 0.0)
            assertEquals("$quality", setOf(block), snap.blocks)
            assertEquals("$quality não vira tendência", null, snap.delta5)
        }
        normal(agoMin = 1, mgDl = 401.0, mark = SensorRangeMark.HI)
        assertEquals(setOf(GlucoseBlock.OUT_OF_RANGE), therapy.snapshot(now).blocks)
        normal(agoMin = 0, mgDl = 205.0)
        assertTrue("a leitura boa volta a valer", therapy.snapshot(now).blocks.isEmpty())
    }

    @Test fun `leitura com data no futuro - a de agora vale, e sem ela a calculadora diz o motivo`() = runBlocking {
        preferences.saveDataSource(DataSourceType.DEXCOM_G7.id)
        normal(agoMin = -30, mgDl = 210.0)
        assertEquals(setOf(GlucoseBlock.FUTURE), therapy.snapshot(now).blocks); assertEquals(null, therapy.snapshot(now).glucose)
        normal(agoMin = 25, mgDl = 200.0)
        assertEquals(setOf(GlucoseBlock.FUTURE, GlucoseBlock.OLD), therapy.snapshot(now).blocks)
        normal(agoMin = 2, mgDl = 190.0)
        assertEquals(190.0, therapy.snapshot(now).glucose!!.mgDl, 0.0); assertTrue(therapy.snapshot(now).blocks.isEmpty())
    }

    @Test fun `broadcast do xDrip so vale para dose com o app de origem escolhido`() = runBlocking {
        preferences.saveDataSource(DataSourceType.XDRIP_BROADCAST_IN.id)
        normal(agoMin = 1, mgDl = 220.0, sensor = "xdrip:G7")
        assertEquals(setOf(GlucoseBlock.SOURCE_UNCONFIRMED), therapy.snapshot(now).blocks)
        preferences.saveXdripIn("com.eveningoutpost.dexdrip", "G7")
        assertTrue(therapy.snapshot(now).blocks.isEmpty())
    }

    /** TEL#6: 60 mg/dL no sensor antigo, troca, e o novo (aquecendo) marca 130 vinte minutos depois. */
    @Test fun `trocar de sensor logo depois de uma baixa nao libera insulina com o novo aquecendo`() {
        runBlocking { preferences.saveDataSource(DataSourceType.LIBRE3.id) }
        normal(agoMin = 25, mgDl = 60.0, sensor = "VELHO")
        normal(agoMin = 1, mgDl = 130.0, sensor = "NOVO", sensorAge = 20)
        status.onReading(20, now - 20 * min, now - min)
        val snap = runBlocking { therapy.snapshot(now) }
        assertEquals(60.0, snap.trustedSensor!!.mgDl, 0.0)
        show(snap)
        compose.onNodeWithText(context.getString(R.string.bolus_carbs)).performTextInput("60")
        count(aviso, 1); count(context.getString(R.string.bolus_w_low), 1); count(sugestao(fmt(0.0)), 1)
    }

    @Test fun `a calibracao nao esconde da calculadora a baixa que o sensor mediu`() {
        runBlocking { preferences.saveDataSource(DataSourceType.LIBRE3.id) }
        normal(agoMin = 1, mgDl = 84.0, raw = 66.0)
        val snap = runBlocking { therapy.snapshot(now) }
        assertEquals(66.0, snap.glucose!!.sensorMgDl!!, 0.0)
        show(snap)
        compose.onNodeWithText(context.getString(R.string.bolus_carbs)).performTextInput("60")
        count(context.getString(R.string.bolus_w_low_sensor), 1); count(sugestao(fmt(0.0)), 1)
    }

    @Test fun `aquecendo com glicemia baixa a tela segue sem sugerir insulina`() {
        reading(DataSourceType.LIBRE3, sensorMinute = 30, mgDl = 60.0)
        val snap = runBlocking { therapy.snapshot(now) }
        show(snap)
        count(aviso, 1)
        count(context.getString(R.string.bolus_w_low), 1)
        count(sugestao(fmt(0.0)), 1)
    }

    private fun event(type: DiaryType, value: Double, agoMin: Int, source: String = "manual", subtype: String = "") = runBlocking {
        db.eventLogDao().insert(EventLogEntity(occurredAt = now - agoMin * min, type = type.key, value = value, source = source,
            subtype = subtype, ownerEmail = preferences.userEmail.first()))
    }

    private fun sensorAt(agoMin: Int, mgDl: Double) = runBlocking {
        preferences.saveDataSource(DataSourceType.LIBRE3.id)
        glucose.storeExternalReading(now - agoMin * min, mgDl, "→", 0, makeCurrent = false, sensorAgeMin = 5_000)
    }

    @Test fun `baixa de 40 min atras sem leitura nova impede a insulina na tela`() {
        sensorAt(40, 60.0)
        val snap = runBlocking { therapy.snapshot(now) }
        assertEquals(40, snap.glucose!!.ageMin)
        show(snap)
        compose.onNodeWithText(context.getString(R.string.bolus_carbs)).performTextInput("60")
        count(context.getString(R.string.bolus_w_low), 1)
        count(sugestao(fmt(0.0)), 1)
    }

    @Test fun `ponta de dedo boa depois da baixa libera a refeicao`() {
        sensorAt(40, 60.0)
        event(DiaryType.FINGERSTICK, 115.0, agoMin = 3)
        val snap = runBlocking { therapy.snapshot(now) }
        assertEquals(3, snap.fingerstick!!.ageMin)
        show(snap)
        compose.onNodeWithText(context.getString(R.string.bolus_carbs)).performTextInput("60")
        count(context.getString(R.string.bolus_w_low), 0)
        count(sugestao(fmt(6.0)), 1)
    }

    @Test fun `insulina do AndroidAPS impede a sugestao mesmo com a integracao desligada`() {
        sensorAt(2, 220.0)
        event(DiaryType.INSULIN, 3.0, agoMin = 90, source = EventLogEntity.SOURCE_AAPS, subtype = "rapid")
        val snap = runBlocking { therapy.snapshot(now) }
        assertTrue(snap.aapsInsulin)
        show(snap)
        count(context.getString(R.string.bolus_aaps_recent_body), 1)
        compose.onAllNodesWithText(context.getString(R.string.bolus_record)).assertCountEquals(0)
    }

    /** Só micro-bolus (SMB): nada entra no diário, e mesmo assim a bomba aplicou insulina. */
    @Test fun `AndroidAPS que so mandou micro-bolus trava por 12 h depois de desligar a integracao`() = runBlocking<Unit> {
        val aaps = AapsIntegration(preferences, db.eventLogDao(), XdripBroadcaster(context, preferences, gate, AppLogger(context, db.appLogDao())),
            glucose, AppLogger(context, db.appLogDao()), { error("nada na fila do AndroidAPS") })
        val hour = 60 * min
        aaps.onTreatments("""[{"insulin":0.3,"isSMB":true,"type":"SMB","date":$now}]""", now)
        assertFalse("integração desligada: nada é ouvido", therapy.snapshot(now).aapsInsulin)
        aaps.setEnabled(false, now)
        assertFalse("desligar sem nunca ter ouvido o AndroidAPS não trava", therapy.snapshot(now).aapsInsulin)

        aaps.setEnabled(true, now)
        aaps.onTreatments("""[{"insulin":0.3,"isSMB":true,"type":"SMB","date":$now}]""", now)
        assertEquals(0, db.eventLogDao().getBetween(preferences.userEmail.first(), 0L, now + hour).size)
        aaps.setEnabled(false, now + 2 * hour)
        assertTrue(therapy.snapshot(now + 13 * hour).aapsInsulin) // conta de quando deixou de ouvir a bomba
        assertFalse(therapy.snapshot(now + 14 * hour).aapsInsulin)
    }

    @Test fun `insulina anotada com o relogio adiantado continua na conta`() {
        sensorAt(2, 220.0)
        event(DiaryType.INSULIN, 3.0, agoMin = -45, subtype = "rapid")
        event(DiaryType.MEAL, 40.0, agoMin = -45)
        val snap = runBlocking { therapy.snapshot(now) }
        assertEquals(3.0, snap.iob!!, 0.01)
        assertEquals("a refeição marcada para depois ainda não conta", 0.0, snap.cob!!, 0.0)
    }

    /** A calculadora com 220 mg/dL (sugere 2 U); devolve o que ela mandou gravar. */
    private fun recording(p: TherapyProfile = profile): MutableList<Pair<Double, Double>> {
        val recorded = mutableListOf<Pair<Double, Double>>()
        val snap = TherapySnapshot(now, 600, emptyList(), emptyList(), com.gluview.therapy.CurrentGlucose(220.0, 1), 0.0, null, null, emptySet())
        compose.setContent {
            GluViewTheme { BolusContent(false, true, true, p, snap, GlucoseUnit.MG_DL, false, {}, {}, {}, { c, u -> recorded += c to u }, {}, {}) }
        }
        return recorded
    }
    private fun carbs(text: String) = compose.onNodeWithText(context.getString(R.string.bolus_carbs)).performScrollTo().run { performTextClearance(); performTextInput(text) }
    private fun openRecord() = compose.onNode(hasText(context.getString(R.string.bolus_record)) and hasClickAction()).performScrollTo().performClick()
    private val applied get() = compose.onNode(hasSetTextAction() and hasText(context.getString(R.string.bolus_applied)))
    private val confirmButton get() = compose.onNodeWithText(context.getString(R.string.bolus_record_ok))

    @Test fun `grava a dose que a pessoa aplicou, nao a sugerida, e o toque duplo grava uma vez`() {
        val recorded = recording()
        carbs("30"); count(sugestao(fmt(5.0)), 1); openRecord()
        applied.assertTextContains("5"); applied.performTextClearance(); confirmButton.assertIsNotEnabled()
        applied.performTextInput("1,5,0"); confirmButton.assertIsNotEnabled()
        applied.performTextClearance(); applied.performTextInput("6,5")
        // As duas chamadas antes de a tela redesenhar, como num aparelho lento.
        val tap = confirmButton.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread { tap(); tap() }
        compose.waitForIdle()
        assertEquals(listOf(30.0 to 6.5), recorded.toList())
        count(context.getString(R.string.bolus_record_ok), 0)
    }

    @Test fun `dose acima do maximo do perfil pede para conferir`() {
        val recorded = recording(); openRecord()
        applied.performTextClearance(); applied.performTextInput("25") // esqueceu a vírgula de 2,5
        confirmButton.assertIsNotEnabled()
        count(context.getString(R.string.dose_above_limit_body, "25", "10"), 1)
        compose.onNodeWithText(context.getString(R.string.dose_above_limit_ok)).performClick()
        confirmButton.assertIsEnabled().performClick()
        assertEquals(listOf(0.0 to 25.0), recorded.toList())
    }

    @Test fun `carboidrato que nao e numero nao vira zero`() {
        recording()
        for (wrong in listOf("1,5,0", "1.000", "900")) {
            carbs(wrong)
            count(context.getString(R.string.bolus_carbs_wrong), 1); count(sugestao(fmt(2.0)), 0)
            compose.onAllNodes(hasText(context.getString(R.string.bolus_record)) and hasClickAction()).assertCountEquals(0)
        }
        carbs("12,5"); count(context.getString(R.string.bolus_carbs_wrong), 0); count(sugestao(fmt(3.0)), 1)
    }

    @Test fun `refeicao e insulina sao gravadas juntas mesmo se a tela fechar no meio`() = runBlocking {
        val job = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { therapy.record(profile, 45.0, 4.5, now) }
        job.cancelAndJoin()
        val rows = db.eventLogDao().getAll(preferences.userEmail.first())
        assertEquals(setOf("meal" to 45.0, "insulin" to 4.5), rows.map { it.type to it.value }.toSet())
        assertEquals(4.5, therapy.snapshot(now).iob!!, 0.05)
        therapy.record(profile, 0.0, 1.0, now)
        assertEquals("sem carboidrato não cria refeição vazia", 3, db.eventLogDao().getAll(preferences.userEmail.first()).size)
    }

    @Test fun `ponta de dedo impossivel nao diz que a baixa passou`() {
        sensorAt(20, 60.0)
        event(DiaryType.FINGERSTICK, 1710.0, agoMin = 2) // 95 digitado com a unidade em mmol/L
        assertEquals(null, runBlocking { therapy.snapshot(now) }.fingerstick)
        event(DiaryType.FINGERSTICK, 110.0, agoMin = 1)
        assertEquals(110.0, runBlocking { therapy.snapshot(now) }.fingerstick!!.mgDl, 0.0)
    }

    @Test fun `insulina anotada a mao nao trava a calculadora`() {
        sensorAt(2, 220.0)
        event(DiaryType.INSULIN, 3.0, agoMin = 90, subtype = "rapid")
        assertFalse(runBlocking { therapy.snapshot(now) }.aapsInsulin)
    }

    @Test fun `confirmacao aberta fecha quando a dose muda e quando o app sai da tela`() {
        val base = TherapySnapshot(now, 600, emptyList(), emptyList(), com.gluview.therapy.CurrentGlucose(220.0, 1), null, null, null, emptySet())
        var snap by mutableStateOf(base)
        val owner = TestLifecycleOwner(Lifecycle.State.RESUMED)
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                GluViewTheme { BolusContent(false, true, true, profile, snap, GlucoseUnit.MG_DL, false, {}, {}, {}, { _, _ -> }, {}, {}) }
            }
        }
        val record = context.getString(R.string.bolus_record); val ok = context.getString(R.string.bolus_record_ok)
        fun open() { compose.onNode(hasText(record) and hasClickAction()).performScrollTo().performClick(); count(ok, 1) }
        open()
        // Chegou leitura nova que não muda a dose: a pessoa segue confirmando o que leu.
        compose.runOnIdle { snap = base.copy(nowMs = now + 30_000) }; count(ok, 1)
        compose.runOnIdle { snap = base.copy(glucose = com.gluview.therapy.CurrentGlucose(150.0, 0)) }; count(ok, 0)
        open()
        compose.runOnIdle { owner.handleLifecycleEvent(Lifecycle.Event.ON_STOP) }; count(ok, 0)
    }

    @Test fun `medlevensohn aquecendo tambem fica sem correcao e a leitura continua gravada`() {
        // Pacote ao vivo do sensor com os bits "válida" e "aquecimento" ligados: 220 mg/dL no minuto 30.
        val packet = byteArrayOf(1, 0, 0, 0, 30, 0, 220.toByte(), 0x84.toByte(), 0, 0, 0, 0, 0, 0, 0)
        val live = CurrentGlucose.parse(packet)!!
        assertTrue(live.valid); assertTrue(live.warmup)
        reading(DataSourceType.MEDLEVENSOHN_SMART2, live.minFromStart, live.glucoseMgDl.toDouble())
        val snap = runBlocking { therapy.snapshot(now) }
        assertEquals(220.0, snap.glucose!!.mgDl, 0.0)
        assertTrue(snap.sensorWarmup)
        show(snap)
        count(aviso, 1)
        count(sugestao(fmt(0.0)), 1)
    }

    @Test fun `medlevensohn depois de uma hora corrige como antes`() {
        reading(DataSourceType.MEDLEVENSOHN_SMART2, sensorMinute = 60, mgDl = 220.0)
        val snap = runBlocking { therapy.snapshot(now) }
        assertFalse(snap.sensorWarmup)
        show(snap)
        count(aviso, 0)
        count(sugestao(fmt(2.0)), 1)
    }

    @Test fun `sensor que emudece na primeira hora nao fica aquecendo para sempre`() = runBlocking {
        val warmupSources = DataSourceType.entries.filter { it.hasWarmupWindow }
        assertTrue(DataSourceType.MEDLEVENSOHN_SMART2 in warmupSources)
        for (s in warmupSources) {
            preferences.saveDataSource(s.id)
            // Última leitura no minuto 59: vale enquanto ela ainda puder entrar na conta (15 min).
            status.resetForNewSensor(s.id); status.onReading(59, now - 59 * min, now)
            assertTrue(s.id, warmup.isWarmingUp(now + 15 * min + min - 1))
            assertFalse(s.id, warmup.isWarmingUp(now + 17 * min))
            // Só o relógio do sensor, sem nenhuma glicemia (SmartGuide): o mesmo limite.
            status.resetForNewSensor(s.id); status.onSensorClock(20, now - 20 * min)
            assertTrue(s.id, warmup.isWarmingUp(now + 40 * min))
            assertFalse(s.id, warmup.isWarmingUp(now + 56 * min))
        }
    }

    @Test fun `regra de aquecimento por fonte, idade, fim de sessao e pareamento`() = runBlocking {
        // Minuto 20: só as fontes com janela de aquecimento.
        status.onReading(20, now - 20 * min, now)
        for (s in DataSourceType.entries) {
            preferences.saveDataSource(s.id)
            assertEquals(s.id, s.hasWarmupWindow, warmup.isWarmingUp(now))
        }
        preferences.saveDataSource(DataSourceType.ACCU_CHEK_SMARTGUIDE.id)
        status.onReading(59, now - 59 * min, now); assertTrue(warmup.isWarmingUp(now))
        status.onReading(60, now - 60 * min, now); assertFalse(warmup.isWarmingUp(now))
        // Sessão encerrada dentro da 1ª hora não é aquecimento.
        status.onReading(20, now - 20 * min, now); status.onSensorLifetime(sessionEnded = true)
        assertFalse(warmup.isWarmingUp(now))
        // Sensor novo ainda mudo: vale a hora do pareamento.
        status.resetForNewSensor("NOVO")
        assertFalse(warmup.isWarmingUp(now))
        db.sensorHistoryDao().insert(SensorHistoryEntity(mac = "AA", serial = "NOVO", customerId = null,
            source = DataSourceType.ACCU_CHEK_SMARTGUIDE.id, startedAt = now - 10 * min))
        assertTrue(warmup.isWarmingUp(now)); assertFalse(warmup.isWarmingUp(now + 50 * min))
    }
}
