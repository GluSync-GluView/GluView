package com.gluview.app.ui.screen.caregiver

import android.app.Application
import com.gluview.app.data.remote.dto.AlertThresholdsDto
import com.gluview.app.data.remote.dto.GlucoseEntryDto
import com.gluview.app.data.remote.dto.NovaMedicaoDto
import com.gluview.app.data.repository.CaregiverRepository
import com.gluview.app.service.PatientLiveFeed
import com.gluview.app.testing.ReadingStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/** A tela de quem acompanha: só consulta com alguém olhando, e só o trecho novo. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FollowedPatientFeedTest {
    @get:Rule val tmp = TemporaryFolder()
    private val min = 60_000L
    private val start = 1_795_000_000_000L
    private val scheduler = TestCoroutineScheduler()
    private val scope = CoroutineScope(StandardTestDispatcher(scheduler) + SupervisorJob())
    private val now get() = start + scheduler.currentTime

    /** Início de cada busca de período, em ordem. */
    private val asked = mutableListOf<Long>()
    private var listening = 0
    private var hang: CompletableDeferred<Unit>? = null
    private var toScreen: (suspend (NovaMedicaoDto) -> Unit)? = null

    private fun entry(at: Long, sgv: Double) = GlucoseEntryDto(date = at, sgv = sgv, direction = "Flat", device = null)
    /** Uma leitura por minuto; a glicemia é 100 + minutos desde o começo do teste. */
    private fun readings(from: Long, to: Long) = (from / min..to / min).map { entry(it * min, 100.0 + (it - start / min) % 60) }.filter { it.date in from..to }

    private val store by lazy { ReadingStore(tmp.root) }
    private val api by lazy {
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(com.gluview.app.data.remote.GluSyncApi::class.java)) { _, m, args ->
            when (m.name) {
                "followedPatientCurrent" -> readings(now - 5 * min, now).last()
                "followedPatientRange" -> { asked += args[1] as Long; readings(args[1] as Long, args[2] as Long) }
                "patientThresholds" -> AlertThresholdsDto(55f, 70f, 180f, 250f)
                else -> error("chamada à nuvem: ${m.name}")
            }
        } as com.gluview.app.data.remote.GluSyncApi
    }
    private val live = object : PatientLiveFeed {
        override suspend fun listen(patientId: String, onConnected: () -> Unit, onReading: suspend (NovaMedicaoDto) -> Unit): Boolean {
            val wait = hang ?: return false
            listening++
            toScreen = onReading
            onConnected()
            try { wait.await() } finally { listening-- }
            return true
        }
    }
    private val feed by lazy { FollowedPatientFeed(scope, store.prefs, CaregiverRepository(api), live) { now } }

    /** O DataStore responde fora do relógio do teste. */
    private fun settle(ms: Long = 0) {
        scheduler.advanceTimeBy(ms); scheduler.runCurrent()
        repeat(5) { Thread.sleep(20); scheduler.runCurrent() }
    }

    @After fun tearDown() { scope.cancel(); store.close() }

    @Test fun `com a tela fechada nao consulta`() {
        feed.watch("p1"); settle(5 * min)
        assertEquals(0, asked.size)

        val screen = scope.launch { feed.state.collect {} }
        settle(5 * min)
        assertTrue("consultas: ${asked.size}", asked.size in 10..12)

        screen.cancel(); settle()
        val before = asked.size
        settle(60 * min)
        assertEquals(before, asked.size)
    }

    @Test fun `depois da primeira busca pede so o trecho novo, sem perder leitura`() {
        feed.watch("p1"); scope.launch { feed.state.collect {} }
        settle(10 * min)
        assertEquals(24 * 60 * min, start - asked.first())
        assertTrue(asked.drop(1).all { now - it <= 41 * min })
        val shown = feed.state.value.readings.map { it.timestampMs }
        assertEquals(shown.distinct(), shown)
        assertEquals(24 * 60, shown.size, 2)
        // De tempos em tempos vem tudo: o celular do paciente pode ter mandado atrasado o que mediu sem internet.
        settle(31 * min)
        assertEquals(2, asked.count { it <= now - 23 * 60 * min })
    }

    @Test fun `com o tempo real de pe consulta menos, e volta a consultar assim que ele cai`() {
        hang = CompletableDeferred()
        feed.watch("p1"); val screen = scope.launch { feed.state.collect {} }
        settle(10 * min)
        assertTrue("consultas: ${asked.size}", asked.size in 5..7)
        val before = asked.size
        val down = hang; hang = null
        settle(1_000); down!!.complete(Unit); settle()
        assertEquals(before + 1, asked.size)

        // Fechar a tela fecha a conexão.
        hang = CompletableDeferred(); settle(2 * min)
        assertEquals(1, listening)
        screen.cancel(); settle()
        assertEquals(0, listening)
    }

    private fun assertEquals(expected: Int, actual: Int, slack: Int) =
        assertTrue("esperado $expected, veio $actual", actual in expected - slack..expected + slack)
}
