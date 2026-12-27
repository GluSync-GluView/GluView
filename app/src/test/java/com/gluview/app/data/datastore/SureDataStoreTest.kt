package com.gluview.app.data.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.ReadScope
import androidx.datastore.core.Storage
import androidx.datastore.core.StorageConnection
import androidx.datastore.core.WriteScope
import androidx.datastore.core.createSingleProcessCoordinator
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** Quem começa a observar os ajustes no instante de uma gravação também fica com ela. */
class SureDataStoreTest {
    /** Memória do celular que demora a gravar: até acabar, quem lê ainda vê o conteúdo antigo. */
    private class SlowDisk(private val writeMs: Long = 3) : Storage<Int> {
        @Volatile var content = 0
        @Volatile var full = false
        private open inner class Read : ReadScope<Int> {
            override suspend fun readData() = content
            override fun close() = Unit
        }
        private inner class Write : Read(), WriteScope<Int> {
            override suspend fun writeData(value: Int) { delay(writeMs); if (full) throw IOException("sem espaço"); content = value }
        }
        override fun createConnection() = object : StorageConnection<Int> {
            override val coordinator = createSingleProcessCoordinator("ajustes")
            override suspend fun <R> readScope(block: suspend ReadScope<Int>.(locked: Boolean) -> R): R = Read().block(false)
            override suspend fun writeScope(block: suspend WriteScope<Int>.() -> Unit) = Write().block()
            override fun close() = Unit
        }
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private fun open(disk: SlowDisk, owner: CoroutineScope = scope): DataStore<Int> = SureDataStore(DataStoreFactory.create(disk, scope = owner))
    private fun watch(store: DataStore<Int>) = CopyOnWriteArrayList<Int>().also { seen -> scope.launch { store.data.collect { seen += it } } }
    @After fun tearDown() = scope.cancel()

    @Test fun `observar durante a gravacao nao perde o valor novo`() = repeat(100) { i ->
        val store = open(SlowDisk())
        scope.launch { store.updateData { 7 } }
        Thread.sleep(i % 5L)
        val seen = watch(store)
        waitUntil("a rodada $i, visto $seen", 2_000) { seen.lastOrNull() == 7 }
    }

    @Test fun `varias gravacoes ao mesmo tempo terminam na ultima, sem voltar atras`() = repeat(100) {
        val store = open(SlowDisk(writeMs = 0))
        val seen = watch(store)
        runBlocking(Dispatchers.Default) { repeat(50) { launch { store.updateData { it + 1 } } } }
        waitUntil("a última, visto $seen") { seen.lastOrNull() == 50 }
        assertEquals(seen.sorted(), seen.toList())
    }

    @Test fun `so olhar os ajustes nao grava nada`() {
        val disk = SlowDisk().apply { content = 5; full = true }
        val store = open(disk)
        assertEquals(listOf(5, 5, 5), runBlocking { List(3) { store.data.first() } })
    }

    /** Sem espaço no celular: quem pediu recebe o erro, quem observa fica com o que está gravado, e a próxima entra. */
    @Test fun `gravacao que falha nao aparece e nao prende as seguintes`() = runBlocking {
        val disk = SlowDisk(); val store = open(disk)
        store.updateData { 1 }
        disk.full = true
        assertTrue(runCatching { store.updateData { 9 } }.exceptionOrNull() is IOException)
        assertEquals(1, store.data.first())
        disk.full = false
        store.updateData { it + 1 }
        assertEquals(2, store.data.first())
    }

    @Test fun `a tela que fecha no meio nao desfaz a gravacao`() {
        val disk = SlowDisk(); val store = open(disk)
        val started = CompletableDeferred<Unit>(); val go = CompletableDeferred<Unit>()
        val screen = scope.launch { store.updateData { started.complete(Unit); go.await(); 7 } }
        runBlocking { started.await(); screen.cancel(); screen.join(); go.complete(Unit) }
        waitUntil("a gravação") { disk.content == 7 && runBlocking { store.data.first() } == 7 }
    }

    /** O dono do arquivo encerrado com gravações na fila: elas falham, e ninguém espera para sempre. */
    @Test fun `arquivo encerrado nao deixa ninguem esperando`() = repeat(20) {
        val owner = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val store = open(SlowDisk(), owner)
        val asked = (1..30).map { n -> owner.launch { store.updateData { n } } }
        owner.cancel()
        assertNotNull("ficou esperando", runBlocking { withTimeoutOrNull(5_000) { asked.joinAll(); owner.coroutineContext.job.join(); true } })
    }
}
