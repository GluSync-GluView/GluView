package com.gluview.app.therapy

import android.app.Application
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import com.gluview.app.ui.screen.therapy.BolusContent
import com.gluview.app.ui.theme.GluViewTheme
import com.gluview.app.util.AppLogger
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.wear.WearDaySync
import com.gluview.therapy.Schedule
import com.gluview.therapy.TherapyProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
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
        therapy = TherapyRepository(preferences, diary, glucose, warmup)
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
    private val aviso get() = context.getString(R.string.bolus_w_warmup)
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
        count(context.getString(R.string.bolus_w_unproven), 1)
        count(sugestao(fmt(0.0)), 1)

        preferences.saveLocalBroadcastEnabled(true)
        preferences.saveLocalBroadcastPackages(setOf("info.nightscout.androidaps"))
        val sentTo = mutableListOf<String?>()
        val counting = object : ContextWrapper(context) { override fun sendBroadcast(intent: Intent) { sentTo += intent.`package` } }
        val broadcaster = XdripBroadcaster(counting, preferences, AppLogger(context, db.appLogDao()))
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
        val aaps = AapsIntegration(preferences, db.eventLogDao(), XdripBroadcaster(context, preferences, AppLogger(context, db.appLogDao())),
            glucose, AppLogger(context, db.appLogDao()))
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

    @Test fun `insulina anotada a mao nao trava a calculadora`() {
        sensorAt(2, 220.0)
        event(DiaryType.INSULIN, 3.0, agoMin = 90, subtype = "rapid")
        assertFalse(runBlocking { therapy.snapshot(now) }.aapsInsulin)
    }

    @Test fun `confirmacao aberta fecha quando a dose muda e quando o app sai da tela`() {
        val base = TherapySnapshot(now, 600, emptyList(), emptyList(), com.gluview.therapy.CurrentGlucose(220.0, 1), null, null, null, false, false)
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
