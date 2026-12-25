package com.gluview.app.data.ble

/**
 * Uma operação GATT por vez: o Android recusa a segunda enquanto a primeira não terminou. Genérica, mas por
 * enquanto só o Sibionics Eco usa; os outros sensores continuam como estão.
 *
 * Sem trava: chamar tudo da mesma thread (a do gerenciador do sensor).
 */
internal class GattOperationQueue(
    private val timer: Timer,
    private val timeoutMs: Long = 10_000,
    /** A operação foi recusada ou não terminou no prazo. A fila já está vazia: derrubar a conexão. */
    private val onFailed: (name: String, reason: String) -> Unit
) {
    interface Timer {
        fun start(delayMs: Long, action: () -> Unit)
        fun cancel()
    }

    private class Operation(val name: String, val run: () -> Boolean)

    private val waiting = ArrayDeque<Operation>()
    private var current: Operation? = null

    /** [run] devolve false quando o Android recusa a operação. */
    fun add(name: String, run: () -> Boolean) {
        waiting += Operation(name, run)
        next()
    }

    /** O Android confirmou a operação em andamento. */
    fun finished(success: Boolean, status: Int = 0) {
        val op = current ?: return
        if (!success) return fail(op, "status $status")
        timer.cancel()
        current = null
        next()
    }

    fun clear() {
        timer.cancel()
        waiting.clear()
        current = null
    }

    private fun next() {
        if (current != null) return
        val op = waiting.removeFirstOrNull() ?: return
        current = op
        timer.start(timeoutMs) { if (current === op) fail(op, "sem resposta") }
        if (!op.run()) fail(op, "recusada pelo Android")
    }

    private fun fail(op: Operation, reason: String) {
        clear()
        onFailed(op.name, reason)
    }
}
