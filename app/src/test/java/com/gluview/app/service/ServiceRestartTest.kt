package com.gluview.app.service

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Sair da tela no meio do reinício não pode deixar o serviço parado: sem ele não há leitura nem alarme. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ServiceRestartTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        WorkManager.initialize(context, Configuration.Builder().build())
    }

    // Um teste só: o WorkManager é único no processo, e o banco dele fecha no fim de cada teste.
    @Test fun `o reinicio vai ate o fim, e um de cada vez`() = runBlocking<Unit> {
        cancelledHalfway()
        twoInARow()
        failedSave()
    }

    /** A pessoa saiu da tela entre desligar e religar. */
    private suspend fun CoroutineScope.cancelledHalfway() {
        val entered = CompletableDeferred<Unit>()
        val screen = launch(Dispatchers.Default) { entered.complete(Unit); restartReadingService(context) }
        entered.await()
        while (shadowOf(context).nextStoppedService == null) Thread.sleep(5) // já desligou
        screen.cancelAndJoin()

        assertEquals(GluSyncService::class.java.name, shadowOf(context).nextStartedService?.component?.className)
        val watchdog = WorkManager.getInstance(context).getWorkInfosForUniqueWork(ServiceWatchdogWorker.WORK_NAME).get()
        assertTrue("o vigia volta a valer", watchdog.any { it.state == WorkInfo.State.ENQUEUED })
    }

    /** Parar o serviço logo depois de pedir que ele ligue, antes de ele aparecer, faz o Android derrubar o app. */
    private suspend fun CoroutineScope.twoInARow() {
        val app = shadowOf(context)
        while (app.nextStartedService != null || app.nextStoppedService != null) Unit
        val both = List(2) { launch(Dispatchers.Default) { restartReadingService(context) } }
        while (app.nextStartedService == null) Thread.sleep(2)
        val started = System.nanoTime()
        app.nextStoppedService // a do primeiro, de antes de ligar; a próxima é a do segundo
        while (app.nextStoppedService == null) Thread.sleep(2)
        val waitedMs = (System.nanoTime() - started) / 1_000_000
        both.joinAll()
        assertTrue("esperou só $waitedMs ms", waitedMs >= 600)
        assertEquals("e religa", GluSyncService::class.java.name, app.nextStartedService?.component?.className)
    }

    /** Configuração nova que não pôde ser gravada: a leitura volta com a antiga, e quem chamou fica sabendo. */
    private suspend fun failedSave() {
        val app = shadowOf(context)
        while (app.nextStartedService != null || app.nextStoppedService != null) Unit
        var stoppedFirst = false
        val result = restartReadingService(context) {
            stoppedFirst = app.nextStoppedService != null && app.peekNextStartedService() == null
            error("sem espaço")
        }
        assertTrue("grava com a leitura parada", stoppedFirst)
        assertEquals("sem espaço", result.exceptionOrNull()?.message)
        assertEquals(GluSyncService::class.java.name, app.nextStartedService?.component?.className)
    }
}
