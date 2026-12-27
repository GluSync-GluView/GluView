package com.gluview.app.data.datastore

import androidx.datastore.core.DataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/**
 * [DataStore] em que ninguém deixa de ver uma gravação.
 *
 * O do Android (1.1.1 a 1.3.0) numera a gravação antes de escrever. Quem começa a observar nesse instante lê o conteúdo
 * antigo com o número novo e descarta o certo como repetido: fica com o ajuste velho até alguém gravar outra coisa. Aqui a
 * própria gravação entrega o conteúdo novo a quem observa, pela memória. Toda gravação tem de passar por esta classe.
 */
class SureDataStore<T>(private val store: DataStore<T>) : DataStore<T> {
    private class Written<T>(val number: Long, val value: T)

    /** O conteúdo da última gravação terminada, ou da primeira leitura; null = o app acabou de abrir e ninguém leu ainda. */
    private val last = MutableStateFlow<Written<T>?>(null)
    private val counter = AtomicLong()
    private val writes = CoroutineScope(SupervisorJob())
    private val loading = Mutex()

    override val data: Flow<T> = last.onStart { load() }.filterNotNull().map { it.value }.distinctUntilChanged()

    /**
     * A primeira leitura entra na fila das gravações (sem gravar nada), para ter lugar certo entre elas: solta, podia trazer
     * uma gravação que ainda não foi anunciada, e quem observa veria o ajuste ir, voltar e ir de novo.
     */
    private suspend fun load() {
        if (last.value == null) loading.withLock { if (last.value == null) updateData { it } }
    }

    /** Uma gravação pedida vai até o fim, mesmo que quem pediu (uma tela que fechou) já tenha ido embora. */
    override suspend fun updateData(transform: suspend (t: T) -> T): T =
        writes.async(currentCoroutineContext().minusKey(Job)) {
            var number = 0L
            // O arquivo atende uma gravação por vez: a ordem dos números é a das gravações, e não a de quem voltou primeiro.
            val value = store.updateData { old -> transform(old).also { number = counter.incrementAndGet() } }
            last.update { if (it == null || it.number < number) Written(number, value) else it }
            value
        }.await()
}
