package com.gluview.app.data.followsource

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** O que a fonte direta entregou até agora (só em memória). */
data class FollowState(
    val entries: List<FollowEntry> = emptyList(),
    val lastOkMs: Long = 0L,
    /** Último resultado; null = ainda não respondeu. */
    val last: FollowResult? = null
) {
    /** Falhou agora e está sem contato há mais de [graceMs]. Lista vazia ou hora errada é contato, não queda. */
    fun isDown(nowMs: Long, sinceMs: Long, graceMs: Long): Boolean =
        last != null && !answered(last) && nowMs - maxOf(lastOkMs, sinceMs) >= graceMs

    companion object {
        fun answered(r: FollowResult) = r is FollowResult.Ok || r == FollowResult.Empty || r == FollowResult.Clock
    }
}

/** Consulta a fonte direta a cada minuto enquanto a cabeceira está aberta. */
class FollowFeed(
    private val fetch: suspend (FollowSettings, Int) -> FollowResult,
    private val windowMs: Long,
    private val now: () -> Long = System::currentTimeMillis
) {
    private val _state = MutableStateFlow(FollowState())
    val state: StateFlow<FollowState> = _state.asStateFlow()

    /** Roda até ser cancelado. Fonte nova = começa do zero, sem misturar a glicemia de duas pessoas. */
    suspend fun run(settings: FollowSettings) {
        _state.value = FollowState()
        while (true) {
            step(settings)
            delay(PERIOD_MS)
        }
    }

    internal suspend fun step(settings: FollowSettings) {
        val before = _state.value
        // Na primeira vez (ou depois de uma queda longa) traz a janela inteira do gráfico; depois, só o fim.
        val gap = now() - before.lastOkMs > GAP_MS
        val r = fetch(settings, if (gap) FULL_COUNT else TAIL_COUNT)
        val t = now()
        val entries = if (r is FollowResult.Ok) FollowEntries.merge(before.entries, r.entries, t - windowMs) else before.entries
        _state.value = FollowState(entries, if (FollowState.answered(r)) t else before.lastOkMs, r)
    }

    companion object {
        const val PERIOD_MS = 60_000L
        private const val GAP_MS = 8 * 60_000L
        /** 3 h de sensor de 1 em 1 minuto. */
        const val FULL_COUNT = 200
        const val TAIL_COUNT = 10
    }
}
