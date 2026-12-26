package com.gluview.app.service

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.gluview.app.alert.AlertManager
import com.gluview.app.alert.AlertWakeUp
import com.gluview.app.alert.WakeUpSlot
import com.gluview.app.alert.AlertType
import com.gluview.app.alert.AlertWearables
import com.gluview.app.alert.SignalLossReader
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.AppDatabase
import com.gluview.app.data.remote.GluSyncApi
import com.gluview.app.data.remote.IftttWebhookClient
import com.gluview.app.data.remote.dto.AlertThresholdsDto
import com.gluview.app.data.remote.dto.GlucoseEntryDto
import com.gluview.app.data.remote.dto.NovaMedicaoDto
import com.gluview.app.data.repository.CaregiverRepository
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.therapy.CalibrationManager
import com.gluview.app.util.AppLogger
import com.gluview.app.util.ServiceMonitor
import com.gluview.wearables.core.WearableAlertKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.Executor
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn

/**
 * Modo seguidor de ponta a ponta, com alertas, preferências e notificações reais; só o GluSync e o
 * relógio são simulados. O que não pode acontecer: a glicemia de uma pessoa aparecer como a de outra, e a
 * internet cair sem ninguém avisar.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "pt-rBR")
class FollowedPatientMonitorTest {
    @get:Rule val tmp = TemporaryFolder()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val scheduler = TestCoroutineScheduler()
    private val dispatcher = StandardTestDispatcher(scheduler)
    private val prefsScope = CoroutineScope(dispatcher + SupervisorJob())
    private val start = System.currentTimeMillis()
    private val now get() = start + scheduler.currentTime + asleepMs
    /** Tempo que passou com o celular dormindo: o relógio anda e as esperas não. */
    private var asleepMs = 0L
    private val min = 60_000L

    /** O que cada paciente tem no GluSync; [respondAfterMs] simula a resposta lenta de um deles. */
    private class Cloud {
        var online = true
        val current = mutableMapOf<String, GlucoseEntryDto>()
        val history = mutableMapOf<String, List<GlucoseEntryDto>>()
        val limits = mutableMapOf<String, AlertThresholdsDto>()
        val respondAfterMs = mutableMapOf<String, Long>()
    }
    private val cloud = Cloud()

    private class Live : PatientLiveFeed {
        val connections = mutableListOf<String>()
        var open: Pair<String, suspend (NovaMedicaoDto) -> Unit>? = null
        var fails = false
        override suspend fun listen(patientId: String, onConnected: () -> Unit, onReading: suspend (NovaMedicaoDto) -> Unit): Boolean {
            connections += patientId
            if (fails) return false
            onConnected()
            open = patientId to onReading
            try { awaitCancellation() } finally { if (open?.first == patientId) open = null }
        }
    }
    private val live = Live()

    private object NoWearables : AlertWearables {
        override val snoozeRequests = MutableSharedFlow<Int>()
        override fun alert(kind: WearableAlertKind, title: String, body: String, alsoAs: WearableAlertKind?) {}
        override fun silenceUntil(untilMs: Long) {}
        override fun clearSilence() {}
    }

    private lateinit var db: AppDatabase
    private lateinit var prefs: AppPreferences

    private object NoWakeUp : AlertWakeUp {
        override fun at(atMs: Long, slot: WakeUpSlot) {}
        override fun cancel(slot: WakeUpSlot) {}
    }

    /** Tudo que morre quando o Android encerra o app. */
    private inner class App {
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val shown = mutableListOf<GlucoseReading?>()
        val repo = GlucoseRepository(api, db.glucoseDao(), prefs, db.eventLogDao(), CalibrationManager(prefs, db.glucoseDao(), db.sensorHistoryDao()))
        val alerts = AlertManager(NotificationHelper(context).also { it.createChannels() }, prefs, repo, db.alertLogDao(),
            IftttWebhookClient(context, prefs), NoWearables, AppLogger(context, db.appLogDao()),
            SignalLossReader(context, prefs, SibionicsStatusHolder()), NoWakeUp, context, scope) { now }
        val monitor = FollowedPatientMonitor(prefs, repo, CaregiverRepository(api), live, alerts, ServiceMonitor()) { now }
        /** O que o serviço faz ao subir e a cada vez que o vigia o chama de novo. */
        fun onStartCommand() { monitor.start(scope) { shown += it }; scheduler.runCurrent() }
        val current get() = repo.currentReading.value
        fun die() { scope.cancel(); live.open = null }
        /** A conferência que o serviço faz a cada minuto. */
        fun minutes(n: Int, watchdogEvery: Int = 15) = repeat(n) { i ->
            scheduler.advanceTimeBy(min); scheduler.runCurrent()
            if (i % watchdogEvery == watchdogEvery - 1) onStartCommand()
            alerts.evaluateStaleness(current ?: this@FollowedPatientMonitorTest.run { repo.getLatestOnce() }, warmingUp = false); scheduler.runCurrent()
        }
    }

    private val api = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(GluSyncApi::class.java)) { _, method, args ->
        val answer: suspend () -> Any = {
            val patient = args[0] as String
            cloud.respondAfterMs[patient]?.let { delay(it) }
            if (!cloud.online) throw IOException("sem internet")
            when (method.name) {
                "followedPatientCurrent" -> cloud.current[patient] ?: throw IOException("404")
                "followedPatientRange" -> cloud.history[patient].orEmpty()
                "patientThresholds" -> cloud.limits[patient] ?: AlertThresholdsDto(55f, 70f, 180f, 250f)
                else -> error("chamada inesperada: ${method.name}")
            }
        }
        @Suppress("UNCHECKED_CAST")
        answer.startCoroutineUninterceptedOrReturn(args.last() as Continuation<Any>)
    } as GluSyncApi

    @Before fun setUp() {
        val direct = Executor { it.run() }
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries()
            .setQueryExecutor(direct).setTransactionExecutor(direct).build()
        prefs = AppPreferences(PreferenceDataStoreFactory.create(scope = prefsScope) { File(tmp.root, "teste.preferences_pb") }, context)
        run { prefs.saveMyRoles(listOf("follower")) }
    }

    @After fun tearDown() { prefsScope.cancel(); db.close() }

    private fun <T> run(block: suspend () -> T): T {
        val job = prefsScope.async { block() }
        scheduler.runCurrent()
        return job.getCompleted()
    }
    private fun follow(id: String, name: String) = run { prefs.saveActiveFollowedPatient(id, name) }
    private fun entry(sgv: Double, atMs: Long = now, direction: String = "Flat") = GlucoseEntryDto(atMs, sgv, direction, null)
    private fun push(sgv: Double, atMs: Long = now, direction: String = "Flat") {
        val listener = checkNotNull(live.open) { "sem tempo real" }.second
        prefsScope.async { listener(NovaMedicaoDto(sgv, direction, date = atMs)) }
        scheduler.runCurrent()
    }
    private val posted get() = shadowOf(context.getSystemService(NotificationManager::class.java))
    private val alarmTitles get() = posted.allNotifications.map { it.extras.getCharSequence(Notification.EXTRA_TITLE).toString() }
    private fun App.who() = current?.let { "${it.patientName} ${it.sgvMgDl.toInt()}" }

    // ── Resposta ou gravação com defeito ─────────────────────────────────────

    @Test fun `resposta sem direcao vale como leitura sem seta`() {
        // O Gson deixa passar null apesar do tipo.
        val noDirection = com.google.gson.Gson().fromJson("""{"date":$now,"sgv":50.0}""", GlucoseEntryDto::class.java)
        follow("p1", "Ana"); cloud.current["p1"] = noDirection; cloud.history["p1"] = listOf(noDirection)
        val app = App().apply { onStartCommand() }
        assertEquals("Ana 50" to "", app.who() to app.current?.arrow)
        assertEquals(listOf("Ana · Hipoglicemia urgente"), alarmTitles.map { it.trim() }.distinct())
        scheduler.advanceTimeBy(min); cloud.current["p1"] = entry(120.0); scheduler.advanceTimeBy(min); scheduler.runCurrent()
        assertEquals("o acompanhamento continua", "Ana 120", app.who())
    }

    // ── De quem é a glicemia (item 11) ───────────────────────────────────────

    @Test fun `a leitura chega com o id e o nome de quem e`() {
        follow("p1", "Ana"); cloud.current["p1"] = entry(120.0)
        val app = App().apply { onStartCommand() }
        assertEquals("p1" to "Ana 120", app.current?.patientId to app.who())
        scheduler.advanceTimeBy(30_000); push(126.0, direction = "FortyFiveUp")
        assertEquals("Ana 126", app.who())
        assertEquals("↗", app.current?.arrow)
        assertEquals("variação contra a leitura anterior dela", 6, app.current?.delta)
        assertEquals(listOf(null, "Ana", "Ana"), app.shown.map { it?.patientName })
    }

    @Test fun `com o celular dormindo, o despertador consulta a nuvem e a baixa toca`() {
        follow("p1", "Ana"); cloud.current["p1"] = entry(120.0)
        val app = App().apply { onStartCommand() }
        asleepMs += 9 * min
        cloud.current["p1"] = entry(50.0)
        assertEquals("Ana 120", app.who())
        run { app.monitor.checkNow() }
        assertEquals("Ana 50", app.who())
        assertEquals(listOf("Ana · Hipoglicemia urgente"), alarmTitles.map { it.trim() }.distinct())
        // Consulta em dia: a conferência de cada minuto não consulta de novo.
        cloud.current["p1"] = entry(60.0)
        run { app.monitor.checkNow() }
        assertEquals("Ana 50", app.who())
    }

    @Test fun `trocar de paciente tira o anterior na hora e nunca mistura`() {
        follow("p1", "Ana"); cloud.current["p1"] = entry(50.0); cloud.current["p2"] = entry(130.0)
        val app = App().apply { onStartCommand() }
        assertEquals(listOf("Ana · Hipoglicemia urgente"), alarmTitles.map { it.trim() }.distinct())
        // A resposta do Beto demora: enquanto isso não sobra nada da Ana.
        cloud.respondAfterMs["p2"] = 5_000
        follow("p2", "Beto")
        assertNull(app.current); assertNull(app.shown.last())
        assertEquals("o alarme da Ana sai da tela", emptyList<String>(), alarmTitles)
        scheduler.advanceTimeBy(20_000); scheduler.runCurrent()
        assertEquals("Beto 130", app.who())
        assertEquals("primeira leitura dele: sem variação contra a da Ana", 0, app.current?.delta)
        assertEquals(listOf("p1", "p2"), live.connections)
    }

    @Test fun `resposta atrasada do paciente anterior e descartada`() {
        follow("p1", "Ana"); cloud.current["p1"] = entry(50.0); cloud.current["p2"] = entry(130.0)
        cloud.respondAfterMs["p1"] = 10_000
        val app = App().apply { onStartCommand() }
        scheduler.advanceTimeBy(9_000)
        follow("p2", "Beto")
        scheduler.advanceTimeBy(60_000); scheduler.runCurrent()
        assertEquals("Beto 130", app.who())
        assertFalse("a Ana nunca apareceu", app.shown.any { it?.patientId == "p1" })
        assertEquals("e o alarme dela não toca com o Beto na tela", emptyList<String>(), alarmTitles)
    }

    @Test fun `cada paciente tem o proprio historico no grafico`() {
        follow("p1", "Ana"); cloud.current["p1"] = entry(120.0); cloud.current["p2"] = entry(200.0)
        cloud.history["p1"] = listOf(entry(100.0, now - 20 * min), entry(110.0, now - 10 * min))
        cloud.history["p2"] = listOf(entry(210.0, now - 10 * min))
        val app = App().apply { onStartCommand() }
        fun graph() = run { app.repo.getRecentReadingsForNotification(now - 60 * min) }.map { it.sgvMgDl.toInt() }
        assertEquals(listOf(100, 110, 120), graph())
        follow("p2", "Beto"); scheduler.runCurrent()
        assertEquals(listOf(210, 200), graph())
        follow("p1", "Ana"); scheduler.runCurrent()
        assertEquals("voltar para a Ana traz o que já era dela", listOf(100, 110, 120), graph())
    }

    @Test fun `limites sao os do paciente`() {
        follow("p1", "Ana"); cloud.limits["p1"] = AlertThresholdsDto(60f, 90f, 160f, 220f); cloud.current["p1"] = entry(85.0)
        val app = App().apply { onStartCommand() }
        assertEquals(GlucoseZone.LOW, app.current?.zone)
    }

    @Test fun `parar de acompanhar limpa a tela`() {
        follow("p1", "Ana"); cloud.current["p1"] = entry(120.0)
        val app = App().apply { onStartCommand() }
        run { prefs.clearActiveFollowedPatient() }
        assertNull(app.current); assertNull(app.shown.last())
        assertNull(run { app.repo.getLatestOnce() })
    }

    @Test fun `ajuste salvo e vigia do servico nao reconectam nem apagam nada`() {
        follow("p1", "Ana"); cloud.current["p1"] = entry(120.0)
        val app = App().apply { onStartCommand() }
        val before = app.shown.size
        run { prefs.saveSensorWarn(true, 25, 10) }
        repeat(4) { app.onStartCommand() }
        assertEquals(before, app.shown.size)
        assertEquals("Ana 120", app.who())
        assertEquals("uma conexão só", listOf("p1"), live.connections)
    }

    // ── Sem internet (item 2) ────────────────────────────────────────────────

    @Test fun `sem internet o alerta de sem sinal toca mesmo com o vigia reiniciando o servico`() {
        follow("p1", "Ana"); cloud.current["p1"] = entry(120.0)
        val app = App().apply { onStartCommand() }
        cloud.online = false
        app.minutes(40)
        assertTrue("sem aviso: $alarmTitles", alarmTitles.any { it.startsWith("Ana · ") && it.contains("inal") })
        assertEquals("a última leitura continua conhecida", "Ana 120", app.who())
    }

    @Test fun `celular reiniciado sem internet tambem avisa`() {
        follow("p1", "Ana"); cloud.current["p1"] = entry(120.0)
        App().apply { onStartCommand() }.die()
        cloud.online = false; live.fails = true
        val app = App().apply { onStartCommand() }
        assertEquals("Ana 120", app.who())
        assertEquals("nada ainda", emptyList<String>(), alarmTitles)
        app.minutes(40)
        assertTrue("sem aviso: $alarmTitles", alarmTitles.any { it.startsWith("Ana · ") && it.contains("inal") })
    }

    @Test fun `reiniciado durante uma baixa avisa a baixa de novo`() {
        follow("p1", "Ana"); cloud.current["p1"] = entry(50.0)
        App().apply { onStartCommand() }.die()
        context.getSystemService(NotificationManager::class.java).cancelAll()
        cloud.online = false; live.fails = true
        App().apply { onStartCommand() }
        assertTrue("$alarmTitles", alarmTitles.any { it.startsWith("Ana · Hipoglicemia") })
    }

    @Test fun `quem desligou os alertas nao ouve nada`() {
        run { GlucoseZone.entries.forEach { z -> AlertType.entries.forEach { prefs.setAlertEnabled(z, it, false) } } }
        follow("p1", "Ana"); cloud.current["p1"] = entry(50.0)
        val app = App().apply { onStartCommand() }
        cloud.online = false
        app.minutes(40)
        assertEquals(emptyList<String>(), alarmTitles)
    }

    @Test fun `a internet volta e a leitura nova entra`() {
        follow("p1", "Ana"); cloud.current["p1"] = entry(120.0)
        val app = App().apply { onStartCommand() }
        cloud.online = false; app.minutes(40)
        cloud.online = true; cloud.current["p1"] = entry(140.0)
        cloud.history["p1"] = listOf(entry(135.0, now - 5 * min))
        app.minutes(2)
        assertEquals("Ana 140", app.who())
        assertTrue("o buraco do gráfico é preenchido", run { app.repo.getRecentReadingsForNotification(now - 60 * min) }.any { it.sgvMgDl == 135.0 })
    }

    @Test fun `tempo real caido volta sozinho sem insistir demais`() {
        live.fails = true
        follow("p1", "Ana"); cloud.current["p1"] = entry(120.0)
        val app = App().apply { onStartCommand() }
        app.minutes(60)
        assertTrue("tentativas: ${live.connections.size}", live.connections.size in 8..20)
        live.fails = false
        app.minutes(5)
        assertNotNull(live.open)
    }

    // ── Ordem das leituras ───────────────────────────────────────────────────

    @Test fun `leitura repetida ou mais velha e ignorada`() {
        follow("p1", "Ana"); cloud.current["p1"] = entry(120.0)
        val app = App().apply { onStartCommand() }
        val n = app.shown.size
        push(60.0, now - 5 * min); push(120.0, app.current!!.epochMs)
        assertEquals("Ana 120", app.who()); assertEquals(n, app.shown.size)
    }

    @Test fun `leitura datada no futuro nao cala as seguintes`() {
        val newer = FollowedPatientMonitor.Companion::isNewer
        val h = 60 * min
        assertFalse("não entra por cima de uma boa", newer(now + 119 * h, now - 5 * min, now))
        assertTrue("e perde o lugar para a primeira boa", newer(now, now + 119 * h, now))
        assertTrue("celular atrasado: ordem normal", newer(now + 3 * h + min, now + 3 * h, now))
        assertFalse(newer(now + 3 * h, now + 3 * h, now))
        assertTrue(newer(now, now - 1, now)); assertFalse(newer(now, now, now))
    }
}
