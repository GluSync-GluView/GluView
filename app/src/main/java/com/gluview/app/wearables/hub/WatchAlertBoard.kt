package com.gluview.app.wearables.hub

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Plano 21, F7.1 — quadro de avisos dos apps de relógio que BUSCAM os dados (Garmin, Zepp OS): o alerta fica
 * aqui e sai no próximo /watch.json?app=… daquele app, que vibra ao ver um id novo. Um por tipo de alerta: dois
 * alertas entre duas consultas chegam os dois. Expira em 15 min (um aviso velho chegando depois engana) e some
 * com a soneca. Também sabe quando cada app consultou e o que leu: só então o alerta conta como entregue.
 */
@Singleton
class WatchAlertBoard @Inject constructor() {
    /** [atMs] = hora do alerta; [readingAtMs] = última leitura quando ele saiu. */
    data class Entry(val id: Long, val kind: String, val title: String, val body: String, val segmentsMs: List<Long>, val atMs: Long,
                     val readingAtMs: Long = 0L)

    /** O app [app] levou [entry] na consulta (uma vez por alerta, na primeira). */
    data class Read(val app: String, val entry: Entry)

    private class Slot(val entry: Entry, var read: Boolean = false)

    private val slots = HashMap<String, List<Slot>>() // do mais novo ao mais velho
    private var lastId = 0L
    // Guarda as últimas: quem publica e depois espera a leitura não a perde.
    private val _reads = MutableSharedFlow<Read>(replay = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val reads: SharedFlow<Read> = _reads.asSharedFlow()
    private val _seen = MutableStateFlow<Map<String, Long>>(emptyMap())
    /** Última consulta de cada app de relógio, desde que o GluView abriu. */
    val seen: StateFlow<Map<String, Long>> = _seen.asStateFlow()

    /** Devolve o id publicado: sempre maior que o anterior, porque o relógio só avisa do que é mais novo. */
    @Synchronized
    fun post(app: String, entry: Entry): Long {
        val id = maxOf(entry.id, lastId + 1)
        lastId = id
        slots[app] = listOf(Slot(entry.copy(id = id))) + slots[app].orEmpty().filter { it.entry.kind != entry.kind }
        return id
    }

    @Synchronized
    fun clear() = slots.clear()

    /** Tira os alertas que [match] escolhe; [app] null = de todos os apps. */
    @Synchronized
    fun removeIf(app: String? = null, match: (Entry) -> Boolean) {
        slots.keys.filter { app == null || it == app }.forEach { k -> slots[k] = slots[k].orEmpty().filterNot { match(it.entry) } }
    }

    /** Espera um relógio ler o alerta [id]; false = ninguém leu no prazo. */
    suspend fun awaitRead(id: Long, timeoutMs: Long): Boolean =
        withTimeoutOrNull(timeoutMs) { reads.first { it.entry.id == id }; true } ?: false

    /**
     * Formato curto do /watch.json: id, k (tipo), t (título), b (texto), v (liga, pausa, … ms), age (min); com mais
     * de um alerta, os outros em `more`, do mais novo ao mais velho (o app antigo do relógio lê só o primeiro).
     */
    @Synchronized
    fun forApp(app: String, nowMs: Long = System.currentTimeMillis()): Map<String, Any?>? {
        _seen.update { it + (app to nowMs) }
        val valid = slots[app].orEmpty().filter { nowMs - it.entry.atMs <= TTL_MS }
        slots[app] = valid
        if (valid.isEmpty()) return null
        valid.asReversed().filterNot { it.read }.forEach { it.read = true; _reads.tryEmit(Read(app, it.entry)) }
        val rest = valid.drop(1)
        return short(valid.first().entry) + ("age" to ((nowMs - valid.first().entry.atMs).coerceAtLeast(0L) / 60_000L).toInt()) +
            (if (rest.isEmpty()) emptyMap() else mapOf("more" to rest.map { short(it.entry) }))
    }

    private fun short(e: Entry): Map<String, Any?> =
        linkedMapOf("id" to e.id, "k" to e.kind, "t" to e.title, "b" to e.body, "v" to e.segmentsMs)

    companion object {
        const val TTL_MS = 15 * 60_000L
        /** O mostrador da Garmin: consulta de 5 em 5 min e não pode vibrar, então não leva alerta. */
        const val GARMIN_FACE = "garminface"
    }
}
