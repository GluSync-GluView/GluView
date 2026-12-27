package com.gluview.wearables.core

import java.util.ArrayDeque

/**
 * Fila de comandos por prioridade com coalescência: vários [WearableCommand.SendGlucose] seguidos
 * viram um só (o mais recente), para não saturar a banda/relógio.
 */
class WearableCommandQueue {
    private val high = ArrayDeque<WearableCommand>()   // vibração, soneca
    private val normal = ArrayDeque<WearableCommand>() // ping/bateria
    @Volatile private var latestGlucose: WearableCommand.SendGlucose? = null

    /** Devolve os alertas que perderam o lugar para este (nunca há dois do mesmo assunto esperando). */
    @Synchronized
    fun enqueue(cmd: WearableCommand): List<WearableCommand.Alert> {
        val replaced = if (cmd is WearableCommand.Alert) removeAlerts { cmd.replaces(it) } else emptyList()
        when (cmd) {
            is WearableCommand.SendGlucose -> latestGlucose = cmd
            is WearableCommand.Vibrate, is WearableCommand.SnoozeAlerts, is WearableCommand.Alert, is WearableCommand.Find -> high.addLast(cmd)
            else -> normal.addLast(cmd)
        }
        return replaced
    }

    /** Volta para a fila o alerta que não chegou; false = já há um mais novo no lugar dele. */
    @Synchronized
    fun requeue(alert: WearableCommand.Alert): Boolean {
        if (high.any { it is WearableCommand.Alert && it.replaces(alert) }) return false
        high.addFirst(alert)
        return true
    }

    @Synchronized
    fun removeAlerts(match: (WearableCommand.Alert) -> Boolean): List<WearableCommand.Alert> {
        val out = high.filterIsInstance<WearableCommand.Alert>().filter(match)
        high.removeAll(out.toSet())
        return out
    }

    /**
     * Antecipa a nova tentativa dos que falharam. A chamada sem resposta espera o intervalo dela; vencido com o celular
     * dormindo (o temporizador parado), sai agora.
     */
    @Synchronized
    fun hurryAlerts(nowMs: Long): Boolean {
        val late = high.filterIsInstance<WearableCommand.Alert>()
            .filter { it.notBeforeMs > 0L && (it.unanswered == 0 || it.notBeforeMs <= nowMs) }
        late.forEach { a -> high.remove(a); high.addFirst(a.copy(notBeforeMs = 0L)) }
        return late.isNotEmpty()
    }

    /** Quanto falta para haver o que mandar: 0 = já há; null = fila vazia. */
    @Synchronized
    fun waitMs(nowMs: Long): Long? = when {
        isEmpty() -> null
        latestGlucose != null || normal.isNotEmpty() -> 0L
        else -> high.minOf { ((it as? WearableCommand.Alert)?.notBeforeMs ?: 0L) - nowMs }.coerceAtLeast(0L)
    }

    @Synchronized
    fun poll(nowMs: Long = Long.MAX_VALUE): WearableCommand? {
        high.firstOrNull { it !is WearableCommand.Alert || it.notBeforeMs <= nowMs }?.let { high.remove(it); return it }
        val g = latestGlucose
        if (g != null) { latestGlucose = null; return g }
        if (normal.isNotEmpty()) return normal.removeFirst()
        return null
    }

    @Synchronized
    fun drainAll(): List<WearableCommand> {
        val out = mutableListOf<WearableCommand>()
        while (high.isNotEmpty()) out += high.removeFirst()
        latestGlucose?.let { out += it; latestGlucose = null }
        while (normal.isNotEmpty()) out += normal.removeFirst()
        return out
    }

    @Synchronized
    fun isEmpty(): Boolean = high.isEmpty() && latestGlucose == null && normal.isEmpty()

    @Synchronized
    fun size(): Int = high.size + normal.size + if (latestGlucose != null) 1 else 0
}
