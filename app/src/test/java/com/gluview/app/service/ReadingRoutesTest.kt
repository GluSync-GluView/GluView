package com.gluview.app.service

import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseZone
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReadingRoutesTest {
    private val current = MutableStateFlow<GlucoseReading?>(null)
    private fun reading(v: Double) = GlucoseReading(sgvMgDl = v, direction = "→", arrow = "→", timestamp = "",
        zone = GlucoseZone.NORMAL, delta = 0, isStale = false, epochMs = v.toLong())

    @Test fun `envio lento a nuvem nao segura o alarme nem a tela`() = runTest {
        val alarm = mutableListOf<Double>(); val show = mutableListOf<Double>(); val sent = mutableListOf<Double>()
        val job = launchReadingRoutes(current.filterNotNull(), { alarm += it.sgvMgDl }, { show += it.sgvMgDl },
            { delay(5 * 60_000); sent += it.sgvMgDl }, { _, e -> throw e })
        for (v in listOf(90.0, 70.0, 50.0)) { current.value = reading(v); runCurrent() }
        assertEquals(listOf(90.0, 70.0, 50.0), alarm)
        assertEquals(listOf(90.0, 70.0, 50.0), show)
        assertEquals("o primeiro envio ainda não acabou", emptyList<Double>(), sent)
        testScheduler.advanceTimeBy(11 * 60_000)
        assertEquals("a mais nova sempre vai", 50.0, sent.last(), 0.0)
        job.cancel()
    }

    @Test fun `falha na tela ou na nuvem nao cala o alarme`() = runTest {
        val alarm = mutableListOf<Double>(); val errors = mutableListOf<String>()
        val job = launchReadingRoutes(current.filterNotNull(), { alarm += it.sgvMgDl }, { error("tela") }, { error("nuvem") },
            { route, _ -> errors += route })
        for (v in listOf(90.0, 50.0)) { current.value = reading(v); runCurrent() }
        assertEquals(listOf(90.0, 50.0), alarm)
        assertEquals(mapOf("tela" to 2, "nuvem" to 2), errors.groupingBy { it }.eachCount())
        job.cancel()
    }
}
