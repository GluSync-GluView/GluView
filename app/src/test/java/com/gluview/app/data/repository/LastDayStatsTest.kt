package com.gluview.app.data.repository

import android.app.Application
import com.gluview.app.data.local.entity.GlucoseEntity
import com.gluview.app.testing.ReadingStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** O cartão "24 h" com a tela aberta há dias continua sendo de 24 h. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LastDayStatsTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore

    @Before fun setUp() { store = ReadingStore(tmp.root) }
    @After fun tearDown() = store.close()

    @Test fun `a janela anda com o relogio`() = runBlocking<Unit> {
        val hour = 3_600_000L
        val t = 1_800_000_000_000L
        for (h in 0..47L) store.db.glucoseDao().insertIfNotExists(GlucoseEntity(dateMs = t + h * hour, sgvMgDl = 100.0 + h,
            direction = "Flat", arrow = "→", status = "", delta = 0, isStale = false, minutesAgo = 0))
        var now = t + 23 * hour
        val stats = store.repo.observeLast24hStats(everyMs = 20) { now }
        // A tela abre no 1º dia…
        withTimeout(5_000) { stats.first { it.count == 48 } }
        // …e no 2º o 1º sai da conta.
        now = t + 47 * hour
        assertEquals(25, withTimeout(5_000) { stats.first { it.count < 48 } }.count) // da hora 23 à 47
    }
}
