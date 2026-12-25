package com.gluview.app.data.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GattOperationQueueTest {

    private var alarm: (() -> Unit)? = null
    private val ran = mutableListOf<String>()
    private val failures = mutableListOf<Pair<String, String>>()
    private val queue = GattOperationQueue(object : GattOperationQueue.Timer {
        override fun start(delayMs: Long, action: () -> Unit) { alarm = action }
        override fun cancel() { alarm = null }
    }) { name, reason -> failures += name to reason }

    private fun add(name: String, accepted: Boolean = true) = queue.add(name) { ran += name; accepted }

    @Test fun `uma por vez, na ordem`() {
        add("a"); add("b"); add("c")
        assertEquals(listOf("a"), ran)
        queue.finished(true); assertEquals(listOf("a", "b"), ran)
        queue.finished(true); queue.finished(true)
        assertEquals(listOf("a", "b", "c"), ran)
        assertNull("nada em andamento, nada a vencer", alarm)
    }

    @Test fun `recusa, erro e demora esvaziam a fila e avisam uma vez`() {
        add("recusada", accepted = false)
        assertEquals(listOf("recusada" to "recusada pelo Android"), failures)
        add("erro"); add("nunca"); queue.finished(false, status = 133)
        assertEquals("erro" to "status 133", failures.last())
        add("lenta"); add("nunca"); alarm!!.invoke()
        assertEquals("lenta" to "sem resposta", failures.last())
        assertEquals(3, failures.size)
        assertEquals(listOf("recusada", "erro", "lenta"), ran)
    }

    @Test fun `resposta atrasada e prazo de uma operacao que ja saiu nao valem`() {
        add("a"); val old = alarm!!
        queue.clear(); queue.finished(false); add("b"); old()
        assertEquals(emptyList<Pair<String, String>>(), failures)
    }
}
